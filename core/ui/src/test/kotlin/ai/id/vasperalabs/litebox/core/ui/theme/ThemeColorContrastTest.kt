package ai.id.vasperalabs.litebox.core.ui.theme

import ai.id.vasperalabs.litebox.core.model.ColorContrast
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxPalette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ThemeColorContrastTest {
    @Test
    fun presets_all22UniqueHexes_achieveWcagAaWithToolbarInk() {
        val swatches = ThemeColorPresets.swatches
        assertEquals(22, swatches.size)

        val hexPattern = Regex("^#[0-9A-F]{6}$")
        val hexes = swatches.map { it.hexColor }
        assertEquals(22, hexes.distinct().size)

        for (swatch in swatches) {
            assertTrue(
                "Preset hex '${swatch.hexColor}' is not uppercase #RRGGBB",
                hexPattern.matches(swatch.hexColor),
            )
            val backgroundArgb = SandboxPalette.parseThemeColorOrDefault(swatch.hexColor)
            val inkArgb = ThemeColorPresets.pickToolbarInkArgb(backgroundArgb)
            val ratio = ThemeColorPresets.contrastRatioForBackground(backgroundArgb)
            assertEquals(ColorContrast.contrastRatio(inkArgb, backgroundArgb), ratio, 0.0001)
            assertTrue(
                "Preset ${swatch.hexColor} contrast $ratio < 4.5",
                ratio >= 4.5,
            )
        }

        val sandboxCheckList = listOf(
            Sandbox.YELLOW,
            Sandbox.LIME,
            Sandbox.CYAN,
            Sandbox.RED,
            Sandbox.GREEN,
            Sandbox.BLUE,
        )
        for (sandbox in sandboxCheckList) {
            val argb = SandboxPalette.colorArgb(sandbox)!!
            val ratio = ThemeColorPresets.contrastRatioForBackground(argb)
            assertTrue("Sandbox $sandbox contrast $ratio < 4.5", ratio >= 4.5)
        }
    }
}
