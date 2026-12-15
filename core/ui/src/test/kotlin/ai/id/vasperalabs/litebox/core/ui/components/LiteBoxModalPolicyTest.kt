package ai.id.vasperalabs.litebox.core.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiteBoxModalPolicyTest {
    @Test
    fun resolveConfirmModalBehavior_preservesDestructiveToneAndBackHandlerTruthTable() {
        val booleanValues = listOf(false, true)
        for (explicit in booleanValues) {
            for (hostIsLive in booleanValues) {
                for (hostAllowsBack in booleanValues) {
                    val behavior = LiteBoxModalPolicy.resolveConfirmModalBehavior(
                        destructive = true,
                        confirmEnabled = false,
                        backHandlerEnabled = explicit,
                        hostIsLive = hostIsLive,
                        hostAllowsModalBack = hostAllowsBack,
                    )
                    assertTrue(behavior.destructive)
                    assertFalse(behavior.confirmEnabled)
                    assertEquals(hostIsLive, behavior.dismissEnabled)
                    assertEquals(
                        explicit && hostIsLive && hostAllowsBack,
                        behavior.effectiveBackHandlerEnabled,
                    )
                }
            }
        }
    }

    @Test
    fun resolveEditUserAgentPresetState_supportsGranularAndSharedFieldErrorsAndEditNote() {
        // Shared error mode (Admin): highlights both fields when error is non-blank
        val sharedError = LiteBoxModalPolicy.resolveEditUserAgentPresetState(
            errorMessage = "Duplicate UA",
            isTitleError = true,
            isUserAgentError = true,
            editNote = "Updating applies to all attached Lite-Apps",
        )
        assertTrue(sharedError.isEditingNoteVisible)
        assertTrue(sharedError.showError)
        assertTrue(sharedError.isTitleFieldError)
        assertTrue(sharedError.isUserAgentFieldError)

        // Granular error mode (LiteApp Settings): highlights only UA field, hides edit note
        val uaOnlyError = LiteBoxModalPolicy.resolveEditUserAgentPresetState(
            errorMessage = "UA required",
            isTitleError = false,
            isUserAgentError = true,
            editNote = null,
        )
        assertFalse(uaOnlyError.isEditingNoteVisible)
        assertTrue(uaOnlyError.showError)
        assertFalse(uaOnlyError.isTitleFieldError)
        assertTrue(uaOnlyError.isUserAgentFieldError)

        // Blank error clears error indicators
        val cleared = LiteBoxModalPolicy.resolveEditUserAgentPresetState(
            errorMessage = "   ",
            isTitleError = true,
            isUserAgentError = true,
            editNote = "   ",
        )
        assertFalse(cleared.isEditingNoteVisible)
        assertFalse(cleared.showError)
        assertFalse(cleared.isTitleFieldError)
        assertFalse(cleared.isUserAgentFieldError)
    }
}
