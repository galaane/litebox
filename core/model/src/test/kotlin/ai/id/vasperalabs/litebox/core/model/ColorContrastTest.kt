package ai.id.vasperalabs.litebox.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ColorContrastTest {
    @Test
    fun contrastRatio_blackAndWhite_returns21AndSymmetric() {
        val white = 0xFFFFFFFF.toInt()
        val black = 0xFF000000.toInt()

        assertEquals(1.0f, ColorContrast.bt601Luminance(white), 0.0001f)
        assertEquals(0.0f, ColorContrast.bt601Luminance(black), 0.0001f)
        assertEquals(1.0, ColorContrast.wcagRelativeLuminance(white), 0.0001)
        assertEquals(0.0, ColorContrast.wcagRelativeLuminance(black), 0.0001)

        assertEquals(21.0, ColorContrast.contrastRatio(white, black), 0.01)
        assertEquals(21.0, ColorContrast.contrastRatio(black, white), 0.01)
    }

    @Test
    fun contrastRatio_translucentForeground_compositesOverOpaqueBackground() {
        val black = 0xFF000000.toInt()
        val transparentWhite = 0x00FFFFFF
        val translucentWhite = 0x80FFFFFF.toInt()

        assertEquals(1.0, ColorContrast.contrastRatio(transparentWhite, black), 0.01)
        val halfWhiteContrast = ColorContrast.contrastRatio(translucentWhite, black)
        assertTrue(halfWhiteContrast > 1.0 && halfWhiteContrast < 21.0)
    }

    @Test
    fun pickHigherContrastForeground_all20Sandboxes_maximizesContrastAndSatisfiesWcag() {
        val brightSandboxes = setOf(
            Sandbox.YELLOW,
            Sandbox.LIME,
            Sandbox.CYAN,
            Sandbox.AMBER,
            Sandbox.PINK,
        )
        val darkSandboxes = setOf(
            Sandbox.PURPLE,
            Sandbox.CRIMSON,
            Sandbox.TEAL,
            Sandbox.INDIGO,
            Sandbox.BROWN,
        )

        val coloredSandboxes = Sandbox.entries.filter { SandboxPalette.colorArgb(it) != null }
        assertEquals(20, coloredSandboxes.size)

        for (sandbox in coloredSandboxes) {
            val bg = SandboxPalette.colorArgb(sandbox)!!
            val picked = ColorContrast.pickHigherContrastForeground(bg)
            val alternate = if (picked == ColorContrast.LIGHT_INK_ARGB) {
                ColorContrast.DARK_INK_ARGB
            } else {
                ColorContrast.LIGHT_INK_ARGB
            }

            val pickedContrast = ColorContrast.contrastRatio(picked, bg)
            val alternateContrast = ColorContrast.contrastRatio(alternate, bg)

            assertTrue("Expected picked >= alternate for $sandbox", pickedContrast >= alternateContrast)
            assertTrue("Expected contrast >= 3.0 for $sandbox, got $pickedContrast", pickedContrast >= 3.0)

            if (sandbox in brightSandboxes) {
                assertEquals("Expected DARK_INK_ARGB for $sandbox", ColorContrast.DARK_INK_ARGB, picked)
                assertTrue("Expected >= 4.5 for $sandbox, got $pickedContrast", pickedContrast >= 4.5)
            }
            if (sandbox in darkSandboxes) {
                assertEquals("Expected LIGHT_INK_ARGB for $sandbox", ColorContrast.LIGHT_INK_ARGB, picked)
                assertTrue("Expected >= 4.5 for $sandbox, got $pickedContrast", pickedContrast >= 4.5)
            }
        }
    }
}
