package ai.id.vasperalabs.litebox.core.webview.bridge

import android.os.Handler
import android.os.Looper
import android.webkit.JavascriptInterface

/** `@JavascriptInterface` bridge registered as `"printing"` dispatching `window.print()` onto the Main Looper. */
class PrintingBridge(
    private val mainHandler: Handler = Handler(Looper.getMainLooper()),
    private val onPrintRequested: () -> Unit,
) {
    /** Posts the host `PrintManager` print request onto [mainHandler] without blocking Chromium's JS thread. */
    @JavascriptInterface
    fun print() {
        mainHandler.post { onPrintRequested() }
    }
}
