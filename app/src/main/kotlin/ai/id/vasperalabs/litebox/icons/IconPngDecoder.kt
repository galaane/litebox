package ai.id.vasperalabs.litebox.icons

import android.content.Context
import android.graphics.Bitmap
import androidx.core.graphics.scale
import coil3.ImageLoader
import coil3.request.CachePolicy
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.size.Precision
import coil3.size.Scale
import coil3.toBitmap
import ai.id.vasperalabs.litebox.core.ui.icons.LiteAppIconStore
import ai.id.vasperalabs.litebox.feature.admin.IconDecodeGateway
import ai.id.vasperalabs.litebox.feature.admin.create.AdminUrlValidators
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.IOException
import kotlin.math.roundToInt

/**
 * Fetches remote HTTPS/loopback favicons or local picked images and encodes them as bounded
 * (`512x512`, `<= LiteAppIconStore.MAX_ICON_BYTES`) PNG payloads without touching disk/memory caches.
 */
class IconPngDecoder(
    context: Context,
    private val imageLoader: ImageLoader,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : IconDecodeGateway {
    private val appContext: Context = context.applicationContext ?: context

    /** Validates HTTPS/loopback [url] and decodes the remote icon into bounded PNG bytes off-Main. */
    override suspend fun fetchRemoteIconPng(url: String): Result<ByteArray> {
        val trimmedUrl = url.trim()
        if (!AdminUrlValidators.isAllowedHttpsOrLoopbackUrl(trimmedUrl)) {
            return Result.failure(IllegalArgumentException("Icon URL must use https:// or loopback http://"))
        }
        return decodeToBoundedPng(trimmedUrl)
    }

    /** Validates non-empty icon bytes (`<= LiteAppIconStore.MAX_ICON_BYTES`) and re-encodes them as bounded PNG bytes off-Main. */
    override suspend fun decodeIconBytesToPng(rawBytes: ByteArray): Result<ByteArray> {
        if (!isValidRawIconSize(rawBytes)) {
            return Result.failure(
                IllegalArgumentException("Icon payload size ${rawBytes.size} is outside 1..${LiteAppIconStore.MAX_ICON_BYTES} bytes"),
            )
        }
        return decodeToBoundedPng(rawBytes)
    }

    /** Decodes image [data] (URI, URL, file, or bytes) into bounded PNG bytes off-Main without caching. */
    suspend fun decodeToBoundedPng(data: Any): Result<ByteArray> = withContext(ioDispatcher) {
        try {
            val request = ImageRequest.Builder(appContext)
                .data(data)
                .size(MAX_ICON_DIMENSION_PX, MAX_ICON_DIMENSION_PX)
                .precision(Precision.INEXACT)
                .scale(Scale.FIT)
                .allowHardware(false)
                .memoryCachePolicy(CachePolicy.DISABLED)
                .diskCachePolicy(CachePolicy.DISABLED)
                .build()
            val result = imageLoader.execute(request)
            val success = result as? SuccessResult
                ?: return@withContext Result.failure(
                    (result as? ErrorResult)?.throwable ?: IOException("Unable to decode icon image"),
                )
            val decodedBitmap = success.image.toBitmap()
            var scaledBitmap: Bitmap? = null
            val (compressed, pngBytes) = try {
                if (decodedBitmap.width <= 0 || decodedBitmap.height <= 0) {
                    return@withContext Result.failure(IllegalArgumentException("Decoded bitmap has invalid size"))
                }
                val scaled = scaleBitmapToMaxDimension(decodedBitmap, MAX_ICON_DIMENSION_PX)
                scaledBitmap = scaled
                val output = ByteArrayOutputStream()
                val ok = scaled.compress(Bitmap.CompressFormat.PNG, 100, output)
                ok to output.toByteArray()
            } finally {
                val scaled = scaledBitmap
                if (scaled != null && scaled !== decodedBitmap && !scaled.isRecycled) {
                    scaled.recycle()
                }
                if (!decodedBitmap.isRecycled) {
                    decodedBitmap.recycle()
                }
            }
            if (!compressed) {
                return@withContext Result.failure(IOException("Failed to encode PNG icon"))
            }
            if (pngBytes.isEmpty() || pngBytes.size.toLong() > LiteAppIconStore.MAX_ICON_BYTES) {
                return@withContext Result.failure(
                    IllegalArgumentException("Encoded icon exceeds ${LiteAppIconStore.MAX_ICON_BYTES} bytes"),
                )
            }
            Result.success(pngBytes)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    private fun scaleBitmapToMaxDimension(bitmap: Bitmap, maxDimensionPx: Int): Bitmap {
        val width = bitmap.width
        val height = bitmap.height
        if (width <= maxDimensionPx && height <= maxDimensionPx && bitmap.config == Bitmap.Config.ARGB_8888) {
            return bitmap
        }
        val scale = if (width > maxDimensionPx || height > maxDimensionPx) {
            minOf(
                maxDimensionPx.toFloat() / width.toFloat(),
                maxDimensionPx.toFloat() / height.toFloat(),
            )
        } else {
            1f
        }
        val targetW = (width * scale).roundToInt().coerceIn(1, maxDimensionPx)
        val targetH = (height * scale).roundToInt().coerceIn(1, maxDimensionPx)
        val scaled = bitmap.scale(targetW, targetH)
        if (scaled.config == Bitmap.Config.ARGB_8888) {
            return scaled
        }
        val argb = scaled.copy(Bitmap.Config.ARGB_8888, false)
        if (scaled !== bitmap) {
            scaled.recycle()
        }
        return argb ?: bitmap
    }

    companion object {
        const val MAX_ICON_DIMENSION_PX: Int = 512

        /** Returns `true` when [rawBytes] is non-empty and within [LiteAppIconStore.MAX_ICON_BYTES]. */
        internal fun isValidRawIconSize(rawBytes: ByteArray): Boolean =
            rawBytes.isNotEmpty() && rawBytes.size.toLong() <= LiteAppIconStore.MAX_ICON_BYTES
    }
}
