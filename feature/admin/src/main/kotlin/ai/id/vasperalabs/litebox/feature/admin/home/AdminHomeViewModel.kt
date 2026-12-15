package ai.id.vasperalabs.litebox.feature.admin.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import ai.id.vasperalabs.litebox.core.database.LiteAppRepository
import ai.id.vasperalabs.litebox.core.database.SandboxPolicyRepository
import ai.id.vasperalabs.litebox.core.domain.SerializedWriteQueue
import ai.id.vasperalabs.litebox.core.domain.emitBuffered
import ai.id.vasperalabs.litebox.core.domain.runCancellableCatching
import ai.id.vasperalabs.litebox.core.domain.sandbox.SandboxUiSnapshotLoader
import ai.id.vasperalabs.litebox.core.model.BrowserDestination
import ai.id.vasperalabs.litebox.core.model.CustomSandboxProfile
import ai.id.vasperalabs.litebox.core.model.LiteAppLaunchRequest
import ai.id.vasperalabs.litebox.core.model.LiteAppsSortOrder
import ai.id.vasperalabs.litebox.core.model.LiteAppsViewMode
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.model.Tag
import ai.id.vasperalabs.litebox.core.prefs.PrefsRepository
import ai.id.vasperalabs.litebox.core.ui.icons.LiteAppIconStore
import ai.id.vasperalabs.litebox.feature.admin.AdminToastKey
import ai.id.vasperalabs.litebox.feature.admin.BiometricCapabilityGateway
import ai.id.vasperalabs.litebox.feature.admin.PinShortcutOutcome
import ai.id.vasperalabs.litebox.feature.admin.SandboxRuntimeGateway
import ai.id.vasperalabs.litebox.feature.admin.ShortcutPinGateway
import ai.id.vasperalabs.litebox.feature.admin.create.AdminUrlValidators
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
import java.util.Locale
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
            is AdminHomeEvent.MoveLiteApp -> handleMoveLiteApp(event.key, event.moveUp)
            is AdminHomeEvent.OpenLiteApp -> handleOpenLiteApp(event.key)
            is AdminHomeEvent.OpenLiteAppActions -> handleOpenLiteAppActions(event.key)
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
            AdminHomeEvent.DismissModal -> _state.update { it.copy(activeModal = null) }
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

    private fun handleMoveLiteApp(key: String, moveUp: Boolean) {
        val current = _state.value
        if (!current.canReorder) return

        val ordered = current.visibleItems.toMutableList()
        val index = ordered.indexOfFirst { it.liteApp.key == key }
        if (index == -1) return

        val targetIndex = if (moveUp) index - 1 else index + 1
        if (targetIndex !in ordered.indices) return

        val moving = ordered.removeAt(index)
        ordered.add(targetIndex, moving)

        val reindexed = ordered.mapIndexed { idx, item ->
            item.copy(liteApp = item.liteApp.copy(displayOrder = idx.toLong()))
        }
        val orderedKeys = reindexed.map { it.liteApp.key }
        mutationCounter.incrementAndGet()
        _state.update { state ->
            recomputeDerivedState(state.copy(allItems = reindexed))
        }

        enqueuePersistenceWrite {
            runCancellableCatching {
                liteAppRepository.reorderLiteApps(orderedKeys)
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

    private fun handleOpenLiteAppActions(key: String) {
        val item = findItemByKey(key) ?: return
        _state.update { it.copy(activeModal = AdminHomeModal.LiteAppActions(item)) }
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
                    activeModal = reconcileActiveModal(
                        modal = current.activeModal,
                        items = updatedItems,
                        tags = updatedTags,
                    ),
                ),
            )
        }
    }

    private fun applySnapshotToState(snapshot: HomeSnapshot) {
        _state.update { current ->
            val validSelectedTagId = current.selectedTagId?.takeIf { selectedId ->
                snapshot.tags.any { it.tag.id == selectedId }
            }
            val updatedModal = reconcileActiveModal(
                modal = current.activeModal,
                items = snapshot.items,
                tags = snapshot.tags,
            )
            recomputeDerivedState(
                current.copy(
                    isLoading = false,
                    allItems = snapshot.items,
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

    private fun reconcileActiveModal(
        modal: AdminHomeModal?,
        items: List<HomeLiteAppItemUi>,
        tags: List<TagSummaryUi>,
    ): AdminHomeModal? = when (modal) {
        null -> null
        is AdminHomeModal.CreateTag -> modal
        is AdminHomeModal.LiteAppActions -> {
            items.firstOrNull { it.liteApp.key == modal.item.liteApp.key }
                ?.let { AdminHomeModal.LiteAppActions(it) }
        }
        is AdminHomeModal.ChangeSandbox -> {
            items.firstOrNull { it.liteApp.key == modal.liteAppKey }?.let { refreshed ->
                modal.copy(
                    liteAppName = refreshed.liteApp.name,
                    currentSandbox = refreshed.sandbox,
                    currentSandboxId = refreshed.sandboxId,
                )
            }
        }
        is AdminHomeModal.ConfirmDeleteLiteApp -> {
            items.firstOrNull { it.liteApp.key == modal.liteAppKey }?.let { refreshed ->
                modal.copy(liteAppName = refreshed.liteApp.name)
            }
        }
        is AdminHomeModal.IncognitoEditPrompt -> {
            items.firstOrNull { it.liteApp.key == modal.liteAppKey }
                ?.takeIf { it.sandbox == Sandbox.INCOGNITO }
                ?.let { refreshed -> modal.copy(liteAppName = refreshed.liteApp.name) }
        }
        is AdminHomeModal.RenameTag -> {
            tags.firstOrNull { it.tag.id == modal.tagId }?.let { refreshed ->
                modal.copy(originalName = refreshed.tag.name)
            }
        }
        is AdminHomeModal.ConfirmDeleteTag -> {
            tags.firstOrNull { it.tag.id == modal.tagId }?.let { refreshed ->
                modal.copy(
                    tagName = refreshed.tag.name,
                    assignedCount = refreshed.liteAppCount,
                )
            }
        }
    }

    private suspend fun loadHomeSnapshot(
        previousItemsByKey: Map<String, HomeLiteAppItemUi>,
    ): HomeSnapshot = withContext(ioDispatcher) {
        val liteApps = liteAppRepository.getLiteAppsForHome()
        val allTags = liteAppRepository.getAllTags()
        val tagIdsByLiteApp = liteAppRepository.getTagIdsByLiteApp()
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
            HomeLiteAppItemUi(
                liteApp = app,
                sandbox = resolved.sandbox,
                sandboxLabel = resolved.displayLabel,
                iconFile = iconInfo?.file,
                iconVersion = iconVersion,
                tagIds = tagIdsByLiteApp[app.key].orEmpty(),
                sandboxId = resolved.sandboxId,
                customProfile = resolved.customProfile,
            )
        }

        val tagSummaries = buildTagSummaries(allTags = allTags, items = items)

        HomeSnapshot(
            items = items,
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
        val sortedAll = sortItems(state.allItems, state.sortOrder)
        val visible = filterItems(sortedAll, state.selectedTagId, state.searchQuery)
        // Review Focus #5: Manual reorder is enabled only for unfiltered MANUAL sort with >1 item.
        val canReorder = state.sortOrder == LiteAppsSortOrder.MANUAL &&
            state.searchQuery.isBlank() &&
            state.selectedTagId == null &&
            sortedAll.size > 1
        return state.copy(
            allItems = sortedAll,
            visibleItems = visible,
            canReorder = canReorder,
            isReorderMode = if (canReorder) state.isReorderMode else false,
        )
    }

    private fun sortItems(
        items: List<HomeLiteAppItemUi>,
        sortOrder: LiteAppsSortOrder,
    ): List<HomeLiteAppItemUi> = when (sortOrder) {
        LiteAppsSortOrder.MANUAL -> items.sortedWith(
            compareBy<HomeLiteAppItemUi>(
                { it.liteApp.displayOrder ?: Long.MAX_VALUE },
                { it.liteApp.name.lowercase(Locale.ROOT) },
                { it.liteApp.key },
            ),
        )
        LiteAppsSortOrder.ALPHABETICAL -> items.sortedWith(
            compareBy<HomeLiteAppItemUi>(
                { it.liteApp.name.lowercase(Locale.ROOT) },
                { it.liteApp.key },
            ),
        )
        LiteAppsSortOrder.SANDBOX -> items.sortedWith(
            compareBy<HomeLiteAppItemUi>(
                { if (it.sandboxId is SandboxId.BuiltIn) Sandbox.entries.indexOf(it.sandbox) else Sandbox.entries.size },
                { (it.customProfile?.displayName ?: it.sandboxId.storageKey).lowercase(Locale.ROOT) },
                { it.liteApp.displayOrder ?: Long.MAX_VALUE },
                { it.liteApp.name.lowercase(Locale.ROOT) },
                { it.liteApp.key },
            ),
        )
    }

    private fun filterItems(
        sortedItems: List<HomeLiteAppItemUi>,
        selectedTagId: Long?,
        searchQuery: String,
    ): List<HomeLiteAppItemUi> {
        val trimmedQuery = searchQuery.trim()
        if (selectedTagId == null && trimmedQuery.isEmpty()) {
            return sortedItems
        }
        return sortedItems.filter { item ->
            val matchesTag = selectedTagId == null || selectedTagId in item.tagIds
            val matchesSearch = trimmedQuery.isEmpty() ||
                item.liteApp.name.contains(trimmedQuery, ignoreCase = true) ||
                item.liteApp.startUrl.contains(trimmedQuery, ignoreCase = true)
            matchesTag && matchesSearch
        }
    }

    // --- Helpers & Single-Writer FIFO Queue ---

    private fun findItemByKey(key: String): HomeLiteAppItemUi? =
        _state.value.allItems.firstOrNull { it.liteApp.key == key }

    private fun dismissActionsModalIfOpen() {
        _state.update { current ->
            when (current.activeModal) {
                is AdminHomeModal.LiteAppActions,
                is AdminHomeModal.IncognitoEditPrompt,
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
    }
}
