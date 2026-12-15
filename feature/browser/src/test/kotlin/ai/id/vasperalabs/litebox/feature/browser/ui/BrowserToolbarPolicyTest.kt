package ai.id.vasperalabs.litebox.feature.browser.ui

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserToolbarPolicyTest {
    @Test
    fun isCompactToolbarWidth_collapsesBelow410DpAndExpandsAt410DpOrWider() {
        assertTrue(isCompactToolbarWidth(320.dp))
        assertTrue(isCompactToolbarWidth(360.dp))
        assertTrue(isCompactToolbarWidth(409.dp))
        assertFalse(isCompactToolbarWidth(410.dp))
        assertFalse(isCompactToolbarWidth(480.dp))
    }

    @Test
    fun normalizedProgressFraction_clampsOutOfRangeValues() {
        assertEquals(0f, normalizedProgressFraction(-15), 0.0001f)
        assertEquals(0f, normalizedProgressFraction(0), 0.0001f)
        assertEquals(0.45f, normalizedProgressFraction(45), 0.0001f)
        assertEquals(1f, normalizedProgressFraction(100), 0.0001f)
        assertEquals(1f, normalizedProgressFraction(160), 0.0001f)
    }
}
