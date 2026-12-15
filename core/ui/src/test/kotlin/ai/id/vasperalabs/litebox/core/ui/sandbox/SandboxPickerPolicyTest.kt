package ai.id.vasperalabs.litebox.core.ui.sandbox

import ai.id.vasperalabs.litebox.core.model.CustomSandboxProfile
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SandboxPickerPolicyTest {
    @Test
    fun visibleSandboxes_excludesDisabledColoredSandboxesUnlessSelected() {
        val visible = SandboxPickerPolicy.visibleSandboxes(
            selectedSandbox = Sandbox.RED,
            disabledSandboxes = setOf(Sandbox.RED, Sandbox.GREEN, Sandbox.BLUE),
        )

        assertTrue(Sandbox.RED in visible)
        assertFalse(Sandbox.GREEN in visible)
        assertFalse(Sandbox.BLUE in visible)
        assertTrue(Sandbox.YELLOW in visible)
        assertEquals(Sandbox.entries.size - 2, visible.size)
    }

    @Test
    fun visibleSandboxes_alwaysKeepsDefaultAndIncognitoEvenIfInDisabledSet() {
        val visible = SandboxPickerPolicy.visibleSandboxes(
            selectedSandbox = Sandbox.YELLOW,
            disabledSandboxes = setOf(Sandbox.DEFAULT, Sandbox.INCOGNITO, Sandbox.RED),
        )

        assertTrue(Sandbox.DEFAULT in visible)
        assertTrue(Sandbox.INCOGNITO in visible)
        assertFalse(Sandbox.RED in visible)
        assertEquals(Sandbox.entries.size - 1, visible.size)
    }

    @Test
    fun buildSections_hidesDisabledCustomProfilesUnlessSelectedAndPreservesOrdering() {
        val work = CustomSandboxProfile(
            profileId = "profile.work",
            displayName = "Work",
            colorHex = "#1565C0",
            enabled = true,
        )
        val legacyDisabled = CustomSandboxProfile(
            profileId = "profile.legacy",
            displayName = "Legacy",
            colorHex = "#AD1457",
            enabled = false,
        )
        val hiddenUnselected = CustomSandboxProfile(
            profileId = "profile.hidden",
            displayName = "Hidden",
            colorHex = "#2E7D32",
            enabled = false,
        )
        val banking = CustomSandboxProfile(
            profileId = "profile.banking",
            displayName = "Banking",
            colorHex = "#6A1B9A",
            enabled = true,
        )

        val sections = SandboxPickerPolicy.buildSections(
            selectedSandboxId = SandboxId.CustomProfile("profile.legacy"),
            disabledSandboxes = setOf(Sandbox.RED, Sandbox.GREEN),
            customProfiles = listOf(work, legacyDisabled, hiddenUnselected, banking),
        )

        assertEquals(Sandbox.DEFAULT, sections.builtIn[0])
        assertEquals(Sandbox.INCOGNITO, sections.builtIn[1])
        assertFalse(Sandbox.RED in sections.builtIn)
        assertFalse(Sandbox.GREEN in sections.builtIn)
        assertEquals(listOf(work, legacyDisabled, banking), sections.custom)

        assertTrue(
            SandboxPickerPolicy.isHiddenSelectedCustomProfile(
                profile = legacyDisabled,
                selectedSandboxId = SandboxId.CustomProfile("profile.legacy"),
            ),
        )
        assertFalse(
            SandboxPickerPolicy.isHiddenSelectedCustomProfile(
                profile = work,
                selectedSandboxId = SandboxId.CustomProfile("profile.work"),
            ),
        )
    }
}
