package ai.id.vasperalabs.litebox.feature.browser.settings

import ai.id.vasperalabs.litebox.core.model.EndpointRole
import ai.id.vasperalabs.litebox.core.network.HttpFetcher
import ai.id.vasperalabs.litebox.core.rustbridge.RustCoreBridge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import uniffi.litebox_core.FeedArticleItem
import java.nio.charset.Charset

/** Typed failure categories emitted by [EndpointTester.test]. */
enum class EndpointTestFailureReason {
    INVALID_URL,
    UNSUPPORTED_ROLE,
    HTTP_ERROR,
    EMPTY_BODY,
    NETWORK_ERROR,
    PARSE_ERROR,
}

/** Result of a live `FEED` or `MONITOR` endpoint test against Rust parsing/extraction. */
sealed interface EndpointTestOutcome {
    data class Success(
        val totalCount: Int,
        val preview: List<EndpointTestPreviewItem>,
    ) : EndpointTestOutcome

    data class Failure(
        val reason: EndpointTestFailureReason,
        val detail: String? = null,
    ) : EndpointTestOutcome
}

/**
 * Runs bounded live fetches and Rust feed/CSS-monitor parsing for `FEED` and `MONITOR` endpoints
 * without persisting entries or notifications to `litebox.db`.
 */
class EndpointTester(
    private val httpFetcher: HttpFetcher,
    private val parseSyndicationFeedFn: suspend (ByteArray, String, Long) -> List<FeedArticleItem> =
        RustCoreBridge::parseSyndicationFeed,
    private val extractMonitorEntriesFn: suspend (String, String, String?, Long) -> List<FeedArticleItem> =
        RustCoreBridge::extractMonitorEntries,
    private val monitorUserAgentProvider: () -> String,
    private val clock: () -> Long = System::currentTimeMillis,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    /** Fetches [rawUrl] up to [MAX_TEST_RESPONSE_BYTES] and parses entries via Rust for `FEED` or `MONITOR`. */
    suspend fun test(
        role: EndpointRole,
        rawUrl: String,
        cssSelector: String? = null,
        userAgentOverride: String? = null,
    ): EndpointTestOutcome {
        if (role != EndpointRole.FEED && role != EndpointRole.MONITOR) {
            return EndpointTestOutcome.Failure(
                reason = EndpointTestFailureReason.UNSUPPORTED_ROLE,
                detail = "Unsupported role: $role",
            )
        }

        val trimmedUrl = rawUrl.trim()
        if (!SettingsValidators.isAllowedHttpsOrLoopbackUrl(trimmedUrl)) {
            return EndpointTestOutcome.Failure(
                reason = EndpointTestFailureReason.INVALID_URL,
                detail = "URL must use https:// or loopback http://",
            )
        }

        val sanitizedOverride = userAgentOverride?.let(::sanitizeHeaderText)?.takeIf { it.isNotEmpty() }
        val userAgent = sanitizedOverride ?: if (role == EndpointRole.MONITOR) {
            try {
                withContext(ioDispatcher) { sanitizeHeaderText(monitorUserAgentProvider()) }
                    .takeIf { it.isNotEmpty() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
        } else {
            null
        }

        val response = httpFetcher.fetchBytes(
            url = trimmedUrl,
            forceNetwork = true,
            userAgent = userAgent,
            maxBytes = MAX_TEST_RESPONSE_BYTES,
        ).getOrElse { error ->
            if (error is CancellationException) throw error
            return EndpointTestOutcome.Failure(
                reason = EndpointTestFailureReason.NETWORK_ERROR,
                detail = error.message ?: error::class.simpleName,
            )
        }

        if (response.statusCode !in 200..299) {
            return EndpointTestOutcome.Failure(
                reason = EndpointTestFailureReason.HTTP_ERROR,
                detail = "HTTP ${response.statusCode}",
            )
        }

        if (response.bodyBytes.isEmpty()) {
            return EndpointTestOutcome.Failure(
                reason = EndpointTestFailureReason.EMPTY_BODY,
                detail = "Response body was empty",
            )
        }

        val parseBaseUrl = response.finalUrl
            .trim()
            .takeIf { SettingsValidators.isAllowedHttpsOrLoopbackUrl(it) }
            ?: trimmedUrl

        return try {
            val nowMs = clock()
            val items = withContext(defaultDispatcher) {
                when (role) {
                    EndpointRole.FEED -> parseSyndicationFeedFn(response.bodyBytes, parseBaseUrl, nowMs)
                    EndpointRole.MONITOR -> {
                        val charset = resolveCharset(response.contentType)
                        val html = response.bodyBytes.toString(charset)
                        val normalizedSelector = cssSelector?.trim()?.takeIf { it.isNotEmpty() }
                        extractMonitorEntriesFn(html, parseBaseUrl, normalizedSelector, nowMs)
                    }
                }
            }
            EndpointTestOutcome.Success(
                totalCount = items.size,
                preview = items.take(MAX_PREVIEW_ENTRIES).map { item ->
                    EndpointTestPreviewItem(
                        title = item.title,
                        url = item.url,
                        publishedAtMs = item.publishedAtMs,
                    )
                },
            )
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            EndpointTestOutcome.Failure(
                reason = EndpointTestFailureReason.PARSE_ERROR,
                detail = e.message ?: e::class.simpleName,
            )
        }
    }

    private fun resolveCharset(contentType: String?): Charset =
        contentType?.toMediaTypeOrNull()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8

    private fun sanitizeHeaderText(raw: String): String =
        raw.replace(CRLF_REGEX, " ").trim()

    companion object {
        /** Maximum response payload read during a live endpoint test (`2 MiB`). */
        const val MAX_TEST_RESPONSE_BYTES: Long = 2L * 1024L * 1024L

        /** Maximum preview entries returned in [EndpointTestOutcome.Success.preview]. */
        const val MAX_PREVIEW_ENTRIES: Int = 5

        private val CRLF_REGEX = Regex("[\\r\\n]+")
    }
}
