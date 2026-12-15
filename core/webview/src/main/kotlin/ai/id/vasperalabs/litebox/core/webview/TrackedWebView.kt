package ai.id.vasperalabs.litebox.core.webview

import android.content.Context
import android.util.AttributeSet
import android.webkit.WebView

/** `WebView` subclass that records the latest scroll offsets for host scroll-state coordination. */
class TrackedWebView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = android.R.attr.webViewStyle,
) : WebView(context, attrs, defStyleAttr) {
    private var lastScrollX: Int = 0
    private var lastScrollY: Int = 0

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        lastScrollX = l
        lastScrollY = t
    }

    /** Returns the most recently observed horizontal scroll offset in pixels. */
    fun getWebViewScrollX(): Int = lastScrollX

    /** Returns the most recently observed vertical scroll offset in pixels. */
    fun getWebViewScrollY(): Int = lastScrollY
}
