package ai.id.vasperalabs.litebox.feature.browser.settings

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
 * Coordinates Content Blocker host-list addition, toggle, deletion, sync, and engine reloads inside
 * per-Lite-App Settings via `:core:domain`'s [ContentBlockerCatalogCoordinator].
 */
internal class LiteAppContentBlockerCoordinator(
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
    private val state: MutableStateFlow<LiteAppSettingsUiState>,
    private val writeSession: LiteAppSettingsWriteSession,
    private val emitEffect: (LiteAppSettingsEffect) -> Unit,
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
        cancelAddBlockListIfActive()
        syncBlockListJob?.cancel()
        syncBlockListJob = null
    }

    suspend fun loadInitialCatalog(fallbackHostCount: Long = 0L) =
        catalogCoordinator.loadHydratedSnapshot(fallbackHostCount = fallbackHostCount)

    fun reloadErrorMessageOrNull(result: Result<Unit>): String? =
        if (result.isFailure) {
            result.exceptionOrNull()?.message ?: DEFAULT_BLOCKLIST_RELOAD_ERROR
        } else {
            null
        }

    fun handleOpenAddBlockListModal() {
        if (!writeSession.guardMutable()) return
        cancelAddBlockListIfActive()
        state.update { it.copy(activeModal = LiteAppSettingsModal.AddBlockList()) }
    }

    fun updateAddBlockListFields(name: String, url: String) {
        if (!writeSession.guardMutable()) return
        state.update { current ->
            val modal = current.activeModal as? LiteAppSettingsModal.AddBlockList ?: return@update current
            if (modal.isSubmitting) return@update current
            current.copy(
                activeModal = modal.copy(
                    name = name,
                    url = url,
                    validationError = null,
                    errorMessage = null,
                ),
            )
        }
    }

    fun handleSubmitAddBlockList() {
        if (!writeSession.guardMutable()) return
        val modal = state.value.activeModal as? LiteAppSettingsModal.AddBlockList ?: return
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
                keepAddBlockListModalOpen(SettingsValidationError.URL_INVALID, null)
                return
            }
            AddBlockListValidation.HttpsOrLoopbackRequired -> {
                keepAddBlockListModalOpen(SettingsValidationError.URL_REQUIRES_HTTPS_OR_LOOPBACK, null)
                return
            }
            AddBlockListValidation.NameTooLong -> {
                keepAddBlockListModalOpen(SettingsValidationError.NAME_TOO_LONG, null)
                return
            }
            AddBlockListValidation.Duplicate -> {
                keepAddBlockListModalOpen(SettingsValidationError.BLOCKLIST_DUPLICATE, null)
                return
            }
        }

        state.update {
            it.copy(
                activeModal = modal.copy(
                    isSubmitting = true,
                    validationError = null,
                    errorMessage = null,
                ),
            )
        }

        val expectedGeneration = writeSession.bindingGeneration
        val cancelFlag = AtomicBoolean(false)
        addBlockListCancelFlag = cancelFlag

        addBlockListJob = scope.launch {
            val outcome = catalogCoordinator.fetchParseAndCommitAdd(
                validated = validated,
                isCancelled = { cancelFlag.get() || writeSession.bindingGeneration != expectedGeneration },
                markCancelled = { cancelFlag.set(true) },
                enqueueWrite = writeSession::enqueuePersistenceWrite,
                fallbackHostCount = state.value.blockedHostCount,
                onUnexpectedWriteFailure = { writeSession.handlePersistenceWriteFailure(expectedGeneration) },
            )

            when (outcome) {
                AddBlockListOutcome.Cancelled -> return@launch
                AddBlockListOutcome.Duplicate ->
                    keepAddBlockListModalOpen(SettingsValidationError.BLOCKLIST_DUPLICATE, null)
                AddBlockListOutcome.HttpsOrLoopbackRequired ->
                    keepAddBlockListModalOpen(SettingsValidationError.URL_REQUIRES_HTTPS_OR_LOOPBACK, null)
                AddBlockListOutcome.EmptyHosts ->
                    keepAddBlockListModalOpen(SettingsValidationError.BLOCKLIST_EMPTY_HOSTS, null)
                is AddBlockListOutcome.FetchFailed -> {
                    val message = if (outcome.httpStatusCode != null) {
                        "HTTP ${outcome.httpStatusCode}"
                    } else {
                        outcome.cause?.message ?: outcome.cause?.let { it::class.simpleName }
                    }
                    keepAddBlockListModalOpen(SettingsValidationError.BLOCKLIST_FETCH_FAILED, message)
                }
                is AddBlockListOutcome.ParseFailed -> keepAddBlockListModalOpen(
                    error = SettingsValidationError.BLOCKLIST_FETCH_FAILED,
                    message = outcome.cause.message ?: outcome.cause::class.simpleName,
                )
                is AddBlockListOutcome.CommitFailed -> keepAddBlockListModalOpen(
                    error = SettingsValidationError.BLOCKLIST_FETCH_FAILED,
                    message = outcome.cause.message ?: outcome.cause::class.simpleName,
                )
                is AddBlockListOutcome.Committed -> {
                    if (writeSession.bindingGeneration != expectedGeneration) return@launch
                    state.update {
                        it.copy(
                            blockLists = outcome.blockLists,
                            blockedHostCount = outcome.blockedHostCount,
                            activeModal = null,
                            blockListError = reloadErrorMessageOrNull(outcome.reloadResult),
                        )
                    }
                    emitEffect(
                        LiteAppSettingsEffect.NotifyBrowserChanged(
                            reloadWebView = state.value.settings.blockMalware,
                        ),
                    )
                    emitEffect(
                        LiteAppSettingsEffect.ShowToast(
                            SettingsToastKey.BLOCKLIST_ADDED,
                            arg = outcome.created.name,
                        ),
                    )
                }
            }
        }
    }

    fun handleToggleBlockListEnabled(id: Long, enabled: Boolean) {
        if (!writeSession.guardMutable()) return
        state.update { current ->
            current.copy(
                blockLists = current.blockLists.map { if (it.id == id) it.copy(enabled = enabled) else it },
                blockListError = null,
            )
        }
        val expectedGeneration = writeSession.bindingGeneration
        writeSession.enqueueGuardedPersistenceWrite(expectedGeneration) {
            val snapshot = catalogCoordinator.setEnabledAndReload(
                id = id,
                enabled = enabled,
                fallbackHostCount = state.value.blockedHostCount,
            )
            if (writeSession.bindingGeneration == expectedGeneration) {
                state.update {
                    it.copy(
                        blockLists = snapshot.blockLists,
                        blockedHostCount = snapshot.blockedHostCount,
                        blockListError = reloadErrorMessageOrNull(snapshot.reloadResult),
                    )
                }
                emitEffect(
                    LiteAppSettingsEffect.NotifyBrowserChanged(reloadWebView = state.value.settings.blockMalware),
                )
            }
        }
    }

    fun handleRequestDeleteBlockList(blockList: BlockList) {
        if (!writeSession.guardMutable()) return
        val authoritative = state.value.blockLists.firstOrNull { it.id == blockList.id } ?: blockList
        if (authoritative.source != BlockListSource.USER) return
        state.update { it.copy(activeModal = LiteAppSettingsModal.ConfirmDeleteBlockList(authoritative)) }
    }

    fun handleConfirmDeleteBlockList(blockList: BlockList) {
        if (!writeSession.guardMutable()) return
        val authoritative = state.value.blockLists.firstOrNull { it.id == blockList.id } ?: blockList
        state.update { it.copy(activeModal = null) }
        if (authoritative.source != BlockListSource.USER) return

        val expectedGeneration = writeSession.bindingGeneration
        writeSession.enqueueGuardedPersistenceWrite(expectedGeneration) {
            val outcome = catalogCoordinator.deleteUserListAndReload(
                id = authoritative.id,
                fallbackHostCount = state.value.blockedHostCount,
            )
            if (outcome is DeleteBlockListOutcome.Deleted && writeSession.bindingGeneration == expectedGeneration) {
                state.update {
                    it.copy(
                        blockLists = outcome.blockLists,
                        blockedHostCount = outcome.blockedHostCount,
                        blockListError = reloadErrorMessageOrNull(outcome.reloadResult),
                    )
                }
                emitEffect(
                    LiteAppSettingsEffect.NotifyBrowserChanged(reloadWebView = state.value.settings.blockMalware),
                )
                emitEffect(
                    LiteAppSettingsEffect.ShowToast(SettingsToastKey.BLOCKLIST_DELETED, arg = outcome.deleted.name),
                )
            }
        }
    }

    fun handleRefreshBlockLists() {
        if (!writeSession.guardMutable()) return
        if (state.value.isSyncingBlockLists || syncBlockListJob?.isActive == true) return
        state.update { it.copy(isSyncingBlockLists = true, blockListError = null) }

        val expectedGeneration = writeSession.bindingGeneration
        syncBlockListJob = scope.launch {
            writeSession.awaitIdle()
            val outcome = catalogCoordinator.syncAndSnapshot(fallbackHostCount = state.value.blockedHostCount)
            coroutineContext.ensureActive()
            if (writeSession.bindingGeneration != expectedGeneration) return@launch
            state.update { current ->
                current.copy(
                    blockLists = outcome.blockLists,
                    blockedHostCount = outcome.blockedHostCount,
                    contentBlockerLastFetchedMs = outcome.lastFetchedMs,
                    isSyncingBlockLists = false,
                    blockListError = outcome.syncResult.exceptionOrNull()?.let {
                        it.message ?: DEFAULT_BLOCKLIST_SYNC_ERROR
                    },
                )
            }
            if (outcome.syncResult.isSuccess) {
                emitEffect(
                    LiteAppSettingsEffect.NotifyBrowserChanged(reloadWebView = state.value.settings.blockMalware),
                )
                emitEffect(LiteAppSettingsEffect.ShowToast(SettingsToastKey.BLOCKLIST_REFRESHED))
            }
        }
    }

    private fun keepAddBlockListModalOpen(error: SettingsValidationError, message: String?) {
        state.update { current ->
            val modal = current.activeModal as? LiteAppSettingsModal.AddBlockList ?: return@update current
            current.copy(
                activeModal = modal.copy(
                    isSubmitting = false,
                    validationError = error,
                    errorMessage = message,
                ),
            )
        }
    }

    private companion object {
        private const val DEFAULT_BLOCKLIST_SYNC_ERROR: String = "Unable to refresh blocklists."
        private const val DEFAULT_BLOCKLIST_RELOAD_ERROR: String = "Unable to reload Content Blocker engine."
    }
}
