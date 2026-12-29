package com.galaane.litebox.feature.admin.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.galaane.litebox.core.database.HomeOrderEntry
import com.galaane.litebox.core.database.LiteAppRepository
import com.galaane.litebox.core.database.SandboxPolicyRepository
import com.galaane.litebox.core.domain.SerializedWriteQueue
import com.galaane.litebox.core.domain.emitBuffered
import com.galaane.litebox.core.domain.runCancellableCatching
import com.galaane.litebox.core.domain.sandbox.SandboxUiSnapshotLoader
import com.galaane.litebox.core.model.BrowserDestination
import com.galaane.litebox.core.model.CustomSandboxProfile
import com.galaane.litebox.core.model.Folder
import com.galaane.litebox.core.model.LiteAppLaunchRequest
import com.galaane.litebox.core.model.LiteAppsSortOrder
import com.galaane.litebox.core.model.LiteAppsViewMode
import com.galaane.litebox.core.model.Sandbox
import com.galaane.litebox.core.model.SandboxId
import com.galaane.litebox.core.model.Tag
import com.galaane.litebox.core.prefs.PrefsRepository
import com.galaane.litebox.core.ui.icons.LiteAppIconStore
import com.galaane.litebox.feature.admin.AdminToastKey
import com.galaane.litebox.feature.admin.BiometricCapabilityGateway
import com.galaane.litebox.feature.admin.PinShortcutOutcome
import com.galaane.litebox.feature.admin.SandboxRuntimeGateway
import com.galaane.litebox.feature.admin.ShortcutPinGateway
import com.galaane.litebox.feature.admin.create.AdminUrlValidators
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

/**
 * ViewModel owning the `Home` Lite-App launcher library and `TagsSettings` CRUD/reorder management.
 *
 * Serializes all DB/disk mutations via a single-writer FIFO queue on [ioDispatcher] and preserves active
 * search queries, tag filters, and open modals across non-destructive [refreshOnHostStart] cycles.
 */
class AdminHomeViewModel(
    private val liteAppRepository: LiteAppRepository,
    private val prefsRepository: PrefsRepository,
    private val sandboxRuntimeGateway: SandboxRuntimeGateway,
    private val shortcutPinGateway: ShortcutPinGateway,
    private val filesDir: File,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clock: () -> Long = System::currentTimeMillis,
    private val sandboxPolicyRepository: SandboxPolicyRepository? = null,
    private val biometricCapabilityGateway: BiometricCapabilityGateway? = null,
) : ViewModel() {
    private val _state = MutableStateFlow(AdminHomeUiState(isLoading = true))
    val state: StateFlow<AdminHomeUiState> = _state.asStateFlow()

    private val _effects = Channel<AdminHomeEffect>(Channel.BUFFERED)
    val effects: Flow<AdminHomeEffect> = _effects.receiveAsFlow()

    private val sandboxSnapshotLoader = SandboxUiSnapshotLoader(
        liteAppRepository = liteAppRepository,
        sandboxPolicyRepository = sandboxPolicyRepository,
        ioDispatcher = ioDispatcher,
    )

    private var pendingTagRefresh: Boolean = false
    private var pendingSnapshotReload: Boolean = false
    private val persistenceQueue = SerializedWriteQueue(
        scope = viewModelScope,
        context = ioDispatcher,
        pollIdleStepLocked = { _ ->
            val reload = pendingSnapshotReload
            val refreshTags = !reload && pendingTagRefresh
            pendingSnapshotReload = false
            if (reload || refreshTags) {
                pendingTagRefresh = false
            }
            when {
                reload -> suspend { reloadLatestSnapshotIntoState() }
                refreshTags -> suspend {
                    runCancellableCatching { syncTagsFromDb() }.onFailure {
                        emitEffect(AdminHomeEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                    }
                }
                else -> null
            }
        },
        hasPendingExtraLocked = { pendingTagRefresh || pendingSnapshotReload },
        onClearLocked = {
            pendingTagRefresh = false
            pendingSnapshotReload = false
        },
    )
    private val mutationCounter = AtomicLong(0L)

    private var refreshJob: Job? = null
    private var pinShortcutJob: Job? = null
    private var closeTasksJob: Job? = null
    private var isStale: Boolean = false

    init {
        launchRefresh(showLoading = true)
    }

    /** Marks home state stale after sibling ViewModel persistence changes until the route becomes active. */
    fun markStale() {
        isStale = true
    }

    /** Reloads persisted state if previously marked stale while this screen was inactive. */
    fun refreshIfStale() {
        if (isStale) {
            isStale = false
            refreshFromPersistence()
        }
    }

    /** Reloads DB rows, icon versions, sandbox labels, tags, prefs, and active task counts without clobbering UI state. */
    fun refreshOnHostStart() {
        isStale = false
        launchRefresh(showLoading = _state.value.isLoading)
    }

    /** Reloads persisted state after sibling ViewModels notify of Lite-App, sandbox, or sort preference mutations. */
    fun refreshFromPersistence() {
        isStale = false
        launchRefresh(showLoading = _state.value.isLoading)
    }

    /** Handles a typed user event from `HomeScreen`, `TagsSettingsScreen`, or `AdminModalHost`. */
    fun onEvent(event: AdminHomeEvent) {
        when (event) {
            is AdminHomeEvent.UpdateSearchQuery -> handleUpdateSearchQuery(event.query)
            is AdminHomeEvent.SelectTagFilter -> handleSelectTagFilter(event.tagId)
            AdminHomeEvent.ToggleViewMode -> handleToggleViewMode()
            is AdminHomeEvent.SelectSortOrder -> handleSelectSortOrder(event.sortOrder)
            AdminHomeEvent.ToggleReorderMode -> handleToggleReorderMode()
            is AdminHomeEvent.MoveLiteApp -> handleMoveHomeEntry(HomeEntryKey.LiteApp(event.key), event.moveUp)
            is AdminHomeEvent.MoveHomeEntry -> handleMoveHomeEntry(event.entryKey, event.moveUp)
            is AdminHomeEvent.OpenLiteApp -> handleOpenLiteApp(event.key)
            is AdminHomeEvent.OpenLiteAppActions -> handleOpenLiteAppActions(event.key, event.fromFolderId)
            is AdminHomeEvent.OpenFolder -> handleOpenFolder(event.folderId)
            is AdminHomeEvent.OpenFolderActions -> handleOpenFolderActions(event.folderId)
            AdminHomeEvent.ToggleFolderReorderMode -> handleToggleFolderReorderMode()
            is AdminHomeEvent.MoveFolderMember -> handleMoveFolderMember(event.folderId, event.liteAppKey, event.moveUp)
            is AdminHomeEvent.OpenCreateFolder -> handleOpenCreateFolder(event.preselectedAppKeys, event.returnToFolderId)
            is AdminHomeEvent.UpdateFolderDraftName -> handleUpdateFolderDraftName(event.name)
            is AdminHomeEvent.ToggleFolderDraftAppSelection -> handleToggleFolderDraftAppSelection(event.liteAppKey)
            AdminHomeEvent.SubmitCreateFolder -> handleSubmitCreateFolder()
            is AdminHomeEvent.OpenManageFolderApps -> handleOpenManageFolderApps(event.folderId, event.returnToFolder)
            AdminHomeEvent.SubmitManageFolderApps -> handleSubmitManageFolderApps()
            is AdminHomeEvent.OpenRenameFolder -> handleOpenRenameFolder(event.folderId, event.returnToFolder)
            AdminHomeEvent.SubmitRenameFolder -> handleSubmitRenameFolder()
            is AdminHomeEvent.RequestDeleteFolder -> handleRequestDeleteFolder(event.folderId)
            is AdminHomeEvent.ConfirmDeleteFolder -> handleConfirmDeleteFolder(event.folderId)
            is AdminHomeEvent.RequestMoveToFolder -> handleRequestMoveToFolder(event.liteAppKey, event.returnToFolderId)
            is AdminHomeEvent.ConfirmMoveToFolder -> handleConfirmMoveToFolder(event.liteAppKey, event.targetFolderId)
            is AdminHomeEvent.RequestEditLiteApp -> handleRequestEditLiteApp(event.key)
            is AdminHomeEvent.RequestPinShortcut -> handleRequestPinShortcut(event.key)
            is AdminHomeEvent.RequestChangeSandbox -> handleRequestChangeSandbox(event.key)
            is AdminHomeEvent.ConfirmSandboxChange -> handleConfirmSandboxIdChange(
                event.key,
                SandboxId.BuiltIn(event.sandbox),
            )
            is AdminHomeEvent.ConfirmSandboxIdChange -> handleConfirmSandboxIdChange(event.key, event.sandboxId)
            is AdminHomeEvent.RequestDeleteLiteApp -> handleRequestDeleteLiteApp(event.key)
            is AdminHomeEvent.ConfirmDeleteLiteApp -> handleConfirmDeleteLiteApp(event.key)
            AdminHomeEvent.CloseAllActiveTasks -> handleCloseAllActiveTasks()
            AdminHomeEvent.OpenCreateTag -> handleOpenCreateTag()
            is AdminHomeEvent.UpdateTagDraft -> handleUpdateTagDraft(event.name)
            AdminHomeEvent.SubmitCreateTag -> handleSubmitCreateTag()
            is AdminHomeEvent.OpenRenameTag -> handleOpenRenameTag(event.tagId)
            AdminHomeEvent.SubmitRenameTag -> handleSubmitRenameTag()
            is AdminHomeEvent.MoveTag -> handleMoveTag(event.tagId, event.moveUp)
            is AdminHomeEvent.RequestDeleteTag -> handleRequestDeleteTag(event.tagId)
            is AdminHomeEvent.ConfirmDeleteTag -> handleConfirmDeleteTag(event.tagId)
            AdminHomeEvent.DismissModal -> handleDismissModal()
            AdminHomeEvent.CloseAllModals -> _state.update { it.copy(activeModal = null) }
        }
    }

    override fun onCleared() {
        super.onCleared()
        refreshJob?.cancel()
        refreshJob = null
        pinShortcutJob?.cancel()
        pinShortcutJob = null
        closeTasksJob?.cancel()
        closeTasksJob = null
        persistenceQueue.cancelAndClear()
    }

    // --- Home Filtering, Sorting & View Controls ---

    private fun handleUpdateSearchQuery(query: String) {
        _state.update { current ->
            recomputeDerivedState(current.copy(searchQuery = query))
        }
    }

    private fun handleSelectTagFilter(tagId: Long?) {
        _state.update { current ->
            recomputeDerivedState(current.copy(selectedTagId = tagId))
        }
    }

    private fun handleToggleViewMode() {
        val nextMode = if (_state.value.viewMode == LiteAppsViewMode.LIST) {
            LiteAppsViewMode.GRID
        } else {
            LiteAppsViewMode.LIST
        }
        mutationCounter.incrementAndGet()
        _state.update { current ->
            recomputeDerivedState(current.copy(viewMode = nextMode))
        }
        enqueuePersistenceWrite {
            runCancellableCatching {
                prefsRepository.setLiteAppsViewMode(nextMode)
            }.onFailure {
                emitEffect(AdminHomeEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                reloadLatestSnapshotIntoState()
            }
        }
    }

    private fun handleSelectSortOrder(sortOrder: LiteAppsSortOrder) {
        if (_state.value.sortOrder == sortOrder) return
        mutationCounter.incrementAndGet()
        _state.update { current ->
            recomputeDerivedState(current.copy(sortOrder = sortOrder))
        }
        enqueuePersistenceWrite {
            runCancellableCatching {
                prefsRepository.setLiteAppsSortOrder(sortOrder)
            }.onFailure {
                emitEffect(AdminHomeEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                reloadLatestSnapshotIntoState()
            }
        }
    }

    private fun handleToggleReorderMode() {
        _state.update { current ->
            if (!current.canReorder) {
                current.copy(isReorderMode = false)
            } else {
                current.copy(isReorderMode = !current.isReorderMode)
            }
        }
    }

    private fun handleMoveHomeEntry(entryKey: HomeEntryKey, moveUp: Boolean) {
        val current = _state.value
        if (!current.canReorder) return

        val ordered = current.visibleEntries.toMutableList()
        val index = ordered.indexOfFirst { it.entryKey == entryKey }
        if (index == -1) return

        val targetIndex = if (moveUp) index - 1 else index + 1
        if (targetIndex !in ordered.indices) return

        val moving = ordered.removeAt(index)
        ordered.add(targetIndex, moving)

        val appOrderByKey = mutableMapOf<String, Long>()
        val folderOrderById = mutableMapOf<Long, Long>()
        val orderEntries = ordered.mapIndexed { idx, entry ->
            when (entry) {
                is HomeEntryUi.LiteApp -> {
                    appOrderByKey[entry.item.liteApp.key] = idx.toLong()
                    HomeOrderEntry.LiteApp(entry.item.liteApp.key)
                }
                is HomeEntryUi.Folder -> {
                    folderOrderById[entry.folderItem.folder.id] = idx.toLong()
                    HomeOrderEntry.Folder(entry.folderItem.folder.id)
                }
            }
        }

        mutationCounter.incrementAndGet()
        _state.update { state ->
            val updatedItems = state.allItems.map { item ->
                val newOrder = appOrderByKey[item.liteApp.key]
                if (newOrder != null) item.copy(liteApp = item.liteApp.copy(displayOrder = newOrder)) else item
            }
            val updatedFolders = state.folders.map { folderUi ->
                val newOrder = folderOrderById[folderUi.folder.id]
                if (newOrder != null) folderUi.copy(folder = folderUi.folder.copy(displayOrder = newOrder)) else folderUi
            }
            recomputeDerivedState(state.copy(allItems = updatedItems, folders = updatedFolders))
        }

        enqueuePersistenceWrite {
            runCancellableCatching {
                liteAppRepository.reorderHomeEntries(orderEntries)
            }.onFailure {
                emitEffect(AdminHomeEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                reloadLatestSnapshotIntoState()
            }
        }
    }

    // --- Lite-App Actions, Launch, Sandbox Switch & Deletion ---

    private fun handleOpenLiteApp(key: String) {
        val item = findItemByKey(key) ?: return
        dismissActionsModalIfOpen()
        emitEffect(
            AdminHomeEffect.LaunchLiteApp(
                LiteAppLaunchRequest(
                    liteAppKey = item.liteApp.key,
                    destination = BrowserDestination.WEB,
                ),
            ),
        )
    }

    private fun handleOpenLiteAppActions(key: String, fromFolderId: Long?) {
        val item = findItemByKey(key) ?: return
        val validReturnFolderId = fromFolderId?.takeIf { id -> _state.value.folders.any { it.folder.id == id } }
        _state.update { it.copy(activeModal = AdminHomeModal.LiteAppActions(item, returnToFolderId = validReturnFolderId)) }
    }

    private fun handleRequestEditLiteApp(key: String) {
        val item = findItemByKey(key) ?: return
        // Review Focus #2: Incognito-assigned Lite-Apps lock out in-browser settings; offer sandbox change first.
        if (Sandbox.fromProcessSuffix(item.liteApp.sandbox.orEmpty()) == Sandbox.INCOGNITO) {
            _state.update {
                it.copy(
                    activeModal = AdminHomeModal.IncognitoEditPrompt(
                        liteAppKey = item.liteApp.key,
                        liteAppName = item.liteApp.name,
                    ),
                )
            }
            return
        }

        dismissActionsModalIfOpen()
        emitEffect(
            AdminHomeEffect.LaunchLiteApp(
                LiteAppLaunchRequest(
                    liteAppKey = item.liteApp.key,
                    destination = BrowserDestination.LITE_APP_SETTINGS,
                ),
            ),
        )
    }

    private fun handleRequestPinShortcut(key: String) {
        val item = findItemByKey(key) ?: return
        dismissActionsModalIfOpen()
        pinShortcutJob?.cancel()
        pinShortcutJob = viewModelScope.launch {
            val outcome = runCancellableCatching {
                withContext(ioDispatcher) {
                    val fullApp = liteAppRepository.getByKey(item.liteApp.key)
                        ?: return@withContext PinShortcutOutcome.FAILED
                    shortcutPinGateway.requestPinShortcut(fullApp)
                }
            }.getOrDefault(PinShortcutOutcome.FAILED)
            when (outcome) {
                PinShortcutOutcome.REQUESTED ->
                    emitEffect(AdminHomeEffect.ShowToast(AdminToastKey.SHORTCUT_PINNED, arg = item.liteApp.name))
                PinShortcutOutcome.UNSUPPORTED ->
                    emitEffect(AdminHomeEffect.ShowToast(AdminToastKey.SHORTCUT_UNSUPPORTED))
                PinShortcutOutcome.FAILED ->
                    emitEffect(AdminHomeEffect.ShowToast(AdminToastKey.SHORTCUT_FAILED))
            }
        }
    }

    private fun handleRequestChangeSandbox(key: String) {
        val item = findItemByKey(key) ?: return
        _state.update {
            it.copy(
                activeModal = AdminHomeModal.ChangeSandbox(
                    liteAppKey = item.liteApp.key,
                    liteAppName = item.liteApp.name,
                    currentSandbox = item.sandbox,
                    currentSandboxId = item.sandboxId,
                ),
            )
        }
    }

    private fun handleConfirmSandboxIdChange(key: String, sandboxId: SandboxId) {
        val item = findItemByKey(key)
        _state.update { it.copy(activeModal = null) }
        if (item == null || item.sandboxId == sandboxId) return

        val builtInSandbox = (sandboxId as? SandboxId.BuiltIn)?.sandbox ?: Sandbox.DEFAULT
        val customProfile = (sandboxId as? SandboxId.CustomProfile)?.let { id ->
            _state.value.customProfiles.firstOrNull { it.profileId == id.profileId }
        }

        mutationCounter.incrementAndGet()
        _state.update { current ->
            val updatedItems = current.allItems.map { existing ->
                if (existing.liteApp.key == key) {
                    val label = when (sandboxId) {
                        is SandboxId.BuiltIn -> current.sandboxLabels[sandboxId.sandbox]
                        is SandboxId.CustomProfile -> customProfile?.displayName
                    }
                    existing.copy(
                        liteApp = existing.liteApp.copy(sandbox = sandboxId.storageKey),
                        sandbox = builtInSandbox,
                        sandboxId = sandboxId,
                        customProfile = customProfile,
                        sandboxLabel = label,
                    )
                } else {
                    existing
                }
            }
            recomputeDerivedState(current.copy(allItems = updatedItems))
        }

        enqueuePersistenceWrite {
            runCancellableCatching {
                liteAppRepository.updateSandbox(item.liteApp.key, sandboxId)
            }.onSuccess {
                emitEffect(AdminHomeEffect.ShowToast(AdminToastKey.SANDBOX_UPDATED, arg = item.liteApp.name))
                emitEffect(AdminHomeEffect.NotifyOtherViewModelsChanged)
            }.onFailure {
                emitEffect(AdminHomeEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                reloadLatestSnapshotIntoState()
            }
        }
    }

    private fun handleRequestDeleteLiteApp(key: String) {
        val item = findItemByKey(key) ?: return
        _state.update {
            it.copy(
                activeModal = AdminHomeModal.ConfirmDeleteLiteApp(
                    liteAppKey = item.liteApp.key,
                    liteAppName = item.liteApp.name,
                ),
            )
        }
    }

    private fun handleConfirmDeleteLiteApp(key: String) {
        val item = findItemByKey(key)
        _state.update { it.copy(activeModal = null) }
        if (item == null) return

        mutationCounter.incrementAndGet()
        _state.update { current ->
            val remainingItems = current.allItems.filterNot { it.liteApp.key == key }
            val updatedTags = recomputeTagCounts(current.tags, remainingItems)
            recomputeDerivedState(current.copy(allItems = remainingItems, tags = updatedTags))
        }

        enqueuePersistenceWrite {
            runCancellableCatching {
                liteAppRepository.deleteLiteAppByKey(key)
                liteAppRepository.consumePendingUrl(key)
                LiteAppIconStore.deleteIcon(filesDir, key, ioDispatcher).getOrThrow()
            }.onSuccess {
                emitEffect(AdminHomeEffect.ShowToast(AdminToastKey.LITE_APP_DELETED, arg = item.liteApp.name))
                emitEffect(AdminHomeEffect.NotifyOtherViewModelsChanged)
            }.onFailure {
                emitEffect(AdminHomeEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                reloadLatestSnapshotIntoState()
            }
        }
    }

    private fun handleCloseAllActiveTasks() {
        closeTasksJob?.cancel()
        closeTasksJob = viewModelScope.launch {
            val result = runCancellableCatching {
                withContext(ioDispatcher) {
                    sandboxRuntimeGateway.closeAllBrowserTasks()
                    sandboxRuntimeGateway.snapshotActiveTasks()
                }
            }
            result.onSuccess { snapshot ->
                _state.update { it.copy(activeBrowserTaskCount = snapshot.totalBrowserTasks) }
                emitEffect(AdminHomeEffect.ShowToast(AdminToastKey.TASKS_CLOSED))
                emitEffect(AdminHomeEffect.NotifyOtherViewModelsChanged)
            }.onFailure {
                emitEffect(AdminHomeEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
            }
        }
    }

    // --- Tag CRUD & Accessible Reorder ---

    private fun handleOpenCreateTag() {
        _state.update { it.copy(activeModal = AdminHomeModal.CreateTag()) }
    }

    private fun handleUpdateTagDraft(name: String) {
        _state.update { current ->
            val updatedModal = when (val modal = current.activeModal) {
                is AdminHomeModal.CreateTag -> modal.copy(draftName = name, error = null)
                is AdminHomeModal.RenameTag -> modal.copy(draftName = name, error = null)
                else -> return@update current
            }
            current.copy(activeModal = updatedModal)
        }
    }

    private fun handleSubmitCreateTag() {
        val modal = _state.value.activeModal as? AdminHomeModal.CreateTag ?: return
        val normalizedName = AdminUrlValidators.normalizeTagName(modal.draftName).getOrElse { error ->
            _state.update {
                it.copy(activeModal = modal.copy(error = error.message ?: INVALID_TAG_ERROR))
            }
            return
        }

        if (_state.value.tags.any { it.tag.name.equals(normalizedName, ignoreCase = true) }) {
            _state.update {
                it.copy(activeModal = modal.copy(error = DUPLICATE_TAG_ERROR))
            }
            return
        }

        mutationCounter.incrementAndGet()
        _state.update { it.copy(activeModal = null) }
        enqueuePersistenceWrite {
            runCancellableCatching {
                val existingTags = liteAppRepository.getAllTags()
                if (existingTags.any { it.name.equals(normalizedName, ignoreCase = true) }) {
                    return@runCancellableCatching false
                }
                val nextOrder = (existingTags.mapNotNull { it.displayOrder }.maxOrNull() ?: -1L) + 1L
                liteAppRepository.insertTag(name = normalizedName, displayOrder = nextOrder)
                syncTagsNowOrDefer()
                true
            }.onSuccess { inserted ->
                if (inserted) {
                    emitEffect(AdminHomeEffect.ShowToast(AdminToastKey.TAG_CREATED, arg = normalizedName))
                    emitEffect(AdminHomeEffect.NotifyOtherViewModelsChanged)
                }
            }.onFailure {
                emitEffect(AdminHomeEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                reloadLatestSnapshotIntoState()
            }
        }
    }

    private fun handleOpenRenameTag(tagId: Long) {
        val summary = _state.value.tags.firstOrNull { it.tag.id == tagId } ?: return
        _state.update {
            it.copy(
                activeModal = AdminHomeModal.RenameTag(
                    tagId = summary.tag.id,
                    originalName = summary.tag.name,
                    draftName = summary.tag.name,
                    error = null,
                ),
            )
        }
    }

    private fun handleSubmitRenameTag() {
        val modal = _state.value.activeModal as? AdminHomeModal.RenameTag ?: return
        val normalizedName = AdminUrlValidators.normalizeTagName(modal.draftName).getOrElse { error ->
            _state.update {
                it.copy(activeModal = modal.copy(error = error.message ?: INVALID_TAG_ERROR))
            }
            return
        }

        if (_state.value.tags.any { it.tag.id != modal.tagId && it.tag.name.equals(normalizedName, ignoreCase = true) }) {
            _state.update {
                it.copy(activeModal = modal.copy(error = DUPLICATE_TAG_ERROR))
            }
            return
        }

        if (normalizedName == modal.originalName) {
            _state.update { it.copy(activeModal = null) }
            return
        }

        mutationCounter.incrementAndGet()
        _state.update { it.copy(activeModal = null) }
        enqueuePersistenceWrite {
            runCancellableCatching {
                val existingTags = liteAppRepository.getAllTags()
                val target = existingTags.firstOrNull { it.id == modal.tagId } ?: return@runCancellableCatching false
                if (existingTags.any { it.id != modal.tagId && it.name.equals(normalizedName, ignoreCase = true) }) {
                    return@runCancellableCatching false
                }
                liteAppRepository.updateTag(
                    id = target.id,
                    name = normalizedName,
                    displayOrder = target.displayOrder,
                )
                syncTagsNowOrDefer()
                true
            }.onSuccess { updated ->
                if (updated) {
                    emitEffect(AdminHomeEffect.ShowToast(AdminToastKey.TAG_RENAMED, arg = normalizedName))
                    emitEffect(AdminHomeEffect.NotifyOtherViewModelsChanged)
                }
            }.onFailure {
                emitEffect(AdminHomeEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                reloadLatestSnapshotIntoState()
            }
        }
    }

    private fun handleMoveTag(tagId: Long, moveUp: Boolean) {
        val currentTags = _state.value.tags.toMutableList()
        val index = currentTags.indexOfFirst { it.tag.id == tagId }
        if (index == -1) return

        val targetIndex = if (moveUp) index - 1 else index + 1
        if (targetIndex !in currentTags.indices) return

        val moving = currentTags.removeAt(index)
        currentTags.add(targetIndex, moving)

        val reindexedSummaries = currentTags.mapIndexed { idx, summary ->
            summary.copy(tag = summary.tag.copy(displayOrder = idx.toLong()))
        }
        val orderedIds = reindexedSummaries.map { it.tag.id }

        mutationCounter.incrementAndGet()
        _state.update { it.copy(tags = reindexedSummaries) }

        enqueuePersistenceWrite {
            runCancellableCatching {
                val latestById = liteAppRepository.getAllTags().associateBy { it.id }
                val orderedTags = orderedIds.mapNotNull { latestById[it] }
                if (orderedTags.isNotEmpty()) {
                    liteAppRepository.reorderTags(orderedTags)
                }
                syncTagsNowOrDefer()
            }.onFailure {
                emitEffect(AdminHomeEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                reloadLatestSnapshotIntoState()
            }
        }
    }

    private fun handleRequestDeleteTag(tagId: Long) {
        val summary = _state.value.tags.firstOrNull { it.tag.id == tagId } ?: return
        _state.update {
            it.copy(
                activeModal = AdminHomeModal.ConfirmDeleteTag(
                    tagId = summary.tag.id,
                    tagName = summary.tag.name,
                    assignedCount = summary.liteAppCount,
                ),
            )
        }
    }

    private fun handleConfirmDeleteTag(tagId: Long) {
        val summary = _state.value.tags.firstOrNull { it.tag.id == tagId }
        if (summary == null) {
            _state.update { it.copy(activeModal = null) }
            return
        }
        mutationCounter.incrementAndGet()
        _state.update { current ->
            val updatedItems = current.allItems.map { item ->
                if (tagId in item.tagIds) item.copy(tagIds = item.tagIds - tagId) else item
            }
            val updatedTags = current.tags.filterNot { it.tag.id == tagId }
            val nextSelectedTagId = if (current.selectedTagId == tagId) null else current.selectedTagId
            recomputeDerivedState(
                current.copy(
                    allItems = updatedItems,
                    tags = updatedTags,
                    selectedTagId = nextSelectedTagId,
                    activeModal = null,
                ),
            )
        }

        enqueuePersistenceWrite {
            runCancellableCatching {
                liteAppRepository.deleteTag(tagId)
                syncTagsNowOrDefer()
            }.onSuccess {
                emitEffect(AdminHomeEffect.ShowToast(AdminToastKey.TAG_DELETED, arg = summary.tag.name))
                emitEffect(AdminHomeEffect.NotifyOtherViewModelsChanged)
            }.onFailure {
                emitEffect(AdminHomeEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                reloadLatestSnapshotIntoState()
            }
        }
    }

    // --- Home Folder CRUD, Membership & Reordering ---

    private fun handleOpenFolder(folderId: Long) {
        if (_state.value.folders.none { it.folder.id == folderId }) return
        _state.update { it.copy(activeModal = AdminHomeModal.FolderContents(folderId = folderId)) }
    }

    private fun handleOpenFolderActions(folderId: Long) {
        if (_state.value.folders.none { it.folder.id == folderId }) return
        _state.update { it.copy(activeModal = AdminHomeModal.FolderActions(folderId = folderId)) }
    }

    private fun handleToggleFolderReorderMode() {
        _state.update { current ->
            val modal = current.activeModal as? AdminHomeModal.FolderContents ?: return@update current
            val folderItem = current.folders.firstOrNull { it.folder.id == modal.folderId } ?: return@update current
            val allowReorder = current.sortOrder == LiteAppsSortOrder.MANUAL && folderItem.items.size > 1
            current.copy(activeModal = modal.copy(isReorderMode = if (allowReorder) !modal.isReorderMode else false))
        }
    }

    private fun handleMoveFolderMember(folderId: Long, liteAppKey: String, moveUp: Boolean) {
        val current = _state.value
        if (current.sortOrder != LiteAppsSortOrder.MANUAL) return
        val folderItem = current.folders.firstOrNull { it.folder.id == folderId } ?: return
        val ordered = folderItem.items.toMutableList()
        val index = ordered.indexOfFirst { it.liteApp.key == liteAppKey }
        if (index == -1) return
        val targetIndex = if (moveUp) index - 1 else index + 1
        if (targetIndex !in ordered.indices) return

        val moving = ordered.removeAt(index)
        ordered.add(targetIndex, moving)
        val orderByKey = ordered.mapIndexed { idx, item -> item.liteApp.key to idx.toLong() }.toMap()
        val orderedKeys = ordered.map { it.liteApp.key }

        mutationCounter.incrementAndGet()
        _state.update { state ->
            val updatedItems = state.allItems.map { item ->
                val newOrder = orderByKey[item.liteApp.key]
                if (newOrder != null) item.copy(folderDisplayOrder = newOrder) else item
            }
            recomputeDerivedState(state.copy(allItems = updatedItems))
        }

        enqueuePersistenceWrite {
            runCancellableCatching {
                liteAppRepository.reorderFolderMembers(folderId, orderedKeys)
            }.onFailure {
                emitEffect(AdminHomeEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                reloadLatestSnapshotIntoState()
            }
        }
    }

    private fun handleOpenCreateFolder(preselectedAppKeys: Set<String>, returnToFolderId: Long?) {
        val validKeys = _state.value.allItems.map { it.liteApp.key }.toSet()
        val validReturnId = returnToFolderId?.takeIf { id -> _state.value.folders.any { it.folder.id == id } }
        _state.update {
            it.copy(
                activeModal = AdminHomeModal.CreateFolder(
                    selectedAppKeys = preselectedAppKeys.intersect(validKeys),
                    returnToFolderId = validReturnId,
                ),
            )
        }
    }

    private fun handleUpdateFolderDraftName(name: String) {
        _state.update { current ->
            val updatedModal = when (val modal = current.activeModal) {
                is AdminHomeModal.CreateFolder -> modal.copy(draftName = name, error = null)
                is AdminHomeModal.RenameFolder -> modal.copy(draftName = name, error = null)
                else -> return@update current
            }
            current.copy(activeModal = updatedModal)
        }
    }

    private fun handleToggleFolderDraftAppSelection(liteAppKey: String) {
        _state.update { current ->
            val updatedModal = when (val modal = current.activeModal) {
                is AdminHomeModal.CreateFolder -> {
                    val next = if (liteAppKey in modal.selectedAppKeys) {
                        modal.selectedAppKeys - liteAppKey
                    } else {
                        modal.selectedAppKeys + liteAppKey
                    }
                    modal.copy(selectedAppKeys = next)
                }
                is AdminHomeModal.ManageFolderApps -> {
                    val next = if (liteAppKey in modal.selectedAppKeys) {
                        modal.selectedAppKeys - liteAppKey
                    } else {
                        modal.selectedAppKeys + liteAppKey
                    }
                    modal.copy(selectedAppKeys = next)
                }
                else -> return@update current
            }
            current.copy(activeModal = updatedModal)
        }
    }

    private fun handleSubmitCreateFolder() {
        val modal = _state.value.activeModal as? AdminHomeModal.CreateFolder ?: return
        val normalizedName = AdminUrlValidators.normalizeFolderName(modal.draftName).getOrElse { error ->
            _state.update {
                it.copy(activeModal = modal.copy(error = error.message ?: INVALID_FOLDER_ERROR))
            }
            return
        }
        val current = _state.value
        if (current.folders.any { it.folder.name.equals(normalizedName, ignoreCase = true) }) {
            _state.update {
                it.copy(activeModal = modal.copy(error = DUPLICATE_FOLDER_ERROR))
            }
            return
        }
        val initialOrder = HomeFolderPolicy.computeInitialFolderDisplayOrder(
            selectedAppKeys = modal.selectedAppKeys,
            allItems = current.allItems,
            existingFolders = current.folders.map { it.folder },
        )
        val orderedMemberKeys = current.allItems
            .asSequence()
            .filter { it.liteApp.key in modal.selectedAppKeys }
            .map { it.liteApp.key }
            .toList()

        val createSeq = mutationCounter.incrementAndGet()
        _state.update { it.copy(activeModal = null) }
        enqueuePersistenceWrite {
            runCancellableCatching {
                liteAppRepository.createFolderWithMembers(
                    name = normalizedName,
                    displayOrder = initialOrder,
                    memberKeys = orderedMemberKeys,
                )
            }.onSuccess { created ->
                if (created != null) {
                    val shouldDefer = persistenceQueue.withLock {
                        if (mutationCounter.get() != createSeq || persistenceQueue.hasQueuedLocked()) {
                            pendingSnapshotReload = true
                            true
                        } else {
                            false
                        }
                    }
                    if (!shouldDefer) {
                        val memberOrderByKey = orderedMemberKeys.mapIndexed { idx, key -> key to idx.toLong() }.toMap()
                        var appliedDirectly = false
                        _state.update { state ->
                            if (mutationCounter.get() != createSeq) {
                                return@update state
                            }
                            appliedDirectly = true
                            val updatedItems = state.allItems.map { item ->
                                val memberOrder = memberOrderByKey[item.liteApp.key]
                                if (memberOrder != null) {
                                    item.copy(
                                        folderId = created.id,
                                        folderName = created.name,
                                        folderDisplayOrder = memberOrder,
                                    )
                                } else {
                                    item
                                }
                            }
                            val updatedFolders = if (state.folders.any { it.folder.id == created.id }) {
                                state.folders
                            } else {
                                state.folders + HomeFolderItemUi(folder = created, items = emptyList())
                            }
                            recomputeDerivedState(
                                state.copy(allItems = updatedItems, folders = updatedFolders),
                            )
                        }
                        if (!appliedDirectly) {
                            persistenceQueue.withLock {
                                pendingSnapshotReload = true
                            }
                        }
                    }
                    emitEffect(AdminHomeEffect.ShowToast(AdminToastKey.FOLDER_CREATED, arg = created.name))
                    emitEffect(AdminHomeEffect.NotifyOtherViewModelsChanged)
                } else {
                    emitEffect(AdminHomeEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                    reloadLatestSnapshotIntoState()
                }
            }.onFailure {
                emitEffect(AdminHomeEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                reloadLatestSnapshotIntoState()
            }
        }
    }

    private fun handleOpenManageFolderApps(folderId: Long, returnToFolder: Boolean) {
        val folderItem = _state.value.folders.firstOrNull { it.folder.id == folderId } ?: return
        _state.update {
            it.copy(
                activeModal = AdminHomeModal.ManageFolderApps(
                    folderId = folderItem.folder.id,
                    selectedAppKeys = folderItem.items.map { item -> item.liteApp.key }.toSet(),
                    returnToFolder = returnToFolder,
                ),
            )
        }
    }

    private fun handleSubmitManageFolderApps() {
        val modal = _state.value.activeModal as? AdminHomeModal.ManageFolderApps ?: return
        val current = _state.value
        val folderItem = current.folders.firstOrNull { it.folder.id == modal.folderId } ?: run {
            _state.update { it.copy(activeModal = null) }
            return
        }
        val retainedKeys = HomeFolderPolicy.sortFolderMembers(folderItem.items, LiteAppsSortOrder.MANUAL)
            .asSequence()
            .map { it.liteApp.key }
            .filter { it in modal.selectedAppKeys }
            .toList()
        val retainedSet = retainedKeys.toSet()
        val addedKeys = current.allItems
            .asSequence()
            .map { it.liteApp.key }
            .filter { it in modal.selectedAppKeys && it !in retainedSet }
            .toList()
        val orderedKeys = retainedKeys + addedKeys
        val orderByKey = orderedKeys.mapIndexed { idx, key -> key to idx.toLong() }.toMap()
        val nextModal = if (modal.returnToFolder) AdminHomeModal.FolderContents(modal.folderId) else null

        mutationCounter.incrementAndGet()
        _state.update { state ->
            val updatedItems = state.allItems.map { item ->
                val newOrder = orderByKey[item.liteApp.key]
                when {
                    newOrder != null -> item.copy(
                        folderId = folderItem.folder.id,
                        folderName = folderItem.folder.name,
                        folderDisplayOrder = newOrder,
                    )
                    item.folderId == folderItem.folder.id -> item.copy(
                        folderId = null,
                        folderName = null,
                        folderDisplayOrder = null,
                    )
                    else -> item
                }
            }
            recomputeDerivedState(state.copy(allItems = updatedItems, activeModal = nextModal))
        }

        enqueuePersistenceWrite {
            runCancellableCatching {
                liteAppRepository.setFolderMembers(modal.folderId, orderedKeys)
            }.onSuccess { updated ->
                if (updated) {
                    emitEffect(AdminHomeEffect.ShowToast(AdminToastKey.FOLDER_UPDATED, arg = folderItem.folder.name))
                    emitEffect(AdminHomeEffect.NotifyOtherViewModelsChanged)
                } else {
                    emitEffect(AdminHomeEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                    reloadLatestSnapshotIntoState()
                }
            }.onFailure {
                emitEffect(AdminHomeEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                reloadLatestSnapshotIntoState()
            }
        }
    }

    private fun handleOpenRenameFolder(folderId: Long, returnToFolder: Boolean) {
        val folderItem = _state.value.folders.firstOrNull { it.folder.id == folderId } ?: return
        _state.update {
            it.copy(
                activeModal = AdminHomeModal.RenameFolder(
                    folderId = folderItem.folder.id,
                    originalName = folderItem.folder.name,
                    draftName = folderItem.folder.name,
                    returnToFolder = returnToFolder,
                ),
            )
        }
    }

    private fun handleSubmitRenameFolder() {
        val modal = _state.value.activeModal as? AdminHomeModal.RenameFolder ?: return
        val normalizedName = AdminUrlValidators.normalizeFolderName(modal.draftName).getOrElse { error ->
            _state.update {
                it.copy(activeModal = modal.copy(error = error.message ?: INVALID_FOLDER_ERROR))
            }
            return
        }
        val current = _state.value
        if (current.folders.any { it.folder.id != modal.folderId && it.folder.name.equals(normalizedName, ignoreCase = true) }) {
            _state.update {
                it.copy(activeModal = modal.copy(error = DUPLICATE_FOLDER_ERROR))
            }
            return
        }
        val nextModal = if (modal.returnToFolder) AdminHomeModal.FolderContents(modal.folderId) else null
        if (normalizedName == modal.originalName) {
            _state.update { it.copy(activeModal = nextModal) }
            return
        }

        mutationCounter.incrementAndGet()
        _state.update { state ->
            val updatedFolders = state.folders.map { existing ->
                if (existing.folder.id == modal.folderId) {
                    existing.copy(folder = existing.folder.copy(name = normalizedName))
                } else {
                    existing
                }
            }
            val updatedItems = state.allItems.map { item ->
                if (item.folderId == modal.folderId) item.copy(folderName = normalizedName) else item
            }
            recomputeDerivedState(
                state.copy(allItems = updatedItems, folders = updatedFolders, activeModal = nextModal),
            )
        }

        enqueuePersistenceWrite {
            runCancellableCatching {
                liteAppRepository.renameFolder(modal.folderId, normalizedName)
            }.onSuccess { renamed ->
                if (renamed) {
                    emitEffect(AdminHomeEffect.ShowToast(AdminToastKey.FOLDER_RENAMED, arg = normalizedName))
                    emitEffect(AdminHomeEffect.NotifyOtherViewModelsChanged)
                } else {
                    emitEffect(AdminHomeEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                    reloadLatestSnapshotIntoState()
                }
            }.onFailure {
                emitEffect(AdminHomeEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                reloadLatestSnapshotIntoState()
            }
        }
    }

    private fun handleRequestDeleteFolder(folderId: Long) {
        val folderItem = _state.value.folders.firstOrNull { it.folder.id == folderId } ?: return
        _state.update {
            it.copy(
                activeModal = AdminHomeModal.ConfirmDeleteFolder(
                    folderId = folderItem.folder.id,
                    folderName = folderItem.folder.name,
                    memberCount = folderItem.items.size,
                ),
            )
        }
    }

    private fun handleConfirmDeleteFolder(folderId: Long) {
        val folderItem = _state.value.folders.firstOrNull { it.folder.id == folderId }
        _state.update { it.copy(activeModal = null) }
        if (folderItem == null) return

        mutationCounter.incrementAndGet()
        _state.update { state ->
            val updatedFolders = state.folders.filterNot { it.folder.id == folderId }
            val updatedItems = state.allItems.map { item ->
                if (item.folderId == folderId) {
                    item.copy(folderId = null, folderName = null, folderDisplayOrder = null)
                } else {
                    item
                }
            }
            recomputeDerivedState(state.copy(allItems = updatedItems, folders = updatedFolders))
        }

        enqueuePersistenceWrite {
            runCancellableCatching {
                liteAppRepository.deleteFolder(folderId)
            }.onSuccess {
                emitEffect(AdminHomeEffect.ShowToast(AdminToastKey.FOLDER_DELETED, arg = folderItem.folder.name))
                emitEffect(AdminHomeEffect.NotifyOtherViewModelsChanged)
            }.onFailure {
                emitEffect(AdminHomeEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                reloadLatestSnapshotIntoState()
            }
        }
    }

    private fun handleRequestMoveToFolder(liteAppKey: String, returnToFolderId: Long?) {
        val item = findItemByKey(liteAppKey) ?: return
        val validReturnId = returnToFolderId?.takeIf { id -> _state.value.folders.any { it.folder.id == id } }
        _state.update {
            it.copy(
                activeModal = AdminHomeModal.MoveToFolder(
                    liteAppKey = item.liteApp.key,
                    liteAppName = item.liteApp.name,
                    currentFolderId = item.folderId,
                    returnToFolderId = validReturnId,
                ),
            )
        }
    }

    private fun handleConfirmMoveToFolder(liteAppKey: String, targetFolderId: Long?) {
        val current = _state.value
        val item = findItemByKey(liteAppKey) ?: run {
            _state.update { it.copy(activeModal = null) }
            return
        }
        val moveModal = current.activeModal as? AdminHomeModal.MoveToFolder
        val returnFolderId = moveModal?.returnToFolderId?.takeIf { id -> current.folders.any { it.folder.id == id } }
        val nextModal = returnFolderId?.let { AdminHomeModal.FolderContents(it) }
        if (item.folderId == targetFolderId) {
            _state.update { it.copy(activeModal = nextModal) }
            return
        }
        val targetFolder = targetFolderId?.let { id -> current.folders.firstOrNull { it.folder.id == id } }
        if (targetFolderId != null && targetFolder == null) {
            _state.update { it.copy(activeModal = nextModal) }
            return
        }
        val nextMemberOrder = targetFolder?.let { folder ->
            (folder.items.mapNotNull { it.folderDisplayOrder }.maxOrNull() ?: -1L) + 1L
        }

        mutationCounter.incrementAndGet()
        _state.update { state ->
            val updatedItems = state.allItems.map { existing ->
                if (existing.liteApp.key == liteAppKey) {
                    existing.copy(
                        folderId = targetFolder?.folder?.id,
                        folderName = targetFolder?.folder?.name,
                        folderDisplayOrder = nextMemberOrder,
                    )
                } else {
                    existing
                }
            }
            recomputeDerivedState(state.copy(allItems = updatedItems, activeModal = nextModal))
        }

        enqueuePersistenceWrite {
            runCancellableCatching {
                liteAppRepository.setLiteAppFolder(liteAppKey, targetFolderId)
            }.onSuccess { updated ->
                if (updated) {
                    emitEffect(AdminHomeEffect.ShowToast(AdminToastKey.LITE_APP_FOLDER_UPDATED, arg = item.liteApp.name))
                    emitEffect(AdminHomeEffect.NotifyOtherViewModelsChanged)
                } else {
                    emitEffect(AdminHomeEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                    reloadLatestSnapshotIntoState()
                }
            }.onFailure {
                emitEffect(AdminHomeEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                reloadLatestSnapshotIntoState()
            }
        }
    }

    private fun handleDismissModal() {
        _state.update { current ->
            val returnFolderId = when (val modal = current.activeModal) {
                is AdminHomeModal.LiteAppActions -> modal.returnToFolderId
                is AdminHomeModal.MoveToFolder -> modal.returnToFolderId
                is AdminHomeModal.CreateFolder -> modal.returnToFolderId
                is AdminHomeModal.ManageFolderApps -> modal.folderId.takeIf { modal.returnToFolder }
                is AdminHomeModal.RenameFolder -> modal.folderId.takeIf { modal.returnToFolder }
                else -> null
            }
            val nextModal = returnFolderId
                ?.takeIf { id -> current.folders.any { it.folder.id == id } }
                ?.let { AdminHomeModal.FolderContents(it) }
            current.copy(activeModal = nextModal)
        }
    }

    // --- Snapshot Loading & Derived State ---

    private fun launchRefresh(showLoading: Boolean) {
        if (showLoading) {
            _state.update { it.copy(isLoading = true) }
        }
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            while (true) {
                awaitPendingPersistenceWrites()
                val seqBefore = mutationCounter.get()
                val snapshotResult = runCancellableCatching {
                    loadHomeSnapshot(_state.value.allItems.associateBy { it.liteApp.key })
                }
                coroutineContext.ensureActive()
                val snapshot = snapshotResult.getOrElse {
                    _state.update { it.copy(isLoading = false) }
                    emitEffect(AdminHomeEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                    return@launch
                }
                if (mutationCounter.get() != seqBefore || hasPendingPersistenceWrites()) {
                    continue
                }
                applySnapshotToState(snapshot)
                break
            }
        }
    }

    private suspend fun reloadLatestSnapshotIntoState() {
        val shouldDeferBeforeLoad = persistenceQueue.withLock {
            if (persistenceQueue.hasQueuedLocked()) {
                pendingSnapshotReload = true
                true
            } else {
                false
            }
        }
        if (shouldDeferBeforeLoad) return

        val seqBefore = mutationCounter.get()
        val snapshot = runCancellableCatching {
            loadHomeSnapshot(_state.value.allItems.associateBy { it.liteApp.key })
        }.getOrNull() ?: return
        val shouldDeferAfterLoad = persistenceQueue.withLock {
            if (mutationCounter.get() != seqBefore || persistenceQueue.hasQueuedLocked()) {
                pendingSnapshotReload = true
                true
            } else {
                false
            }
        }
        if (shouldDeferAfterLoad) return
        applySnapshotToState(snapshot)
    }

    private suspend fun syncTagsNowOrDefer() {
        val syncNow = persistenceQueue.withLock {
            if (!persistenceQueue.hasQueuedLocked() && !pendingSnapshotReload) {
                pendingTagRefresh = false
                true
            } else {
                pendingTagRefresh = true
                false
            }
        }
        if (syncNow) {
            syncTagsFromDb()
        }
    }

    private suspend fun syncTagsFromDb() {
        val allTags = liteAppRepository.getAllTags()
        val tagIdsByLiteApp = liteAppRepository.getTagIdsByLiteApp()
        _state.update { current ->
            val updatedItems = current.allItems.map { item ->
                item.copy(tagIds = tagIdsByLiteApp[item.liteApp.key].orEmpty())
            }
            val updatedTags = buildTagSummaries(allTags = allTags, items = updatedItems)
            val validSelectedTagId = current.selectedTagId?.takeIf { selectedId ->
                updatedTags.any { it.tag.id == selectedId }
            }
            recomputeDerivedState(
                current.copy(
                    allItems = updatedItems,
                    tags = updatedTags,
                    selectedTagId = validSelectedTagId,
                ),
            )
        }
    }

    private fun applySnapshotToState(snapshot: HomeSnapshot) {
        _state.update { current ->
            val validSelectedTagId = current.selectedTagId?.takeIf { selectedId ->
                snapshot.tags.any { it.tag.id == selectedId }
            }
            val folderItems = HomeFolderPolicy.buildFolderItems(
                folders = snapshot.folders,
                items = snapshot.items,
                sortOrder = snapshot.sortOrder,
            )
            val updatedModal = AdminHomeModalReconciler.reconcile(
                modal = current.activeModal,
                items = snapshot.items,
                tags = snapshot.tags,
                folders = folderItems,
                sortOrder = snapshot.sortOrder,
            )
            recomputeDerivedState(
                current.copy(
                    isLoading = false,
                    allItems = snapshot.items,
                    folders = folderItems,
                    tags = snapshot.tags,
                    selectedTagId = validSelectedTagId,
                    viewMode = snapshot.viewMode,
                    sortOrder = snapshot.sortOrder,
                    sandboxLabels = snapshot.sandboxLabels,
                    disabledSandboxes = snapshot.disabledSandboxes,
                    customProfiles = snapshot.customProfiles,
                    supportsMultiProfile = snapshot.supportsMultiProfile,
                    activeBrowserTaskCount = snapshot.activeBrowserTaskCount,
                    activeModal = updatedModal,
                ),
            )
        }
    }

    private suspend fun loadHomeSnapshot(
        previousItemsByKey: Map<String, HomeLiteAppItemUi>,
    ): HomeSnapshot = withContext(ioDispatcher) {
        val liteApps = liteAppRepository.getLiteAppsForHome()
        val allTags = liteAppRepository.getAllTags()
        val tagIdsByLiteApp = liteAppRepository.getTagIdsByLiteApp()
        val allFolders = liteAppRepository.getAllFolders()
        val folderById = allFolders.associateBy { it.id }
        val membershipByAppKey = liteAppRepository.getAllFolderMemberships().associateBy { it.liteAppKey }
        val sandboxSnapshot = sandboxSnapshotLoader.loadUiSnapshot(
            supportsMultiProfileProvider = {
                biometricCapabilityGateway?.isMultiProfileSupported() ?: true
            },
        )
        val viewMode = prefsRepository.getLiteAppsViewMode()
        val sortOrder = prefsRepository.getLiteAppsSortOrder()
        val activeTasks = sandboxRuntimeGateway.snapshotActiveTasks()

        val items = liteApps.map { app ->
            val resolved = sandboxSnapshot.resolveSelection(app.sandbox)
            val iconInfo = LiteAppIconStore.existingIconInfoOrNull(filesDir, app.key, ioDispatcher)
            val prev = previousItemsByKey[app.key]
            val iconVersion = resolveIconVersion(prev = prev, iconInfo = iconInfo)
            val membership = membershipByAppKey[app.key]
            val folder = membership?.let { folderById[it.folderId] }
            HomeLiteAppItemUi(
                liteApp = app,
                sandbox = resolved.sandbox,
                sandboxLabel = resolved.displayLabel,
                iconFile = iconInfo?.file,
                iconVersion = iconVersion,
                tagIds = tagIdsByLiteApp[app.key].orEmpty(),
                sandboxId = resolved.sandboxId,
                customProfile = resolved.customProfile,
                folderId = folder?.id,
                folderName = folder?.name,
                folderDisplayOrder = membership?.displayOrder,
            )
        }

        val tagSummaries = buildTagSummaries(allTags = allTags, items = items)

        HomeSnapshot(
            items = items,
            folders = allFolders,
            tags = tagSummaries,
            viewMode = viewMode,
            sortOrder = sortOrder,
            sandboxLabels = sandboxSnapshot.labelsBySandbox,
            disabledSandboxes = sandboxSnapshot.disabledSandboxes,
            customProfiles = sandboxSnapshot.customProfiles,
            supportsMultiProfile = sandboxSnapshot.supportsMultiProfile,
            activeBrowserTaskCount = activeTasks.totalBrowserTasks,
        )
    }

    private fun resolveIconVersion(
        prev: HomeLiteAppItemUi?,
        iconInfo: LiteAppIconStore.IconFileInfo?,
    ): Long = when {
        iconInfo != null -> {
            val prevPath = prev?.iconFile?.let(::safePath)
            val nextPath = safePath(iconInfo.file)
            if (prev != null && prevPath == nextPath) {
                maxOf(prev.iconVersion, iconInfo.lastModifiedMs)
            } else {
                maxOf(iconInfo.lastModifiedMs, (prev?.iconVersion ?: 0L) + 1L)
            }
        }
        prev?.iconFile != null -> maxOf(clock(), prev.iconVersion + 1L)
        else -> prev?.iconVersion ?: 0L
    }

    private fun safePath(file: File): String =
        runCatching { file.canonicalPath }.getOrElse { file.path }

    private fun buildTagSummaries(
        allTags: List<Tag>,
        items: List<HomeLiteAppItemUi>,
    ): List<TagSummaryUi> {
        val countsByTagId = countTagAssignments(items)
        return allTags.map { tag ->
            TagSummaryUi(tag = tag, liteAppCount = countsByTagId[tag.id] ?: 0)
        }
    }

    private fun recomputeTagCounts(
        tags: List<TagSummaryUi>,
        items: List<HomeLiteAppItemUi>,
    ): List<TagSummaryUi> {
        val countsByTagId = countTagAssignments(items)
        return tags.map { summary ->
            summary.copy(liteAppCount = countsByTagId[summary.tag.id] ?: 0)
        }
    }

    private fun countTagAssignments(items: List<HomeLiteAppItemUi>): Map<Long, Int> {
        val countsByTagId = HashMap<Long, Int>()
        for (item in items) {
            for (tagId in item.tagIds) {
                countsByTagId[tagId] = (countsByTagId[tagId] ?: 0) + 1
            }
        }
        return countsByTagId
    }

    private fun recomputeDerivedState(state: AdminHomeUiState): AdminHomeUiState {
        val sortedAll = HomeFolderPolicy.sortLiteApps(state.allItems, state.sortOrder)
        val folderItems = HomeFolderPolicy.buildFolderItems(
            folders = state.folders.map { it.folder },
            items = sortedAll,
            sortOrder = state.sortOrder,
        )
        val visibleEntries = HomeFolderPolicy.computeVisibleEntries(
            allItems = sortedAll,
            folderItems = folderItems,
            selectedTagId = state.selectedTagId,
            searchQuery = state.searchQuery,
            sortOrder = state.sortOrder,
        )
        val visibleApps = visibleEntries.mapNotNull { (it as? HomeEntryUi.LiteApp)?.item }
        val canReorder = HomeFolderPolicy.canReorderHome(
            sortOrder = state.sortOrder,
            searchQuery = state.searchQuery,
            selectedTagId = state.selectedTagId,
            visibleEntries = visibleEntries,
        )
        val reconciledModal = AdminHomeModalReconciler.reconcile(
            modal = state.activeModal,
            items = sortedAll,
            tags = state.tags,
            folders = folderItems,
            sortOrder = state.sortOrder,
        )
        return state.copy(
            allItems = sortedAll,
            folders = folderItems,
            visibleEntries = visibleEntries,
            visibleItems = visibleApps,
            canReorder = canReorder,
            isReorderMode = if (canReorder) state.isReorderMode else false,
            activeModal = reconciledModal,
        )
    }

    // --- Helpers & Single-Writer FIFO Queue ---

    private fun findItemByKey(key: String): HomeLiteAppItemUi? =
        _state.value.allItems.firstOrNull { it.liteApp.key == key }

    private fun dismissActionsModalIfOpen() {
        _state.update { current ->
            when (current.activeModal) {
                is AdminHomeModal.LiteAppActions,
                is AdminHomeModal.IncognitoEditPrompt,
                is AdminHomeModal.FolderContents,
                is AdminHomeModal.FolderActions,
                -> current.copy(activeModal = null)
                else -> current
            }
        }
    }

    private suspend fun awaitPendingPersistenceWrites() {
        persistenceQueue.awaitIdle()
    }

    private fun hasPendingPersistenceWrites(): Boolean = persistenceQueue.hasPending()

    private fun enqueuePersistenceWrite(op: suspend () -> Unit) {
        persistenceQueue.enqueue(op)
    }

    private fun emitEffect(effect: AdminHomeEffect) {
        _effects.emitBuffered(viewModelScope, effect)
    }

    private data class HomeSnapshot(
        val items: List<HomeLiteAppItemUi>,
        val folders: List<Folder>,
        val tags: List<TagSummaryUi>,
        val viewMode: LiteAppsViewMode,
        val sortOrder: LiteAppsSortOrder,
        val sandboxLabels: Map<Sandbox, String>,
        val disabledSandboxes: Set<Sandbox>,
        val customProfiles: List<CustomSandboxProfile>,
        val supportsMultiProfile: Boolean,
        val activeBrowserTaskCount: Int,
    )

    companion object {
        private const val INVALID_TAG_ERROR: String = "Invalid tag name"
        private const val DUPLICATE_TAG_ERROR: String = "Tag already exists"
        private const val INVALID_FOLDER_ERROR: String = "Invalid folder name"
        private const val DUPLICATE_FOLDER_ERROR: String = "Folder already exists"
    }
}
