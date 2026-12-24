package com.galaane.litebox.core.ui.components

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
        assertEquals(0f, resolveInsetDividerStartDp(hasLeadingIcon = false, customStartDp = 0f), 0.001f)
        assertEquals(70f, resolveInsetDividerStartDp(hasLeadingIcon = true, customStartDp = 70f), 0.001f)
        assertEquals(0f, resolveInsetDividerStartDp(hasLeadingIcon = true, customStartDp = -8f), 0.001f)
        assertEquals(52f, resolveInsetDividerStartDp(hasLeadingIcon = true, customStartDp = Float.NaN), 0.001f)
        assertEquals(16f, resolveInsetDividerStartDp(hasLeadingIcon = false, customStartDp = Float.POSITIVE_INFINITY), 0.001f)
        assertEquals(52f, resolveInsetDividerStartDp(hasLeadingIcon = true, customStartDp = null), 0.001f)
    }

    @Test
    fun resolveInsetDividerEndDp_sanitizesCustomValuesAndDefaultsTo16Dp() {
        assertEquals(0f, resolveInsetDividerEndDp(0f), 0.001f)
        assertEquals(24f, resolveInsetDividerEndDp(24f), 0.001f)
        assertEquals(0f, resolveInsetDividerEndDp(-4f), 0.001f)
        assertEquals(16f, resolveInsetDividerEndDp(Float.NaN), 0.001f)
        assertEquals(16f, resolveInsetDividerEndDp(null), 0.001f)
    }

    @Test
    fun resolveSegmentedSelectedIndex_handlesEmptyAndMissingValuesWithoutThrowing() {
        assertEquals(-1, resolveSegmentedSelectedIndex(emptyList(), "A"))
        assertEquals(-1, resolveSegmentedSelectedIndex(listOf("A", "B"), "C"))
        assertEquals(1, resolveSegmentedSelectedIndex(listOf("A", "B", "C"), "B"))
    }
}
