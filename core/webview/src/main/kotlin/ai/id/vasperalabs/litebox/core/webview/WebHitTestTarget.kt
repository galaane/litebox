package ai.id.vasperalabs.litebox.core.webview

import android.webkit.WebView

/** Supported WebView long-press hit-test target categories surfaced to the context menu. */
enum class WebHitTestKind {
    IMAGE,
    LINK,
}

/** Normalized long-press target extracted from an Android WebView [WebView.HitTestResult]. */
data class WebHitTestTarget(
    val kind: WebHitTestKind,
    val url: String,
)

/**
 * Maps an Android WebView [hitType] and [extra] payload into a [WebHitTestTarget] for image or link hits,
 * returning `null` for plain text, unsupported hit types, or blank URLs.
 */
fun resolveHitTestTarget(hitType: Int, extra: String?): WebHitTestTarget? {
    val kind = when (hitType) {
        WebView.HitTestResult.IMAGE_TYPE,
        WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE,
        -> WebHitTestKind.IMAGE

        WebView.HitTestResult.SRC_ANCHOR_TYPE -> WebHitTestKind.LINK

        else -> return null
    }
    val trimmedUrl = extra?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    return WebHitTestTarget(kind = kind, url = trimmedUrl)
}
