package ai.id.vasperalabs.litebox.workers

import ai.id.vasperalabs.litebox.core.database.UserAgentPresetRepository
import ai.id.vasperalabs.litebox.core.model.BundledUserAgentItem
import ai.id.vasperalabs.litebox.core.model.BundledUserAgentsConfig
import ai.id.vasperalabs.litebox.core.network.HttpFetcher
import ai.id.vasperalabs.litebox.core.prefs.PrefsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject

/** Coordinates 7-day User-Agent preset synchronization with CRLF sanitization and custom URL fallback. */
class UserAgentSyncCoordinator(
    private val presetRepository: UserAgentPresetRepository,
    private val prefsRepository: PrefsRepository,
    private val httpFetcher: HttpFetcher,
    private val bundledJsonProvider: () -> String,
    private val clock: () -> Long = System::currentTimeMillis,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    /** Synchronizes `BUNDLED` User-Agent presets while preserving all `USER` presets. */
    suspend fun sync(force: Boolean = false): SyncOutcome {
        val nowMs = clock()
        val lastSyncedMs = prefsRepository.getUserAgentPresetsLastSyncedMs()
        if (!force && isWithinSyncInterval(lastSyncedMs, nowMs, SYNC_INTERVAL_MS)) {
            return SyncOutcome.SkippedFresh
        }

        val customUrl = prefsRepository.getCustomUserAgentsUrl()?.trim()?.takeIf { it.isNotEmpty() }
        if (customUrl != null) {
            return syncCustomWithFallback(customUrl)
        }

        val bundledItems = readBundledPresets()
            ?: return SyncOutcome.Failure("Invalid bundled user-agents catalog")
        presetRepository.syncBundledPresets(bundledItems)
        prefsRepository.setUserAgentPresetsLastSyncedMs(clock())
        return SyncOutcome.Success
    }

    private suspend fun syncCustomWithFallback(customUrl: String): SyncOutcome {
        val failureReason = fetchCustomPresets(customUrl).fold(
            onSuccess = { items ->
                presetRepository.syncBundledPresets(items)
                prefsRepository.setUserAgentPresetsLastSyncedMs(clock())
                return SyncOutcome.Success
            },
            onFailure = { it.message ?: "Custom User-Agent preset sync failed" },
        )

        if (presetRepository.getBundledPresetCount() == 0) {
            val bundledItems = readBundledPresets()
                ?: return SyncOutcome.Failure("Invalid bundled user-agents catalog")
            presetRepository.syncBundledPresets(bundledItems)
        }
        return SyncOutcome.Retry(failureReason)
    }

    private suspend fun fetchCustomPresets(customUrl: String): Result<List<BundledUserAgentItem>> {
        if (!customUrl.isAllowedHttpsOrLoopbackUrl()) {
            return Result.failure(IllegalArgumentException("Unsafe custom User-Agent URL: $customUrl"))
        }
        val response = httpFetcher.fetchBytes(url = customUrl, forceNetwork = true)
            .getOrElse { return Result.failure(it) }
        if (response.statusCode !in 200..299) {
            return Result.failure(IllegalStateException("HTTP ${response.statusCode} fetching $customUrl"))
        }
        val parsed = parseAndSanitize(response.bodyBytes.toString(Charsets.UTF_8))
            ?: return Result.failure(IllegalArgumentException("Malformed User-Agent JSON from $customUrl"))
        return Result.success(parsed)
    }

    private suspend fun readBundledPresets(): List<BundledUserAgentItem>? = try {
        val raw = withContext(ioDispatcher) { bundledJsonProvider() }
        parseAndSanitize(raw)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        null
    }

    private fun parseAndSanitize(rawJson: String): List<BundledUserAgentItem>? {
        val element = try {
            json.parseToJsonElement(rawJson)
        } catch (_: Exception) {
            return null
        }
        if (element !is JsonObject || !element.containsKey("user_agents")) {
            return null
        }
        val decoded = try {
            json.decodeFromJsonElement(BundledUserAgentsConfig.serializer(), element)
        } catch (_: Exception) {
            return null
        }
        return decoded.userAgents.mapNotNull { item ->
            val sanitizedTitle = sanitizeHeaderText(item.title)
            val sanitizedUserAgent = sanitizeHeaderText(item.userAgent)
            if (sanitizedTitle.isEmpty() || sanitizedUserAgent.isEmpty()) {
                null
            } else {
                BundledUserAgentItem(title = sanitizedTitle, userAgent = sanitizedUserAgent)
            }
        }
    }

    private fun sanitizeHeaderText(raw: String): String =
        raw.replace(CRLF_REGEX, " ").trim()

    companion object {
        /** Default 7-day periodic sync interval in milliseconds. */
        const val SYNC_INTERVAL_MS: Long = 7L * 24L * 60L * 60L * 1000L

        private val CRLF_REGEX = Regex("[\\r\\n]+")
    }
}
