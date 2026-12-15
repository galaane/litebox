package ai.id.vasperalabs.litebox.core.model

import kotlin.math.pow
import kotlin.math.roundToInt

/** Pure-Kotlin WCAG 2.x contrast and BT.601 luminance calculations over ARGB integers. */
object ColorContrast {
    const val LIGHT_INK_ARGB: Int = 0xFFFFFFFF.toInt()
    const val DARK_INK_ARGB: Int = 0xFF1C1B1F.toInt()

    /** Computes normalized BT.601 luma in `[0f, 1f]` from the RGB channels of [argb]. */
    fun bt601Luminance(argb: Int): Float {
        val r = ((argb ushr 16) and 0xFF) / 255.0f
        val g = ((argb ushr 8) and 0xFF) / 255.0f
        val b = (argb and 0xFF) / 255.0f
        return (0.299f * r + 0.587f * g + 0.114f * b).coerceIn(0.0f, 1.0f)
    }

    /** Computes WCAG 2.x relative luminance in `[0.0, 1.0]` using sRGB linearization threshold `0.04045`. */
    fun wcagRelativeLuminance(argb: Int): Double {
        val r = linearizeSrgbChannel((argb ushr 16) and 0xFF)
        val g = linearizeSrgbChannel((argb ushr 8) and 0xFF)
        val b = linearizeSrgbChannel(argb and 0xFF)
        return 0.2126 * r + 0.7152 * g + 0.0722 * b
    }

    /** Computes WCAG contrast ratio in `[1.0, 21.0]`, compositing translucent [foregroundArgb] over opaque [backgroundArgb]. */
    fun contrastRatio(foregroundArgb: Int, backgroundArgb: Int): Double {
        val opaqueBg = backgroundArgb or 0xFF000000.toInt()
        val fgAlpha = ((foregroundArgb ushr 24) and 0xFF) / 255.0
        val compositedFg = if (fgAlpha >= 1.0) {
            foregroundArgb
        } else {
            compositeOverOpaque(foregroundArgb, fgAlpha, opaqueBg)
        }
        val fgLum = wcagRelativeLuminance(compositedFg)
        val bgLum = wcagRelativeLuminance(opaqueBg)
        val lighter = maxOf(fgLum, bgLum)
        val darker = minOf(fgLum, bgLum)
        return (lighter + 0.05) / (darker + 0.05)
    }

    /** Selects whichever of [lightCandidateArgb] or [darkCandidateArgb] yields higher contrast on [backgroundArgb]. */
    fun pickHigherContrastForeground(
        backgroundArgb: Int,
        lightCandidateArgb: Int = LIGHT_INK_ARGB,
        darkCandidateArgb: Int = DARK_INK_ARGB,
    ): Int {
        val lightContrast = contrastRatio(lightCandidateArgb, backgroundArgb)
        val darkContrast = contrastRatio(darkCandidateArgb, backgroundArgb)
        return if (lightContrast >= darkContrast) lightCandidateArgb else darkCandidateArgb
    }

    private fun linearizeSrgbChannel(channel: Int): Double {
        val srgb = channel / 255.0
        return if (srgb <= 0.04045) srgb / 12.92 else ((srgb + 0.055) / 1.055).pow(2.4)
    }

    private fun compositeOverOpaque(fgArgb: Int, fgAlpha: Double, opaqueBgArgb: Int): Int {
        val invAlpha = 1.0 - fgAlpha
        val r = (((fgArgb ushr 16) and 0xFF) * fgAlpha + ((opaqueBgArgb ushr 16) and 0xFF) * invAlpha)
            .roundToInt()
            .coerceIn(0, 255)
        val g = (((fgArgb ushr 8) and 0xFF) * fgAlpha + ((opaqueBgArgb ushr 8) and 0xFF) * invAlpha)
            .roundToInt()
            .coerceIn(0, 255)
        val b = ((fgArgb and 0xFF) * fgAlpha + (opaqueBgArgb and 0xFF) * invAlpha)
            .roundToInt()
            .coerceIn(0, 255)
        return 0xFF000000.toInt() or (r shl 16) or (g shl 8) or b
    }
}
