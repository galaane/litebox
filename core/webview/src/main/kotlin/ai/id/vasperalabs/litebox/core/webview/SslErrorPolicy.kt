package ai.id.vasperalabs.litebox.core.webview

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.security.MessageDigest
import java.security.cert.X509Certificate
import java.util.Locale
import javax.security.auth.x500.X500Principal

/** Extracts SPKI SHA-256 fingerprints, builds [SslCertificateInfo], and enforces bounded TLS override policies. */
object SslErrorPolicy {
    /** Minimum allowed override TTL in seconds (`1` second). */
    const val MIN_TTL_SECONDS: Long = 1L

    /** Default temporary override TTL in seconds (`3` hours). */
    const val DEFAULT_TTL_SECONDS: Long = 10_800L

    /** Maximum allowed override TTL in seconds (`7` days). */
    const val MAX_TTL_SECONDS: Long = 604_800L

    private val SPKI_HEX_REGEX: Regex = Regex("^[0-9a-f]{64}$")
    private val HEX_CHARS: CharArray = "0123456789abcdef".toCharArray()

    /** Computes the 64-character lowercase SHA-256 hex digest of [certificate]'s SubjectPublicKeyInfo, or `null`. */
    fun extractSpkiSha256Hex(certificate: X509Certificate?): String? {
        val encoded = runCatching { certificate?.publicKey?.encoded }.getOrNull() ?: return null
        if (encoded.isEmpty()) return null
        val digest = MessageDigest.getInstance("SHA-256").digest(encoded)
        return toLowerHex(digest)
    }

    /** Extracts normalized host, SPKI digest, CN fields, and validity window from an SSL challenge. */
    fun buildCertificateInfo(
        primaryError: Int,
        url: String?,
        certificate: X509Certificate?,
    ): SslCertificateInfo {
        val failingUrl = url.orEmpty()
        val host = url?.trim()?.toHttpUrlOrNull()?.host.orEmpty()
        return SslCertificateInfo(
            primaryError = primaryError,
            failingUrl = failingUrl,
            host = host,
            spkiSha256Hex = extractSpkiSha256Hex(certificate),
            issuedToCn = extractCommonName(certificate?.subjectX500Principal),
            issuedByCn = extractCommonName(certificate?.issuerX500Principal),
            validNotBeforeMs = certificate?.notBefore?.time,
            validNotAfterMs = certificate?.notAfter?.time,
        )
    }

    /** Evaluates whether [overrideRepo] holds an unexpired override for [info]'s exact `(host, spkiSha256Hex)` at [nowMs]. */
    suspend fun evaluateStoredOverride(
        info: SslCertificateInfo,
        overrideRepo: SslOverrideRepository,
        nowMs: Long,
    ): Boolean {
        val host = info.host.trim().lowercase(Locale.US)
        val spki = info.spkiSha256Hex?.trim()?.lowercase(Locale.US)
        if (host.isEmpty() || spki == null || !isValidSpkiSha256Hex(spki)) {
            return false
        }
        return overrideRepo.isAllowed(host, spki, nowMs)
    }

    /** Returns [ttlSeconds] if within [MIN_TTL_SECONDS]..[MAX_TTL_SECONDS], or `null` to reject permanent/zero values. */
    fun validateTtlSeconds(ttlSeconds: Long): Long? =
        if (ttlSeconds in MIN_TTL_SECONDS..MAX_TTL_SECONDS) ttlSeconds else null

    /** Returns `true` when [value] normalizes to 64 lowercase hexadecimal characters. */
    fun isValidSpkiSha256Hex(value: String?): Boolean =
        value != null && SPKI_HEX_REGEX.matches(value.trim().lowercase(Locale.US))

    private fun extractCommonName(principal: X500Principal?): String? {
        val rfc2253 = principal?.getName(X500Principal.RFC2253) ?: return null
        val rdns = splitUnescaped(rfc2253, ',')
        for (rdn in rdns) {
            val parts = splitUnescaped(rdn, '+')
            for (part in parts) {
                val eqIndex = part.indexOf('=')
                if (eqIndex <= 0) continue
                val attrName = part.substring(0, eqIndex).trim()
                if (attrName.equals("CN", ignoreCase = true)) {
                    val rawValue = part.substring(eqIndex + 1).trim()
                    return unescapeRfc2253Value(rawValue).takeIf { it.isNotEmpty() }
                }
            }
        }
        return null
    }

    private fun splitUnescaped(input: String, delimiter: Char): List<String> {
        val result = mutableListOf<String>()
        val current = StringBuilder()
        var escaped = false
        var inQuotes = false
        for (ch in input) {
            if (escaped) {
                current.append(ch)
                escaped = false
            } else if (ch == '\\') {
                current.append(ch)
                escaped = true
            } else if (ch == '"') {
                inQuotes = !inQuotes
                current.append(ch)
            } else if (ch == delimiter && !inQuotes) {
                result.add(current.toString())
                current.setLength(0)
            } else {
                current.append(ch)
            }
        }
        result.add(current.toString())
        return result
    }

    private fun unescapeRfc2253Value(raw: String): String {
        val unwrapped = if (raw.length >= 2 && raw.startsWith('"') && raw.endsWith('"')) {
            raw.substring(1, raw.length - 1)
        } else {
            raw
        }
        val sb = StringBuilder(unwrapped.length)
        var i = 0
        while (i < unwrapped.length) {
            val ch = unwrapped[i]
            if (ch == '\\' && i + 1 < unwrapped.length) {
                sb.append(unwrapped[i + 1])
                i += 2
            } else {
                sb.append(ch)
                i++
            }
        }
        return sb.toString()
    }

    private fun toLowerHex(bytes: ByteArray): String {
        val chars = CharArray(bytes.size * 2)
        for (i in bytes.indices) {
            val value = bytes[i].toInt() and 0xFF
            chars[i * 2] = HEX_CHARS[value ushr 4]
            chars[i * 2 + 1] = HEX_CHARS[value and 0x0F]
        }
        return String(chars)
    }
}
