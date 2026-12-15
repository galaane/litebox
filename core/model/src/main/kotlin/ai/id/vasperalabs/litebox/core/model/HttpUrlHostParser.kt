package ai.id.vasperalabs.litebox.core.model

import java.net.IDN
import java.util.Locale

/**
 * Pure-Kotlin HTTP(S) authority parser supporting underscore subdomains, IDN Punycode labels via
 * [IDN.ALLOW_UNASSIGNED], bracketed IPv6 literals, and ports without DNS resolution.
 */
internal object HttpUrlHostParser {
    private const val MAX_DNS_HOST_LENGTH: Int = 253
    private const val MAX_DNS_LABEL_LENGTH: Int = 63
    private const val MIN_PORT: Int = 1
    private const val MAX_PORT: Int = 65_535

    data class ParsedHttpHostPort(
        val normalizedHost: String,
        val effectivePort: Int,
    )

    /** Extracts and normalizes the host and effective port from an HTTP(S) URL, or `null`. */
    fun parseHttpHostAndPort(rawUrl: String?): ParsedHttpHostPort? {
        val trimmed = rawUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (trimmed.any { it.isWhitespace() || it.isISOControl() }) return null

        val (defaultPort, afterScheme) = when {
            trimmed.startsWith("https://", ignoreCase = true) -> 443 to trimmed.substring(8)
            trimmed.startsWith("http://", ignoreCase = true) -> 80 to trimmed.substring(7)
            else -> return null
        }

        val authorityEnd = afterScheme.indexOfAny(charArrayOf('/', '?', '#', '\\'))
        val authority = if (authorityEnd >= 0) afterScheme.substring(0, authorityEnd) else afterScheme
        if (authority.isEmpty()) return null

        val hostPort = authority.substringAfterLast('@')
        if (hostPort.isEmpty()) return null

        return if (hostPort.startsWith('[')) {
            val closeBracket = hostPort.indexOf(']')
            if (closeBracket <= 1) return null
            val rawIpv6 = hostPort.substring(1, closeBracket)
            val remainder = hostPort.substring(closeBracket + 1)
            val port = when {
                remainder.isEmpty() -> defaultPort
                remainder.startsWith(':') -> parsePort(remainder.substring(1)) ?: return null
                else -> return null
            }
            val normalizedIpv6 = normalizeIpv6Literal(rawIpv6) ?: return null
            ParsedHttpHostPort(normalizedHost = normalizedIpv6, effectivePort = port)
        } else {
            if (']' in hostPort) return null
            val firstColon = hostPort.indexOf(':')
            val (rawHost, port) = if (firstColon < 0) {
                hostPort to defaultPort
            } else {
                val secondColon = hostPort.indexOf(':', firstColon + 1)
                if (secondColon >= 0) return null
                val hostPart = hostPort.substring(0, firstColon)
                val portPart = hostPort.substring(firstColon + 1)
                val parsedPort = parsePort(portPart) ?: return null
                hostPart to parsedPort
            }
            val normalizedHost = normalizeDnsOrIpv4Host(rawHost) ?: return null
            ParsedHttpHostPort(normalizedHost = normalizedHost, effectivePort = port)
        }
    }

    /** Normalizes a bare host string (DNS, IDN, underscore label, IPv4, or IPv6) without DNS lookup. */
    fun normalizeHost(rawHost: String?): String? {
        val trimmed = rawHost?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (trimmed.any { it.isWhitespace() || it.isISOControl() }) return null
        if (trimmed.startsWith('[')) {
            if (!trimmed.endsWith(']') || trimmed.length <= 2) return null
            return normalizeIpv6Literal(trimmed.substring(1, trimmed.length - 1))
        }
        if (']' in trimmed) return null
        if (':' in trimmed) {
            return normalizeIpv6Literal(trimmed)
        }
        return normalizeDnsOrIpv4Host(trimmed)
    }

    private fun parsePort(rawPort: String): Int? {
        if (rawPort.isEmpty() || !rawPort.all { it in '0'..'9' }) return null
        val port = rawPort.toIntOrNull() ?: return null
        return port.takeIf { it in MIN_PORT..MAX_PORT }
    }

    private fun normalizeDnsOrIpv4Host(rawHost: String): String? {
        val singleTrailingDotStripped = if (rawHost.endsWith('.')) rawHost.dropLast(1) else rawHost
        if (singleTrailingDotStripped.isEmpty()) return null
        val asciiHost = try {
            IDN.toASCII(singleTrailingDotStripped, IDN.ALLOW_UNASSIGNED)
        } catch (_: IllegalArgumentException) {
            return null
        }.lowercase(Locale.ROOT)
        if (asciiHost.isEmpty() || asciiHost.length > MAX_DNS_HOST_LENGTH) return null
        val labels = asciiHost.split('.')
        if (labels.any { !isValidHttpHostLabel(it) }) return null
        return asciiHost
    }

    private fun isValidHttpHostLabel(label: String): Boolean {
        if (label.isEmpty() || label.length > MAX_DNS_LABEL_LENGTH) return false
        if (label.first() == '-' || label.last() == '-') return false
        return label.all { ch -> ch in 'a'..'z' || ch in '0'..'9' || ch == '-' || ch == '_' }
    }

    private fun normalizeIpv6Literal(rawIpv6: String): String? =
        if (isValidIpv6Syntax(rawIpv6)) rawIpv6.lowercase(Locale.ROOT) else null

    private fun isValidIpv6Syntax(raw: String): Boolean {
        if (raw.isEmpty() || ':' !in raw || raw.contains(":::")) return false
        if (!raw.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' || it == ':' || it == '.' }) {
            return false
        }
        val halves = raw.split("::")
        if (halves.size > 2) return false

        return if (halves.size == 1) {
            if (raw.startsWith(':') || raw.endsWith(':')) return false
            val totalHextets = countSideHextets(halves[0], allowTrailingIpv4 = true) ?: return false
            totalHextets == 8
        } else {
            val leftHextets = countSideHextets(halves[0], allowTrailingIpv4 = false) ?: return false
            val rightHextets = countSideHextets(halves[1], allowTrailingIpv4 = true) ?: return false
            leftHextets + rightHextets < 8
        }
    }

    private fun countSideHextets(side: String, allowTrailingIpv4: Boolean): Int? {
        if (side.isEmpty()) return 0
        if (side.startsWith(':') || side.endsWith(':')) return null
        val segments = side.split(':')
        var count = 0
        for ((index, segment) in segments.withIndex()) {
            if (segment.isEmpty()) return null
            if ('.' in segment) {
                if (!allowTrailingIpv4 || index != segments.lastIndex) return null
                if (!DomainUserAgentRuleValidator.isValidIpv4(segment)) return null
                count += 2
            } else {
                if (segment.length > 4 || !segment.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
                    return null
                }
                count += 1
            }
        }
        return count
    }
}
