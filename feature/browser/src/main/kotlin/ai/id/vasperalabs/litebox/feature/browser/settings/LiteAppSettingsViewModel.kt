package ai.id.vasperalabs.litebox.feature.browser.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import ai.id.vasperalabs.litebox.core.database.BlockListRepository
import ai.id.vasperalabs.litebox.core.database.DomainUserAgentRuleRepository
import ai.id.vasperalabs.litebox.core.database.LiteAppRepository
import ai.id.vasperalabs.litebox.core.database.SandboxPolicyRepository
import ai.id.vasperalabs.litebox.core.database.UserAgentPresetRepository
import ai.id.vasperalabs.litebox.core.domain.emitBuffered
import ai.id.vasperalabs.litebox.core.domain.runCancellableCatching
import ai.id.vasperalabs.litebox.core.domain.sandbox.SandboxUiSnapshotLoader
import ai.id.vasperalabs.litebox.core.model.BlockList
import ai.id.vasperalabs.litebox.core.model.CoreWebViewSettings
import ai.id.vasperalabs.litebox.core.model.CustomSandboxProfile
import ai.id.vasperalabs.litebox.core.model.DEFAULT_LITE_APP_KEY
import ai.id.vasperalabs.litebox.core.model.DayNightMode
import ai.id.vasperalabs.litebox.core.model.Endpoint
import ai.id.vasperalabs.litebox.core.model.EndpointRole
import ai.id.vasperalabs.litebox.core.model.LiteApp
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.model.Tag
import ai.id.vasperalabs.litebox.core.model.UserAgentPreset
import ai.id.vasperalabs.litebox.core.network.HttpFetcher
import ai.id.vasperalabs.litebox.core.prefs.PrefsRepository
import ai.id.vasperalabs.litebox.core.rustbridge.RustCoreBridge
import ai.id.vasperalabs.litebox.core.ui.fonts.FontDiskStore
import ai.id.vasperalabs.litebox.core.ui.fonts.InstalledFont
import ai.id.vasperalabs.litebox.core.ui.icons.LiteAppIconStore
import ai.id.vasperalabs.litebox.feature.browser.DiscoveredPageMetadata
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
import uniffi.litebox_core.ParsedHostsResult
import uniffi.litebox_core.UserAgentResolution
import java.io.File
import kotlin.coroutines.coroutineContext

/**
 * Dedicated ViewModel for all 9 per-Lite-App settings screens and 11 in-window modals.
 *
 * Enforces fail-closed `:incognito` lockout (`isIncognitoProcess == true`) across every bind and mutation,
 * serializes DB mutations via a FIFO single-writer queue, and notifies `BrowserViewModel` of persisted changes.
 */
class LiteAppSettingsViewModel(
    private val liteAppRepository: LiteAppRepository,
    private val userAgentPresetRepository: UserAgentPresetRepository,
    private val blockListRepository: BlockListRepository,
    private val prefsRepository: PrefsRepository,
    private val httpFetcher: HttpFetcher,
    private val endpointTester: EndpointTester,
    private val filesDir: File,
    private val isIncognitoProcess: Boolean,
    private val chromeMajorVersionProvider: () -> String = { LiteAppSettingsUiState.DEFAULT_CHROME_MAJOR_VERSION },
    private val resolveUserAgentFn: (String, String?, Boolean) -> UserAgentResolution = RustCoreBridge::resolveUserAgent,
    private val parseHostsTextFn: suspend (String) -> ParsedHostsResult,
    private val seedBundledUserAgentsIfEmptyFn: suspend () -> Unit = {},
    private val seedBundledBlockListsIfEmptyFn: suspend () -> Unit = {},
    private val ensureContentBlockerHydratedFn: suspend () -> Result<Unit> = { Result.success(Unit) },
    private val reloadContentBlockerEngineFn: suspend () -> Result<Unit> = { Result.success(Unit) },
    private val blockedHostCountFn: suspend () -> Long = { 0L },
    private val syncContentBlockersFn: suspend () -> Result<Unit> = { Result.success(Unit) },
    private val fetchFaviconPngFn: suspend (String) -> Result<ByteArray> = {
        Result.failure(UnsupportedOperationException("Favicon fetcher not configured"))
    },
    private val downloadBundledFontsFn: suspend () -> Result<Unit> = {
        Result.failure(UnsupportedOperationException("Font downloader not configured"))
    },
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val clock: () -> Long = System::currentTimeMillis,
    private val resolveEndpointUserAgentFn: (suspend (url: String, settings: CoreWebViewSettings) -> String?)? = null,
    private val domainUserAgentRuleRepository: DomainUserAgentRuleRepository? = null,
    private val sandboxPolicyRepository: SandboxPolicyRepository? = null,
    private val supportsMultiProfileFn: () -> Boolean = { true },
    private val ensureMigratedFn: (suspend () -> Unit)? = null,
) : ViewModel() {
    private val _state = MutableStateFlow(
        LiteAppSettingsUiState(
            isIncognito = isIncognitoProcess,
            chromeMajorVersion = resolveChromeMajorVersionSafe(),
        ),
    )
    val state: StateFlow<LiteAppSettingsUiState> = _state.asStateFlow()

    private val _effects = Channel<LiteAppSettingsEffect>(Channel.BUFFERED)
    val effects: Flow<LiteAppSettingsEffect> = _effects.receiveAsFlow()

    private var bindJob: Job? = null
    private var hostRefreshJob: Job? = null

    private val sandboxSnapshotLoader = SandboxUiSnapshotLoader(
        liteAppRepository = liteAppRepository,
        sandboxPolicyRepository = sandboxPolicyRepository,
        ioDispatcher = ioDispatcher,
    )

    private val writeSession: LiteAppSettingsWriteSession = LiteAppSettingsWriteSession(
        scope = viewModelScope,
        ioDispatcher = ioDispatcher,
        isIncognitoProcess = isIncognitoProcess,
        state = _state,
        emitEffect = ::emitEffect,
        onResyncAfterFailure = { expectedGen, enqueueSeq ->
            resyncAfterPersistenceFailure(expectedGen, enqueueSeq)
        },
    )

    private val contentBlockerCoordinator: LiteAppContentBlockerCoordinator = LiteAppContentBlockerCoordinator(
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
        writeSession = writeSession,
        emitEffect = ::emitEffect,
    )

    private val appearanceFontsAndTagsCoordinator: AppearanceFontsAndTagsCoordinator =
        AppearanceFontsAndTagsCoordinator(
            scope = viewModelScope,
            liteAppRepository = liteAppRepository,
            prefsRepository = prefsRepository,
            filesDir = filesDir,
            downloadBundledFontsFn = downloadBundledFontsFn,
            ioDispatcher = ioDispatcher,
            state = _state,
            writeSession = writeSession,
            emitEffect = ::emitEffect,
        )

    private val userAgentCoordinator: LiteAppUserAgentCoordinator = LiteAppUserAgentCoordinator(
        scope = viewModelScope,
        liteAppRepository = liteAppRepository,
        userAgentPresetRepository = userAgentPresetRepository,
        domainUserAgentRuleRepository = domainUserAgentRuleRepository,
        ensureMigratedFn = ensureMigratedFn,
        chromeMajorVersionProvider = chromeMajorVersionProvider,
        resolveUserAgentFn = resolveUserAgentFn,
        defaultDispatcher = defaultDispatcher,
        state = _state,
        writeSession = writeSession,
        emitEffect = ::emitEffect,
        updateWebSettings = appearanceFontsAndTagsCoordinator::updateWebSettings,
    )

    private val endpointCoordinator: EndpointCrudAndTestCoordinator = EndpointCrudAndTestCoordinator(
        scope = viewModelScope,
        liteAppRepository = liteAppRepository,
        endpointTester = endpointTester,
        domainUserAgentRuleRepository = domainUserAgentRuleRepository,
        resolveEndpointUserAgentFn = resolveEndpointUserAgentFn,
        resolveUserAgentFn = resolveUserAgentFn,
        resolveChromeMajorVersionSafe = ::resolveChromeMajorVersionSafe,
        runMigrationSafely = { userAgentCoordinator.runMigrationSafely() },
        defaultDispatcher = defaultDispatcher,
        state = _state,
        writeSession = writeSession,
        emitEffect = ::emitEffect,
    )

    private val identityIconAndSandboxCoordinator: LiteAppIdentityIconAndSandboxCoordinator =
        LiteAppIdentityIconAndSandboxCoordinator(
            scope = viewModelScope,
            liteAppRepository = liteAppRepository,
            filesDir = filesDir,
            isIncognitoProcess = isIncognitoProcess,
            fetchFaviconPngFn = fetchFaviconPngFn,
            supportsMultiProfileFn = supportsMultiProfileFn,
            resolveChromeMajorVersionSafe = ::resolveChromeMajorVersionSafe,
            ioDispatcher = ioDispatcher,
            clock = clock,
            state = _state,
            writeSession = writeSession,
            emitEffect = ::emitEffect,
            cancelSiblingTransientJobsForDelete = { cancelTransientJobs(cancelBind = true, cancelDelete = false) },
        )

    /** Binds [liteAppKey] and passive [discoveredPageMetadata] for editing, refusing all loads in `:incognito`. */
    fun bindLiteApp(
        liteAppKey: String,
        discoveredPageMetadata: DiscoveredPageMetadata?,
        activePageUrl: String? = null,
        forceReload: Boolean = false,
    ) {
        if (isIncognitoProcess) {
            resetToLockedIncognitoState()
            return
        }

        val trimmedKey = liteAppKey.trim()
        if (trimmedKey.isEmpty() || trimmedKey == DEFAULT_LITE_APP_KEY) {
            resetToUnboundState()
            return
        }

        val cleanActiveUrl = activePageUrl?.trim()?.takeIf { it.isNotEmpty() }
        val currentState = _state.value
        if (!forceReload &&
            currentState.liteAppKey == trimmedKey &&
            writeSession.currentLiteApp != null &&
            !currentState.isLoading
        ) {
            writeSession.boundActivePageUrl = cleanActiveUrl
            _state.update { it.copy(discoveredPageMetadata = discoveredPageMetadata) }
            return
        }

        cancelTransientJobs(cancelBind = true, cancelDelete = false)
        val bindGeneration = writeSession.incrementBindingGeneration()
        writeSession.currentLiteApp = null
        writeSession.boundActivePageUrl = cleanActiveUrl
        val isKeySwitch = currentState.liteAppKey != trimmedKey
        _state.update {
            if (isKeySwitch) {
                LiteAppSettingsUiState(
                    isIncognito = false,
                    isLoading = true,
                    liteAppKey = trimmedKey,
                    discoveredPageMetadata = discoveredPageMetadata,
                    chromeMajorVersion = it.chromeMajorVersion,
                )
            } else {
                it.copy(
                    isLoading = true,
                    liteAppKey = trimmedKey,
                    discoveredPageMetadata = discoveredPageMetadata,
                    themeHexValidationError = null,
                    blockListError = null,
                    fontDownloadError = null,
                    isUpdatingIcon = false,
                    isSyncingBlockLists = false,
                    isDownloadingFonts = false,
                    endpointTestState = EndpointTestState(),
                    activeModal = null,
                )
            }
        }

        bindJob = viewModelScope.launch {
            identityIconAndSandboxCoordinator.awaitActiveDeleteJob()
            awaitPendingPersistenceWrites()
            val snapshot = withContext(ioDispatcher) { loadBoundSnapshot(trimmedKey) }
            coroutineContext.ensureActive()
            if (writeSession.bindingGeneration != bindGeneration) return@launch

            if (snapshot == null) {
                resetToUnboundState()
                return@launch
            }

            val uaPreview = userAgentCoordinator.resolveUserAgentPreviewSafe(
                chromeMajor = snapshot.chromeMajor,
                userAgentSetting = snapshot.liteApp.settings.userAgent,
                desktopMode = snapshot.liteApp.settings.desktopMode,
            )
            coroutineContext.ensureActive()
            if (writeSession.bindingGeneration != bindGeneration) return@launch

            writeSession.currentLiteApp = snapshot.liteApp
            val (resolvedSandbox, resolvedSandboxId, resolvedCustomProfile) =
                identityIconAndSandboxCoordinator.resolveSandboxSelection(
                    snapshot.liteApp.sandbox,
                    snapshot.customProfiles,
                )
            _state.value = LiteAppSettingsUiState(
                isIncognito = false,
                isLoading = false,
                liteAppKey = snapshot.liteApp.key,
                liteAppName = snapshot.liteApp.name,
                startUrl = snapshot.liteApp.startUrl,
                sandbox = resolvedSandbox,
                sandboxId = resolvedSandboxId,
                customSandboxProfile = resolvedCustomProfile,
                customProfiles = snapshot.customProfiles,
                supportsMultiProfile = snapshot.supportsMultiProfile,
                sandboxLabels = snapshot.sandboxLabels,
                disabledSandboxes = snapshot.disabledSandboxes,
                themeColorHex = snapshot.liteApp.themeColorHex,
                iconFile = snapshot.iconFile,
                iconVersion = snapshot.iconVersion,
                discoveredPageMetadata = _state.value.discoveredPageMetadata,
                settings = snapshot.liteApp.settings,
                permissions = snapshot.liteApp.permissions,
                globalDayNightMode = snapshot.globalDayNightMode,
                userAgentPresets = snapshot.userAgentPresets,
                userAgentPreview = uaPreview,
                chromeMajorVersion = snapshot.chromeMajor,
                allTags = snapshot.allTags,
                assignedTagNames = snapshot.assignedTagNames,
                endpointsByRole = snapshot.endpointsByRole,
                blockLists = snapshot.blockLists,
                blockedHostCount = snapshot.blockedHostCount,
                contentBlockerLastFetchedMs = snapshot.contentBlockerLastFetchedMs,
                blockListError = snapshot.hydrateError,
                installedFonts = snapshot.installedFonts,
                selectedReaderFontPath = snapshot.selectedReaderFontPath,
            )
        }
    }

    /** Refreshes persisted snapshots on host resume while preserving open modals and active icon/form work. */
    fun refreshOnHostStart(
        liteAppKey: String,
        discoveredPageMetadata: DiscoveredPageMetadata?,
        activePageUrl: String? = null,
    ) {
        if (isIncognitoProcess) {
            resetToLockedIncognitoState()
            return
        }

        val trimmedKey = liteAppKey.trim()
        if (trimmedKey.isEmpty() || trimmedKey == DEFAULT_LITE_APP_KEY) {
            resetToUnboundState()
            return
        }

        val cleanActiveUrl = activePageUrl?.trim()?.takeIf { it.isNotEmpty() }
        val currentState = _state.value
        if (currentState.liteAppKey != trimmedKey || (writeSession.currentLiteApp == null && bindJob?.isActive != true)) {
            bindLiteApp(
                liteAppKey = trimmedKey,
                discoveredPageMetadata = discoveredPageMetadata,
                activePageUrl = cleanActiveUrl,
                forceReload = true,
            )
            return
        }

        writeSession.boundActivePageUrl = cleanActiveUrl
        _state.update { it.copy(discoveredPageMetadata = discoveredPageMetadata) }
        if (currentState.isLoading) {
            return
        }

        hostRefreshJob?.cancel()
        val expectedGeneration = writeSession.bindingGeneration
        hostRefreshJob = viewModelScope.launch {
            identityIconAndSandboxCoordinator.awaitActiveDeleteJob()
            awaitPendingPersistenceWrites()
            val iconSeqBefore = identityIconAndSandboxCoordinator.iconMutationCounter
            val snapshot = withContext(ioDispatcher) { loadBoundSnapshot(trimmedKey) }
            coroutineContext.ensureActive()
            if (writeSession.bindingGeneration != expectedGeneration) return@launch

            if (snapshot == null) {
                resetToUnboundState()
                return@launch
            }

            val uaPreview = if (!userAgentCoordinator.isPreviewActive()) {
                userAgentCoordinator.resolveUserAgentPreviewSafe(
                    chromeMajor = snapshot.chromeMajor,
                    userAgentSetting = snapshot.liteApp.settings.userAgent,
                    desktopMode = snapshot.liteApp.settings.desktopMode,
                )
            } else {
                null
            }
            coroutineContext.ensureActive()
            if (writeSession.bindingGeneration != expectedGeneration) return@launch

            val pendingWrites = writeSession.hasPendingPersistenceWrites()
            if (!pendingWrites) {
                writeSession.currentLiteApp = snapshot.liteApp
            }
            _state.update { current ->
                val keepLocalDbFields = pendingWrites
                val keepIcon = current.isUpdatingIcon ||
                    identityIconAndSandboxCoordinator.isIconFetchActive() ||
                    identityIconAndSandboxCoordinator.iconMutationCounter != iconSeqBefore
                val keepBlockLists = current.isSyncingBlockLists ||
                    contentBlockerCoordinator.isMutationOrSyncActive()
                val keepFonts = current.isDownloadingFonts ||
                    appearanceFontsAndTagsCoordinator.areFontJobsActive()
                val keepUaPreview = keepLocalDbFields ||
                    userAgentCoordinator.isPreviewActive() ||
                    uaPreview == null

                val resolvedLiteApp = if (keepLocalDbFields) writeSession.currentLiteApp else snapshot.liteApp
                val nextIconFile = if (keepIcon) current.iconFile else snapshot.iconFile
                val nextIconVersion = when {
                    keepIcon -> current.iconVersion
                    snapshot.iconFile != null -> {
                        if (current.iconFile?.canonicalPath == snapshot.iconFile.canonicalPath) {
                            maxOf(current.iconVersion, snapshot.iconVersion)
                        } else {
                            maxOf(snapshot.iconVersion, current.iconVersion + 1L)
                        }
                    }
                    current.iconFile != null -> maxOf(clock(), current.iconVersion + 1L)
                    else -> current.iconVersion
                }

                val resolvedSelection = resolvedLiteApp?.let {
                    identityIconAndSandboxCoordinator.resolveSandboxSelection(it.sandbox, snapshot.customProfiles)
                }
                current.copy(
                    isIncognito = false,
                    isLoading = false,
                    liteAppKey = snapshot.liteApp.key,
                    liteAppName = resolvedLiteApp?.name ?: current.liteAppName,
                    startUrl = resolvedLiteApp?.startUrl ?: current.startUrl,
                    sandbox = resolvedSelection?.first ?: current.sandbox,
                    sandboxId = resolvedSelection?.second ?: current.sandboxId,
                    customSandboxProfile = if (resolvedSelection != null) resolvedSelection.third else current.customSandboxProfile,
                    customProfiles = snapshot.customProfiles,
                    supportsMultiProfile = snapshot.supportsMultiProfile,
                    sandboxLabels = snapshot.sandboxLabels,
                    disabledSandboxes = snapshot.disabledSandboxes,
                    themeColorHex = if (keepLocalDbFields) current.themeColorHex else snapshot.liteApp.themeColorHex,
                    iconFile = nextIconFile,
                    iconVersion = nextIconVersion,
                    settings = if (keepLocalDbFields) current.settings else snapshot.liteApp.settings,
                    permissions = if (keepLocalDbFields) current.permissions else snapshot.liteApp.permissions,
                    globalDayNightMode = snapshot.globalDayNightMode,
                    userAgentPresets = if (keepLocalDbFields) current.userAgentPresets else snapshot.userAgentPresets,
                    userAgentPreview = if (keepUaPreview) current.userAgentPreview else uaPreview,
                    chromeMajorVersion = snapshot.chromeMajor,
                    allTags = if (keepLocalDbFields) current.allTags else snapshot.allTags,
                    assignedTagNames = if (keepLocalDbFields) current.assignedTagNames else snapshot.assignedTagNames,
                    endpointsByRole = if (keepLocalDbFields) current.endpointsByRole else snapshot.endpointsByRole,
                    blockLists = if (keepBlockLists) current.blockLists else snapshot.blockLists,
                    blockedHostCount = if (keepBlockLists) current.blockedHostCount else snapshot.blockedHostCount,
                    contentBlockerLastFetchedMs = if (keepBlockLists) {
                        current.contentBlockerLastFetchedMs
                    } else {
                        snapshot.contentBlockerLastFetchedMs
                    },
                    blockListError = if (keepBlockLists) {
                        current.blockListError
                    } else {
                        snapshot.hydrateError ?: current.blockListError
                    },
                    installedFonts = if (keepFonts) current.installedFonts else snapshot.installedFonts,
                    selectedReaderFontPath = if (keepFonts) {
                        current.selectedReaderFontPath
                    } else {
                        snapshot.selectedReaderFontPath
                    },
                )
            }
        }
    }

    /** Handles a typed user event from any of the 9 per-Lite-App settings screens or 11 modals. */
    fun onEvent(event: LiteAppSettingsEvent) {
        when (event) {
            LiteAppSettingsEvent.DismissModal -> handleDismissModal()
            LiteAppSettingsEvent.ClearEndpointTest -> endpointCoordinator.clearEndpointTestInternal()
            LiteAppSettingsEvent.DismissBlockListError -> _state.update { it.copy(blockListError = null) }
            is LiteAppSettingsEvent.CopyColorHex -> handleCopyColorHex(event.hexColor)

            // Identity, Icon, Sandbox & Deletion
            LiteAppSettingsEvent.OpenEditIdentityModal -> openModal {
                LiteAppSettingsModal.EditIdentity(name = it.liteAppName, startUrl = it.startUrl)
            }
            is LiteAppSettingsEvent.UpdateEditIdentityFields ->
                identityIconAndSandboxCoordinator.updateEditIdentityFields(event.name, event.startUrl)
            is LiteAppSettingsEvent.SaveIdentity ->
                identityIconAndSandboxCoordinator.handleSaveIdentity(event.name, event.startUrl)
            LiteAppSettingsEvent.OpenIconActionsModal -> openModal {
                LiteAppSettingsModal.IconActions(
                    discoveredFaviconUrl = it.discoveredPageMetadata?.faviconUrl,
                    hasCustomIcon = it.iconFile != null,
                    isUpdatingIcon = it.isUpdatingIcon,
                )
            }
            LiteAppSettingsEvent.RequestPickIconFromDevice -> {
                if (!writeSession.guardMutable()) return
                emitEffect(LiteAppSettingsEffect.LaunchIconPicker)
            }
            is LiteAppSettingsEvent.SaveIconPngBytes ->
                identityIconAndSandboxCoordinator.saveIconPngBytesInternal(event.pngBytes)
            LiteAppSettingsEvent.FetchDiscoveredFavicon ->
                identityIconAndSandboxCoordinator.handleFetchDiscoveredFavicon()
            LiteAppSettingsEvent.ResetIconToMonogram ->
                identityIconAndSandboxCoordinator.handleResetIconToMonogram()
            LiteAppSettingsEvent.OpenSandboxPicker -> openModal { LiteAppSettingsModal.SandboxPicker }
            is LiteAppSettingsEvent.SelectSandbox ->
                identityIconAndSandboxCoordinator.handleSelectSandboxId(SandboxId.BuiltIn(event.sandbox))
            is LiteAppSettingsEvent.SelectSandboxId ->
                identityIconAndSandboxCoordinator.handleSelectSandboxId(event.sandboxId)
            LiteAppSettingsEvent.RequestDeleteLiteApp -> openModal {
                LiteAppSettingsModal.ConfirmDeleteLiteApp(it.liteAppName)
            }
            LiteAppSettingsEvent.ConfirmDeleteLiteApp ->
                identityIconAndSandboxCoordinator.handleConfirmDeleteLiteApp()

            // Behavior Settings
            is LiteAppSettingsEvent.SetFullScreen ->
                appearanceFontsAndTagsCoordinator.updateWebSettings(false) { it.copy(fullScreen = event.enabled) }
            is LiteAppSettingsEvent.SetFrameless ->
                appearanceFontsAndTagsCoordinator.updateWebSettings(false) { it.copy(frameless = event.enabled) }
            is LiteAppSettingsEvent.SetPullToRefresh ->
                appearanceFontsAndTagsCoordinator.updateWebSettings(false) { it.copy(pullToRefresh = event.enabled) }
            is LiteAppSettingsEvent.SetJavaScript ->
                appearanceFontsAndTagsCoordinator.updateWebSettings(true) { it.copy(javascript = event.enabled) }
            is LiteAppSettingsEvent.SetLoadImages ->
                appearanceFontsAndTagsCoordinator.updateWebSettings(true) { it.copy(loadImages = event.enabled) }
            is LiteAppSettingsEvent.SetSaveData ->
                appearanceFontsAndTagsCoordinator.updateWebSettings(true) { it.copy(saveData = event.enabled) }
            is LiteAppSettingsEvent.SetOpenLinksMode ->
                appearanceFontsAndTagsCoordinator.updateWebSettings(false) { it.copy(openLinks = event.mode) }
            is LiteAppSettingsEvent.SetAllowAppLaunches ->
                appearanceFontsAndTagsCoordinator.updateWebSettings(false) { it.copy(allowAppLaunches = event.enabled) }
            is LiteAppSettingsEvent.SetAllowAppInstalls ->
                appearanceFontsAndTagsCoordinator.updateWebSettings(false) { it.copy(allowAppInstalls = event.enabled) }

            // Privacy & Permissions Settings
            is LiteAppSettingsEvent.SetBlockMalware ->
                appearanceFontsAndTagsCoordinator.updateWebSettings(true) { it.copy(blockMalware = event.enabled) }
            is LiteAppSettingsEvent.SetBlockPopups ->
                appearanceFontsAndTagsCoordinator.updateWebSettings(false) { it.copy(blockPopups = event.enabled) }
            is LiteAppSettingsEvent.SetBlockThirdPartyCookies -> appearanceFontsAndTagsCoordinator.updateWebSettings(
                true,
            ) {
                it.copy(blockThirdPartyCookies = event.enabled)
            }
            is LiteAppSettingsEvent.SetPermission ->
                appearanceFontsAndTagsCoordinator.handleSetPermission(event.category, event.state)
            LiteAppSettingsEvent.ResetAllPermissions ->
                appearanceFontsAndTagsCoordinator.handleResetAllPermissions()

            // Theme & Appearance Settings
            is LiteAppSettingsEvent.SelectThemeColorHex ->
                appearanceFontsAndTagsCoordinator.handleSelectThemeColorHex(event.hexColor)
            is LiteAppSettingsEvent.ApplyCustomThemeColorHex ->
                appearanceFontsAndTagsCoordinator.handleApplyCustomThemeColorHex(event.rawHex)
            is LiteAppSettingsEvent.SetDayNightMode ->
                appearanceFontsAndTagsCoordinator.updateWebSettings(false) { it.copy(dayNightMode = event.mode) }
            is LiteAppSettingsEvent.SetAllowDarkening ->
                appearanceFontsAndTagsCoordinator.updateWebSettings(false) { it.copy(allowDarkening = event.enabled) }
            is LiteAppSettingsEvent.SetTextZoom ->
                appearanceFontsAndTagsCoordinator.updateWebSettings(false) {
                    it.copy(textZoom = event.zoomPercent.coerceIn(MIN_TEXT_ZOOM, MAX_TEXT_ZOOM))
                }
            LiteAppSettingsEvent.OpenReaderFontPicker ->
                appearanceFontsAndTagsCoordinator.handleOpenReaderFontPicker()
            is LiteAppSettingsEvent.SelectReaderFont ->
                appearanceFontsAndTagsCoordinator.handleSelectReaderFont(event.canonicalPath)
            LiteAppSettingsEvent.DownloadReaderFonts ->
                appearanceFontsAndTagsCoordinator.handleDownloadReaderFonts()

            // User-Agent Settings
            is LiteAppSettingsEvent.SelectUserAgent -> userAgentCoordinator.handleSelectUserAgent(event.userAgentValue)
            is LiteAppSettingsEvent.SelectUserAgentCategory ->
                _state.update { it.copy(userAgentCategory = event.category) }
            is LiteAppSettingsEvent.UpdateUserAgentSearchQuery ->
                _state.update { it.copy(userAgentSearchQuery = event.query) }
            LiteAppSettingsEvent.OpenAddUserAgentPresetModal -> openModal { LiteAppSettingsModal.EditUserAgentPreset() }
            is LiteAppSettingsEvent.OpenEditUserAgentPresetModal ->
                userAgentCoordinator.handleOpenEditUserAgentPresetModal(event.preset)
            is LiteAppSettingsEvent.UpdateEditUserAgentPresetFields ->
                userAgentCoordinator.updateEditUserAgentPresetFields(event.title, event.userAgent)
            is LiteAppSettingsEvent.SaveUserAgentPreset ->
                userAgentCoordinator.handleSaveUserAgentPreset(event.editingId, event.title, event.userAgent)
            is LiteAppSettingsEvent.DeleteUserAgentPreset ->
                userAgentCoordinator.handleDeleteUserAgentPreset(event.preset)

            // Tags Settings
            is LiteAppSettingsEvent.ToggleTag ->
                appearanceFontsAndTagsCoordinator.handleToggleTag(event.tag, event.assigned)
            LiteAppSettingsEvent.OpenAddTagModal -> openModal { LiteAppSettingsModal.AddTag() }
            is LiteAppSettingsEvent.UpdateAddTagName ->
                appearanceFontsAndTagsCoordinator.updateAddTagName(event.name)
            is LiteAppSettingsEvent.CreateAndAssignTag ->
                appearanceFontsAndTagsCoordinator.handleCreateAndAssignTag(event.rawName)

            // Endpoints Settings
            is LiteAppSettingsEvent.OpenAddEndpointModal -> endpointCoordinator.handleOpenAddEndpointModal(event)
            is LiteAppSettingsEvent.OpenEditEndpointModal ->
                endpointCoordinator.handleOpenEditEndpointModal(event.endpoint)
            is LiteAppSettingsEvent.UpdateEditEndpointFields ->
                endpointCoordinator.updateEditEndpointFields(event.name, event.url, event.selector)
            is LiteAppSettingsEvent.SaveEndpoint -> endpointCoordinator.handleSaveEndpoint(
                event.role,
                event.editingId,
                event.name,
                event.url,
                event.selector,
            )
            is LiteAppSettingsEvent.ToggleEndpointEnabled ->
                endpointCoordinator.handleToggleEndpointEnabled(event.endpointId, event.enabled)
            is LiteAppSettingsEvent.RequestDeleteEndpoint -> openModal {
                LiteAppSettingsModal.ConfirmDeleteEndpoint(event.endpoint)
            }
            is LiteAppSettingsEvent.ConfirmDeleteEndpoint ->
                endpointCoordinator.handleConfirmDeleteEndpoint(event.endpoint)
            is LiteAppSettingsEvent.TestEndpoint ->
                endpointCoordinator.handleTestEndpoint(event.role, event.url, event.selector)
            is LiteAppSettingsEvent.AddDiscoveredFeed -> endpointCoordinator.handleAddDiscoveredFeed(event.feedUrl)

            // Content Blocker Catalog Settings
            LiteAppSettingsEvent.RefreshBlockLists -> contentBlockerCoordinator.handleRefreshBlockLists()
            is LiteAppSettingsEvent.ToggleBlockListEnabled ->
                contentBlockerCoordinator.handleToggleBlockListEnabled(event.id, event.enabled)
            LiteAppSettingsEvent.OpenAddBlockListModal -> contentBlockerCoordinator.handleOpenAddBlockListModal()
            is LiteAppSettingsEvent.UpdateAddBlockListFields ->
                contentBlockerCoordinator.updateAddBlockListFields(event.name, event.url)
            LiteAppSettingsEvent.SubmitAddBlockList -> contentBlockerCoordinator.handleSubmitAddBlockList()
            is LiteAppSettingsEvent.RequestDeleteBlockList ->
                contentBlockerCoordinator.handleRequestDeleteBlockList(event.blockList)
            is LiteAppSettingsEvent.ConfirmDeleteBlockList ->
                contentBlockerCoordinator.handleConfirmDeleteBlockList(event.blockList)
        }
    }

    /** Persists picked PNG bytes from the system image picker into `<filesDir>/icons/<key>.png`. */
    fun onIconPngBytesPicked(pngBytes: ByteArray) {
        identityIconAndSandboxCoordinator.saveIconPngBytesInternal(pngBytes)
    }

    /** Reports an icon pick/decode failure while clearing any in-flight icon loading state. */
    fun onIconPickFailed() {
        identityIconAndSandboxCoordinator.onIconPickFailed()
    }

    /** Suspends until all queued FIFO persistence writes have drained cleanly. */
    internal suspend fun awaitPendingPersistenceWrites() {
        writeSession.awaitIdle()
    }

    override fun onCleared() {
        super.onCleared()
        writeSession.incrementBindingGeneration()
        cancelTransientJobs(cancelBind = true, cancelDelete = true)
        writeSession.cancelAndClear()
    }

    private inline fun openModal(factory: (LiteAppSettingsUiState) -> LiteAppSettingsModal) {
        if (!writeSession.guardMutable()) return
        _state.update { it.copy(activeModal = factory(it)) }
    }

    private fun handleDismissModal() {
        val active = _state.value.activeModal
        if (active is LiteAppSettingsModal.AddBlockList) {
            contentBlockerCoordinator.cancelAddBlockListIfActive()
        }
        if (active is LiteAppSettingsModal.EditEndpoint) {
            endpointCoordinator.clearEndpointTestInternal()
        }
        _state.update { it.copy(activeModal = null) }
    }

    private fun handleCopyColorHex(rawHex: String) {
        if (isIncognitoProcess) {
            emitEffect(LiteAppSettingsEffect.ShowToast(SettingsToastKey.INCOGNITO_LOCKED))
            return
        }
        val trimmed = rawHex.trim()
        if (trimmed.isEmpty()) return
        emitEffect(LiteAppSettingsEffect.CopyToClipboard(trimmed))
        emitEffect(LiteAppSettingsEffect.ShowToast(SettingsToastKey.HEX_COPIED))
    }

    private suspend fun loadBoundSnapshot(liteAppKey: String): BoundSnapshot? {
        val liteApp = liteAppRepository.getByKey(liteAppKey)
            ?.takeUnless { it.key == DEFAULT_LITE_APP_KEY }
            ?: return null

        val iconInfo = LiteAppIconStore.existingIconInfoOrNull(filesDir, liteApp.key, ioDispatcher)
        val globalDayNight = prefsRepository.getDarkMode()
        val endpointsByRole = liteAppRepository.getAllEndpoints(liteApp.key).groupBy { it.role }
        val allTags = liteAppRepository.getAllTags()
        val assignedTagNames = liteAppRepository.getTagNamesForLiteApp(liteApp.key).toSet()

        if (userAgentPresetRepository.getBundledPresetCount() == 0) {
            seedBundledUserAgentsIfEmptyFn()
        }
        val userAgentPresets = userAgentPresetRepository.getAllPresets()

        val blockerSnapshot = contentBlockerCoordinator.loadInitialCatalog()
        val hydrateError = contentBlockerCoordinator.reloadErrorMessageOrNull(
            blockerSnapshot.hydrateError?.let { Result.failure(it) } ?: Result.success(Unit),
        )

        val installedFonts = FontDiskStore.listInstalledFonts(filesDir, ioDispatcher)
        val storedFontPath = prefsRepository.getReaderFontFile()
        val validFontFile = FontDiskStore.resolveValidFontFileOrNull(filesDir, storedFontPath, ioDispatcher)
        userAgentCoordinator.runMigrationSafely()
        val sandboxSnapshot = sandboxSnapshotLoader.loadUiSnapshot(
            supportsMultiProfileProvider = supportsMultiProfileFn,
            ignoreCustomProfileErrors = false,
        )

        return BoundSnapshot(
            liteApp = liteApp,
            iconFile = iconInfo?.file,
            iconVersion = iconInfo?.lastModifiedMs ?: 0L,
            globalDayNightMode = globalDayNight,
            sandboxLabels = sandboxSnapshot.labelsBySandbox,
            disabledSandboxes = sandboxSnapshot.disabledSandboxes,
            customProfiles = sandboxSnapshot.customProfiles,
            supportsMultiProfile = sandboxSnapshot.supportsMultiProfile,
            endpointsByRole = endpointsByRole,
            allTags = allTags,
            assignedTagNames = assignedTagNames,
            userAgentPresets = userAgentPresets,
            chromeMajor = resolveChromeMajorVersionSafe(),
            blockLists = blockerSnapshot.blockLists,
            blockedHostCount = blockerSnapshot.blockedHostCount,
            contentBlockerLastFetchedMs = blockerSnapshot.lastFetchedMs,
            hydrateError = hydrateError,
            installedFonts = installedFonts,
            selectedReaderFontPath = validFontFile?.path,
        )
    }

    private suspend fun resyncAfterPersistenceFailure(expectedGeneration: Long, resyncEnqueueSeq: Long) {
        if (isIncognitoProcess || writeSession.bindingGeneration != expectedGeneration) return
        val key = _state.value.liteAppKey
            ?.takeIf { it.isNotBlank() && it != DEFAULT_LITE_APP_KEY }
            ?: return
        val persistedApp = liteAppRepository.getByKey(key)
            ?.takeUnless { it.key == DEFAULT_LITE_APP_KEY }
            ?: return
        val endpointsByRole = liteAppRepository.getAllEndpoints(key).groupBy { it.role }
        val allTags = liteAppRepository.getAllTags()
        val assignedTagNames = liteAppRepository.getTagNamesForLiteApp(key).toSet()
        val blockLists = blockListRepository.getAllBlockLists()
        val blockedHostCount = runCancellableCatching { blockedHostCountFn() }
            .getOrDefault(_state.value.blockedHostCount)
        val storedFontPath = prefsRepository.getReaderFontFile()
        val validFontPath = FontDiskStore.resolveValidFontFileOrNull(filesDir, storedFontPath, ioDispatcher)?.path
        val customProfiles = sandboxPolicyRepository?.getCustomProfiles().orEmpty()
        val uaPreview = if (!userAgentCoordinator.isPreviewActive()) {
            userAgentCoordinator.resolveUserAgentPreviewSafe(
                chromeMajor = resolveChromeMajorVersionSafe(),
                userAgentSetting = persistedApp.settings.userAgent,
                desktopMode = persistedApp.settings.desktopMode,
            )
        } else {
            null
        }
        if (isIncognitoProcess || writeSession.bindingGeneration != expectedGeneration) return

        var settingsOrPermissionsChanged = false
        val (resolvedSandbox, resolvedSandboxId, resolvedCustomProfile) =
            identityIconAndSandboxCoordinator.resolveSandboxSelection(persistedApp.sandbox, customProfiles)
        val supersededByNewWrite = writeSession.commitResyncIfCurrent(expectedGeneration, resyncEnqueueSeq) {
            _state.update { current ->
                if (writeSession.bindingGeneration != expectedGeneration || current.liteAppKey != key) {
                    current
                } else {
                    writeSession.currentLiteApp = persistedApp
                    settingsOrPermissionsChanged = current.settings != persistedApp.settings ||
                        current.permissions != persistedApp.permissions
                    current.copy(
                        liteAppName = persistedApp.name,
                        startUrl = persistedApp.startUrl,
                        sandbox = resolvedSandbox,
                        sandboxId = resolvedSandboxId,
                        customSandboxProfile = resolvedCustomProfile,
                        customProfiles = customProfiles,
                        themeColorHex = persistedApp.themeColorHex,
                        settings = persistedApp.settings,
                        permissions = persistedApp.permissions,
                        userAgentPreview = uaPreview ?: current.userAgentPreview,
                        allTags = allTags,
                        assignedTagNames = assignedTagNames,
                        endpointsByRole = endpointsByRole,
                        blockLists = blockLists,
                        blockedHostCount = blockedHostCount,
                        selectedReaderFontPath = validFontPath,
                    )
                }
            }
        }
        if (supersededByNewWrite) return
        if (writeSession.bindingGeneration == expectedGeneration && settingsOrPermissionsChanged) {
            emitEffect(LiteAppSettingsEffect.NotifyBrowserChanged(reloadWebView = false))
        }
    }

    private fun resolveChromeMajorVersionSafe(): String =
        runCatching { chromeMajorVersionProvider() }
            .getOrNull()
            ?.trim()
            ?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
            ?: LiteAppSettingsUiState.DEFAULT_CHROME_MAJOR_VERSION

    private fun resetToLockedIncognitoState() {
        writeSession.incrementBindingGeneration()
        cancelTransientJobs(cancelBind = true, cancelDelete = false)
        writeSession.currentLiteApp = null
        writeSession.boundActivePageUrl = null
        _state.value = LiteAppSettingsUiState(
            isIncognito = true,
            isLoading = false,
            chromeMajorVersion = resolveChromeMajorVersionSafe(),
        )
    }

    private fun resetToUnboundState() {
        writeSession.incrementBindingGeneration()
        cancelTransientJobs(cancelBind = true, cancelDelete = false)
        writeSession.currentLiteApp = null
        writeSession.boundActivePageUrl = null
        _state.value = LiteAppSettingsUiState(
            isIncognito = isIncognitoProcess,
            isLoading = false,
            chromeMajorVersion = resolveChromeMajorVersionSafe(),
        )
    }

    private fun cancelTransientJobs(cancelBind: Boolean, cancelDelete: Boolean = false) {
        if (cancelBind) {
            bindJob?.cancel()
            bindJob = null
            hostRefreshJob?.cancel()
            hostRefreshJob = null
        }
        identityIconAndSandboxCoordinator.cancelAll(cancelDelete = cancelDelete)
        endpointCoordinator.cancelAll()
        contentBlockerCoordinator.cancelAll()
        appearanceFontsAndTagsCoordinator.cancelAll()
        userAgentCoordinator.cancelAll()
    }

    private fun emitEffect(effect: LiteAppSettingsEffect) {
        _effects.emitBuffered(viewModelScope, effect)
    }

    private data class BoundSnapshot(
        val liteApp: LiteApp,
        val iconFile: File?,
        val iconVersion: Long,
        val globalDayNightMode: DayNightMode,
        val sandboxLabels: Map<Sandbox, String>,
        val disabledSandboxes: Set<Sandbox> = emptySet(),
        val customProfiles: List<CustomSandboxProfile> = emptyList(),
        val supportsMultiProfile: Boolean = true,
        val endpointsByRole: Map<EndpointRole, List<Endpoint>>,
        val allTags: List<Tag>,
        val assignedTagNames: Set<String>,
        val userAgentPresets: List<UserAgentPreset>,
        val chromeMajor: String,
        val blockLists: List<BlockList>,
        val blockedHostCount: Long,
        val contentBlockerLastFetchedMs: Long,
        val hydrateError: String?,
        val installedFonts: List<InstalledFont>,
        val selectedReaderFontPath: String?,
    )

    companion object {
        const val MIN_TEXT_ZOOM: Int = 50
        const val MAX_TEXT_ZOOM: Int = 250
    }
}
