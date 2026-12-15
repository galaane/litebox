package ai.id.vasperalabs.litebox.core.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/** Extended brand, surface hairline, scrim, and incognito color tokens for LiteBox. */
@Immutable
data class LiteBoxExtendedColors(
    val brandGradientStart: Color = Color(0xFFF56863),
    val brandGradientMid: Color = Color(0xFFEB5757),
    val brandGradientEnd: Color = Color(0xFFC4343B),
    val frostedBorder: Color,
    val frostedOverlay: Color,
    val modalScrim: Color,
    val insetDivider: Color,
    val incognitoSurface: Color = Color(0xFF202124),
    val incognitoOnSurface: Color = Color(0xFFF4ECEA),
)

internal val LiteBoxLightExtendedColors = LiteBoxExtendedColors(
    frostedBorder = Color(0xFFE6D9D7).copy(alpha = 0.72f),
    frostedOverlay = Color(0xFFFFFFFF).copy(alpha = 0.72f),
    modalScrim = Color(0xFF140D0D).copy(alpha = 0.42f),
    insetDivider = Color(0xFFE6D9D7).copy(alpha = 0.70f),
)

internal val LiteBoxDarkExtendedColors = LiteBoxExtendedColors(
    frostedBorder = Color(0xFF423534).copy(alpha = 0.78f),
    frostedOverlay = Color(0xFF282020).copy(alpha = 0.78f),
    modalScrim = Color(0xFF000000).copy(alpha = 0.60f),
    insetDivider = Color(0xFF332928).copy(alpha = 0.85f),
)

/** CompositionLocal providing [LiteBoxExtendedColors] to the Compose tree. */
val LocalLiteBoxColors = staticCompositionLocalOf { LiteBoxLightExtendedColors }

/** Accessor for LiteBox's extended color tokens via [MaterialTheme]. */
val MaterialTheme.liteBoxColors: LiteBoxExtendedColors
    @Composable
    @ReadOnlyComposable
    get() = LocalLiteBoxColors.current
