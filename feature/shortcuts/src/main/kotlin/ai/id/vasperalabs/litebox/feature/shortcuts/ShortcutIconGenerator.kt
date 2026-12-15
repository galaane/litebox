package ai.id.vasperalabs.litebox.feature.shortcuts

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Rect
import android.graphics.RectF
import androidx.core.graphics.createBitmap
import androidx.core.graphics.drawable.IconCompat
import androidx.core.graphics.withClip
import coil3.ImageLoader
import coil3.request.CachePolicy
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import ai.id.vasperalabs.litebox.core.model.LiteApp
import ai.id.vasperalabs.litebox.core.model.SandboxPalette
import ai.id.vasperalabs.litebox.core.ui.icons.MonogramBitmapRenderer
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.math.roundToInt

/** Pixel dimensions for adaptive and legacy launcher shortcut bitmaps at a given display density. */
data class ShortcutIconGeometry(
    val adaptiveSizePx: Int,
    val contentSizePx: Int,
    val paddingPx: Int,
    val legacySizePx: Int,
)

/** Generated adaptive and legacy circular launcher shortcut icons for a Lite-App. */
data class GeneratedShortcutIcons(
    val adaptiveIcon: IconCompat,
    val legacyCircularBitmap: Bitmap,
)

/**
 * Generates white-backed 108dp adaptive icons (72dp safe-zone content, 18dp padding)
 * and shadowed circular legacy shortcut bitmaps from stored Lite-App icons or monograms.
 */
class ShortcutIconGenerator(
    private val imageLoader: ImageLoader,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    /** Decodes [iconFile] (or renders a monogram fallback) and produces adaptive and legacy shortcut icons. */
    suspend fun generate(
        context: Context,
        liteApp: LiteApp,
        iconFile: File?,
    ): GeneratedShortcutIcons = withContext(ioDispatcher) {
        val geometry = computeGeometry(context.resources.displayMetrics.density)
        val decodedBitmap = loadBitmapOrNull(context, iconFile, geometry.contentSizePx)
        val contentBitmap = decodedBitmap ?: MonogramBitmapRenderer.renderMonogramBitmap(
            name = liteApp.name,
            backgroundArgb = SandboxPalette.parseThemeColorOrDefault(liteApp.themeColorHex),
            sizePx = geometry.contentSizePx,
        )

        val adaptiveBitmap: Bitmap
        val legacyBitmap: Bitmap
        try {
            adaptiveBitmap = renderAdaptiveBitmap(contentBitmap, geometry)
            legacyBitmap = renderLegacyCircularBitmap(contentBitmap, geometry.legacySizePx)
        } finally {
            if (!contentBitmap.isRecycled) {
                contentBitmap.recycle()
            }
        }

        GeneratedShortcutIcons(
            adaptiveIcon = IconCompat.createWithAdaptiveBitmap(adaptiveBitmap),
            legacyCircularBitmap = legacyBitmap,
        )
    }

    private suspend fun loadBitmapOrNull(
        context: Context,
        iconFile: File?,
        sizePx: Int,
    ): Bitmap? {
        if (iconFile == null || !iconFile.isFile || iconFile.length() <= 0L) return null
        val request = ImageRequest.Builder(context)
            .data(iconFile)
            .size(sizePx, sizePx)
            .allowHardware(false)
            .memoryCachePolicy(CachePolicy.DISABLED)
            .diskCachePolicy(CachePolicy.DISABLED)
            .build()
        val result = imageLoader.execute(request)
        return (result as? SuccessResult)?.image?.toBitmap()
    }

    private fun renderAdaptiveBitmap(
        contentBitmap: Bitmap,
        geometry: ShortcutIconGeometry,
    ): Bitmap {
        val out = createBitmap(geometry.adaptiveSizePx, geometry.adaptiveSizePx)
        val canvas = Canvas(out)
        canvas.drawColor(Color.WHITE)

        val dst = Rect(
            geometry.paddingPx,
            geometry.paddingPx,
            geometry.paddingPx + geometry.contentSizePx,
            geometry.paddingPx + geometry.contentSizePx,
        )
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.drawBitmap(contentBitmap, null, dst, paint)
        return out
    }

    private fun renderLegacyCircularBitmap(
        contentBitmap: Bitmap,
        sizePx: Int,
    ): Bitmap {
        val safeSize = sizePx.coerceAtLeast(1)
        val out = createBitmap(safeSize, safeSize)
        val canvas = Canvas(out)

        val center = safeSize / 2f
        val shadowRadius = (safeSize * 0.04f).coerceAtLeast(1f)
        val shadowOffsetY = (safeSize * 0.02f).coerceAtLeast(0.5f)
        val circleRadius = (safeSize / 2f - shadowRadius - shadowOffsetY).coerceAtLeast(1f)

        val backingPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.WHITE
            setShadowLayer(shadowRadius, 0f, shadowOffsetY, LEGACY_SHADOW_COLOR)
        }
        canvas.drawCircle(center, center, circleRadius, backingPaint)

        val clipPath = Path().apply {
            addCircle(center, center, circleRadius, Path.Direction.CW)
        }
        val dst = RectF(
            center - circleRadius,
            center - circleRadius,
            center + circleRadius,
            center + circleRadius,
        )
        val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
        canvas.withClip(clipPath) {
            drawBitmap(contentBitmap, null, dst, bitmapPaint)
        }

        return out
    }

    /** Adaptive and legacy icon geometry constants and density scaling helper. */
    companion object {
        const val ICON_CONTENT_DP: Int = 72
        const val ADAPTIVE_CANVAS_DP: Int = 108
        const val ADAPTIVE_PADDING_DP: Int = 18
        const val LEGACY_CIRCLE_SCALE: Float = 0.6667f
        private const val LEGACY_SHADOW_COLOR: Int = 0x40000000

        /** Computes rounded pixel dimensions for [density], clamping non-positive/NaN densities to `1f`. */
        fun computeGeometry(density: Float): ShortcutIconGeometry {
            val safeDensity = if (density.isFinite() && density > 0f) density else 1f
            val adaptiveSizePx = (ADAPTIVE_CANVAS_DP * safeDensity).roundToInt().coerceAtLeast(1)
            val contentSizePx = (ICON_CONTENT_DP * safeDensity).roundToInt().coerceAtLeast(1)
            val paddingPx = (ADAPTIVE_PADDING_DP * safeDensity).roundToInt().coerceAtLeast(0)
            val legacySizePx = (adaptiveSizePx * LEGACY_CIRCLE_SCALE).roundToInt().coerceAtLeast(1)
            return ShortcutIconGeometry(
                adaptiveSizePx = adaptiveSizePx,
                contentSizePx = contentSizePx,
                paddingPx = paddingPx,
                legacySizePx = legacySizePx,
            )
        }
    }
}
