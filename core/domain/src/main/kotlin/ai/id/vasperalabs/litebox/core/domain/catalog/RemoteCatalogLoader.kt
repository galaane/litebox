package ai.id.vasperalabs.litebox.core.domain.catalog

import ai.id.vasperalabs.litebox.core.domain.runCancellableCatching
import ai.id.vasperalabs.litebox.core.model.LiteAppValidators
import ai.id.vasperalabs.litebox.core.network.HttpFetcher
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Shared loader for bounded remote text/JSON catalogs with HTTPS/loopback redirect checks,
 * strict or lenient UTF-8 decoding, and bundled asset fallback.
 */
class RemoteCatalogLoader(
    private val httpFetcher: HttpFetcher,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    /** Outcome of [loadWithBundledFallback]. */
    sealed interface CatalogLoadResult<out T> {
        data class Loaded<T>(
            val items: T,
            val configuredRawUrl: String?,
            val validCustomUrl: String?,
            val usedCustomCatalog: Boolean,
            val fallbackReason: FallbackReason? = null,
        ) : CatalogLoadResult<T>

        data class BundledFailed(val cause: Throwable) : CatalogLoadResult<Nothing>
    }

    /** Why loading fell back from a custom catalog URL to the bundled catalog. */
    sealed interface FallbackReason {
        data object InvalidConfiguredUrl : FallbackReason
        data class CustomLoadFailed(
            val reason: String,
            val cause: Throwable,
        ) : FallbackReason
    }

    /**
     * Fetches and decodes a bounded UTF-8 text payload from [url], rejecting non-2xx responses,
     * disallowed post-redirect URLs, empty payloads, and payloads exceeding [maxBytes].
     */
    suspend fun fetchRemoteText(
        url: String,
        forceNetwork: Boolean,
        maxBytes: Long,
        strictUtf8: Boolean = false,
    ): Result<String> {
        val responseResult = withContext(ioDispatcher) {
            httpFetcher.fetchBytes(
                url = url,
                forceNetwork = forceNetwork,
                userAgent = null,
                maxBytes = maxBytes,
            )
        }
        responseResult.exceptionOrNull()?.let { err ->
            if (err is CancellationException) throw err
            return Result.failure(err)
        }

        val response = responseResult.getOrThrow()
        if (response.statusCode !in 200..299) {
            return Result.failure(IllegalStateException("HTTP ${response.statusCode}"))
        }
        if (!LiteAppValidators.isAllowedHttpsOrLoopbackUrl(response.finalUrl)) {
            return Result.failure(SecurityException("Redirected to disallowed URL scheme"))
        }
        if (response.bodyBytes.isEmpty()) {
            return Result.failure(IllegalStateException("Empty catalog response"))
        }
        if (response.bodyBytes.size.toLong() > maxBytes) {
            return Result.failure(IllegalStateException("Catalog response exceeds $maxBytes bytes"))
        }

        return withContext(defaultDispatcher) {
            if (strictUtf8) {
                decodeStrictUtf8(response.bodyBytes)
            } else {
                Result.success(response.bodyBytes.toString(Charsets.UTF_8))
            }
        }
    }

    /**
     * Attempts to load and parse a configured custom catalog URL, transparently falling back to
     * [loadBundledRaw] + [parseBundled] if the URL is unconfigured, invalid, or fails to load/parse.
     */
    suspend fun <T : Any> loadWithBundledFallback(
        readConfiguredUrl: suspend () -> String?,
        normalizeConfiguredUrl: (String) -> String?,
        forceNetwork: Boolean,
        maxBytes: Long,
        strictUtf8: Boolean = false,
        parseRemote: suspend (String) -> T,
        loadBundledRaw: suspend () -> String,
        parseBundled: suspend (String) -> T,
    ): CatalogLoadResult<T> {
        val configuredRaw = runCancellableCatching {
            readConfiguredUrl()?.trim()?.takeIf { it.isNotEmpty() }
        }.getOrNull()

        val validCustomUrl = configuredRaw?.let(normalizeConfiguredUrl)

        var usedCustomCatalog = false
        var fallbackReason: FallbackReason? = null
        var resolvedItems: T? = null

        if (configuredRaw != null) {
            if (validCustomUrl == null) {
                fallbackReason = FallbackReason.InvalidConfiguredUrl
            } else {
                val customResult = fetchRemoteText(
                    url = validCustomUrl,
                    forceNetwork = forceNetwork,
                    maxBytes = maxBytes,
                    strictUtf8 = strictUtf8,
                ).fold(
                    onSuccess = { raw -> runCancellableCatching { parseRemote(raw) } },
                    onFailure = { err -> Result.failure(err) },
                )
                customResult.onSuccess { items ->
                    resolvedItems = items
                    usedCustomCatalog = true
                }.onFailure { err ->
                    val reason = err.message?.takeIf { it.isNotBlank() } ?: "Network error"
                    fallbackReason = FallbackReason.CustomLoadFailed(reason = reason, cause = err)
                }
            }
        }

        val finalItems: T = resolvedItems ?: runCancellableCatching {
            val rawBundled = withContext(ioDispatcher) { loadBundledRaw() }
            withContext(defaultDispatcher) { parseBundled(rawBundled) }
        }.getOrElse { err ->
            return CatalogLoadResult.BundledFailed(cause = err)
        }

        return CatalogLoadResult.Loaded(
            items = finalItems,
            configuredRawUrl = configuredRaw,
            validCustomUrl = validCustomUrl,
            usedCustomCatalog = usedCustomCatalog,
            fallbackReason = fallbackReason,
        )
    }

    private fun decodeStrictUtf8(bytes: ByteArray): Result<String> {
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return try {
            val decoded = decoder.decode(ByteBuffer.wrap(bytes)).toString()
            if (decoded.isBlank()) {
                Result.failure(IllegalArgumentException("Catalog payload is blank"))
            } else {
                Result.success(decoded)
            }
        } catch (e: CharacterCodingException) {
            Result.failure(IllegalArgumentException("Payload is not valid UTF-8", e))
        }
    }
}
