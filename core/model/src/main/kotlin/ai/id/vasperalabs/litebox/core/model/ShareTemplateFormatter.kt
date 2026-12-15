package ai.id.vasperalabs.litebox.core.model

/** Normalized result of splitting shared text into raw text, extracted URL, and remaining title text. */
data class ParsedShareText(
    val rawText: String,
    val extractedUrl: String?,
    val remainingText: String,
)

/** Pure-Kotlin formatter for `EndpointRole.SHARE` URL templates (`%s`, `%u`, `%t`). */
object ShareTemplateFormatter {
    /** Splits [rawText] using optional [extractedUrl] and collapses whitespace left around the removed URL. */
    fun parseShareText(rawText: String, extractedUrl: String?): ParsedShareText {
        val url = extractedUrl?.takeIf { it.isNotEmpty() }
        val remaining = if (url != null) {
            val matchIndex = rawText.indexOf(url)
            if (matchIndex >= 0) {
                val withoutUrl = rawText.substring(0, matchIndex) + rawText.substring(matchIndex + url.length)
                withoutUrl.replace(WHITESPACE_RUN, " ").trim()
            } else {
                rawText.trim()
            }
        } else {
            rawText.trim()
        }
        return ParsedShareText(
            rawText = rawText,
            extractedUrl = url,
            remainingText = remaining,
        )
    }

    /** Encodes [value] using RFC 3986 unreserved characters (`A-Z a-z 0-9 - _ . ~`) over UTF-8 bytes. */
    fun percentEncodeUtf8(value: String): String {
        val bytes = value.toByteArray(Charsets.UTF_8)
        val out = StringBuilder(bytes.size)
        for (byte in bytes) {
            val code = byte.toInt() and 0xFF
            if (isUnreservedRfc3986(code)) {
                out.append(code.toChar())
            } else {
                out.append('%')
                out.append(HEX_DIGITS[code ushr 4])
                out.append(HEX_DIGITS[code and 0x0F])
            }
        }
        return out.toString()
    }

    /** Expands `%s`, `%u`, and `%t` in [templateUrl] in one pass; returns `null` for URL-only templates without a URL or unsafe results. */
    fun expandShareTemplate(templateUrl: String, payload: ParsedShareText): String? {
        if (templateUrl.isBlank()) return null

        val out = StringBuilder(templateUrl.length + 64)
        var hasS = false
        var hasU = false
        var hasT = false
        var i = 0
        while (i < templateUrl.length) {
            if (templateUrl[i] == '%' && i + 1 < templateUrl.length) {
                when (templateUrl[i + 1]) {
                    's' -> {
                        hasS = true
                        out.append(percentEncodeUtf8(payload.rawText))
                        i += 2
                        continue
                    }
                    'u' -> {
                        hasU = true
                        out.append(percentEncodeUtf8(payload.extractedUrl.orEmpty()))
                        i += 2
                        continue
                    }
                    't' -> {
                        hasT = true
                        out.append(percentEncodeUtf8(payload.remainingText))
                        i += 2
                        continue
                    }
                }
            }
            out.append(templateUrl[i])
            i++
        }

        if (payload.extractedUrl == null && hasU && !hasS && !hasT) {
            return null
        }

        val expanded = out.toString()
        return expanded.takeIf { LiteAppValidators.isNavigableStartUrl(it) }
    }

    private fun isUnreservedRfc3986(code: Int): Boolean =
        (code in 'A'.code..'Z'.code) ||
            (code in 'a'.code..'z'.code) ||
            (code in '0'.code..'9'.code) ||
            code == '-'.code ||
            code == '_'.code ||
            code == '.'.code ||
            code == '~'.code

    private val WHITESPACE_RUN = Regex("\\s+")
    private const val HEX_DIGITS = "0123456789ABCDEF"
}
