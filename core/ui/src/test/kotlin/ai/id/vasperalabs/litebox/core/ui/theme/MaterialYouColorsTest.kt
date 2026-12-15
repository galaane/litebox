package ai.id.vasperalabs.litebox.core.ui.theme

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class MaterialYouColorsTest {
    @Test
    fun collectMaterialYouColorTokens_lightAndDarkSchemes_returnsAll36FormattedTokens() {
        val hexPattern = Regex("^#[0-9A-F]{6}([0-9A-F]{2})?$")
        val schemes = listOf(LiteBoxLightColorScheme, LiteBoxDarkColorScheme)

        for (scheme in schemes) {
            val tokens = collectMaterialYouColorTokens(scheme)
            assertEquals(36, tokens.size)
            assertEquals(36, tokens.map { it.name }.distinct().size)
            assertTrue(tokens.all { it.name.isNotBlank() })
            assertTrue(tokens.all { hexPattern.matches(it.hexLabel) })

            val names = tokens.map { it.name }.toSet()
            assertTrue("Primary" in names)
            assertTrue("Surface Tint" in names)
            assertTrue("Surface Dim" in names)
            assertTrue("Surface Container Highest" in names)
        }
    }
}
