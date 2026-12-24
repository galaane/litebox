package com.galaane.litebox.feature.shortcuts.share

import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

class ShareSheetPolicyTest {
    @Test
    fun shareTargetDividerStartDp_alignsWith40DpAvatarRowTextStart() {
        assertEquals(40.dp, SHARE_TARGET_AVATAR_SIZE_DP)
        assertEquals(70.dp, SHARE_TARGET_DIVIDER_START_DP)
    }
}
