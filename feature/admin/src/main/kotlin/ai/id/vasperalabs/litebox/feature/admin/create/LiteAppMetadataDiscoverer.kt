package ai.id.vasperalabs.litebox.feature.admin.create

import ai.id.vasperalabs.litebox.core.network.HttpFetcher
import ai.id.vasperalabs.litebox.core.rustbridge.RustCoreBridge
import ai.id.vasperalabs.litebox.feature.admin.IconDecodeGateway
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import uniffi.litebox_core.PageMetadata
import uniffi.litebox_core.WebManifestResult
import java.nio.charset.Charset

/** Reason metadata auto-discovery was intentionally skipped without network access. */
enum class DiscoveryNotice {
    CLEARTEXT_HTTP_MANUAL_ONLY,
}

/** Result of off-Main HTTP + Rust metadata discovery for a candidate Lite-App URL. */
sealed interface DiscoveryOutcome {
    data class Discovered(
        val startUrl: String,
        val suggestedName: String,
        val themeColorHex: String?,
        val iconCandidates: List<String>,
        val bestIconUrl: String?,
        val bestIconPngBytes: ByteArray?,
        val discoveredFeedUrls: List<String>,
    ) : DiscoveryOutcome {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Discovered) return false
            return startUrl == other.startUrl &&
                suggestedName == other.suggestedName &&
                themeColorHex == other.themeColorHex &&
                iconCandidates == other.iconCandidates &&
                bestIconUrl == other.bestIconUrl &&
                bestIconPngBytes.contentEquals(other.bestIconPngBytes) &&
                discoveredFeedUrls == other.discoveredFeedUrls
        }

        override fun hashCode(): Int {
            var result = startUrl.hashCode()
            result = 31 * result + suggestedName.hashCode()
            result = 31 * result + (themeColorHex?.hashCode() ?: 0)
            result = 31 * result + iconCandidates.hashCode()
            result = 31 * result + (bestIconUrl?.hashCode() ?: 0)
            result = 31 * result + (bestIconPngBytes?.contentHashCode() ?: 0)
            result = 31 * result + discoveredFeedUrls.hashCode()
            return result
        }
    }

    data class ManualOnly(
        val startUrl: String,
        val suggestedName: String,
        val reason: DiscoveryNotice,
    ) : DiscoveryOutcome

    data class PartialOrFailed(
        val startUrl: String,
        val suggestedName: String,
        val errorMessage: String,
    ) : DiscoveryOutcome
}

/**
 * Discovers Lite-App name, theme color, icon candidates/PNG, and RSS/Atom feeds off the Main thread
 * using [HttpFetcher] and Rust UniFFI metadata/manifest parsers, never blocking manual creation on errors.
 */
class LiteAppMetadataDiscoverer(
    private val httpFetcher: HttpFetcher,
    private val iconDecodeGateway: IconDecodeGateway,
    private val monitorUserAgentProvider: () -> String,
    private val extractPageMetadataFn: suspend (String, String) -> PageMetadata =
        RustCoreBridge::extractPageMetadata,
    private val parseWebManifestFn: suspend (String, String) -> WebManifestResult =
        RustCoreBridge::parseWebManifest,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    /** Fetches [rawUrl] HTML/manifest (for HTTPS or loopback HTTP) and extracts normalized Lite-App metadata. */
    suspend fun discover(rawUrl: String): DiscoveryOutcome {
        val normalizedUrl = AdminUrlValidators.normalizeStartUrl(rawUrl).getOrElse { error ->
            val trimmed = rawUrl.trim()
            return DiscoveryOutcome.PartialOrFailed(
                startUrl = trimmed,
                suggestedName = deriveHostFallback(trimmed),
                errorMessage = error.message ?: "Invalid URL",
            )
        }

        if (!AdminUrlValidators.isAllowedHttpsOrLoopbackUrl(normalizedUrl)) {
            return DiscoveryOutcome.ManualOnly(
                startUrl = normalizedUrl,
                suggestedName = deriveHostFallback(normalizedUrl),
                reason = DiscoveryNotice.CLEARTEXT_HTTP_MANUAL_ONLY,
            )
        }

        val userAgent = resolveSanitizedUserAgent()

        val htmlResponse = httpFetcher.fetchBytes(
            url = normalizedUrl,
            forceNetwork = false,
            userAgent = userAgent,
            maxBytes = MAX_HTML_BYTES,
        ).getOrElse { error ->
            if (error is CancellationException) throw error
            return DiscoveryOutcome.PartialOrFailed(
                startUrl = normalizedUrl,
                suggestedName = deriveHostFallback(normalizedUrl),
                errorMessage = error.message ?: error::class.simpleName ?: "Network error",
            )
        }

        if (htmlResponse.statusCode !in 200..299) {
            return DiscoveryOutcome.PartialOrFailed(
                startUrl = normalizedUrl,
                suggestedName = deriveHostFallback(normalizedUrl),
                errorMessage = "HTTP ${htmlResponse.statusCode}",
            )
        }

        val effectiveBaseUrl = htmlResponse.finalUrl
            .trim()
            .takeIf { AdminUrlValidators.isAllowedHttpsOrLoopbackUrl(it) }
            ?: normalizedUrl

        if (htmlResponse.bodyBytes.isEmpty()) {
            return DiscoveryOutcome.PartialOrFailed(
                startUrl = effectiveBaseUrl,
                suggestedName = deriveHostFallback(effectiveBaseUrl),
                errorMessage = "Empty response body",
            )
        }

        val pageMetadata = try {
            withContext(defaultDispatcher) {
                val htmlText = htmlResponse.bodyBytes.toString(resolveCharset(htmlResponse.contentType))
                extractPageMetadataFn(htmlText, effectiveBaseUrl)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            return DiscoveryOutcome.PartialOrFailed(
                startUrl = effectiveBaseUrl,
                suggestedName = deriveHostFallback(effectiveBaseUrl),
                errorMessage = e.message ?: e::class.simpleName ?: "Metadata parse error",
            )
        }

        val manifestUrl = pageMetadata.manifestUrl
            ?.trim()
            ?.takeIf { AdminUrlValidators.isAllowedHttpsOrLoopbackUrl(it) }

        val manifestResult = if (manifestUrl != null) {
            fetchAndParseManifest(manifestUrl, userAgent)
        } else {
            null
        }

        val suggestedName = manifestResult?.name?.trim()?.takeIf { it.isNotEmpty() }
            ?: pageMetadata.siteName?.trim()?.takeIf { it.isNotEmpty() }
            ?: pageMetadata.title?.trim()?.takeIf { it.isNotEmpty() }
            ?: deriveHostFallback(effectiveBaseUrl)

        val themeColorHex = AdminUrlValidators.normalizeThemeColorHex(manifestResult?.themeColorHex)
            ?: AdminUrlValidators.normalizeThemeColorHex(pageMetadata.themeColorHex)

        val iconCandidates = buildIconCandidates(
            manifestIconUrl = manifestResult?.bestIconUrl,
            pageFaviconUrl = pageMetadata.faviconUrl,
            effectiveBaseUrl = effectiveBaseUrl,
        )

        val (bestIconUrl, bestIconPngBytes) = resolveBestIconBytes(iconCandidates)

        val discoveredFeedUrls = (pageMetadata.rssFeedUrls + pageMetadata.atomFeedUrls)
            .map { it.trim() }
            .filter { AdminUrlValidators.isAllowedHttpsOrLoopbackUrl(it) }
            .distinct()

        return DiscoveryOutcome.Discovered(
            startUrl = effectiveBaseUrl,
            suggestedName = suggestedName,
            themeColorHex = themeColorHex,
            iconCandidates = iconCandidates,
            bestIconUrl = bestIconUrl,
            bestIconPngBytes = bestIconPngBytes,
            discoveredFeedUrls = discoveredFeedUrls,
        )
    }

    private suspend fun fetchAndParseManifest(
        manifestUrl: String,
        userAgent: String?,
    ): WebManifestResult? {
        val manifestResponse = httpFetcher.fetchBytes(
            url = manifestUrl,
            forceNetwork = false,
            userAgent = userAgent,
            maxBytes = MAX_MANIFEST_BYTES,
        ).getOrElse { error ->
            if (error is CancellationException) throw error
            return null
        }

        if (manifestResponse.statusCode !in 200..299 || manifestResponse.bodyBytes.isEmpty()) {
            return null
        }

        val manifestBaseUrl = manifestResponse.finalUrl
            .trim()
            .takeIf { AdminUrlValidators.isAllowedHttpsOrLoopbackUrl(it) }
            ?: manifestUrl

        return try {
            withContext(defaultDispatcher) {
                val manifestJson = manifestResponse.bodyBytes.toString(resolveCharset(manifestResponse.contentType))
                parseWebManifestFn(manifestJson, manifestBaseUrl)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        }
    }

    private fun buildIconCandidates(
        manifestIconUrl: String?,
        pageFaviconUrl: String?,
        effectiveBaseUrl: String,
    ): List<String> {
        val originFavicon = effectiveBaseUrl.toHttpUrlOrNull()
            ?.newBuilder()
            ?.encodedPath("/favicon.ico")
            ?.query(null)
            ?.fragment(null)
            ?.build()
            ?.toString()

        return listOfNotNull(manifestIconUrl, pageFaviconUrl, originFavicon)
            .map { it.trim() }
            .filter { AdminUrlValidators.isAllowedHttpsOrLoopbackUrl(it) }
            .distinct()
            .take(MAX_ICON_CANDIDATES)
    }

    private suspend fun resolveBestIconBytes(candidates: List<String>): Pair<String?, ByteArray?> {
        if (candidates.isEmpty()) return null to null
        for (candidate in candidates) {
            val fetched = try {
                iconDecodeGateway.fetchRemoteIconPng(candidate)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                continue
            }
            val exception = fetched.exceptionOrNull()
            if (exception is CancellationException) throw exception
            val bytes = fetched.getOrNull()
            if (bytes != null && bytes.isNotEmpty()) {
                return candidate to bytes
            }
        }
        return candidates.firstOrNull() to null
    }

    private suspend fun resolveSanitizedUserAgent(): String? = try {
        withContext(ioDispatcher) {
            monitorUserAgentProvider()
                .replace(CRLF_REGEX, " ")
                .map { if (it.isISOControl()) ' ' else it }
                .joinToString("")
                .trim()
        }.takeIf { it.isNotEmpty() }
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Exception) {
        null
    }

    private fun resolveCharset(contentType: String?): Charset =
        contentType?.toMediaTypeOrNull()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8

    private fun deriveHostFallback(url: String): String {
        val host = url.toHttpUrlOrNull()?.host?.removePrefix("[")?.removeSuffix("]")
        return host?.takeIf { it.isNotBlank() } ?: url.ifBlank { "Lite-App" }
    }

    companion object {
        const val MAX_HTML_BYTES: Long = 2_097_152L
        const val MAX_MANIFEST_BYTES: Long = 1_048_576L
        const val MAX_ICON_CANDIDATES: Int = 4

        private val CRLF_REGEX = Regex("[\\r\\n]+")
    }
}
