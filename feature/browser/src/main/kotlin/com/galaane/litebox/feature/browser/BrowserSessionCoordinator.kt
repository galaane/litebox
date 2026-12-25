package com.galaane.litebox.feature.browser

import com.galaane.litebox.core.database.LiteAppRepository
import com.galaane.litebox.core.database.UserAgentPresetRepository
import com.galaane.litebox.core.domain.SerializedWriteQueue
import com.galaane.litebox.core.domain.runCancellableCatching
import com.galaane.litebox.core.domain.userscripts.StoredUserScript
import com.galaane.litebox.core.domain.userscripts.UserScriptDiskStore
import com.galaane.litebox.core.model.BrowserDestination
import com.galaane.litebox.core.model.CoreWebViewSettings
import com.galaane.litebox.core.model.CustomSandboxProfile
import com.galaane.litebox.core.model.DEFAULT_LITE_APP_KEY
import com.galaane.litebox.core.model.DayNightMode
import com.galaane.litebox.core.model.EffectiveUserAgentSource
import com.galaane.litebox.core.model.Endpoint
import com.galaane.litebox.core.model.EndpointRole
import com.galaane.litebox.core.model.LiteApp
import com.galaane.litebox.core.model.PendingUrlAction
import com.galaane.litebox.core.model.PermissionCategory
import com.galaane.litebox.core.model.PermissionState
import com.galaane.litebox.core.model.Permissions
import com.galaane.litebox.core.model.Sandbox
import com.galaane.litebox.core.model.SandboxId
import com.galaane.litebox.core.model.SandboxPolicy
import com.galaane.litebox.core.model.ToolbarPosition
import com.galaane.litebox.core.model.UserAgentPreset
import com.galaane.litebox.core.model.UserAgentRuleMatcher
import com.galaane.litebox.core.prefs.PrefsRepository
import com.galaane.litebox.core.ui.icons.LiteAppIconStore
import com.galaane.litebox.feature.browser.navigation.BrowserRoute
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import uniffi.litebox_core.UserScriptRecord
import java.io.File

/**
 * Coordinates browser session initialization, host/persistence refreshes, serialized DB writes,
 * failure resync, route changes, window restarts, and Home Screen shortcut pinning.
 */
internal class BrowserSessionCoordinator(
    private val scope: CoroutineScope,
    private val liteAppRepository: LiteAppRepository,
    private val prefsRepository: PrefsRepository,
    private val userScriptDiskStore: UserScriptDiskStore,
    private val userAgentPresetRepository: UserAgentPresetRepository?,
    private val filesDir: File,
    private val isIncognitoProcess: Boolean,
    private val effectiveTldPlusOneFn: (String) -> String?,
    private val ioDispatcher: CoroutineDispatcher,
    private val state: MutableStateFlow<BrowserUiState>,
    private val emitEffect: (BrowserEffect) -> Unit,
    private val webSurfaceCoordinator: BrowserWebSurfaceCoordinator,
    private val sandboxCoordinator: BrowserSandboxContainmentCoordinator,
    private val userScriptCoordinator: BrowserUserScriptCoordinator,
    private val clearPendingHandlers: () -> Unit,
    private val cancelUserAgentPickerJob: () -> Unit,
) {
    private data class SessionSnapshot(
        val liteApp: LiteApp?,
        val pendingUrl: PendingUrlAction?,
        val settings: CoreWebViewSettings,
        val permissions: Permissions,
        val globalDayNightMode: DayNightMode,
        val toolbarPosition: ToolbarPosition,
        val gesturesEnabled: Boolean,
        val userscriptsVisible: Boolean,
        val bookmarks: List<Endpoint>,
        val searchEndpoint: Endpoint?,
        val iconFile: File?,
        val iconVersion: Long,
        val compatibleScripts: List<StoredUserScript>,
        val attachedScriptFiles: Set<String>,
        val effectiveSandbox: Sandbox,
        val effectiveSandboxId: SandboxId,
        val customSandboxProfile: CustomSandboxProfile?,
        val sandboxPolicy: SandboxPolicy,
        val customProfiles: List<CustomSandboxProfile>,
        val domainRuleCount: Int,
        val supportsMultiProfile: Boolean,
        val requiresIncognitoReroute: Boolean = false,
        val primaryHostEtldPlusOne: String?,
        val sandboxLabels: Map<Sandbox, String>,
        val disabledSandboxes: Set<Sandbox> = emptySet(),
        val userAgentPresets: List<UserAgentPreset> = emptyList(),
    )

    private val stateSyncMutex = Mutex()
    private var pendingFailureResync: Boolean = false
    private val persistenceQueue = SerializedWriteQueue(
        scope = scope,
        context = ioDispatcher,
        onOpFailure = {
            markPersistenceWriteFailure()
            if (state.value.canPersistSettings) {
                emitEffect(BrowserEffect.ShowToastMessageRes(BrowserToastKey.OPERATION_FAILED))
            }
        },
        pollIdleStepLocked = { enqueueSeq ->
            if (pendingFailureResync) {
                pendingFailureResync = false
                suspend { runCancellableCatching { resyncAfterPersistenceFailure(enqueueSeq) } }
            } else {
                null
            }
        },
        hasIdleWorkLocked = { pendingFailureResync },
        onClearLocked = { pendingFailureResync = false },
    )

    private var initializeStarted: Boolean = false
    private var hasSessionSettingsOverrideInIncognito: Boolean = false
    private var pendingWebReloadOnReturnToWeb: Boolean = false
    private var currentLiteApp: LiteApp? = null

    fun initialize(params: BrowserLaunchParams) {
        if (initializeStarted) return
        initializeStarted = true

        scope.launch {
            stateSyncMutex.withLock {
                if (state.value.isInitialized) return@withLock
                performInitialize(params)
            }
        }
    }

    fun onHostStart(needsWebRestore: Boolean = false) {
        scope.launch {
            stateSyncMutex.withLock {
                if (!state.value.isInitialized) return@withLock
                performHostRefresh(needsWebRestore = needsWebRestore)
            }
        }
    }

    fun onHostResumeWithoutStart() {
        scope.launch {
            stateSyncMutex.withLock {
                val current = state.value
                if (!current.isInitialized || current.liteAppKey.isNullOrBlank()) return@withLock
                val refreshed = refreshSessionFromPersistence(
                    consumePendingUrl = true,
                    evaluateForegroundLock = false,
                )
                val pending = refreshed.pendingUrl ?: return@withLock
                applyPendingOrLaunchNavigation(
                    pendingUrl = pending,
                    explicitUrl = null,
                    explicitDestination = BrowserDestination.WEB,
                )
            }
        }
    }

    fun onNewLaunchParams(params: BrowserLaunchParams) {
        scope.launch {
            stateSyncMutex.withLock {
                if (!state.value.isInitialized) {
                    performInitialize(params)
                    return@withLock
                }
                performNewLaunchParams(params)
            }
        }
    }

    fun onRouteChanged(route: BrowserRoute) {
        val previousRoute = state.value.currentRoute
        webSurfaceCoordinator.updateState {
            it.copy(
                currentRoute = route,
                isUrlBarEditing = if (route is BrowserRoute.Web) it.isUrlBarEditing else false,
            )
        }
        if (previousRoute.isSettingsRoute && route is BrowserRoute.Web && pendingWebReloadOnReturnToWeb) {
            pendingWebReloadOnReturnToWeb = false
            emitEffect(BrowserEffect.WebReload(WebViewTarget.MAIN))
        }
    }

    fun refreshFromPersistence(reloadWebView: Boolean = false) {
        scope.launch {
            stateSyncMutex.withLock {
                if (!state.value.isInitialized) return@withLock
                refreshSessionFromPersistence(consumePendingUrl = false)
                if (reloadWebView) {
                    val current = state.value
                    if (current.currentRoute.isSettingsRoute) {
                        pendingWebReloadOnReturnToWeb = true
                    } else {
                        emitEffect(BrowserEffect.WebReload(current.activeTarget))
                    }
                }
            }
        }
    }

    fun handleOpenLiteAppSettings() {
        val initial = state.value
        if (!initial.canPersistSettings || initial.currentRoute.isSettingsRoute) return
        emitEffect(BrowserEffect.CloseDrawers)
        scope.launch {
            stateSyncMutex.withLock {
                awaitPendingPersistenceWrites()
                val current = state.value
                if (!current.canPersistSettings || current.currentRoute.isSettingsRoute) {
                    return@withLock
                }
                webSurfaceCoordinator.updateState {
                    it.copy(
                        currentRoute = BrowserRoute.MainSettings,
                        isUrlBarEditing = false,
                    )
                }
                emitEffect(BrowserEffect.NavigateTo(BrowserRoute.MainSettings))
            }
        }
    }

    fun handleRestartWindow() {
        val current = state.value
        val activeUrl = BrowserLaunchParamsParser.normalizeNavigableOrBlankUrl(
            current.main.rendererCrash?.failingUrl.orEmpty(),
        ) ?: BrowserLaunchParamsParser.normalizeNavigableOrBlankUrl(current.main.url)
            ?: BrowserLaunchParamsParser.normalizeNavigableOrBlankUrl(current.startUrl.orEmpty())

        clearPendingHandlers()
        emitEffect(BrowserEffect.CloseDrawers)

        val key = current.liteAppKey
        if (current.hasSavedLiteApp && key != null && activeUrl != null) {
            scope.launch {
                withContext(ioDispatcher) {
                    liteAppRepository.putPendingUrl(
                        PendingUrlAction(
                            liteAppKey = key,
                            url = activeUrl,
                            navigateToSettings = false,
                        ),
                    )
                }
                emitEffect(BrowserEffect.RestartWindow(url = activeUrl))
            }
        } else {
            emitEffect(BrowserEffect.RestartWindow(url = activeUrl))
        }
    }

    fun handleAddToHomeScreen() {
        val current = state.value
        val app = currentLiteApp ?: return
        if (!current.canPersistSettings) return
        emitEffect(BrowserEffect.CloseDrawers)
        emitEffect(BrowserEffect.PinShortcut(app))
    }

    fun persistQuickSetting(
        reload: Boolean,
        transform: (CoreWebViewSettings) -> CoreWebViewSettings,
    ) {
        if (isIncognitoProcess) {
            hasSessionSettingsOverrideInIncognito = true
        }
        var jobToStart: Job? = null
        val nextState = persistenceQueue.withLock {
            val updated = state.updateAndGet { current ->
                val updatedSettings = transform(current.settings)
                val effectiveMode = resolveEffectiveDayNightMode(updatedSettings.dayNightMode, current.globalDayNightMode)
                current.copy(
                    settings = updatedSettings,
                    effectiveDayNightMode = effectiveMode,
                )
            }
            val key = updated.liteAppKey
            if (updated.canPersistSettings && key != null) {
                jobToStart = persistenceQueue.enqueueLocked {
                    runCancellableCatching {
                        val latest = state.value
                        if (latest.canPersistSettings && latest.liteAppKey == key) {
                            val persistedSettings = liteAppRepository.getSettings(key)
                            liteAppRepository.updateSettings(key, transform(persistedSettings))
                        }
                    }.onFailure {
                        handlePersistenceWriteFailure(key)
                    }
                }
            }
            updated
        }
        jobToStart?.start()
        emitEffect(
            BrowserEffect.ApplyWebSettings(
                settings = nextState.settings.copy(dayNightMode = nextState.effectiveDayNightMode),
                reload = reload,
            ),
        )
    }

    fun persistRememberedPermission(category: PermissionCategory, granted: Boolean) {
        val current = state.value
        val key = current.liteAppKey
        if (!current.canPersistSettings || key == null) return

        val newState = if (granted) PermissionState.GRANTED else PermissionState.DENIED
        val transformPermissions: (Permissions) -> Permissions = { permissions ->
            when (category) {
                PermissionCategory.LOCATION -> permissions.copy(location = newState)
                PermissionCategory.FILES -> permissions.copy(files = newState)
                PermissionCategory.AUDIO_VIDEO -> permissions.copy(cameraMic = newState)
            }
        }
        var jobToStart: Job? = null
        val nextState = persistenceQueue.withLock {
            val updated = state.updateAndGet { latest ->
                if (!latest.canPersistSettings || latest.liteAppKey != key) {
                    latest
                } else {
                    latest.copy(permissions = transformPermissions(latest.permissions))
                }
            }
            if (updated.canPersistSettings && updated.liteAppKey == key) {
                jobToStart = persistenceQueue.enqueueLocked {
                    runCancellableCatching {
                        val latest = state.value
                        if (latest.canPersistSettings && latest.liteAppKey == key) {
                            val persistedPermissions = liteAppRepository.getPermissions(key)
                            liteAppRepository.updatePermissions(key, transformPermissions(persistedPermissions))
                        }
                    }.onFailure {
                        handlePersistenceWriteFailure(key)
                    }
                }
            }
            updated
        }
        jobToStart?.start()
        if (nextState.canPersistSettings && nextState.liteAppKey == key) {
            emitEffect(BrowserEffect.UpdateWebPermissions(nextState.permissions))
        }
    }

    fun updateCurrentLiteAppSandbox(sandbox: String?) {
        currentLiteApp = currentLiteApp?.copy(sandbox = sandbox)
    }

    fun clearPendingWebReloadOnReturn() {
        pendingWebReloadOnReturnToWeb = false
    }

    fun enqueuePersistenceWrite(op: suspend () -> Unit) {
        persistenceQueue.enqueue(op)
    }

    fun markPersistenceWriteFailure() {
        persistenceQueue.withLock {
            pendingFailureResync = true
        }
    }

    fun handlePersistenceWriteFailure(expectedKey: String?) {
        markPersistenceWriteFailure()
        if (state.value.liteAppKey == expectedKey) {
            emitEffect(BrowserEffect.ShowToastMessageRes(BrowserToastKey.OPERATION_FAILED))
        }
    }

    suspend fun awaitPendingPersistenceWrites() {
        persistenceQueue.awaitIdle()
    }

    fun cancelPersistenceQueue() {
        persistenceQueue.cancelAndClear(cancelJob = false)
    }

    private suspend fun performInitialize(params: BrowserLaunchParams) {
        val previousState = state.value
        if (previousState.isInitialized && previousState.html5Fullscreen) {
            webSurfaceCoordinator.clearFullscreenTarget()
            emitEffect(BrowserEffect.ExitHtml5FullScreen)
        }
        if (previousState.isInitialized && previousState.popup != null) {
            emitEffect(BrowserEffect.ClosePopupWindow)
        }
        clearPendingHandlers()
        hasSessionSettingsOverrideInIncognito = false
        pendingWebReloadOnReturnToWeb = false
        userScriptCoordinator.cancelMatchJob()
        cancelUserAgentPickerJob()
        awaitPendingPersistenceWrites()

        val loaded = withContext(ioDispatcher) {
            loadSessionSnapshot(
                liteAppKey = params.liteAppKey,
                sandboxIdOverride = params.sandboxIdOverride,
                readSettingsAndPermissions = true,
            )
        }

        clearPendingHandlers()
        webSurfaceCoordinator.resetRuntimeForNewSession()
        hasSessionSettingsOverrideInIncognito = false
        pendingWebReloadOnReturnToWeb = false
        userScriptCoordinator.cancelMatchJob()
        cancelUserAgentPickerJob()
        currentLiteApp = loaded.liteApp

        val targetUrl = BrowserLaunchParamsParser.normalizeNavigableOrBlankUrl(loaded.pendingUrl?.url.orEmpty())
            ?: BrowserLaunchParamsParser.normalizeNavigableOrBlankUrl(params.initialUrl.orEmpty())
            ?: BrowserLaunchParamsParser.normalizeNavigableOrBlankUrl(loaded.liteApp?.startUrl.orEmpty())

        if (loaded.requiresIncognitoReroute) {
            state.value = BrowserUiState(
                isInitialized = true,
                hasSavedLiteApp = loaded.liteApp != null,
                isIncognito = isIncognitoProcess,
                canPersistSettings = false,
                liteAppKey = loaded.liteApp?.key,
                liteAppName = loaded.liteApp?.name.orEmpty(),
                startUrl = loaded.liteApp?.startUrl,
                themeColorHex = loaded.liteApp?.themeColorHex,
                sandbox = loaded.effectiveSandbox,
                primaryHostEtldPlusOne = loaded.primaryHostEtldPlusOne,
                settings = loaded.settings,
                permissions = loaded.permissions,
                globalDayNightMode = loaded.globalDayNightMode,
                effectiveDayNightMode = resolveEffectiveDayNightMode(
                    appMode = loaded.settings.dayNightMode,
                    globalMode = loaded.globalDayNightMode,
                ),
                toolbarPosition = loaded.toolbarPosition,
                gesturesEnabled = loaded.gesturesEnabled,
                sandboxLabels = loaded.sandboxLabels,
                disabledSandboxes = loaded.disabledSandboxes,
                userAgentPresets = loaded.userAgentPresets,
                sandboxId = loaded.effectiveSandboxId,
                customSandboxProfile = null,
                sandboxPolicy = loaded.sandboxPolicy,
                isSandboxLocked = false,
                customProfiles = loaded.customProfiles,
                domainRuleCount = loaded.domainRuleCount,
                supportsMultiProfile = loaded.supportsMultiProfile,
                launchedExplicitlyByKey = params.launchedExplicitlyByKey,
            )
            emitEffect(BrowserEffect.RerouteToIncognitoAndFinish(targetUrl))
            return
        }

        val canPersistSettings = loaded.liteApp != null && !isIncognitoProcess
        val openSettings = canPersistSettings && (
            params.destination == BrowserDestination.LITE_APP_SETTINGS ||
                loaded.pendingUrl?.navigateToSettings == true
            )
        val readerUrl = targetUrl?.takeIf {
            params.destination == BrowserDestination.READER && isHttpOrHttps(it)
        }

        val initialRoute: BrowserRoute = when {
            readerUrl != null -> BrowserRoute.Reader(readerUrl)
            openSettings -> BrowserRoute.MainSettings
            else -> BrowserRoute.Web
        }

        val effectiveMode = resolveEffectiveDayNightMode(
            appMode = loaded.settings.dayNightMode,
            globalMode = loaded.globalDayNightMode,
        )

        val initialMatches = if (!isIncognitoProcess && targetUrl != null) {
            userScriptCoordinator.computeMatchingScripts(
                compatibleScripts = loaded.compatibleScripts,
                attachedFiles = loaded.attachedScriptFiles,
                pageUrl = targetUrl,
            )
        } else {
            emptyList()
        }

        val initialMain = if (readerUrl == null && targetUrl != null) {
            WebSurfaceUiState(url = targetUrl, hasLoadedAnyPage = true)
        } else {
            WebSurfaceUiState()
        }

        state.value = BrowserUiState(
            isInitialized = true,
            hasSavedLiteApp = loaded.liteApp != null,
            isIncognito = isIncognitoProcess,
            canPersistSettings = canPersistSettings,
            liteAppKey = loaded.liteApp?.key,
            liteAppName = loaded.liteApp?.name.orEmpty(),
            startUrl = loaded.liteApp?.startUrl,
            themeColorHex = loaded.liteApp?.themeColorHex,
            sandbox = loaded.effectiveSandbox,
            primaryHostEtldPlusOne = loaded.primaryHostEtldPlusOne,
            settings = loaded.settings,
            permissions = loaded.permissions,
            globalDayNightMode = loaded.globalDayNightMode,
            effectiveDayNightMode = effectiveMode,
            toolbarPosition = loaded.toolbarPosition,
            gesturesEnabled = loaded.gesturesEnabled,
            main = initialMain,
            popup = null,
            bookmarks = loaded.bookmarks,
            searchEndpoint = loaded.searchEndpoint,
            userscriptsVisible = loaded.userscriptsVisible,
            compatibleScripts = loaded.compatibleScripts,
            attachedScriptFiles = loaded.attachedScriptFiles,
            matchingPageScripts = initialMatches,
            iconFile = loaded.iconFile,
            iconVersion = loaded.iconVersion,
            currentRoute = initialRoute,
            sandboxLabels = loaded.sandboxLabels,
            disabledSandboxes = loaded.disabledSandboxes,
            isCurrentUrlReaderEligible = initialMain.url.let {
                isHttpOrHttps(it) && webSurfaceCoordinator.isReaderEligibleUrl(it)
            },
            userAgentPresets = loaded.userAgentPresets,
            activeEffectiveUserAgentSource = EffectiveUserAgentSource.BaseProfile,
            sandboxId = loaded.effectiveSandboxId,
            customSandboxProfile = loaded.customSandboxProfile,
            sandboxPolicy = loaded.sandboxPolicy,
            isSandboxLocked = loaded.sandboxPolicy.requireAuth,
            customProfiles = loaded.customProfiles,
            domainRuleCount = loaded.domainRuleCount,
            supportsMultiProfile = loaded.supportsMultiProfile,
            launchedExplicitlyByKey = params.launchedExplicitlyByKey,
        )

        if (params.multiProfileFallbackNotice) {
            emitEffect(BrowserEffect.ShowToastMessageRes(BrowserToastKey.MULTI_PROFILE_UNSUPPORTED_INCOGNITO))
        }

        emitEffect(BrowserEffect.ApplyWebSettings(loaded.settings.copy(dayNightMode = effectiveMode), reload = false))
        emitEffect(BrowserEffect.UpdateWebPermissions(loaded.permissions))
        if (!isIncognitoProcess) {
            val records = if (loaded.liteApp != null) {
                userScriptCoordinator.attachedRecords(loaded.compatibleScripts, loaded.attachedScriptFiles)
            } else {
                emptyList()
            }
            emitEffect(BrowserEffect.UpdateWebUserScripts(records))
        }
        if (previousState.isInitialized && previousState.currentRoute !is BrowserRoute.Web) {
            emitEffect(BrowserEffect.PopToWebRoute)
        }

        if (readerUrl != null) {
            // Cold launch into Reader must NOT eagerly load ads/JS in mainCoreWebView.
            emitEffect(BrowserEffect.NavigateTo(BrowserRoute.Reader(readerUrl)))
        } else {
            if (targetUrl != null) {
                emitEffect(BrowserEffect.LoadWebUrl(WebViewTarget.MAIN, targetUrl))
            }
            if (openSettings) {
                emitEffect(BrowserEffect.NavigateTo(BrowserRoute.MainSettings))
            }
        }
    }

    private suspend fun performHostRefresh(needsWebRestore: Boolean = false) {
        val refreshed = refreshSessionFromPersistence(consumePendingUrl = true)
        if (needsWebRestore && state.value.popup != null) {
            webSurfaceCoordinator.closePopupInternal()
        }
        applyPendingOrLaunchNavigation(
            pendingUrl = refreshed.pendingUrl,
            explicitUrl = null,
            explicitDestination = BrowserDestination.WEB,
        )
        if (needsWebRestore && refreshed.pendingUrl == null) {
            val current = state.value
            val restoreUrl = BrowserLaunchParamsParser.normalizeNavigableOrBlankUrl(
                current.main.url.ifBlank { current.startUrl.orEmpty() },
            )
            if (restoreUrl != null) {
                emitEffect(BrowserEffect.LoadWebUrl(WebViewTarget.MAIN, restoreUrl))
            }
        }
    }

    private suspend fun refreshSessionFromPersistence(
        consumePendingUrl: Boolean,
        evaluateForegroundLock: Boolean = true,
    ): SessionSnapshot {
        awaitPendingPersistenceWrites()
        val current = state.value
        val key = current.liteAppKey
        val shouldRefreshSettingsFromDb = !isIncognitoProcess || !hasSessionSettingsOverrideInIncognito
        val refreshed = withContext(ioDispatcher) {
            loadSessionSnapshot(
                liteAppKey = key,
                sandboxIdOverride = state.value.sandboxId.takeIf { current.liteAppKey == null },
                readSettingsAndPermissions = shouldRefreshSettingsFromDb,
                consumePendingUrl = consumePendingUrl,
            )
        }

        currentLiteApp = refreshed.liteApp
        val resolvedSettings = if (shouldRefreshSettingsFromDb) refreshed.settings else current.settings
        val resolvedPermissions = if (shouldRefreshSettingsFromDb) refreshed.permissions else current.permissions
        val effectiveMode = resolveEffectiveDayNightMode(resolvedSettings.dayNightMode, refreshed.globalDayNightMode)
        val activeUrl = current.displayedUrl
        val refreshedMatches = if (!isIncognitoProcess && activeUrl.isNotBlank()) {
            userScriptCoordinator.computeMatchingScripts(
                compatibleScripts = refreshed.compatibleScripts,
                attachedFiles = refreshed.attachedScriptFiles,
                pageUrl = activeUrl,
            )
        } else {
            emptyList()
        }

        val nextLocked = sandboxCoordinator.resolveNextSandboxLocked(
            currentState = current,
            refreshedEffectiveSandboxId = refreshed.effectiveSandboxId,
            refreshedPolicy = refreshed.sandboxPolicy,
            consumePendingUrl = consumePendingUrl,
            evaluateForegroundLock = evaluateForegroundLock,
        )

        state.update { latest ->
            latest.copy(
                hasSavedLiteApp = refreshed.liteApp != null,
                canPersistSettings = refreshed.liteApp != null && !isIncognitoProcess,
                liteAppName = refreshed.liteApp?.name ?: latest.liteAppName,
                startUrl = refreshed.liteApp?.startUrl ?: latest.startUrl,
                themeColorHex = refreshed.liteApp?.themeColorHex,
                sandbox = refreshed.effectiveSandbox,
                primaryHostEtldPlusOne = refreshed.primaryHostEtldPlusOne ?: latest.primaryHostEtldPlusOne,
                settings = resolvedSettings,
                permissions = resolvedPermissions,
                globalDayNightMode = refreshed.globalDayNightMode,
                effectiveDayNightMode = effectiveMode,
                toolbarPosition = refreshed.toolbarPosition,
                gesturesEnabled = refreshed.gesturesEnabled,
                bookmarks = refreshed.bookmarks,
                searchEndpoint = refreshed.searchEndpoint,
                userscriptsVisible = refreshed.userscriptsVisible,
                compatibleScripts = refreshed.compatibleScripts,
                attachedScriptFiles = refreshed.attachedScriptFiles,
                matchingPageScripts = refreshedMatches,
                iconFile = refreshed.iconFile,
                iconVersion = refreshed.iconVersion,
                sandboxLabels = refreshed.sandboxLabels,
                disabledSandboxes = refreshed.disabledSandboxes,
                userAgentPresets = refreshed.userAgentPresets,
                sandboxId = refreshed.effectiveSandboxId,
                customSandboxProfile = refreshed.customSandboxProfile,
                sandboxPolicy = refreshed.sandboxPolicy,
                isSandboxLocked = nextLocked,
                isUrlBarEditing = if (nextLocked || resolvedSettings.frameless) false else latest.isUrlBarEditing,
                customProfiles = refreshed.customProfiles,
                domainRuleCount = refreshed.domainRuleCount,
                supportsMultiProfile = refreshed.supportsMultiProfile,
            )
        }

        emitEffect(BrowserEffect.ApplyWebSettings(resolvedSettings.copy(dayNightMode = effectiveMode), reload = false))
        emitEffect(BrowserEffect.UpdateWebPermissions(resolvedPermissions))
        if (!isIncognitoProcess && refreshed.liteApp != null) {
            emitEffect(
                BrowserEffect.UpdateWebUserScripts(
                    userScriptCoordinator.attachedRecords(refreshed.compatibleScripts, refreshed.attachedScriptFiles),
                ),
            )
        }
        return refreshed
    }

    private suspend fun performNewLaunchParams(params: BrowserLaunchParams) {
        val activeKey = state.value.liteAppKey
        if (params.liteAppKey != null && params.liteAppKey != activeKey) {
            performInitialize(params)
            return
        }
        val pendingUrl = if (activeKey != null) {
            withContext(ioDispatcher) { liteAppRepository.consumePendingUrl(activeKey) }
        } else {
            null
        }
        applyPendingOrLaunchNavigation(
            pendingUrl = pendingUrl,
            explicitUrl = params.initialUrl,
            explicitDestination = params.destination,
        )
    }

    private fun applyPendingOrLaunchNavigation(
        pendingUrl: PendingUrlAction?,
        explicitUrl: String?,
        explicitDestination: BrowserDestination,
    ) {
        val current = state.value
        val targetUrl = BrowserLaunchParamsParser.normalizeNavigableOrBlankUrl(pendingUrl?.url.orEmpty())
            ?: BrowserLaunchParamsParser.normalizeNavigableOrBlankUrl(explicitUrl.orEmpty())
        val openSettings = current.canPersistSettings && (
            explicitDestination == BrowserDestination.LITE_APP_SETTINGS ||
                pendingUrl?.navigateToSettings == true
            )
        val readerUrl = targetUrl?.takeIf {
            explicitDestination == BrowserDestination.READER && isHttpOrHttps(it)
        }

        if (readerUrl != null) {
            webSurfaceCoordinator.updateState {
                it.copy(currentRoute = BrowserRoute.Reader(readerUrl), isUrlBarEditing = false)
            }
            emitEffect(BrowserEffect.NavigateTo(BrowserRoute.Reader(readerUrl)))
            return
        }

        if (targetUrl != null) {
            if (current.popupVisible) {
                webSurfaceCoordinator.closePopupInternal()
            }
            if (current.currentRoute !is BrowserRoute.Web) {
                webSurfaceCoordinator.updateState {
                    it.copy(currentRoute = BrowserRoute.Web, isUrlBarEditing = false)
                }
                emitEffect(BrowserEffect.PopToWebRoute)
            } else {
                webSurfaceCoordinator.closeUrlBarEdit()
            }
            webSurfaceCoordinator.loadMainUrl(targetUrl)
        }

        if (openSettings) {
            webSurfaceCoordinator.updateState {
                it.copy(currentRoute = BrowserRoute.MainSettings, isUrlBarEditing = false)
            }
            emitEffect(BrowserEffect.NavigateTo(BrowserRoute.MainSettings))
        }
    }

    private suspend fun loadSessionSnapshot(
        liteAppKey: String?,
        sandboxIdOverride: SandboxId? = null,
        readSettingsAndPermissions: Boolean,
        consumePendingUrl: Boolean = true,
    ): SessionSnapshot {
        val globalDayNight = prefsRepository.getDarkMode()
        val toolbarPosition = prefsRepository.getToolbarPosition()
        val gesturesEnabled = prefsRepository.isGesturesEnabled()
        val userscriptsVisible = prefsRepository.isUserscriptsVisible()

        val liteApp = liteAppKey
            ?.takeIf { it.isNotBlank() && it != DEFAULT_LITE_APP_KEY }
            ?.let { liteAppRepository.getByKey(it) }
            ?.takeUnless { it.key == DEFAULT_LITE_APP_KEY }

        val pendingUrl = if (consumePendingUrl) {
            liteApp?.let { liteAppRepository.consumePendingUrl(it.key) }
        } else {
            null
        }

        val defaultSettings = if (readSettingsAndPermissions && liteApp == null) {
            liteAppRepository.getSettings(DEFAULT_LITE_APP_KEY)
        } else {
            CoreWebViewSettings()
        }
        val defaultPermissions = if (readSettingsAndPermissions && liteApp == null) {
            liteAppRepository.getPermissions(DEFAULT_LITE_APP_KEY)
        } else {
            Permissions()
        }

        val settings = if (readSettingsAndPermissions) {
            liteApp?.settings ?: defaultSettings
        } else {
            state.value.settings
        }
        val permissions = if (readSettingsAndPermissions) {
            liteApp?.permissions ?: defaultPermissions
        } else {
            state.value.permissions
        }

        val bookmarks = if (liteApp != null) {
            liteAppRepository.getEndpoints(liteApp.key, EndpointRole.BOOKMARK).filter { it.enabled }
        } else {
            emptyList()
        }
        val searchEndpoint = if (liteApp != null) {
            liteAppRepository.getEndpoints(liteApp.key, EndpointRole.SEARCH).firstOrNull { it.enabled }
        } else {
            null
        }
        val iconInfo = liteApp?.let { LiteAppIconStore.existingIconInfoOrNull(filesDir, it.key, ioDispatcher) }
        val iconFile = iconInfo?.file
        val iconVersion = iconInfo?.lastModifiedMs ?: 0L

        val compatibleScripts = if (!isIncognitoProcess) {
            userScriptDiskStore.listScripts().filter { it.record.isCompatible }
        } else {
            emptyList()
        }
        val attachedFiles = if (!isIncognitoProcess && liteApp != null) {
            liteAppRepository.getUserScriptsForLiteApp(liteApp.key).mapTo(linkedSetOf()) { it.fileName }
        } else {
            emptySet()
        }

        val sandboxState = sandboxCoordinator.loadSandboxState(
            liteApp = liteApp,
            sandboxIdOverride = sandboxIdOverride,
        )

        val primaryHostEtldPlusOne = liteApp?.startUrl
            ?.let(UserAgentRuleMatcher::extractNormalizedHttpHost)
            ?.let { host -> effectiveTldPlusOneFn(host) ?: host }
        val userAgentPresets = userAgentPresetRepository?.getAllPresets().orEmpty()

        return SessionSnapshot(
            liteApp = liteApp,
            pendingUrl = pendingUrl,
            settings = settings,
            permissions = permissions,
            globalDayNightMode = globalDayNight,
            toolbarPosition = toolbarPosition,
            gesturesEnabled = gesturesEnabled,
            userscriptsVisible = userscriptsVisible,
            bookmarks = bookmarks,
            searchEndpoint = searchEndpoint,
            iconFile = iconFile,
            iconVersion = iconVersion,
            compatibleScripts = compatibleScripts,
            attachedScriptFiles = attachedFiles,
            effectiveSandbox = sandboxState.effectiveSandbox,
            effectiveSandboxId = sandboxState.effectiveSandboxId,
            customSandboxProfile = sandboxState.customSandboxProfile,
            sandboxPolicy = sandboxState.sandboxPolicy,
            customProfiles = sandboxState.sandboxSnapshot.customProfiles,
            domainRuleCount = sandboxState.domainRuleCount,
            supportsMultiProfile = sandboxState.sandboxSnapshot.supportsMultiProfile,
            requiresIncognitoReroute = sandboxState.requiresIncognitoReroute,
            primaryHostEtldPlusOne = primaryHostEtldPlusOne,
            sandboxLabels = sandboxState.sandboxSnapshot.labelsBySandbox,
            disabledSandboxes = sandboxState.sandboxSnapshot.disabledSandboxes,
            userAgentPresets = userAgentPresets,
        )
    }

    // Method name preserved verbatim for PausingResyncDispatcher stack-trace coordination in BrowserViewModelTest.
    private suspend fun resyncAfterPersistenceFailure(resyncEnqueueSeq: Long) {
        val snapshot = state.value
        val key = snapshot.liteAppKey
        if (isIncognitoProcess || snapshot.isIncognito || !snapshot.canPersistSettings || key.isNullOrBlank()) {
            return
        }
        val persistedApp = liteAppRepository.getByKey(key)
            ?.takeUnless { it.key == DEFAULT_LITE_APP_KEY }
            ?: return
        val persistedBookmarks = liteAppRepository.getEndpoints(key, EndpointRole.BOOKMARK).filter { it.enabled }
        val persistedScripts = liteAppRepository.getUserScriptsForLiteApp(key).mapTo(linkedSetOf()) { it.fileName }
        val recomputedMatches = if (persistedScripts != snapshot.attachedScriptFiles && snapshot.displayedUrl.isNotBlank()) {
            userScriptCoordinator.computeMatchingScripts(
                compatibleScripts = snapshot.compatibleScripts,
                attachedFiles = persistedScripts,
                pageUrl = snapshot.displayedUrl,
            )
        } else {
            null
        }

        var effectiveSettingsForWeb: CoreWebViewSettings? = null
        var persistedPermissionsForWeb: Permissions? = null
        var attachedRecordsForWeb: List<UserScriptRecord>? = null

        val supersededByNewWrite = persistenceQueue.withLock {
            if (persistenceQueue.hasQueuedLocked() || persistenceQueue.enqueueSequenceLocked() != resyncEnqueueSeq) {
                pendingFailureResync = true
                true
            } else {
                state.update { latest ->
                    if (isIncognitoProcess || latest.isIncognito || !latest.canPersistSettings || latest.liteAppKey != key) {
                        latest
                    } else {
                        currentLiteApp = persistedApp
                        val nextEffectiveMode = resolveEffectiveDayNightMode(
                            persistedApp.settings.dayNightMode,
                            latest.globalDayNightMode,
                        )
                        val settingsChanged = latest.settings != persistedApp.settings ||
                            latest.effectiveDayNightMode != nextEffectiveMode
                        val permissionsChanged = latest.permissions != persistedApp.permissions
                        val scriptsChanged = latest.attachedScriptFiles != persistedScripts
                        if (settingsChanged) {
                            effectiveSettingsForWeb = persistedApp.settings.copy(dayNightMode = nextEffectiveMode)
                        }
                        if (permissionsChanged) {
                            persistedPermissionsForWeb = persistedApp.permissions
                        }
                        if (scriptsChanged) {
                            attachedRecordsForWeb = userScriptCoordinator.attachedRecords(
                                latest.compatibleScripts,
                                persistedScripts,
                            )
                        }
                        latest.copy(
                            settings = persistedApp.settings,
                            effectiveDayNightMode = nextEffectiveMode,
                            permissions = persistedApp.permissions,
                            bookmarks = persistedBookmarks,
                            attachedScriptFiles = persistedScripts,
                            matchingPageScripts = if (scriptsChanged && recomputedMatches != null) {
                                recomputedMatches
                            } else {
                                latest.matchingPageScripts
                            },
                        )
                    }
                }
                false
            }
        }
        if (supersededByNewWrite) return
        effectiveSettingsForWeb?.let { emitEffect(BrowserEffect.ApplyWebSettings(it, reload = false)) }
        persistedPermissionsForWeb?.let { emitEffect(BrowserEffect.UpdateWebPermissions(it)) }
        attachedRecordsForWeb?.let { emitEffect(BrowserEffect.UpdateWebUserScripts(it)) }
    }

    private fun resolveEffectiveDayNightMode(
        appMode: DayNightMode,
        globalMode: DayNightMode,
    ): DayNightMode = if (appMode != DayNightMode.SYSTEM) appMode else globalMode

    private fun isHttpOrHttps(url: String): Boolean =
        url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)
}
