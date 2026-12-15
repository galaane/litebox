package ai.id.vasperalabs.litebox.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class SandboxPaletteTest {
    @Test
    fun colorArgb_all22Sandboxes_matchesExpectedHexesAndNullDefaults() {
        val expected = mapOf(
            Sandbox.DEFAULT to null,
            Sandbox.INCOGNITO to null,
            Sandbox.RED to 0xFFFF1744.toInt(),
            Sandbox.GREEN to 0xFF388E3C.toInt(),
            Sandbox.BLUE to 0xFF2979FF.toInt(),
            Sandbox.PURPLE to 0xFF4A148C.toInt(),
            Sandbox.YELLOW to 0xFFFFEA00.toInt(),
            Sandbox.PINK to 0xFFFF80AB.toInt(),
            Sandbox.ORANGE to 0xFFFF9100.toInt(),
            Sandbox.BROWN to 0xFF6D4C41.toInt(),
            Sandbox.LIME to 0xFFC6FF00.toInt(),
            Sandbox.CYAN to 0xFF84FFFF.toInt(),
            Sandbox.CRIMSON to 0xFFB71C1C.toInt(),
            Sandbox.VIOLET to 0xFF8E24AA.toInt(),
            Sandbox.LAVENDER to 0xFF7986CB.toInt(),
            Sandbox.OLIVE to 0xFF9E9D24.toInt(),
            Sandbox.INDIGO to 0xFF3F51B5.toInt(),
            Sandbox.TEAL to 0xFF00695C.toInt(),
            Sandbox.AQUAMARINE to 0xFF26A69A.toInt(),
            Sandbox.BRICK to 0xFFBF360C.toInt(),
            Sandbox.AMBER to 0xFFFFCA28.toInt(),
            Sandbox.TANGERINE to 0xFFE65100.toInt(),
        )

        assertEquals(22, Sandbox.entries.size)
        assertNull(SandboxPalette.colorArgb(Sandbox.DEFAULT))
        assertNull(SandboxPalette.colorArgb(Sandbox.INCOGNITO))
        for (sandbox in Sandbox.entries) {
            assertEquals("Mismatch for $sandbox", expected.getValue(sandbox), SandboxPalette.colorArgb(sandbox))
        }
    }

    @Test
    fun parseThemeColorOrDefault_validFormatsAndInvalidInputs_parsesOrFallsBack() {
        assertEquals(0xFF007FEF.toInt(), SandboxPalette.DEFAULT_LITE_APP_COLOR_ARGB)
        assertEquals(0xFF666666.toInt(), SandboxPalette.DEFAULT_MONOGRAM_NEUTRAL_ARGB)
        assertEquals(0xFFEB5757.toInt(), SandboxPalette.APP_THEME_ACCENT_ARGB)

        assertEquals(0xFFFF00AA.toInt(), SandboxPalette.parseThemeColorOrDefault("#f0a"))
        assertEquals(0x88FF00AA.toInt(), SandboxPalette.parseThemeColorOrDefault("#8f0a"))
        assertEquals(0xFF1565C0.toInt(), SandboxPalette.parseThemeColorOrDefault("#1565c0"))
        assertEquals(0x801565C0.toInt(), SandboxPalette.parseThemeColorOrDefault("#801565c0"))

        assertEquals(
            SandboxPalette.DEFAULT_LITE_APP_COLOR_ARGB,
            SandboxPalette.parseThemeColorOrDefault(null),
        )
        assertEquals(
            SandboxPalette.DEFAULT_LITE_APP_COLOR_ARGB,
            SandboxPalette.parseThemeColorOrDefault(""),
        )
        assertEquals(
            SandboxPalette.DEFAULT_LITE_APP_COLOR_ARGB,
            SandboxPalette.parseThemeColorOrDefault("#zzzzzz"),
        )
        assertEquals(
            SandboxPalette.DEFAULT_LITE_APP_COLOR_ARGB,
            SandboxPalette.parseThemeColorOrDefault("123456"),
        )
        assertEquals(
            SandboxPalette.DEFAULT_MONOGRAM_NEUTRAL_ARGB,
            SandboxPalette.parseThemeColorOrDefault("#xyz", SandboxPalette.DEFAULT_MONOGRAM_NEUTRAL_ARGB),
        )
    }
}
