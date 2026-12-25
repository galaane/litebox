package com.galaane.litebox.feature.browser

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.galaane.litebox.core.database.LiteAppRepository
import com.galaane.litebox.core.database.SandboxPolicyRepository
import com.galaane.litebox.core.database.UserAgentPresetRepository
import com.galaane.litebox.core.domain.emitBuffered
import com.galaane.litebox.core.domain.runCancellableCatching
import com.galaane.litebox.core.domain.userscripts.UserScriptDiskStore
import com.galaane.litebox.core.model.DayNightMode
import com.galaane.litebox.core.model.EffectiveUserAgentSource
import com.galaane.litebox.core.model.Endpoint
import com.galaane.litebox.core.model.EndpointRole
import com.galaane.litebox.core.model.PermissionCategory
import com.galaane.litebox.core.model.Sandbox
import com.galaane.litebox.core.model.SandboxAuthTimeout
import com.galaane.litebox.core.model.SandboxId
import com.galaane.litebox.core.model.ShareTemplateFormatter
import com.galaane.litebox.core.model.UserAgentCategoryFilter
import com.galaane.litebox.core.network.HttpFetcher
import com.galaane.litebox.core.prefs.PrefsRepository
import com.galaane.litebox.core.rustbridge.RustCoreBridge
import com.galaane.litebox.core.webview.DownloadCompletionEvent
import com.galaane.litebox.core.webview.DownloadRequest
import com.galaane.litebox.core.webview.ExternalIntentSanitizer
import com.galaane.litebox.core.webview.HttpAuthChallenge
import com.galaane.litebox.core.webview.PageBlockReason
import com.galaane.litebox.core.webview.SslCertificateInfo
import com.galaane.litebox.core.webview.SslErrorAction
import com.galaane.litebox.core.webview.WebHitTestTarget
import com.galaane.litebox.core.webview.WebNavigationError
import com.galaane.litebox.core.webview.WebViewPageMetadataEvent
import com.galaane.litebox.feature.browser.navigation.BrowserRoute
import kotlinx.coroutines.CancellationException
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
import uniffi.litebox_core.ExtractedArticle
import uniffi.litebox_core.UserScriptMatchDescriptor
import uniffi.litebox_core.UserScriptRunAt
import java.io.File
import kotlin.coroutines.coroutineContext

/**
 * Coordinates the 22-process browser runtime across saved Lite-Apps, saved Lite-Apps running in `:incognito`,
 * and transient Incognito sessions with strict fail-closed modal cleanup and main/popup state isolation.
 */
class BrowserViewModel(
    private val liteAppRepository: LiteAppRepository,
    private val prefsRepository: PrefsRepository,
    private val userScriptDiskStore: UserScriptDiskStore,
    private val httpFetcher: HttpFetcher,
    private val filesDir: File,
    private val isIncognitoProcess: Boolean,
    private val processSandbox: Sandbox = if (isIncognitoProcess) Sandbox.INCOGNITO else Sandbox.DEFAULT,
    private val effectiveTldPlusOneFn: (String) -> String? = { host ->
        RustCoreBridge.currentBlockerOrNull()?.effectiveTldPlusOne(host)
    },
    private val selectMatchingScriptIndicesFn: (
        scripts: List<UserScriptMatchDescriptor>,
        pageUrl: String,
        runAt: UserScriptRunAt?,
    ) -> List<Int> = RustCoreBridge::selectMatchingScriptIndices,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val elapsedClock: () -> Long = { System.nanoTime() / 1_000_000L },
    private val userAgentPresetRepository: UserAgentPresetRepository? = null,
    private val seedBundledUserAgentsIfEmptyFn: suspend () -> Unit = {},
    private val sandboxPolicyRepository: SandboxPolicyRepository? = null,
    private val supportsMultiProfileFn: () -> Boolean = { true },
    private val evaluateForegroundUnlockFn: (SandboxId, Boolean, SandboxAuthTimeout) -> Boolean = { _, requireAuth, _ -> !requireAuth },
) : ViewModel() {
    private val _state = MutableStateFlow(
        BrowserUiState(
            isIncognito = isIncognitoProcess,
            sandbox = processSandbox,
        ),
    )
    val state: StateFlow<BrowserUiState> = _state.asStateFlow()

    private val _effects = Channel<BrowserEffect>(Channel.BUFFERED)
    val effects: Flow<BrowserEffect> = _effects.receiveAsFlow()

    private var exitConfirmShownAtMs: Long? = null
    private var userAgentPickerLoadJob: Job? = null

    private val webSurfaceCoordinator: BrowserWebSurfaceCoordinator = BrowserWebSurfaceCoordinator(
        defaultDispatcher = defaultDispatcher,
        ioDispatcher = ioDispatcher,
        state = _state,
        emitEffect = ::emitEffect,
        showInteractiveDialog = { dialog -> promptCoordinator.showDialog(dialog) },
        cancelPendingForTarget = { target -> promptCoordinator.cancelPendingForTarget(target) },
        recomputeMatchingPageScripts = { pageUrl -> userScriptCoordinator.recomputeMatchingPageScripts(pageUrl) },
        onMainUrlLoadStarted = { sessionCoordinator.clearPendingWebReloadOnReturn() },
    )

    private val promptCoordinator: PendingSecurityPromptCoordinator = PendingSecurityPromptCoordinator(
        isIncognitoProcess = isIncognitoProcess,
        state = _state,
        updateState = webSurfaceCoordinator::updateState,
        emitEffect = ::emitEffect,
        onBeforeDialogChange = { replacingWith ->
            cancelUserAgentPickerJob()
            if (replacingWith != null) {
                webSurfaceCoordinator.closeUrlBarEdit()
            }
            val shouldResetExitTimer = if (replacingWith == null) {
                _state.value.activeDialog is BrowserDialogState.ExitConfirm
            } else {
                replacingWith !is BrowserDialogState.ExitConfirm
            }
            if (shouldResetExitTimer) {
                exitConfirmShownAtMs = null
            }
        },
        persistRememberedPermission = { category, granted ->
            sessionCoordinator.persistRememberedPermission(category, granted)
        },
    )

    private val sandboxCoordinator: BrowserSandboxContainmentCoordinator = BrowserSandboxContainmentCoordinator(
        scope = viewModelScope,
        liteAppRepository = liteAppRepository,
        sandboxPolicyRepository = sandboxPolicyRepository,
        isIncognitoProcess = isIncognitoProcess,
        processSandbox = processSandbox,
        effectiveTldPlusOneFn = effectiveTldPlusOneFn,
        supportsMultiProfileFn = supportsMultiProfileFn,
        evaluateForegroundUnlockFn = evaluateForegroundUnlockFn,
        ioDispatcher = ioDispatcher,
        state = _state,
        emitEffect = ::emitEffect,
        showDialog = promptCoordinator::showDialog,
        dismissActiveDialog = promptCoordinator::dismissActiveDialog,
        awaitPendingPersistenceWrites = { sessionCoordinator.awaitPendingPersistenceWrites() },
        onLiteAppSandboxUpdated = { sandbox -> sessionCoordinator.updateCurrentLiteAppSandbox(sandbox) },
    )

    private val userScriptCoordinator: BrowserUserScriptCoordinator = BrowserUserScriptCoordinator(
        scope = viewModelScope,
        liteAppRepository = liteAppRepository,
        userScriptDiskStore = userScriptDiskStore,
        httpFetcher = httpFetcher,
        isIncognitoProcess = isIncognitoProcess,
        selectMatchingScriptIndicesFn = selectMatchingScriptIndicesFn,
        defaultDispatcher = defaultDispatcher,
        state = _state,
        updateState = webSurfaceCoordinator::updateState,
        emitEffect = ::emitEffect,
        showDialog = promptCoordinator::showDialog,
        dismissActiveDialog = promptCoordinator::dismissActiveDialog,
        enqueuePersistenceWrite = { op -> sessionCoordinator.enqueuePersistenceWrite(op) },
        markPersistenceWriteFailure = { sessionCoordinator.markPersistenceWriteFailure() },
        handlePersistenceWriteFailure = { expectedKey -> sessionCoordinator.handlePersistenceWriteFailure(expectedKey) },
    )

    private val sessionCoordinator: BrowserSessionCoordinator = BrowserSessionCoordinator(
        scope = viewModelScope,
        liteAppRepository = liteAppRepository,
        prefsRepository = prefsRepository,
        userScriptDiskStore = userScriptDiskStore,
        userAgentPresetRepository = userAgentPresetRepository,
        filesDir = filesDir,
        isIncognitoProcess = isIncognitoProcess,
        effectiveTldPlusOneFn = effectiveTldPlusOneFn,
        ioDispatcher = ioDispatcher,
        state = _state,
        emitEffect = ::emitEffect,
        webSurfaceCoordinator = webSurfaceCoordinator,
        sandboxCoordinator = sandboxCoordinator,
        userScriptCoordinator = userScriptCoordinator,
        clearPendingHandlers = ::clearPendingHandlers,
        cancelUserAgentPickerJob = ::cancelUserAgentPickerJob,
    )

    /** Loads initial preferences, Lite-App metadata, `PendingUrl` (once), and initial route or URL load. */
    fun initialize(params: BrowserLaunchParams) {
        sessionCoordinator.initialize(params)
    }

    /** Refreshes global preferences, cross-process Lite-App edits, endpoints, scripts, and `PendingUrl` on `onStart()`. */
    fun onHostStart(needsWebRestore: Boolean = false) {
        sessionCoordinator.onHostStart(needsWebRestore = needsWebRestore)
    }

    /** Consumes any queued `PendingUrl` when `onResume()` runs without `onStart()` without re-evaluating sandbox lock state. */
    fun onHostResumeWithoutStart() {
        sessionCoordinator.onHostResumeWithoutStart()
    }

    /** Consumes newly delivered Intent parameters (`onNewIntent`) for an already running browser window. */
    fun onNewLaunchParams(params: BrowserLaunchParams) {
        sessionCoordinator.onNewLaunchParams(params)
    }

    /** Updates the tracked active `NavHost` route and flushes any coalesced post-settings WebView reload. */
    fun onRouteChanged(route: BrowserRoute) {
        sessionCoordinator.onRouteChanged(route)
    }

    /**
     * Re-reads persisted Lite-App metadata, settings, permissions, endpoints, and icon version
     * without consuming any queued `PendingUrl`, coalescing [reloadWebView] into a single reload
     * when returning from Settings to `BrowserRoute.Web`.
     */
    fun refreshFromPersistence(reloadWebView: Boolean = false) {
        sessionCoordinator.refreshFromPersistence(reloadWebView = reloadWebView)
    }

    /** Evaluates 9-tier Back priority and dispatches the winning action; returns `true` when handled. */
    fun handleBackPressed(isDrawerOpen: Boolean): Boolean {
        val current = _state.value
        val now = elapsedClock()
        val elapsedSinceFirstBack = exitConfirmShownAtMs?.let { now - it }

        val action = BrowserBackEvaluator.evaluate(
            activeDialog = current.activeDialog,
            isDrawerOpen = isDrawerOpen,
            html5Fullscreen = current.html5Fullscreen,
            urlBarEditing = current.isUrlBarEditing,
            findInPageVisible = current.findInPageVisible,
            isOnWebRoute = current.currentRoute is BrowserRoute.Web,
            isReaderRoute = current.currentRoute is BrowserRoute.Reader,
            hasMainWebLoaded = current.main.hasLoadedAnyPage,
            popupVisible = current.popupVisible,
            popupCanGoBack = current.popup?.canGoBack == true,
            mainCanGoBack = current.main.canGoBack,
            elapsedSinceFirstBackMs = elapsedSinceFirstBack,
        )

        when (action) {
            BrowserBackAction.DismissDialog -> promptCoordinator.dismissActiveDialog()
            BrowserBackAction.CloseDrawers -> emitEffect(BrowserEffect.CloseDrawers)
            BrowserBackAction.ExitHtml5FullScreen -> webSurfaceCoordinator.exitHtml5FullScreenFromBack()
            BrowserBackAction.CloseUrlBarEdit -> webSurfaceCoordinator.closeUrlBarEdit()
            BrowserBackAction.CloseFindInPage -> webSurfaceCoordinator.closeFindInPage()
            BrowserBackAction.PopNavBackStack -> emitEffect(BrowserEffect.PopNavBackStack)
            BrowserBackAction.GoBackPopup -> emitEffect(BrowserEffect.WebGoBack(WebViewTarget.POPUP))
            BrowserBackAction.ClosePopupWindow -> webSurfaceCoordinator.closePopupInternal()
            BrowserBackAction.GoBackMain -> emitEffect(BrowserEffect.WebGoBack(WebViewTarget.MAIN))
            BrowserBackAction.ShowExitConfirmDialog -> {
                exitConfirmShownAtMs = now
                val label = current.liteAppName.ifBlank { current.displayedTitle }
                promptCoordinator.showDialog(BrowserDialogState.ExitConfirm(liteAppName = label))
            }
            BrowserBackAction.ExitTask -> finishTaskFromExitConfirm()
        }
        return true
    }

    /** Handles UI events from toolbar, drawers, Find-in-Page, error overlays, and modal dialogs. */
    fun onEvent(event: BrowserEvent) {
        when (event) {
            BrowserEvent.GoBack -> webSurfaceCoordinator.handleToolbarGoBack()
            BrowserEvent.GoForward -> emitEffect(BrowserEffect.WebGoForward(_state.value.activeTarget))
            BrowserEvent.Reload -> emitEffect(BrowserEffect.WebReload(_state.value.activeTarget))
            BrowserEvent.StopLoading -> emitEffect(BrowserEffect.WebStopLoading(_state.value.activeTarget))
            BrowserEvent.ClosePopup -> webSurfaceCoordinator.closePopupInternal()
            BrowserEvent.RetryFailedNavigation -> webSurfaceCoordinator.handleRetryFailedNavigation()
            BrowserEvent.ReloadCrashedRenderer -> webSurfaceCoordinator.handleReloadCrashedRenderer()
            BrowserEvent.RestartWindow -> sessionCoordinator.handleRestartWindow()

            BrowserEvent.OpenUrlBarEdit -> webSurfaceCoordinator.openUrlBarEdit()
            BrowserEvent.CloseUrlBarEdit -> webSurfaceCoordinator.closeUrlBarEdit()
            is BrowserEvent.SubmitUrlBarInput -> webSurfaceCoordinator.submitUrlBarInput(event.rawInput)

            BrowserEvent.OpenFindInPage -> webSurfaceCoordinator.openFindInPage()
            is BrowserEvent.UpdateFindQuery -> webSurfaceCoordinator.updateFindQuery(event.query)
            is BrowserEvent.FindNext -> emitEffect(BrowserEffect.FindNext(_state.value.findTarget, event.forward))
            BrowserEvent.CloseFindInPage -> webSurfaceCoordinator.closeFindInPage()

            BrowserEvent.OpenBookmarksDrawer -> {
                webSurfaceCoordinator.closeUrlBarEdit()
                emitEffect(BrowserEffect.OpenStartDrawer)
            }
            is BrowserEvent.OpenBookmark -> handleOpenBookmark(event.url)
            BrowserEvent.PromptAddBookmark -> handlePromptAddBookmark()
            is BrowserEvent.ConfirmAddBookmark -> handleConfirmAddBookmark(event.title, event.url)
            is BrowserEvent.DeleteBookmark -> handleDeleteBookmark(event.endpointId)

            is BrowserEvent.SetFrameless -> {
                if (event.enabled) {
                    webSurfaceCoordinator.closeUrlBarEdit()
                }
                sessionCoordinator.persistQuickSetting(reload = false) {
                    it.copy(frameless = event.enabled)
                }
            }
            is BrowserEvent.SetFullScreen -> sessionCoordinator.persistQuickSetting(reload = false) {
                it.copy(fullScreen = event.enabled)
            }
            BrowserEvent.CycleDayNightMode -> {
                val nextMode = nextDayNightMode(_state.value.settings.dayNightMode)
                sessionCoordinator.persistQuickSetting(reload = false) { it.copy(dayNightMode = nextMode) }
            }
            is BrowserEvent.SetDayNightMode -> sessionCoordinator.persistQuickSetting(reload = false) {
                it.copy(dayNightMode = event.mode)
            }
            is BrowserEvent.SetBlockMalware -> sessionCoordinator.persistQuickSetting(reload = false) {
                it.copy(blockMalware = event.enabled)
            }
            is BrowserEvent.SetBlockPopups -> sessionCoordinator.persistQuickSetting(reload = false) {
                it.copy(blockPopups = event.enabled)
            }
            is BrowserEvent.SetDesktopMode -> sessionCoordinator.persistQuickSetting(reload = true) {
                it.withDesktopMode(event.enabled)
            }
            is BrowserEvent.SetTextZoom -> {
                val clamped = event.zoomPercent.coerceIn(MIN_TEXT_ZOOM, MAX_TEXT_ZOOM)
                sessionCoordinator.persistQuickSetting(reload = false) { it.copy(textZoom = clamped) }
            }

            BrowserEvent.OpenLiteAppSettings -> sessionCoordinator.handleOpenLiteAppSettings()
            BrowserEvent.OpenMoreSettings -> {
                emitEffect(BrowserEffect.CloseDrawers)
                emitEffect(BrowserEffect.OpenMoreSettings)
            }
            BrowserEvent.MinimizeToHome -> {
                emitEffect(BrowserEffect.CloseDrawers)
                emitEffect(BrowserEffect.MinimizeToHome)
            }
            BrowserEvent.CloseLiteApp -> {
                emitEffect(BrowserEffect.CloseDrawers)
                finishTaskFromExitConfirm()
            }
            BrowserEvent.ShareCurrentPage -> handleShareCurrentPage()
            BrowserEvent.CopyCurrentUrl -> handleCopyCurrentUrl()
            BrowserEvent.AddToHomeScreen -> sessionCoordinator.handleAddToHomeScreen()
            BrowserEvent.OpenCurrentInBrowser -> handleOpenCurrentInBrowser()
            BrowserEvent.OpenSearchPrompt -> handleOpenSearchPrompt()
            is BrowserEvent.SubmitSearchQuery -> handleSubmitSearchQuery(event.query)
            BrowserEvent.OpenReaderMode -> handleOpenReaderMode()
            BrowserEvent.PrintCurrentPage -> {
                emitEffect(BrowserEffect.CloseDrawers)
                emitEffect(BrowserEffect.PrintPage(_state.value.activeTarget))
            }
            BrowserEvent.OpenSandboxPicker -> sandboxCoordinator.handleOpenSandboxPicker()
            is BrowserEvent.SelectSandbox -> sandboxCoordinator.handleSelectSandboxId(SandboxId.BuiltIn(event.sandbox))
            is BrowserEvent.SelectSandboxId -> sandboxCoordinator.handleSelectSandboxId(event.sandboxId)
            BrowserEvent.OpenBlockedUrlInIncognito -> sandboxCoordinator.handleOpenBlockedUrlInIncognito()
            BrowserEvent.OpenSandboxPolicySettings -> sandboxCoordinator.handleOpenSandboxPolicySettings()
            BrowserEvent.RequestContainCurrentSite -> sandboxCoordinator.handleRequestContainCurrentSite()
            is BrowserEvent.ConfirmContainCurrentSite ->
                sandboxCoordinator.handleConfirmContainCurrentSite(event.hostPattern, event.targetSandboxId)
            BrowserEvent.WipeEphemeralSessionNow -> sandboxCoordinator.handleWipeEphemeralSessionNow()
            BrowserEvent.LockSandboxNow -> sandboxCoordinator.handleLockSandboxNow()
            BrowserEvent.RequestUnlockSandbox -> sandboxCoordinator.handleRequestUnlockSandbox()
            BrowserEvent.OpenUserAgentPicker -> handleOpenUserAgentPicker()
            is BrowserEvent.SelectQuickUserAgent -> handleSelectQuickUserAgent(event.userAgent)
            is BrowserEvent.UpdateQuickUserAgentSearch -> handleUpdateQuickUserAgentSearch(event.query)
            is BrowserEvent.SelectQuickUserAgentCategory -> handleSelectQuickUserAgentCategory(event.category)

            is BrowserEvent.ToggleUserScriptAttached -> userScriptCoordinator.handleToggleUserScript(
                event.fileName,
                event.attached,
            )
            BrowserEvent.PromptInstallPendingUserScript -> {
                val url = _state.value.pendingInstallUserScriptUrl ?: return
                userScriptCoordinator.onSpecialUserScriptUrl(url)
            }
            is BrowserEvent.ConfirmInstallUserScript -> userScriptCoordinator.handleConfirmInstallUserScript(event.url)

            is BrowserEvent.ContextMenuOpenInApp -> handleContextMenuOpenInApp(event.url)
            is BrowserEvent.ContextMenuOpenInBrowser -> handleContextMenuOpenInBrowser(event.url)
            is BrowserEvent.ContextMenuOpenReader -> handleContextMenuOpenReader(event.url)
            is BrowserEvent.ContextMenuCopyUrl -> handleContextMenuCopyUrl(event.url)
            is BrowserEvent.ContextMenuShareUrl -> handleContextMenuShareUrl(event.url)
            is BrowserEvent.ContextMenuSaveImage -> handleContextMenuSaveImage(event.url)

            is BrowserEvent.SubmitHttpAuth ->
                promptCoordinator.handleSubmitHttpAuth(event.requestId, event.username, event.password)
            is BrowserEvent.CancelHttpAuth -> promptCoordinator.handleCancelHttpAuth(event.requestId)
            is BrowserEvent.SubmitSslDecision ->
                promptCoordinator.handleSubmitSslDecision(event.requestId, event.remember, event.ttlSeconds)
            is BrowserEvent.CancelSslWarning -> promptCoordinator.handleCancelSslWarning(event.requestId)
            is BrowserEvent.RespondSitePermission ->
                promptCoordinator.handleRespondSitePermission(event.requestId, event.granted, event.remember)
            is BrowserEvent.ConfirmDownload ->
                promptCoordinator.handleConfirmDownload(event.requestId, event.filename, event.mimeType)
            is BrowserEvent.OpenDownloadInExternalBrowser ->
                promptCoordinator.handleOpenDownloadExternal(event.requestId, event.url)
            is BrowserEvent.CancelDownload -> promptCoordinator.handleCancelDownload(event.requestId)
            is BrowserEvent.OpenIncognitoDownload ->
                promptCoordinator.handleOpenIncognitoDownload(event.contentUriString, event.mimeType)
            is BrowserEvent.ShareIncognitoDownload -> promptCoordinator.handleShareIncognitoDownload(
                contentUriString = event.contentUriString,
                mimeType = event.mimeType,
                filename = event.filename,
            )
            BrowserEvent.ConfirmExitTask -> finishTaskFromExitConfirm()
            BrowserEvent.DismissDialog -> promptCoordinator.dismissActiveDialog()

            is BrowserEvent.OpenReaderLinkInWeb -> handleOpenReaderLinkInWeb(event.url)
        }
    }

    /** Cancels all pending interactive handlers fail-closed and drops retained crash reload closures. */
    fun clearPendingHandlers() {
        promptCoordinator.cancelAllPendingPrompts()
        webSurfaceCoordinator.clearCrashReloadClosures()
        exitConfirmShownAtMs = null
        webSurfaceCoordinator.updateState { it.copy(activeDialog = null) }
    }

    override fun onCleared() {
        super.onCleared()
        clearPendingHandlers()
        userScriptCoordinator.cancelMatchJob()
        cancelUserAgentPickerJob()
        sessionCoordinator.cancelPersistenceQueue()
    }

    /** Clears the sandbox lock overlay after successful biometric/device authentication. */
    fun onBiometricUnlockSucceeded() {
        sandboxCoordinator.onBiometricUnlockSucceeded()
    }

    /** Marks biometric hardware unavailable and prompts user with device lock guidance. */
    fun onBiometricHardwareUnavailable() {
        sandboxCoordinator.onBiometricHardwareUnavailable()
    }

    /** Clears biometric hardware unavailability flag when a screen lock or biometric credential becomes enrolled. */
    fun onBiometricHardwareAvailable() {
        sandboxCoordinator.onBiometricHardwareAvailable()
    }

    /** Updates lock state explicitly from host activity lifecycle timers. */
    fun setSandboxLocked(locked: Boolean) {
        sandboxCoordinator.setSandboxLocked(locked)
    }

    /** Returns whether [url] is an HTTP(S) document eligible for Reader Mode extraction. */
    fun isReaderEligibleUrl(url: String): Boolean =
        webSurfaceCoordinator.isReaderEligibleUrl(url)

    fun onPageStarted(
        target: WebViewTarget,
        url: String,
        canGoBack: Boolean? = null,
        canGoForward: Boolean? = null,
    ) {
        webSurfaceCoordinator.onPageStarted(target, url, canGoBack, canGoForward)
    }

    fun onPageCommitVisible(
        target: WebViewTarget,
        url: String,
        canGoBack: Boolean? = null,
        canGoForward: Boolean? = null,
    ) {
        webSurfaceCoordinator.onPageCommitVisible(target, url, canGoBack, canGoForward)
    }

    fun onVisitedHistoryUpdated(
        target: WebViewTarget,
        url: String,
        title: String?,
        canGoBack: Boolean? = null,
        canGoForward: Boolean? = null,
    ) {
        webSurfaceCoordinator.onVisitedHistoryUpdated(target, url, title, canGoBack, canGoForward)
    }

    fun onPageFinished(
        target: WebViewTarget,
        url: String,
        title: String?,
        canGoBack: Boolean? = null,
        canGoForward: Boolean? = null,
    ) {
        webSurfaceCoordinator.onPageFinished(target, url, title, canGoBack, canGoForward)
    }

    fun onProgressChanged(target: WebViewTarget, progress: Int) {
        webSurfaceCoordinator.onProgressChanged(target, progress)
    }

    fun onTitleChanged(target: WebViewTarget, title: String?) {
        webSurfaceCoordinator.onTitleChanged(target, title)
    }

    fun onResourceBlocked() {
        webSurfaceCoordinator.onResourceBlocked()
    }

    fun onPageBlocked(target: WebViewTarget, url: String, reason: PageBlockReason) {
        webSurfaceCoordinator.onPageBlocked(target, url, reason)
    }

    /** Finalizes UI state (closing popup, clearing crash overlay, resetting pending reload) once omnibox input is accepted. */
    fun onOmniboxNavigationAccepted() {
        webSurfaceCoordinator.onOmniboxNavigationAccepted()
    }

    fun onNavigationError(target: WebViewTarget, error: WebNavigationError) {
        webSurfaceCoordinator.onNavigationError(target, error)
    }

    fun onRenderProcessGone(
        target: WebViewTarget,
        didCrash: Boolean,
        failingUrl: String?,
        reloadAction: () -> Unit,
    ) {
        webSurfaceCoordinator.onRenderProcessGone(target, didCrash, failingUrl, reloadAction)
    }

    fun onSslError(
        target: WebViewTarget,
        info: SslCertificateInfo,
        respond: (SslErrorAction) -> Unit,
    ) {
        promptCoordinator.onSslError(target, info, respond)
    }

    fun onHttpAuthRequest(
        target: WebViewTarget,
        challenge: HttpAuthChallenge,
        proceed: (user: String, pass: String) -> Unit,
        cancel: () -> Unit,
    ) {
        promptCoordinator.onHttpAuthRequest(target, challenge, proceed, cancel)
    }

    fun onRequestPermission(
        target: WebViewTarget,
        category: PermissionCategory,
        resources: Array<String>,
        onDecision: (granted: Boolean) -> Unit,
    ) {
        promptCoordinator.onRequestPermission(target, category, resources, onDecision)
    }

    fun onPermissionDenied(category: PermissionCategory) {
        promptCoordinator.onPermissionDenied(category)
    }

    fun onDownloadRequested(
        target: WebViewTarget,
        request: DownloadRequest,
        confirmHttpDownload: (filename: String, mimeType: String) -> Unit,
    ) {
        promptCoordinator.onDownloadRequested(target, request, confirmHttpDownload)
    }

    fun onDownloadCompleted(event: DownloadCompletionEvent) {
        promptCoordinator.onDownloadCompleted(event)
    }

    fun onPageMetadataExtracted(target: WebViewTarget, event: WebViewPageMetadataEvent) {
        webSurfaceCoordinator.onPageMetadataExtracted(target, event)
    }

    /** Returns the latest pre-extracted Reader Mode article cached outside [BrowserUiState]. */
    fun currentReaderReadyArticle(): ExtractedArticle? =
        webSurfaceCoordinator.currentReaderReadyArticle()

    fun onCreatePopupWindow() {
        webSurfaceCoordinator.onCreatePopupWindow()
    }

    fun onClosePopupWindow() {
        webSurfaceCoordinator.closePopupInternal()
    }

    /** Updates tracked effective UA source for [target] and exposes it when [target] is active. */
    fun onEffectiveUserAgentChanged(
        target: WebViewTarget,
        source: EffectiveUserAgentSource,
    ) {
        webSurfaceCoordinator.onEffectiveUserAgentChanged(target, source)
    }

    fun onShowFullScreen(target: WebViewTarget = _state.value.activeTarget) {
        webSurfaceCoordinator.onShowFullScreen(target)
    }

    fun onHideFullScreen(target: WebViewTarget? = null) {
        webSurfaceCoordinator.onHideFullScreen(target)
    }

    fun onWebHitTestLongPress(hitTarget: WebHitTestTarget) {
        webSurfaceCoordinator.onWebHitTestLongPress(hitTarget)
    }

    /** Handles intercepted `.user.js` navigations: blocks in `:incognito` with toast, else prompts install. */
    fun onSpecialUserScriptUrl(url: String) {
        userScriptCoordinator.onSpecialUserScriptUrl(url)
    }

    fun onFindResults(
        target: WebViewTarget,
        activeMatchOrdinal: Int,
        numberOfMatches: Int,
        isDoneCounting: Boolean,
    ) {
        webSurfaceCoordinator.onFindResults(target, activeMatchOrdinal, numberOfMatches, isDoneCounting)
    }

    // --- Bookmarks, Sharing, Search, Reader, Quick UA Picker & Context Menu ---

    private fun finishTaskFromExitConfirm() {
        exitConfirmShownAtMs = null
        promptCoordinator.dismissActiveDialog()
        clearPendingHandlers()
        emitEffect(BrowserEffect.FinishTask)
    }

    private fun handleOpenBookmark(url: String) {
        val normalized = BrowserLaunchParamsParser.normalizeNavigableOrBlankUrl(url) ?: run {
            emitEffect(BrowserEffect.ShowToastMessageRes(BrowserToastKey.INVALID_URL))
            return
        }
        emitEffect(BrowserEffect.CloseDrawers)
        if (_state.value.popupVisible) {
            webSurfaceCoordinator.closePopupInternal()
        }
        webSurfaceCoordinator.loadMainUrl(normalized)
    }

    private fun handlePromptAddBookmark() {
        val current = _state.value
        if (!current.canPersistSettings) {
            emitEffect(BrowserEffect.ShowToastMessageRes(BrowserToastKey.BOOKMARK_INCOGNITO_DISABLED))
            return
        }
        val activeUrl = current.displayedUrl.trim()
        if (!ExternalIntentSanitizer.isAllowedHttpRedirectFallback(activeUrl)) {
            emitEffect(BrowserEffect.ShowToastMessageRes(BrowserToastKey.BOOKMARK_INVALID))
            return
        }
        val defaultTitle = current.displayedTitle.trim().ifEmpty { current.liteAppName }
        emitEffect(BrowserEffect.CloseDrawers)
        promptCoordinator.showDialog(BrowserDialogState.AddBookmark(defaultTitle = defaultTitle, url = activeUrl))
    }

    private fun handleConfirmAddBookmark(title: String, url: String) {
        promptCoordinator.dismissActiveDialog()
        val current = _state.value
        val key = current.liteAppKey
        if (!current.canPersistSettings || key == null) {
            emitEffect(BrowserEffect.ShowToastMessageRes(BrowserToastKey.BOOKMARK_INCOGNITO_DISABLED))
            return
        }
        val trimmedUrl = url.trim()
        if (!ExternalIntentSanitizer.isAllowedHttpRedirectFallback(trimmedUrl)) {
            emitEffect(BrowserEffect.ShowToastMessageRes(BrowserToastKey.BOOKMARK_INVALID))
            return
        }
        val resolvedTitle = title.trim().ifEmpty { trimmedUrl }
        sessionCoordinator.enqueuePersistenceWrite {
            runCancellableCatching {
                val latestBefore = _state.value
                if (!latestBefore.canPersistSettings || latestBefore.liteAppKey != key) {
                    return@runCancellableCatching null
                }
                val existing = liteAppRepository.getEndpoints(key, EndpointRole.BOOKMARK)
                if (existing.any { it.url == trimmedUrl }) {
                    return@runCancellableCatching BookmarkInsertOutcome.Duplicate(existing.filter { it.enabled })
                }
                liteAppRepository.insertEndpoint(
                    Endpoint(
                        liteAppKey = key,
                        role = EndpointRole.BOOKMARK,
                        url = trimmedUrl,
                        enabled = true,
                        name = resolvedTitle,
                    ),
                )
                val updated = liteAppRepository.getEndpoints(key, EndpointRole.BOOKMARK).filter { it.enabled }
                BookmarkInsertOutcome.Inserted(updated)
            }.onSuccess { outcome ->
                if (outcome == null) return@onSuccess
                var applied = false
                _state.update { latest ->
                    if (!latest.canPersistSettings || latest.liteAppKey != key) {
                        latest
                    } else {
                        applied = true
                        when (outcome) {
                            is BookmarkInsertOutcome.Duplicate -> latest.copy(bookmarks = outcome.bookmarks)
                            is BookmarkInsertOutcome.Inserted -> latest.copy(bookmarks = outcome.bookmarks)
                        }
                    }
                }
                if (applied) {
                    when (outcome) {
                        is BookmarkInsertOutcome.Duplicate ->
                            emitEffect(BrowserEffect.ShowToastMessageRes(BrowserToastKey.BOOKMARK_ALREADY_EXISTS))
                        is BookmarkInsertOutcome.Inserted ->
                            emitEffect(BrowserEffect.ShowToastMessageRes(BrowserToastKey.BOOKMARK_ADDED))
                    }
                }
            }.onFailure {
                sessionCoordinator.handlePersistenceWriteFailure(key)
            }
        }
    }

    private fun handleDeleteBookmark(endpointId: Long) {
        val current = _state.value
        val key = current.liteAppKey
        if (!current.canPersistSettings || key == null) return
        sessionCoordinator.enqueuePersistenceWrite {
            runCancellableCatching {
                val latestBefore = _state.value
                if (!latestBefore.canPersistSettings || latestBefore.liteAppKey != key) {
                    return@runCancellableCatching null
                }
                liteAppRepository.deleteEndpoint(endpointId)
                liteAppRepository.getEndpoints(key, EndpointRole.BOOKMARK).filter { it.enabled }
            }.onSuccess { updated ->
                if (updated == null) return@onSuccess
                _state.update { latest ->
                    if (!latest.canPersistSettings || latest.liteAppKey != key) {
                        latest
                    } else {
                        latest.copy(bookmarks = updated)
                    }
                }
            }.onFailure {
                sessionCoordinator.handlePersistenceWriteFailure(key)
            }
        }
    }

    private fun handleShareCurrentPage() {
        val current = _state.value
        val url = current.displayedUrl.trim()
        if (!ExternalIntentSanitizer.isAllowedHttpRedirectFallback(url)) {
            emitEffect(BrowserEffect.ShowToastMessageRes(BrowserToastKey.INVALID_URL))
            return
        }
        val title = current.displayedTitle.trim().ifEmpty { current.liteAppName.trim() }.ifEmpty { null }
        emitEffect(BrowserEffect.CloseDrawers)
        emitEffect(BrowserEffect.ShareUrl(url = url, title = title))
    }

    private fun handleCopyCurrentUrl() {
        val url = _state.value.displayedUrl.trim()
        if (url.isEmpty()) return
        emitEffect(BrowserEffect.CloseDrawers)
        emitEffect(BrowserEffect.CopyToClipboard(url))
        emitEffect(BrowserEffect.ShowToastMessageRes(BrowserToastKey.URL_COPIED))
    }

    private fun handleOpenCurrentInBrowser() {
        val url = _state.value.displayedUrl.trim()
        if (!ExternalIntentSanitizer.isAllowedHttpRedirectFallback(url)) {
            emitEffect(BrowserEffect.ShowToastMessageRes(BrowserToastKey.INVALID_URL))
            return
        }
        emitEffect(BrowserEffect.CloseDrawers)
        emitEffect(BrowserEffect.OpenExternalBrowser(url))
    }

    private fun handleOpenSearchPrompt() {
        val endpoint = _state.value.searchEndpoint ?: return
        emitEffect(BrowserEffect.CloseDrawers)
        promptCoordinator.showDialog(
            BrowserDialogState.SearchEndpoint(
                endpointName = endpoint.name,
                templateUrl = endpoint.url,
            ),
        )
    }

    private fun handleSubmitSearchQuery(query: String) {
        promptCoordinator.dismissActiveDialog()
        val trimmedQuery = query.trim()
        if (trimmedQuery.isEmpty()) return
        val template = _state.value.searchEndpoint?.url?.trim() ?: return
        val encoded = ShareTemplateFormatter.percentEncodeUtf8(trimmedQuery)
        val expandedUrl = if ("%s" in template) {
            template.replace("%s", encoded)
        } else {
            template + encoded
        }
        if (!ExternalIntentSanitizer.isAllowedHttpRedirectFallback(expandedUrl)) {
            emitEffect(BrowserEffect.ShowToastMessageRes(BrowserToastKey.SEARCH_INVALID))
            return
        }
        if (_state.value.popupVisible) {
            webSurfaceCoordinator.closePopupInternal()
        }
        webSurfaceCoordinator.loadMainUrl(expandedUrl)
    }

    private fun handleOpenReaderMode() {
        val url = _state.value.displayedUrl.trim()
        if (!isHttpOrHttps(url) || !isReaderEligibleUrl(url)) {
            emitEffect(BrowserEffect.ShowToastMessageRes(BrowserToastKey.INVALID_URL))
            return
        }
        emitEffect(BrowserEffect.CloseDrawers)
        val route = BrowserRoute.Reader(url)
        _state.update { it.copy(currentRoute = route) }
        emitEffect(BrowserEffect.NavigateTo(route))
    }

    private fun handleOpenUserAgentPicker() {
        val current = _state.value
        emitEffect(BrowserEffect.CloseDrawers)
        promptCoordinator.showDialog(
            BrowserDialogState.UserAgentPicker(
                selectedUserAgent = current.settings.userAgent,
                desktopMode = current.settings.desktopMode,
                presets = current.userAgentPresets,
            ),
        )
        val repo = userAgentPresetRepository ?: return
        userAgentPickerLoadJob?.cancel()
        userAgentPickerLoadJob = viewModelScope.launch {
            val loadedPresets = withContext(ioDispatcher) {
                try {
                    if (repo.getBundledPresetCount() == 0) {
                        seedBundledUserAgentsIfEmptyFn()
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    // Best-effort seed fallback still displays any stored presets.
                }
                repo.getAllPresets()
            }
            coroutineContext.ensureActive()
            _state.update { state ->
                val activePicker = state.activeDialog as? BrowserDialogState.UserAgentPicker
                state.copy(
                    userAgentPresets = loadedPresets,
                    activeDialog = activePicker?.copy(
                        selectedUserAgent = state.settings.userAgent,
                        desktopMode = state.settings.desktopMode,
                        presets = loadedPresets,
                    ) ?: state.activeDialog,
                )
            }
        }
    }

    private fun handleSelectQuickUserAgent(userAgent: String) {
        promptCoordinator.dismissActiveDialog()
        sessionCoordinator.persistQuickSetting(reload = true) { it.withSelectedUserAgent(userAgent) }
    }

    private fun handleUpdateQuickUserAgentSearch(query: String) {
        _state.update { current ->
            val picker = current.activeDialog as? BrowserDialogState.UserAgentPicker ?: return@update current
            current.copy(activeDialog = picker.copy(searchQuery = query))
        }
    }

    private fun handleSelectQuickUserAgentCategory(category: UserAgentCategoryFilter) {
        _state.update { current ->
            val picker = current.activeDialog as? BrowserDialogState.UserAgentPicker ?: return@update current
            current.copy(activeDialog = picker.copy(selectedCategory = category))
        }
    }

    private fun handleContextMenuOpenInApp(url: String) {
        promptCoordinator.dismissActiveDialog()
        if (!ExternalIntentSanitizer.isAllowedHttpRedirectFallback(url)) return
        val target = _state.value.activeTarget
        webSurfaceCoordinator.updateWebSurface(target) { it.copy(url = url, hasLoadedAnyPage = true) }
        emitEffect(BrowserEffect.LoadWebUrl(target, url))
    }

    private fun handleContextMenuOpenInBrowser(url: String) {
        promptCoordinator.dismissActiveDialog()
        if (!ExternalIntentSanitizer.isAllowedHttpRedirectFallback(url)) return
        emitEffect(BrowserEffect.OpenExternalBrowser(url))
    }

    private fun handleContextMenuOpenReader(url: String) {
        promptCoordinator.dismissActiveDialog()
        val trimmed = url.trim()
        if (!isHttpOrHttps(trimmed)) return
        val route = BrowserRoute.Reader(trimmed)
        _state.update { it.copy(currentRoute = route) }
        emitEffect(BrowserEffect.NavigateTo(route))
    }

    private fun handleContextMenuCopyUrl(url: String) {
        promptCoordinator.dismissActiveDialog()
        if (url.isBlank()) return
        emitEffect(BrowserEffect.CopyToClipboard(url))
        emitEffect(BrowserEffect.ShowToastMessageRes(BrowserToastKey.URL_COPIED))
    }

    private fun handleContextMenuShareUrl(url: String) {
        promptCoordinator.dismissActiveDialog()
        if (!ExternalIntentSanitizer.isAllowedHttpRedirectFallback(url)) return
        emitEffect(BrowserEffect.ShareUrl(url = url, title = null))
    }

    private fun handleContextMenuSaveImage(url: String) {
        promptCoordinator.dismissActiveDialog()
        if (url.isBlank()) return
        emitEffect(BrowserEffect.TriggerDownload(_state.value.activeTarget, url = url, mimeType = null))
    }

    private fun handleOpenReaderLinkInWeb(url: String) {
        val trimmed = url.trim()
        if (!ExternalIntentSanitizer.isAllowedHttpRedirectFallback(trimmed)) {
            emitEffect(BrowserEffect.ShowToastMessageRes(BrowserToastKey.INVALID_URL))
            return
        }
        if (_state.value.popupVisible) {
            webSurfaceCoordinator.closePopupInternal()
        }
        webSurfaceCoordinator.loadMainUrl(trimmed)
        if (_state.value.currentRoute !is BrowserRoute.Web) {
            emitEffect(BrowserEffect.PopNavBackStack)
        }
    }

    private fun cancelUserAgentPickerJob() {
        userAgentPickerLoadJob?.cancel()
        userAgentPickerLoadJob = null
    }

    private fun emitEffect(effect: BrowserEffect) {
        _effects.emitBuffered(viewModelScope, effect)
    }

    private fun nextDayNightMode(current: DayNightMode): DayNightMode = when (current) {
        DayNightMode.DAY -> DayNightMode.NIGHT
        DayNightMode.NIGHT -> DayNightMode.SYSTEM
        DayNightMode.SYSTEM -> DayNightMode.DAY
    }

    private fun isHttpOrHttps(url: String): Boolean =
        url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)

    private sealed interface BookmarkInsertOutcome {
        data class Duplicate(val bookmarks: List<Endpoint>) : BookmarkInsertOutcome
        data class Inserted(val bookmarks: List<Endpoint>) : BookmarkInsertOutcome
    }

    companion object {
        const val MIN_TEXT_ZOOM: Int = 50
        const val MAX_TEXT_ZOOM: Int = 250
    }
}
