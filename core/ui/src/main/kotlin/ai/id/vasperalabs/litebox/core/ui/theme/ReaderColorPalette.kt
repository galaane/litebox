package ai.id.vasperalabs.litebox.core.ui.theme

import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import ai.id.vasperalabs.litebox.core.model.ReaderColorTheme
import ai.id.vasperalabs.litebox.core.ui.R

/** Resolved ARGB color tokens and localized label for a [ReaderColorTheme]. */
@Immutable
data class ReaderPaletteTokens(
    val theme: ReaderColorTheme,
    val backgroundArgb: Int,
    val foregroundArgb: Int,
    val linkArgb: Int,
    val dividerArgb: Int,
    val controlSurfaceArgb: Int,
    val onControlSurfaceArgb: Int,
    @StringRes val labelRes: Int,
)

/** WCAG 2.2 AA color palette registry for Reader Mode themes. */
object ReaderColorPalette {
    private val lightTokens = ReaderPaletteTokens(
        theme = ReaderColorTheme.LIGHT,
        backgroundArgb = 0xFFEEEEEE.toInt(),
        foregroundArgb = 0xFF212121.toInt(),
        linkArgb = 0xFF1565C0.toInt(),
        dividerArgb = 0xFFD0D0D0.toInt(),
        controlSurfaceArgb = 0xFFE2E2E2.toInt(),
        onControlSurfaceArgb = 0xFF212121.toInt(),
        labelRes = R.string.reader_theme_light,
    )

    private val sepiaTokens = ReaderPaletteTokens(
        theme = ReaderColorTheme.SEPIA,
        backgroundArgb = 0xFFF9F1E5.toInt(),
        foregroundArgb = 0xFF212121.toInt(),
        linkArgb = 0xFF1565C0.toInt(),
        dividerArgb = 0xFFDFD2BE.toInt(),
        controlSurfaceArgb = 0xFFEFE3D0.toInt(),
        onControlSurfaceArgb = 0xFF212121.toInt(),
        labelRes = R.string.reader_theme_sepia,
    )

    private val darkTokens = ReaderPaletteTokens(
        theme = ReaderColorTheme.DARK,
        backgroundArgb = 0xFF212121.toInt(),
        foregroundArgb = 0xFFEEEEEE.toInt(),
        linkArgb = 0xFF81D4FA.toInt(),
        dividerArgb = 0xFF3A3A3A.toInt(),
        controlSurfaceArgb = 0xFF2C2C2C.toInt(),
        onControlSurfaceArgb = 0xFFEEEEEE.toInt(),
        labelRes = R.string.reader_theme_dark,
    )

    private val blackTokens = ReaderPaletteTokens(
        theme = ReaderColorTheme.BLACK,
        backgroundArgb = 0xFF000000.toInt(),
        foregroundArgb = 0xFFEEEEEE.toInt(),
        linkArgb = 0xFF81D4FA.toInt(),
        dividerArgb = 0xFF2B2B2B.toInt(),
        controlSurfaceArgb = 0xFF141414.toInt(),
        onControlSurfaceArgb = 0xFFEEEEEE.toInt(),
        labelRes = R.string.reader_theme_black,
    )

    /** Returns the [ReaderPaletteTokens] for [theme]. */
    fun tokensFor(theme: ReaderColorTheme): ReaderPaletteTokens = when (theme) {
        ReaderColorTheme.LIGHT -> lightTokens
        ReaderColorTheme.SEPIA -> sepiaTokens
        ReaderColorTheme.DARK -> darkTokens
        ReaderColorTheme.BLACK -> blackTokens
    }
}
