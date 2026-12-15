package ai.id.vasperalabs.litebox.workers

import ai.id.vasperalabs.litebox.core.database.BlockListRepository
import ai.id.vasperalabs.litebox.core.model.BlockList
import ai.id.vasperalabs.litebox.core.model.BlockListConfigItem
import ai.id.vasperalabs.litebox.core.model.BlockListSource
import ai.id.vasperalabs.litebox.core.model.ContentBlockerConfig
import ai.id.vasperalabs.litebox.core.network.HttpFetcher
import ai.id.vasperalabs.litebox.core.prefs.PrefsRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import uniffi.litebox_core.ParsedHostsResult

/** Bridge abstracting Rust `ContentBlockerEngine` parsing and active host-table replacement. */
interface BlockerEngineBridge {
    /** Parses raw hosts-file text into deduplicated normalized hosts and count. */
    suspend fun parseHostsText(rawHostsText: String): ParsedHostsResult

    /** Atomically replaces active blocked hosts in the in-memory Rust engine. */
    suspend fun replaceBlockedHosts(mergedHostsNewlineSeparated: String)
}

/** Coordinates 7-day Content Blocker catalog reconciliation, host-list fetches, and Rust reload. */
class ContentBlockerSyncCoordinator(
    private val blockListRepository: BlockListRepository,
    private val prefsRepository: PrefsRepository,
    private val httpFetcher: HttpFetcher,
    private val blockerBridge: BlockerEngineBridge,
    private val bundledConfigProvider: () -> String,
    private val clock: () -> Long = System::currentTimeMillis,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    /** Reconciles catalog, fetches enabled blocklists, updates DB, and reloads the Rust engine. */
    suspend fun sync(force: Boolean = false): SyncOutcome {
        val nowMs = clock()
        val lastFetchedMs = prefsRepository.getContentBlockerLastFetchedMs()
        if (!force && isWithinSyncInterval(lastFetchedMs, nowMs, SYNC_INTERVAL_MS)) {
            return SyncOutcome.SkippedFresh
        }

        val catalogResult = syncCatalog()
            ?: return SyncOutcome.Failure("Invalid bundled content-blockers catalog")

        val enabledLists = catalogResult.enabledLists
        val stats = fetchAndStoreEnabledLists(enabledLists)

        if (
            stats.updatedCount > 0 ||
            stats.deletedOrDisabledCount > 0 ||
            catalogResult.catalogDeletedList ||
            enabledLists.isEmpty()
        ) {
            try {
                val mergedHosts = blockListRepository.loadMergedEnabledHosts()
                blockerBridge.replaceBlockedHosts(mergedHosts)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                return SyncOutcome.Failure(
                    stats.fatalError ?: t.message ?: "Failed to reload ContentBlockerEngine",
                )
            }
        }

        if (stats.fatalError != null) {
            return SyncOutcome.Failure(stats.fatalError)
        }

        if (stats.attemptedCount > 0 && stats.networkFailureCount == stats.attemptedCount) {
            return SyncOutcome.Retry("All ${stats.attemptedCount} enabled blocklist fetches failed")
        }
        if (catalogResult.customCatalogFailed && stats.updatedCount == 0) {
            return SyncOutcome.Retry("Custom content-blockers catalog sync failed with 0 lists updated")
        }

        prefsRepository.setContentBlockerLastFetchedMs(clock())
        return SyncOutcome.Success
    }

    /**
     * Reconciles `BUNDLED` rows from `custom_content_blockers_url` or falls back to `bundledConfigProvider`.
     *
     * Returns `null` if the bundled catalog itself failed to read/parse.
     */
    private suspend fun syncCatalog(): CatalogSyncResult? {
        val customUrl = prefsRepository.getCustomContentBlockersUrl()?.trim()?.takeIf { it.isNotEmpty() }
        val customItems = if (customUrl != null) fetchCustomCatalogItems(customUrl) else null
        val customCatalogFailed = customUrl != null && customItems == null
        val items = customItems ?: readBundledCatalogItems() ?: return null

        val beforeEnabledBundledIds = blockListRepository.getEnabledBlockLists()
            .asSequence()
            .filter { it.source == BlockListSource.BUNDLED }
            .mapTo(HashSet()) { it.id }
        blockListRepository.syncBundledConfig(items)
        val enabledLists = blockListRepository.getEnabledBlockLists()
        val afterEnabledBundledIds = enabledLists
            .asSequence()
            .filter { it.source == BlockListSource.BUNDLED }
            .mapTo(HashSet()) { it.id }
        val catalogDeletedList = beforeEnabledBundledIds.any { it !in afterEnabledBundledIds }

        return CatalogSyncResult(
            customCatalogFailed = customCatalogFailed,
            enabledLists = enabledLists,
            catalogDeletedList = catalogDeletedList,
        )
    }

    private suspend fun fetchCustomCatalogItems(customUrl: String): List<BlockListConfigItem>? {
        if (!customUrl.isAllowedHttpsOrLoopbackUrl()) return null
        val result = httpFetcher.fetchBytes(url = customUrl, forceNetwork = true).getOrNull() ?: return null
        if (result.statusCode !in 200..299) return null
        return decodeCatalogItems(result.bodyBytes.toString(Charsets.UTF_8))
    }

    private suspend fun readBundledCatalogItems(): List<BlockListConfigItem>? = try {
        val raw = withContext(ioDispatcher) { bundledConfigProvider() }
        decodeCatalogItems(raw)
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        null
    }

    private fun decodeCatalogItems(rawJson: String): List<BlockListConfigItem>? = try {
        json.decodeFromString(ContentBlockerConfig.serializer(), rawJson).lists
    } catch (_: Exception) {
        null
    }

    private suspend fun fetchAndStoreEnabledLists(enabledLists: List<BlockList>): ListFetchStats {
        var attemptedCount = 0
        var updatedCount = 0
        var deletedOrDisabledCount = 0
        var networkFailureCount = 0

        for (blockList in enabledLists) {
            attemptedCount++
            if (!blockList.sourceUrl.isAllowedHttpsOrLoopbackUrl()) {
                networkFailureCount++
                continue
            }

            val response = httpFetcher.fetchBytes(url = blockList.sourceUrl, forceNetwork = true).getOrNull()
            if (response == null) {
                networkFailureCount++
                continue
            }

            when (response.statusCode) {
                404, 410 -> {
                    if (blockList.source == BlockListSource.USER) {
                        blockListRepository.setEnabled(blockList.id, enabled = false)
                    } else {
                        blockListRepository.deleteBundledById(blockList.id)
                    }
                    deletedOrDisabledCount++
                }

                in 200..299 -> {
                    val parsed = try {
                        blockerBridge.parseHostsText(response.bodyBytes.toString(Charsets.UTF_8))
                    } catch (e: CancellationException) {
                        throw e
                    } catch (t: Throwable) {
                        return ListFetchStats(
                            attemptedCount = attemptedCount,
                            updatedCount = updatedCount,
                            deletedOrDisabledCount = deletedOrDisabledCount,
                            networkFailureCount = networkFailureCount,
                            fatalError = "ContentBlockerEngine parseHostsText failed: ${
                                t.message ?: t::class.simpleName ?: "unknown error"
                            }",
                        )
                    }
                    if (
                        blockList.source == BlockListSource.USER &&
                        response.finalUrl != blockList.sourceUrl &&
                        response.finalUrl.isAllowedHttpsOrLoopbackUrl()
                    ) {
                        blockListRepository.updateUserRedirectUrl(blockList.id, response.finalUrl)
                    }
                    blockListRepository.updateHosts(
                        id = blockList.id,
                        hostCount = parsed.hostCount.toLong(),
                        hostsNewlineJoined = parsed.hostsNewlineJoined,
                        updatedAtMs = clock(),
                    )
                    updatedCount++
                }

                else -> {
                    networkFailureCount++
                }
            }
        }

        return ListFetchStats(
            attemptedCount = attemptedCount,
            updatedCount = updatedCount,
            deletedOrDisabledCount = deletedOrDisabledCount,
            networkFailureCount = networkFailureCount,
        )
    }

    private data class CatalogSyncResult(
        val customCatalogFailed: Boolean,
        val enabledLists: List<BlockList>,
        val catalogDeletedList: Boolean,
    )

    private data class ListFetchStats(
        val attemptedCount: Int,
        val updatedCount: Int,
        val deletedOrDisabledCount: Int,
        val networkFailureCount: Int,
        val fatalError: String? = null,
    )

    companion object {
        /** Default 7-day periodic sync interval in milliseconds. */
        const val SYNC_INTERVAL_MS: Long = 7L * 24L * 60L * 60L * 1000L
    }
}
