package ai.id.vasperalabs.litebox.browser

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import android.os.CancellationSignal
import android.os.Message
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.webkit.WebChromeClient
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.core.view.isVisible
import ai.id.vasperalabs.litebox.BrowserActivity
import ai.id.vasperalabs.litebox.core.model.CoreWebViewSettings
import ai.id.vasperalabs.litebox.core.model.EffectiveUserAgentSource
import ai.id.vasperalabs.litebox.core.model.OutboundContainmentMode
import ai.id.vasperalabs.litebox.core.model.PermissionCategory
import ai.id.vasperalabs.litebox.core.model.Permissions
import ai.id.vasperalabs.litebox.core.model.SandboxAuthTimeout
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.webview.AndroidWebViewProfileStoreOps
import ai.id.vasperalabs.litebox.core.webview.CoreWebView
import ai.id.vasperalabs.litebox.core.webview.CoreWebViewConfig
import ai.id.vasperalabs.litebox.core.webview.DownloadCompletionEvent
import ai.id.vasperalabs.litebox.core.webview.DownloadRequest
import ai.id.vasperalabs.litebox.core.webview.HttpAuthChallenge
import ai.id.vasperalabs.litebox.core.webview.PageBlockReason
import ai.id.vasperalabs.litebox.core.webview.SpecialUrlHandler
import ai.id.vasperalabs.litebox.core.webview.SslCertificateInfo
import ai.id.vasperalabs.litebox.core.webview.SslErrorAction
import ai.id.vasperalabs.litebox.core.webview.SslOverrideRepository
import ai.id.vasperalabs.litebox.core.webview.WebHitTestTarget
import ai.id.vasperalabs.litebox.core.webview.WebNavigationError
import ai.id.vasperalabs.litebox.core.webview.WebViewDependencies
import ai.id.vasperalabs.litebox.core.webview.WebViewHostCallbacks
import ai.id.vasperalabs.litebox.core.webview.WebViewPageMetadataEvent
import ai.id.vasperalabs.litebox.di.LiteBoxAppContainer
import ai.id.vasperalabs.litebox.feature.browser.BrowserToastKey
import ai.id.vasperalabs.litebox.feature.browser.BrowserUiState
import ai.id.vasperalabs.litebox.feature.browser.BrowserViewModel
import ai.id.vasperalabs.litebox.feature.browser.WebViewTarget
import ai.id.vasperalabs.litebox.routing.BiometricAuthOutcome
import ai.id.vasperalabs.litebox.routing.SandboxAuthSessionManager
import ai.id.vasperalabs.litebox.routing.SandboxBiometricAuthenticator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import uniffi.litebox_core.UserScriptRecord
import uniffi.litebox_core.UserScriptRunAt

internal class AndroidBiometricAuthPort(
    private val authenticator: SandboxBiometricAuthenticator,
) : BiometricAuthPort {
    override fun canAuthenticate(): Boolean = authenticator.canAuthenticate()

    override fun authenticate(
        title: String,
        subtitle: String,
        onOutcome: (BiometricAuthOutcome) -> Unit,
    ): () -> Unit {
        val signal = CancellationSignal()
        authenticator.authenticate(
            title = title,
            subtitle = subtitle,
            cancellationSignal = signal,
            onOutcome = onOutcome,
        )
        return { signal.cancel() }
    }
}

internal class AndroidWindowSecureFlagPort(
    private val window: Window,
) : WindowSecureFlagPort {
    override fun applyInitialFlagSecure() {
        window.setFlags(
            WindowManager.LayoutParams.FLAG_SECURE,
            WindowManager.LayoutParams.FLAG_SECURE,
        )
    }

    override fun setFlagSecure(enabled: Boolean) {
        if (enabled) {
            window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
        }
    }
}

internal class AndroidSandboxAuthSessionPort(
    private val sessionManager: SandboxAuthSessionManager,
) : SandboxAuthSessionPort {
    override fun isUnlocked(sandboxId: SandboxId, timeout: SandboxAuthTimeout): Boolean =
        sessionManager.isUnlocked(sandboxId = sandboxId, timeout = timeout)

    override fun peekForegroundUnlock(
        sandboxId: SandboxId,
        requireAuth: Boolean,
        timeout: SandboxAuthTimeout,
    ): Boolean = sessionManager.peekForegroundUnlock(
        sandboxId = sandboxId,
        requireAuth = requireAuth,
        timeout = timeout,
    )

    override fun recordForegrounded(
        sandboxId: SandboxId,
        requireAuth: Boolean,
        timeout: SandboxAuthTimeout,
    ): Boolean = sessionManager.recordForegrounded(
        sandboxId = sandboxId,
        requireAuth = requireAuth,
        timeout = timeout,
    )

    override fun recordBackgrounded(
        sandboxId: SandboxId,
        timeout: SandboxAuthTimeout,
        isChangingConfigurations: Boolean,
        isSystemPromptActive: Boolean,
    ) {
        sessionManager.recordBackgrounded(
            sandboxId = sandboxId,
            timeout = timeout,
            isChangingConfigurations = isChangingConfigurations,
            isSystemPromptActive = isSystemPromptActive,
        )
    }

    override fun markUnlocked(sandboxId: SandboxId) {
        sessionManager.markUnlocked(sandboxId)
    }

    override fun markLocked(sandboxId: SandboxId) {
        sessionManager.markLocked(sandboxId)
    }

    override fun setSystemPromptActive(sandboxId: SandboxId, active: Boolean) {
        sessionManager.setSystemPromptActive(sandboxId, active)
    }
}

internal class AndroidBiometricLockSink(
    private val browserViewModel: BrowserViewModel,
) : BiometricLockSink {
    override fun setSandboxLocked(locked: Boolean) {
        browserViewModel.setSandboxLocked(locked)
    }

    override fun onBiometricUnlockSucceeded() {
        browserViewModel.onBiometricUnlockSucceeded()
    }

    override fun onBiometricHardwareUnavailable() {
        browserViewModel.onBiometricHardwareUnavailable()
    }

    override fun onBiometricHardwareAvailable() {
        browserViewModel.onBiometricHardwareAvailable()
    }
}

internal class AndroidManagedWebViewPort(
    private val webView: CoreWebView,
    private val popupWebViewProvider: () -> CoreWebView,
) : ManagedWebViewPort<WebViewDependencies> {
    override fun canGoBack(): Boolean = webView.canGoBack()
    override fun canGoForward(): Boolean = webView.canGoForward()
    override fun getWebViewScrollY(): Int = webView.getWebViewScrollY()
    override fun setSpecialUrlHandlers(handlers: List<SpecialUrlHandler>) {
        webView.setSpecialUrlHandlers(handlers)
    }

    override fun setFindListener(listener: (Int, Int, Boolean) -> Unit) {
        webView.setFindListener(listener)
    }

    override fun setOnWebHitTestLongPressListener(listener: (WebHitTestTarget) -> Unit) {
        webView.setOnWebHitTestLongPressListener(listener)
    }

    override fun initialize(
        deps: WebViewDependencies,
        config: CoreWebViewConfig,
        sink: WebViewSlotSink,
    ) {
        webView.initialize(
            deps = deps,
            config = config,
            callbacks = object : WebViewHostCallbacks {
                override fun onPageStarted(url: String) = sink.onPageStarted(url)
                override fun onPageCommitVisible(url: String) = sink.onPageCommitVisible(url)
                override fun onPageFinished(url: String, title: String?) = sink.onPageFinished(url, title)
                override fun onVisitedHistoryUpdated(url: String, title: String?) =
                    sink.onVisitedHistoryUpdated(url, title)

                override fun onProgressChanged(progress: Int) = sink.onProgressChanged(progress)
                override fun onTitleChanged(title: String?) = sink.onTitleChanged(title)
                override fun onResourceBlocked(url: String) = sink.onResourceBlocked(url)
                override fun onPageBlocked(url: String, reason: PageBlockReason) = sink.onPageBlocked(url, reason)
                override fun onNavigationError(error: WebNavigationError) = sink.onNavigationError(error)
                override fun onRenderProcessGone(
                    didCrash: Boolean,
                    failingUrl: String?,
                    reloadAction: () -> Unit,
                ) = sink.onRenderProcessGone(didCrash, failingUrl, reloadAction)

                override fun onSslError(info: SslCertificateInfo, respond: (SslErrorAction) -> Unit) =
                    sink.onSslError(info, respond)

                override fun onHttpAuthRequest(
                    challenge: HttpAuthChallenge,
                    proceed: (user: String, pass: String) -> Unit,
                    cancel: () -> Unit,
                ) = sink.onHttpAuthRequest(challenge, proceed, cancel)

                override fun onRequestPermission(
                    category: PermissionCategory,
                    resources: Array<String>,
                    onDecision: (granted: Boolean) -> Unit,
                ) = sink.onRequestPermission(category, resources, onDecision)

                override fun onPermissionDenied(category: PermissionCategory) = sink.onPermissionDenied(category)
                override fun onRequestStartActivityForResult(intent: Intent) = sink.onRequestFileChooser(intent)
                override fun onOpenExternalHttpUrl(url: String): Boolean = sink.onOpenExternalHttpUrl(url)
                override fun onCreatePopupWindow(isUserGesture: Boolean, resultMsg: Message): Boolean =
                    sink.onCreatePopupWindow(isUserGesture) {
                        popupWebViewProvider().attachToPopupTransport(resultMsg)
                    }

                override fun onClosePopupWindow() = sink.onClosePopupWindow()
                override fun onShowFullScreen(view: View, callback: WebChromeClient.CustomViewCallback) =
                    sink.onShowFullScreen(view) { callback.onCustomViewHidden() }

                override fun onHideFullScreen() = sink.onHideFullScreen()
                override fun onDownloadRequested(
                    request: DownloadRequest,
                    confirmHttpDownload: (filename: String, mimeType: String) -> Unit,
                ) = sink.onDownloadRequested(request, confirmHttpDownload)

                override fun onDownloadCompleted(event: DownloadCompletionEvent) = sink.onDownloadCompleted(event)
                override fun onPageMetadataExtracted(event: WebViewPageMetadataEvent) =
                    sink.onPageMetadataExtracted(event)

                override fun onEffectiveUserAgentChanged(source: EffectiveUserAgentSource) =
                    sink.onEffectiveUserAgentChanged(source)

                override fun onRouteToSandbox(url: String, targetSandboxId: SandboxId, matchedPattern: String) =
                    sink.onRouteToSandbox(url, targetSandboxId, matchedPattern)

                override fun onRouteToIncognito(url: String) = sink.onRouteToIncognito(url)
            },
        )
    }

    override fun loadInput(url: String) = webView.loadInput(url)
    override fun goBack() = webView.goBack()
    override fun goForward() = webView.goForward()
    override fun reload() = webView.reload()
    override fun stopLoading() = webView.stopLoading()
    override fun applySettings(settings: CoreWebViewSettings, reload: Boolean) =
        webView.applySettings(settings, reload)

    override fun updateLivePolicyConfig(
        outboundContainmentMode: OutboundContainmentMode,
        primaryHostEtldPlusOne: String?,
        shouldFetchFaviconsAggressively: Boolean,
    ) {
        webView.updateLivePolicyConfig(
            outboundContainmentMode = outboundContainmentMode,
            primaryHostEtldPlusOne = primaryHostEtldPlusOne,
            shouldFetchFaviconsAggressively = shouldFetchFaviconsAggressively,
        )
    }

    override fun updatePermissions(permissions: Permissions) = webView.updatePermissions(permissions)
    override fun setUserScripts(records: List<UserScriptRecord>) = webView.setUserScripts(records)
    override fun runUserScripts(runAt: UserScriptRunAt, url: String) = webView.runUserScripts(runAt, url)
    override fun findAllAsync(query: String) = webView.findAllAsync(query)
    override fun findNext(forward: Boolean) = webView.findNext(forward)
    override fun clearMatches() = webView.clearMatches()
    override fun retryFailedNavigation() = webView.retryFailedNavigation()
    override fun printCurrentPage(fallbackTitle: String) = webView.printCurrentPage(fallbackTitle)
    override fun triggerDownloadUrl(url: String, mimeType: String?) = webView.triggerDownloadUrl(url, mimeType)
    override fun onHostResume() = webView.onHostResume()
    override fun onHostPause() = webView.onHostPause()
    override fun onFileChooserActivityResult(resultCode: Int, data: Any?) =
        webView.onFileChooserActivityResult(resultCode, data as? Intent)

    override fun saveStateInto(target: Any): Boolean = webView.saveState(target as Bundle)
    override fun restoreStateFrom(source: Any): Boolean = webView.restoreState(source as Bundle)
    override fun wipeActiveProfileSessionSync(wipeContainerDiskAndSsl: Boolean) =
        webView.wipeActiveProfileSessionSync(wipeContainerDiskAndSsl)

    override fun destroyWebView(
        clearIncognitoStorage: Boolean,
        clearEphemeralStorage: Boolean,
        isContainerStillInactive: () -> Boolean,
    ) {
        webView.destroyWebView(
            clearIncognitoStorage = clearIncognitoStorage,
            clearEphemeralStorage = clearEphemeralStorage,
            isContainerStillInactive = isContainerStillInactive,
        )
    }
}

internal class AndroidFullScreenContainerPort(
    private val container: FrameLayout,
) : FullScreenContainerPort {
    override fun showCustomView(view: Any) {
        val androidView = view as View
        container.setBackgroundColor(Color.BLACK)
        container.removeAllViews()
        (androidView.parent as? ViewGroup)?.removeView(androidView)
        container.addView(
            androidView,
            FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT,
            ),
        )
        container.isVisible = true
    }

    override fun removeCustomView(view: Any) {
        container.removeView(view as View)
    }

    override fun clearAndHide() {
        container.removeAllViews()
        container.isVisible = false
    }
}

internal class AndroidPopupContainerPort(
    private val popupContainer: View,
) : PopupContainerPort {
    override var isVisible: Boolean
        get() = popupContainer.isVisible
        set(value) {
            popupContainer.isVisible = value
        }
}

internal class AndroidBrowserWebViewSink(
    private val activity: ComponentActivity,
    private val scope: CoroutineScope,
    private val appContainer: LiteBoxAppContainer,
    private val browserViewModel: BrowserViewModel,
    private val biometricCoordinator: BrowserBiometricCoordinator,
    private val effectsHandlerProvider: () -> BrowserActivityEffectsHandler,
) : BrowserWebViewSink {
    override fun currentState(): BrowserUiState = browserViewModel.state.value

    override fun isEffectivelyLocked(state: BrowserUiState): Boolean =
        biometricCoordinator.isEffectivelyLocked(state)

    override fun onClosePopupWindow() = browserViewModel.onClosePopupWindow()
    override fun onCreatePopupWindow() = browserViewModel.onCreatePopupWindow()
    override fun onFindResults(
        target: WebViewTarget,
        activeMatchOrdinal: Int,
        numberOfMatches: Int,
        isDoneCounting: Boolean,
    ) = browserViewModel.onFindResults(target, activeMatchOrdinal, numberOfMatches, isDoneCounting)

    override fun onWebHitTestLongPress(hitTarget: WebHitTestTarget) =
        browserViewModel.onWebHitTestLongPress(hitTarget)

    override fun onSpecialUserScriptUrl(url: String) = browserViewModel.onSpecialUserScriptUrl(url)
    override fun onUserscriptIncognitoBlocked() {
        BrowserToastStrings.showToast(activity, BrowserToastKey.USERSCRIPT_INCOGNITO_DISABLED)
    }

    override fun onPageStarted(
        target: WebViewTarget,
        url: String,
        canGoBack: Boolean,
        canGoForward: Boolean,
    ) = browserViewModel.onPageStarted(target, url, canGoBack, canGoForward)

    override fun onPageCommitVisible(
        target: WebViewTarget,
        url: String,
        canGoBack: Boolean,
        canGoForward: Boolean,
    ) = browserViewModel.onPageCommitVisible(target, url, canGoBack, canGoForward)

    override fun onPageFinished(
        target: WebViewTarget,
        url: String,
        title: String?,
        canGoBack: Boolean,
        canGoForward: Boolean,
    ) = browserViewModel.onPageFinished(target, url, title, canGoBack, canGoForward)

    override fun onVisitedHistoryUpdated(
        target: WebViewTarget,
        url: String,
        title: String?,
        canGoBack: Boolean,
        canGoForward: Boolean,
    ) = browserViewModel.onVisitedHistoryUpdated(target, url, title, canGoBack, canGoForward)

    override fun onProgressChanged(target: WebViewTarget, progress: Int) =
        browserViewModel.onProgressChanged(target, progress)

    override fun onTitleChanged(target: WebViewTarget, title: String?) =
        browserViewModel.onTitleChanged(target, title)

    override fun onResourceBlocked() = browserViewModel.onResourceBlocked()
    override fun onPageBlocked(target: WebViewTarget, url: String, reason: PageBlockReason) =
        browserViewModel.onPageBlocked(target, url, reason)

    override fun onNavigationError(target: WebViewTarget, error: WebNavigationError) =
        browserViewModel.onNavigationError(target, error)

    override fun onRenderProcessGone(
        target: WebViewTarget,
        didCrash: Boolean,
        failingUrl: String?,
        reloadAction: () -> Unit,
    ) = browserViewModel.onRenderProcessGone(target, didCrash, failingUrl, reloadAction)

    override fun onSslError(target: WebViewTarget, info: SslCertificateInfo, respond: (SslErrorAction) -> Unit) =
        browserViewModel.onSslError(target, info, respond)

    override fun onHttpAuthRequest(
        target: WebViewTarget,
        challenge: HttpAuthChallenge,
        proceed: (String, String) -> Unit,
        cancel: () -> Unit,
    ) = browserViewModel.onHttpAuthRequest(target, challenge, proceed, cancel)

    override fun onRequestPermission(
        target: WebViewTarget,
        category: PermissionCategory,
        resources: Array<String>,
        onDecision: (Boolean) -> Unit,
    ) = browserViewModel.onRequestPermission(target, category, resources, onDecision)

    override fun onPermissionDenied(category: PermissionCategory) =
        browserViewModel.onPermissionDenied(category)

    override fun onShowFullScreen(target: WebViewTarget) = browserViewModel.onShowFullScreen(target)
    override fun onHideFullScreen(target: WebViewTarget) = browserViewModel.onHideFullScreen(target)
    override fun onDownloadRequested(
        target: WebViewTarget,
        request: DownloadRequest,
        confirmHttpDownload: (String, String) -> Unit,
    ) = browserViewModel.onDownloadRequested(target, request, confirmHttpDownload)

    override fun onDownloadCompleted(event: DownloadCompletionEvent) =
        browserViewModel.onDownloadCompleted(event)

    override fun onPageMetadataExtracted(target: WebViewTarget, event: WebViewPageMetadataEvent) =
        browserViewModel.onPageMetadataExtracted(target, event)

    override fun onEffectiveUserAgentChanged(target: WebViewTarget, source: EffectiveUserAgentSource) =
        browserViewModel.onEffectiveUserAgentChanged(target, source)

    override fun onOpenExternalHttpUrl(url: String): Boolean {
        effectsHandlerProvider().openExternalBrowser(url)
        return true
    }

    override fun onRouteToSandbox(url: String, targetSandboxId: SandboxId, matchedPattern: String) {
        scope.launch {
            try {
                appContainer.createActivityRouter(activity).routeLaunchRequest(
                    ai.id.vasperalabs.litebox.core.model.LiteAppLaunchRequest(
                        url = url,
                        destination = ai.id.vasperalabs.litebox.core.model.BrowserDestination.WEB,
                        sandboxIdOverride = targetSandboxId.routeKey,
                    ),
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Best-effort cross-container handoff guard.
            }
        }
    }

    override fun onRouteToIncognito(url: String) {
        scope.launch {
            try {
                appContainer.createActivityRouter(activity).routeLaunchRequest(
                    ai.id.vasperalabs.litebox.core.model.LiteAppLaunchRequest(
                        url = url,
                        destination = ai.id.vasperalabs.litebox.core.model.BrowserDestination.WEB,
                        forceIncognito = true,
                    ),
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Best-effort outbound incognito containment guard.
            }
        }
    }

    override fun onFileChooserInFlightChanged(active: Boolean) {
        biometricCoordinator.setFileChooserInFlight(active, browserViewModel.state.value)
    }

    override fun onUninitializedDestroyCleanup(
        sandboxId: SandboxId,
        clearIncognitoStorage: Boolean,
        clearEphemeralStorage: Boolean,
    ) {
        val appContext = activity.applicationContext ?: activity
        BrowserActivityPolicy.executeUninitializedDestroyCleanup(
            mainWebViewInitialized = false,
            clearIncognitoStorage = clearIncognitoStorage,
            clearEphemeralStorage = clearEphemeralStorage,
            effectiveSandboxId = sandboxId,
            storeOps = AndroidWebViewProfileStoreOps(),
            dataDir = appContext.dataDir,
            cacheDir = appContext.cacheDir,
            sslOverrides = object : SslOverrideRepository {
                override suspend fun isAllowed(host: String, spkiSha256Hex: String, nowMs: Long) = false
                override suspend fun grantOverride(
                    host: String,
                    spkiSha256Hex: String,
                    ttlSeconds: Long,
                    nowMs: Long,
                ) = Unit

                override suspend fun clearForSandbox(sandboxId: SandboxId) {
                    BrowserActivityPolicy.clearUninitializedEphemeralSslOverridesWithBarriers(
                        sandboxId = sandboxId,
                        awaitStartupCleanup = appContainer::awaitStartupEphemeralSslCleanup,
                        migrateV2IfNeeded = appContainer.storageV2Migrator::migrateIfNeeded,
                        clearForSandbox = appContainer.sslOverrideRepositoryStore::clearForSandbox,
                    )
                }
            },
            isContainerStillInactive = { BrowserActivity.activeHostCountFor(sandboxId) <= 0 },
        )
    }

    override fun onUninitializedEphemeralWipeFallback(sandboxId: SandboxId) {
        effectsHandlerProvider().launchUninitializedEphemeralWipeFallback(sandboxId)
    }
}
