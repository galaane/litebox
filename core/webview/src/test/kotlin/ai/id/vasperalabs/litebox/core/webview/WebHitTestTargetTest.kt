package ai.id.vasperalabs.litebox.core.webview

import android.webkit.WebView
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class WebHitTestTargetTest {
    @Test
    fun resolveHitTestTarget_imageAndLinkTypes_mapsKindAndTrimsUrl() {
        assertEquals(
            WebHitTestTarget(WebHitTestKind.IMAGE, "https://cdn.example/photo.png"),
            resolveHitTestTarget(
                hitType = WebView.HitTestResult.IMAGE_TYPE,
                extra = "  https://cdn.example/photo.png  ",
            ),
        )
        assertEquals(
            WebHitTestTarget(WebHitTestKind.IMAGE, "https://cdn.example/linked-photo.webp"),
            resolveHitTestTarget(
                hitType = WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE,
                extra = "\thttps://cdn.example/linked-photo.webp\n",
            ),
        )
        assertEquals(
            WebHitTestTarget(WebHitTestKind.LINK, "https://example.com/article"),
            resolveHitTestTarget(
                hitType = WebView.HitTestResult.SRC_ANCHOR_TYPE,
                extra = "  https://example.com/article ",
            ),
        )

        val nonTargetTypes = listOf(
            WebView.HitTestResult.EDIT_TEXT_TYPE,
            WebView.HitTestResult.PHONE_TYPE,
            WebView.HitTestResult.EMAIL_TYPE,
            WebView.HitTestResult.GEO_TYPE,
            WebView.HitTestResult.UNKNOWN_TYPE,
        )
        for (hitType in nonTargetTypes) {
            assertNull(
                "Expected null for hitType=$hitType",
                resolveHitTestTarget(hitType = hitType, extra = "https://example.com/ignored"),
            )
        }

        val targetTypes = listOf(
            WebView.HitTestResult.IMAGE_TYPE,
            WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE,
            WebView.HitTestResult.SRC_ANCHOR_TYPE,
        )
        for (hitType in targetTypes) {
            assertNull(resolveHitTestTarget(hitType = hitType, extra = null))
            assertNull(resolveHitTestTarget(hitType = hitType, extra = ""))
            assertNull(resolveHitTestTarget(hitType = hitType, extra = "   \t\n  "))
        }
    }
}
