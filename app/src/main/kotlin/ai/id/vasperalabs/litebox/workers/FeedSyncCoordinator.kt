package ai.id.vasperalabs.litebox.workers

import ai.id.vasperalabs.litebox.core.database.FeedRepository
import ai.id.vasperalabs.litebox.core.model.CoreWebViewSettings
import ai.id.vasperalabs.litebox.core.model.EnabledEndpoint
import ai.id.vasperalabs.litebox.core.model.EndpointRole
import ai.id.vasperalabs.litebox.core.model.FeedEntry
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.model.SandboxPolicy
import ai.id.vasperalabs.litebox.core.model.SandboxPolicyValidator
import ai.id.vasperalabs.litebox.core.model.SandboxProxyConfig
import ai.id.vasperalabs.litebox.core.network.HttpFetcher
import ai.id.vasperalabs.litebox.core.prefs.PrefsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import uniffi.litebox_core.FeedArticleItem
import java.nio.charset.Charset
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext

/** Bridge abstracting Rust feed parsing, CSS monitor extraction, and Levenshtein deduplication. */
interface FeedParserBridge {
    /** Parses RSS, Atom, or JSON Feed bytes into normalized [FeedArticleItem] entries. */
    suspend fun parseSyndicationFeed(
        feedBytes: ByteArray,
        sourceUrl: String,
        nowMs: Long,
    ): List<FeedArticleItem>

    /** Extracts web-monitor entries from [html] using [cssSelector] (defaulting to `"*"`). */
    suspend fun extractMonitorEntries(
        html: String,
        pageUrl: String,
        cssSelector: String?,
        nowMs: Long,
    ): List<FeedArticleItem>

    /** Returns surviving zero-based indices from [candidateTitles] using Rust bounded Levenshtein matching. */
    suspend fun deduplicateTitleIndices(
        candidateTitles: List<String>,
        existingTitles: List<String>,
    ): List<Int>
}

/** Result of a single [FeedSyncCoordinator.sync] execution. */
sealed interface FeedSyncOutcome {
    /** Global feed notifications preference is disabled; no network or entry writes occurred. */
    data object Disabled : FeedSyncOutcome

    /** Another sync invocation is already in flight on this coordinator instance. */
    data object AlreadyRunning : FeedSyncOutcome

    /** Sync completed across enabled endpoints with [insertedCount] new rows and [notifiedCount] dispatched. */
    data class Completed(val insertedCount: Int, val notifiedCount: Int) : FeedSyncOutcome
}

/**
 * Coordinates single-flight RSS/Atom and CSS monitor syncing, Rust deduplication, current-run notification
 * dispatch, and 14-day entry retention pruning.
 */
class FeedSyncCoordinator(
    private val feedRepository: FeedRepository,
    private val prefsRepository: PrefsRepository,
    private val httpFetcher: HttpFetcher,
    private val feedParserBridge: FeedParserBridge,
    private val notificationPresenter: FeedNotificationPresenter,
    private val monitorUserAgentProvider: () -> String,
    private val clock: () -> Long = System::currentTimeMillis,
    private val maxContentChars: Int = MAX_CONTENT_CHARS,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val endpointUserAgentResolver: suspend (url: String, baseSettings: CoreWebViewSettings) -> String =
        { _, _ -> monitorUserAgentProvider() },
    private val sandboxPolicyProvider: (suspend (SandboxId) -> SandboxPolicy?)? = null,
    private val proxiedFetcherFactory: ((SandboxProxyConfig) -> HttpFetcher)? = null,
) {
    private val syncInFlight = AtomicBoolean(false)

    init {
        require(maxContentChars in 1..MAX_CONTENT_CHARS) {
            "maxContentChars must be in 1..$MAX_CONTENT_CHARS: $maxContentChars"
        }
    }

    /** Executes one serialized feed and monitor sync pass, returning early when busy or disabled. */
    suspend fun sync(): FeedSyncOutcome {
        if (!syncInFlight.compareAndSet(false, true)) {
            return FeedSyncOutcome.AlreadyRunning
        }
        try {
            if (!prefsRepository.isFeedNotificationsEnabled()) {
                return FeedSyncOutcome.Disabled
            }

            val nowMs = clock()
            val endpoints = feedRepository.getEnabledEndpoints(EndpointRole.FEED) +
                feedRepository.getEnabledEndpoints(EndpointRole.MONITOR)

            var totalInserted = 0
            var totalNotified = 0
            for (endpoint in endpoints) {
                coroutineContext.ensureActive()
                val counts = syncEndpoint(endpoint, nowMs)
                totalInserted += counts.insertedCount
                totalNotified += counts.notifiedCount
            }

            feedRepository.pruneOlderThan(nowMs - RETENTION_MS)
            return FeedSyncOutcome.Completed(
                insertedCount = totalInserted,
                notifiedCount = totalNotified,
            )
        } finally {
            syncInFlight.set(false)
        }
    }

    private suspend fun syncEndpoint(endpoint: EnabledEndpoint, nowMs: Long): EndpointSyncCounts {
        if (!endpoint.url.isAllowedHttpsOrLoopbackUrl()) {
            return EndpointSyncCounts.ZERO
        }

        val rawCandidates = fetchAndParseCandidates(endpoint, nowMs)
        if (rawCandidates.isEmpty()) {
            return EndpointSyncCounts.ZERO
        }

        // Bound candidate titles before deduplication so stored titles match future runs.
        val candidateTitles = rawCandidates.map { it.title.take(maxContentChars) }
        val existingTitles = feedRepository.getExistingTitlesForFeed(endpoint.url)
        val survivingIndices = feedParserBridge.deduplicateTitleIndices(candidateTitles, existingTitles)
        if (survivingIndices.isEmpty()) {
            return EndpointSyncCounts.ZERO
        }

        val entriesToInsert = survivingIndices.mapNotNull { index ->
            val item = rawCandidates.getOrNull(index) ?: return@mapNotNull null
            FeedEntry(
                title = candidateTitles[index],
                description = item.description?.take(maxContentChars),
                url = item.url,
                imageUrl = item.imageUrl,
                publishedAtMs = item.publishedAtMs,
                feedSourceUrl = endpoint.url,
            )
        }
        if (entriesToInsert.isEmpty()) {
            return EndpointSyncCounts.ZERO
        }
        val insertedEntries = feedRepository.insertEntries(endpoint.url, entriesToInsert)

        // Dispatch notifications strictly for entries inserted in this run; never replay unnotified backlog.
        var notifiedCount = 0
        if (insertedEntries.isNotEmpty()) {
            val dispatched = withContext(ioDispatcher) {
                if (!notificationPresenter.canPostNotifications()) {
                    false
                } else {
                    notificationPresenter.present(endpoint, insertedEntries)
                    true
                }
            }
            if (dispatched) {
                feedRepository.markNotified(insertedEntries.map { it.id }, clock())
                notifiedCount = insertedEntries.size
            }
        }

        return EndpointSyncCounts(
            insertedCount = insertedEntries.size,
            notifiedCount = notifiedCount,
        )
    }

    private suspend fun fetchAndParseCandidates(
        endpoint: EnabledEndpoint,
        nowMs: Long,
    ): List<FeedArticleItem> {
        if (endpoint.role != EndpointRole.FEED && endpoint.role != EndpointRole.MONITOR) {
            return emptyList()
        }
        return try {
            val effectiveFetcher = resolveEndpointFetcher(endpoint) ?: return emptyList()
            val userAgent = withContext(ioDispatcher) {
                sanitizeHeaderText(endpointUserAgentResolver(endpoint.url, endpoint.liteAppSettings))
            }.takeIf { it.isNotEmpty() }
            val response = effectiveFetcher.fetchBytes(
                url = endpoint.url,
                forceNetwork = true,
                userAgent = userAgent,
            ).getOrNull() ?: return emptyList()
            if (response.statusCode !in 200..299 || response.bodyBytes.isEmpty()) {
                return emptyList()
            }
            val parseBaseUrl = resolveParseBaseUrl(response.finalUrl, endpoint.url)
            when (endpoint.role) {
                EndpointRole.FEED -> feedParserBridge.parseSyndicationFeed(
                    feedBytes = response.bodyBytes,
                    sourceUrl = parseBaseUrl,
                    nowMs = nowMs,
                )

                EndpointRole.MONITOR -> {
                    val charset = resolveCharset(response.contentType)
                    val html = response.bodyBytes.toString(charset)
                    feedParserBridge.extractMonitorEntries(
                        html = html,
                        pageUrl = parseBaseUrl,
                        cssSelector = endpoint.selector,
                        nowMs = nowMs,
                    )
                }

                EndpointRole.BOOKMARK,
                EndpointRole.SEARCH,
                EndpointRole.SHARE,
                -> emptyList()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }
    }

    private suspend fun resolveEndpointFetcher(endpoint: EnabledEndpoint): HttpFetcher? {
        val ownerSandboxId = SandboxId.parseOrDefault(endpoint.liteAppSandbox)
        if (ownerSandboxId == SandboxId.BuiltIn(Sandbox.INCOGNITO)) {
            return null
        }
        if (ownerSandboxId is SandboxId.BuiltIn && ownerSandboxId.sandbox.colorName != null) {
            val policy = sandboxPolicyProvider?.invoke(ownerSandboxId)
            val rawProxy = policy?.proxy
            if (rawProxy != null) {
                val validated = SandboxPolicyValidator.validateProxy(rawProxy).getOrNull() ?: return null
                val factory = proxiedFetcherFactory ?: return null
                return factory(validated)
            }
        }
        return httpFetcher
    }

    private fun resolveParseBaseUrl(finalUrl: String, fallbackUrl: String): String =
        finalUrl.takeIf { it.isAllowedHttpsOrLoopbackUrl() } ?: fallbackUrl

    private fun resolveCharset(contentType: String?): Charset =
        contentType?.toMediaTypeOrNull()?.charset(Charsets.UTF_8) ?: Charsets.UTF_8

    private fun sanitizeHeaderText(raw: String): String =
        raw.replace(CRLF_REGEX, " ").trim()

    private data class EndpointSyncCounts(
        val insertedCount: Int,
        val notifiedCount: Int,
    ) {
        companion object {
            val ZERO = EndpointSyncCounts(insertedCount = 0, notifiedCount = 0)
        }
    }

    companion object {
        /** Default 14-day retention period (`1_209_600_000L` ms) for persisted feed entries. */
        const val RETENTION_MS: Long = FeedRepository.DEFAULT_RETENTION_MS

        /** Maximum characters retained per stored notification/entry description (`4096`). */
        const val MAX_CONTENT_CHARS: Int = 4096

        private val CRLF_REGEX = Regex("[\\r\\n]+")
    }
}
