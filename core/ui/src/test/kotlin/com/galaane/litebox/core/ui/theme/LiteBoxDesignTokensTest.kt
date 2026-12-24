package com.galaane.litebox.core.ui.theme

import androidx.compose.foundation.shape.CornerSize
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.galaane.litebox.core.ui.motion.LiteBoxMotion
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LiteBoxDesignTokensTest {
    @Test
    fun liteBoxColorSchemes_pinLogoBrandColorsAndIncognitoParity() {
        assertEquals(0xFFC4343B.toInt(), LiteBoxLightColorScheme.primary.toArgb())
        assertEquals(0xFFFFFFFF.toInt(), LiteBoxLightColorScheme.onPrimary.toArgb())
        assertEquals(0xFFFBF8F7.toInt(), LiteBoxLightColorScheme.background.toArgb())
        assertEquals(0xFFFF8A84.toInt(), LiteBoxDarkColorScheme.primary.toArgb())
        assertEquals(0xFF120F0F.toInt(), LiteBoxDarkColorScheme.background.toArgb())
        assertEquals(0xFF202124.toInt(), LiteBoxLightExtendedColors.incognitoSurface.toArgb())
        assertEquals(0xFF202124.toInt(), LiteBoxDarkExtendedColors.incognitoSurface.toArgb())
    }

    @Test
    fun liteBoxShapesAndMotion_followConcentricProgressionAndBoundedTiming() {
        assertEquals(CornerSize(8.dp), LiteBoxShapes.extraSmall.topStart)
        assertEquals(CornerSize(12.dp), LiteBoxShapes.small.topStart)
        assertEquals(CornerSize(16.dp), LiteBoxShapes.medium.topStart)
        assertEquals(CornerSize(20.dp), LiteBoxShapes.large.topStart)
        assertEquals(CornerSize(26.dp), LiteBoxShapes.extraLarge.topStart)

        assertTrue(LiteBoxMotion.FastMs in 100..180)
        assertTrue(LiteBoxMotion.StandardMs in 200..260)
        assertTrue(LiteBoxMotion.EmphasizedMs in 260..320)
        assertTrue(LiteBoxMotion.ExitMs in 150..220)
        assertEquals(0f, LiteBoxMotion.EmphasizedDecelerate.transform(0f), 0.0001f)
        assertEquals(1f, LiteBoxMotion.EmphasizedDecelerate.transform(1f), 0.0001f)
        assertEquals(0f, LiteBoxMotion.EmphasizedAccelerate.transform(0f), 0.0001f)
        assertEquals(1f, LiteBoxMotion.EmphasizedAccelerate.transform(1f), 0.0001f)
    }

    @Test
    fun liteBoxMotion_predictiveBackSlidesInSwipeDirectionWithoutScaleOut() {
        assertEquals(1, LiteBoxMotion.resolvePredictiveBackSlideDirection(swipeEdge = 0))
        assertEquals(-1, LiteBoxMotion.resolvePredictiveBackSlideDirection(swipeEdge = 1))
        assertEquals(1, LiteBoxMotion.resolvePredictiveBackSlideDirection(swipeEdge = 2))

        assertEquals(-140, LiteBoxMotion.resolvePredictiveBackEnterOffsetPx(fullWidth = 1000, swipeEdge = 0))
        assertEquals(140, LiteBoxMotion.resolvePredictiveBackEnterOffsetPx(fullWidth = 1000, swipeEdge = 1))
        assertEquals(-140, LiteBoxMotion.resolvePredictiveBackEnterOffsetPx(fullWidth = 1000, swipeEdge = 2))

        assertEquals(1000, LiteBoxMotion.resolvePredictiveBackExitOffsetPx(fullWidth = 1000, swipeEdge = 0))
        assertEquals(-1000, LiteBoxMotion.resolvePredictiveBackExitOffsetPx(fullWidth = 1000, swipeEdge = 1))
        assertEquals(1000, LiteBoxMotion.resolvePredictiveBackExitOffsetPx(fullWidth = 1000, swipeEdge = 2))

        assertTrue(LiteBoxMotion.navPredictivePopEnterTransition(swipeEdge = 0) != androidx.compose.animation.EnterTransition.None)
        assertTrue(LiteBoxMotion.navPredictivePopExitTransition(swipeEdge = 0) != androidx.compose.animation.ExitTransition.None)
    }

    @Test
    fun liteBoxTypographyAndBrandStops_matchSpecValues() {
        assertEquals(0xFFF56863.toInt(), LiteBoxLightExtendedColors.brandGradientStart.toArgb())
        assertEquals(0xFFEB5757.toInt(), LiteBoxLightExtendedColors.brandGradientMid.toArgb())
        assertEquals(0xFFC4343B.toInt(), LiteBoxLightExtendedColors.brandGradientEnd.toArgb())
        assertTypographyRole(LiteBoxTypography.headlineSmall, 24.sp, FontWeight.SemiBold, 30.sp, (-0.2).sp)
        assertTypographyRole(LiteBoxTypography.titleLarge, 20.sp, FontWeight.SemiBold, 26.sp, (-0.15).sp)
        assertTypographyRole(LiteBoxTypography.titleMedium, 16.sp, FontWeight.SemiBold, 22.sp, 0.sp)
        assertTypographyRole(LiteBoxTypography.titleSmall, 14.sp, FontWeight.SemiBold, 20.sp, 0.1.sp)
        assertTypographyRole(LiteBoxTypography.bodyLarge, 15.sp, FontWeight.Normal, 22.sp, 0.sp)
        assertTypographyRole(LiteBoxTypography.bodyMedium, 14.sp, FontWeight.Normal, 20.sp, 0.1.sp)
        assertTypographyRole(LiteBoxTypography.bodySmall, 12.5.sp, FontWeight.Normal, 18.sp, 0.15.sp)
        assertTypographyRole(LiteBoxTypography.labelLarge, 14.sp, FontWeight.SemiBold, 20.sp, 0.1.sp)
        assertTypographyRole(LiteBoxTypography.labelMedium, 12.sp, FontWeight.Medium, 16.sp, 0.2.sp)
        assertTypographyRole(LiteBoxTypography.labelSmall, 11.sp, FontWeight.Medium, 14.sp, 0.2.sp)
    }

    private fun assertTypographyRole(
        style: androidx.compose.ui.text.TextStyle,
        fontSize: androidx.compose.ui.unit.TextUnit,
        fontWeight: FontWeight,
        lineHeight: androidx.compose.ui.unit.TextUnit,
        letterSpacing: androidx.compose.ui.unit.TextUnit,
    ) {
        assertEquals(FontFamily.Default, style.fontFamily)
        assertEquals(fontSize, style.fontSize)
        assertEquals(fontWeight, style.fontWeight)
        assertEquals(lineHeight, style.lineHeight)
        assertEquals(letterSpacing, style.letterSpacing)
    }
}
