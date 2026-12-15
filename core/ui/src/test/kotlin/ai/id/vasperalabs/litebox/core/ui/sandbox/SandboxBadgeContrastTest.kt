package ai.id.vasperalabs.litebox.core.ui.sandbox

import ai.id.vasperalabs.litebox.core.model.ColorContrast
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxPalette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SandboxBadgeContrastTest {
    @Test
    fun pickBadgeContentColorArgb_all20ColoredSandboxes_meetWcagAaFourPointFiveToOne() {
        val coloredSandboxes = Sandbox.entries.filter { SandboxPalette.colorArgb(it) != null }
        assertEquals(20, coloredSandboxes.size)
        assertEquals(0xFF000000.toInt(), PURE_BLACK_INK_ARGB)

        for (sandbox in coloredSandboxes) {
            val backgroundArgb = SandboxPalette.colorArgb(sandbox)!!
            val foregroundArgb = pickBadgeContentColorArgb(backgroundArgb)
            val ratio = ColorContrast.contrastRatio(foregroundArgb, backgroundArgb)
            assertTrue(
                "Sandbox $sandbox contrast $ratio < 4.5 (fg=0x${foregroundArgb.toUInt().toString(16)}, bg=0x${backgroundArgb.toUInt().toString(16)})",
                ratio >= 4.5,
            )
        }
    }
}
