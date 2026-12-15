package ai.id.vasperalabs.litebox.core.ui.components

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LiteBoxComponentsPolicyTest {
    @Test
    fun resolveAnimatedModalBackEnabled_requiresLiveModalAndHostAllowance() {
        assertFalse(resolveAnimatedModalBackEnabled(isLiveModalPresent = false, hostAllowsModalBack = true))
        assertFalse(resolveAnimatedModalBackEnabled(isLiveModalPresent = false, hostAllowsModalBack = false))
        assertFalse(resolveAnimatedModalBackEnabled(isLiveModalPresent = true, hostAllowsModalBack = false))
        assertTrue(resolveAnimatedModalBackEnabled(isLiveModalPresent = true, hostAllowsModalBack = true))
    }

    @Test
    fun resolveHostedModalBackEnabled_disablesBackWhenHostIsExitingEvenIfExplicitBackIsTrue() {
        assertFalse(
            resolveHostedModalBackEnabled(
                explicitBackEnabled = true,
                hostIsLive = false,
                hostAllowsModalBack = true,
            ),
        )
        assertFalse(
            resolveHostedModalBackEnabled(
                explicitBackEnabled = false,
                hostIsLive = true,
                hostAllowsModalBack = true,
            ),
        )
        assertFalse(
            resolveHostedModalBackEnabled(
                explicitBackEnabled = true,
                hostIsLive = true,
                hostAllowsModalBack = false,
            ),
        )
        assertTrue(
            resolveHostedModalBackEnabled(
                explicitBackEnabled = true,
                hostIsLive = true,
                hostAllowsModalBack = true,
            ),
        )
    }

    @Test
    fun resolveInsetDividerStartDp_alignsWithTextStartForIconAndPlainRows() {
        assertEquals(52f, resolveInsetDividerStartDp(hasLeadingIcon = true), 0.001f)
        assertEquals(16f, resolveInsetDividerStartDp(hasLeadingIcon = false), 0.001f)
    }

    @Test
    fun resolveSegmentedSelectedIndex_handlesEmptyAndMissingValuesWithoutThrowing() {
        assertEquals(-1, resolveSegmentedSelectedIndex(emptyList(), "A"))
        assertEquals(-1, resolveSegmentedSelectedIndex(listOf("A", "B"), "C"))
        assertEquals(1, resolveSegmentedSelectedIndex(listOf("A", "B", "C"), "B"))
    }
}
