package ai.id.vasperalabs.litebox.feature.admin.userscripts

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import ai.id.vasperalabs.litebox.core.database.LiteAppRepository
import ai.id.vasperalabs.litebox.core.domain.SerializedWriteQueue
import ai.id.vasperalabs.litebox.core.domain.emitBuffered
import ai.id.vasperalabs.litebox.core.domain.runCancellableCatching
import ai.id.vasperalabs.litebox.core.domain.userscripts.StoredUserScript
import ai.id.vasperalabs.litebox.core.domain.userscripts.UserScriptDiskStore
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.UserScriptRef
import ai.id.vasperalabs.litebox.core.network.HttpFetcher
import ai.id.vasperalabs.litebox.core.prefs.PrefsRepository
import ai.id.vasperalabs.litebox.core.rustbridge.RustCoreBridge
import ai.id.vasperalabs.litebox.feature.admin.AdminToastKey
import ai.id.vasperalabs.litebox.feature.admin.UserScriptTransferGateway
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
import uniffi.litebox_core.UserScriptRecord
import uniffi.litebox_core.UserScriptRunAt
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

/**
 * ViewModel owning `UserScriptsSettings` and `ACTION_VIEW content://` / SAF / URL external intake flows.
 *
 * Serializes disk/DB persistence mutations through a single-writer FIFO queue, executes Rust FFI
 * parsing on [defaultDispatcher], and executes disk/DB/HTTP/SAF I/O on [ioDispatcher].
 */
class UserScriptsSettingsViewModel(
    private val userScriptDiskStore: UserScriptDiskStore,
    private val liteAppRepository: LiteAppRepository,
    private val prefsRepository: PrefsRepository,
    httpFetcher: HttpFetcher,
    private val userScriptTransferGateway: UserScriptTransferGateway,
    private val parseUserscriptFn: suspend (String, String?) -> UserScriptRecord = RustCoreBridge::parseUserscript,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {
    private val _state = MutableStateFlow(UserScriptsUiState(isLoading = true))
    val state: StateFlow<UserScriptsUiState> = _state.asStateFlow()

    private val _effects = Channel<UserScriptsSettingsEffect>(Channel.BUFFERED)
    val effects: Flow<UserScriptsSettingsEffect> = _effects.receiveAsFlow()

    private val remoteFetcher = RemoteUserScriptFetcher(
        httpFetcher = httpFetcher,
        parseUserscriptFn = parseUserscriptFn,
        ioDispatcher = ioDispatcher,
        defaultDispatcher = defaultDispatcher,
    )

    private val mutationQueue = SerializedWriteQueue(scope = viewModelScope)
    private val mutationCounter = AtomicLong(0L)

    private var refreshJob: Job? = null
    private var externalImportJob: Job? = null
    private var installFromUrlJob: Job? = null
    private var isStale: Boolean = false
    private var lastLoadedRevision: Long = userScriptDiskStore.mutationRevision.value

    init {
        launchRefresh(showLoading = true)
    }

    /** Marks scripts state stale after sibling ViewModel persistence changes until Settings is active. */
    fun markStale() {
        isStale = true
    }

    /** Reloads persisted state when marked stale or when [UserScriptDiskStore.mutationRevision] changed. */
    fun refreshIfStale() {
        if (isStale || lastLoadedRevision != userScriptDiskStore.mutationRevision.value) {
            isStale = false
            refreshFromPersistence()
        }
    }

    /** Reloads scripts, visibility, and Lite-App attachments on host resume while preserving active modals. */
    fun refreshOnHostStart() {
        isStale = false
        launchRefresh(showLoading = _state.value.isLoading)
    }

    /** Reloads scripts and Lite-App targets after sibling ViewModel persistence changes. */
    fun refreshFromPersistence() {
        isStale = false
        launchRefresh(showLoading = _state.value.isLoading)
    }

    /** Dismisses any active modal and cancels in-flight external intake / URL fetch jobs cleanly. */
    fun dismissModal() {
        handleDismissModal()
    }

    /** Handles a typed user or host event for UserScripts settings and external script intake. */
    fun onEvent(event: UserScriptsSettingsEvent) {
        when (event) {
            UserScriptsSettingsEvent.DismissModal -> handleDismissModal()
            is UserScriptsSettingsEvent.ToggleUserscriptsVisible -> handleToggleUserscriptsVisible(event.visible)
            UserScriptsSettingsEvent.OpenCreateScript -> handleOpenCreateScript()
            is UserScriptsSettingsEvent.UpdateCreateScriptDraft -> handleUpdateCreateScriptDraft(event)
            UserScriptsSettingsEvent.ConfirmCreateScript -> handleConfirmCreateScript()
            is UserScriptsSettingsEvent.OpenManageAssignments -> handleOpenManageAssignments(event.fileName)
            is UserScriptsSettingsEvent.ToggleAssignmentTarget -> handleToggleAssignmentTarget(event.liteAppKey)
            UserScriptsSettingsEvent.SaveAssignments -> handleSaveAssignments()
            is UserScriptsSettingsEvent.RequestDeleteScript -> handleRequestDeleteScript(event.fileName)
            UserScriptsSettingsEvent.ConfirmDeleteScript -> handleConfirmDeleteScript()
            UserScriptsSettingsEvent.RequestImportLocalScript ->
                emitEffect(UserScriptsSettingsEffect.OpenLocalScriptPicker)
            is UserScriptsSettingsEvent.ImportExternalUri -> handleImportExternalUri(event.uriString)
            UserScriptsSettingsEvent.OpenInstallFromUrl ->
                setActiveModal(UserScriptsSettingsModal.InstallFromUrl())
            is UserScriptsSettingsEvent.UpdateInstallUrlDraft -> handleUpdateInstallUrlDraft(event.url)
            UserScriptsSettingsEvent.ConfirmFetchInstallFromUrl -> handleConfirmFetchInstallFromUrl()
            is UserScriptsSettingsEvent.PresentExternalScriptReview ->
                handlePresentExternalScriptReview(event.suggestedFileName, event.rawSource)
            is UserScriptsSettingsEvent.ToggleExternalReviewTarget -> handleToggleExternalReviewTarget(event.liteAppKey)
            UserScriptsSettingsEvent.ConfirmReviewInstall -> handleConfirmReviewInstall()
            UserScriptsSettingsEvent.OpenLibrary -> emitEffect(UserScriptsSettingsEffect.NavigateToLibrary)
        }
    }

    override fun onCleared() {
        super.onCleared()
        refreshJob?.cancel()
        refreshJob = null
        externalImportJob?.cancel()
        externalImportJob = null
        installFromUrlJob?.cancel()
        installFromUrlJob = null
        mutationQueue.cancelAndClear()
    }

    private fun handleDismissModal() {
        installFromUrlJob?.cancel()
        installFromUrlJob = null
        externalImportJob?.cancel()
        externalImportJob = null
        setActiveModal(null)
    }

    private fun handleToggleUserscriptsVisible(visible: Boolean) {
        mutationCounter.incrementAndGet()
        _state.update { it.copy(userscriptsVisible = visible) }
        mutationQueue.enqueue {
            runCancellableCatching {
                prefsRepository.setUserscriptsVisible(visible)
            }.onFailure {
                emitEffect(UserScriptsSettingsEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                reloadScriptsIntoState()
            }
        }
    }

    private fun handleOpenCreateScript() {
        setActiveModal(
            UserScriptsSettingsModal.CreateScript(
                nameDraft = "",
                matchDraft = DEFAULT_CREATE_MATCH_PATTERN,
                openEditorAfterCreate = true,
                error = null,
                isSaving = false,
            ),
        )
    }

    private fun handleUpdateCreateScriptDraft(event: UserScriptsSettingsEvent.UpdateCreateScriptDraft) {
        updateActiveModal { modal ->
            val current = modal as? UserScriptsSettingsModal.CreateScript ?: return@updateActiveModal modal
            current.copy(
                nameDraft = event.name ?: current.nameDraft,
                matchDraft = event.matchPattern ?: current.matchDraft,
                openEditorAfterCreate = event.openEditorAfterCreate ?: current.openEditorAfterCreate,
                error = null,
            )
        }
    }

    private fun handleConfirmCreateScript() {
        val modal = _state.value.activeModal as? UserScriptsSettingsModal.CreateScript ?: return
        if (modal.isSaving) return

        val validationError = validateCreateDraft(modal.nameDraft, modal.matchDraft)
        if (validationError != null) {
            setActiveModal(modal.copy(error = validationError))
            return
        }

        val cleanName = modal.nameDraft.trim()
        val effectiveMatch = modal.matchDraft.trim().ifEmpty { ALL_HTTP_MATCH_PATTERN }
        val template = UserScriptsCatalogParser.buildNewUserScriptTemplate(
            scriptName = cleanName,
            matchPattern = effectiveMatch,
        )

        mutationCounter.incrementAndGet()
        setActiveModal(modal.copy(isSaving = true, error = null))
        mutationQueue.enqueue {
            val saveResult = runCancellableCatching {
                userScriptDiskStore.saveScript(rawSource = template, overwriteExisting = false).getOrThrow()
            }
            saveResult.onSuccess { saved ->
                reloadScriptsIntoState()
                if (_state.value.activeModal is UserScriptsSettingsModal.CreateScript) {
                    setActiveModal(null)
                }
                emitEffect(UserScriptsSettingsEffect.NotifyScriptsChanged)
                emitEffect(
                    UserScriptsSettingsEffect.ShowToast(
                        key = AdminToastKey.USERSCRIPT_CREATED,
                        arg = saved.record.displayName,
                    ),
                )
                if (modal.openEditorAfterCreate) {
                    emitEffect(UserScriptsSettingsEffect.NavigateToEditor(saved.fileName))
                }
            }.onFailure { err ->
                updateActiveModal { current ->
                    (current as? UserScriptsSettingsModal.CreateScript)?.copy(
                        isSaving = false,
                        error = err.message ?: DEFAULT_CREATE_ERROR,
                    ) ?: current
                }
                emitEffect(UserScriptsSettingsEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
            }
        }
    }

    private fun validateCreateDraft(rawName: String, rawMatch: String): String? {
        if (rawName.any { it.isISOControl() }) return "Script name cannot contain control characters"
        val trimmedName = rawName.trim()
        if (trimmedName.isEmpty()) return "Script name cannot be blank"
        if (trimmedName.length > MAX_SCRIPT_NAME_LENGTH) {
            return "Script name exceeds $MAX_SCRIPT_NAME_LENGTH characters"
        }
        if (rawMatch.any { it.isISOControl() }) return "Match pattern cannot contain control characters"
        val trimmedMatch = rawMatch.trim()
        if (trimmedMatch.isNotEmpty() && !isValidMatchPattern(trimmedMatch)) {
            return "Enter a valid match pattern such as https://*/* or *://*/*"
        }
        return null
    }

    private fun handleOpenManageAssignments(fileName: String) {
        val script = _state.value.scripts.firstOrNull { it.fileName == fileName } ?: return
        setActiveModal(
            UserScriptsSettingsModal.ManageLiteAppAssignments(
                fileName = script.fileName,
                displayName = script.displayName,
                selectedKeys = script.assignedLiteAppKeys,
                isSaving = false,
            ),
        )
    }

    private fun handleToggleAssignmentTarget(liteAppKey: String) {
        val validKeys = _state.value.allLiteApps.mapTo(hashSetOf()) { it.key }
        if (liteAppKey !in validKeys) return
        updateActiveModal { modal ->
            val current = modal as? UserScriptsSettingsModal.ManageLiteAppAssignments
                ?: return@updateActiveModal modal
            if (current.isSaving) return@updateActiveModal current
            val nextKeys = if (liteAppKey in current.selectedKeys) {
                current.selectedKeys - liteAppKey
            } else {
                current.selectedKeys + liteAppKey
            }
            current.copy(selectedKeys = nextKeys)
        }
    }

    private fun handleSaveAssignments() {
        val modal = _state.value.activeModal as? UserScriptsSettingsModal.ManageLiteAppAssignments ?: return
        if (modal.isSaving) return

        val script = _state.value.scripts.firstOrNull { it.fileName == modal.fileName }
        if (script == null) {
            setActiveModal(null)
            emitEffect(UserScriptsSettingsEffect.ShowToast(AdminToastKey.USERSCRIPT_READ_FAILED))
            return
        }

        val validKeys = _state.value.allLiteApps.mapTo(hashSetOf()) { it.key }
        val desiredKeys = modal.selectedKeys.intersect(validKeys)
        val toAdd = desiredKeys - script.assignedLiteAppKeys
        val toRemove = script.assignedLiteAppKeys - desiredKeys

        if (toAdd.isNotEmpty() && !script.isCompatible) {
            emitEffect(UserScriptsSettingsEffect.ShowToast(AdminToastKey.USERSCRIPT_INCOMPATIBLE))
            return
        }

        mutationCounter.incrementAndGet()
        setActiveModal(modal.copy(isSaving = true))
        mutationQueue.enqueue {
            val outcome = runCancellableCatching {
                if (toAdd.isNotEmpty()) {
                    val rawSource = userScriptDiskStore.readRawSource(modal.fileName).getOrThrow()
                    val parsed = withContext(defaultDispatcher) {
                        parseUserscriptFn(rawSource, modal.fileName)
                    }
                    if (!parsed.isCompatible) {
                        return@runCancellableCatching AssignmentSaveOutcome.Incompatible
                    }
                }
                val ref = UserScriptRef(modal.fileName)
                for (key in toAdd) {
                    liteAppRepository.addUserScriptToLiteApp(key, ref)
                }
                for (key in toRemove) {
                    liteAppRepository.removeUserScriptFromLiteApp(key, ref)
                }
                AssignmentSaveOutcome.Saved
            }

            outcome.onSuccess { result ->
                when (result) {
                    AssignmentSaveOutcome.Saved -> {
                        reloadScriptsIntoState()
                        if (_state.value.activeModal is UserScriptsSettingsModal.ManageLiteAppAssignments) {
                            setActiveModal(null)
                        }
                        emitEffect(
                            UserScriptsSettingsEffect.ShowToast(
                                key = AdminToastKey.USERSCRIPT_ASSIGNMENTS_SAVED,
                                arg = modal.displayName,
                            ),
                        )
                    }
                    AssignmentSaveOutcome.Incompatible -> {
                        reloadScriptsIntoState()
                        updateActiveModal { current ->
                            (current as? UserScriptsSettingsModal.ManageLiteAppAssignments)?.copy(isSaving = false)
                                ?: current
                        }
                        emitEffect(UserScriptsSettingsEffect.ShowToast(AdminToastKey.USERSCRIPT_INCOMPATIBLE))
                    }
                }
            }.onFailure {
                updateActiveModal { current ->
                    (current as? UserScriptsSettingsModal.ManageLiteAppAssignments)?.copy(isSaving = false)
                        ?: current
                }
                emitEffect(UserScriptsSettingsEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
            }
        }
    }

    private fun handleRequestDeleteScript(fileName: String) {
        val script = _state.value.scripts.firstOrNull { it.fileName == fileName } ?: return
        setActiveModal(
            UserScriptsSettingsModal.ConfirmDeleteScript(
                fileName = script.fileName,
                displayName = script.displayName,
                attachedCount = script.assignedLiteAppKeys.size,
            ),
        )
    }

    private fun handleConfirmDeleteScript() {
        val modal = _state.value.activeModal as? UserScriptsSettingsModal.ConfirmDeleteScript ?: return
        setActiveModal(null)
        mutationCounter.incrementAndGet()
        mutationQueue.enqueue {
            val result = runCancellableCatching {
                liteAppRepository.removeUserScriptFromAllLiteApps(UserScriptRef(modal.fileName))
                userScriptDiskStore.deleteScript(modal.fileName).getOrThrow()
            }
            reloadScriptsIntoState()
            result.onSuccess {
                emitEffect(UserScriptsSettingsEffect.NotifyScriptsChanged)
                emitEffect(
                    UserScriptsSettingsEffect.ShowToast(
                        key = AdminToastKey.USERSCRIPT_DELETED,
                        arg = modal.displayName,
                    ),
                )
            }.onFailure {
                emitEffect(UserScriptsSettingsEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
            }
        }
    }

    private fun handleImportExternalUri(uriString: String) {
        if (uriString.isBlank()) {
            emitEffect(UserScriptsSettingsEffect.ShowToast(AdminToastKey.USERSCRIPT_READ_FAILED))
            return
        }
        externalImportJob?.cancel()
        externalImportJob = viewModelScope.launch {
            val readResult = runCancellableCatching {
                withContext(ioDispatcher) {
                    userScriptTransferGateway.readExternalScriptUri(uriString)
                }.getOrThrow()
            }
            coroutineContext.ensureActive()
            val payload = readResult.getOrElse {
                emitEffect(UserScriptsSettingsEffect.ShowToast(AdminToastKey.USERSCRIPT_READ_FAILED))
                return@launch
            }
            presentExternalReviewSuspending(
                suggestedFileName = payload.suggestedFileName,
                rawSource = payload.rawSource,
            )
        }
    }

    private fun handlePresentExternalScriptReview(
        suggestedFileName: String?,
        rawSource: String,
    ) {
        externalImportJob?.cancel()
        externalImportJob = viewModelScope.launch {
            presentExternalReviewSuspending(
                suggestedFileName = suggestedFileName,
                rawSource = rawSource,
            )
        }
    }

    private suspend fun presentExternalReviewSuspending(
        suggestedFileName: String?,
        rawSource: String,
    ) {
        val byteSize = rawSource.toByteArray(Charsets.UTF_8).size.toLong()
        if (rawSource.isBlank() || byteSize > UserScriptDiskStore.MAX_USERSCRIPT_BYTES) {
            emitEffect(UserScriptsSettingsEffect.ShowToast(AdminToastKey.USERSCRIPT_READ_FAILED))
            return
        }

        val parsedResult = runCancellableCatching {
            withContext(defaultDispatcher) {
                parseUserscriptFn(rawSource, suggestedFileName)
            }
        }
        val attachTargets = loadLiteAppOptionsSafe()
        coroutineContext.ensureActive()

        val modal = parsedResult.fold(
            onSuccess = { parsed ->
                UserScriptsSettingsModal.ReviewExternalScript(
                    suggestedFileName = suggestedFileName,
                    rawSource = rawSource,
                    parsedDisplayName = parsed.displayName,
                    parsedVersion = UserScriptHeaderExtractor.firstNonBlankValue(parsed.headers, "@version"),
                    runAt = parsed.runAt,
                    matchPatterns = UserScriptHeaderExtractor.extractMatchPatterns(parsed.headers),
                    isCompatible = parsed.isCompatible,
                    attachTargets = attachTargets,
                    selectedAttachKeys = emptySet(),
                    isSaving = false,
                    error = if (parsed.isCompatible) null else INCOMPATIBLE_SCRIPT_ERROR,
                )
            },
            onFailure = { err ->
                UserScriptsSettingsModal.ReviewExternalScript(
                    suggestedFileName = suggestedFileName,
                    rawSource = rawSource,
                    parsedDisplayName = suggestedFileName?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_DISPLAY_NAME,
                    parsedVersion = null,
                    runAt = UserScriptRunAt.DOCUMENT_IDLE,
                    matchPatterns = emptyList(),
                    isCompatible = false,
                    attachTargets = attachTargets,
                    selectedAttachKeys = emptySet(),
                    isSaving = false,
                    error = err.message ?: RemoteUserScriptFetcher.INVALID_HEADER_ERROR,
                )
            },
        )
        setActiveModal(modal)
    }

    private fun handleUpdateInstallUrlDraft(url: String) {
        updateActiveModal { modal ->
            val current = modal as? UserScriptsSettingsModal.InstallFromUrl ?: return@updateActiveModal modal
            current.copy(urlDraft = url, error = null)
        }
    }

    private fun handleConfirmFetchInstallFromUrl() {
        val modal = _state.value.activeModal as? UserScriptsSettingsModal.InstallFromUrl ?: return
        if (modal.isFetching) return

        val normalizedUrl = AdminUrlValidators.normalizeStartUrl(modal.urlDraft).getOrElse { err ->
            setActiveModal(modal.copy(error = err.message ?: INVALID_URL_ERROR))
            return
        }
        if (!AdminUrlValidators.isAllowedHttpsOrLoopbackUrl(normalizedUrl)) {
            setActiveModal(modal.copy(error = RemoteUserScriptFetcher.HTTPS_OR_LOOPBACK_ERROR))
            return
        }

        setActiveModal(modal.copy(isFetching = true, error = null))
        installFromUrlJob?.cancel()
        installFromUrlJob = viewModelScope.launch {
            val outcome = remoteFetcher.fetchAndDecode(
                url = normalizedUrl,
                forceNetwork = true,
                suggestedFileName = null,
                sha256 = null,
                md5 = null,
            )
            coroutineContext.ensureActive()
            if (_state.value.activeModal !is UserScriptsSettingsModal.InstallFromUrl) return@launch

            when (outcome) {
                is RemoteScriptFetchOutcome.Success -> {
                    val attachTargets = loadLiteAppOptionsSafe()
                    coroutineContext.ensureActive()
                    if (_state.value.activeModal !is UserScriptsSettingsModal.InstallFromUrl) return@launch
                    val parsed = outcome.parsed
                    setActiveModal(
                        UserScriptsSettingsModal.ReviewExternalScript(
                            suggestedFileName = outcome.suggestedFileName,
                            rawSource = outcome.rawSource,
                            parsedDisplayName = parsed.displayName,
                            parsedVersion = UserScriptHeaderExtractor.firstNonBlankValue(parsed.headers, "@version"),
                            runAt = parsed.runAt,
                            matchPatterns = UserScriptHeaderExtractor.extractMatchPatterns(parsed.headers),
                            isCompatible = parsed.isCompatible,
                            attachTargets = attachTargets,
                            selectedAttachKeys = emptySet(),
                            isSaving = false,
                            error = if (parsed.isCompatible) null else INCOMPATIBLE_SCRIPT_ERROR,
                        ),
                    )
                }
                is RemoteScriptFetchOutcome.Failure -> {
                    updateActiveModal { current ->
                        (current as? UserScriptsSettingsModal.InstallFromUrl)?.copy(
                            isFetching = false,
                            error = outcome.message,
                        ) ?: current
                    }
                }
            }
        }
    }

    private fun handleToggleExternalReviewTarget(liteAppKey: String) {
        updateActiveModal { modal ->
            val current = modal as? UserScriptsSettingsModal.ReviewExternalScript
                ?: return@updateActiveModal modal
            if (current.isSaving) return@updateActiveModal current
            if (current.attachTargets.none { it.key == liteAppKey }) return@updateActiveModal current
            val nextKeys = if (liteAppKey in current.selectedAttachKeys) {
                current.selectedAttachKeys - liteAppKey
            } else {
                current.selectedAttachKeys + liteAppKey
            }
            current.copy(selectedAttachKeys = nextKeys)
        }
    }

    private fun handleConfirmReviewInstall() {
        val modal = _state.value.activeModal as? UserScriptsSettingsModal.ReviewExternalScript ?: return
        if (modal.isSaving) return
        if (!modal.isCompatible) {
            setActiveModal(modal.copy(error = modal.error ?: INCOMPATIBLE_SCRIPT_ERROR))
            emitEffect(UserScriptsSettingsEffect.ShowToast(AdminToastKey.USERSCRIPT_INCOMPATIBLE))
            return
        }

        val validAttachKeys = modal.attachTargets.mapTo(hashSetOf()) { it.key }
        val selectedAttachKeys = modal.selectedAttachKeys.intersect(validAttachKeys)

        mutationCounter.incrementAndGet()
        setActiveModal(modal.copy(isSaving = true, error = null))
        mutationQueue.enqueue {
            val outcome = runCancellableCatching {
                val parsedCheck = withContext(defaultDispatcher) {
                    parseUserscriptFn(modal.rawSource, modal.suggestedFileName)
                }
                if (!parsedCheck.isCompatible) {
                    return@runCancellableCatching ReviewSaveOutcome.Incompatible
                }
                val saved = userScriptDiskStore.saveScript(
                    rawSource = modal.rawSource,
                    suggestedFileName = modal.suggestedFileName,
                    overwriteExisting = false,
                    preferSuggestedFileName = false,
                ).getOrThrow()

                val ref = UserScriptRef(saved.fileName)
                for (appKey in selectedAttachKeys) {
                    liteAppRepository.addUserScriptToLiteApp(appKey, ref)
                }
                ReviewSaveOutcome.Saved(saved)
            }

            outcome.onSuccess { result ->
                when (result) {
                    is ReviewSaveOutcome.Saved -> {
                        reloadScriptsIntoState()
                        if (_state.value.activeModal is UserScriptsSettingsModal.ReviewExternalScript) {
                            setActiveModal(null)
                        }
                        emitEffect(UserScriptsSettingsEffect.NotifyScriptsChanged)
                        emitEffect(
                            UserScriptsSettingsEffect.ShowToast(
                                key = AdminToastKey.USERSCRIPT_IMPORTED,
                                arg = result.saved.record.displayName,
                            ),
                        )
                    }
                    ReviewSaveOutcome.Incompatible -> {
                        updateActiveModal { current ->
                            (current as? UserScriptsSettingsModal.ReviewExternalScript)?.copy(
                                isCompatible = false,
                                isSaving = false,
                                error = INCOMPATIBLE_SCRIPT_ERROR,
                            ) ?: current
                        }
                        emitEffect(UserScriptsSettingsEffect.ShowToast(AdminToastKey.USERSCRIPT_INCOMPATIBLE))
                    }
                }
            }.onFailure { err ->
                updateActiveModal { current ->
                    (current as? UserScriptsSettingsModal.ReviewExternalScript)?.copy(
                        isSaving = false,
                        error = err.message ?: DEFAULT_SAVE_ERROR,
                    ) ?: current
                }
                emitEffect(UserScriptsSettingsEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
            }
        }
    }

    private fun launchRefresh(showLoading: Boolean) {
        if (showLoading) {
            _state.update { it.copy(isLoading = true) }
        }
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            while (true) {
                mutationQueue.awaitIdle()
                val seqBefore = mutationCounter.get()
                val snapshotResult = runCancellableCatching {
                    loadScriptsSnapshot()
                }
                coroutineContext.ensureActive()
                val snapshot = snapshotResult.getOrElse {
                    _state.update { it.copy(isLoading = false) }
                    emitEffect(UserScriptsSettingsEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                    return@launch
                }
                if (mutationCounter.get() != seqBefore || mutationQueue.hasPending()) {
                    continue
                }
                applySnapshotToState(snapshot)
                break
            }
        }
    }

    private suspend fun reloadScriptsIntoState() {
        val snapshot = runCancellableCatching { loadScriptsSnapshot() }.getOrNull() ?: return
        applySnapshotToState(snapshot)
    }

    private suspend fun loadScriptsSnapshot(): ScriptsSnapshot = withContext(ioDispatcher) {
        val revisionSnapshot = userScriptDiskStore.mutationRevision.value
        val visible = prefsRepository.isUserscriptsVisible()
        val storedScripts = userScriptDiskStore.listScripts()
        val allApps = liteAppRepository.getLiteAppsForHome().map { app ->
            LiteAppOptionUi(
                key = app.key,
                name = app.name,
                sandbox = Sandbox.fromProcessSuffix(app.sandbox.orEmpty()),
            )
        }
        val validAppKeys = allApps.mapTo(hashSetOf()) { it.key }
        val attachmentsByFileName = liteAppRepository.getUserScriptAttachmentsByFileName()

        // Keep incompatible scripts visible so users can inspect, edit, or delete them.
        val scriptItems = storedScripts.map { stored ->
            UserScriptItemUi(
                fileName = stored.fileName,
                displayName = stored.record.displayName,
                version = UserScriptHeaderExtractor.firstNonBlankValue(stored.record.headers, "@version"),
                runAt = stored.record.runAt,
                matchPatterns = UserScriptHeaderExtractor.extractMatchPatterns(stored.record.headers),
                isCompatible = stored.record.isCompatible,
                assignedLiteAppKeys = attachmentsByFileName[stored.fileName]
                    .orEmpty()
                    .intersect(validAppKeys),
            )
        }

        ScriptsSnapshot(
            userscriptsVisible = visible,
            scripts = scriptItems,
            allLiteApps = allApps,
            revision = revisionSnapshot,
        )
    }

    private fun applySnapshotToState(snapshot: ScriptsSnapshot) {
        lastLoadedRevision = snapshot.revision
        _state.update { current ->
            current.copy(
                isLoading = false,
                userscriptsVisible = snapshot.userscriptsVisible,
                scripts = snapshot.scripts,
                allLiteApps = snapshot.allLiteApps,
            )
        }
    }

    private suspend fun loadLiteAppOptionsSafe(): List<LiteAppOptionUi> = runCancellableCatching {
        withContext(ioDispatcher) {
            liteAppRepository.getLiteAppsForHome().map { app ->
                LiteAppOptionUi(
                    key = app.key,
                    name = app.name,
                    sandbox = Sandbox.fromProcessSuffix(app.sandbox.orEmpty()),
                )
            }
        }
    }.getOrDefault(_state.value.allLiteApps)

    private fun isValidMatchPattern(pattern: String): Boolean {
        if (pattern.any { it.isWhitespace() || it.isISOControl() }) return false
        if (HEADER_MARKER_REGEX.containsMatchIn(pattern)) return false
        val schemeSplit = pattern.indexOf("://")
        if (schemeSplit <= 0) return false
        val scheme = pattern.substring(0, schemeSplit).lowercase(Locale.ROOT)
        if (scheme != "*" && scheme != "http" && scheme != "https") return false
        val rest = pattern.substring(schemeSplit + 3)
        if (rest.isEmpty() || "://" in rest) return false
        val pathSlash = rest.indexOf('/')
        if (pathSlash <= 0) return false
        val host = rest.substring(0, pathSlash)
        return host.isNotEmpty() && !host.endsWith(".*")
    }

    private fun setActiveModal(modal: UserScriptsSettingsModal?) {
        _state.update { current ->
            if (current.activeModal == modal) current else current.copy(activeModal = modal)
        }
    }

    private inline fun updateActiveModal(
        crossinline transform: (UserScriptsSettingsModal?) -> UserScriptsSettingsModal?,
    ) {
        _state.update { current ->
            val next = transform(current.activeModal)
            if (next == current.activeModal) current else current.copy(activeModal = next)
        }
    }

    private fun emitEffect(effect: UserScriptsSettingsEffect) {
        _effects.emitBuffered(viewModelScope, effect)
    }

    private data class ScriptsSnapshot(
        val userscriptsVisible: Boolean,
        val scripts: List<UserScriptItemUi>,
        val allLiteApps: List<LiteAppOptionUi>,
        val revision: Long,
    )

    private sealed interface AssignmentSaveOutcome {
        data object Saved : AssignmentSaveOutcome
        data object Incompatible : AssignmentSaveOutcome
    }

    private sealed interface ReviewSaveOutcome {
        data class Saved(val saved: StoredUserScript) : ReviewSaveOutcome
        data object Incompatible : ReviewSaveOutcome
    }

    companion object {
        private const val MAX_SCRIPT_NAME_LENGTH: Int = 128
        private const val DEFAULT_CREATE_MATCH_PATTERN: String = "https://*/*"
        private const val ALL_HTTP_MATCH_PATTERN: String = "*://*/*"
        private const val DEFAULT_DISPLAY_NAME: String = "UserScript"
        private const val INVALID_URL_ERROR: String = "Enter a valid URL"
        private const val INCOMPATIBLE_SCRIPT_ERROR: String =
            "Incompatible UserScript: @require and non-'none' @grant are unsupported"
        private const val DEFAULT_CREATE_ERROR: String = "Unable to create UserScript"
        private const val DEFAULT_SAVE_ERROR: String = "Unable to save UserScript"

        private val HEADER_MARKER_REGEX: Regex = Regex("==/?UserScript==", RegexOption.IGNORE_CASE)
    }
}
