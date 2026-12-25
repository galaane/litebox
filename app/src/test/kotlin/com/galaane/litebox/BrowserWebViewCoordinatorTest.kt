package com.galaane.litebox

import android.app.Activity
import com.galaane.litebox.browser.BrowserWebViewCoordinator
import com.galaane.litebox.browser.BrowserWebViewSink
import com.galaane.litebox.browser.FileChooserPort
import com.galaane.litebox.browser.FullScreenContainerPort
import com.galaane.litebox.browser.ManagedWebViewPort
import com.galaane.litebox.browser.PopupContainerPort
import com.galaane.litebox.browser.WebViewSlotSink
import com.galaane.litebox.core.model.CoreWebViewSettings
import com.galaane.litebox.core.model.EffectiveUserAgentSource
import com.galaane.litebox.core.model.OutboundContainmentMode
import com.galaane.litebox.core.model.PermissionCategory
import com.galaane.litebox.core.model.Permissions
import com.galaane.litebox.core.model.Sandbox
import com.galaane.litebox.core.model.SandboxId
import com.galaane.litebox.core.model.SandboxPolicy
import com.galaane.litebox.core.webview.CoreWebViewConfig
import com.galaane.litebox.core.webview.DownloadCompletionEvent
import com.galaane.litebox.core.webview.DownloadRequest
import com.galaane.litebox.core.webview.HttpAuthChallenge
import com.galaane.litebox.core.webview.PageBlockReason
import com.galaane.litebox.core.webview.SpecialUrlHandler
import com.galaane.litebox.core.webview.SslCertificateInfo
import com.galaane.litebox.core.webview.SslErrorAction
import com.galaane.litebox.core.webview.WebHitTestTarget
import com.galaane.litebox.core.webview.WebNavigationError
import com.galaane.litebox.core.webview.WebViewPageMetadataEvent
import com.galaane.litebox.feature.browser.BrowserUiState
import com.galaane.litebox.feature.browser.WebSurfaceUiState
import com.galaane.litebox.feature.browser.WebViewTarget
import com.galaane.litebox.feature.browser.navigation.BrowserRoute
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.litebox_core.UserScriptRecord
import uniffi.litebox_core.UserScriptRunAt

class BrowserWebViewCoordinatorTest {
    private val defaultId = SandboxId.BuiltIn(Sandbox.DEFAULT)
    private val customWorkId = SandboxId.CustomProfile("profile.work-1")

    @Test
    fun ensureMainWebViewInitialized_handlesColdInitInPlaceUpdateAndRebind() {
        val mainSlot = FakeManagedWebViewPort()
        val popupSlot = FakeManagedWebViewPort()
        val popupContainer = FakePopupContainerPort()
        val sink = FakeBrowserWebViewSink(
            BrowserUiState(
                isInitialized = true,
                sandboxId = defaultId,
                sandboxPolicy = SandboxPolicy(sandboxId = defaultId),
                currentRoute = BrowserRoute.Web,
                main = WebSurfaceUiState(url = "https://example.org"),
            ),
        )
        val coordinator = createCoordinator(
            mainSlot = mainSlot,
            popupSlot = popupSlot,
            popupContainer = popupContainer,
            sink = sink,
        )
        coordinator.setPendingRestoredState("saved-bundle", "https://example.org")

        val reloadedCold = coordinator.ensureMainWebViewInitialized(reloadOnRebind = true)
        assertFalse(reloadedCold)
        assertTrue(coordinator.mainWebViewInitialized)
        assertEquals(1, mainSlot.initializeCount)
        assertEquals("saved-bundle", mainSlot.restoredStates.single())
        assertEquals("https://example.org", coordinator.consumeRestoredWebStateUrl())
        assertNull(coordinator.consumeRestoredWebStateUrl())

        // Same sandbox & ephemeral policy updates in-place without reinitializing.
        sink.state = sink.state.copy(
            sandboxPolicy = SandboxPolicy(
                sandboxId = defaultId,
                outboundMode = OutboundContainmentMode.BLOCK,
            ),
        )
        assertFalse(coordinator.ensureMainWebViewInitialized(reloadOnRebind = true))
        assertEquals(1, mainSlot.initializeCount)
        assertEquals(1, mainSlot.livePolicyUpdates.size)

        // Switching to a CustomProfile triggers REBIND_AND_RELOAD and closes open popup first.
        coordinator.openPopupWindow(isUserGesture = true, attachTransport = { true })
        assertTrue(coordinator.popupInitialized)
        sink.state = sink.state.copy(
            sandboxId = customWorkId,
            sandboxPolicy = SandboxPolicy(sandboxId = customWorkId),
        )
        val reloadedOnRebind = coordinator.ensureMainWebViewInitialized(reloadOnRebind = true)
        assertTrue(reloadedOnRebind)
        assertFalse(coordinator.popupInitialized)
        assertEquals(2, mainSlot.initializeCount)
        assertEquals(listOf("https://example.org"), mainSlot.loadedUrls)
    }

    @Test
    fun ensureMainWebViewReadyForOmnibox_reinitializesWhenUnderlyingWebViewDestroyed() {
        val mainSlot = FakeManagedWebViewPort()
        val sink = FakeBrowserWebViewSink(
            BrowserUiState(
                isInitialized = true,
                sandboxId = defaultId,
                sandboxPolicy = SandboxPolicy(sandboxId = defaultId),
                currentRoute = BrowserRoute.Web,
                main = WebSurfaceUiState(url = "https://example.org"),
            ),
        )
        val coordinator = createCoordinator(mainSlot = mainSlot, sink = sink)
        coordinator.ensureMainWebViewInitialized(reloadOnRebind = false)
        assertEquals(1, mainSlot.initializeCount)

        // Simulate renderer crash destroying trackedWebView while coordinator still thinks it's initialized.
        mainSlot.isLive = false
        coordinator.ensureMainWebViewReadyForOmnibox()
        assertEquals(2, mainSlot.initializeCount)
        assertTrue(mainSlot.isLive)
    }

    @Test
    fun openAndClosePopupWindow_neverWipesSharedContainerStorage() {
        val mainSlot = FakeManagedWebViewPort()
        val popupSlot = FakeManagedWebViewPort()
        val popupContainer = FakePopupContainerPort()
        val sink = FakeBrowserWebViewSink(
            BrowserUiState(
                isInitialized = true,
                sandboxId = SandboxId.BuiltIn(Sandbox.INCOGNITO),
                sandboxPolicy = SandboxPolicy(sandboxId = SandboxId.BuiltIn(Sandbox.INCOGNITO), ephemeral = true),
            ),
        )
        val coordinator = createCoordinator(
            isIncognitoProcess = true,
            mainSlot = mainSlot,
            popupSlot = popupSlot,
            popupContainer = popupContainer,
            sink = sink,
        )

        assertFalse(coordinator.openPopupWindow(isUserGesture = false, attachTransport = { true }))
        assertFalse(coordinator.openPopupWindow(isUserGesture = true, attachTransport = { false }))
        assertEquals(1, popupSlot.destroyCalls.size)
        assertFalse(popupSlot.destroyCalls.single().first)

        assertTrue(coordinator.openPopupWindow(isUserGesture = true, attachTransport = { true }))
        assertTrue(coordinator.popupInitialized)
        assertTrue(popupContainer.isVisible)

        coordinator.closePopupWindowUi()
        assertFalse(coordinator.popupInitialized)
        assertFalse(popupContainer.isVisible)
        assertEquals(false to false, popupSlot.destroyCalls.last())
    }

    @Test
    fun fileChooser_cancelsPreviousTargetBeforeStartingNewTargetAndRecoversOnThrow() {
        val mainSlot = FakeManagedWebViewPort()
        val popupSlot = FakeManagedWebViewPort()
        val fileChooser = FakeFileChooserPort()
        val sink = FakeBrowserWebViewSink(BrowserUiState(isInitialized = true, sandboxId = defaultId))
        val coordinator = createCoordinator(
            mainSlot = mainSlot,
            popupSlot = popupSlot,
            fileChooser = fileChooser,
            sink = sink,
        )

        coordinator.launchFileChooserForTarget(WebViewTarget.MAIN, "intent-main")
        assertEquals(listOf(true), sink.fileChooserStates)

        // Starting popup chooser cancels pending main chooser first.
        coordinator.launchFileChooserForTarget(WebViewTarget.POPUP, "intent-popup")
        assertEquals(listOf(Activity.RESULT_CANCELED to null), mainSlot.fileChooserResults)

        coordinator.onFileChooserActivityResult(Activity.RESULT_OK, "picked-uri")
        assertEquals(listOf(Activity.RESULT_OK to "picked-uri"), popupSlot.fileChooserResults)
        assertFalse(sink.fileChooserStates.last())

        fileChooser.shouldThrow = true
        coordinator.launchFileChooserForTarget(WebViewTarget.MAIN, "intent-fail")
        assertEquals(listOf(Activity.RESULT_CANCELED to null), mainSlot.fileChooserResults.drop(1))
        assertFalse(sink.fileChooserStates.last())
    }

    @Test
    fun fullscreenLifecycle_swapsCustomViewCallbacksAndCleansOnExit() {
        val fullScreen = FakeFullScreenContainerPort()
        val sink = FakeBrowserWebViewSink(BrowserUiState(isInitialized = true, sandboxId = defaultId))
        val coordinator = createCoordinator(
            fullScreenContainer = fullScreen,
            sink = sink,
        )
        var firstHiddenCalls = 0
        var secondHiddenCalls = 0

        coordinator.showHtml5FullScreenUi(WebViewTarget.MAIN, "video-1") { firstHiddenCalls++ }
        assertEquals(WebViewTarget.MAIN, coordinator.activeCustomViewTarget)
        assertEquals(listOf("video-1"), fullScreen.shownViews)

        coordinator.showHtml5FullScreenUi(WebViewTarget.POPUP, "video-2") { secondHiddenCalls++ }
        assertEquals(1, firstHiddenCalls)
        assertEquals(WebViewTarget.POPUP, coordinator.activeCustomViewTarget)

        coordinator.exitHtml5FullScreenUi(notifyWebKitCallback = true)
        assertEquals(1, secondHiddenCalls)
        assertNull(coordinator.activeCustomViewTarget)
        assertTrue(fullScreen.cleared)
    }

    @Test
    fun destroyAll_destroysPopupBeforeMainOrTriggersUninitializedCleanupFallback() {
        val destroyOrder = mutableListOf<String>()
        val mainSlot = FakeManagedWebViewPort(onDestroy = { destroyOrder += "main" })
        val popupSlot = FakeManagedWebViewPort(onDestroy = { destroyOrder += "popup" })
        val sink = FakeBrowserWebViewSink(
            BrowserUiState(
                isInitialized = true,
                sandboxId = defaultId,
                sandboxPolicy = SandboxPolicy(sandboxId = defaultId),
                currentRoute = BrowserRoute.Web,
            ),
        )
        val coordinator = createCoordinator(mainSlot = mainSlot, popupSlot = popupSlot, sink = sink)

        // Case 1: neither initialized -> fires uninitialized cleanup callback.
        coordinator.destroyAllOnActivityDestroy(
            effectiveSandboxId = customWorkId,
            clearIncognitoStorage = false,
            clearEphemeralStorage = true,
            isContainerStillInactive = { true },
        )
        assertEquals(listOf(customWorkId), sink.uninitializedCleanups)

        // Case 2: both initialized -> popup destroyed strictly before main; no uninitialized callback.
        sink.uninitializedCleanups.clear()
        coordinator.ensureMainWebViewInitialized(reloadOnRebind = false)
        coordinator.openPopupWindow(isUserGesture = true, attachTransport = { true })
        coordinator.destroyAllOnActivityDestroy(
            effectiveSandboxId = defaultId,
            clearIncognitoStorage = false,
            clearEphemeralStorage = true,
            isContainerStillInactive = { true },
        )
        assertEquals(listOf("popup", "main"), destroyOrder)
        assertTrue(sink.uninitializedCleanups.isEmpty())
    }

    @Test
    fun wipeActiveEphemeralSession_respectsInitializedVsFallbackPlans() {
        val mainSlot = FakeManagedWebViewPort()
        val popupSlot = FakeManagedWebViewPort()
        val sink = FakeBrowserWebViewSink(BrowserUiState(isInitialized = true, sandboxId = defaultId))
        val coordinator = createCoordinator(mainSlot = mainSlot, popupSlot = popupSlot, sink = sink)

        coordinator.wipeActiveEphemeralSession(customWorkId)
        assertEquals(listOf(customWorkId), sink.ephemeralWipeFallbacks)

        coordinator.ensureMainWebViewInitialized(reloadOnRebind = false)
        coordinator.openPopupWindow(isUserGesture = true, attachTransport = { true })
        coordinator.wipeActiveEphemeralSession(defaultId)

        assertEquals(listOf(false), popupSlot.wipeDiskAndSslFlags)
        assertEquals(listOf(true), mainSlot.wipeDiskAndSslFlags)
    }

    private fun createCoordinator(
        isIncognitoProcess: Boolean = false,
        mainSlot: FakeManagedWebViewPort = FakeManagedWebViewPort(),
        popupSlot: FakeManagedWebViewPort = FakeManagedWebViewPort(),
        fullScreenContainer: FakeFullScreenContainerPort = FakeFullScreenContainerPort(),
        popupContainer: FakePopupContainerPort = FakePopupContainerPort(),
        fileChooser: FakeFileChooserPort = FakeFileChooserPort(),
        sink: FakeBrowserWebViewSink = FakeBrowserWebViewSink(BrowserUiState()),
    ): BrowserWebViewCoordinator<Unit> = BrowserWebViewCoordinator(
        isIncognitoProcess = isIncognitoProcess,
        isDebugBuild = false,
        mainWebView = mainSlot,
        popupWebView = popupSlot,
        fullScreenContainer = fullScreenContainer,
        popupContainer = popupContainer,
        fileChooserPort = fileChooser,
        createDependencies = { _, _ -> },
        sink = sink,
        buildPopupConfigFn = { parent, tag -> parent.copy(tag = tag, supportsPopupWindows = false) },
    )

    private class FakeManagedWebViewPort(
        private val onDestroy: (() -> Unit)? = null,
    ) : ManagedWebViewPort<Unit> {
        var initializeCount = 0
        var isLive = true
        val loadedUrls = mutableListOf<String>()
        val loadedOmniboxInputs = mutableListOf<String>()
        val restoredStates = mutableListOf<Any>()
        val livePolicyUpdates = mutableListOf<OutboundContainmentMode>()
        val destroyCalls = mutableListOf<Pair<Boolean, Boolean>>()
        val fileChooserResults = mutableListOf<Pair<Int, Any?>>()
        val wipeDiskAndSslFlags = mutableListOf<Boolean>()

        override fun hasLiveWebView() = isLive
        override fun canGoBack() = false
        override fun canGoForward() = false
        override fun getWebViewScrollY() = 0
        override fun setSpecialUrlHandlers(handlers: List<SpecialUrlHandler>) = Unit
        override fun setFindListener(listener: (Int, Int, Boolean) -> Unit) = Unit
        override fun setOnWebHitTestLongPressListener(listener: (WebHitTestTarget) -> Unit) = Unit
        override fun initialize(deps: Unit, config: CoreWebViewConfig, sink: WebViewSlotSink) {
            initializeCount++
            isLive = true
        }
        override fun loadInput(url: String) {
            loadedUrls += url
        }
        override fun loadOmniboxInput(rawInput: String): com.galaane.litebox.core.webview.OmniboxLoadResult {
            loadedOmniboxInputs += rawInput
            return com.galaane.litebox.core.webview.OmniboxLoadResult.LOADED
        }
        override fun goBack() = Unit
        override fun goForward() = Unit
        override fun reload() = Unit
        override fun stopLoading() = Unit
        override fun applySettings(settings: CoreWebViewSettings, reload: Boolean) = Unit
        override fun updateLivePolicyConfig(
            outboundContainmentMode: OutboundContainmentMode,
            primaryHostEtldPlusOne: String?,
            shouldFetchFaviconsAggressively: Boolean,
        ) {
            livePolicyUpdates += outboundContainmentMode
        }
        override fun updatePermissions(permissions: Permissions) = Unit
        override fun setUserScripts(records: List<UserScriptRecord>) = Unit
        override fun runUserScripts(runAt: UserScriptRunAt, url: String) = Unit
        override fun findAllAsync(query: String) = Unit
        override fun findNext(forward: Boolean) = Unit
        override fun clearMatches() = Unit
        override fun retryFailedNavigation() = Unit
        override fun printCurrentPage(fallbackTitle: String) = Unit
        override fun triggerDownloadUrl(url: String, mimeType: String?) = Unit
        override fun onHostResume() = Unit
        override fun onHostPause() = Unit
        override fun onFileChooserActivityResult(resultCode: Int, data: Any?) {
            fileChooserResults += resultCode to data
        }
        override fun saveStateInto(target: Any) = true
        override fun restoreStateFrom(source: Any): Boolean {
            restoredStates += source
            return true
        }
        override fun wipeActiveProfileSessionSync(wipeContainerDiskAndSsl: Boolean) {
            wipeDiskAndSslFlags += wipeContainerDiskAndSsl
        }
        override fun destroyWebView(
            clearIncognitoStorage: Boolean,
            clearEphemeralStorage: Boolean,
            isContainerStillInactive: () -> Boolean,
        ) {
            destroyCalls += clearIncognitoStorage to clearEphemeralStorage
            onDestroy?.invoke()
        }
    }

    private class FakeFullScreenContainerPort : FullScreenContainerPort {
        val shownViews = mutableListOf<Any>()
        var cleared = false

        override fun showCustomView(view: Any) {
            shownViews += view
        }
        override fun removeCustomView(view: Any) = Unit
        override fun clearAndHide() {
            cleared = true
        }
    }

    private class FakePopupContainerPort : PopupContainerPort {
        override var isVisible: Boolean = false
    }

    private class FakeFileChooserPort : FileChooserPort {
        var shouldThrow = false
        override fun launch(request: Any) {
            if (shouldThrow) error("Activity not found")
        }
    }

    private class FakeBrowserWebViewSink(var state: BrowserUiState) : BrowserWebViewSink {
        val fileChooserStates = mutableListOf<Boolean>()
        val uninitializedCleanups = mutableListOf<SandboxId>()
        val ephemeralWipeFallbacks = mutableListOf<SandboxId>()

        override fun currentState(): BrowserUiState = state
        override fun isEffectivelyLocked(state: BrowserUiState): Boolean = state.isSandboxLocked
        override fun onClosePopupWindow() = Unit
        override fun onCreatePopupWindow() = Unit
        override fun onFindResults(target: WebViewTarget, activeMatchOrdinal: Int, numberOfMatches: Int, isDoneCounting: Boolean) = Unit
        override fun onWebHitTestLongPress(hitTarget: WebHitTestTarget) = Unit
        override fun onSpecialUserScriptUrl(url: String) = Unit
        override fun onUserscriptIncognitoBlocked() = Unit
        override fun onPageStarted(target: WebViewTarget, url: String, canGoBack: Boolean, canGoForward: Boolean) = Unit
        override fun onPageCommitVisible(target: WebViewTarget, url: String, canGoBack: Boolean, canGoForward: Boolean) = Unit
        override fun onPageFinished(target: WebViewTarget, url: String, title: String?, canGoBack: Boolean, canGoForward: Boolean) = Unit
        override fun onVisitedHistoryUpdated(target: WebViewTarget, url: String, title: String?, canGoBack: Boolean, canGoForward: Boolean) = Unit
        override fun onProgressChanged(target: WebViewTarget, progress: Int) = Unit
        override fun onTitleChanged(target: WebViewTarget, title: String?) = Unit
        override fun onResourceBlocked() = Unit
        override fun onPageBlocked(target: WebViewTarget, url: String, reason: PageBlockReason) = Unit
        override fun onNavigationError(target: WebViewTarget, error: WebNavigationError) = Unit
        override fun onRenderProcessGone(target: WebViewTarget, didCrash: Boolean, failingUrl: String?, reloadAction: () -> Unit) = Unit
        override fun onSslError(target: WebViewTarget, info: SslCertificateInfo, respond: (SslErrorAction) -> Unit) = Unit
        override fun onHttpAuthRequest(target: WebViewTarget, challenge: HttpAuthChallenge, proceed: (String, String) -> Unit, cancel: () -> Unit) = Unit
        override fun onRequestPermission(target: WebViewTarget, category: PermissionCategory, resources: Array<String>, onDecision: (Boolean) -> Unit) = Unit
        override fun onPermissionDenied(category: PermissionCategory) = Unit
        override fun onShowFullScreen(target: WebViewTarget) = Unit
        override fun onHideFullScreen(target: WebViewTarget) = Unit
        override fun onDownloadRequested(target: WebViewTarget, request: DownloadRequest, confirmHttpDownload: (String, String) -> Unit) = Unit
        override fun onDownloadCompleted(event: DownloadCompletionEvent) = Unit
        override fun onPageMetadataExtracted(target: WebViewTarget, event: WebViewPageMetadataEvent) = Unit
        override fun onEffectiveUserAgentChanged(target: WebViewTarget, source: EffectiveUserAgentSource) = Unit
        override fun onOpenExternalHttpUrl(url: String): Boolean = true
        override fun onRouteToSandbox(url: String, targetSandboxId: SandboxId, matchedPattern: String) = Unit
        override fun onRouteToIncognito(url: String) = Unit
        override fun onFileChooserInFlightChanged(active: Boolean) {
            fileChooserStates += active
        }
        override fun onUninitializedDestroyCleanup(sandboxId: SandboxId, clearIncognitoStorage: Boolean, clearEphemeralStorage: Boolean) {
            uninitializedCleanups += sandboxId
        }
        override fun onUninitializedEphemeralWipeFallback(sandboxId: SandboxId) {
            ephemeralWipeFallbacks += sandboxId
        }
    }
}
