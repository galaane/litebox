package ai.id.vasperalabs.litebox.core.webview

import java.io.ByteArrayOutputStream
import java.util.Locale

/** Pure-Kotlin inspector for Android `intent://...#Intent;...;end` URIs without Android framework calls. */
internal object IntentUriInspector {
    data class ParsedIntentUri(
        val authorityHost: String?,
        val innerScheme: String?,
        val packageName: String?,
        val fallbackUrl: String?,
        val reconstructedUrl: String?,
    )

    private const val INTENT_SCHEME_PREFIX: String = "intent:"
    private const val INTENT_FRAGMENT_MARKER: String = "#Intent;"
    private const val INTENT_FRAGMENT_BARE: String = "#Intent"
    private const val INTENT_END_MARKER: String = "end"

    /** Parses an `intent:` URI into its inner scheme, authority host, package, fallback, and target URL. */
    fun parse(rawUri: String): ParsedIntentUri? {
        val trimmed = rawUri.trim()
        if (!trimmed.startsWith(INTENT_SCHEME_PREFIX, ignoreCase = true)) {
            return null
        }

        val afterPrefix = trimmed.substring(INTENT_SCHEME_PREFIX.length)
        val lastHashOffset = afterPrefix.lastIndexOf('#')
        val (uriBody, paramsSection) = when {
            lastHashOffset >= 0 && afterPrefix.startsWith(INTENT_FRAGMENT_MARKER, lastHashOffset, ignoreCase = true) -> {
                afterPrefix.substring(0, lastHashOffset) to
                    afterPrefix.substring(lastHashOffset + INTENT_FRAGMENT_MARKER.length)
            }

            lastHashOffset >= 0 && afterPrefix.substring(lastHashOffset).equals(INTENT_FRAGMENT_BARE, ignoreCase = true) -> {
                afterPrefix.substring(0, lastHashOffset) to ""
            }

            else -> afterPrefix to ""
        }

        var innerScheme: String? = null
        var explicitPackage: String? = null
        var componentPackage: String? = null
        var fallbackUrl: String? = null

        if (paramsSection.isNotEmpty()) {
            for (segment in paramsSection.split(';')) {
                if (segment.equals(INTENT_END_MARKER, ignoreCase = true)) {
                    break
                }
                if (segment.isEmpty()) continue
                val eqIndex = segment.indexOf('=')
                if (eqIndex <= 0) continue

                val key = segment.substring(0, eqIndex).trim()
                val rawValue = segment.substring(eqIndex + 1)
                val decodedValue = percentDecode(rawValue).trim()

                when {
                    key.equals("scheme", ignoreCase = true) -> {
                        innerScheme = decodedValue.lowercase(Locale.ROOT).takeIf { it.isNotEmpty() }
                    }

                    key.equals("package", ignoreCase = true) -> {
                        explicitPackage = decodedValue.takeIf { it.isNotEmpty() }
                    }

                    key.equals("S.browser_fallback_url", ignoreCase = true) -> {
                        fallbackUrl = decodedValue.takeIf { it.isNotEmpty() }
                    }

                    key.equals("action", ignoreCase = true) -> {
                        // Decoded cleanly; no additional fields required on ParsedIntentUri.
                    }

                    key.equals("component", ignoreCase = true) -> {
                        componentPackage = decodedValue
                            .substringBefore('/')
                            .trim()
                            .takeIf { it.isNotEmpty() }
                    }
                }
            }
        }

        val authorityHost = extractAuthorityHost(uriBody)
        val reconstructedUrl = innerScheme?.let { scheme -> "$scheme:$uriBody" }

        return ParsedIntentUri(
            authorityHost = authorityHost,
            innerScheme = innerScheme,
            packageName = explicitPackage ?: componentPackage,
            fallbackUrl = fallbackUrl,
            reconstructedUrl = reconstructedUrl,
        )
    }

    private fun extractAuthorityHost(uriBody: String): String? {
        if (!uriBody.startsWith("//")) return null
        val authority = uriBody
            .substring(2)
            .substringBefore('/')
            .substringBefore('?')
            .substringBefore('#')
            .substringBefore('\\')
        if (authority.isEmpty()) return null
        val hostPort = authority.substringAfterLast('@')
        if (hostPort.isEmpty()) return null
        val rawHost = if (hostPort.startsWith('[')) {
            val closeBracket = hostPort.indexOf(']')
            if (closeBracket <= 1) return null
            hostPort.substring(1, closeBracket)
        } else {
            hostPort.substringBefore(':')
        }
        return rawHost.trim().lowercase(Locale.ROOT).trimEnd('.').takeIf { it.isNotEmpty() }
    }

    private fun percentDecode(input: String): String {
        if ('%' !in input) return input
        val out = ByteArrayOutputStream(input.length)
        var i = 0
        while (i < input.length) {
            val ch = input[i]
            if (ch == '%' && i + 2 < input.length) {
                val hi = hexDigit(input[i + 1])
                val lo = hexDigit(input[i + 2])
                if (hi >= 0 && lo >= 0) {
                    out.write((hi shl 4) or lo)
                    i += 3
                    continue
                }
            }
            if (ch.code < 0x80) {
                out.write(ch.code)
            } else {
                val utf8 = ch.toString().toByteArray(Charsets.UTF_8)
                out.write(utf8, 0, utf8.size)
            }
            i++
        }
        return out.toString(Charsets.UTF_8.name())
    }

    private fun hexDigit(ch: Char): Int = when (ch) {
        in '0'..'9' -> ch - '0'
        in 'a'..'f' -> ch - 'a' + 10
        in 'A'..'F' -> ch - 'A' + 10
        else -> -1
    }
}
