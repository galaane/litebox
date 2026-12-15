package ai.id.vasperalabs.litebox.core.webview

import ai.id.vasperalabs.litebox.core.model.CoreWebViewSettings
import ai.id.vasperalabs.litebox.core.model.OutboundContainmentMode
import ai.id.vasperalabs.litebox.core.model.Permissions
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxId
import uniffi.litebox_core.ExtractedArticle
import uniffi.litebox_core.PageMetadata
import uniffi.litebox_core.WebManifestResult

/** Reason a top-level navigation or subresource load was blocked by LiteBox policy. */
enum class PageBlockReason {
    CONTENT_BLOCKER,
    APP_INSTALL_ATTEMPT,
    NON_HTTP_URL,
    DOMAIN_CONTAINMENT,
    PROXY_UNAVAILABLE,
}

/** Main-frame navigation failure reported by Chromium WebView. */
data class WebNavigationError(
    val url: String,
    val errorCode: Int,
    val description: String,
    val unsupportedScheme: Boolean,
)

/** Certificate and SPKI digest metadata extracted from an untrusted TLS error challenge. */
data class SslCertificateInfo(
    val primaryError: Int,
    val failingUrl: String,
    val host: String,
    val spkiSha256Hex: String?,
    val issuedToCn: String?,
    val issuedByCn: String?,
    val validNotBeforeMs: Long?,
    val validNotAfterMs: Long?,
)

/** Host decision for an SSL/TLS error challenge, defaulting fail-closed to [Cancel]. */
sealed interface SslErrorAction {
    /** Reject the untrusted certificate and cancel the WebView load. */
    data object Cancel : SslErrorAction

    /** Proceed once in memory for this single challenge without persisting any override. */
    data class ProceedOnce(val host: String) : SslErrorAction

    /** Proceed and persist a bounded override scoped strictly to ([host], [spkiSha256Hex]). */
    data class ProceedAndRemember(
        val host: String,
        val spkiSha256Hex: String,
        val ttlSeconds: Long,
    ) : SslErrorAction
}

/** HTTP Basic/Digest authentication challenge metadata. */
data class HttpAuthChallenge(
    val host: String,
    val realm: String,
)

/** URI scheme classification for a WebView download request. */
enum class DownloadScheme {
    BLOB,
    HTTP,
    HTTPS,
    DATA,
}

/** Pending download request emitted from Chromium or `blob:`/`data:` handlers. */
data class DownloadRequest(
    val url: String,
    val suggestedFilename: String,
    val mimeType: String,
    val scheme: DownloadScheme,
    val contentDisposition: String? = null,
    val userAgent: String? = null,
    val referrerCookie: String? = null,
    val referrerUrl: String? = null,
    val clientHintHeaders: Map<String, String> = emptyMap(),
    val isEphemeralIncognito: Boolean = false,
    val isEphemeralContainer: Boolean = isEphemeralIncognito,
)

/** Snapshot of active WebView UA, Referer, and Chromium Client Hints forwarded to HTTP(S) downloads. */
data class DownloadHeaderSnapshot(
    val userAgent: String? = null,
    val referrerUrl: String? = null,
    val clientHintHeaders: Map<String, String> = emptyMap(),
)

/** Terminal completion or failure event emitted after handling a download. */
data class DownloadCompletionEvent(
    val scheme: DownloadScheme,
    val filename: String,
    val mimeType: String,
    val contentUriString: String?,
    val downloadManagerId: Long? = null,
    val success: Boolean,
    val errorMessage: String? = null,
    val isEphemeralIncognito: Boolean = false,
    val isEphemeralContainer: Boolean = isEphemeralIncognito,
)

/** Extracted page metadata, optional Web App Manifest, and optional Reader article. */
data class WebViewPageMetadataEvent(
    val pageUrl: String,
    val metadata: PageMetadata,
    val manifest: WebManifestResult? = null,
    val article: ExtractedArticle? = null,
)

/** Main-frame special URL interceptor (for example `.user.js` or `.litebox` imports). */
data class SpecialUrlHandler(
    val id: String,
    val matches: (url: String) -> Boolean,
    val onHandle: suspend (url: String) -> Unit,
)

/** Immutable configuration used to initialize a [CoreWebView] instance. */
data class CoreWebViewConfig(
    val tag: String,
    val incognito: Boolean = false,
    val primaryHostEtldPlusOne: String? = null,
    val supportsPopupWindows: Boolean = false,
    val initialSettings: CoreWebViewSettings = CoreWebViewSettings(),
    val initialPermissions: Permissions = Permissions(),
    val shouldFetchFaviconsAggressively: Boolean = false,
    val shouldSuppressJsAlerts: Boolean = false,
    val isDebugBuild: Boolean = BuildConfig.DEBUG,
    val sandboxId: SandboxId = SandboxId.BuiltIn(Sandbox.DEFAULT),
    val webViewProfileName: String? = null,
    val isEphemeralContainer: Boolean = false,
    val outboundContainmentMode: OutboundContainmentMode = OutboundContainmentMode.ALLOW_ALL,
    val isLaunchedExplicitlyByKey: Boolean = false,
    val assignedLiteAppSandboxKey: String? = null,
    val extractPageSource: Boolean = true,
)
