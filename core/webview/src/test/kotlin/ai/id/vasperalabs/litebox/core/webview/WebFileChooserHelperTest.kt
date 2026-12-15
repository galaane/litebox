package ai.id.vasperalabs.litebox.core.webview

import org.junit.Assert.assertEquals
import org.junit.Test

class WebFileChooserHelperTest {
    @Test
    fun normalizeAcceptMimeType_imagesVideosAndMixed_simplifiesExpectedly() {
        assertEquals("image/*", WebFileChooserHelper.normalizeAcceptMimeType(arrayOf(".png", "image/jpeg")))
        assertEquals("video/*", WebFileChooserHelper.normalizeAcceptMimeType(arrayOf("video/mp4")))
        assertEquals("*/*", WebFileChooserHelper.normalizeAcceptMimeType(arrayOf("image/png", "application/pdf")))
        assertEquals("*/*", WebFileChooserHelper.normalizeAcceptMimeType(null))
        assertEquals("*/*", WebFileChooserHelper.normalizeAcceptMimeType(emptyArray()))
        assertEquals("*/*", WebFileChooserHelper.normalizeAcceptMimeType(arrayOf("   ")))
    }
}
