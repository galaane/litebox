package ai.id.vasperalabs.litebox.core.webview

import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Message
import android.view.View
import android.webkit.WebChromeClient
import ai.id.vasperalabs.litebox.core.model.CoreWebViewSettings
import ai.id.vasperalabs.litebox.core.model.DomainContainmentMatch
import ai.id.vasperalabs.litebox.core.model.EffectiveUserAgent
import ai.id.vasperalabs.litebox.core.model.EffectiveUserAgentSource
import ai.id.vasperalabs.litebox.core.model.PermissionCategory
import ai.id.vasperalabs.litebox.core.model.SandboxId
import kotlinx.coroutines.runBlocking
import uniffi.litebox_core.CleanedUrlResult
import java.io.File

/** Evaluates host/URL blocklists and PSL registrable domains without exposing SQLite handles. */
interface ContentBlockerEvaluator {
    /** Returns `true` once the process-local blocker engine has completed hydration. */
    fun isHydrated(): Boolean = false

    /** Suspends up to [timeoutMs] so the process-local blocker engine is hydrated before subresource checks. */
    suspend fun ensureHydratedForSubresource(timeoutMs: Long = 2_000L)

    /** Ensures the process-local blocker engine is hydrated synchronously up to [timeoutMs] before subresource checks. */
    fun ensureHydratedForSubresourceBlocking(timeoutMs: Long = 2_000L) {
        if (isHydrated()) return
        runBlocking {
            ensureHydratedForSubresource(timeoutMs)
        }
    }

    /** Returns `true` when [host] (or any parent domain up to its eTLD+1 when [checkEtld] is `true`) is blocked. */
    fun isHostBlocked(host: String?, checkEtld: Boolean = true): Boolean

    /** Returns `true` when [url]'s host is blocked. */
    fun isUrlBlocked(url: String, checkEtld: Boolean = true): Boolean

    /** Computes the registrable eTLD+1 domain for [host], or `null` if unknown or an IP address. */
    fun effectiveTldPlusOne(host: String): String?
}

/** Strips tracking redirects/parameters and records removal counters off the Main thread. */
interface TrackingUrlCleaner {
    /** Returns the cached tracking-protection enabled state without performing blocking I/O. */
    fun isEnabled(): Boolean

    /** Refreshes the cached enabled flag from preferences across process boundaries. */
    suspend fun refreshEnabled()

    /** Unwraps redirectors and removes tracked query parameters from [rawUrl]. */
    fun cleanUrl(rawUrl: String): CleanedUrlResult

    /** Records [removedCount] stripped tracking parameters asynchronously. */
    fun onTrackingParamsRemoved(removedCount: Int)
}

/** Stores and validates temporary TLS certificate overrides keyed by `(host, spkiSha256Hex)`. */
interface SslOverrideRepository {
    /** Returns `true` when an unexpired override matches ([host], [spkiSha256Hex]) at [nowMs]. */
    suspend fun isAllowed(host: String, spkiSha256Hex: String, nowMs: Long): Boolean

    /** Persists a bounded override for ([host], [spkiSha256Hex]) valid for [ttlSeconds] from [nowMs]. */
    suspend fun grantOverride(host: String, spkiSha256Hex: String, ttlSeconds: Long, nowMs: Long)

    /** Clears ephemeral session overrides (no-op for persistent normal-mode storage). */
    suspend fun clearSessionOverrides() {}

    /** Clears all persisted overrides scoped to [sandboxId]. */
    suspend fun clearForSandbox(sandboxId: SandboxId) {}
}

/** Checks whether a third-party authentication URL belongs to the in-app OAuth allowlist. */
interface OAuthAllowlistEvaluator {
    /** Pre-warms the OAuth allowlist in memory off the Main thread. */
    suspend fun warmUp()

    /** Returns `true` synchronously without network I/O when [url] matches an OAuth host. */
    fun isOAuthUrlImmediate(url: String): Boolean

    /** Fast host-only check when caller already parsed and normalized [normalizedHost]. */
    fun isOAuthHostImmediate(normalizedHost: String, fallbackUrl: String): Boolean =
        isOAuthUrlImmediate(fallbackUrl)
}

/** Fetches Web App Manifest payloads using validated HTTPS or loopback HTTP transport. */
interface PageMetadataFetcher {
    /** Downloads manifest JSON from [url] capped at [maxBytes]. */
    suspend fun fetchManifestJson(url: String, maxBytes: Long = 1_048_576L): Result<String>
}

/** Provides download post-action preferences to [WebDownloadManager]. */
interface WebDownloadPreferenceProvider {
    /** Returns `true` when completed downloads should be opened automatically. */
    suspend fun isOpenAfterDownloading(): Boolean
}

/** Emits user notifications for saved `blob:` and `data:` downloads. */
interface WebNotificationHelper {
    /** Posts a notification for [filename] saved at [contentUri] with an optional [autoOpenIntent]. */
    fun notifyBlobSaved(
        filename: String,
        mimeType: String,
        contentUri: Uri,
        autoOpenIntent: Intent?,
    )
}

/** Requests Android OS runtime permissions on behalf of [CoreWebChromeClient]. */
interface RuntimePermissionRequester {
    /** Requests [permissions] and invokes [onResult], failing closed when no host launcher is wired. */
    fun requestRuntimePermissions(
        permissions: List<String>,
        onResult: (granted: Boolean) -> Unit,
    ) {
        onResult(false)
    }
}

/** Launches sanitized external `intent://` / non-HTTP URIs or external browser HTTP(S) URLs. */
interface ExternalIntentLauncher {
    /** Sanitizes and launches a non-HTTP(S) [rawUri], returning `true` if handled safely. */
    fun launchNonHttpUri(rawUri: String): Boolean

    /** Opens an external HTTP(S) [url] in the system browser or matching target, returning `true` if launched. */
    fun launchExternalHttpUrl(url: String): Boolean
}

/** Evaluates global per-domain UA rules and OAuth auto-fallback synchronously from cached process state. */
interface DomainUserAgentPolicyEvaluator {
    /** Synchronously resolves effective `(userAgent, desktopMode, source)` for main-frame or endpoint [url]. */
    fun resolveForUrl(url: String?, baseSettings: CoreWebViewSettings): EffectiveUserAgent
}

/** Default pass-through policy evaluator returning [EffectiveUserAgentSource.BaseProfile]. */
object NoOpDomainUserAgentPolicyEvaluator : DomainUserAgentPolicyEvaluator {
    override fun resolveForUrl(url: String?, baseSettings: CoreWebViewSettings): EffectiveUserAgent =
        EffectiveUserAgent(
            userAgent = baseSettings.userAgent,
            desktopMode = baseSettings.desktopMode,
            source = EffectiveUserAgentSource.BaseProfile,
        )
}

/** Evaluates cross-container domain containment rules synchronously from cached process state. */
interface DomainContainmentPolicyEvaluator {
    /** Returns the owning container match for [url], or `null` if no enabled rule matches. */
    fun resolveOwnerForUrl(url: String?): DomainContainmentMatch?

    /** Fast host-only lookup when caller already parsed and normalized [normalizedHost]. */
    fun resolveOwnerForHost(normalizedHost: String, fallbackUrl: String): DomainContainmentMatch? =
        resolveOwnerForUrl(fallbackUrl)
}

/** Default pass-through domain containment evaluator returning `null`. */
object NoOpDomainContainmentPolicyEvaluator : DomainContainmentPolicyEvaluator {
    override fun resolveOwnerForUrl(url: String?): DomainContainmentMatch? = null
}

/** Reports whether the active sandbox proxy is unavailable, requiring fail-closed HTTP(S) blocking. */
interface ProxyGateProvider {
    /** Returns `true` when HTTP(S) main-frame and subframe loads must fail closed with `PROXY_UNAVAILABLE`. */
    fun isProxyBlocked(): Boolean

    /** Returns `true` when an isolated sandbox process currently has an active proxy configuration. */
    fun isProxyActive(): Boolean = false
}

/** Default pass-through proxy gate reporting no active block. */
object NoOpProxyGateProvider : ProxyGateProvider {
    override fun isProxyBlocked(): Boolean = false
}

/** Tracks active in-process downloads so process-lifecycle reapers avoid killing active sandboxes. */
interface ActiveDownloadLeaseRegistry {
    /** Acquires an active-download lease that must be closed in a `finally` block when IO finishes. */
    fun acquireLease(): AutoCloseable
}

/** Default no-op [ActiveDownloadLeaseRegistry] used by `:main`, `:incognito`, and tests. */
object NoOpActiveDownloadLeaseRegistry : ActiveDownloadLeaseRegistry {
    private val noOpCloseable = AutoCloseable { }

    override fun acquireLease(): AutoCloseable = noOpCloseable
}

/** Downloads HTTP(S) payloads directly into an app-private Incognito file without touching system `DownloadManager`. */
interface EphemeralHttpDownloader {
    /** Downloads [url] with [headers] into [targetFile], failing if the payload exceeds [maxBytes]. */
    suspend fun downloadToFile(
        url: String,
        headers: Map<String, String>,
        targetFile: File,
        maxBytes: Long = DEFAULT_MAX_EPHEMERAL_DOWNLOAD_BYTES,
    ): Result<Unit>

    companion object {
        const val DEFAULT_MAX_EPHEMERAL_DOWNLOAD_BYTES: Long = 100L * 1024L * 1024L
    }
}

/** Immutable container of engine collaborators injected into [CoreWebView]. */
data class WebViewDependencies(
    val contentBlocker: ContentBlockerEvaluator,
    val trackingCleaner: TrackingUrlCleaner,
    val sslOverrides: SslOverrideRepository,
    val oAuthAllowlist: OAuthAllowlistEvaluator,
    val pageMetadataFetcher: PageMetadataFetcher,
    val downloadPreferences: WebDownloadPreferenceProvider,
    val notificationHelper: WebNotificationHelper,
    val runtimePermissionRequester: RuntimePermissionRequester = object : RuntimePermissionRequester {},
    val externalIntentLauncher: ExternalIntentLauncher,
    val chromeMajorVersionProvider: () -> String,
    val searchTemplateProvider: () -> String,
    val domainUserAgentPolicy: DomainUserAgentPolicyEvaluator = NoOpDomainUserAgentPolicyEvaluator,
    val ephemeralHttpDownloader: EphemeralHttpDownloader? = null,
    val domainContainmentPolicy: DomainContainmentPolicyEvaluator = NoOpDomainContainmentPolicyEvaluator,
    val proxyGate: ProxyGateProvider = NoOpProxyGateProvider,
    val activeDownloadLeases: ActiveDownloadLeaseRegistry = NoOpActiveDownloadLeaseRegistry,
)

/** Host callbacks notified by [CoreWebView], all providing safe fail-closed default implementations. */
interface WebViewHostCallbacks {
    /** Called when Chromium starts loading top-level [url]. */
    fun onPageStarted(url: String) {}

    /** Called when Chromium commits the first visual paint for [url]. */
    fun onPageCommitVisible(url: String) {}

    /** Called when Chromium finishes loading [url] with optional [title]. */
    fun onPageFinished(url: String, title: String?) {}

    /** Called when visited history updates for [url] and [title]. */
    fun onVisitedHistoryUpdated(url: String, title: String?) {}

    /** Called as page loading [progress] (`0..100`) changes. */
    fun onProgressChanged(progress: Int) {}

    /** Called when the active page [title] changes. */
    fun onTitleChanged(title: String?) {}

    /** Called when a higher-resolution favicon [bitmap] or touch [iconUrl] is received. */
    fun onIconChanged(bitmap: Bitmap?, iconUrl: String?) {}

    /** Called when a subresource request or blocked subframe targeting [url] is suppressed. */
    fun onResourceBlocked(url: String) {}

    /** Called when a top-level navigation to [url] is blocked for [reason]. */
    fun onPageBlocked(url: String, reason: PageBlockReason) {}

    /** Called when a main-frame navigation fails with [error]. */
    fun onNavigationError(error: WebNavigationError) {}

    /** Called when the WebView renderer process terminates; invoke [reloadAction] to reinitialize and reload. */
    fun onRenderProcessGone(
        didCrash: Boolean,
        failingUrl: String?,
        reloadAction: () -> Unit,
    ) {}

    /** Called on a TLS error challenge without a valid stored override; defaults fail-closed to [SslErrorAction.Cancel]. */
    fun onSslError(
        info: SslCertificateInfo,
        respond: (SslErrorAction) -> Unit,
    ) {
        respond(SslErrorAction.Cancel)
    }

    /** Called on HTTP authentication [challenge]; defaults fail-closed by invoking [cancel]. */
    fun onHttpAuthRequest(
        challenge: HttpAuthChallenge,
        proceed: (user: String, pass: String) -> Unit,
        cancel: () -> Unit,
    ) {
        cancel()
    }

    /** Called when site permission [category] is `UNKNOWN`; defaults fail-closed by invoking `onDecision(false)`. */
    fun onRequestPermission(
        category: PermissionCategory,
        resources: Array<String>,
        onDecision: (granted: Boolean) -> Unit,
    ) {
        onDecision(false)
    }

    /** Called when a previously denied site permission [category] is requested again. */
    fun onPermissionDenied(category: PermissionCategory) {}

    /** Called to launch an OS chooser [intent] for `<input type="file">`. */
    fun onRequestStartActivityForResult(intent: Intent) {}

    /** Gives the host an opportunity to handle external HTTP(S) [url]; returns `false` to fall back to [ExternalIntentLauncher]. */
    fun onOpenExternalHttpUrl(url: String): Boolean = false

    /** Called to attach a gesture-initiated popup WebView via [resultMsg]; returns `false` to reject. */
    fun onCreatePopupWindow(
        isUserGesture: Boolean,
        resultMsg: Message,
    ): Boolean = false

    /** Called when an active popup WebView requests closure. */
    fun onClosePopupWindow() {}

    /** Called when HTML5 media enters fullscreen with [view] and [callback]. */
    fun onShowFullScreen(
        view: View,
        callback: WebChromeClient.CustomViewCallback,
    ) {}

    /** Called when HTML5 media exits fullscreen. */
    fun onHideFullScreen() {}

    /** Called when a download [request] requires host handling or confirmation via [confirmHttpDownload]. */
    fun onDownloadRequested(
        request: DownloadRequest,
        confirmHttpDownload: (filename: String, mimeType: String) -> Unit,
    ) {}

    /** Called after a download finishes or fails with [event]. */
    fun onDownloadCompleted(event: DownloadCompletionEvent) {}

    /** Called when HTML metadata, manifest, and/or Reader article extraction completes. */
    fun onPageMetadataExtracted(event: WebViewPageMetadataEvent) {}

    /** Called after [settings] are applied to the underlying WebView. */
    fun onSettingsApplied(settings: CoreWebViewSettings) {}

    /** Called when the active effective User-Agent source changes (base profile, domain rule, or OAuth fallback). */
    fun onEffectiveUserAgentChanged(source: EffectiveUserAgentSource) {}

    /** Called when main-frame navigation to [url] is handed off to [targetSandboxId] via [matchedPattern]. */
    fun onRouteToSandbox(url: String, targetSandboxId: SandboxId, matchedPattern: String) {}

    /** Called when outbound navigation to [url] must be routed into `:incognito`. */
    fun onRouteToIncognito(url: String) {}
}
