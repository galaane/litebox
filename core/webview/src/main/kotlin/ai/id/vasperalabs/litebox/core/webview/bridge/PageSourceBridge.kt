package ai.id.vasperalabs.litebox.core.webview.bridge

import android.webkit.JavascriptInterface

/** `@JavascriptInterface` bridge registered as `"pageSrc"` forwarding page HTML asynchronously off the JS thread. */
class PageSourceBridge(
    private val onSourceReceived: (url: String, src: String) -> Unit,
) {
    /** Receives `(url, src)` from `onPageFinished` JS injection and forwards it immediately without blocking. */
    @JavascriptInterface
    fun srcReady(url: String, src: String) {
        onSourceReceived(url, src)
    }
}
