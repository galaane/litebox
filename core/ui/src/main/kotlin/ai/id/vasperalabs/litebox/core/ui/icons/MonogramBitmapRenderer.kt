package ai.id.vasperalabs.litebox.core.ui.icons

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Typeface
import androidx.core.graphics.createBitmap
import ai.id.vasperalabs.litebox.core.model.ColorContrast
import java.util.Locale

/** Renders circular single-character monogram bitmaps with WCAG-contrasted ink. */
object MonogramBitmapRenderer {
    /** Extracts the uppercased leading character of [name] (via `Locale.ROOT`), or `"?"` if blank. */
    fun monogramCharacter(name: String): String {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return "?"
        val firstCodePoint = trimmed.codePointAt(0)
        return String(intArrayOf(firstCodePoint), 0, 1).uppercase(Locale.ROOT)
    }

    /** Renders a circular [sizePx] x [sizePx] ARGB_8888 monogram icon onto [backgroundArgb]. */
    fun renderMonogramBitmap(
        name: String,
        backgroundArgb: Int,
        sizePx: Int,
    ): Bitmap {
        val safeSize = sizePx.coerceAtLeast(1)
        val bitmap = createBitmap(safeSize, safeSize)
        val canvas = Canvas(bitmap)
        val center = safeSize / 2f
        val radius = (safeSize / 2f - 2f).coerceAtLeast(1f)

        val backgroundPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = backgroundArgb
        }
        canvas.drawCircle(center, center, radius, backgroundPaint)

        val letter = monogramCharacter(name)
        val inkArgb = ColorContrast.pickHigherContrastForeground(backgroundArgb)
        val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = Typeface.DEFAULT_BOLD
            color = inkArgb
            textAlign = Paint.Align.CENTER
            textSize = safeSize * 0.52f
            if (inkArgb == ColorContrast.LIGHT_INK_ARGB) {
                setShadowLayer(
                    (safeSize * 0.04f).coerceAtLeast(1f),
                    0f,
                    (safeSize * 0.02f).coerceAtLeast(0.5f),
                    0x40000000,
                )
            }
        }

        val textBaselineY = center - (textPaint.fontMetrics.ascent + textPaint.fontMetrics.descent) / 2f
        canvas.drawText(letter, center, textBaselineY, textPaint)
        return bitmap
    }
}
