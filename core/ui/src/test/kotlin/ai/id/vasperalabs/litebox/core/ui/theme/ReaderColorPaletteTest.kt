package ai.id.vasperalabs.litebox.core.ui.theme

import ai.id.vasperalabs.litebox.core.model.ColorContrast
import ai.id.vasperalabs.litebox.core.model.ReaderColorTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderColorPaletteTest {
    @Test
    fun tokensFor_all4Themes_meetWcagAaForForegroundLinksAndControls() {
        val expectedColors = mapOf(
            ReaderColorTheme.LIGHT to Triple(0xFFEEEEEE.toInt(), 0xFF212121.toInt(), 0xFF1565C0.toInt()),
            ReaderColorTheme.SEPIA to Triple(0xFFF9F1E5.toInt(), 0xFF212121.toInt(), 0xFF1565C0.toInt()),
            ReaderColorTheme.DARK to Triple(0xFF212121.toInt(), 0xFFEEEEEE.toInt(), 0xFF81D4FA.toInt()),
            ReaderColorTheme.BLACK to Triple(0xFF000000.toInt(), 0xFFEEEEEE.toInt(), 0xFF81D4FA.toInt()),
        )

        val seenLabelRes = mutableSetOf<Int>()
        for (theme in ReaderColorTheme.entries) {
            val tokens = ReaderColorPalette.tokensFor(theme)
            val (expectedBg, expectedFg, expectedLink) = expectedColors.getValue(theme)

            assertEquals("theme mismatch for $theme", theme, tokens.theme)
            assertEquals("background mismatch for $theme", expectedBg, tokens.backgroundArgb)
            assertEquals("foreground mismatch for $theme", expectedFg, tokens.foregroundArgb)
            assertEquals("link mismatch for $theme", expectedLink, tokens.linkArgb)
            assertNotEquals("labelRes must be non-zero for $theme", 0, tokens.labelRes)
            assertTrue("labelRes must be distinct for $theme", seenLabelRes.add(tokens.labelRes))

            val fgRatio = ColorContrast.contrastRatio(tokens.foregroundArgb, tokens.backgroundArgb)
            assertTrue(
                "$theme foreground/background contrast $fgRatio < 4.5",
                fgRatio >= 4.5,
            )

            val linkRatio = ColorContrast.contrastRatio(tokens.linkArgb, tokens.backgroundArgb)
            assertTrue(
                "$theme link/background contrast $linkRatio < 4.5",
                linkRatio >= 4.5,
            )

            val controlRatio = ColorContrast.contrastRatio(
                tokens.onControlSurfaceArgb,
                tokens.controlSurfaceArgb,
            )
            assertTrue(
                "$theme onControlSurface/controlSurface contrast $controlRatio < 4.5",
                controlRatio >= 4.5,
            )
        }
        assertEquals(4, seenLabelRes.size)
    }
}
