package ai.id.vasperalabs.litebox.feature.admin.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import ai.id.vasperalabs.litebox.core.database.BlockListRepository
import ai.id.vasperalabs.litebox.core.database.FeedRepository
import ai.id.vasperalabs.litebox.core.database.LiteAppRepository
import ai.id.vasperalabs.litebox.core.database.SandboxPolicyRepository
import ai.id.vasperalabs.litebox.core.database.SslOverrideRepositoryStore
import ai.id.vasperalabs.litebox.core.database.UserAgentPresetRepository
import ai.id.vasperalabs.litebox.core.domain.SerializedWriteQueue
import ai.id.vasperalabs.litebox.core.domain.emitBuffered
import ai.id.vasperalabs.litebox.core.domain.runCancellableCatching
import ai.id.vasperalabs.litebox.core.model.BlockList
import ai.id.vasperalabs.litebox.core.model.DayNightMode
import ai.id.vasperalabs.litebox.core.model.LiteAppsSortOrder
import ai.id.vasperalabs.litebox.core.model.ToolbarPosition
import ai.id.vasperalabs.litebox.core.network.HttpFetcher
import ai.id.vasperalabs.litebox.core.prefs.PrefsRepository
import ai.id.vasperalabs.litebox.core.rustbridge.RustCoreBridge
import ai.id.vasperalabs.litebox.feature.admin.AdminToastKey
import ai.id.vasperalabs.litebox.feature.admin.BiometricCapabilityGateway
import ai.id.vasperalabs.litebox.feature.admin.BrowserRoleGateway
import ai.id.vasperalabs.litebox.feature.admin.SandboxConfigTransferGateway
import ai.id.vasperalabs.litebox.feature.admin.SandboxRuntimeGateway
import ai.id.vasperalabs.litebox.feature.admin.WebDataCleanerGateway
import ai.id.vasperalabs.litebox.feature.admin.WorkScheduleGateway
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.litebox_core.ParsedHostsResult
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

/**
 * ViewModel owning all 7 global settings & diagnostics screens (`MainSettings`, `LiteAppsSettings`,
 * `SandboxSettings`, `PrivacySettings`, `ContentBlockerSettings`, `AboutSettings`, `Debug`) plus
 * the reactive [dayNightMode] stream consumed by `AdminActivity`'s `LiteBoxTheme`.
 */
class GlobalSettingsViewModel(
    private val liteAppRepository: LiteAppRepository,
    private val blockListRepository: BlockListRepository,
    private val userAgentPresetRepository: UserAgentPresetRepository,
    private val feedRepository: FeedRepository,
    private val prefsRepository: PrefsRepository,
    private val httpFetcher: HttpFetcher,
    private val sandboxRuntimeGateway: SandboxRuntimeGateway,
    private val webDataCleanerGateway: WebDataCleanerGateway,
    private val browserRoleGateway: BrowserRoleGateway,
    private val workScheduleGateway: WorkScheduleGateway,
    private val parseHostsTextFn: suspend (String) -> ParsedHostsResult,
    private val seedBundledBlockListsIfEmptyFn: suspend () -> Unit = {},
    private val ensureContentBlockerHydratedFn: suspend () -> Result<Unit> = { Result.success(Unit) },
    private val reloadContentBlockerEngineFn: suspend () -> Result<Unit> = { Result.success(Unit) },
    private val blockedHostCountFn: suspend () -> Long = { 0L },
    private val syncContentBlockersFn: suspend () -> Result<Unit> = { Result.success(Unit) },
    private val coreVersionFn: () -> String = RustCoreBridge::coreVersion,
    private val effectiveTldPlusOneFn: (String) -> String? = { host ->
        RustCoreBridge.currentBlockerOrNull()?.effectiveTldPlusOne(host)
    },
    private val dbFileSizesProvider: suspend () -> Map<String, Long> = { emptyMap() },
    private val iconCountProvider: suspend () -> Int = { 0 },
    private val appVersionName: String = "",
    private val appVersionCode: Int = 0,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val clock: () -> Long = System::currentTimeMillis,
    private val sandboxPolicyRepository: SandboxPolicyRepository? = null,
    private val sslOverrideRepositoryStore: SslOverrideRepositoryStore? = null,
    private val sandboxConfigTransferGateway: SandboxConfigTransferGateway? = null,
    private val biometricCapabilityGateway: BiometricCapabilityGateway? = null,
) : ViewModel() {
    private val _state = MutableStateFlow(
        GlobalSettingsUiState(
            appVersionName = appVersionName,
            appVersionCode = appVersionCode,
            diagnostics = DebugDiagnosticsUi(
                appVersionName = appVersionName,
                appVersionCode = appVersionCode,
            ),
        ),
    )
    val state: StateFlow<GlobalSettingsUiState> = _state.asStateFlow()

    /** Live global theme mode backed by `prefs.db` and shared with `AdminActivity`. */
    val dayNightMode: StateFlow<DayNightMode> = prefsRepository.observeDarkMode()
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = DayNightMode.SYSTEM,
        )

    private val _effects = Channel<GlobalSettingsEffect>(Channel.BUFFERED)
    val effects: Flow<GlobalSettingsEffect> = _effects.receiveAsFlow()

    private val persistenceQueue = SerializedWriteQueue(
        scope = viewModelScope,
        context = ioDispatcher,
    )
    private val mutationCounter = AtomicLong(0L)
    private var refreshJob: Job? = null
    private var isStale: Boolean = false

    private val contentBlockerCoordinator: GlobalContentBlockerCoordinator = GlobalContentBlockerCoordinator(
        scope = viewModelScope,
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
        state = _state,
        emitEffect = ::emitEffect,
        bumpMutation = { mutationCounter.incrementAndGet() },
        enqueuePersistenceWrite = ::enqueuePersistenceWrite,
        awaitPendingPersistenceWrites = ::awaitPendingPersistenceWrites,
        reloadLatestPrefsIntoState = ::reloadLatestPrefsIntoState,
    )

    private val sandboxCoordinator: SandboxGovernanceCoordinator = SandboxGovernanceCoordinator(
        scope = viewModelScope,
        liteAppRepository = liteAppRepository,
        sandboxPolicyRepository = sandboxPolicyRepository,
        sslOverrideRepositoryStore = sslOverrideRepositoryStore,
        prefsRepository = prefsRepository,
        sandboxRuntimeGateway = sandboxRuntimeGateway,
        sandboxConfigTransferGateway = sandboxConfigTransferGateway,
        biometricCapabilityGateway = biometricCapabilityGateway,
        ioDispatcher = ioDispatcher,
        defaultDispatcher = defaultDispatcher,
        state = _state,
        emitEffect = ::emitEffect,
        bumpMutation = { mutationCounter.incrementAndGet() },
        enqueuePersistenceWrite = ::enqueuePersistenceWrite,
        awaitPendingPersistenceWrites = ::awaitPendingPersistenceWrites,
        launchRefresh = ::launchRefresh,
    )

    private val privacyCoordinator: PrivacyCleanerCoordinator = PrivacyCleanerCoordinator(
        scope = viewModelScope,
        browserRoleGateway = browserRoleGateway,
        webDataCleanerGateway = webDataCleanerGateway,
        sandboxRuntimeGateway = sandboxRuntimeGateway,
        sslOverrideRepositoryStore = sslOverrideRepositoryStore,
        ioDispatcher = ioDispatcher,
        state = _state,
        emitEffect = ::emitEffect,
        enqueuePersistenceWrite = ::enqueuePersistenceWrite,
        hasVisitedSandboxes = { sandboxCoordinator.hasVisitedSandboxes },
        launchRefresh = ::launchRefresh,
    )

    private val prefsFeedCoordinator: AppPrefsAndFeedSyncCoordinator = AppPrefsAndFeedSyncCoordinator(
        scope = viewModelScope,
        prefsRepository = prefsRepository,
        browserRoleGateway = browserRoleGateway,
        workScheduleGateway = workScheduleGateway,
        dayNightMode = dayNightMode,
        ioDispatcher = ioDispatcher,
        state = _state,
        emitEffect = ::emitEffect,
        bumpMutation = { mutationCounter.incrementAndGet() },
        enqueuePersistenceWrite = ::enqueuePersistenceWrite,
        reloadLatestPrefsIntoState = ::reloadLatestPrefsIntoState,
    )

    private val diagnosticsCoordinator: DiagnosticsAndAboutCoordinator = DiagnosticsAndAboutCoordinator(
        scope = viewModelScope,
        liteAppRepository = liteAppRepository,
        feedRepository = feedRepository,
        blockListRepository = blockListRepository,
        userAgentPresetRepository = userAgentPresetRepository,
        prefsRepository = prefsRepository,
        webDataCleanerGateway = webDataCleanerGateway,
        workScheduleGateway = workScheduleGateway,
        coreVersionFn = coreVersionFn,
        effectiveTldPlusOneFn = effectiveTldPlusOneFn,
        blockedHostCountFn = blockedHostCountFn,
        dbFileSizesProvider = dbFileSizesProvider,
        iconCountProvider = iconCountProvider,
        appVersionName = appVersionName,
        appVersionCode = appVersionCode,
        ioDispatcher = ioDispatcher,
        defaultDispatcher = defaultDispatcher,
        state = _state,
        emitEffect = ::emitEffect,
        enqueuePersistenceWrite = ::enqueuePersistenceWrite,
        awaitPendingPersistenceWrites = ::awaitPendingPersistenceWrites,
    )

    init {
        prefsFeedCoordinator.observeSharedStreams()
        launchRefresh(recomputeSandboxStorage = false)
    }

    /** Marks settings state stale after sibling ViewModel persistence changes until a settings route is active. */
    fun markStale() {
        isStale = true
    }

    /** Reloads persisted state if previously marked stale while settings routes were inactive. */
    fun refreshIfStale() {
        if (isStale) {
            isStale = false
            refreshFromPersistence()
        }
    }

    /** Refreshes OS role status, active tasks, prefs, and sandbox/blocker metadata on host resume without clobbering modals. */
    fun refreshOnHostStart() {
        isStale = false
        launchRefresh(recomputeSandboxStorage = sandboxCoordinator.hasVisitedSandboxes)
    }

    /** Reloads persisted settings and sandbox assignment counts after sibling ViewModel changes. */
    fun refreshFromPersistence() {
        isStale = false
        launchRefresh(recomputeSandboxStorage = sandboxCoordinator.hasVisitedSandboxes)
    }

    /** Loads all 22 sandboxes and lazily computes per-sandbox WebView storage bytes off the Main thread. */
    fun onEnterSandboxesScreen() {
        isStale = false
        sandboxCoordinator.onEnterSandboxesScreen()
    }

    /** Seeds bundled blocklists if empty, ensures engine hydration, and refreshes blocker catalog metrics off-Main. */
    fun onEnterContentBlockerScreen() {
        isStale = false
        contentBlockerCoordinator.onEnterContentBlockerScreen()
    }

    /** Computes all local versions, PSL check, DB counts, storage sizes, and WorkManager states off-Main. */
    fun onEnterDebugScreen() {
        isStale = false
        diagnosticsCoordinator.loadDebugDiagnostics()
    }

    /** Handles a typed user event from any of the 7 global settings/diagnostics screens or `AdminModalHost`. */
    fun onEvent(event: GlobalSettingsEvent) {
        when (event) {
            GlobalSettingsEvent.DismissModal -> handleDismissModal()
            GlobalSettingsEvent.RequestDefaultBrowserRole -> prefsFeedCoordinator.handleRequestDefaultBrowserRole()
            is GlobalSettingsEvent.SetDarkMode -> prefsFeedCoordinator.handleSetDarkMode(event.mode)
            is GlobalSettingsEvent.SetToolbarPosition -> prefsFeedCoordinator.handleSetToolbarPosition(event.position)
            is GlobalSettingsEvent.SetDefaultSortOrder -> prefsFeedCoordinator.handleSetDefaultSortOrder(event.sortOrder)
            is GlobalSettingsEvent.SetCreateHomeScreenIcons -> prefsFeedCoordinator.handleSetBooleanPref(
                applyOptimistic = { copy(createHomeScreenIcons = event.enabled) },
                persist = { prefsRepository.setCreateHomeScreenIcons(event.enabled) },
            )
            is GlobalSettingsEvent.SetGesturesEnabled -> prefsFeedCoordinator.handleSetBooleanPref(
                applyOptimistic = { copy(gesturesEnabled = event.enabled) },
                persist = { prefsRepository.setGesturesEnabled(event.enabled) },
            )
            is GlobalSettingsEvent.SetOpenAfterDownloading -> prefsFeedCoordinator.handleSetBooleanPref(
                applyOptimistic = { copy(openAfterDownloading = event.enabled) },
                persist = { prefsRepository.setOpenAfterDownloading(event.enabled) },
            )
            GlobalSettingsEvent.OpenSearchEnginePicker -> prefsFeedCoordinator.handleOpenSearchEnginePicker()
            is GlobalSettingsEvent.SelectSearchEnginePreset ->
                prefsFeedCoordinator.handleSelectSearchEnginePreset(event.queryUrlPrefix)
            is GlobalSettingsEvent.UpdateCustomSearchUrlDraft ->
                prefsFeedCoordinator.handleUpdateCustomSearchUrlDraft(event.url)
            GlobalSettingsEvent.SubmitCustomSearchUrl -> prefsFeedCoordinator.handleSubmitCustomSearchUrl()
            is GlobalSettingsEvent.SetFeedNotificationsEnabled ->
                prefsFeedCoordinator.handleSetFeedNotificationsEnabled(event.enabled)
            is GlobalSettingsEvent.OnNotificationPermissionResult ->
                prefsFeedCoordinator.handleNotificationPermissionResult(event.granted)
            GlobalSettingsEvent.OpenSyncFrequencyPicker -> prefsFeedCoordinator.handleOpenSyncFrequencyPicker()
            is GlobalSettingsEvent.SelectNotificationsSyncFrequency ->
                prefsFeedCoordinator.handleSelectSyncFrequency(event.frequencySec)
            GlobalSettingsEvent.TriggerManualFeedSync -> prefsFeedCoordinator.handleTriggerManualFeedSync()

            GlobalSettingsEvent.CloseAllBrowserTasks -> sandboxCoordinator.handleCloseAllBrowserTasks()
            is GlobalSettingsEvent.CloseSandboxTasks -> sandboxCoordinator.handleCloseSandboxTasks(event.sandbox)
            is GlobalSettingsEvent.OpenRenameSandbox -> sandboxCoordinator.handleOpenRenameSandbox(event.sandbox)
            is GlobalSettingsEvent.UpdateRenameSandboxDraft ->
                sandboxCoordinator.handleUpdateRenameSandboxDraft(event.label)
            GlobalSettingsEvent.SubmitRenameSandbox -> sandboxCoordinator.handleSubmitRenameSandbox()
            is GlobalSettingsEvent.RequestClearSandboxStorage ->
                sandboxCoordinator.handleRequestClearSandboxStorage(event.sandbox)
            is GlobalSettingsEvent.ConfirmClearSandboxStorage ->
                sandboxCoordinator.handleConfirmClearSandboxStorage(event.sandbox)
            is GlobalSettingsEvent.SetSandboxEnabled ->
                sandboxCoordinator.handleSetSandboxEnabled(event.sandbox, event.enabled)
            is GlobalSettingsEvent.StopSandboxProcess -> sandboxCoordinator.handleStopSandboxProcess(event.sandbox)
            GlobalSettingsEvent.ReapIdleSandboxProcesses -> sandboxCoordinator.handleReapIdleSandboxProcesses()
            GlobalSettingsEvent.RefreshSandboxes -> onEnterSandboxesScreen()
            GlobalSettingsEvent.OpenMaxSandboxProcessesPicker ->
                sandboxCoordinator.handleOpenMaxSandboxProcessesPicker()
            is GlobalSettingsEvent.SelectMaxSandboxProcesses ->
                sandboxCoordinator.handleSelectMaxSandboxProcesses(event.limit)
            GlobalSettingsEvent.OpenSandboxIdleTimeoutPicker ->
                sandboxCoordinator.handleOpenSandboxIdleTimeoutPicker()
            is GlobalSettingsEvent.SelectSandboxIdleTimeout ->
                sandboxCoordinator.handleSelectSandboxIdleTimeout(event.minutes)
            GlobalSettingsEvent.OpenCreateCustomProfileModal ->
                sandboxCoordinator.handleOpenCreateCustomProfileModal()
            is GlobalSettingsEvent.OpenEditCustomProfileModal ->
                sandboxCoordinator.handleOpenEditCustomProfileModal(event.profile)
            is GlobalSettingsEvent.UpdateCustomProfileFields -> sandboxCoordinator.handleUpdateCustomProfileFields(
                event.displayName,
                event.colorHex,
            )
            GlobalSettingsEvent.SubmitCustomProfile -> sandboxCoordinator.handleSubmitCustomProfile()
            is GlobalSettingsEvent.SetCustomProfileEnabled -> sandboxCoordinator.handleSetCustomProfileEnabled(
                event.profileId,
                event.enabled,
            )
            is GlobalSettingsEvent.RequestDeleteCustomProfile ->
                sandboxCoordinator.handleRequestDeleteCustomProfile(event.profile)
            is GlobalSettingsEvent.ConfirmDeleteCustomProfile ->
                sandboxCoordinator.handleConfirmDeleteCustomProfile(event.profileId)
            is GlobalSettingsEvent.RequestClearCustomProfileStorage ->
                sandboxCoordinator.handleRequestClearCustomProfileStorage(event.profile)
            is GlobalSettingsEvent.ConfirmClearCustomProfileStorage ->
                sandboxCoordinator.handleConfirmClearCustomProfileStorage(event.profileId)
            GlobalSettingsEvent.RequestExportSandboxConfig -> sandboxCoordinator.handleRequestExportSandboxConfig()
            is GlobalSettingsEvent.OnExportSandboxConfigUriSelected ->
                sandboxCoordinator.handleExportSandboxConfigUriSelected(event.uriString)
            GlobalSettingsEvent.RequestImportSandboxConfig -> sandboxCoordinator.handleRequestImportSandboxConfig()
            is GlobalSettingsEvent.OnImportSandboxConfigUriSelected ->
                sandboxCoordinator.handleImportSandboxConfigUriSelected(event.uriString)

            GlobalSettingsEvent.OpenAutofillSettings -> privacyCoordinator.handleOpenAutofillSettings()
            is GlobalSettingsEvent.SetTrackingProtectionEnabled -> prefsFeedCoordinator.handleSetBooleanPref(
                applyOptimistic = { copy(trackingProtectionEnabled = event.enabled) },
                persist = { prefsRepository.setTrackingProtectionEnabled(event.enabled) },
            )
            GlobalSettingsEvent.RequestClearCache -> privacyCoordinator.handleRequestClearCache()
            GlobalSettingsEvent.ConfirmClearCache -> privacyCoordinator.handleConfirmClearCache()
            GlobalSettingsEvent.RequestClearCookiesAndSiteData ->
                privacyCoordinator.handleRequestClearCookiesAndSiteData()
            GlobalSettingsEvent.ConfirmClearCookiesAndSiteData ->
                privacyCoordinator.handleConfirmClearCookiesAndSiteData()
            GlobalSettingsEvent.RequestClearSslOverrides -> privacyCoordinator.handleRequestClearSslOverrides()
            GlobalSettingsEvent.ConfirmClearSslOverrides -> privacyCoordinator.handleConfirmClearSslOverrides()
            GlobalSettingsEvent.ResetTooltips -> privacyCoordinator.handleResetThrottlePrefs(
                action = { prefsRepository.resetTooltips() },
                toastKey = AdminToastKey.TOOLTIPS_RESET,
            )
            GlobalSettingsEvent.ResetWarnings -> privacyCoordinator.handleResetThrottlePrefs(
                action = { prefsRepository.resetWarnings() },
                toastKey = AdminToastKey.WARNINGS_RESET,
            )

            GlobalSettingsEvent.RefreshBlockLists -> contentBlockerCoordinator.handleRefreshBlockLists()
            is GlobalSettingsEvent.ToggleBlockListEnabled ->
                contentBlockerCoordinator.handleToggleBlockListEnabled(event.id, event.enabled)
            GlobalSettingsEvent.OpenAddBlockListModal -> contentBlockerCoordinator.handleOpenAddBlockListModal()
            is GlobalSettingsEvent.UpdateAddBlockListFields ->
                contentBlockerCoordinator.handleUpdateAddBlockListFields(event.name, event.url)
            GlobalSettingsEvent.SubmitAddBlockList -> contentBlockerCoordinator.handleSubmitAddBlockList()
            is GlobalSettingsEvent.RequestDeleteBlockList ->
                contentBlockerCoordinator.handleRequestDeleteBlockList(event.blockList)
            is GlobalSettingsEvent.ConfirmDeleteBlockList ->
                contentBlockerCoordinator.handleConfirmDeleteBlockList(event.blockList)
            GlobalSettingsEvent.DismissBlockListError -> _state.update { it.copy(blockListErrorMessage = null) }
            GlobalSettingsEvent.OpenCustomBlockerCatalogModal ->
                contentBlockerCoordinator.handleOpenCustomBlockerCatalogModal()
            is GlobalSettingsEvent.UpdateCustomBlockerCatalogDraft ->
                contentBlockerCoordinator.handleUpdateCustomBlockerCatalogDraft(event.url)
            GlobalSettingsEvent.SubmitCustomBlockerCatalogUrl ->
                contentBlockerCoordinator.handleSubmitCustomBlockerCatalogUrl()
            GlobalSettingsEvent.ResetCustomBlockerCatalogToBundled ->
                contentBlockerCoordinator.handleResetCustomBlockerCatalogToBundled()

            GlobalSettingsEvent.TapAboutVersion -> diagnosticsCoordinator.handleTapAboutVersion()
            GlobalSettingsEvent.LongPressAboutVersion -> diagnosticsCoordinator.handleLongPressAboutVersion()
            GlobalSettingsEvent.OpenOpenSourceLicenses ->
                _state.update { it.copy(activeModal = GlobalSettingsModal.OpenSourceLicenses) }
            GlobalSettingsEvent.RefreshDebugDiagnostics -> diagnosticsCoordinator.loadDebugDiagnostics()
            GlobalSettingsEvent.CompactDatabase -> diagnosticsCoordinator.handleCompactDatabase()
            is GlobalSettingsEvent.CopyColorHex -> diagnosticsCoordinator.handleCopyColorHex(event.hexColor)
        }
    }

    override fun onCleared() {
        super.onCleared()
        refreshJob?.cancel()
        refreshJob = null
        contentBlockerCoordinator.cancelAll()
        sandboxCoordinator.cancelAll()
        privacyCoordinator.cancelAll()
        prefsFeedCoordinator.cancelAll()
        diagnosticsCoordinator.cancelAll()
        persistenceQueue.cancelAndClear()
    }

    private fun handleDismissModal() {
        if (_state.value.activeModal is GlobalSettingsModal.AddBlockList) {
            contentBlockerCoordinator.cancelAddBlockListIfActive()
        }
        _state.update { it.copy(activeModal = null) }
    }

    private fun launchRefresh(recomputeSandboxStorage: Boolean) {
        refreshJob?.cancel()
        refreshJob = viewModelScope.launch {
            while (true) {
                awaitPendingPersistenceWrites()
                val seqBefore = mutationCounter.get()
                val snapshotResult = runCancellableCatching {
                    loadLightweightSnapshot(recomputeSandboxStorage = recomputeSandboxStorage)
                }
                coroutineContext.ensureActive()
                val snapshot = snapshotResult.getOrElse {
                    emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                    return@launch
                }
                if (mutationCounter.get() != seqBefore || persistenceQueue.hasPending()) {
                    continue
                }
                applySnapshotToState(snapshot)
                break
            }
        }
    }

    private suspend fun reloadLatestPrefsIntoState() {
        if (persistenceQueue.hasQueued()) return
        val seqBefore = mutationCounter.get()
        val snapshot = runCancellableCatching {
            loadLightweightSnapshot(recomputeSandboxStorage = false)
        }.getOrNull() ?: return
        if (mutationCounter.get() != seqBefore || persistenceQueue.hasQueued()) return
        applySnapshotToState(snapshot)
    }

    private suspend fun loadLightweightSnapshot(
        recomputeSandboxStorage: Boolean,
    ): LightweightSnapshot = withContext(ioDispatcher) {
        val isDefaultBrowser = runCancellableCatching { browserRoleGateway.isDefaultBrowser() }.getOrDefault(false)
        val canRequestDefault = runCancellableCatching {
            browserRoleGateway.canRequestDefaultBrowserRole()
        }.getOrDefault(false)
        val isAutofillSupported = runCancellableCatching {
            browserRoleGateway.isAutofillSupported()
        }.getOrDefault(false)

        val toolbarPosition = prefsRepository.getToolbarPosition()
        val sortOrder = prefsRepository.getLiteAppsSortOrder()
        val createHomeScreenIcons = prefsRepository.isCreateHomeScreenIcons()
        val gesturesEnabled = prefsRepository.isGesturesEnabled()
        val openAfterDownloading = prefsRepository.isOpenAfterDownloading()
        val searchQueryUrl = prefsRepository.getSearchQueryUrl()
        val feedNotificationsEnabled = prefsRepository.isFeedNotificationsEnabled()
        val notificationsSyncFreqSec = prefsRepository.getNotificationsSyncFrequencySec()
        val trackingProtectionEnabled = prefsRepository.isTrackingProtectionEnabled()
        val trackingUrlsRemovedCount = prefsRepository.getTrackingUrlsRemovedCount()
        val contentBlockerLastFetchedMs = prefsRepository.getContentBlockerLastFetchedMs()
        val customContentBlockersUrl = prefsRepository.getCustomContentBlockersUrl()

        val sandboxSnapshot = sandboxCoordinator.loadSandboxes(includeStorageBytes = recomputeSandboxStorage)
        val blockLists = blockListRepository.getAllBlockLists()
        val blockedHostCount = runCancellableCatching { blockedHostCountFn() }
            .getOrDefault(_state.value.blockedHostCount)
        val rustCoreVersion = runCancellableCatching {
            withContext(defaultDispatcher) { coreVersionFn() }
        }.getOrDefault(_state.value.rustCoreVersion)

        LightweightSnapshot(
            isDefaultBrowser = isDefaultBrowser,
            canRequestDefaultBrowserRole = canRequestDefault,
            isAutofillSupported = isAutofillSupported,
            toolbarPosition = toolbarPosition,
            defaultSortOrder = sortOrder,
            createHomeScreenIcons = createHomeScreenIcons,
            gesturesEnabled = gesturesEnabled,
            openAfterDownloading = openAfterDownloading,
            searchQueryUrl = searchQueryUrl,
            feedNotificationsEnabled = feedNotificationsEnabled,
            notificationsSyncFrequencySec = notificationsSyncFreqSec,
            trackingProtectionEnabled = trackingProtectionEnabled,
            trackingUrlsRemovedCount = trackingUrlsRemovedCount,
            sandboxes = sandboxSnapshot.items,
            customProfiles = sandboxSnapshot.customProfiles,
            supportsMultiProfile = sandboxSnapshot.supportsMultiProfile,
            totalActiveBrowserTasks = sandboxSnapshot.totalActiveBrowserTasks,
            totalRunningSandboxProcesses = sandboxSnapshot.totalRunningSandboxProcesses,
            totalRunningRssBytes = sandboxSnapshot.totalRunningRssBytes,
            sandboxMaxConcurrentProcesses = sandboxSnapshot.maxConcurrentProcesses,
            sandboxIdleTimeoutMinutes = sandboxSnapshot.idleTimeoutMinutes,
            blockLists = blockLists,
            blockedHostCount = blockedHostCount,
            contentBlockerLastFetchedMs = contentBlockerLastFetchedMs,
            customContentBlockersUrl = customContentBlockersUrl,
            rustCoreVersion = rustCoreVersion,
        )
    }

    private fun applySnapshotToState(snapshot: LightweightSnapshot) {
        _state.update { current ->
            val keepBlockerLists = current.isSyncingBlockLists || contentBlockerCoordinator.isMutationOrSyncActive()
            val mergedSandboxes = sandboxCoordinator.mergeSandboxItemsPreservingClearing(
                incoming = snapshot.sandboxes,
                existing = current.sandboxes,
            )
            val mergedCustom = sandboxCoordinator.mergeCustomProfilesPreservingClearing(
                incoming = snapshot.customProfiles,
                existing = current.customProfiles,
            )
            current.copy(
                isDefaultBrowser = snapshot.isDefaultBrowser,
                canRequestDefaultBrowserRole = snapshot.canRequestDefaultBrowserRole,
                toolbarPosition = snapshot.toolbarPosition,
                defaultSortOrder = snapshot.defaultSortOrder,
                createHomeScreenIcons = snapshot.createHomeScreenIcons,
                gesturesEnabled = snapshot.gesturesEnabled,
                openAfterDownloading = snapshot.openAfterDownloading,
                searchQueryUrl = snapshot.searchQueryUrl,
                feedNotificationsEnabled = snapshot.feedNotificationsEnabled,
                notificationsSyncFrequencySec = snapshot.notificationsSyncFrequencySec,
                sandboxes = mergedSandboxes,
                customProfiles = mergedCustom,
                supportsMultiProfile = snapshot.supportsMultiProfile,
                totalActiveBrowserTasks = snapshot.totalActiveBrowserTasks,
                totalRunningSandboxProcesses = snapshot.totalRunningSandboxProcesses,
                totalRunningRssBytes = snapshot.totalRunningRssBytes,
                sandboxMaxConcurrentProcesses = snapshot.sandboxMaxConcurrentProcesses,
                sandboxIdleTimeoutMinutes = snapshot.sandboxIdleTimeoutMinutes,
                isAutofillSupported = snapshot.isAutofillSupported,
                trackingProtectionEnabled = snapshot.trackingProtectionEnabled,
                trackingUrlsRemovedCount = snapshot.trackingUrlsRemovedCount,
                blockLists = if (keepBlockerLists) current.blockLists else snapshot.blockLists,
                blockedHostCount = if (keepBlockerLists) current.blockedHostCount else snapshot.blockedHostCount,
                contentBlockerLastFetchedMs = if (keepBlockerLists) {
                    current.contentBlockerLastFetchedMs
                } else {
                    snapshot.contentBlockerLastFetchedMs
                },
                customContentBlockersUrl = snapshot.customContentBlockersUrl,
                rustCoreVersion = snapshot.rustCoreVersion,
            )
        }
    }

    private suspend fun awaitPendingPersistenceWrites() {
        persistenceQueue.awaitIdle()
    }

    private fun enqueuePersistenceWrite(op: suspend () -> Unit) {
        persistenceQueue.enqueue(op)
    }

    private fun emitEffect(effect: GlobalSettingsEffect) {
        _effects.emitBuffered(viewModelScope, effect)
    }

    private data class LightweightSnapshot(
        val isDefaultBrowser: Boolean,
        val canRequestDefaultBrowserRole: Boolean,
        val isAutofillSupported: Boolean,
        val toolbarPosition: ToolbarPosition,
        val defaultSortOrder: LiteAppsSortOrder,
        val createHomeScreenIcons: Boolean,
        val gesturesEnabled: Boolean,
        val openAfterDownloading: Boolean,
        val searchQueryUrl: String,
        val feedNotificationsEnabled: Boolean,
        val notificationsSyncFrequencySec: Long,
        val trackingProtectionEnabled: Boolean,
        val trackingUrlsRemovedCount: Long,
        val sandboxes: List<SandboxItemUi>,
        val customProfiles: List<CustomSandboxProfileUi>,
        val supportsMultiProfile: Boolean,
        val totalActiveBrowserTasks: Int,
        val totalRunningSandboxProcesses: Int,
        val totalRunningRssBytes: Long,
        val sandboxMaxConcurrentProcesses: Int,
        val sandboxIdleTimeoutMinutes: Int,
        val blockLists: List<BlockList>,
        val blockedHostCount: Long,
        val contentBlockerLastFetchedMs: Long,
        val customContentBlockersUrl: String?,
        val rustCoreVersion: String,
    )

    companion object {
        const val DEFAULT_SANDBOX_BACKUP_FILE_NAME: String = "litebox-sandboxes.json"
    }
}
