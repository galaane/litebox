package ai.id.vasperalabs.litebox.core.ui.sandbox

import ai.id.vasperalabs.litebox.core.model.ColorContrast
import ai.id.vasperalabs.litebox.core.model.CustomSandboxProfile
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.ui.R
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SandboxBadgeTest {
    @Test
    fun resolveSandboxBadgePresentation_customProfile_appliesColorHexContrastAndIndicators() {
        val lightYellowProfile = CustomSandboxProfile(
            profileId = "profile.notes",
            displayName = "Notes",
            colorHex = "#FFF59D",
            enabled = true,
        )
        val presentation = resolveSandboxBadgePresentation(
            sandboxId = SandboxId.CustomProfile("profile.notes"),
            customProfile = lightYellowProfile,
            customLabel = null,
            isLocked = true,
            isEphemeral = true,
            hasProxy = false,
        )

        assertEquals("Notes", presentation.explicitLabel)
        assertNull(presentation.labelRes)
        assertEquals(0xFFFFF59D.toInt(), presentation.containerArgb)
        assertEquals(PURE_BLACK_INK_ARGB, presentation.contentArgb)
        assertTrue(
            ColorContrast.contrastRatio(presentation.contentArgb!!, presentation.containerArgb!!) >= 4.5,
        )
        assertTrue(presentation.showLockIndicator)
        assertTrue(presentation.showEphemeralIndicator)
        assertFalse(presentation.showProxyIndicator)
    }

    @Test
    fun resolveSandboxBadgePresentation_builtInAndCustomLabelOverride_resolvesAccentsAndFallback() {
        val builtInPresentation = resolveSandboxBadgePresentation(
            sandboxId = SandboxId.BuiltIn(Sandbox.INCOGNITO),
            customProfile = null,
            customLabel = null,
            isLocked = false,
            isEphemeral = true,
            hasProxy = true,
        )
        assertNull(builtInPresentation.explicitLabel)
        assertEquals(R.string.sandbox_incognito, builtInPresentation.labelRes)
        assertEquals(R.drawable.ic_litebox_incognito, builtInPresentation.iconRes)
        assertTrue(builtInPresentation.showEphemeralIndicator)
        assertTrue(builtInPresentation.showProxyIndicator)

        val fallbackPresentation = resolveSandboxBadgePresentation(
            sandboxId = SandboxId.CustomProfile("profile.work"),
            customProfile = null,
            customLabel = "Work Override",
            isLocked = false,
            isEphemeral = false,
            hasProxy = false,
        )
        assertEquals("Work Override", fallbackPresentation.explicitLabel)
        assertEquals(R.drawable.ic_litebox_sandbox_circle, fallbackPresentation.iconRes)
    }
}
