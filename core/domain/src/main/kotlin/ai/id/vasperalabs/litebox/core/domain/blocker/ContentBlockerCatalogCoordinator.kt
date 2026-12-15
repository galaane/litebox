package ai.id.vasperalabs.litebox.core.domain.blocker

import ai.id.vasperalabs.litebox.core.domain.runCancellableCatching
import ai.id.vasperalabs.litebox.core.database.BlockListRepository
import ai.id.vasperalabs.litebox.core.model.BlockList
import ai.id.vasperalabs.litebox.core.model.BlockListSource
import ai.id.vasperalabs.litebox.core.model.LiteAppValidators
import ai.id.vasperalabs.litebox.core.network.HttpFetcher
import ai.id.vasperalabs.litebox.core.prefs.PrefsRepository
import java.net.URI
import java.net.URISyntaxException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import uniffi.litebox_core.ParsedHostsResult
import kotlin.coroutines.coroutineContext

/** Hydrated snapshot of `content-blocker.db` catalogs, counts, and sync metadata. */
data class ContentBlockerCatalogSnapshot(
    val blockLists: List<BlockList>,
    val blockedHostCount: Long,
    val lastFetchedMs: Long,
    val customCatalogUrl: String?,
    val hydrateError: Throwable? = null,
)

/** Validated custom blocklist name + source URL ready for network fetch. */
data class ValidatedBlockListInput(
    val name: String,
    val sourceUrl: String,
)

/** Validation result for [ContentBlockerCatalogCoordinator.validateAddInput]. */
sealed interface AddBlockListValidation {
    data class Valid(val input: ValidatedBlockListInput) : AddBlockListValidation
    data object InvalidUrl : AddBlockListValidation
    data object HttpsOrLoopbackRequired : AddBlockListValidation
    data object NameTooLong : AddBlockListValidation
    data object Duplicate : AddBlockListValidation
}

/** Typed outcome for [ContentBlockerCatalogCoordinator.fetchParseAndCommitAdd]. */
sealed interface AddBlockListOutcome {
    data object Cancelled : AddBlockListOutcome
    data object Duplicate : AddBlockListOutcome
    data object HttpsOrLoopbackRequired : AddBlockListOutcome
    data object EmptyHosts : AddBlockListOutcome
    data class FetchFailed(
        val cause: Throwable? = null,
        val httpStatusCode: Int? = null,
    ) : AddBlockListOutcome
    data class ParseFailed(val cause: Throwable) : AddBlockListOutcome
    data class CommitFailed(val cause: Throwable) : AddBlockListOutcome
    data class Committed(
        val created: BlockList,
        val blockLists: List<BlockList>,
        val blockedHostCount: Long,
        val reloadResult: Result<Unit>,
    ) : AddBlockListOutcome
}

/** Snapshot returned after toggling a blocklist or reloading the engine. */
data class BlockListReloadSnapshot(
    val blockLists: List<BlockList>,
    val blockedHostCount: Long,
    val reloadResult: Result<Unit>,
)

/** Outcome of [ContentBlockerCatalogCoordinator.deleteUserListAndReload]. */
sealed interface DeleteBlockListOutcome {
    data object NotDeleted : DeleteBlockListOutcome
    data class Deleted(
        val deleted: BlockList,
        val blockLists: List<BlockList>,
        val blockedHostCount: Long,
        val reloadResult: Result<Unit>,
    ) : DeleteBlockListOutcome
}

/** Snapshot returned by [ContentBlockerCatalogCoordinator.syncAndSnapshot]. */
data class BlockListSyncOutcome(
    val syncResult: Result<Unit>,
    val blockLists: List<BlockList>,
    val blockedHostCount: Long,
    val lastFetchedMs: Long,
    val customCatalogUrl: String?,
)

/**
 * Shared Content Blocker catalog coordinator unifying validation, HTTP fetch, Rust hosts parsing,
 * serialized DB commit with [NonCancellable] orphan-row rollback, toggle/delete, and catalog sync.
 */
class ContentBlockerCatalogCoordinator(
    private val blockListRepository: BlockListRepository,
    private val prefsRepository: PrefsRepository,
    private val httpFetcher: HttpFetcher,
    private val parseHostsTextFn: suspend (String) -> ParsedHostsResult,
    private val seedBundledBlockListsIfEmptyFn: suspend () -> Unit,
    private val ensureContentBlockerHydratedFn: suspend () -> Result<Unit>,
    private val reloadContentBlockerEngineFn: suspend () -> Result<Unit>,
    private val blockedHostCountFn: suspend () -> Long,
    private val syncContentBlockersFn: suspend () -> Result<Unit>,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val clock: () -> Long = { System.currentTimeMillis() },
) {
    /** Seeds bundled lists if empty, hydrates engine snapshot, and reads current DB metrics. */
    suspend fun loadHydratedSnapshot(
        fallbackHostCount: Long = 0L,
    ): ContentBlockerCatalogSnapshot = withContext(ioDispatcher) {
        if (blockListRepository.getAllBlockLists().isEmpty()) {
            seedBundledBlockListsIfEmptyFn()
        }
        val hydrateResult = runCancellableCatching { ensureContentBlockerHydratedFn() }
            .fold(onSuccess = { it }, onFailure = { Result.failure(it) })
        val lists = blockListRepository.getAllBlockLists()
        val count = runCancellableCatching { blockedHostCountFn() }
            .getOrDefault(fallbackHostCount)
        val lastFetched = prefsRepository.getContentBlockerLastFetchedMs()
        val customUrl = prefsRepository.getCustomContentBlockersUrl()
        ContentBlockerCatalogSnapshot(
            blockLists = lists,
            blockedHostCount = count,
            lastFetchedMs = lastFetched,
            customCatalogUrl = customUrl,
            hydrateError = hydrateResult.exceptionOrNull(),
        )
    }

    /** Validates custom blocklist [rawUrl], [rawName], and duplicate `sourceUrl` against [existingLists]. */
    fun validateAddInput(
        rawName: String,
        rawUrl: String,
        existingLists: List<BlockList>,
    ): AddBlockListValidation {
        val trimmedUrl = rawUrl.trim()
        if (!LiteAppValidators.isNavigableStartUrl(trimmedUrl)) {
            return AddBlockListValidation.InvalidUrl
        }
        if (!LiteAppValidators.isAllowedHttpsOrLoopbackUrl(trimmedUrl)) {
            return AddBlockListValidation.HttpsOrLoopbackRequired
        }
        if (existingLists.any { it.sourceUrl == trimmedUrl }) {
            return AddBlockListValidation.Duplicate
        }
        val trimmedName = rawName.trim()
        if (trimmedName.length > MAX_BLOCKLIST_NAME_LENGTH) {
            return AddBlockListValidation.NameTooLong
        }
        val resolvedName = trimmedName.ifEmpty { deriveHostFallback(trimmedUrl) }
        return AddBlockListValidation.Valid(
            ValidatedBlockListInput(
                name = resolvedName,
                sourceUrl = trimmedUrl,
            ),
        )
    }

    /**
     * Fetches, parses, and atomically commits a validated custom blocklist inside caller's serialized write queue.
     *
     * Guarantees zero `NULL`-hosts orphan rows by rolling back via `NonCancellable` `deleteById` if
     * cancelled or failing after [BlockListRepository.addUserBlockList] succeeds.
     */
    suspend fun fetchParseAndCommitAdd(
        validated: ValidatedBlockListInput,
        isCancelled: () -> Boolean,
        markCancelled: () -> Unit,
        enqueueWrite: (suspend () -> Unit) -> Unit,
        fallbackHostCount: Long,
        onUnexpectedWriteFailure: (() -> Unit)? = null,
    ): AddBlockListOutcome {
        val response = httpFetcher.fetchBytes(
            url = validated.sourceUrl,
            forceNetwork = true,
            maxBytes = HttpFetcher.DEFAULT_MAX_BYTES,
        ).getOrElse { error ->
            if (error is CancellationException) throw error
            return AddBlockListOutcome.FetchFailed(cause = error)
        }

        if (response.statusCode !in 200..299) {
            return AddBlockListOutcome.FetchFailed(httpStatusCode = response.statusCode)
        }

        val finalUrl = response.finalUrl.trim()
        if (!LiteAppValidators.isAllowedHttpsOrLoopbackUrl(finalUrl)) {
            return AddBlockListOutcome.HttpsOrLoopbackRequired
        }

        val existingLists = withContext(ioDispatcher) { blockListRepository.getAllBlockLists() }
        if (existingLists.any { it.sourceUrl == finalUrl || it.sourceUrl == validated.sourceUrl }) {
            return AddBlockListOutcome.Duplicate
        }

        val parsed = try {
            withContext(defaultDispatcher) {
                val rawHostsText = response.bodyBytes.toString(Charsets.UTF_8)
                parseHostsTextFn(rawHostsText)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            return AddBlockListOutcome.ParseFailed(e)
        }

        if (parsed.hostCount == 0uL || parsed.hostsNewlineJoined.isBlank()) {
            return AddBlockListOutcome.EmptyHosts
        }

        coroutineContext.ensureActive()
        return commitValidatedBlockList(
            name = validated.name,
            requestedSourceUrl = validated.sourceUrl,
            finalSourceUrl = finalUrl,
            parsedHosts = parsed,
            isCancelled = isCancelled,
            markCancelled = markCancelled,
            enqueueWrite = enqueueWrite,
            fallbackHostCount = fallbackHostCount,
            onUnexpectedWriteFailure = onUnexpectedWriteFailure,
        )
    }

    /** Updates [BlockList.enabled] and reloads both engine and DB blocklist snapshot. */
    suspend fun setEnabledAndReload(
        id: Long,
        enabled: Boolean,
        fallbackHostCount: Long,
    ): BlockListReloadSnapshot {
        blockListRepository.setEnabled(id, enabled)
        return reloadEngineAndSnapshot(fallbackHostCount)
    }

    /** Deletes a `USER`-sourced blocklist [id] if present and reloads engine + DB metrics. */
    suspend fun deleteUserListAndReload(
        id: Long,
        fallbackHostCount: Long,
    ): DeleteBlockListOutcome {
        val dbRow = blockListRepository.getAllBlockLists().firstOrNull { it.id == id }
            ?: return DeleteBlockListOutcome.NotDeleted
        if (dbRow.source != BlockListSource.USER) {
            return DeleteBlockListOutcome.NotDeleted
        }
        blockListRepository.deleteById(dbRow.id)
        val snapshot = reloadEngineAndSnapshot(fallbackHostCount)
        return DeleteBlockListOutcome.Deleted(
            deleted = dbRow,
            blockLists = snapshot.blockLists,
            blockedHostCount = snapshot.blockedHostCount,
            reloadResult = snapshot.reloadResult,
        )
    }

    /** Runs full blocklist sync on [ioDispatcher] and reads updated DB lists/counts/timestamps. */
    suspend fun syncAndSnapshot(fallbackHostCount: Long): BlockListSyncOutcome {
        val syncResult = runCancellableCatching {
            withContext(ioDispatcher) { syncContentBlockersFn() }
        }.fold(onSuccess = { it }, onFailure = { Result.failure(it) })
        return withContext(ioDispatcher) {
            val lists = blockListRepository.getAllBlockLists()
            val count = runCancellableCatching { blockedHostCountFn() }
                .getOrDefault(fallbackHostCount)
            val lastFetched = prefsRepository.getContentBlockerLastFetchedMs()
            val customUrl = prefsRepository.getCustomContentBlockersUrl()
            BlockListSyncOutcome(
                syncResult = syncResult,
                blockLists = lists,
                blockedHostCount = count,
                lastFetchedMs = lastFetched,
                customCatalogUrl = customUrl,
            )
        }
    }

    /** Reloads content blocker engine and reads updated DB blocklists + host count. */
    suspend fun reloadEngineAndSnapshot(fallbackHostCount: Long): BlockListReloadSnapshot {
        val reloadResult = runCancellableCatching {
            withContext(ioDispatcher) { reloadContentBlockerEngineFn() }
        }.fold(onSuccess = { it }, onFailure = { Result.failure(it) })
        val updatedLists = withContext(ioDispatcher) { blockListRepository.getAllBlockLists() }
        val updatedCount = runCancellableCatching {
            withContext(ioDispatcher) { blockedHostCountFn() }
        }.getOrDefault(fallbackHostCount)
        return BlockListReloadSnapshot(
            blockLists = updatedLists,
            blockedHostCount = updatedCount,
            reloadResult = reloadResult,
        )
    }

    private suspend fun commitValidatedBlockList(
        name: String,
        requestedSourceUrl: String,
        finalSourceUrl: String,
        parsedHosts: ParsedHostsResult,
        isCancelled: () -> Boolean,
        markCancelled: () -> Unit,
        enqueueWrite: (suspend () -> Unit) -> Unit,
        fallbackHostCount: Long,
        onUnexpectedWriteFailure: (() -> Unit)?,
    ): AddBlockListOutcome {
        val outcomeDeferred = CompletableDeferred<AddBlockListOutcome>()
        enqueueWrite {
            var completed = false
            try {
                if (isCancelled()) {
                    outcomeDeferred.complete(AddBlockListOutcome.Cancelled)
                    completed = true
                    return@enqueueWrite
                }

                val existingLists = try {
                    blockListRepository.getAllBlockLists()
                } catch (ce: CancellationException) {
                    outcomeDeferred.complete(AddBlockListOutcome.Cancelled)
                    completed = true
                    throw ce
                } catch (e: Exception) {
                    outcomeDeferred.complete(AddBlockListOutcome.CommitFailed(e))
                    completed = true
                    onUnexpectedWriteFailure?.invoke()
                    return@enqueueWrite
                }

                if (existingLists.any { it.sourceUrl == finalSourceUrl || it.sourceUrl == requestedSourceUrl }) {
                    outcomeDeferred.complete(AddBlockListOutcome.Duplicate)
                    completed = true
                    return@enqueueWrite
                }

                val inserted = try {
                    blockListRepository.addUserBlockList(
                        name = name,
                        sourceUrl = finalSourceUrl,
                    )
                } catch (ce: CancellationException) {
                    outcomeDeferred.complete(AddBlockListOutcome.Cancelled)
                    completed = true
                    throw ce
                } catch (e: Exception) {
                    outcomeDeferred.complete(AddBlockListOutcome.CommitFailed(e))
                    completed = true
                    onUnexpectedWriteFailure?.invoke()
                    return@enqueueWrite
                } ?: run {
                    outcomeDeferred.complete(AddBlockListOutcome.Duplicate)
                    completed = true
                    return@enqueueWrite
                }

                // Roll back any newly inserted row via NonCancellable deleteById so zero NULL-hosts rows leak.
                if (isCancelled()) {
                    rollbackInsertedBlockList(inserted.id)
                    outcomeDeferred.complete(AddBlockListOutcome.Cancelled)
                    completed = true
                    return@enqueueWrite
                }

                try {
                    blockListRepository.updateHosts(
                        id = inserted.id,
                        hostCount = parsedHosts.hostCount.toLong(),
                        hostsNewlineJoined = parsedHosts.hostsNewlineJoined,
                        updatedAtMs = clock(),
                    )
                } catch (ce: CancellationException) {
                    rollbackInsertedBlockList(inserted.id)
                    outcomeDeferred.complete(AddBlockListOutcome.Cancelled)
                    completed = true
                    throw ce
                } catch (e: Exception) {
                    rollbackInsertedBlockList(inserted.id)
                    outcomeDeferred.complete(AddBlockListOutcome.CommitFailed(e))
                    completed = true
                    onUnexpectedWriteFailure?.invoke()
                    return@enqueueWrite
                } catch (t: Throwable) {
                    rollbackInsertedBlockList(inserted.id)
                    throw t
                }

                val reloadSnapshot = try {
                    reloadEngineAndSnapshot(fallbackHostCount)
                } catch (ce: CancellationException) {
                    outcomeDeferred.complete(AddBlockListOutcome.Cancelled)
                    completed = true
                    throw ce
                } catch (e: Exception) {
                    outcomeDeferred.complete(AddBlockListOutcome.CommitFailed(e))
                    completed = true
                    onUnexpectedWriteFailure?.invoke()
                    return@enqueueWrite
                }

                outcomeDeferred.complete(
                    AddBlockListOutcome.Committed(
                        created = inserted,
                        blockLists = reloadSnapshot.blockLists,
                        blockedHostCount = reloadSnapshot.blockedHostCount,
                        reloadResult = reloadSnapshot.reloadResult,
                    ),
                )
                completed = true
            } finally {
                if (!completed) {
                    outcomeDeferred.complete(AddBlockListOutcome.Cancelled)
                }
            }
        }

        return try {
            outcomeDeferred.await()
        } catch (ce: CancellationException) {
            markCancelled()
            throw ce
        }
    }

    private suspend fun rollbackInsertedBlockList(id: Long) {
        withContext(NonCancellable + ioDispatcher) {
            runCatching { blockListRepository.deleteById(id) }
        }
    }

    private fun deriveHostFallback(url: String): String {
        val host = try {
            URI(url).host?.removePrefix("[")?.removeSuffix("]")
        } catch (_: URISyntaxException) {
            null
        }
        return host?.takeIf { it.isNotBlank() } ?: url
    }

    companion object {
        const val MAX_BLOCKLIST_NAME_LENGTH: Int = 128
    }
}
