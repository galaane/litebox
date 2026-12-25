package com.galaane.litebox.core.webview

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.os.Bundle
import android.os.Message
import android.print.PrintAttributes
import android.print.PrintManager
import android.util.AttributeSet
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebView
import android.widget.FrameLayout
import androidx.core.content.FileProvider
import androidx.core.net.toUri
import androidx.webkit.Profile
import androidx.webkit.ScriptHandler
import androidx.webkit.WebViewClientCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.galaane.litebox.core.domain.runCancellableCatching
import com.galaane.litebox.core.model.CoreWebViewSettings
import com.galaane.litebox.core.model.EffectiveUserAgent
import com.galaane.litebox.core.model.EffectiveUserAgentSource
import com.galaane.litebox.core.model.OutboundContainmentMode
import com.galaane.litebox.core.model.Permissions
import com.galaane.litebox.core.model.Sandbox
import com.galaane.litebox.core.model.SandboxId
import com.galaane.litebox.core.rustbridge.RustCoreBridge
import com.galaane.litebox.core.webview.bridge.AndroidBlobMediaStoreWriter
import com.galaane.litebox.core.webview.bridge.BlobDownloaderBridge
import com.galaane.litebox.core.webview.bridge.BlobMediaStoreWriter
import com.galaane.litebox.core.webview.bridge.PageSourceBridge
import com.galaane.litebox.core.webview.bridge.PrintingBridge
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import uniffi.litebox_core.ContentBlockerEngine
import uniffi.litebox_core.UserAgentResolution
import uniffi.litebox_core.UserScriptMatchDescriptor
import uniffi.litebox_core.UserScriptRecord
import uniffi.litebox_core.UserScriptRunAt

/** Headless `FrameLayout` browser container wrapping [TrackedWebView], JS bridges, clients, and overlay slot. */
class CoreWebView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0,
) : FrameLayout(context, attrs, defStyleAttr) {
    internal var selectMatchingScriptIndicesFn: (
        List<UserScriptMatchDescriptor>,
        String,
        UserScriptRunAt?,
    ) -> List<Int> = RustCoreBridge::selectMatchingScriptIndices

    internal var normalizeUrlFn: (
        String,
        String,
        ContentBlockerEngine?,
    ) -> String? = RustCoreBridge::normalizeUrlOrSearch

    internal var currentBlockerFn: () -> ContentBlockerEngine? = RustCoreBridge::currentBlockerOrNull

    internal var sanitizeFilenameFn: (String) -> String = RustCoreBridge::sanitizeFilename

    private var trackedWebView: TrackedWebView? = null
    private var overlayView: View? = null
    private var webViewClient: CoreWebViewClient? = null
    private var webChromeClient: CoreWebChromeClient? = null
    private var downloadManager: WebDownloadManager? = null
    private var pageSourceProcessor: PageSourceProcessor? = null
    private var scope: CoroutineScope? = null

    private var dependencies: WebViewDependencies? = null
    private var config: CoreWebViewConfig? = null
    private var callbacks: WebViewHostCallbacks = object : WebViewHostCallbacks {}

    private val userAgentHeaderBuilder = UserAgentHeaderBuilder()

    private var baseSettings: CoreWebViewSettings = CoreWebViewSettings()
    private var currentPermissions: Permissions = Permissions()
    private var extraHeaders: Map<String, String> = emptyMap()
    private var specialUrlHandlers: List<SpecialUrlHandler> = emptyList()
    private var activeUserScriptList: List<UserScriptRecord> = emptyList()
    private var activeUserScriptDescriptors: List<UserScriptMatchDescriptor> = emptyList()
    private var currentFavicon: Bitmap? = null
    private var findListener: WebView.FindListener? = null
    private var hitTestLongPressListener: ((WebHitTestTarget) -> Unit)? = null
    private var navigatorSyncScriptHandler: ScriptHandler? = null
    private var hasAppliedUaMetadataOverride: Boolean = false
    private var activeUaFingerprint: EffectiveUaFingerprint? = null
    private var activeResolution: UserAgentResolution? = null
    private var activeUaSource: EffectiveUserAgentSource = EffectiveUserAgentSource.BaseProfile
    private var lastUaSwitchDispatchedUrl: String? = null
    private var activeProfileName: String? = null
    private var activeProfile: Profile? = null
    private var activeCookieManager: CookieManager? = null

    /** Initializes the underlying [TrackedWebView], profile binding, bridges, clients, settings, and OAuth warmup. */
    fun initialize(
        deps: WebViewDependencies,
        config: CoreWebViewConfig,
        callbacks: WebViewHostCallbacks = object : WebViewHostCallbacks {},
    ) {
        if (trackedWebView != null) {
            destroyInternal(runIncognitoCleanup = false, runEphemeralCleanup = false)
        }

        val effectiveIncognito = config.incognito || config.sandboxId == SandboxId.BuiltIn(Sandbox.INCOGNITO)
        val effectiveEphemeral = effectiveIncognito || config.isEphemeralContainer
        val effectiveSandboxId = if (config.incognito && config.sandboxId == SandboxId.BuiltIn(Sandbox.DEFAULT)) {
            SandboxId.BuiltIn(Sandbox.INCOGNITO)
        } else {
            config.sandboxId
        }

        this.dependencies = deps
        this.config = config
        this.callbacks = callbacks
        this.baseSettings = config.initialSettings
        this.currentPermissions = config.initialPermissions
        this.activeUaFingerprint = null
        this.activeResolution = null
        this.activeUaSource = EffectiveUserAgentSource.BaseProfile
        this.lastUaSwitchDispatchedUrl = null
        this.tag = config.tag

        val engineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        this.scope = engineScope

        engineScope.launch(Dispatchers.IO) {
            warmUpOAuthAllowlist(deps.oAuthAllowlist)
        }

        val webView = TrackedWebView(context).apply {
            tag = config.tag
        }
        this.trackedWebView = webView

        val profileSetup = resolveWebViewProfileSetup(
            webViewProfileName = config.webViewProfileName,
            ops = AndroidWebViewProfileOps(webView),
        )
        if (profileSetup.profileApplied && profileSetup.profileName != null) {
            WebViewProfileRegistry.registerUse(profileSetup.profileName)
            activeProfileName = profileSetup.profileName
            activeProfile = getProfileIfSupported(webView)
        } else {
            activeProfileName = null
            activeProfile = null
        }
        val resolvedCookieManager = profileSetup.cookieManager
        activeCookieManager = resolvedCookieManager

        addView(webView, 0, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))

        WebSettingsConfigurator.applyDefaultSettings(
            webView = webView,
            chromeMajorVersion = deps.chromeMajorVersionProvider(),
            incognito = effectiveIncognito,
            isDebugBuild = config.isDebugBuild,
            cookieManager = resolvedCookieManager,
        )

        val processor = if (config.extractPageSource) {
            PageSourceProcessor(metadataFetcher = deps.pageMetadataFetcher)
        } else {
            null
        }
        this.pageSourceProcessor = processor

        val appContext = context.applicationContext ?: context
        val ephemeralSubDirSegments = IncognitoDataCleaner.ephemeralDownloadsSubDirSegments(
            sandboxId = effectiveSandboxId,
            incognito = effectiveIncognito,
        )
        val ephemeralFileWriter = if (effectiveEphemeral) {
            IncognitoEphemeralFileWriter(
                cacheDirProvider = { appContext.cacheDir },
                fileUriProvider = { file ->
                    FileProvider.getUriForFile(
                        appContext,
                        "${appContext.packageName}.provider",
                        file,
                    ).toString()
                },
                sanitizeFilename = sanitizeFilenameFn,
                subDirSegments = ephemeralSubDirSegments,
            )
        } else {
            null
        }
        val mediaStoreWriter: BlobMediaStoreWriter = ephemeralFileWriter ?: AndroidBlobMediaStoreWriter(context)
        val blobBridge = BlobDownloaderBridge(
            scope = engineScope,
            mediaStoreWriter = mediaStoreWriter,
            sanitizeFilename = sanitizeFilenameFn,
            onBlobSaved = { filename, mimeType, contentUriString ->
                if (!effectiveEphemeral) {
                    val uri = contentUriString.toUri()
                    val viewIntent = Intent(Intent.ACTION_VIEW).apply {
                        setDataAndType(uri, mimeType)
                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    }
                    deps.notificationHelper.notifyBlobSaved(filename, mimeType, uri, viewIntent)
                }
            },
            onCompleted = { event -> callbacks.onDownloadCompleted(event) },
            isEphemeralIncognito = effectiveEphemeral,
            isEphemeralContainer = effectiveEphemeral,
            ephemeralSubDirSegments = ephemeralSubDirSegments,
            activeDownloadLeases = deps.activeDownloadLeases,
        )
        val printingBridge = PrintingBridge(onPrintRequested = { printCurrentPage() })

        webView.addJavascriptInterface(blobBridge, BRIDGE_BLOB_DOWNLOADER)
        webView.addJavascriptInterface(printingBridge, BRIDGE_PRINTING)
        if (processor != null) {
            val pageSrcBridge = PageSourceBridge(
                onSourceReceived = { url, src ->
                    val activeScope = scope ?: return@PageSourceBridge
                    processor.processAsync(
                        scope = activeScope,
                        url = url,
                        html = src,
                        shouldFetchFaviconsAggressively = this.config?.shouldFetchFaviconsAggressively
                            ?: config.shouldFetchFaviconsAggressively,
                    ) { event ->
                        callbacks.onPageMetadataExtracted(event)
                    }
                },
            )
            webView.addJavascriptInterface(pageSrcBridge, BRIDGE_PAGE_SOURCE)
        }

        val navEngine = NavigationDecisionEngine(
            contentBlocker = deps.contentBlocker,
            trackingCleaner = deps.trackingCleaner,
            oAuthAllowlist = deps.oAuthAllowlist,
        )
        val client = CoreWebViewClient(
            scope = engineScope,
            dependencies = deps,
            navigationEngine = navEngine,
            callbacks = callbacks,
            incognito = effectiveIncognito,
            primaryHostEtldPlusOne = config.primaryHostEtldPlusOne,
            settingsProvider = { baseSettings },
            extraHeadersProvider = { extraHeaders },
            onRunUserScripts = { runAt, pageUrl -> runUserScripts(runAt, pageUrl) },
            onResetPageState = { currentFavicon = null },
            onClearErrorOverlay = { setOverlayView(null) },
            onLoadUrlInput = { target -> loadInput(target) },
            onRendererProcessGone = { didCrash, failingUrl ->
                handleRenderProcessGone(didCrash, failingUrl)
            },
            onBeforeMainFrameUrlLoad = { targetUrl ->
                prepareUaForMainFrameNavigation(targetUrl)
            },
            onMainFramePageStarted = { pageUrl ->
                syncUaOnPageStarted(pageUrl)
            },
            currentSandboxId = effectiveSandboxId,
            outboundContainmentModeProvider = {
                this.config?.outboundContainmentMode ?: OutboundContainmentMode.ALLOW_ALL
            },
            isLaunchedExplicitlyByKey = config.isLaunchedExplicitlyByKey,
            assignedLiteAppSandboxKey = config.assignedLiteAppSandboxKey,
            primaryHostEtldPlusOneProvider = { this.config?.primaryHostEtldPlusOne },
            extractPageSourceProvider = { this.config?.extractPageSource ?: config.extractPageSource },
        ).also {
            it.setSpecialUrlHandlers(specialUrlHandlers)
        }
        this.webViewClient = client

        val chromeClient = CoreWebChromeClient(
            context = context,
            permissionsProvider = { currentPermissions },
            shouldSuppressJsAlertsProvider = {
                this.config?.shouldSuppressJsAlerts ?: config.shouldSuppressJsAlerts
            },
            runtimePermissionRequester = deps.runtimePermissionRequester,
            callbacks = callbacks,
            currentFaviconProvider = { currentFavicon },
            onFaviconAccepted = { bitmap -> currentFavicon = bitmap },
        )
        this.webChromeClient = chromeClient

        val dm = WebDownloadManager(
            context = context,
            scope = engineScope,
            webViewProvider = { trackedWebView },
            dependencies = deps,
            callbacks = callbacks,
            mediaStoreWriter = mediaStoreWriter,
            sanitizeFilename = sanitizeFilenameFn,
            downloadHeaderProvider = {
                buildDownloadHeaderSnapshot(
                    resolution = activeResolution,
                    pageUrl = trackedWebView?.url,
                )
            },
            incognito = effectiveIncognito,
            incognitoFileWriter = ephemeralFileWriter,
            cookieManagerProvider = { activeCookieManager ?: CookieManager.getInstance() },
            isEphemeralContainer = effectiveEphemeral,
            authorizeBlobDownload = blobBridge::registerAuthorizedBlobDownload,
        )
        this.downloadManager = dm

        webView.webViewClient = client
        webView.webChromeClient = chromeClient
        webView.setDownloadListener(dm)
        webView.setFindListener(findListener)
        applyHitTestLongPressListener(webView)

        applySettings(config.initialSettings, reload = false)
        overlayView?.let { activeOverlay ->
            if (activeOverlay.parent !== this) {
                addView(activeOverlay, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
            } else {
                activeOverlay.bringToFront()
            }
        }
    }

    /** Applies [settings] to the active WebView and optionally reloads the active page. */
    fun applySettings(settings: CoreWebViewSettings, reload: Boolean = true) {
        baseSettings = settings
        lastUaSwitchDispatchedUrl = null
        val webView = trackedWebView ?: return
        val cfg = config ?: return
        val deps = dependencies ?: return

        val activeHttpUrl = normalizeHttpPageUrl(webView.url)
        val effective = if (activeHttpUrl != null) {
            deps.domainUserAgentPolicy.resolveForUrl(activeHttpUrl, settings)
        } else {
            EffectiveUserAgent(
                userAgent = settings.userAgent,
                desktopMode = settings.desktopMode,
                source = EffectiveUserAgentSource.BaseProfile,
            )
        }
        val effectiveSettings = applyDomainPolicyToSettings(settings, effective)
        applyEffectiveProfile(
            webView = webView,
            cfg = cfg,
            deps = deps,
            effective = effective,
            effectiveSettings = effectiveSettings,
        )
        callbacks.onSettingsApplied(settings)
        if (reload && !webView.url.isNullOrBlank()) {
            webView.reload()
        }
    }

    private fun prepareUaForMainFrameNavigation(url: String): Boolean {
        val webView = trackedWebView ?: return false
        val cfg = config ?: return false
        val deps = dependencies ?: return false

        val resolved = resolveNextProfile(deps, url)
        if (
            !shouldSwitchEffectiveUa(
                currentFingerprint = activeUaFingerprint,
                nextFingerprint = resolved.fingerprint,
                targetUrl = url,
                lastDispatchedUrl = lastUaSwitchDispatchedUrl,
            )
        ) {
            return false
        }

        lastUaSwitchDispatchedUrl = url
        applyEffectiveProfile(
            webView = webView,
            cfg = cfg,
            deps = deps,
            effective = resolved.effective,
            effectiveSettings = resolved.effectiveSettings,
            preResolvedHeaders = resolved.headers,
        )
        return true
    }

    private fun syncUaOnPageStarted(url: String) {
        lastUaSwitchDispatchedUrl = null
        val webView = trackedWebView ?: return
        val cfg = config ?: return
        val deps = dependencies ?: return
        syncEffectiveProfileIfNeeded(webView, cfg, deps, url)
    }

    private fun syncEffectiveProfileIfNeeded(
        webView: TrackedWebView,
        cfg: CoreWebViewConfig,
        deps: WebViewDependencies,
        url: String?,
    ) {
        val resolved = resolveNextProfile(deps, url)
        if (activeUaFingerprint != resolved.fingerprint) {
            applyEffectiveProfile(
                webView = webView,
                cfg = cfg,
                deps = deps,
                effective = resolved.effective,
                effectiveSettings = resolved.effectiveSettings,
                preResolvedHeaders = resolved.headers,
            )
        } else if (activeUaSource != resolved.effective.source) {
            activeUaSource = resolved.effective.source
            callbacks.onEffectiveUserAgentChanged(resolved.effective.source)
        }
    }

    private fun resolveNextProfile(
        deps: WebViewDependencies,
        url: String?,
    ): ResolvedEffectiveProfile {
        val effective = deps.domainUserAgentPolicy.resolveForUrl(url, baseSettings)
        val effectiveSettings = applyDomainPolicyToSettings(baseSettings, effective)
        val supportsUaMetadata = WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)
        val headers = userAgentHeaderBuilder.build(
            chromeMajorVersion = deps.chromeMajorVersionProvider(),
            settings = effectiveSettings,
            supportsUserAgentMetadata = supportsUaMetadata,
        )
        return ResolvedEffectiveProfile(
            effective = effective,
            effectiveSettings = effectiveSettings,
            fingerprint = buildEffectiveUaFingerprint(headers),
            headers = headers,
        )
    }

    private fun applyEffectiveProfile(
        webView: TrackedWebView,
        cfg: CoreWebViewConfig,
        deps: WebViewDependencies,
        effective: EffectiveUserAgent,
        effectiveSettings: CoreWebViewSettings,
        preResolvedHeaders: ResolvedWebHeaders? = null,
    ) {
        val applied = WebSettingsConfigurator.applyDynamicSettings(
            webView = webView,
            settings = effectiveSettings,
            chromeMajorVersion = deps.chromeMajorVersionProvider(),
            isSystemNightMode = WebSettingsConfigurator.isSystemDarkMode(context),
            hasPopupSupport = cfg.supportsPopupWindows,
            userAgentHeaderBuilder = userAgentHeaderBuilder,
            hasAppliedUaMetadataOverride = hasAppliedUaMetadataOverride,
            cookieManager = activeCookieManager ?: CookieManager.getInstance(),
            preResolvedHeaders = preResolvedHeaders,
        )
        hasAppliedUaMetadataOverride = applied.appliedUaMetadataOverride
        extraHeaders = applied.resolvedHeaders.requestHeaders
        applyNavigatorSyncScript(webView, applied.resolvedHeaders.navigatorSyncScript)
        activeUaFingerprint = buildEffectiveUaFingerprint(applied.resolvedHeaders)
        activeResolution = applied.resolvedHeaders.resolution
        activeUaSource = effective.source
        callbacks.onEffectiveUserAgentChanged(effective.source)
    }

    private fun getProfileIfSupported(webView: WebView): Profile? =
        if (WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)) {
            try {
                WebViewCompat.getProfile(webView)
            } catch (_: Throwable) {
                null
            }
        } else {
            null
        }

    private fun applyNavigatorSyncScript(webView: WebView, script: String?) {
        val existingHandler = navigatorSyncScriptHandler
        if (existingHandler != null && WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            try {
                existingHandler.remove()
            } catch (_: Throwable) {
                // Ignore WebView cleanup errors when removing obsolete script handler.
            }
        }
        navigatorSyncScriptHandler = null
        if (script != null && WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            navigatorSyncScriptHandler = runCatching {
                WebViewCompat.addDocumentStartJavaScript(webView, script, setOf("*"))
            }.getOrNull()
        }
    }

    /** Updates site-level [permissions] evaluated by [CoreWebChromeClient]. */
    fun updatePermissions(permissions: Permissions) {
        currentPermissions = permissions
    }

    /** Updates live containment, primary-host, and favicon-fetch policies on the active `CoreWebView` without recreating it. */
    fun updateLivePolicyConfig(
        outboundContainmentMode: OutboundContainmentMode,
        primaryHostEtldPlusOne: String?,
        shouldFetchFaviconsAggressively: Boolean,
    ) {
        val current = config ?: return
        config = current.copy(
            outboundContainmentMode = outboundContainmentMode,
            primaryHostEtldPlusOne = primaryHostEtldPlusOne,
            shouldFetchFaviconsAggressively = shouldFetchFaviconsAggressively,
        )
    }

    /** Replaces main-frame [handlers] checked prior to navigation routing. */
    fun setSpecialUrlHandlers(handlers: List<SpecialUrlHandler>) {
        specialUrlHandlers = handlers.toList()
        webViewClient?.setSpecialUrlHandlers(specialUrlHandlers)
    }

    /** Replaces the active set of UserScripts eligible for lifecycle injection. */
    fun setUserScripts(scripts: Collection<UserScriptRecord>) {
        val unique = LinkedHashSet(scripts).toList()
        activeUserScriptList = unique
        activeUserScriptDescriptors = unique.map {
            UserScriptMatchDescriptor(
                runAt = it.runAt,
                headers = it.headers,
                isCompatible = it.isCompatible,
            )
        }
    }

    /** Selects and injects all compatible UserScripts matching [runAt] for the active or [pageUrl] page. */
    fun runUserScripts(runAt: UserScriptRunAt, pageUrl: String? = trackedWebView?.url) {
        val url = pageUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return
        val scripts = activeUserScriptList
        val descriptors = activeUserScriptDescriptors
        if (scripts.isEmpty()) return
        val matchingIndices = runCatching {
            selectMatchingScriptIndicesFn(descriptors, url, runAt)
        }.getOrDefault(emptyList())
        for (index in matchingIndices) {
            scripts.getOrNull(index)?.let(::executeUserScript)
        }
    }

    /** Executes [script] immediately inside the active WebView when compatible and non-blank. */
    fun executeUserScript(script: UserScriptRecord) {
        if (!script.isCompatible) return
        val body = script.script
        if (body.isBlank()) return
        trackedWebView?.evaluateJavascript(JsInjectionScripts.wrapIife(body), null)
    }

    /** Loads raw HTML starting with `<` or normalizes URL/search [input] with current headers. */
    fun loadInput(input: String) {
        val webView = trackedWebView ?: return
        val cfg = config ?: return
        val deps = dependencies ?: return
        webChromeClient?.cancelPendingFileChooser()

        when (
            val action = resolveInputLoadAction(
                input = input,
                searchTemplate = deps.searchTemplateProvider(),
                normalizeUrl = normalizeUrlFn,
                currentBlocker = currentBlockerFn,
            )
        ) {
            InputLoadAction.Ignore -> return
            is InputLoadAction.LoadHtml -> {
                lastUaSwitchDispatchedUrl = null
                webView.loadDataWithBaseURL(null, action.html, "text/html", "UTF-8", null)
            }

            is InputLoadAction.LoadUrl -> {
                lastUaSwitchDispatchedUrl = null
                syncEffectiveProfileIfNeeded(webView, cfg, deps, action.url)
                webView.loadUrl(action.url, extraHeaders)
            }
        }
    }

    /** Returns `true` when the underlying [TrackedWebView] is alive and has not been destroyed by a crash. */
    fun hasLiveWebView(): Boolean = trackedWebView != null

    /**
     * Evaluates and loads manual URL bar [rawInput] inside the active container without ever
     * rendering raw HTML or routing out to another container/external browser.
     *
     * Returns an explicit [OmniboxLoadResult] distinguishing uninitialized/crashed WebViews
     * from rejected schemes so callers can recover cleanly without misleading toasts.
     */
    fun loadOmniboxInput(rawInput: String): OmniboxLoadResult {
        val webView = trackedWebView ?: return OmniboxLoadResult.UNINITIALIZED
        val cfg = config ?: return OmniboxLoadResult.UNINITIALIZED
        val deps = dependencies ?: return OmniboxLoadResult.UNINITIALIZED
        webChromeClient?.cancelPendingFileChooser()

        val decision = evaluateOmniboxNavigation(
            rawInput = rawInput,
            searchTemplate = deps.searchTemplateProvider(),
            settings = baseSettings,
            contentBlocker = deps.contentBlocker,
            trackingCleaner = deps.trackingCleaner,
            proxyGate = deps.proxyGate,
            normalizeUrl = normalizeUrlFn,
            currentBlocker = currentBlockerFn,
        )
        return dispatchOmniboxDecision(
            decision = decision,
            recordTrackingParamsRemoved = { count -> recordTrackingParamsRemoved(deps, count) },
            stopLoading = { webView.stopLoading() },
            onPageBlocked = { url, reason -> callbacks.onPageBlocked(url, reason) },
            onLoadUrl = { url ->
                lastUaSwitchDispatchedUrl = null
                syncEffectiveProfileIfNeeded(webView, cfg, deps, url)
                webView.loadUrl(url, extraHeaders)
            },
        )
    }

    private fun recordTrackingParamsRemoved(deps: WebViewDependencies, count: Int) {
        if (count <= 0) return
        try {
            deps.trackingCleaner.onTrackingParamsRemoved(count)
        } catch (_: Throwable) {
            // Non-fatal counter write; never block omnibox navigation.
        }
    }

    /** Retries the most recent failed navigation by loading `about:blank` and reloading on commit-visible. */
    fun retryFailedNavigation() {
        val webView = trackedWebView ?: return
        val client = webViewClient ?: return
        val failedUrl = client.lastFailedUrl ?: webView.url ?: return
        client.setRetryFailedUrl(failedUrl)
        webView.loadUrl(ABOUT_BLANK)
    }

    /** Forwards file chooser Activity results to [CoreWebChromeClient]. */
    fun onFileChooserActivityResult(resultCode: Int, data: Intent?) {
        webChromeClient?.onActivityResult(resultCode, data)
    }

    /** Attaches or clears an optional host-supplied overlay [view] above the WebView surface. */
    fun setOverlayView(view: View?) {
        val previous = overlayView
        if (previous === view) return
        if (previous != null && previous.parent === this) {
            removeView(previous)
        }
        overlayView = view
        if (view != null) {
            addView(view, LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT))
        }
    }

    /** Returns `true` when the active WebView has back navigation history. */
    fun canGoBack(): Boolean = trackedWebView?.canGoBack() == true

    /** Navigates back one step in WebView history. */
    fun goBack() {
        trackedWebView?.goBack()
    }

    /** Returns `true` when the active WebView has forward navigation history. */
    fun canGoForward(): Boolean = trackedWebView?.canGoForward() == true

    /** Navigates forward one step in WebView history. */
    fun goForward() {
        trackedWebView?.goForward()
    }

    /** Saves the active WebView's back/forward state into [outState]; returns `true` on success. */
    fun saveState(outState: Bundle): Boolean = trackedWebView?.saveState(outState) != null

    /** Restores the active WebView's back/forward state from [inState]; returns `true` on success. */
    fun restoreState(inState: Bundle): Boolean = trackedWebView?.restoreState(inState) != null

    /** Forwards host resume lifecycle state to the active WebView. */
    fun onHostResume() {
        trackedWebView?.onResume()
    }

    /** Forwards host pause lifecycle state to the active WebView. */
    fun onHostPause() {
        trackedWebView?.onPause()
    }

    /** Attaches the active WebView to [resultMsg]'s `WebViewTransport` and delivers it to Chromium. */
    fun attachToPopupTransport(resultMsg: Message): Boolean {
        val webView = trackedWebView ?: return false
        val transport = resultMsg.obj as? WebView.WebViewTransport ?: return false
        transport.webView = webView
        resultMsg.sendToTarget()
        return true
    }

    /** Reloads the active page. */
    fun reload() {
        trackedWebView?.reload()
    }

    /** Stops the active page load. */
    fun stopLoading() {
        trackedWebView?.stopLoading()
    }

    /** Registers a find-in-page [listener] preserved across WebView re-initializations. */
    fun setFindListener(listener: WebView.FindListener?) {
        findListener = listener
        trackedWebView?.setFindListener(listener)
    }

    /** Registers a selective long-press [listener] invoked only for image and link hit-test targets. */
    fun setOnWebHitTestLongPressListener(listener: ((WebHitTestTarget) -> Unit)?) {
        hitTestLongPressListener = listener
        trackedWebView?.let(::applyHitTestLongPressListener)
    }

    /** Routes an explicit download [url] (such as an image-save action) through [WebDownloadManager]. */
    fun triggerDownloadUrl(url: String, mimeType: String? = null) {
        downloadManager?.onDownloadStart(
            url = url,
            userAgent = trackedWebView?.settings?.userAgentString,
            contentDisposition = null,
            mimetype = mimeType,
            contentLength = -1L,
        )
    }

    /** Asynchronously highlights all occurrences of [find] in the active page. */
    fun findAllAsync(find: String) {
        trackedWebView?.findAllAsync(find)
    }

    /** Jumps to the next (`forward == true`) or previous find-in-page match. */
    fun findNext(forward: Boolean) {
        trackedWebView?.findNext(forward)
    }

    /** Clears active find-in-page highlights. */
    fun clearMatches() {
        trackedWebView?.clearMatches()
    }

    /** Launches Android's system print dialog for the current WebView page. */
    fun printCurrentPage(fallbackTitle: String = DEFAULT_PRINT_DOCUMENT_TITLE) {
        val webView = trackedWebView ?: return
        val printManager = context.getSystemService(Context.PRINT_SERVICE) as? PrintManager ?: return
        val rawTitle = webView.title?.trim()?.takeIf { it.isNotEmpty() }
            ?: webView.url?.toHttpUrlOrNull()?.host
            ?: fallbackTitle
        val sanitizedTitle = sanitizeFilenameFn(rawTitle).ifBlank { fallbackTitle }
        val adapter = webView.createPrintDocumentAdapter(sanitizedTitle)
        printManager.print(sanitizedTitle, adapter, PrintAttributes.Builder().build())
    }

    /** Returns the latest recorded horizontal scroll offset of [TrackedWebView]. */
    fun getWebViewScrollX(): Int = trackedWebView?.getWebViewScrollX() ?: 0

    /** Returns the latest recorded vertical scroll offset of [TrackedWebView]. */
    fun getWebViewScrollY(): Int = trackedWebView?.getWebViewScrollY() ?: 0

    /** Synchronously clears active container downloads, cache, history, and optionally shared storage/SSL. */
    fun wipeActiveProfileSessionSync(wipeContainerDiskAndSsl: Boolean = true) {
        val webView = trackedWebView
        val cfg = config
        val activeDeps = dependencies
        val appContext = context.applicationContext ?: context
        val effectiveSandboxId = resolveEffectiveSandboxId(cfg)
        val profileName = activeProfileName
        val storeOps = AndroidWebViewProfileStoreOps { activeProfile }

        downloadManager?.cancelActiveDownloads()
        webView?.clearCache(true)
        webView?.clearHistory()
        if (!wipeContainerDiskAndSsl) {
            return
        }

        if (profileName != null) {
            storeOps.clearProfileWebStorageAndCookies(profileName)
        } else {
            storeOps.clearDefaultWebStorageAndCookies()
        }

        EphemeralCleanupCoordinator.Default.launchSerializedWork(
            routeKey = effectiveSandboxId.routeKey,
        ) {
            IncognitoDataCleaner.clearEphemeralDownloadsDir(
                cacheDir = appContext.cacheDir,
                storageKey = effectiveSandboxId.storageKey,
            )
            if (cfg?.incognito == true || effectiveSandboxId == SandboxId.BuiltIn(Sandbox.INCOGNITO)) {
                activeDeps?.sslOverrides?.clearSessionOverrides()
            }
            activeDeps?.sslOverrides?.clearForSandbox(effectiveSandboxId)
        }
    }

    /** Tears down clients, bridges, downloads, and optional Incognito/ephemeral storage before destroying WebView. */
    fun destroyWebView(
        clearIncognitoStorage: Boolean = (config?.incognito == true),
        clearEphemeralStorage: Boolean = (config?.isEphemeralContainer == true),
        isContainerStillInactive: () -> Boolean = { true },
    ) {
        destroyInternal(
            runIncognitoCleanup = clearIncognitoStorage,
            runEphemeralCleanup = clearEphemeralStorage,
            isContainerStillInactive = isContainerStillInactive,
        )
    }

    private fun applyHitTestLongPressListener(webView: TrackedWebView) {
        val listener = hitTestLongPressListener
        if (listener == null) {
            webView.setOnLongClickListener(null)
            return
        }
        webView.setOnLongClickListener {
            val result = webView.hitTestResult
            val target = resolveHitTestTarget(result.type, result.extra)
                ?: return@setOnLongClickListener false
            listener(target)
            true
        }
    }

    private fun handleRenderProcessGone(didCrash: Boolean, failingUrl: String?) {
        val savedDeps = dependencies ?: return
        val savedConfig = config ?: return
        val savedCallbacks = callbacks
        val savedSettings = baseSettings
        val savedPermissions = currentPermissions
        val savedSpecialHandlers = specialUrlHandlers
        val savedScripts = activeUserScriptList

        destroyInternal(runIncognitoCleanup = false, runEphemeralCleanup = false)

        val reloadAction: () -> Unit = {
            initialize(
                deps = savedDeps,
                config = savedConfig.copy(
                    initialSettings = savedSettings,
                    initialPermissions = savedPermissions,
                ),
                callbacks = savedCallbacks,
            )
            setSpecialUrlHandlers(savedSpecialHandlers)
            setUserScripts(savedScripts)
            if (!failingUrl.isNullOrBlank()) {
                loadInput(failingUrl)
            }
        }

        if (!didCrash) {
            reloadAction()
        } else {
            savedCallbacks.onRenderProcessGone(
                didCrash = true,
                failingUrl = failingUrl,
                reloadAction = reloadAction,
            )
        }
    }

    private fun destroyInternal(
        runIncognitoCleanup: Boolean,
        runEphemeralCleanup: Boolean,
        isContainerStillInactive: () -> Boolean = { true },
    ) {
        webViewClient?.cancelPendingInteractions()
        webChromeClient?.cancelPendingFileChooser()
        pageSourceProcessor?.cancelPending()
        downloadManager?.destroy()

        val webView = trackedWebView
        val activeDeps = dependencies
        val savedConfig = config
        val effectiveSandboxId = resolveEffectiveSandboxId(savedConfig)
        val boundProfileName = activeProfileName
        val appContext = context.applicationContext ?: context
        val storeOps = AndroidWebViewProfileStoreOps { activeProfile }

        val canWipeActiveProfile = boundProfileName == null || WebViewProfileRegistry.activeUseCount(boundProfileName) <= 1
        if (runIncognitoCleanup || (runEphemeralCleanup && canWipeActiveProfile)) {
            webView?.clearCache(true)
            webView?.clearHistory()
        }

        if (isContainerStillInactive() &&
            shouldClearDefaultWebStorageOnEphemeralTeardown(
                runIncognitoCleanup = runIncognitoCleanup,
                runEphemeralCleanup = runEphemeralCleanup,
                boundProfileName = boundProfileName,
                effectiveSandboxId = effectiveSandboxId,
            )
        ) {
            storeOps.clearDefaultWebStorageAndCookies()
        }

        val existingHandler = navigatorSyncScriptHandler
        if (existingHandler != null && WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)) {
            try {
                existingHandler.remove()
            } catch (_: Throwable) {
                // Ignore WebView cleanup errors during container destruction.
            }
        }
        navigatorSyncScriptHandler = null
        hasAppliedUaMetadataOverride = false
        activeUaFingerprint = null
        activeResolution = null
        activeUaSource = EffectiveUserAgentSource.BaseProfile
        lastUaSwitchDispatchedUrl = null
        extraHeaders = emptyMap()
        activeProfileName = null
        activeProfile = null
        activeCookieManager = null

        if (webView != null) {
            removeView(webView)
            webView.stopLoading()
            webView.onPause()
            webView.visibility = View.GONE
            webView.setDownloadListener(null)
            webView.setFindListener(null)
            webView.setOnLongClickListener(null)
            webView.webChromeClient = null
            webView.webViewClient = WebViewClientCompat()
            try {
                webView.removeJavascriptInterface(BRIDGE_BLOB_DOWNLOADER)
            } catch (_: Throwable) {
            }
            try {
                webView.removeJavascriptInterface(BRIDGE_PRINTING)
            } catch (_: Throwable) {
            }
            try {
                webView.removeJavascriptInterface(BRIDGE_PAGE_SOURCE)
            } catch (_: Throwable) {
            }
            webView.destroy()
        }

        val shouldRunEphemeralStorageCleanup = releaseProfileUseAndDeleteIfUnused(
            boundProfileName = boundProfileName,
            runEphemeralCleanup = !runIncognitoCleanup && runEphemeralCleanup && isContainerStillInactive(),
            storeOps = storeOps,
        )

        if (runIncognitoCleanup) {
            EphemeralCleanupCoordinator.Default.launchCleanup(
                routeKey = effectiveSandboxId.routeKey,
                isContainerStillInactive = isContainerStillInactive,
            ) { isStillInactive ->
                if (!isStillInactive()) return@launchCleanup
                IncognitoDataCleaner.cleanIncognitoData(
                    context = appContext,
                    webView = null,
                    sslOverrideRepository = activeDeps?.sslOverrides,
                    clearCacheDir = true,
                    shouldContinue = isStillInactive,
                )
                if (isStillInactive()) {
                    activeDeps?.sslOverrides?.clearForSandbox(effectiveSandboxId)
                }
            }
        } else if (shouldRunEphemeralStorageCleanup) {
            EphemeralCleanupCoordinator.Default.launchCleanup(
                routeKey = effectiveSandboxId.routeKey,
                isContainerStillInactive = isContainerStillInactive,
            ) { isStillInactive ->
                if (!isStillInactive()) return@launchCleanup
                runEphemeralStorageCleanup(
                    shouldRun = true,
                    sandboxId = effectiveSandboxId,
                    boundProfileName = boundProfileName,
                    dataDir = appContext.dataDir,
                    cacheDir = appContext.cacheDir,
                    sslOverrides = activeDeps?.sslOverrides,
                    shouldContinue = isStillInactive,
                )
            }
        }

        trackedWebView = null
        webViewClient = null
        webChromeClient = null
        downloadManager = null
        pageSourceProcessor = null
        currentFavicon = null
        scope?.cancel()
        scope = null
    }

    private fun resolveEffectiveSandboxId(cfg: CoreWebViewConfig?): SandboxId {
        if (cfg == null) return SandboxId.BuiltIn(Sandbox.DEFAULT)
        return if (cfg.incognito && cfg.sandboxId == SandboxId.BuiltIn(Sandbox.DEFAULT)) {
            SandboxId.BuiltIn(Sandbox.INCOGNITO)
        } else {
            cfg.sandboxId
        }
    }

    private data class ResolvedEffectiveProfile(
        val effective: EffectiveUserAgent,
        val effectiveSettings: CoreWebViewSettings,
        val fingerprint: EffectiveUaFingerprint,
        val headers: ResolvedWebHeaders,
    )

    internal data class EffectiveUaFingerprint(
        val userAgentString: String,
        val requestHeaders: Map<String, String>,
        val sendClientHints: Boolean,
        val isMobile: Boolean,
        val platform: String,
        val navigatorSyncScript: String?,
    )

    internal sealed interface InputLoadAction {
        data object Ignore : InputLoadAction
        data class LoadHtml(val html: String) : InputLoadAction
        data class LoadUrl(val url: String) : InputLoadAction
    }

    companion object {
        internal const val ABOUT_BLANK: String = "about:blank"
        internal const val BRIDGE_BLOB_DOWNLOADER: String = "blobdownloader"
        internal const val BRIDGE_PRINTING: String = "printing"
        internal const val BRIDGE_PAGE_SOURCE: String = "pageSrc"
        internal const val DEFAULT_PRINT_DOCUMENT_TITLE: String = "LiteBox Document"

        /** Derives a popup [CoreWebViewConfig] inheriting container/profile isolation from [parentConfig]. */
        fun buildPopupWebViewConfig(
            parentConfig: CoreWebViewConfig,
            popupTag: String,
        ): CoreWebViewConfig = parentConfig.copy(
            tag = popupTag,
            supportsPopupWindows = false,
            extractPageSource = false,
        )

        internal fun applyDomainPolicyToSettings(
            baseSettings: CoreWebViewSettings,
            effective: EffectiveUserAgent,
        ): CoreWebViewSettings = baseSettings.copy(
            userAgent = effective.userAgent,
            desktopMode = effective.desktopMode,
        )

        internal fun buildEffectiveUaFingerprint(
            resolvedHeaders: ResolvedWebHeaders,
        ): EffectiveUaFingerprint = EffectiveUaFingerprint(
            userAgentString = resolvedHeaders.userAgentString,
            requestHeaders = resolvedHeaders.requestHeaders,
            sendClientHints = resolvedHeaders.resolution.sendClientHints,
            isMobile = resolvedHeaders.resolution.isMobile,
            platform = resolvedHeaders.resolution.platform,
            navigatorSyncScript = resolvedHeaders.navigatorSyncScript,
        )

        internal fun shouldSwitchEffectiveUa(
            currentFingerprint: EffectiveUaFingerprint?,
            nextFingerprint: EffectiveUaFingerprint,
            targetUrl: String,
            lastDispatchedUrl: String?,
        ): Boolean =
            currentFingerprint != null &&
                currentFingerprint != nextFingerprint &&
                targetUrl != lastDispatchedUrl

        internal fun buildDownloadHeaderSnapshot(
            resolution: UserAgentResolution?,
            pageUrl: String?,
        ): DownloadHeaderSnapshot {
            val clientHintHeaders = if (resolution != null && resolution.sendClientHints) {
                buildMap {
                    if (resolution.secChUa.isNotBlank()) {
                        put("Sec-CH-UA", resolution.secChUa)
                    }
                    if (resolution.secChUaMobile.isNotBlank()) {
                        put("Sec-CH-UA-Mobile", resolution.secChUaMobile)
                    }
                    if (resolution.secChUaPlatform.isNotBlank()) {
                        put("Sec-CH-UA-Platform", resolution.secChUaPlatform)
                    }
                }
            } else {
                emptyMap()
            }
            return DownloadHeaderSnapshot(
                userAgent = resolution?.userAgent?.takeIf { it.isNotBlank() },
                referrerUrl = pageUrl?.trim()?.takeIf { it.isNotEmpty() },
                clientHintHeaders = clientHintHeaders,
            )
        }

        internal fun normalizeHttpPageUrl(url: String?): String? =
            url?.trim()?.takeIf { it.isNotEmpty() && it.toHttpUrlOrNull() != null }

        internal suspend fun warmUpOAuthAllowlist(oAuthAllowlist: OAuthAllowlistEvaluator) {
            runCancellableCatching { oAuthAllowlist.warmUp() }
        }

        internal fun resolveInputLoadAction(
            input: String,
            searchTemplate: String,
            normalizeUrl: (String, String, ContentBlockerEngine?) -> String?,
            currentBlocker: () -> ContentBlockerEngine?,
        ): InputLoadAction {
            val trimmed = input.trim()
            if (trimmed.isEmpty()) return InputLoadAction.Ignore
            if (trimmed.startsWith("<")) return InputLoadAction.LoadHtml(input)

            val normalizedUrl = normalizeUrl(
                trimmed,
                searchTemplate,
                currentBlocker(),
            ) ?: return InputLoadAction.Ignore
            return InputLoadAction.LoadUrl(normalizedUrl)
        }
    }
}
