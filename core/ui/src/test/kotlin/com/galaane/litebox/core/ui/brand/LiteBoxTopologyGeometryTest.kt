package com.galaane.litebox.core.ui.brand

import com.galaane.litebox.core.ui.icons.AVATAR_CORNER_PERCENT
import com.galaane.litebox.core.ui.icons.resolveAvatarFramePaddingDp
import com.galaane.litebox.core.ui.sandbox.SANDBOX_BADGE_CORNER_DP
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiteBoxTopologyGeometryTest {
    @Test
    fun avatarAndBadgeConstants_matchLogoConcentricProportions() {
        assertEquals(25, AVATAR_CORNER_PERCENT)
        assertEquals(8, SANDBOX_BADGE_CORNER_DP)
    }

    @Test
    fun resolveAvatarFramePaddingDp_handlesStandardZeroAndNegativeSizes() {
        assertEquals(0f, resolveAvatarFramePaddingDp(0f), 0.001f)
        assertEquals(0f, resolveAvatarFramePaddingDp(-16f), 0.001f)
        assertEquals(0f, resolveAvatarFramePaddingDp(Float.NaN), 0.001f)
        assertEquals(5.76f, resolveAvatarFramePaddingDp(48f), 0.01f)
        assertEquals(9.12f, resolveAvatarFramePaddingDp(76f), 0.01f)
    }

    @Test
    fun resolveLCornerAccentGeometry_returnsNullForInvalidOrSubStrokeDimensions() {
        assertNull(resolveLCornerAccentGeometry(0f, 100f, 20f, 4f, 0.28f))
        assertNull(resolveLCornerAccentGeometry(100f, 0f, 20f, 4f, 0.28f))
        assertNull(resolveLCornerAccentGeometry(-10f, 100f, 20f, 4f, 0.28f))
        assertNull(resolveLCornerAccentGeometry(100f, 100f, 20f, 0f, 0.28f))
        assertNull(resolveLCornerAccentGeometry(100f, 100f, 20f, -2f, 0.28f))
        assertNull(resolveLCornerAccentGeometry(100f, 100f, 20f, 4f, 0f))
        assertNull(resolveLCornerAccentGeometry(100f, 100f, 20f, 4f, -0.5f))
        assertNull(resolveLCornerAccentGeometry(Float.NaN, 100f, 20f, 4f, 0.28f))
        assertNull(resolveLCornerAccentGeometry(100f, Float.POSITIVE_INFINITY, 20f, 4f, 0.28f))
        assertNull(resolveLCornerAccentGeometry(100f, 100f, 20f, Float.NaN, 0.28f))
        assertNull(resolveLCornerAccentGeometry(100f, 100f, 20f, 4f, Float.NaN))
        assertNull(resolveLCornerAccentGeometry(4f, 100f, 20f, 4f, 0.28f))
        assertNull(resolveLCornerAccentGeometry(3f, 100f, 20f, 4f, 0.28f))
        assertNull(resolveLCornerAccentGeometry(100f, 4f, 20f, 4f, 0.28f))
        assertNull(resolveLCornerAccentGeometry(100f, 3f, 20f, 4f, 0.28f))
    }

    @Test
    fun resolveLCornerAccentGeometry_clampsNonFiniteOrNegativeCornerRadiusAndProducesMonotonicCoords() {
        val nanCorner = resolveLCornerAccentGeometry(200f, 120f, Float.NaN, 5f, 0.28f)
        assertNotNull(nanCorner)
        assertEquals(0f, nanCorner!!.innerArcRadius, 0.001f)

        val negativeCorner = resolveLCornerAccentGeometry(200f, 120f, -12f, 5f, 0.28f)
        assertNotNull(negativeCorner)
        assertEquals(0f, negativeCorner!!.innerArcRadius, 0.001f)

        val standard = resolveLCornerAccentGeometry(200f, 120f, 40f, 5f, 0.28f)
        assertNotNull(standard)
        with(standard!!) {
            assertEquals(2.5f, leftX, 0.001f)
            assertEquals(117.5f, bottomY, 0.001f)
            assertTrue(verticalTopY <= arcStartY)
            assertTrue(horizontalEndX >= arcEndX)
            assertTrue(strokePx.isFinite())
            assertTrue(leftX.isFinite())
            assertTrue(bottomY.isFinite())
            assertTrue(innerArcRadius.isFinite())
            assertTrue(arcStartY.isFinite())
            assertTrue(arcEndX.isFinite())
            assertTrue(verticalTopY.isFinite())
            assertTrue(horizontalEndX.isFinite())
        }
    }
}
