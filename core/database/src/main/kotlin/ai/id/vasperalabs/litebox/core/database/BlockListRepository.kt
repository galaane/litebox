package ai.id.vasperalabs.litebox.core.database

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import ai.id.vasperalabs.litebox.core.database.blocker.ContentBlockerDatabase
import ai.id.vasperalabs.litebox.core.database.blocker.GetAllBlockLists
import ai.id.vasperalabs.litebox.core.database.blocker.GetBySourceUrl
import ai.id.vasperalabs.litebox.core.database.blocker.GetEnabledBlockLists
import ai.id.vasperalabs.litebox.core.model.BlockList
import ai.id.vasperalabs.litebox.core.model.BlockListConfigItem
import ai.id.vasperalabs.litebox.core.model.BlockListSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/** Repository managing `content-blocker.db` blocklist catalogs and chunked host-blob reads. */
class BlockListRepository(
    private val database: ContentBlockerDatabase,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val queries get() = database.blockListQueries

    /** Emits all configured blocklist metadata rows ordered by id. */
    fun observeAllBlockLists(): Flow<List<BlockList>> =
        queries.getAllBlockLists()
            .asFlow()
            .mapToList(ioDispatcher)
            .map { rows -> rows.map { it.toDomain() } }

    /** Returns all configured blocklist metadata rows ordered by id. */
    suspend fun getAllBlockLists(): List<BlockList> = withContext(ioDispatcher) {
        queries.getAllBlockLists().executeAsList().map { it.toDomain() }
    }

    /** Returns only enabled blocklist metadata rows ordered by id. */
    suspend fun getEnabledBlockLists(): List<BlockList> = withContext(ioDispatcher) {
        queries.getEnabledBlockLists().executeAsList().map { it.toDomain() }
    }

    /** Reconciles `BUNDLED` blocklists against [configs] while preserving `USER` blocklists and enabled toggles. */
    suspend fun syncBundledConfig(configs: List<BlockListConfigItem>) {
        withContext(ioDispatcher) {
            val validConfigs = configs.mapNotNull { item ->
                val url = item.url?.trim()?.takeIf { it.isNotEmpty() } ?: return@mapNotNull null
                val name = item.name?.trim()?.takeIf { it.isNotEmpty() } ?: url
                Triple(name, url, item.enabled)
            }.distinctBy { it.second }
            val bundledUrls = validConfigs.mapTo(HashSet(validConfigs.size)) { it.second }

            database.transaction {
                val existing = queries.getAllBlockLists().executeAsList()
                for ((name, url, enabled) in validConfigs) {
                    val match = queries.getBySourceUrl(url).executeAsOneOrNull()
                    if (match == null) {
                        queries.insertIgnore(
                            name = name,
                            sourceUrl = url,
                            enabled = if (enabled) 1L else 0L,
                            updatedAtMs = null,
                            hostCount = null,
                            source = BlockListSource.BUNDLED,
                        )
                    } else if (match.source == null) {
                        queries.backfillNullSource(source = BlockListSource.BUNDLED, id = match._id)
                        queries.updateBundledName(name = name, id = match._id)
                    } else if (match.source == BlockListSource.BUNDLED) {
                        queries.updateBundledName(name = name, id = match._id)
                    }
                }

                for (row in existing) {
                    if (row.source == BlockListSource.BUNDLED && row.sourceUrl !in bundledUrls) {
                        queries.deleteByIdAndSource(id = row._id, source = BlockListSource.BUNDLED)
                    }
                }
            }
        }
    }

    /** Inserts a new `USER` blocklist if [sourceUrl] is unique and non-blank, returning the created [BlockList] or `null`. */
    suspend fun addUserBlockList(name: String, sourceUrl: String): BlockList? = withContext(ioDispatcher) {
        val trimmedUrl = sourceUrl.trim()
        if (trimmedUrl.isEmpty()) return@withContext null
        val trimmedName = name.trim().ifEmpty { trimmedUrl }

        database.transactionWithResult {
            if (queries.getBySourceUrl(trimmedUrl).executeAsOneOrNull() != null) {
                return@transactionWithResult null
            }
            queries.insertIgnore(
                name = trimmedName,
                sourceUrl = trimmedUrl,
                enabled = 1L,
                updatedAtMs = null,
                hostCount = null,
                source = BlockListSource.USER,
            )
            queries.getBySourceUrl(trimmedUrl).executeAsOneOrNull()?.toDomain()
        }
    }

    /** Updates parsed host count, newline-joined hosts payload, and fetch timestamp for blocklist [id]. */
    suspend fun updateHosts(
        id: Long,
        hostCount: Long,
        hostsNewlineJoined: String,
        updatedAtMs: Long,
    ) {
        withContext(ioDispatcher) {
            queries.updateHosts(
                hostCount = hostCount,
                hosts = hostsNewlineJoined,
                updatedAtMs = updatedAtMs,
                id = id,
            )
        }
    }

    /** Updates `sourceUrl` on a `USER` blocklist [id] when [newSourceUrl] does not collide with another row. */
    suspend fun updateUserRedirectUrl(id: Long, newSourceUrl: String) {
        withContext(ioDispatcher) {
            val trimmedUrl = newSourceUrl.trim()
            if (trimmedUrl.isEmpty()) return@withContext
            queries.updateUserRedirectUrl(newSourceUrl = trimmedUrl, id = id)
        }
    }

    /** Toggles whether blocklist [id] contributes to active host blocking. */
    suspend fun setEnabled(id: Long, enabled: Boolean) {
        withContext(ioDispatcher) {
            queries.setEnabled(enabled = if (enabled) 1L else 0L, id = id)
        }
    }

    /** Deletes blocklist [id] regardless of source. */
    suspend fun deleteById(id: Long) {
        withContext(ioDispatcher) {
            queries.deleteById(id)
        }
    }

    /** Deletes blocklist [id] only if its source is `BUNDLED`. */
    suspend fun deleteBundledById(id: Long) {
        withContext(ioDispatcher) {
            queries.deleteByIdAndSource(id = id, source = BlockListSource.BUNDLED)
        }
    }

    /** Reassembles enabled blocklist `hosts` blobs in a consistent read transaction via 1-based [HOSTS_CHUNK_SIZE]-char `SUBSTR` reads. */
    suspend fun loadMergedEnabledHosts(): String = withContext(ioDispatcher) {
        database.transactionWithResult {
            val enabledIds = queries.getEnabledBlockListIds().executeAsList()
            if (enabledIds.isEmpty()) return@transactionWithResult ""

            val merged = StringBuilder()
            for (id in enabledIds) {
                val length = queries.getBlockListHostsLength(id).executeAsOneOrNull() ?: 0L
                if (length <= 0L) continue

                val beforeListLength = merged.length
                var isFirstNonEmptyChunk = true
                var hasNonWhitespace = false
                var offset = 1L
                while (offset <= length) {
                    val chunk = queries.getBlockListHostsChunk(
                        offset = offset.toString(),
                        chunkSize = HOSTS_CHUNK_SIZE.toString(),
                        id = id,
                    ).executeAsOneOrNull()?.chunk
                    if (!chunk.isNullOrEmpty()) {
                        if (!hasNonWhitespace && chunk.any { !it.isWhitespace() }) {
                            hasNonWhitespace = true
                        }
                        if (isFirstNonEmptyChunk) {
                            if (beforeListLength > 0 && merged[beforeListLength - 1] != '\n' && chunk[0] != '\n') {
                                merged.append('\n')
                            }
                            isFirstNonEmptyChunk = false
                        }
                        merged.append(chunk)
                    }
                    offset += HOSTS_CHUNK_SIZE
                }
                if (!hasNonWhitespace) {
                    merged.setLength(beforeListLength)
                }
            }
            merged.toString()
        }
    }

    /** Shared constants for [BlockListRepository]. */
    companion object {
        /** Maximum SQLite `SUBSTR` character span per row query to stay below Android's 2 MB `CursorWindow` limit. */
        const val HOSTS_CHUNK_SIZE: Long = 1_000_000L
    }
}

private fun GetAllBlockLists.toDomain(): BlockList = toBlockList(_id, name, sourceUrl, enabled, updatedAtMs, hostCount, source)

private fun GetEnabledBlockLists.toDomain(): BlockList = toBlockList(_id, name, sourceUrl, enabled, updatedAtMs, hostCount, source)

private fun GetBySourceUrl.toDomain(): BlockList = toBlockList(_id, name, sourceUrl, enabled, updatedAtMs, hostCount, source)

private fun toBlockList(
    id: Long,
    name: String,
    sourceUrl: String,
    enabled: Long?,
    updatedAtMs: Long?,
    hostCount: Long?,
    source: BlockListSource?,
): BlockList = BlockList(
    id = id,
    name = name,
    sourceUrl = sourceUrl,
    enabled = (enabled ?: 1L) != 0L,
    updatedAtMs = updatedAtMs,
    hostCount = hostCount,
    source = source,
)
