package com.galaane.litebox.browser

import android.app.Activity
import com.galaane.litebox.BrowserActivity
import com.galaane.litebox.BuildConfig
import com.galaane.litebox.core.model.CoreWebViewSettings
import com.galaane.litebox.core.model.EffectiveUserAgentSource
import com.galaane.litebox.core.model.OutboundContainmentMode
import com.galaane.litebox.core.model.PermissionCategory
import com.galaane.litebox.core.model.Permissions
import com.galaane.litebox.core.model.SandboxId
import com.galaane.litebox.core.webview.CoreWebView
import com.galaane.litebox.core.webview.CoreWebViewConfig
import com.galaane.litebox.core.webview.DownloadCompletionEvent
import com.galaane.litebox.core.webview.DownloadRequest
import com.galaane.litebox.core.webview.HttpAuthChallenge
import com.galaane.litebox.core.webview.OmniboxLoadResult
import com.galaane.litebox.core.webview.PageBlockReason
import com.galaane.litebox.core.webview.SpecialUrlHandler
import com.galaane.litebox.core.webview.SslCertificateInfo
import com.galaane.litebox.core.webview.SslErrorAction
import com.galaane.litebox.core.webview.WebHitTestTarget
import com.galaane.litebox.core.webview.WebNavigationError
import com.galaane.litebox.core.webview.WebViewPageMetadataEvent
import com.galaane.litebox.feature.browser.BrowserUiState
import com.galaane.litebox.feature.browser.WebViewTarget
import com.galaane.litebox.feature.browser.navigation.BrowserRoute
import uniffi.litebox_core.UserScriptRecord
import uniffi.litebox_core.UserScriptRunAt

/** Host callbacks surfaced from an initialized [ManagedWebViewPort] to [BrowserWebViewCoordinator]. */
internal interface WebViewSlotSink {
    fun onPageStarted(url: String)
    fun onPageCommitVisible(url: String)
    fun onPageFinished(url: String, title: String?)
    fun onVisitedHistoryUpdated(url: String, title: String?)
    fun onProgressChanged(progress: Int)
    fun onTitleChanged(title: String?)
    fun onResourceBlocked(url: String)
    fun onPageBlocked(url: String, reason: PageBlockReason)
    fun onNavigationError(error: WebNavigationError)
    fun onRenderProcessGone(didCrash: Boolean, failingUrl: String?, reloadAction: () -> Unit)
    fun onSslError(info: SslCertificateInfo, respond: (SslErrorAction) -> Unit)
    fun onHttpAuthRequest(challenge: HttpAuthChallenge, proceed: (user: String, pass: String) -> Unit, cancel: () -> Unit)
    fun onRequestPermission(category: PermissionCategory, resources: Array<String>, onDecision: (granted: Boolean) -> Unit)
    fun onPermissionDenied(category: PermissionCategory)
    fun onRequestFileChooser(request: Any)
    fun onOpenExternalHttpUrl(url: String): Boolean
    fun onCreatePopupWindow(isUserGesture: Boolean, attachPopupTransport: () -> Boolean): Boolean
    fun onClosePopupWindow()
    fun onShowFullScreen(customView: Any, hideCallback: () -> Unit)
    fun onHideFullScreen()
    fun onDownloadRequested(request: DownloadRequest, confirmHttpDownload: (filename: String, mimeType: String) -> Unit)
    fun onDownloadCompleted(event: DownloadCompletionEvent)
    fun onPageMetadataExtracted(event: WebViewPageMetadataEvent)
    fun onEffectiveUserAgentChanged(source: EffectiveUserAgentSource)
    fun onRouteToSandbox(url: String, targetSandboxId: SandboxId, matchedPattern: String)
    fun onRouteToIncognito(url: String)
}

/** Pure abstraction over a main or popup `CoreWebView` instance. */
internal interface ManagedWebViewPort<D : Any> {
    fun hasLiveWebView(): Boolean
    fun canGoBack(): Boolean
    fun canGoForward(): Boolean
    fun getWebViewScrollY(): Int
    fun setSpecialUrlHandlers(handlers: List<SpecialUrlHandler>)
    fun setFindListener(listener: (activeMatchOrdinal: Int, numberOfMatches: Int, isDoneCounting: Boolean) -> Unit)
    fun setOnWebHitTestLongPressListener(listener: (WebHitTestTarget) -> Unit)
    fun initialize(deps: D, config: CoreWebViewConfig, sink: WebViewSlotSink)
    fun loadInput(url: String)
    fun loadOmniboxInput(rawInput: String): OmniboxLoadResult
    fun goBack()
    fun goForward()
    fun reload()
    fun stopLoading()
    fun applySettings(settings: CoreWebViewSettings, reload: Boolean)
    fun updateLivePolicyConfig(
        outboundContainmentMode: OutboundContainmentMode,
        primaryHostEtldPlusOne: String?,
        shouldFetchFaviconsAggressively: Boolean,
    )
    fun updatePermissions(permissions: Permissions)
    fun setUserScripts(records: List<UserScriptRecord>)
    fun runUserScripts(runAt: UserScriptRunAt, url: String)
    fun findAllAsync(query: String)
    fun findNext(forward: Boolean)
    fun clearMatches()
    fun retryFailedNavigation()
    fun printCurrentPage(fallbackTitle: String)
    fun triggerDownloadUrl(url: String, mimeType: String?)
    fun onHostResume()
    fun onHostPause()
    fun onFileChooserActivityResult(resultCode: Int, data: Any?)
    fun saveStateInto(target: Any): Boolean
    fun restoreStateFrom(source: Any): Boolean
    fun wipeActiveProfileSessionSync(wipeContainerDiskAndSsl: Boolean)
    fun destroyWebView(
        clearIncognitoStorage: Boolean,
        clearEphemeralStorage: Boolean,
        isContainerStillInactive: () -> Boolean = { true },
    )
}

/** Pure abstraction over HTML5 custom-view container visibility and attachment. */
internal interface FullScreenContainerPort {
    fun showCustomView(view: Any)
    fun removeCustomView(view: Any)
    fun clearAndHide()
}

/** Pure abstraction over popup container visibility. */
internal interface PopupContainerPort {
    var isVisible: Boolean
}

/** Pure abstraction over launching file chooser intents/requests. */
internal interface FileChooserPort {
    /** Launches the external picker; throws on failure so coordinator restores state cleanly. */
    fun launch(request: Any)
}

/** Coordinator sink connecting WebView lifecycle and DOM events to ViewModels and host routing. */
internal interface BrowserWebViewSink {
    fun currentState(): BrowserUiState
    fun isEffectivelyLocked(state: BrowserUiState): Boolean
    fun onClosePopupWindow()
    fun onCreatePopupWindow()
    fun onFindResults(target: WebViewTarget, activeMatchOrdinal: Int, numberOfMatches: Int, isDoneCounting: Boolean)
    fun onWebHitTestLongPress(hitTarget: WebHitTestTarget)
    fun onSpecialUserScriptUrl(url: String)
    fun onUserscriptIncognitoBlocked()
    fun onPageStarted(target: WebViewTarget, url: String, canGoBack: Boolean, canGoForward: Boolean)
    fun onPageCommitVisible(target: WebViewTarget, url: String, canGoBack: Boolean, canGoForward: Boolean)
    fun onPageFinished(target: WebViewTarget, url: String, title: String?, canGoBack: Boolean, canGoForward: Boolean)
    fun onVisitedHistoryUpdated(target: WebViewTarget, url: String, title: String?, canGoBack: Boolean, canGoForward: Boolean)
    fun onProgressChanged(target: WebViewTarget, progress: Int)
    fun onTitleChanged(target: WebViewTarget, title: String?)
    fun onResourceBlocked()
    fun onPageBlocked(target: WebViewTarget, url: String, reason: PageBlockReason)
    fun onNavigationError(target: WebViewTarget, error: WebNavigationError)
    fun onRenderProcessGone(target: WebViewTarget, didCrash: Boolean, failingUrl: String?, reloadAction: () -> Unit)
    fun onSslError(target: WebViewTarget, info: SslCertificateInfo, respond: (SslErrorAction) -> Unit)
    fun onHttpAuthRequest(target: WebViewTarget, challenge: HttpAuthChallenge, proceed: (String, String) -> Unit, cancel: () -> Unit)
    fun onRequestPermission(target: WebViewTarget, category: PermissionCategory, resources: Array<String>, onDecision: (Boolean) -> Unit)
    fun onPermissionDenied(category: PermissionCategory)
    fun onShowFullScreen(target: WebViewTarget)
    fun onHideFullScreen(target: WebViewTarget)
    fun onDownloadRequested(target: WebViewTarget, request: DownloadRequest, confirmHttpDownload: (String, String) -> Unit)
    fun onDownloadCompleted(event: DownloadCompletionEvent)
    fun onPageMetadataExtracted(target: WebViewTarget, event: WebViewPageMetadataEvent)
    fun onEffectiveUserAgentChanged(target: WebViewTarget, source: EffectiveUserAgentSource)
    fun onOpenExternalHttpUrl(url: String): Boolean
    fun onRouteToSandbox(url: String, targetSandboxId: SandboxId, matchedPattern: String)
    fun onRouteToIncognito(url: String)
    fun onFileChooserInFlightChanged(active: Boolean)
    fun onUninitializedDestroyCleanup(sandboxId: SandboxId, clearIncognitoStorage: Boolean, clearEphemeralStorage: Boolean)
    fun onUninitializedEphemeralWipeFallback(sandboxId: SandboxId)
}

/**
 * Coordinates main and popup `CoreWebView` lifecycle, profile/ephemeral rebinding,
 * HTML5 fullscreen custom views, file choosers, and teardown order for `BrowserActivity`.
 */
internal class BrowserWebViewCoordinator<D : Any>(
    private val isIncognitoProcess: Boolean,
    private val isDebugBuild: Boolean = BuildConfig.DEBUG,
    private val mainWebView: ManagedWebViewPort<D>,
    private val popupWebView: ManagedWebViewPort<D>,
    private val fullScreenContainer: FullScreenContainerPort,
    private val popupContainer: PopupContainerPort,
    private val fileChooserPort: FileChooserPort,
    private val createDependencies: (sandboxId: SandboxId, isEphemeral: Boolean) -> D,
    private val sink: BrowserWebViewSink,
    private val buildPopupConfigFn: (parentConfig: CoreWebViewConfig, popupTag: String) -> CoreWebViewConfig =
        CoreWebView.Companion::buildPopupWebViewConfig,
) {
    var mainWebViewInitialized: Boolean = false
        private set

    var popupInitialized: Boolean = false
        private set

    var webViewsResumedByHost: Boolean = false
        private set

    var activeCustomViewTarget: WebViewTarget? = null
        private set

    var lastMainWebViewConfig: CoreWebViewConfig? = null
        private set

    private var activeCustomView: Any? = null
    private var activeCustomViewHideCallback: (() -> Unit)? = null
    private var pendingFileChooserTarget: WebViewTarget? = null
    private var lastWebViewDepsKey: Pair<String, Boolean>? = null
    private var currentDependencies: D? = null
    private var pendingSavedWebViewState: Any? = null
    private var pendingRestoredUrl: String? = null
    private var pendingRestoredWebStateUrl: String? = null

    /** Initializes container dependencies eagerly on `onCreate` once startup snapshot is resolved. */
    fun initSharedDependencies(sandboxId: SandboxId, isEphemeral: Boolean) {
        currentDependencies = obtainDependenciesFor(sandboxId, isEphemeral)
    }

    /** Records restored WebView state and normalized active URL during `onCreate`. */
    fun setPendingRestoredState(savedWebState: Any?, restoredUrl: String?) {
        pendingSavedWebViewState = savedWebState
        pendingRestoredUrl = restoredUrl
    }

    /** Returns and clears the restored URL so an immediate cold load does not duplicate restored history. */
    fun consumeRestoredWebStateUrl(): String? = pendingRestoredWebStateUrl.also {
        pendingRestoredWebStateUrl = null
    }

    /** Persists main WebView state into [target] when initialized and non-ephemeral. */
    fun saveMainWebViewStateInto(target: Any): Boolean =
        mainWebViewInitialized && mainWebView.saveStateInto(target)

    /** Ensures main `CoreWebView` is initialized and alive (reinitializing after a renderer crash) for omnibox navigation. */
    fun ensureMainWebViewReadyForOmnibox(): Boolean {
        if (mainWebViewInitialized && !mainWebView.hasLiveWebView()) {
            mainWebViewInitialized = false
            lastMainWebViewConfig = null
        }
        return ensureMainWebViewInitialized(reloadOnRebind = false)
    }

    /** Ensures main `CoreWebView` is initialized and aligned with live container/sandbox policy. */
    fun ensureMainWebViewInitialized(reloadOnRebind: Boolean = true): Boolean {
        val currentState = sink.currentState()
        val desiredConfig = buildMainOrPopupConfig(
            tag = MAIN_WEBVIEW_TAG,
            state = currentState,
            supportsPopupWindows = true,
        )
        val desiredEphemeral = desiredConfig.isEphemeralContainer
        val desiredDepsKey = desiredConfig.sandboxId.storageKey to desiredEphemeral
        if (lastWebViewDepsKey != desiredDepsKey || currentDependencies == null) {
            currentDependencies = obtainDependenciesFor(desiredConfig.sandboxId, desiredEphemeral)
        }
        val action = bindingActionFor(desiredConfig)
        if (action == BrowserActivity.MainWebViewBindingAction.UPDATE_IN_PLACE) {
            applyLiveWebViewPolicyInPlace(desiredConfig)
            return false
        }

        val wasMainInitialized = mainWebViewInitialized
        if (action == BrowserActivity.MainWebViewBindingAction.REBIND_AND_RELOAD &&
            wasMainInitialized &&
            popupInitialized
        ) {
            closePopupWindowUi()
            sink.onClosePopupWindow()
        }

        mainWebViewInitialized = true
        lastMainWebViewConfig = desiredConfig

        initializeWebViewSlot(
            slot = mainWebView,
            target = WebViewTarget.MAIN,
            config = desiredConfig,
        )
        val savedState = pendingSavedWebViewState
        pendingSavedWebViewState = null
        val restoredUrl = pendingRestoredUrl
        pendingRestoredUrl = null
        pendingRestoredWebStateUrl = if (savedState != null && !isIncognitoProcess && !desiredEphemeral) {
            if (mainWebView.restoreStateFrom(savedState)) restoredUrl else null
        } else {
            null
        }
        var didReloadOnRebind = false
        if (action == BrowserActivity.MainWebViewBindingAction.REBIND_AND_RELOAD &&
            wasMainInitialized &&
            reloadOnRebind
        ) {
            val reloadUrl = currentState.main.url.takeIf { it.isNotBlank() }
                ?: currentState.startUrl?.takeIf { it.isNotBlank() }
            if (reloadUrl != null) {
                mainWebView.loadInput(reloadUrl)
                didReloadOnRebind = true
            }
        }
        val effectiveLocked = sink.isEffectivelyLocked(currentState)
        val shouldBeResumed = BrowserActivityPolicy.shouldWebViewBeResumed(
            isActivityResumed = currentStateIsResumed(),
            isOnWebRoute = currentState.currentRoute is BrowserRoute.Web,
            isSandboxLocked = effectiveLocked,
        )
        webViewsResumedByHost = shouldBeResumed
        if (!shouldBeResumed) {
            mainWebView.onHostPause()
        }
        return didReloadOnRebind
    }

    /** Re-evaluates in-place live policy updates when UI state changes while WebView is already active. */
    fun syncLivePolicyIfInitialized(state: BrowserUiState) {
        if (!mainWebViewInitialized || !state.isInitialized) return
        val desiredConfig = buildMainOrPopupConfig(
            tag = MAIN_WEBVIEW_TAG,
            state = state,
            supportsPopupWindows = true,
        )
        if (lastMainWebViewConfig != desiredConfig &&
            bindingActionFor(desiredConfig) == BrowserActivity.MainWebViewBindingAction.UPDATE_IN_PLACE
        ) {
            applyLiveWebViewPolicyInPlace(desiredConfig)
        }
    }

    /** Transitions initialized WebViews between `onHostResume` and `onHostPause`. */
    fun syncWebViewHostLifecycle(
        isActivityResumed: Boolean,
        isOnWebRoute: Boolean,
        effectiveLocked: Boolean,
    ) {
        lastActivityResumed = isActivityResumed
        when (
            BrowserActivityPolicy.resolveWebViewHostTransition(
                currentlyResumed = webViewsResumedByHost,
                isActivityResumed = isActivityResumed,
                isOnWebRoute = isOnWebRoute,
                isSandboxLocked = effectiveLocked,
            )
        ) {
            BrowserActivity.WebViewHostTransition.RESUME -> {
                webViewsResumedByHost = true
                forEachInitializedWebView { it.onHostResume() }
            }
            BrowserActivity.WebViewHostTransition.PAUSE -> {
                webViewsResumedByHost = false
                forEachInitializedWebView { it.onHostPause() }
            }
            BrowserActivity.WebViewHostTransition.NONE -> Unit
        }
    }

    /** Pauses initialized WebViews unconditionally during `Activity.onPause`. */
    fun onHostPause() {
        lastActivityResumed = false
        webViewsResumedByHost = false
        if (popupInitialized) popupWebView.onHostPause()
        if (mainWebViewInitialized) mainWebView.onHostPause()
    }

    /** Reapplies runtime WebView settings without reloading on configuration changes. */
    fun onConfigurationChanged(state: BrowserUiState) {
        if (!state.isInitialized) return
        val effectiveSettings = state.settings.copy(dayNightMode = state.effectiveDayNightMode)
        forEachInitializedWebView { it.applySettings(effectiveSettings, reload = false) }
    }

    /** Creates and attaches a popup WebView window when allowed by user gesture and policy. */
    fun openPopupWindow(isUserGesture: Boolean, attachTransport: () -> Boolean): Boolean {
        val currentState = sink.currentState()
        if (!isUserGesture || currentState.settings.blockPopups) {
            return false
        }
        if (popupInitialized) {
            closePopupWindowUi()
        }

        val parentConfig = buildMainOrPopupConfig(
            tag = MAIN_WEBVIEW_TAG,
            state = currentState,
            supportsPopupWindows = true,
        )
        val popupConfig = buildPopupConfigFn(parentConfig, POPUP_WEBVIEW_TAG)

        initializeWebViewSlot(
            slot = popupWebView,
            target = WebViewTarget.POPUP,
            config = popupConfig,
        )
        if (!webViewsResumedByHost) {
            popupWebView.onHostPause()
        }
        if (!isIncognitoProcess && currentState.hasSavedLiteApp) {
            val attachedRecords = currentState.compatibleScripts
                .filter { it.fileName in currentState.attachedScriptFiles }
                .map { it.record }
            popupWebView.setUserScripts(attachedRecords)
        }

        val attached = attachTransport()
        if (!attached) {
            popupWebView.destroyWebView(
                clearIncognitoStorage = BrowserActivityPolicy.shouldClearPopupIncognitoStorage(),
                clearEphemeralStorage = false,
            )
            return false
        }

        popupInitialized = true
        popupContainer.isVisible = true
        sink.onCreatePopupWindow()
        return true
    }

    /** Tears down popup WebView UI without destroying shared main container disk storage. */
    fun closePopupWindowUi() {
        if (activeCustomView != null && activeCustomViewTarget != WebViewTarget.MAIN) {
            exitHtml5FullScreenUi(notifyWebKitCallback = false)
        }
        if (pendingFileChooserTarget == WebViewTarget.POPUP) {
            pendingFileChooserTarget = null
        }
        popupContainer.isVisible = false
        if (popupInitialized) {
            popupInitialized = false
            // Never clear Incognito/ephemeral profile storage when closing popup while main remains alive.
            popupWebView.destroyWebView(
                clearIncognitoStorage = BrowserActivityPolicy.shouldClearPopupIncognitoStorage(),
                clearEphemeralStorage = false,
            )
        }
    }

    /** Displays an HTML5 fullscreen custom view overlay and notifies ViewModel state. */
    fun showHtml5FullScreenUi(
        target: WebViewTarget,
        customView: Any,
        hideCallback: () -> Unit,
    ) {
        if (activeCustomView != null) {
            exitHtml5FullScreenUi(notifyWebKitCallback = true)
        }
        activeCustomView = customView
        activeCustomViewHideCallback = hideCallback
        activeCustomViewTarget = target
        fullScreenContainer.showCustomView(customView)
        sink.onShowFullScreen(target)
    }

    /** Exits HTML5 fullscreen UI overlay and notifies WebKit's `CustomViewCallback` when requested. */
    fun exitHtml5FullScreenUi(notifyWebKitCallback: Boolean) {
        val view = activeCustomView
        val callback = activeCustomViewHideCallback
        activeCustomView = null
        activeCustomViewHideCallback = null
        activeCustomViewTarget = null

        if (view != null) {
            fullScreenContainer.removeCustomView(view)
        }
        fullScreenContainer.clearAndHide()

        if (notifyWebKitCallback) {
            try {
                callback?.invoke()
            } catch (_: Throwable) {
            }
        }
    }

    /** Launches an external file chooser for [target], cancelling any previous pending target first. */
    fun launchFileChooserForTarget(target: WebViewTarget, request: Any) {
        val previousTarget = pendingFileChooserTarget
        if (previousTarget != null && previousTarget != target) {
            slotFor(previousTarget).onFileChooserActivityResult(Activity.RESULT_CANCELED, null)
        }
        pendingFileChooserTarget = target
        sink.onFileChooserInFlightChanged(true)
        try {
            fileChooserPort.launch(request)
        } catch (_: Throwable) {
            sink.onFileChooserInFlightChanged(false)
            pendingFileChooserTarget = null
            slotFor(target).onFileChooserActivityResult(Activity.RESULT_CANCELED, null)
        }
    }

    /** Delivers an activity result back to whichever WebView target opened the file chooser. */
    fun onFileChooserActivityResult(resultCode: Int, data: Any?) {
        sink.onFileChooserInFlightChanged(false)
        val target = pendingFileChooserTarget ?: return
        pendingFileChooserTarget = null
        slotFor(target).onFileChooserActivityResult(resultCode, data)
    }

    /** Clears pending file chooser target when host activity destroys cleanly. */
    fun clearPendingFileChooser() {
        pendingFileChooserTarget = null
    }

    /** Wipes active popup/main WebView profile sessions or triggers uninitialized ephemeral fallback. */
    fun wipeActiveEphemeralSession(activeSandboxId: SandboxId) {
        val plan = BrowserActivityPolicy.planActiveEphemeralSessionWipe(
            mainInitialized = mainWebViewInitialized,
            popupInitialized = popupInitialized,
        )
        if (plan.wipePopupWebView) {
            popupWebView.wipeActiveProfileSessionSync(
                wipeContainerDiskAndSsl = plan.wipePopupContainerDiskAndSsl,
            )
        }
        if (plan.wipeMainWebView) {
            mainWebView.wipeActiveProfileSessionSync(
                wipeContainerDiskAndSsl = plan.wipeMainContainerDiskAndSsl,
            )
        }
        if (plan.runUninitializedFallback) {
            sink.onUninitializedEphemeralWipeFallback(activeSandboxId)
        }
    }

    /** Destroys popup and main WebViews in strict order during `Activity.onDestroy`. */
    fun destroyAllOnActivityDestroy(
        effectiveSandboxId: SandboxId,
        clearIncognitoStorage: Boolean,
        clearEphemeralStorage: Boolean,
        isContainerStillInactive: () -> Boolean,
    ) {
        exitHtml5FullScreenUi(notifyWebKitCallback = true)
        val wasMainInitialized = mainWebViewInitialized
        BrowserActivityPolicy.destroyMainAndPopupWebViewsInOrder(
            popupInitialized = popupInitialized,
            mainInitialized = wasMainInitialized,
            destroyPopup = ::closePopupWindowUi,
            destroyMain = {
                mainWebViewInitialized = false
                lastMainWebViewConfig = null
                mainWebView.destroyWebView(
                    clearIncognitoStorage = clearIncognitoStorage,
                    clearEphemeralStorage = clearEphemeralStorage,
                    isContainerStillInactive = isContainerStillInactive,
                )
            },
            onAfterWebViewsDestroyed = {
                if (!wasMainInitialized && (clearIncognitoStorage || clearEphemeralStorage)) {
                    sink.onUninitializedDestroyCleanup(
                        sandboxId = effectiveSandboxId,
                        clearIncognitoStorage = clearIncognitoStorage,
                        clearEphemeralStorage = clearEphemeralStorage,
                    )
                }
            },
        )
    }

    fun slotFor(target: WebViewTarget): ManagedWebViewPort<D> = when (target) {
        WebViewTarget.MAIN -> mainWebView
        WebViewTarget.POPUP -> popupWebView
    }

    fun activeSlot(): ManagedWebViewPort<D> =
        if (popupInitialized && popupContainer.isVisible) popupWebView else mainWebView

    inline fun forEachInitializedWebView(action: (ManagedWebViewPort<D>) -> Unit) {
        if (mainWebViewInitialized) action(mainWebView)
        if (popupInitialized) action(popupWebView)
    }

    fun applyWebSettings(settings: CoreWebViewSettings, reload: Boolean, reloadOnRebind: Boolean) {
        val reboundAndReloaded = ensureMainWebViewInitialized(reloadOnRebind = reloadOnRebind)
        forEachInitializedWebView { it.applySettings(settings, reload = reload && !reboundAndReloaded) }
    }

    private var lastActivityResumed: Boolean = false

    private fun currentStateIsResumed(): Boolean = lastActivityResumed

    private fun obtainDependenciesFor(sandboxId: SandboxId, isEphemeral: Boolean): D {
        lastWebViewDepsKey = sandboxId.storageKey to isEphemeral
        return createDependencies(sandboxId, isEphemeral)
    }

    private fun buildMainOrPopupConfig(
        tag: String,
        state: BrowserUiState,
        supportsPopupWindows: Boolean,
    ): CoreWebViewConfig = BrowserActivityPolicy.buildCoreWebViewConfig(
        tag = tag,
        state = state,
        isIncognitoProcess = isIncognitoProcess,
        supportsPopupWindows = supportsPopupWindows,
        isDebugBuild = isDebugBuild,
    )

    private fun bindingActionFor(desiredConfig: CoreWebViewConfig): BrowserActivity.MainWebViewBindingAction {
        val boundConfig = lastMainWebViewConfig
        return BrowserActivityPolicy.decideMainWebViewBindingAction(
            mainWebViewInitialized = mainWebViewInitialized,
            boundSandboxId = boundConfig?.sandboxId,
            boundEphemeral = boundConfig?.isEphemeralContainer ?: false,
            boundProfileName = boundConfig?.webViewProfileName,
            desiredSandboxId = desiredConfig.sandboxId,
            desiredEphemeral = desiredConfig.isEphemeralContainer,
            desiredProfileName = desiredConfig.webViewProfileName,
        )
    }

    private fun applyLiveWebViewPolicyInPlace(desiredConfig: CoreWebViewConfig) {
        forEachInitializedWebView { webView ->
            webView.updateLivePolicyConfig(
                outboundContainmentMode = desiredConfig.outboundContainmentMode,
                primaryHostEtldPlusOne = desiredConfig.primaryHostEtldPlusOne,
                shouldFetchFaviconsAggressively = desiredConfig.shouldFetchFaviconsAggressively,
            )
        }
        lastMainWebViewConfig = desiredConfig
    }

    private fun initializeWebViewSlot(
        slot: ManagedWebViewPort<D>,
        target: WebViewTarget,
        config: CoreWebViewConfig,
    ) {
        val deps = currentDependencies ?: obtainDependenciesFor(
            sandboxId = config.sandboxId,
            isEphemeral = config.isEphemeralContainer,
        ).also { currentDependencies = it }
        slot.setSpecialUrlHandlers(buildSpecialUrlHandlers())
        slot.setFindListener { activeMatchOrdinal, numberOfMatches, isDoneCounting ->
            sink.onFindResults(
                target = target,
                activeMatchOrdinal = activeMatchOrdinal,
                numberOfMatches = numberOfMatches,
                isDoneCounting = isDoneCounting,
            )
        }
        slot.setOnWebHitTestLongPressListener { hitTarget ->
            sink.onWebHitTestLongPress(hitTarget)
        }
        slot.initialize(
            deps = deps,
            config = config,
            sink = createSlotSink(target = target, slot = slot),
        )
    }

    private fun buildSpecialUrlHandlers(): List<SpecialUrlHandler> = listOf(
        SpecialUrlHandler(
            id = USERSCRIPT_HANDLER_ID,
            matches = BrowserActivityPolicy::isUserScriptUrl,
            onHandle = { url ->
                if (isIncognitoProcess) {
                    sink.onUserscriptIncognitoBlocked()
                } else {
                    sink.onSpecialUserScriptUrl(url)
                }
            },
        ),
    )

    private fun createSlotSink(
        target: WebViewTarget,
        slot: ManagedWebViewPort<D>,
    ): WebViewSlotSink = object : WebViewSlotSink {
        override fun onPageStarted(url: String) {
            sink.onPageStarted(
                target = target,
                url = url,
                canGoBack = slot.canGoBack(),
                canGoForward = slot.canGoForward(),
            )
        }

        override fun onPageCommitVisible(url: String) {
            sink.onPageCommitVisible(
                target = target,
                url = url,
                canGoBack = slot.canGoBack(),
                canGoForward = slot.canGoForward(),
            )
        }

        override fun onPageFinished(url: String, title: String?) {
            sink.onPageFinished(
                target = target,
                url = url,
                title = title,
                canGoBack = slot.canGoBack(),
                canGoForward = slot.canGoForward(),
            )
        }

        override fun onVisitedHistoryUpdated(url: String, title: String?) {
            sink.onVisitedHistoryUpdated(
                target = target,
                url = url,
                title = title,
                canGoBack = slot.canGoBack(),
                canGoForward = slot.canGoForward(),
            )
        }

        override fun onProgressChanged(progress: Int) {
            sink.onProgressChanged(target, progress)
        }

        override fun onTitleChanged(title: String?) {
            sink.onTitleChanged(target, title)
        }

        override fun onResourceBlocked(url: String) {
            sink.onResourceBlocked()
        }

        override fun onPageBlocked(url: String, reason: PageBlockReason) {
            sink.onPageBlocked(target, url, reason)
        }

        override fun onNavigationError(error: WebNavigationError) {
            sink.onNavigationError(target, error)
        }

        override fun onRenderProcessGone(
            didCrash: Boolean,
            failingUrl: String?,
            reloadAction: () -> Unit,
        ) {
            sink.onRenderProcessGone(target, didCrash, failingUrl, reloadAction)
        }

        override fun onSslError(info: SslCertificateInfo, respond: (SslErrorAction) -> Unit) {
            sink.onSslError(target, info, respond)
        }

        override fun onHttpAuthRequest(
            challenge: HttpAuthChallenge,
            proceed: (user: String, pass: String) -> Unit,
            cancel: () -> Unit,
        ) {
            sink.onHttpAuthRequest(target, challenge, proceed, cancel)
        }

        override fun onRequestPermission(
            category: PermissionCategory,
            resources: Array<String>,
            onDecision: (granted: Boolean) -> Unit,
        ) {
            sink.onRequestPermission(target, category, resources, onDecision)
        }

        override fun onPermissionDenied(category: PermissionCategory) {
            sink.onPermissionDenied(category)
        }

        override fun onRequestFileChooser(request: Any) {
            launchFileChooserForTarget(target, request)
        }

        override fun onOpenExternalHttpUrl(url: String): Boolean = sink.onOpenExternalHttpUrl(url)

        override fun onCreatePopupWindow(isUserGesture: Boolean, attachPopupTransport: () -> Boolean): Boolean =
            if (target == WebViewTarget.MAIN) {
                openPopupWindow(isUserGesture, attachPopupTransport)
            } else {
                false
            }

        override fun onClosePopupWindow() {
            if (target == WebViewTarget.POPUP) {
                sink.onClosePopupWindow()
            }
        }

        override fun onShowFullScreen(customView: Any, hideCallback: () -> Unit) {
            showHtml5FullScreenUi(target, customView, hideCallback)
        }

        override fun onHideFullScreen() {
            if (activeCustomViewTarget == null || activeCustomViewTarget == target) {
                exitHtml5FullScreenUi(notifyWebKitCallback = false)
            }
            sink.onHideFullScreen(target)
        }

        override fun onDownloadRequested(
            request: DownloadRequest,
            confirmHttpDownload: (filename: String, mimeType: String) -> Unit,
        ) {
            sink.onDownloadRequested(target, request, confirmHttpDownload)
        }

        override fun onDownloadCompleted(event: DownloadCompletionEvent) {
            sink.onDownloadCompleted(event)
        }

        override fun onPageMetadataExtracted(event: WebViewPageMetadataEvent) {
            sink.onPageMetadataExtracted(target, event)
        }

        override fun onEffectiveUserAgentChanged(source: EffectiveUserAgentSource) {
            sink.onEffectiveUserAgentChanged(target, source)
        }

        override fun onRouteToSandbox(url: String, targetSandboxId: SandboxId, matchedPattern: String) {
            sink.onRouteToSandbox(url, targetSandboxId, matchedPattern)
        }

        override fun onRouteToIncognito(url: String) {
            sink.onRouteToIncognito(url)
        }
    }

    private companion object {
        const val MAIN_WEBVIEW_TAG: String = "browser_main"
        const val POPUP_WEBVIEW_TAG: String = "browser_popup"
        const val USERSCRIPT_HANDLER_ID: String = "userscript"
    }
}
