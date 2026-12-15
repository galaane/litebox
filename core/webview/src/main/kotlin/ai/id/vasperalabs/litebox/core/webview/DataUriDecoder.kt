package ai.id.vasperalabs.litebox.core.webview

import ai.id.vasperalabs.litebox.core.rustbridge.RustCoreBridge
import java.io.ByteArrayOutputStream
import java.time.Instant
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.Base64
import java.util.Locale

/** Decoded payload, normalized MIME type, and sanitized filename extracted from a `data:` URI. */
data class DecodedDataUri(
    val bytes: ByteArray,
    val mimeType: String,
    val suggestedFilename: String,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is DecodedDataUri) return false
        return bytes.contentEquals(other.bytes) &&
            mimeType == other.mimeType &&
            suggestedFilename == other.suggestedFilename
    }

    override fun hashCode(): Int {
        var result = bytes.contentHashCode()
        result = 31 * result + mimeType.hashCode()
        result = 31 * result + suggestedFilename.hashCode()
        return result
    }
}

/** Pure-JVM decoder for `data:` URIs enforcing a 32 MiB decoded budget and filename sanitization. */
object DataUriDecoder {
    /** Maximum allowed decoded byte payload size (`32 MiB`). */
    const val MAX_DECODED_BYTES: Long = 32L * 1024L * 1024L

    private const val DEFAULT_MIME_TYPE: String = "application/octet-stream"
    private val TIMESTAMP_FORMATTER: DateTimeFormatter =
        DateTimeFormatter.ofPattern("yyyy-MM-dd-HH.mm.ss", Locale.US).withZone(ZoneOffset.UTC)

    /** Decodes a Base64 or percent-encoded [dataUri] into [DecodedDataUri], enforcing [MAX_DECODED_BYTES]. */
    fun decode(
        dataUri: String,
        nowMs: Long = System.currentTimeMillis(),
        sanitizeFilename: (String) -> String = RustCoreBridge::sanitizeFilename,
    ): Result<DecodedDataUri> {
        val trimmed = dataUri.trim()
        if (!trimmed.startsWith("data:", ignoreCase = true)) {
            return Result.failure(IllegalArgumentException("URI must start with data:"))
        }
        val commaIndex = trimmed.indexOf(',')
        if (commaIndex < 0) {
            return Result.failure(IllegalArgumentException("Data URI is missing comma delimiter"))
        }

        val header = trimmed.substring("data:".length, commaIndex)
        val payload = trimmed.substring(commaIndex + 1)
        if (payload.isBlank()) {
            return Result.failure(IllegalArgumentException("Data URI payload is blank"))
        }

        val (mimeType, isBase64) = parseHeader(header)
        val decodedBytesResult = if (isBase64) {
            decodeBase64Payload(payload)
        } else {
            decodePercentPayload(payload)
        }

        return decodedBytesResult.mapCatching { bytes ->
            if (bytes.size.toLong() > MAX_DECODED_BYTES) {
                throw IllegalArgumentException("Decoded data URI exceeds $MAX_DECODED_BYTES bytes")
            }
            val ext = extensionForMimeType(mimeType)
            val timestamp = TIMESTAMP_FORMATTER.format(Instant.ofEpochMilli(nowMs))
            val rawFilename = "LiteBox-$timestamp.$ext"
            val sanitized = sanitizeFilename(rawFilename).ifBlank { "LiteBox-$timestamp.bin" }
            DecodedDataUri(
                bytes = bytes,
                mimeType = mimeType,
                suggestedFilename = sanitized,
            )
        }
    }

    /** Maps [mimeType] to a canonical file extension, defaulting to `"bin"` for unknown or blank subtypes. */
    fun extensionForMimeType(mimeType: String): String {
        val normalized = mimeType.substringBefore(';').trim().lowercase(Locale.US)
        return when (normalized) {
            "image/png" -> "png"
            "image/jpeg" -> "jpg"
            "image/webp" -> "webp"
            "application/pdf" -> "pdf"
            "text/plain" -> "txt"
            "text/csv" -> "csv"
            "application/json" -> "json"
            "text/javascript", "application/javascript" -> "js"
            "application/zip" -> "zip"
            DEFAULT_MIME_TYPE -> "bin"
            else -> {
                val subtype = normalized.substringAfter('/', "").substringBefore('+').trim()
                val alnum = subtype.filter { it.isLetterOrDigit() }
                alnum.ifEmpty { "bin" }
            }
        }
    }

    private fun parseHeader(header: String): Pair<String, Boolean> {
        if (header.isBlank()) {
            return DEFAULT_MIME_TYPE to false
        }
        val tokens = header.split(';')
        val firstToken = tokens.firstOrNull()?.trim().orEmpty()
        val mimeType = if (
            firstToken.isNotEmpty() &&
            !firstToken.equals("base64", ignoreCase = true) &&
            !firstToken.contains('=') &&
            firstToken.contains('/')
        ) {
            firstToken.lowercase(Locale.US)
        } else {
            DEFAULT_MIME_TYPE
        }
        val isBase64 = tokens.any { it.trim().equals("base64", ignoreCase = true) }
        return mimeType to isBase64
    }

    private fun decodeBase64Payload(payload: String): Result<ByteArray> {
        var nonWsCount = 0L
        var padCount = 0
        var seenPadding = false

        for (index in 0 until payload.length) {
            val ch = payload[index]
            if (ch.isWhitespace()) continue
            if (ch == '=') {
                seenPadding = true
                padCount++
                if (padCount > 2) {
                    return Result.failure(IllegalArgumentException("Invalid Base64 padding"))
                }
            } else {
                if (seenPadding || !isBase64DataChar(ch)) {
                    return Result.failure(IllegalArgumentException("Invalid Base64 character in data URI"))
                }
            }
            nonWsCount++
        }

        if (nonWsCount == 0L || nonWsCount % 4L == 1L) {
            return Result.failure(IllegalArgumentException("Invalid Base64 payload length"))
        }

        val estimatedDecodedBytes = when (nonWsCount % 4L) {
            0L -> (nonWsCount / 4L) * 3L - padCount
            2L -> (nonWsCount / 4L) * 3L + 1L
            3L -> (nonWsCount / 4L) * 3L + 2L
            else -> return Result.failure(IllegalArgumentException("Invalid Base64 payload length"))
        }
        if (estimatedDecodedBytes > MAX_DECODED_BYTES) {
            return Result.failure(IllegalArgumentException("Base64 payload exceeds $MAX_DECODED_BYTES decoded bytes"))
        }

        val compact = ByteArray(nonWsCount.toInt())
        var outIndex = 0
        for (index in 0 until payload.length) {
            val ch = payload[index]
            if (!ch.isWhitespace()) {
                compact[outIndex++] = ch.code.toByte()
            }
        }

        return runCatching {
            val decoded = Base64.getDecoder().decode(compact)
            if (decoded.size.toLong() > MAX_DECODED_BYTES) {
                throw IllegalArgumentException("Decoded Base64 exceeds $MAX_DECODED_BYTES bytes")
            }
            decoded
        }
    }

    private fun decodePercentPayload(payload: String): Result<ByteArray> {
        val estimatedBytes = estimatePercentDecodedBytes(payload)
        if (estimatedBytes < 0L) {
            return Result.failure(IllegalArgumentException("Malformed percent encoding in data URI"))
        }
        if (estimatedBytes > MAX_DECODED_BYTES) {
            return Result.failure(IllegalArgumentException("Percent-encoded payload exceeds $MAX_DECODED_BYTES bytes"))
        }

        val output = ByteArrayOutputStream(estimatedBytes.toInt())
        var index = 0
        while (index < payload.length) {
            val ch = payload[index]
            if (ch == '%') {
                if (index + 2 >= payload.length) {
                    return Result.failure(IllegalArgumentException("Truncated percent escape in data URI"))
                }
                val hi = payload[index + 1].digitToIntOrNull(16)
                val lo = payload[index + 2].digitToIntOrNull(16)
                if (hi == null || lo == null) {
                    return Result.failure(IllegalArgumentException("Invalid hex escape in data URI"))
                }
                output.write((hi shl 4) or lo)
                index += 3
            } else {
                val utf8 = ch.toString().toByteArray(Charsets.UTF_8)
                output.write(utf8)
                index++
            }
            if (output.size().toLong() > MAX_DECODED_BYTES) {
                return Result.failure(IllegalArgumentException("Decoded data URI exceeds $MAX_DECODED_BYTES bytes"))
            }
        }
        return Result.success(output.toByteArray())
    }

    private fun estimatePercentDecodedBytes(payload: String): Long {
        var total = 0L
        var index = 0
        while (index < payload.length) {
            val ch = payload[index]
            if (ch == '%') {
                if (index + 2 >= payload.length) return -1L
                if (payload[index + 1].digitToIntOrNull(16) == null || payload[index + 2].digitToIntOrNull(16) == null) {
                    return -1L
                }
                total += 1L
                index += 3
            } else {
                total += utf8ByteLength(ch)
                index++
            }
            if (total > MAX_DECODED_BYTES) {
                return total
            }
        }
        return total
    }

    private fun utf8ByteLength(ch: Char): Long {
        val code = ch.code
        return when {
            code <= 0x7F -> 1L
            code <= 0x7FF -> 2L
            Character.isSurrogate(ch) -> 2L // Surrogate pair of 2 UTF-16 chars sums to 4 UTF-8 bytes.
            else -> 3L
        }
    }

    private fun isBase64DataChar(ch: Char): Boolean =
        ch in 'A'..'Z' || ch in 'a'..'z' || ch in '0'..'9' || ch == '+' || ch == '/'
}
