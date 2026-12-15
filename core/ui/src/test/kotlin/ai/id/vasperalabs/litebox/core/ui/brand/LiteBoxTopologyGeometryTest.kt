package ai.id.vasperalabs.litebox.core.ui.brand

import ai.id.vasperalabs.litebox.core.ui.icons.AVATAR_CORNER_PERCENT
import ai.id.vasperalabs.litebox.core.ui.icons.resolveAvatarFramePaddingDp
import ai.id.vasperalabs.litebox.core.ui.sandbox.SANDBOX_BADGE_CORNER_DP
import org.junit.Assert.assertEquals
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
}
