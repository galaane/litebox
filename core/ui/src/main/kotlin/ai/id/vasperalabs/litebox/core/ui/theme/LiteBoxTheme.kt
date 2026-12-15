package ai.id.vasperalabs.litebox.core.ui.theme

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import ai.id.vasperalabs.litebox.core.model.DayNightMode

internal val LiteBoxLightColorScheme: ColorScheme = lightColorScheme(
    primary = Color(0xFFC4343B),
    onPrimary = Color(0xFFFFFFFF),
    primaryContainer = Color(0xFFFDE8E6),
    onPrimaryContainer = Color(0xFF4A0B10),
    inversePrimary = Color(0xFFFF8A84),
    secondary = Color(0xFF6E5250),
    onSecondary = Color(0xFFFFFFFF),
    secondaryContainer = Color(0xFFF6EAE8),
    onSecondaryContainer = Color(0xFF2A1817),
    tertiary = Color(0xFF7A5533),
    onTertiary = Color(0xFFFFFFFF),
    tertiaryContainer = Color(0xFFFBE7D3),
    onTertiaryContainer = Color(0xFF2E1A06),
    background = Color(0xFFFBF8F7),
    onBackground = Color(0xFF1D1716),
    surface = Color(0xFFFBF8F7),
    onSurface = Color(0xFF1D1716),
    surfaceVariant = Color(0xFFF3EAE8),
    onSurfaceVariant = Color(0xFF554543),
    surfaceTint = Color(0xFFC4343B),
    inverseSurface = Color(0xFF2E2625),
    inverseOnSurface = Color(0xFFFAF2F0),
    error = Color(0xFFBA1A1A),
    onError = Color(0xFFFFFFFF),
    errorContainer = Color(0xFFFFDAD6),
    onErrorContainer = Color(0xFF410002),
    outline = Color(0xFF837270),
    outlineVariant = Color(0xFFE6D9D7),
    scrim = Color(0xFF000000),
    surfaceDim = Color(0xFFECE3E1),
    surfaceBright = Color(0xFFFFFFFF),
    surfaceContainerLowest = Color(0xFFFFFFFF),
    surfaceContainerLow = Color(0xFFFFFFFF),
    surfaceContainer = Color(0xFFF8F2F1),
    surfaceContainerHigh = Color(0xFFF3ECEB),
    surfaceContainerHighest = Color(0xFFEDE4E2),
)

internal val LiteBoxDarkColorScheme: ColorScheme = darkColorScheme(
    primary = Color(0xFFFF8A84),
    onPrimary = Color(0xFF4D080D),
    primaryContainer = Color(0xFF761A20),
    onPrimaryContainer = Color(0xFFFFE2E0),
    inversePrimary = Color(0xFFC4343B),
    secondary = Color(0xFFDCC0BD),
    onSecondary = Color(0xFF3D2725),
    secondaryContainer = Color(0xFF382A29),
    onSecondaryContainer = Color(0xFFF7DFDC),
    tertiary = Color(0xFFE5C19B),
    onTertiary = Color(0xFF422A0E),
    tertiaryContainer = Color(0xFF5A3F20),
    onTertiaryContainer = Color(0xFFFBE7D3),
    background = Color(0xFF120F0F),
    onBackground = Color(0xFFF4ECEA),
    surface = Color(0xFF120F0F),
    onSurface = Color(0xFFF4ECEA),
    surfaceVariant = Color(0xFF2B2221),
    onSurfaceVariant = Color(0xFFC9B9B7),
    surfaceTint = Color(0xFFFF8A84),
    inverseSurface = Color(0xFFF4ECEA),
    inverseOnSurface = Color(0xFF2A2221),
    error = Color(0xFFFFB4AB),
    onError = Color(0xFF690005),
    errorContainer = Color(0xFF93000A),
    onErrorContainer = Color(0xFFFFDAD6),
    outline = Color(0xFF938280),
    outlineVariant = Color(0xFF332928),
    scrim = Color(0xFF000000),
    surfaceDim = Color(0xFF0E0B0B),
    surfaceBright = Color(0xFF362D2C),
    surfaceContainerLowest = Color(0xFF0D0A0A),
    surfaceContainerLow = Color(0xFF1A1515),
    surfaceContainer = Color(0xFF211B1B),
    surfaceContainerHigh = Color(0xFF2A2222),
    surfaceContainerHighest = Color(0xFF342B2A),
)

/** Material 3 theme supporting [DayNightMode] and opt-in Android 12+ dynamic color with logo-aligned palette default. */
@Composable
fun LiteBoxTheme(
    dayNightMode: DayNightMode = DayNightMode.SYSTEM,
    dynamicColor: Boolean = false,
    content: @Composable () -> Unit,
) {
    val darkTheme = when (dayNightMode) {
        DayNightMode.DAY -> false
        DayNightMode.NIGHT -> true
        DayNightMode.SYSTEM -> isSystemInDarkTheme()
    }

    val colorScheme = if (dynamicColor) {
        val context = LocalContext.current
        if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)
    } else {
        if (darkTheme) LiteBoxDarkColorScheme else LiteBoxLightColorScheme
    }

    val extendedColors = if (darkTheme) LiteBoxDarkExtendedColors else LiteBoxLightExtendedColors

    CompositionLocalProvider(LocalLiteBoxColors provides extendedColors) {
        MaterialTheme(
            colorScheme = colorScheme,
            shapes = LiteBoxShapes,
            typography = LiteBoxTypography,
            content = content,
        )
    }
}

/** Converts an ARGB integer into a Compose [Color]. */
fun Int.toComposeColor(): Color = Color(this)
