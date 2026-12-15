package ai.id.vasperalabs.litebox.core.ui.theme

import androidx.compose.foundation.shape.CornerSize
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import ai.id.vasperalabs.litebox.core.ui.motion.LiteBoxMotion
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
    fun liteBoxTypographyAndBrandStops_matchSpecValues() {
        assertEquals(0xFFF56863.toInt(), LiteBoxLightExtendedColors.brandGradientStart.toArgb())
        assertEquals(0xFFEB5757.toInt(), LiteBoxLightExtendedColors.brandGradientMid.toArgb())
        assertEquals(0xFFC4343B.toInt(), LiteBoxLightExtendedColors.brandGradientEnd.toArgb())
        assertEquals(FontFamily.Default, LiteBoxTypography.headlineSmall.fontFamily)
        assertEquals(24.sp, LiteBoxTypography.headlineSmall.fontSize)
        assertEquals(FontWeight.SemiBold, LiteBoxTypography.headlineSmall.fontWeight)
        assertEquals(20.sp, LiteBoxTypography.titleLarge.fontSize)
        assertEquals(15.sp, LiteBoxTypography.bodyLarge.fontSize)
        assertEquals(12.5.sp, LiteBoxTypography.bodySmall.fontSize)
        assertEquals(11.sp, LiteBoxTypography.labelSmall.fontSize)
    }
}
