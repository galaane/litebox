package ai.id.vasperalabs.litebox.core.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import ai.id.vasperalabs.litebox.core.model.ColorContrast
import org.junit.Assert.assertTrue
import org.junit.Test

class LiteBoxThemeContrastTest {
    @Test
    fun fallbackLightColorScheme_allForegroundBackgroundPairs_meetWcagAa() {
        assertAllPairsMeetWcagAa("LiteBoxLightColorScheme", LiteBoxLightColorScheme)
    }

    @Test
    fun fallbackDarkColorScheme_allForegroundBackgroundPairs_meetWcagAa() {
        assertAllPairsMeetWcagAa("LiteBoxDarkColorScheme", LiteBoxDarkColorScheme)
    }

    private fun assertAllPairsMeetWcagAa(schemeName: String, scheme: ColorScheme) {
        val pairs: List<Pair<String, Pair<Color, Color>>> = listOf(
            "onPrimary on primary" to (scheme.onPrimary to scheme.primary),
            "onPrimaryContainer on primaryContainer" to (scheme.onPrimaryContainer to scheme.primaryContainer),
            "onSecondary on secondary" to (scheme.onSecondary to scheme.secondary),
            "onSecondaryContainer on secondaryContainer" to (scheme.onSecondaryContainer to scheme.secondaryContainer),
            "onTertiary on tertiary" to (scheme.onTertiary to scheme.tertiary),
            "onTertiaryContainer on tertiaryContainer" to (scheme.onTertiaryContainer to scheme.tertiaryContainer),
            "onBackground on background" to (scheme.onBackground to scheme.background),
            "onSurface on surface" to (scheme.onSurface to scheme.surface),
            "onSurfaceVariant on surfaceVariant" to (scheme.onSurfaceVariant to scheme.surfaceVariant),
            "onSurfaceVariant on surface" to (scheme.onSurfaceVariant to scheme.surface),
            "onSurfaceVariant on surfaceContainerLow" to (scheme.onSurfaceVariant to scheme.surfaceContainerLow),
            "onSurfaceVariant on surfaceContainer" to (scheme.onSurfaceVariant to scheme.surfaceContainer),
            "onSurfaceVariant on surfaceContainerHigh" to (scheme.onSurfaceVariant to scheme.surfaceContainerHigh),
            "onSurfaceVariant on surfaceContainerHighest" to (scheme.onSurfaceVariant to scheme.surfaceContainerHighest),
            "primary on surface" to (scheme.primary to scheme.surface),
            "primary on primaryContainer" to (scheme.primary to scheme.primaryContainer),
            "primary on secondaryContainer" to (scheme.primary to scheme.secondaryContainer),
            "primary on surfaceContainerLow" to (scheme.primary to scheme.surfaceContainerLow),
            "primary on surfaceContainer" to (scheme.primary to scheme.surfaceContainer),
            "primary on surfaceContainerHigh" to (scheme.primary to scheme.surfaceContainerHigh),
            "inverseOnSurface on inverseSurface" to (scheme.inverseOnSurface to scheme.inverseSurface),
            "inversePrimary on inverseSurface" to (scheme.inversePrimary to scheme.inverseSurface),
            "onError on error" to (scheme.onError to scheme.error),
            "onErrorContainer on errorContainer" to (scheme.onErrorContainer to scheme.errorContainer),
        )

        for ((label, colors) in pairs) {
            val (fg, bg) = colors
            val ratio = ColorContrast.contrastRatio(fg.toArgb(), bg.toArgb())
            assertTrue(
                "$schemeName [$label] contrast $ratio < 4.5",
                ratio >= 4.5,
            )
        }
    }
}
