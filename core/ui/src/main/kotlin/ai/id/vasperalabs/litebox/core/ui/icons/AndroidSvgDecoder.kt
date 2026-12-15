package ai.id.vasperalabs.litebox.core.ui.icons

import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.core.graphics.createBitmap
import coil3.ImageLoader
import coil3.asImage
import coil3.decode.DecodeResult
import coil3.decode.Decoder
import coil3.decode.ImageSource
import coil3.fetch.SourceFetchResult
import coil3.request.Options
import coil3.size.Dimension
import com.caverock.androidsvg.SVG
import com.caverock.androidsvg.SVGParseException
import okio.Buffer
import java.io.ByteArrayInputStream
import java.io.IOException

/**
 * Coil 3 [Decoder] backed by AndroidSVG without external file resolution.
 * Bounds SVG payloads to [MAX_SVG_BYTES] and canvas rasterization to [MAX_SVG_CANVAS_PX].
 */
class AndroidSvgDecoder(
    private val source: ImageSource,
    private val options: Options,
) : Decoder {

    override suspend fun decode(): DecodeResult {
        val svgBytes = readBoundedBytes()
        val svg = try {
            // Never register an external SVGExternalFileResolver to block SSRF/file reads from SVG references.
            SVG.getFromInputStream(ByteArrayInputStream(svgBytes))
        } catch (e: SVGParseException) {
            throw IOException("Invalid SVG payload", e)
        }

        val (targetWidth, targetHeight) = resolveCanvasDimensions(options.size.width, options.size.height)
        if (svg.documentViewBox == null) {
            val intrinsicW = svg.documentWidth
            val intrinsicH = svg.documentHeight
            if (intrinsicW > 0f && intrinsicH > 0f) {
                svg.setDocumentViewBox(0f, 0f, intrinsicW, intrinsicH)
            }
        }
        svg.documentWidth = targetWidth.toFloat()
        svg.documentHeight = targetHeight.toFloat()

        val bitmap = createBitmap(targetWidth, targetHeight)
        val canvas = Canvas(bitmap)
        svg.renderToCanvas(canvas)

        return DecodeResult(
            image = bitmap.asImage(),
            isSampled = false,
        )
    }

    private fun readBoundedBytes(): ByteArray {
        return source.source().use { buffered ->
            val buffer = Buffer()
            val maxLimit = MAX_SVG_BYTES.toLong() + 1L
            var totalRead = 0L
            while (totalRead < maxLimit) {
                val read = buffered.read(buffer, maxLimit - totalRead)
                if (read == -1L) break
                totalRead += read
            }
            if (totalRead > MAX_SVG_BYTES) {
                throw IOException("SVG exceeds 2 MiB limit")
            }
            buffer.readByteArray()
        }
    }

    /** Coil 3 factory matching `image/svg+xml` MIME type or `<svg` XML prologue header bytes. */
    class Factory : Decoder.Factory {
        override fun create(
            result: SourceFetchResult,
            options: Options,
            imageLoader: ImageLoader,
        ): Decoder? {
            if (result.mimeType.equals(SVG_MIME_TYPE, ignoreCase = true)) {
                return AndroidSvgDecoder(result.source, options)
            }

            val peeked = result.source.source().peek()
            val buffer = Buffer()
            var totalRead = 0L
            while (totalRead < HEADER_PEEK_BYTES) {
                val read = peeked.read(buffer, HEADER_PEEK_BYTES - totalRead)
                if (read == -1L) break
                totalRead += read
            }
            val prefixBytes = buffer.readByteArray()
            return if (isSvgHeader(prefixBytes)) {
                AndroidSvgDecoder(result.source, options)
            } else {
                null
            }
        }
    }

    companion object {
        const val MAX_SVG_BYTES: Int = 2 * 1024 * 1024
        const val DEFAULT_SVG_CANVAS_PX: Int = 512
        const val MAX_SVG_CANVAS_PX: Int = 1024
        private const val HEADER_PEEK_BYTES: Long = 1024L
        private const val SVG_MIME_TYPE: String = "image/svg+xml"

        internal fun isSvgHeader(prefixBytes: ByteArray): Boolean {
            if (prefixBytes.isEmpty()) return false
            val text = prefixBytes.toString(Charsets.UTF_8).removePrefix("\uFEFF")
            var index = 0
            val length = text.length

            while (index < length) {
                while (index < length && text[index].isWhitespace()) {
                    index++
                }
                if (index >= length) return false

                index = when {
                    text.startsWith("<?", index) -> {
                        val end = text.indexOf("?>", index + 2)
                        if (end < 0) return false
                        end + 2
                    }
                    text.startsWith("<!--", index) -> {
                        val end = text.indexOf("-->", index + 4)
                        if (end < 0) return false
                        end + 3
                    }
                    text.startsWith("<!", index) -> {
                        val end = text.indexOf('>', index + 2)
                        if (end < 0) return false
                        end + 1
                    }
                    else -> break
                }
            }

            if (!text.startsWith("<svg", index, ignoreCase = true)) return false
            val afterTagIndex = index + 4
            if (afterTagIndex >= length) return true
            val nextChar = text[afterTagIndex]
            return nextChar.isWhitespace() || nextChar == '>' || nextChar == '/'
        }

        internal fun resolveCanvasDimensions(width: Dimension, height: Dimension): Pair<Int, Int> {
            return resolveSingleDimension(width) to resolveSingleDimension(height)
        }

        private fun resolveSingleDimension(dimension: Dimension): Int = when (dimension) {
            is Dimension.Pixels -> {
                if (dimension.px <= 0) {
                    DEFAULT_SVG_CANVAS_PX
                } else {
                    dimension.px.coerceAtMost(MAX_SVG_CANVAS_PX)
                }
            }
            Dimension.Undefined -> DEFAULT_SVG_CANVAS_PX
        }
    }
}
