package ai.id.vasperalabs.litebox.core.ui.icons

import coil3.size.Dimension
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AndroidSvgSniffTest {
    @Test
    fun isSvgHeader_directXmlDeclCommentAndNonSvg_detectsAccurately() {
        assertTrue(AndroidSvgDecoder.isSvgHeader("<svg xmlns=\"http://www.w3.org/2000/svg\"></svg>".toByteArray()))
        assertTrue(AndroidSvgDecoder.isSvgHeader("<?xml version=\"1.0\"?><!-- c --><SVG viewBox=\"0 0 24 24\"/>".toByteArray()))
        assertFalse(AndroidSvgDecoder.isSvgHeader(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)))
        assertFalse(AndroidSvgDecoder.isSvgHeader("<html><body>Hello</body></html>".toByteArray()))
    }

    @Test
    fun resolveCanvasDimensions_pixelsUndefinedAndOversized_clampsAndDefaults() {
        assertEquals(512 to 512, AndroidSvgDecoder.resolveCanvasDimensions(Dimension.Undefined, Dimension.Undefined))
        assertEquals(72 to 72, AndroidSvgDecoder.resolveCanvasDimensions(Dimension.Pixels(72), Dimension.Pixels(72)))
        assertEquals(1024 to 1024, AndroidSvgDecoder.resolveCanvasDimensions(Dimension.Pixels(4096), Dimension.Pixels(4096)))
        assertEquals(1 to 512, AndroidSvgDecoder.resolveCanvasDimensions(Dimension.Pixels(1), Dimension.Undefined))
        assertEquals(512 to 1024, AndroidSvgDecoder.resolveCanvasDimensions(Dimension.Undefined, Dimension.Pixels(2048)))
    }
}
