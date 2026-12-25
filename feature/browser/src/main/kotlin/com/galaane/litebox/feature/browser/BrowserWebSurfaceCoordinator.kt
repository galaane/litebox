package com.galaane.litebox.feature.browser

import com.galaane.litebox.core.model.EffectiveUserAgentSource
import com.galaane.litebox.core.webview.ExternalIntentSanitizer
import com.galaane.litebox.core.webview.PageBlockReason
import com.galaane.litebox.core.webview.PageSourceProcessor
import com.galaane.litebox.core.webview.WebHitTestKind
import com.galaane.litebox.core.webview.WebHitTestTarget
import com.galaane.litebox.core.webview.WebNavigationError
import com.galaane.litebox.core.webview.WebViewPageMetadataEvent
import com.galaane.litebox.feature.browser.navigation.BrowserRoute
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import uniffi.litebox_core.ExtractedArticle

/**
 * Coordinates main and popup `CoreWebView` surface state, Find-in-Page, HTML5 fullscreen,
 * renderer crash recovery closures, effective UA attribution, and Reader eligibility tracking.
 */
internal class BrowserWebSurfaceCoordinator(
    private val defaultDispatcher: CoroutineDispatcher,
    private val ioDispatcher: CoroutineDispatcher,
    private val state: MutableStateFlow<BrowserUiState>,
    private val emitEffect: (BrowserEffect) -> Unit,
    private val showInteractiveDialog: (BrowserDialogState) -> Unit,
    private val cancelPendingForTarget: (WebViewTarget) -> Unit,
    private val recomputeMatchingPageScripts: (String) -> Unit,
    private val onMainUrlLoadStarted: () -> Unit,
) {
    private val readerEligibilityHelper by lazy {
        PageSourceProcessor(defaultDispatcher = defaultDispatcher, mainDispatcher = ioDispatcher)
    }

    @Volatile
    private var cachedReaderReadyArticle: ExtractedArticle? = null
    private var pendingMainCrashReload: (() -> Unit)? = null
    private var pendingPopupCrashReload: (() -> Unit)? = null
    private var html5FullscreenTarget: WebViewTarget? = null
    private var mainEffectiveUserAgentSource: EffectiveUserAgentSource = EffectiveUserAgentSource.BaseProfile
    private var popupEffectiveUserAgentSource: EffectiveUserAgentSource = EffectiveUserAgentSource.BaseProfile

    fun updateState(transform: (BrowserUiState) -> BrowserUiState) {
        state.update { current ->
            val next = transform(current)
            val url = next.displayedUrl
            val eligible = if (url == current.displayedUrl && next.isInitialized == current.isInitialized) {
                next.isCurrentUrlReaderEligible
            } else {
                isHttpOrHttps(url) && isReaderEligibleUrl(url)
            }
            if (eligible == next.isCurrentUrlReaderEligible) {
                next
            } else {
                next.copy(isCurrentUrlReaderEligible = eligible)
            }
        }
    }

    fun updateWebSurface(
        target: WebViewTarget,
        transform: (WebSurfaceUiState) -> WebSurfaceUiState,
    ) {
        updateState { current ->
            when (target) {
                WebViewTarget.MAIN -> current.copy(main = transform(current.main))
                WebViewTarget.POPUP -> {
                    val existingPopup = current.popup ?: return@updateState current
                    current.copy(popup = transform(existingPopup))
                }
            }
        }
    }

    fun isReaderEligibleUrl(url: String): Boolean =
        readerEligibilityHelper.isReaderEligibleUrl(url)

    fun currentReaderReadyArticle(): ExtractedArticle? = cachedReaderReadyArticle

    fun onPageStarted(
        target: WebViewTarget,
        url: String,
        canGoBack: Boolean? = null,
        canGoForward: Boolean? = null,
    ) {
        when (target) {
            WebViewTarget.MAIN -> pendingMainCrashReload = null
            WebViewTarget.POPUP -> pendingPopupCrashReload = null
        }
        updateWebSurface(target) { surface ->
            surface.copy(
                url = url,
                canGoBack = canGoBack ?: surface.canGoBack,
                canGoForward = canGoForward ?: surface.canGoForward,
                isLoading = true,
                progress = 0,
                errorOverlay = null,
                blockedReason = null,
                rendererCrash = null,
                hasLoadedAnyPage = true,
            )
        }
        if (target == WebViewTarget.MAIN) {
            cachedReaderReadyArticle = null
            state.update {
                it.copy(
                    blockedResourceCount = 0,
                    isReaderArticleReady = false,
                    discoveredPageMetadata = null,
                )
            }
        }
        if (target == state.value.activeTarget) {
            recomputeMatchingPageScripts(url)
        }
    }

    fun onPageCommitVisible(
        target: WebViewTarget,
        url: String,
        canGoBack: Boolean? = null,
        canGoForward: Boolean? = null,
    ) {
        updateWebSurface(target) { surface ->
            surface.copy(
                url = url.ifBlank { surface.url },
                canGoBack = canGoBack ?: surface.canGoBack,
                canGoForward = canGoForward ?: surface.canGoForward,
                errorOverlay = null,
                blockedReason = null,
                hasLoadedAnyPage = true,
            )
        }
    }

    fun onVisitedHistoryUpdated(
        target: WebViewTarget,
        url: String,
        title: String?,
        canGoBack: Boolean? = null,
        canGoForward: Boolean? = null,
    ) {
        val resolvedTitle = title?.trim()?.takeIf { it.isNotEmpty() }
        updateWebSurface(target) { surface ->
            surface.copy(
                url = url.ifBlank { surface.url },
                title = resolvedTitle ?: surface.title,
                canGoBack = canGoBack ?: surface.canGoBack,
                canGoForward = canGoForward ?: surface.canGoForward,
            )
        }
        if (target == state.value.activeTarget && url.isNotBlank()) {
            recomputeMatchingPageScripts(url)
        }
    }

    fun onPageFinished(
        target: WebViewTarget,
        url: String,
        title: String?,
        canGoBack: Boolean? = null,
        canGoForward: Boolean? = null,
    ) {
        val resolvedTitle = title?.trim()?.takeIf { it.isNotEmpty() }
        updateWebSurface(target) { surface ->
            surface.copy(
                url = url.ifBlank { surface.url },
                title = resolvedTitle ?: surface.title,
                canGoBack = canGoBack ?: surface.canGoBack,
                canGoForward = canGoForward ?: surface.canGoForward,
                isLoading = false,
                progress = 100,
                hasLoadedAnyPage = true,
            )
        }
        if (target == state.value.activeTarget && url.isNotBlank()) {
            recomputeMatchingPageScripts(url)
        }
    }

    fun onProgressChanged(target: WebViewTarget, progress: Int) {
        val clamped = progress.coerceIn(0, 100)
        updateWebSurface(target) { it.copy(progress = clamped, isLoading = clamped < 100) }
    }

    fun onTitleChanged(target: WebViewTarget, title: String?) {
        val normalized = title.orEmpty()
        updateWebSurface(target) { it.copy(title = normalized) }
    }

    fun onResourceBlocked() {
        state.update { it.copy(blockedResourceCount = it.blockedResourceCount + 1) }
    }

    fun onPageBlocked(target: WebViewTarget, url: String, reason: PageBlockReason) {
        updateWebSurface(target) { surface ->
            surface.copy(
                errorOverlay = null,
                rendererCrash = null,
                blockedReason = reason,
                lastFailedUrl = url.ifBlank { surface.url },
                isLoading = false,
            )
        }
    }

    fun onNavigationError(target: WebViewTarget, error: WebNavigationError) {
        if (error.unsupportedScheme) return
        updateWebSurface(target) { surface ->
            surface.copy(
                errorOverlay = error,
                lastFailedUrl = error.url.ifBlank { surface.url },
                isLoading = false,
            )
        }
    }

    fun onRenderProcessGone(
        target: WebViewTarget,
        didCrash: Boolean,
        failingUrl: String?,
        reloadAction: () -> Unit,
    ) {
        cancelPendingForTarget(target)
        if (!didCrash) {
            when (target) {
                WebViewTarget.MAIN -> pendingMainCrashReload = null
                WebViewTarget.POPUP -> pendingPopupCrashReload = null
            }
            updateWebSurface(target) { it.copy(rendererCrash = null) }
            reloadAction()
            return
        }

        when (target) {
            WebViewTarget.MAIN -> pendingMainCrashReload = reloadAction
            WebViewTarget.POPUP -> pendingPopupCrashReload = reloadAction
        }
        val crashState = RendererCrashUiState(failingUrl = failingUrl, target = target)
        updateWebSurface(target) { surface ->
            surface.copy(
                canGoBack = false,
                canGoForward = false,
                isLoading = false,
                progress = 0,
                errorOverlay = null,
                blockedReason = null,
                rendererCrash = crashState,
            )
        }
    }

    fun onPageMetadataExtracted(target: WebViewTarget, event: WebViewPageMetadataEvent) {
        if (target != WebViewTarget.MAIN) return
        val discovered = DiscoveredPageMetadata(
            pageUrl = event.pageUrl,
            faviconUrl = event.metadata.faviconUrl?.trim()?.takeIf { it.isNotEmpty() }
                ?: event.manifest?.bestIconUrl?.trim()?.takeIf { it.isNotEmpty() },
            themeColorHex = event.metadata.themeColorHex?.trim()?.takeIf { it.isNotEmpty() }
                ?: event.manifest?.themeColorHex?.trim()?.takeIf { it.isNotEmpty() },
            feedUrls = (event.metadata.rssFeedUrls + event.metadata.atomFeedUrls)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinct(),
        )
        val article = event.article?.takeIf { it.wordCount > 0u && it.blocks.isNotEmpty() }
        var metadataAccepted = false
        state.update { current ->
            if (current.main.url.isBlank() || current.main.url == event.pageUrl) {
                metadataAccepted = true
                val nextReady = article != null || current.isReaderArticleReady
                current.copy(
                    discoveredPageMetadata = discovered,
                    isReaderArticleReady = nextReady,
                )
            } else {
                metadataAccepted = false
                current
            }
        }
        if (metadataAccepted && article != null) {
            cachedReaderReadyArticle = article
        }
    }

    fun onCreatePopupWindow() {
        updateState { current ->
            if (current.popup != null) {
                current
            } else {
                current.copy(
                    popup = WebSurfaceUiState(),
                    activeEffectiveUserAgentSource = popupEffectiveUserAgentSource,
                )
            }
        }
    }

    fun closePopupInternal() {
        val currentSnapshot = state.value
        val hadPopup = currentSnapshot.popup != null
        val shouldExitPopupFullscreen = hadPopup &&
            currentSnapshot.html5Fullscreen &&
            html5FullscreenTarget != WebViewTarget.MAIN
        if (shouldExitPopupFullscreen) {
            html5FullscreenTarget = null
        }
        pendingPopupCrashReload = null
        popupEffectiveUserAgentSource = EffectiveUserAgentSource.BaseProfile
        cancelPendingForTarget(WebViewTarget.POPUP)
        val findWasOnPopup = currentSnapshot.findInPageVisible && currentSnapshot.findTarget == WebViewTarget.POPUP
        updateState { current ->
            current.copy(
                popup = null,
                activeEffectiveUserAgentSource = mainEffectiveUserAgentSource,
                html5Fullscreen = if (shouldExitPopupFullscreen) false else current.html5Fullscreen,
                findInPageVisible = if (findWasOnPopup) false else current.findInPageVisible,
                findQuery = if (findWasOnPopup) "" else current.findQuery,
                findActiveOrdinal = if (findWasOnPopup) 0 else current.findActiveOrdinal,
                findMatchCount = if (findWasOnPopup) 0 else current.findMatchCount,
                findDoneCounting = if (findWasOnPopup) true else current.findDoneCounting,
            )
        }
        if (shouldExitPopupFullscreen) {
            emitEffect(BrowserEffect.ExitHtml5FullScreen)
        }
        if (findWasOnPopup) {
            emitEffect(BrowserEffect.ClearFindMatches(WebViewTarget.POPUP))
        }
        if (hadPopup) {
            emitEffect(BrowserEffect.ClosePopupWindow)
        }
        recomputeMatchingPageScripts(state.value.main.url)
    }

    fun onEffectiveUserAgentChanged(
        target: WebViewTarget,
        source: EffectiveUserAgentSource,
    ) {
        when (target) {
            WebViewTarget.MAIN -> mainEffectiveUserAgentSource = source
            WebViewTarget.POPUP -> popupEffectiveUserAgentSource = source
        }
        state.update { current ->
            if (target == current.activeTarget && current.activeEffectiveUserAgentSource != source) {
                current.copy(activeEffectiveUserAgentSource = source)
            } else {
                current
            }
        }
    }

    fun onShowFullScreen(target: WebViewTarget = state.value.activeTarget) {
        html5FullscreenTarget = target
        state.update { it.copy(html5Fullscreen = true, isUrlBarEditing = false) }
    }

    fun onHideFullScreen(target: WebViewTarget? = null) {
        if (target != null && html5FullscreenTarget != null && html5FullscreenTarget != target) {
            return
        }
        html5FullscreenTarget = null
        state.update { it.copy(html5Fullscreen = false) }
    }

    fun exitHtml5FullScreenFromBack() {
        html5FullscreenTarget = null
        updateState { it.copy(html5Fullscreen = false) }
        emitEffect(BrowserEffect.ExitHtml5FullScreen)
    }

    fun onWebHitTestLongPress(hitTarget: WebHitTestTarget) {
        val url = hitTarget.url.trim()
        if (url.isEmpty()) return
        val isHttp = ExternalIntentSanitizer.isAllowedHttpRedirectFallback(url)
        val canSaveImage = hitTarget.kind == WebHitTestKind.IMAGE && (
            isHttp ||
                url.startsWith("data:", ignoreCase = true) ||
                url.startsWith("blob:", ignoreCase = true)
            )
        showInteractiveDialog(
            BrowserDialogState.WebContextMenu(
                target = hitTarget.copy(url = url),
                canOpenInApp = isHttp,
                canOpenExternalOrReaderOrShare = isHttp,
                canSaveImage = canSaveImage,
            ),
        )
    }

    fun onFindResults(
        target: WebViewTarget,
        activeMatchOrdinal: Int,
        numberOfMatches: Int,
        isDoneCounting: Boolean,
    ) {
        updateState { current ->
            if (!current.findInPageVisible || current.findTarget != target) {
                current
            } else {
                val ordinal = if (numberOfMatches > 0) activeMatchOrdinal + 1 else 0
                current.copy(
                    findActiveOrdinal = ordinal,
                    findMatchCount = numberOfMatches,
                    findDoneCounting = isDoneCounting,
                )
            }
        }
    }

    fun openUrlBarEdit() {
        val current = state.value
        if (current.settings.frameless ||
            current.html5Fullscreen ||
            current.isSandboxLocked ||
            current.currentRoute !is BrowserRoute.Web
        ) {
            return
        }
        if (current.findInPageVisible) {
            closeFindInPage()
        }
        emitEffect(BrowserEffect.CloseDrawers)
        state.update { it.copy(isUrlBarEditing = true) }
    }

    fun closeUrlBarEdit() {
        state.update { if (it.isUrlBarEditing) it.copy(isUrlBarEditing = false) else it }
    }

    fun submitUrlBarInput(rawInput: String) {
        closeUrlBarEdit()
        val trimmed = rawInput.trim()
        if (trimmed.isEmpty()) return
        emitEffect(BrowserEffect.LoadOmniboxInput(trimmed))
    }

    fun onOmniboxNavigationAccepted() {
        pendingMainCrashReload = null
        updateWebSurface(WebViewTarget.MAIN) { surface ->
            if (surface.rendererCrash == null) surface else surface.copy(rendererCrash = null)
        }
        if (state.value.popupVisible) {
            closePopupInternal()
        }
        onMainUrlLoadStarted()
    }

    fun openFindInPage() {
        val target = state.value.activeTarget
        emitEffect(BrowserEffect.CloseDrawers)
        state.update {
            it.copy(
                isUrlBarEditing = false,
                findInPageVisible = true,
                findTarget = target,
                findQuery = "",
                findActiveOrdinal = 0,
                findMatchCount = 0,
                findDoneCounting = true,
            )
        }
    }

    fun updateFindQuery(query: String) {
        val target = state.value.activeTarget
        state.update {
            it.copy(
                findTarget = target,
                findQuery = query,
                findActiveOrdinal = if (query.isEmpty()) 0 else it.findActiveOrdinal,
                findMatchCount = if (query.isEmpty()) 0 else it.findMatchCount,
                findDoneCounting = query.isEmpty(),
            )
        }
        if (query.isEmpty()) {
            emitEffect(BrowserEffect.ClearFindMatches(target))
        } else {
            emitEffect(BrowserEffect.StartFindInPage(target, query))
        }
    }

    fun closeFindInPage() {
        val target = state.value.findTarget
        state.update {
            it.copy(
                findInPageVisible = false,
                findQuery = "",
                findActiveOrdinal = 0,
                findMatchCount = 0,
                findDoneCounting = true,
            )
        }
        emitEffect(BrowserEffect.ClearFindMatches(target))
    }

    fun handleToolbarGoBack() {
        val current = state.value
        if (current.popupVisible) {
            if (current.popup?.canGoBack == true) {
                emitEffect(BrowserEffect.WebGoBack(WebViewTarget.POPUP))
            } else {
                closePopupInternal()
            }
        } else if (current.main.canGoBack) {
            emitEffect(BrowserEffect.WebGoBack(WebViewTarget.MAIN))
        }
    }

    fun handleRetryFailedNavigation() {
        val target = state.value.activeTarget
        updateWebSurface(target) { it.copy(errorOverlay = null, blockedReason = null) }
        emitEffect(BrowserEffect.RetryFailedNavigation(target))
    }

    fun handleReloadCrashedRenderer() {
        val current = state.value
        val target = when {
            current.popup?.rendererCrash != null -> WebViewTarget.POPUP
            current.main.rendererCrash != null -> WebViewTarget.MAIN
            else -> current.activeTarget
        }
        val action = when (target) {
            WebViewTarget.MAIN -> pendingMainCrashReload.also { pendingMainCrashReload = null }
            WebViewTarget.POPUP -> pendingPopupCrashReload.also { pendingPopupCrashReload = null }
        } ?: return

        updateWebSurface(target) { it.copy(rendererCrash = null) }
        action()
    }

    fun loadMainUrl(url: String) {
        onMainUrlLoadStarted()
        cachedReaderReadyArticle = null
        updateState { current ->
            current.copy(
                main = current.main.copy(
                    url = url,
                    errorOverlay = null,
                    blockedReason = null,
                    rendererCrash = null,
                    hasLoadedAnyPage = true,
                ),
                isReaderArticleReady = false,
                discoveredPageMetadata = null,
            )
        }
        emitEffect(BrowserEffect.LoadWebUrl(WebViewTarget.MAIN, url))
    }

    fun clearCrashReloadClosures() {
        pendingMainCrashReload = null
        pendingPopupCrashReload = null
    }

    fun clearFullscreenTarget() {
        html5FullscreenTarget = null
    }

    fun resetRuntimeForNewSession() {
        html5FullscreenTarget = null
        mainEffectiveUserAgentSource = EffectiveUserAgentSource.BaseProfile
        popupEffectiveUserAgentSource = EffectiveUserAgentSource.BaseProfile
        cachedReaderReadyArticle = null
    }

    private fun isHttpOrHttps(url: String): Boolean =
        url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)
}
