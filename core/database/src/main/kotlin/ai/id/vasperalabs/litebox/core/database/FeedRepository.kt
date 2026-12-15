package ai.id.vasperalabs.litebox.core.database

import ai.id.vasperalabs.litebox.core.database.litebox.Entry as DbEntry
import ai.id.vasperalabs.litebox.core.database.litebox.GetEnabledEndpointsByRole
import ai.id.vasperalabs.litebox.core.database.litebox.LiteBoxDatabase
import ai.id.vasperalabs.litebox.core.model.CoreWebViewSettings
import ai.id.vasperalabs.litebox.core.model.EnabledEndpoint
import ai.id.vasperalabs.litebox.core.model.EndpointRole
import ai.id.vasperalabs.litebox.core.model.FeedEntry
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Repository managing RSS/Atom feed entries, CSS monitor entries, and notification lifecycle state. */
class FeedRepository(
    private val database: LiteBoxDatabase,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val entryQueries get() = database.entryQueries
    private val liteAppQueries get() = database.liteAppQueries

    /** Returns enabled endpoints matching [role] joined with owning Lite-App metadata. */
    suspend fun getEnabledEndpoints(role: EndpointRole): List<EnabledEndpoint> = withContext(ioDispatcher) {
        liteAppQueries.getEnabledEndpointsByRole(role).executeAsList().map { it.toDomain() }
    }

    /** Returns existing non-null entry titles for [feedSourceUrl] ordered most recent first. */
    suspend fun getExistingTitlesForFeed(feedSourceUrl: String): List<String> = withContext(ioDispatcher) {
        entryQueries.getRecentTitlesForFeed(feedSourceUrl).executeAsList()
    }

    /** Returns persisted entries for [feedSourceUrl] ordered by insertion id ascending. */
    suspend fun getEntriesForFeed(feedSourceUrl: String): List<FeedEntry> = withContext(ioDispatcher) {
        entryQueries.getEntriesForFeed(feedSourceUrl).executeAsList().map { it.toDomain() }
    }

    /** Returns all unacknowledged feed entries ordered by insertion id ascending. */
    suspend fun getUnacknowledgedEntries(): List<FeedEntry> = withContext(ioDispatcher) {
        entryQueries.getUnacknowledgedEntries().executeAsList().map { it.toDomain() }
    }

    /** Returns the number of currently unacknowledged feed entries. */
    suspend fun countUnacknowledgedEntries(): Int = withContext(ioDispatcher) {
        entryQueries.countUnacknowledgedEntries().executeAsOne().toInt()
    }

    /** Inserts [entries] under [feedSourceUrl] and returns persisted copies with assigned IDs. */
    suspend fun insertEntries(
        feedSourceUrl: String,
        entries: List<FeedEntry>,
    ): List<FeedEntry> = withContext(ioDispatcher) {
        if (entries.isEmpty()) return@withContext emptyList()
        database.transactionWithResult {
            entries.map { entry ->
                entryQueries.insertEntry(
                    title = entry.title,
                    description = entry.description,
                    url = entry.url,
                    imageUrl = entry.imageUrl,
                    notificationId = entry.notificationId,
                    publishedAtMs = entry.publishedAtMs,
                    notifiedAtMs = entry.notifiedAtMs,
                    acknowledgedAtMs = entry.acknowledgedAtMs,
                    feedSourceUrl = feedSourceUrl,
                )
                val rowId = entryQueries.lastInsertRowId().executeAsOne()
                val effectiveNotificationId = entry.notificationId ?: rowId
                if (entry.notificationId == null) {
                    entryQueries.updateNotificationId(effectiveNotificationId, rowId)
                }
                entry.copy(
                    id = rowId,
                    notificationId = effectiveNotificationId,
                    feedSourceUrl = feedSourceUrl,
                )
            }
        }
    }

    /** Stamps [notifiedAtMs] on all [entryIds] (no-op when [entryIds] is empty). */
    suspend fun markNotified(entryIds: Collection<Long>, notifiedAtMs: Long) {
        withContext(ioDispatcher) {
            if (entryIds.isEmpty()) return@withContext
            database.transaction {
                entryIds.chunked(SQLITE_IN_CLAUSE_BATCH).forEach { batch ->
                    entryQueries.markNotified(notifiedAtMs = notifiedAtMs, entryIds = batch)
                }
            }
        }
    }

    /** Stamps [acknowledgedAtMs] on all [entryIds] (no-op when [entryIds] is empty). */
    suspend fun markAcknowledged(entryIds: Collection<Long>, acknowledgedAtMs: Long) {
        withContext(ioDispatcher) {
            if (entryIds.isEmpty()) return@withContext
            database.transaction {
                entryIds.chunked(SQLITE_IN_CLAUSE_BATCH).forEach { batch ->
                    entryQueries.markAcknowledgedByIds(acknowledgedAtMs = acknowledgedAtMs, entryIds = batch)
                }
            }
        }
    }

    /** Marks all currently unacknowledged feed entries as acknowledged at [acknowledgedAtMs]. */
    suspend fun markAllAcknowledged(acknowledgedAtMs: Long) {
        withContext(ioDispatcher) {
            entryQueries.markAllAcknowledged(acknowledgedAtMs)
        }
    }

    /** Deletes notified and unnotified entries whose relevant timestamp precedes [cutoffMs]. */
    suspend fun pruneOlderThan(cutoffMs: Long) {
        withContext(ioDispatcher) {
            entryQueries.pruneOlderThan(cutoffMs)
        }
    }

    /** Shared constants for [FeedRepository]. */
    companion object {
        /** Default 14-day feed entry retention period in milliseconds. */
        const val DEFAULT_RETENTION_MS: Long = 1_209_600_000L
        private const val SQLITE_IN_CLAUSE_BATCH: Int = 500
    }
}

private fun GetEnabledEndpointsByRole.toDomain(): EnabledEndpoint = EnabledEndpoint(
    endpointId = endpointId,
    liteAppKey = liteAppKey,
    role = role,
    url = url,
    selector = selector,
    endpointName = endpointName,
    liteAppName = liteAppName,
    startUrl = startUrl,
    themeColorHex = themeColorHex,
    liteAppSettings = liteAppSettings ?: CoreWebViewSettings(),
    liteAppSandbox = liteAppSandbox,
)

private fun DbEntry.toDomain(): FeedEntry = FeedEntry(
    id = _id,
    title = title,
    description = description,
    url = url,
    imageUrl = imageUrl,
    notificationId = notificationId,
    publishedAtMs = publishedAtMs,
    notifiedAtMs = notifiedAtMs,
    acknowledgedAtMs = acknowledgedAtMs,
    feedSourceUrl = feedSourceUrl,
)
