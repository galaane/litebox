package ai.id.vasperalabs.litebox.core.webview

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.net.http.SslError
import android.webkit.HttpAuthHandler
import android.webkit.RenderProcessGoneDetail
import android.webkit.SslErrorHandler
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import androidx.webkit.WebResourceErrorCompat
import androidx.webkit.WebViewClientCompat
import androidx.webkit.WebViewFeature
import ai.id.vasperalabs.litebox.core.model.CoreWebViewSettings
import ai.id.vasperalabs.litebox.core.model.OutboundContainmentMode
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import uniffi.litebox_core.UserScriptRunAt
import java.io.ByteArrayInputStream
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

/** Hardened `WebViewClientCompat` handling content blocking, navigation routing, SSL/HTTP auth, and crash recovery. */
class CoreWebViewClient(
    private val scope: CoroutineScope,
    private val dependencies: WebViewDependencies,
    private val navigationEngine: NavigationDecisionEngine,
    private val callbacks: WebViewHostCallbacks,
    private val incognito: Boolean,
    private val primaryHostEtldPlusOne: String?,
    private val settingsProvider: () -> CoreWebViewSettings,
    private val extraHeadersProvider: () -> Map<String, String>,
    private val onRunUserScripts: (runAt: UserScriptRunAt, pageUrl: String) -> Unit,
    private val onResetPageState: () -> Unit,
    private val onClearErrorOverlay: () -> Unit,
    private val onLoadUrlInput: (String) -> Unit,
    private val onRendererProcessGone: (didCrash: Boolean, failingUrl: String?) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val onBeforeMainFrameUrlLoad: (url: String) -> Boolean = { false },
    private val onMainFramePageStarted: (url: String) -> Unit = {},
    private val currentSandboxId: SandboxId = SandboxId.BuiltIn(if (incognito) Sandbox.INCOGNITO else Sandbox.DEFAULT),
    private val outboundContainmentModeProvider: () -> OutboundContainmentMode = { OutboundContainmentMode.ALLOW_ALL },
    private val isLaunchedExplicitlyByKey: Boolean = false,
    private val assignedLiteAppSandboxKey: String? = null,
    private val primaryHostEtldPlusOneProvider: () -> String? = { primaryHostEtldPlusOne },
    private val extractPageSourceProvider: () -> Boolean = { true },
) : WebViewClientCompat() {
    @Volatile
    private var specialUrlHandlers: List<SpecialUrlHandler> = emptyList()

    @Volatile
    private var pendingRetryUrl: String? = null

    @Volatile
    private var hasPageError: Boolean = false

    @Volatile
    var lastFailedUrl: String? = null
        private set

    private val destroyed = AtomicBoolean(false)
    private val pendingCancellations = ConcurrentHashMap.newKeySet<() -> Unit>()

    /** Updates main-frame special URL handlers (e.g. `.user.js` or `.litebox` interceptors). */
    fun setSpecialUrlHandlers(handlers: List<SpecialUrlHandler>) {
        specialUrlHandlers = handlers.toList()
    }

    /** Records [url] to be reloaded once `about:blank` commits during error-page retry. */
    fun setRetryFailedUrl(url: String?) {
        pendingRetryUrl = url
    }

    /** Cancels all pending SSL and HTTP Auth handlers atomically before WebView teardown. */
    fun cancelPendingInteractions() {
        destroyed.set(true)
        val snapshot = pendingCancellations.toList()
        pendingCancellations.clear()
        for (cancel in snapshot) {
            try {
                cancel()
            } catch (_: Throwable) {
            }
        }
    }

    override fun shouldInterceptRequest(
        view: WebView,
        request: WebResourceRequest,
    ): WebResourceResponse? {
        val uri = request.url ?: return super.shouldInterceptRequest(view, request)
        if (shouldBlockHttpForProxy(dependencies.proxyGate, uri.scheme)) {
            val url = uri.toString()
            val isMain = request.isForMainFrame
            scope.launch(mainDispatcher) {
                if (!destroyed.get()) {
                    if (isMain) {
                        callbacks.onPageBlocked(url, PageBlockReason.PROXY_UNAVAILABLE)
                    } else {
                        callbacks.onResourceBlocked(url)
                    }
                }
            }
            return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
        }
        if (!settingsProvider().blockMalware) {
            return super.shouldInterceptRequest(view, request)
        }
        val host = uri.host

        if (evaluateSubresourceBlocked(dependencies.contentBlocker, host)) {
            val url = uri.toString()
            scope.launch(mainDispatcher) {
                if (!destroyed.get()) {
                    callbacks.onResourceBlocked(url)
                }
            }
            return WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
        }

        return super.shouldInterceptRequest(view, request)
    }

    override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
        val url = request.url?.toString() ?: return false
        val decision = evaluateNavigationRequest(
            url = url,
            dependencies = dependencies,
            navigationEngine = navigationEngine,
            incognito = incognito,
            primaryHostEtldPlusOneProvider = primaryHostEtldPlusOneProvider,
            settings = settingsProvider(),
            specialUrlHandlers = specialUrlHandlers,
            isForMainFrame = request.isForMainFrame,
            hasGesture = request.hasGesture(),
            currentSandboxId = currentSandboxId,
            outboundContainmentMode = outboundContainmentModeProvider(),
            isLaunchedExplicitlyByKey = isLaunchedExplicitlyByKey,
            assignedLiteAppSandboxKey = assignedLiteAppSandboxKey,
        )
        return applyNavigationDecision(view, decision)
    }

    private fun applyNavigationDecision(
        view: WebView,
        decision: NavigationDecision,
    ): Boolean = dispatchNavigationDecision(
        decision = decision,
        dependencies = dependencies,
        callbacks = callbacks,
        extraHeadersProvider = extraHeadersProvider,
        postLoadUrl = { targetUrl, headers ->
            // Break Chromium NavigationThrottle re-entrancy by posting cleaned reloads to the Looper.
            view.post {
                if (!destroyed.get()) {
                    view.loadUrl(targetUrl, headers)
                }
            }
        },
        launchSpecialHandler = { handler, targetUrl ->
            scope.launch(mainDispatcher) {
                if (!destroyed.get()) {
                    handler.onHandle(targetUrl)
                }
            }
        },
        onBeforeMainFrameUrlLoad = onBeforeMainFrameUrlLoad,
    )

    override fun onPageStarted(view: WebView, url: String?, favicon: Bitmap?) {
        super.onPageStarted(view, url, favicon)
        hasPageError = false
        onResetPageState()
        val pageUrl = url.orEmpty()
        if (pageUrl.isNotEmpty()) {
            onMainFramePageStarted(pageUrl)
            callbacks.onPageStarted(pageUrl)
            onRunUserScripts(UserScriptRunAt.DOCUMENT_START, pageUrl)
        }
    }

    override fun doUpdateVisitedHistory(view: WebView, url: String?, isReload: Boolean) {
        injectPolyfills(view)
        super.doUpdateVisitedHistory(view, url, isReload)
        val pageUrl = url.orEmpty()
        callbacks.onVisitedHistoryUpdated(pageUrl, view.title)
        if (pageUrl.isNotEmpty()) {
            onRunUserScripts(UserScriptRunAt.DOCUMENT_END, pageUrl)
        }
    }

    override fun onPageCommitVisible(view: WebView, url: String) {
        super.onPageCommitVisible(view, url)
        injectPolyfills(view)
        val pendingRetry = pendingRetryUrl
        if (pendingRetry != null && url.equals(ABOUT_BLANK, ignoreCase = true)) {
            pendingRetryUrl = null
            onLoadUrlInput(pendingRetry)
            return
        }
        if (!hasPageError) {
            pendingRetryUrl = null
            onClearErrorOverlay()
        }
        callbacks.onPageCommitVisible(url)
    }

    override fun onPageFinished(view: WebView, url: String?) {
        super.onPageFinished(view, url)
        injectPolyfills(view)
        if (extractPageSourceProvider()) {
            view.evaluateJavascript(JsInjectionScripts.PAGE_SOURCE_SCRIPT_IIFE_JS, null)
        }
        val pageUrl = url.orEmpty()
        callbacks.onPageFinished(pageUrl, view.title)
        if (pageUrl.isNotEmpty()) {
            onRunUserScripts(UserScriptRunAt.DOCUMENT_IDLE, pageUrl)
        }
    }

    @SuppressLint("RequiresFeature")
    override fun onReceivedError(
        view: WebView,
        request: WebResourceRequest,
        error: WebResourceErrorCompat,
    ) {
        if (!request.isForMainFrame) {
            return
        }
        val errorCode = if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_RESOURCE_ERROR_GET_CODE)) {
            error.errorCode
        } else {
            ERROR_UNKNOWN
        }
        val description = if (WebViewFeature.isFeatureSupported(WebViewFeature.WEB_RESOURCE_ERROR_GET_DESCRIPTION)) {
            error.description.toString()
        } else {
            ""
        }
        val url = request.url?.toString().orEmpty()
        val unsupportedScheme = errorCode == ERROR_UNSUPPORTED_SCHEME
        if (!unsupportedScheme) {
            hasPageError = true
            lastFailedUrl = url.ifBlank { view.url }
        }
        callbacks.onNavigationError(
            WebNavigationError(
                url = url,
                errorCode = errorCode,
                description = description,
                unsupportedScheme = unsupportedScheme,
            ),
        )
    }

    override fun onReceivedHttpAuthRequest(
        view: WebView,
        handler: HttpAuthHandler,
        host: String?,
        realm: String?,
    ) {
        if (destroyed.get()) {
            handler.cancel()
            return
        }
        val handled = AtomicBoolean(false)
        lateinit var cancelRef: () -> Unit
        cancelRef = {
            pendingCancellations.remove(cancelRef)
            if (handled.compareAndSet(false, true)) {
                handler.cancel()
            }
        }
        val proceedFn: (String, String) -> Unit = { username, password ->
            pendingCancellations.remove(cancelRef)
            if (handled.compareAndSet(false, true)) {
                handler.proceed(username, password)
            }
        }
        pendingCancellations.add(cancelRef)
        if (destroyed.get()) {
            cancelRef()
            return
        }
        try {
            callbacks.onHttpAuthRequest(
                challenge = HttpAuthChallenge(host = host.orEmpty(), realm = realm.orEmpty()),
                proceed = proceedFn,
                cancel = cancelRef,
            )
        } catch (_: Throwable) {
            cancelRef()
        }
    }

    override fun onReceivedSslError(
        view: WebView,
        handler: SslErrorHandler,
        error: SslError?,
    ) {
        if (error == null || destroyed.get()) {
            handler.cancel()
            return
        }
        val handled = AtomicBoolean(false)
        lateinit var cancelRef: () -> Unit
        cancelRef = {
            pendingCancellations.remove(cancelRef)
            if (handled.compareAndSet(false, true)) {
                handler.cancel()
            }
        }
        val proceedOnce: () -> Unit = {
            pendingCancellations.remove(cancelRef)
            if (handled.compareAndSet(false, true)) {
                handler.proceed()
            }
        }
        pendingCancellations.add(cancelRef)
        if (destroyed.get()) {
            cancelRef()
            return
        }

        val info = SslErrorPolicy.buildCertificateInfo(
            primaryError = error.primaryError,
            url = error.url,
            certificate = error.certificate?.x509Certificate,
        )

        scope.launch(ioDispatcher) {
            runSslIoStep(
                mainDispatcher = mainDispatcher,
                isDestroyed = { destroyed.get() },
                onCancel = cancelRef,
                ioWork = {
                    SslErrorPolicy.evaluateStoredOverride(
                        info = info,
                        overrideRepo = dependencies.sslOverrides,
                        nowMs = clock(),
                    )
                },
                onMainResult = { hasStoredOverride ->
                    if (hasStoredOverride) {
                        proceedOnce()
                    } else {
                        callbacks.onSslError(info) { action ->
                            handleSslErrorAction(action, info, proceedOnce, cancelRef)
                        }
                    }
                },
            )
        }
    }

    private fun handleSslErrorAction(
        action: SslErrorAction,
        info: SslCertificateInfo,
        proceedOnce: () -> Unit,
        cancelOnce: () -> Unit,
    ) {
        if (destroyed.get()) {
            cancelOnce()
            return
        }
        when (action) {
            SslErrorAction.Cancel -> cancelOnce()
            is SslErrorAction.ProceedOnce -> proceedOnce()
            is SslErrorAction.ProceedAndRemember -> {
                val normalizedHost = action.host.trim().lowercase(Locale.US)
                val infoHost = info.host.trim().lowercase(Locale.US)
                val normalizedSpki = action.spkiSha256Hex.trim().lowercase(Locale.US)
                val validTtl = SslErrorPolicy.validateTtlSeconds(action.ttlSeconds)
                val spkiMatches = info.spkiSha256Hex != null &&
                    normalizedSpki == info.spkiSha256Hex.trim().lowercase(Locale.US)

                if (
                    normalizedHost.isEmpty() ||
                    normalizedHost != infoHost ||
                    !SslErrorPolicy.isValidSpkiSha256Hex(normalizedSpki) ||
                    !spkiMatches ||
                    validTtl == null
                ) {
                    cancelOnce()
                    return
                }

                scope.launch(ioDispatcher) {
                    runSslIoStep(
                        mainDispatcher = mainDispatcher,
                        isDestroyed = { destroyed.get() },
                        onCancel = cancelOnce,
                        ioWork = {
                            dependencies.sslOverrides.grantOverride(
                                host = normalizedHost,
                                spkiSha256Hex = normalizedSpki,
                                ttlSeconds = validTtl,
                                nowMs = clock(),
                            )
                        },
                        onMainResult = { proceedOnce() },
                    )
                }
            }
        }
    }

    override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail?): Boolean {
        val failingUrl = view.url?.takeIf { it.isNotBlank() } ?: lastFailedUrl
        val didCrash = detail?.didCrash() ?: true
        callbacks.onProgressChanged(100)
        callbacks.onPageFinished(failingUrl.orEmpty(), null)
        onRendererProcessGone(didCrash, failingUrl)
        return true
    }

    private fun injectPolyfills(view: WebView) {
        view.evaluateJavascript(JsInjectionScripts.CLIPBOARD_POLYFILL_IIFE_JS, null)
        view.evaluateJavascript(JsInjectionScripts.WINDOW_PRINT_POLYFILL_IIFE_JS, null)
    }

    internal companion object {
        private const val ABOUT_BLANK: String = "about:blank"
        private const val SUBRESOURCE_HYDRATION_TIMEOUT_MS: Long = 2_000L

        internal fun dispatchNavigationDecision(
            decision: NavigationDecision,
            dependencies: WebViewDependencies,
            callbacks: WebViewHostCallbacks,
            extraHeadersProvider: () -> Map<String, String>,
            postLoadUrl: (url: String, headers: Map<String, String>) -> Unit,
            launchSpecialHandler: (SpecialUrlHandler, String) -> Unit,
            onBeforeMainFrameUrlLoad: (url: String) -> Boolean = { false },
        ): Boolean = when (decision) {
            is NavigationDecision.InvokeSpecialHandler -> {
                launchSpecialHandler(decision.handler, decision.url)
                true
            }

            is NavigationDecision.Blocked -> {
                callbacks.onPageBlocked(decision.url, decision.reason)
                true
            }

            is NavigationDecision.BlockSubframe -> {
                callbacks.onResourceBlocked(decision.url)
                true
            }

            is NavigationDecision.LaunchNonHttpIntent -> {
                dependencies.externalIntentLauncher.launchNonHttpUri(decision.url)
                true
            }

            is NavigationDecision.ReloadCleanedUrl -> {
                dependencies.trackingCleaner.onTrackingParamsRemoved(decision.removedParamCount)
                onBeforeMainFrameUrlLoad(decision.cleanedUrl).let { }
                postLoadUrl(decision.cleanedUrl, extraHeadersProvider())
                true
            }

            is NavigationDecision.AllowSubframe -> false

            is NavigationDecision.AllowInApp -> {
                if (onBeforeMainFrameUrlLoad(decision.url)) {
                    postLoadUrl(decision.url, extraHeadersProvider())
                    true
                } else {
                    false
                }
            }

            is NavigationDecision.RouteExternalBrowser -> {
                if (!callbacks.onOpenExternalHttpUrl(decision.url)) {
                    dependencies.externalIntentLauncher.launchExternalHttpUrl(decision.url)
                }
                true
            }

            is NavigationDecision.RouteToSandbox -> {
                callbacks.onRouteToSandbox(
                    url = decision.url,
                    targetSandboxId = decision.targetSandboxId,
                    matchedPattern = decision.matchedPattern,
                )
                true
            }

            is NavigationDecision.RouteToIncognito -> {
                callbacks.onRouteToIncognito(decision.url)
                true
            }
        }

        internal fun shouldBlockHttpForProxy(
            proxyGate: ProxyGateProvider,
            scheme: String?,
        ): Boolean {
            if (!proxyGate.isProxyBlocked()) return false
            return scheme.equals("http", ignoreCase = true) || scheme.equals("https", ignoreCase = true)
        }

        internal fun evaluateNavigationRequest(
            url: String,
            dependencies: WebViewDependencies,
            navigationEngine: NavigationDecisionEngine,
            incognito: Boolean,
            primaryHostEtldPlusOneProvider: () -> String?,
            settings: CoreWebViewSettings,
            specialUrlHandlers: List<SpecialUrlHandler> = emptyList(),
            isForMainFrame: Boolean = true,
            hasGesture: Boolean = true,
            currentSandboxId: SandboxId = SandboxId.BuiltIn(if (incognito) Sandbox.INCOGNITO else Sandbox.DEFAULT),
            outboundContainmentMode: OutboundContainmentMode = OutboundContainmentMode.ALLOW_ALL,
            isLaunchedExplicitlyByKey: Boolean = false,
            assignedLiteAppSandboxKey: String? = null,
        ): NavigationDecision {
            val currentPrimaryHost = primaryHostEtldPlusOneProvider()
            val isExplicitHomeHost = if (isForMainFrame) {
                computeIsExplicitLiteAppHomeHost(
                    url = url,
                    isLaunchedExplicitlyByKey = isLaunchedExplicitlyByKey,
                    assignedLiteAppSandboxKey = assignedLiteAppSandboxKey,
                    currentSandboxId = currentSandboxId,
                    primaryHostEtldPlusOne = currentPrimaryHost,
                    effectiveTldPlusOne = dependencies.contentBlocker::effectiveTldPlusOne,
                )
            } else {
                false
            }
            return navigationEngine.evaluate(
                url = url,
                settings = settings,
                incognito = incognito,
                primaryHostEtldPlusOne = currentPrimaryHost,
                specialUrlHandlers = specialUrlHandlers,
                isForMainFrame = isForMainFrame,
                hasGesture = hasGesture,
                currentSandboxId = currentSandboxId,
                outboundContainmentMode = outboundContainmentMode,
                isExplicitLiteAppHomeHost = isExplicitHomeHost,
                domainContainmentResolver = dependencies.domainContainmentPolicy::resolveOwnerForUrl,
                isProxyBlocked = dependencies.proxyGate.isProxyBlocked(),
                domainContainmentHostResolver = dependencies.domainContainmentPolicy::resolveOwnerForHost,
            )
        }

        internal fun computeIsExplicitLiteAppHomeHost(
            url: String,
            isLaunchedExplicitlyByKey: Boolean,
            assignedLiteAppSandboxKey: String?,
            currentSandboxId: SandboxId,
            primaryHostEtldPlusOne: String?,
            effectiveTldPlusOne: (String) -> String?,
        ): Boolean {
            if (!isLaunchedExplicitlyByKey) return false
            if (assignedLiteAppSandboxKey == null || assignedLiteAppSandboxKey != currentSandboxId.storageKey) {
                return false
            }
            val primaryEtld = NavigationDecisionEngine.normalizeHttpHost(primaryHostEtldPlusOne) ?: return false
            val host = NavigationDecisionEngine.normalizeHttpHost(url.trim().toHttpUrlOrNull()?.host) ?: return false
            val targetEtld = runCatching { effectiveTldPlusOne(host) }.getOrNull()
                ?.let(NavigationDecisionEngine::normalizeHttpHost)
                ?: host
            return primaryEtld.equals(targetEtld, ignoreCase = true)
        }

        internal fun evaluateSubresourceBlocked(
            contentBlocker: ContentBlockerEvaluator,
            host: String?,
            hydrationTimeoutMs: Long = SUBRESOURCE_HYDRATION_TIMEOUT_MS,
        ): Boolean {
            if (!contentBlocker.isHydrated()) {
                try {
                    contentBlocker.ensureHydratedForSubresourceBlocking(hydrationTimeoutMs)
                } catch (_: Throwable) {
                }
            }
            return runCatching {
                contentBlocker.isHostBlocked(host, checkEtld = true)
            }.getOrDefault(false)
        }

        internal suspend inline fun <T> runSslIoStep(
            mainDispatcher: CoroutineDispatcher,
            crossinline isDestroyed: () -> Boolean,
            crossinline onCancel: () -> Unit,
            crossinline ioWork: suspend () -> T,
            crossinline onMainResult: (T) -> Unit,
        ) {
            try {
                val result = ioWork()
                withContext(mainDispatcher) {
                    if (isDestroyed()) {
                        onCancel()
                    } else {
                        onMainResult(result)
                    }
                }
            } catch (ce: CancellationException) {
                if (!isDestroyed()) {
                    withContext(NonCancellable + mainDispatcher) {
                        onCancel()
                    }
                }
                throw ce
            } catch (_: Throwable) {
                if (!isDestroyed()) {
                    withContext(NonCancellable + mainDispatcher) {
                        onCancel()
                    }
                }
            }
        }
    }
}
