package ai.id.vasperalabs.litebox.feature.admin.settings

import ai.id.vasperalabs.litebox.core.database.BlockListRepository
import ai.id.vasperalabs.litebox.core.domain.blocker.AddBlockListOutcome
import ai.id.vasperalabs.litebox.core.domain.blocker.AddBlockListValidation
import ai.id.vasperalabs.litebox.core.domain.blocker.ContentBlockerCatalogCoordinator
import ai.id.vasperalabs.litebox.core.domain.blocker.DeleteBlockListOutcome
import ai.id.vasperalabs.litebox.core.domain.runCancellableCatching
import ai.id.vasperalabs.litebox.core.model.BlockList
import ai.id.vasperalabs.litebox.core.model.BlockListSource
import ai.id.vasperalabs.litebox.core.network.HttpFetcher
import ai.id.vasperalabs.litebox.core.prefs.PrefsRepository
import ai.id.vasperalabs.litebox.feature.admin.AdminToastKey
import ai.id.vasperalabs.litebox.feature.admin.create.AdminUrlValidators
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import uniffi.litebox_core.ParsedHostsResult
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext

/**
 * Coordinates global Content Blocker catalog hydration, custom host-list validation/import,
 * toggle/deletion, engine reloads, and custom catalog URL persistence via `:core:domain`.
 */
internal class GlobalContentBlockerCoordinator(
    private val scope: CoroutineScope,
    private val blockListRepository: BlockListRepository,
    private val prefsRepository: PrefsRepository,
    httpFetcher: HttpFetcher,
    parseHostsTextFn: suspend (String) -> ParsedHostsResult,
    seedBundledBlockListsIfEmptyFn: suspend () -> Unit,
    ensureContentBlockerHydratedFn: suspend () -> Result<Unit>,
    reloadContentBlockerEngineFn: suspend () -> Result<Unit>,
    blockedHostCountFn: suspend () -> Long,
    syncContentBlockersFn: suspend () -> Result<Unit>,
    ioDispatcher: CoroutineDispatcher,
    defaultDispatcher: CoroutineDispatcher,
    clock: () -> Long,
    private val state: MutableStateFlow<GlobalSettingsUiState>,
    private val emitEffect: (GlobalSettingsEffect) -> Unit,
    private val bumpMutation: () -> Unit,
    private val enqueuePersistenceWrite: (suspend () -> Unit) -> Unit,
    private val awaitPendingPersistenceWrites: suspend () -> Unit,
    private val reloadLatestPrefsIntoState: suspend () -> Unit,
) {
    private val catalogCoordinator = ContentBlockerCatalogCoordinator(
        blockListRepository = blockListRepository,
        prefsRepository = prefsRepository,
        httpFetcher = httpFetcher,
        parseHostsTextFn = parseHostsTextFn,
        seedBundledBlockListsIfEmptyFn = seedBundledBlockListsIfEmptyFn,
        ensureContentBlockerHydratedFn = ensureContentBlockerHydratedFn,
        reloadContentBlockerEngineFn = reloadContentBlockerEngineFn,
        blockedHostCountFn = blockedHostCountFn,
        syncContentBlockersFn = syncContentBlockersFn,
        ioDispatcher = ioDispatcher,
        defaultDispatcher = defaultDispatcher,
        clock = clock,
    )

    private var contentBlockerEnterJob: Job? = null
    private var addBlockListJob: Job? = null
    private var addBlockListCancelFlag: AtomicBoolean? = null
    private var syncBlockListJob: Job? = null

    fun isMutationOrSyncActive(): Boolean =
        syncBlockListJob?.isActive == true || addBlockListJob?.isActive == true

    fun cancelAddBlockListIfActive() {
        addBlockListCancelFlag?.set(true)
        addBlockListCancelFlag = null
        addBlockListJob?.cancel()
        addBlockListJob = null
    }

    fun cancelAll() {
        contentBlockerEnterJob?.cancel()
        contentBlockerEnterJob = null
        cancelAddBlockListIfActive()
        syncBlockListJob?.cancel()
        syncBlockListJob = null
    }

    fun onEnterContentBlockerScreen() {
        contentBlockerEnterJob?.cancel()
        contentBlockerEnterJob = scope.launch {
            awaitPendingPersistenceWrites()
            val snapshotResult = runCancellableCatching {
                catalogCoordinator.loadHydratedSnapshot(fallbackHostCount = state.value.blockedHostCount)
            }
            coroutineContext.ensureActive()
            snapshotResult.onSuccess { snapshot ->
                state.update { current ->
                    val keepBlockerLists = current.isSyncingBlockLists || isMutationOrSyncActive()
                    val errorMsg = snapshot.hydrateError?.let {
                        it.message ?: DEFAULT_BLOCKLIST_RELOAD_ERROR
                    }
                    current.copy(
                        blockLists = if (keepBlockerLists) current.blockLists else snapshot.blockLists,
                        blockedHostCount = if (keepBlockerLists) current.blockedHostCount else snapshot.blockedHostCount,
                        contentBlockerLastFetchedMs = if (keepBlockerLists) {
                            current.contentBlockerLastFetchedMs
                        } else {
                            snapshot.lastFetchedMs
                        },
                        customContentBlockersUrl = snapshot.customCatalogUrl,
                        blockListErrorMessage = current.blockListErrorMessage ?: errorMsg,
                    )
                }
            }.onFailure {
                emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
            }
        }
    }

    fun handleOpenAddBlockListModal() {
        cancelAddBlockListIfActive()
        state.update { it.copy(activeModal = GlobalSettingsModal.AddBlockList()) }
    }

    fun handleUpdateAddBlockListFields(name: String, url: String) {
        state.update { current ->
            val modal = current.activeModal as? GlobalSettingsModal.AddBlockList ?: return@update current
            if (modal.isSubmitting) return@update current
            current.copy(
                activeModal = modal.copy(
                    name = name,
                    url = url,
                    error = null,
                ),
            )
        }
    }

    fun handleSubmitAddBlockList() {
        val modal = state.value.activeModal as? GlobalSettingsModal.AddBlockList ?: return
        if (modal.isSubmitting || addBlockListJob?.isActive == true) return

        val validated = when (
            val validation = catalogCoordinator.validateAddInput(
                rawName = modal.name,
                rawUrl = modal.url,
                existingLists = state.value.blockLists,
            )
        ) {
            is AddBlockListValidation.Valid -> validation.input
            AddBlockListValidation.InvalidUrl -> {
                keepAddBlockListModalOpen(DEFAULT_BLOCKLIST_ADD_ERROR)
                return
            }
            AddBlockListValidation.HttpsOrLoopbackRequired -> {
                keepAddBlockListModalOpen(BLOCKLIST_HTTPS_REQUIRED_ERROR)
                return
            }
            AddBlockListValidation.NameTooLong -> {
                keepAddBlockListModalOpen(BLOCKLIST_NAME_TOO_LONG_ERROR)
                return
            }
            AddBlockListValidation.Duplicate -> {
                keepAddBlockListModalOpen(BLOCKLIST_DUPLICATE_ERROR)
                return
            }
        }

        state.update {
            it.copy(
                activeModal = modal.copy(
                    isSubmitting = true,
                    error = null,
                ),
            )
        }

        val cancelFlag = AtomicBoolean(false)
        addBlockListCancelFlag = cancelFlag

        addBlockListJob = scope.launch {
            val outcome = catalogCoordinator.fetchParseAndCommitAdd(
                validated = validated,
                isCancelled = { cancelFlag.get() },
                markCancelled = { cancelFlag.set(true) },
                enqueueWrite = { op ->
                    bumpMutation()
                    enqueuePersistenceWrite(op)
                },
                fallbackHostCount = state.value.blockedHostCount,
            )

            when (outcome) {
                AddBlockListOutcome.Cancelled -> return@launch
                AddBlockListOutcome.Duplicate -> keepAddBlockListModalOpen(BLOCKLIST_DUPLICATE_ERROR)
                AddBlockListOutcome.HttpsOrLoopbackRequired ->
                    keepAddBlockListModalOpen(BLOCKLIST_HTTPS_REQUIRED_ERROR)
                AddBlockListOutcome.EmptyHosts -> keepAddBlockListModalOpen(BLOCKLIST_EMPTY_HOSTS_ERROR)
                is AddBlockListOutcome.FetchFailed -> {
                    val message = if (outcome.httpStatusCode != null) {
                        "HTTP ${outcome.httpStatusCode}"
                    } else {
                        outcome.cause?.message ?: DEFAULT_BLOCKLIST_FETCH_ERROR
                    }
                    keepAddBlockListModalOpen(message)
                }
                is AddBlockListOutcome.ParseFailed ->
                    keepAddBlockListModalOpen(outcome.cause.message ?: DEFAULT_BLOCKLIST_PARSE_ERROR)
                is AddBlockListOutcome.CommitFailed ->
                    keepAddBlockListModalOpen(outcome.cause.message ?: DEFAULT_BLOCKLIST_COMMIT_ERROR)
                is AddBlockListOutcome.Committed -> {
                    state.update {
                        it.copy(
                            blockLists = outcome.blockLists,
                            blockedHostCount = outcome.blockedHostCount,
                            activeModal = null,
                            blockListErrorMessage = reloadErrorMessageOrNull(outcome.reloadResult),
                        )
                    }
                    emitEffect(
                        GlobalSettingsEffect.ShowToast(
                            AdminToastKey.BLOCKLIST_ADDED,
                            arg = outcome.created.name,
                        ),
                    )
                }
            }
        }
    }

    fun handleToggleBlockListEnabled(id: Long, enabled: Boolean) {
        bumpMutation()
        state.update { current ->
            current.copy(
                blockLists = current.blockLists.map { if (it.id == id) it.copy(enabled = enabled) else it },
                blockListErrorMessage = null,
            )
        }
        enqueuePersistenceWrite {
            runCancellableCatching {
                catalogCoordinator.setEnabledAndReload(
                    id = id,
                    enabled = enabled,
                    fallbackHostCount = state.value.blockedHostCount,
                )
            }.onSuccess { snapshot ->
                state.update {
                    it.copy(
                        blockLists = snapshot.blockLists,
                        blockedHostCount = snapshot.blockedHostCount,
                        blockListErrorMessage = reloadErrorMessageOrNull(snapshot.reloadResult),
                    )
                }
            }.onFailure { err ->
                val actualLists = runCancellableCatching {
                    blockListRepository.getAllBlockLists()
                }.getOrNull()
                state.update { current ->
                    current.copy(
                        blockLists = actualLists ?: current.blockLists,
                        blockListErrorMessage = err.message ?: DEFAULT_BLOCKLIST_RELOAD_ERROR,
                    )
                }
                emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
            }
        }
    }

    fun handleRequestDeleteBlockList(blockList: BlockList) {
        val authoritative = state.value.blockLists.firstOrNull { it.id == blockList.id } ?: blockList
        if (authoritative.source != BlockListSource.USER) return
        state.update { it.copy(activeModal = GlobalSettingsModal.ConfirmDeleteBlockList(authoritative)) }
    }

    fun handleConfirmDeleteBlockList(blockList: BlockList) {
        val authoritative = state.value.blockLists.firstOrNull { it.id == blockList.id } ?: blockList
        state.update { it.copy(activeModal = null) }
        if (authoritative.source != BlockListSource.USER) return

        bumpMutation()
        enqueuePersistenceWrite {
            runCancellableCatching {
                catalogCoordinator.deleteUserListAndReload(
                    id = authoritative.id,
                    fallbackHostCount = state.value.blockedHostCount,
                )
            }.onSuccess { outcome ->
                if (outcome is DeleteBlockListOutcome.Deleted) {
                    state.update {
                        it.copy(
                            blockLists = outcome.blockLists,
                            blockedHostCount = outcome.blockedHostCount,
                            blockListErrorMessage = reloadErrorMessageOrNull(outcome.reloadResult),
                        )
                    }
                    emitEffect(
                        GlobalSettingsEffect.ShowToast(
                            AdminToastKey.BLOCKLIST_DELETED,
                            arg = outcome.deleted.name,
                        ),
                    )
                }
            }.onFailure {
                emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
            }
        }
    }

    fun handleRefreshBlockLists() {
        if (state.value.isSyncingBlockLists || syncBlockListJob?.isActive == true) return
        state.update { it.copy(isSyncingBlockLists = true, blockListErrorMessage = null) }

        syncBlockListJob = scope.launch {
            var syncResult: Result<Unit> = Result.failure(IllegalStateException(DEFAULT_BLOCKLIST_SYNC_ERROR))
            var outcome: ai.id.vasperalabs.litebox.core.domain.blocker.BlockListSyncOutcome? = null
            try {
                awaitPendingPersistenceWrites()
                val syncOutcome = catalogCoordinator.syncAndSnapshot(
                    fallbackHostCount = state.value.blockedHostCount,
                )
                outcome = syncOutcome
                syncResult = syncOutcome.syncResult
            } finally {
                val snapshot = outcome
                state.update { current ->
                    current.copy(
                        blockLists = snapshot?.blockLists ?: current.blockLists,
                        blockedHostCount = snapshot?.blockedHostCount ?: current.blockedHostCount,
                        contentBlockerLastFetchedMs = snapshot?.lastFetchedMs ?: current.contentBlockerLastFetchedMs,
                        customContentBlockersUrl = snapshot?.customCatalogUrl ?: current.customContentBlockersUrl,
                        isSyncingBlockLists = false,
                        blockListErrorMessage = syncResult.exceptionOrNull()?.let {
                            it.message ?: DEFAULT_BLOCKLIST_SYNC_ERROR
                        },
                    )
                }
            }
            if (syncResult.isSuccess) {
                emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.BLOCKLIST_SYNCED))
            }
        }
    }

    fun handleOpenCustomBlockerCatalogModal() {
        state.update {
            it.copy(
                activeModal = GlobalSettingsModal.CustomBlockerCatalogUrl(
                    draftUrl = it.customContentBlockersUrl.orEmpty(),
                    error = null,
                ),
            )
        }
    }

    fun handleUpdateCustomBlockerCatalogDraft(url: String) {
        state.update { current ->
            val modal = current.activeModal as? GlobalSettingsModal.CustomBlockerCatalogUrl ?: return@update current
            current.copy(activeModal = modal.copy(draftUrl = url, error = null))
        }
    }

    fun handleSubmitCustomBlockerCatalogUrl() {
        val modal = state.value.activeModal as? GlobalSettingsModal.CustomBlockerCatalogUrl ?: return
        val normalized = AdminUrlValidators.normalizeStartUrl(modal.draftUrl).getOrElse { err ->
            state.update {
                it.copy(
                    activeModal = modal.copy(error = err.message ?: DEFAULT_CATALOG_URL_ERROR),
                )
            }
            return
        }
        if (!AdminUrlValidators.isAllowedHttpsOrLoopbackUrl(normalized)) {
            state.update {
                it.copy(activeModal = modal.copy(error = BLOCKLIST_HTTPS_REQUIRED_ERROR))
            }
            return
        }

        bumpMutation()
        state.update {
            it.copy(
                customContentBlockersUrl = normalized,
                activeModal = null,
            )
        }
        enqueuePersistenceWrite {
            runCancellableCatching {
                prefsRepository.setCustomContentBlockersUrl(normalized)
            }.onSuccess {
                emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.CATALOG_UPDATED))
            }.onFailure {
                emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                reloadLatestPrefsIntoState()
            }
        }
    }

    fun handleResetCustomBlockerCatalogToBundled() {
        bumpMutation()
        state.update {
            it.copy(
                customContentBlockersUrl = null,
                activeModal = if (it.activeModal is GlobalSettingsModal.CustomBlockerCatalogUrl) null else it.activeModal,
            )
        }
        enqueuePersistenceWrite {
            runCancellableCatching {
                prefsRepository.setCustomContentBlockersUrl(null)
            }.onSuccess {
                emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.CATALOG_RESET))
            }.onFailure {
                emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                reloadLatestPrefsIntoState()
            }
        }
    }

    private fun keepAddBlockListModalOpen(message: String) {
        state.update { current ->
            val modal = current.activeModal as? GlobalSettingsModal.AddBlockList ?: return@update current
            current.copy(
                activeModal = modal.copy(
                    isSubmitting = false,
                    error = message,
                ),
            )
        }
    }

    private fun reloadErrorMessageOrNull(result: Result<Unit>): String? =
        if (result.isFailure) {
            result.exceptionOrNull()?.message ?: DEFAULT_BLOCKLIST_RELOAD_ERROR
        } else {
            null
        }

    private companion object {
        private const val DEFAULT_BLOCKLIST_ADD_ERROR: String = "Enter a valid blocklist URL"
        private const val BLOCKLIST_HTTPS_REQUIRED_ERROR: String = "URL must use https:// or loopback http://"
        private const val BLOCKLIST_DUPLICATE_ERROR: String = "Blocklist URL already exists"
        private const val BLOCKLIST_NAME_TOO_LONG_ERROR: String = "Name exceeds 128 characters"
        private const val DEFAULT_BLOCKLIST_FETCH_ERROR: String = "Unable to fetch blocklist"
        private const val DEFAULT_BLOCKLIST_PARSE_ERROR: String = "Unable to parse blocklist hosts"
        private const val BLOCKLIST_EMPTY_HOSTS_ERROR: String = "No valid hosts found in blocklist"
        private const val DEFAULT_BLOCKLIST_COMMIT_ERROR: String = "Unable to save blocklist"
        private const val DEFAULT_BLOCKLIST_RELOAD_ERROR: String = "Unable to reload Content Blocker engine"
        private const val DEFAULT_BLOCKLIST_SYNC_ERROR: String = "Unable to sync blocklists"
        private const val DEFAULT_CATALOG_URL_ERROR: String = "Invalid catalog URL"
    }
}
