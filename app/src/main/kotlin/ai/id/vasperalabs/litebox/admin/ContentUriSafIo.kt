package ai.id.vasperalabs.litebox.admin

import android.content.ContentResolver
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.net.toUri
import java.io.ByteArrayOutputStream
import java.io.FileNotFoundException
import java.io.InputStream
import java.io.OutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction

/**
 * Shared SAF `content://` URI validation, bounded stream reading, display-name lookup, and
 * truncating output-stream helpers for Admin transfer gateways.
 */
internal object ContentUriSafIo {
    /** Parses [uriString] only when it passes `content://` scheme validation. */
    fun parseAllowedContentUri(uriString: String?): Uri? {
        if (!isAllowedContentUriString(uriString)) return null
        val uri = uriString!!.trim().toUri()
        return uri.takeIf(::isAllowedContentUri)
    }

    /** Returns `true` only when [uri] uses the `content://` scheme. */
    fun isAllowedContentUri(uri: Uri?): Boolean =
        uri?.scheme == ContentResolver.SCHEME_CONTENT

    /** Pure-JVM check enforcing `content://` scheme, non-blank authority prefix, and no control characters. */
    fun isAllowedContentUriString(uriString: String?): Boolean {
        val trimmed = uriString?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        if (trimmed.any { it.isISOControl() }) return false
        return trimmed.startsWith("${ContentResolver.SCHEME_CONTENT}://")
    }

    /** Opens a truncating `OutputStream` (`"wt"`, falling back to `"w"` when unsupported). */
    fun openTruncatingOutputStream(resolver: ContentResolver, uri: Uri): OutputStream {
        val stream = try {
            resolver.openOutputStream(uri, "wt") ?: resolver.openOutputStream(uri, "w")
        } catch (_: IllegalArgumentException) {
            resolver.openOutputStream(uri, "w")
        } catch (_: FileNotFoundException) {
            resolver.openOutputStream(uri, "w")
        } catch (_: UnsupportedOperationException) {
            resolver.openOutputStream(uri, "w")
        }
        return stream ?: throw FileNotFoundException("Unable to open output stream for $uri")
    }

    /**
     * Reads at most [maxBytes] from [input] chunk-by-chunk (throwing before buffering unbounded payloads)
     * and decodes with strict UTF-8 validation (`CodingErrorAction.REPORT`).
     */
    fun readBoundedUtf8Text(
        input: InputStream,
        maxBytes: Long,
        emptyMessage: String = "Payload is empty",
        oversizedMessage: String = "Payload exceeds $maxBytes bytes",
    ): String {
        val bytes = readBoundedBytes(
            input = input,
            maxBytes = maxBytes,
            emptyMessage = emptyMessage,
            oversizedMessage = oversizedMessage,
        )
        val decoder = Charsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        return decoder.decode(ByteBuffer.wrap(bytes)).toString()
    }

    /** Reads chunk-by-chunk from [input] up to [maxBytes], rejecting `0`-byte or `> maxBytes` streams. */
    fun readBoundedBytes(
        input: InputStream,
        maxBytes: Long,
        emptyMessage: String,
        oversizedMessage: String,
    ): ByteArray {
        require(maxBytes > 0L) { "maxBytes must be positive" }
        val bufferSize = minOf(DEFAULT_BUFFER_SIZE.toLong(), maxBytes).toInt().coerceAtLeast(1)
        val buffer = ByteArray(bufferSize)
        val out = ByteArrayOutputStream()
        var totalRead = 0L
        try {
            while (true) {
                val remainingPlusOne = (maxBytes + 1L) - totalRead
                if (remainingPlusOne <= 0L) {
                    throw IllegalArgumentException(oversizedMessage)
                }
                val toRead = minOf(buffer.size.toLong(), remainingPlusOne).toInt()
                val count = input.read(buffer, 0, toRead)
                if (count < 0) break
                if (count == 0) continue
                totalRead += count
                if (totalRead > maxBytes) {
                    throw IllegalArgumentException(oversizedMessage)
                }
                out.write(buffer, 0, count)
            }
            if (totalRead == 0L) {
                throw IllegalArgumentException(emptyMessage)
            }
            return out.toByteArray()
        } finally {
            buffer.fill(0)
        }
    }

    /** Best-effort query of `OpenableColumns.DISPLAY_NAME` for a `content://` [uri]. */
    fun queryDisplayName(resolver: ContentResolver, uri: Uri): String? = try {
        resolver.query(
            uri,
            arrayOf(OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null,
        )?.use { cursor ->
            if (!cursor.moveToFirst()) return@use null
            val colIndex = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
            if (colIndex < 0) return@use null
            cursor.getString(colIndex)?.trim()?.takeIf { it.isNotEmpty() }
        }
    } catch (_: Throwable) {
        null
    }
}
