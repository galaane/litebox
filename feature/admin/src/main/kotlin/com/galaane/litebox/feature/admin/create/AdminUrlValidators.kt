package com.galaane.litebox.feature.admin.create

import com.galaane.litebox.core.model.LiteAppValidators
import com.galaane.litebox.core.model.SandboxProfileValidator
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.Locale

/** Pure-Kotlin URL, color, tag, and sandbox label validators for `:feature:admin`. */
object AdminUrlValidators {
    const val MAX_TAG_LENGTH: Int = 40
    const val MAX_FOLDER_LENGTH: Int = LiteAppValidators.MAX_FOLDER_LENGTH
    const val MAX_SANDBOX_LABEL_LENGTH: Int = SandboxProfileValidator.MAX_SANDBOX_LABEL_LENGTH

    private val SCHEME_WITH_SLASHES_REGEX = Regex("^[A-Za-z][A-Za-z0-9+.-]*://")
    private val NON_HTTP_SCHEMES = listOf(
        "javascript:",
        "file:",
        "content:",
        "data:",
        "mailto:",
        "tel:",
        "intent:",
        "about:",
        "blob:",
        "sms:",
        "geo:",
        "market:",
        "view-source:",
    )

    /** Normalizes [raw] into a navigable `http://` or `https://` URL without control chars or userinfo, auto-prepending `https://` for bare hosts. */
    fun normalizeStartUrl(raw: String): Result<String> =
        parseNormalizedHttpUrl(raw).map { it.toString() }

    /** Returns `true` when [url] is a trimmed, navigable `https://` URL or loopback `http://` URL (`localhost`, `127.0.0.1`, `::1`) without userinfo or control chars. */
    fun isAllowedHttpsOrLoopbackUrl(url: String): Boolean =
        LiteAppValidators.isAllowedHttpsOrLoopbackUrl(url)

    /** Validates opaque `#RGB` or `#RRGGBB` [raw] color strings and normalizes to uppercase `#RRGGBB`, or returns `null`. */
    fun normalizeThemeColorHex(raw: String?): String? =
        LiteAppValidators.normalizeThemeColorHex(raw)

    /**
     * Validates and normalizes an `http://` or `https://` URL template, preserving only `%<char>`
     * tokens whose character is in [allowedPlaceholders] and rejecting placeholders in hostnames,
     * userinfo, control characters, and non-HTTP(S) schemes.
     */
    fun normalizeUrlTemplate(
        raw: String,
        allowedPlaceholders: Set<Char>,
    ): Result<String> {
        if (raw.any { it.isISOControl() }) {
            return Result.failure(IllegalArgumentException("URL template contains control characters"))
        }
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) {
            return Result.failure(IllegalArgumentException("URL template cannot be blank or contain whitespace"))
        }

        val tokensByChar = if (allowedPlaceholders.isEmpty()) {
            emptyMap()
        } else {
            val prefix = uniquePlaceholderToken(trimmed)
            allowedPlaceholders.sorted().withIndex().associate { (index, ch) ->
                ch to "${prefix}${index}z"
            }
        }

        val expanded = if (tokensByChar.isEmpty()) {
            trimmed
        } else {
            buildString(trimmed.length + 16) {
                var i = 0
                while (i < trimmed.length) {
                    if (trimmed[i] == '%' && i + 1 < trimmed.length) {
                        val token = tokensByChar[trimmed[i + 1]]
                        if (token != null) {
                            append(token)
                            i += 2
                            continue
                        }
                    }
                    append(trimmed[i])
                    i++
                }
            }
        }

        val parsed = parseNormalizedHttpUrl(expanded).getOrElse { return Result.failure(it) }
        if (tokensByChar.values.any { parsed.host.contains(it) }) {
            return Result.failure(IllegalArgumentException("URL template placeholder cannot appear in hostname"))
        }

        var normalized = parsed.toString()
        for ((ch, token) in tokensByChar) {
            normalized = normalized.replace(token, "%$ch")
        }
        return Result.success(normalized)
    }

    /** Validates and normalizes [raw] as an `https://` or loopback `http://` search URL template, preserving `%s`. */
    fun normalizeSearchQueryUrl(raw: String): Result<String> {
        val normalized = normalizeUrlTemplate(raw, setOf('s')).getOrElse { return Result.failure(it) }
        val probe = normalized.replace("%s", uniquePlaceholderToken(normalized))
        if (!isAllowedHttpsOrLoopbackUrl(probe)) {
            return Result.failure(IllegalArgumentException("Search URL must use https:// or loopback http://"))
        }
        return Result.success(normalized)
    }

    /** Trims and validates a Lite-App tag name (`1..MAX_TAG_LENGTH` chars, no ISO control chars). */
    fun normalizeTagName(raw: String): Result<String> =
        when (val result = LiteAppValidators.validateTagName(raw, maxLength = MAX_TAG_LENGTH)) {
            is LiteAppValidators.TagValidationResult.Valid -> Result.success(result.normalized)
            is LiteAppValidators.TagValidationResult.Invalid -> when (result.reason) {
                LiteAppValidators.TagValidationFailure.BLANK ->
                    Result.failure(IllegalArgumentException("Tag name cannot be blank"))
                LiteAppValidators.TagValidationFailure.TOO_LONG ->
                    Result.failure(IllegalArgumentException("Tag name exceeds $MAX_TAG_LENGTH characters"))
                LiteAppValidators.TagValidationFailure.CONTROL_CHARS ->
                    Result.failure(IllegalArgumentException("Tag name contains control characters"))
            }
        }

    /** Trims and validates a Home folder name (`1..MAX_FOLDER_LENGTH` chars, no ISO control chars). */
    fun normalizeFolderName(raw: String): Result<String> =
        when (val result = LiteAppValidators.validateFolderName(raw, maxLength = MAX_FOLDER_LENGTH)) {
            is LiteAppValidators.FolderValidationResult.Valid -> Result.success(result.normalized)
            is LiteAppValidators.FolderValidationResult.Invalid -> when (result.reason) {
                LiteAppValidators.FolderValidationFailure.BLANK ->
                    Result.failure(IllegalArgumentException("Folder name cannot be blank"))
                LiteAppValidators.FolderValidationFailure.TOO_LONG ->
                    Result.failure(IllegalArgumentException("Folder name exceeds $MAX_FOLDER_LENGTH characters"))
                LiteAppValidators.FolderValidationFailure.CONTROL_CHARS ->
                    Result.failure(IllegalArgumentException("Folder name contains control characters"))
            }
        }

    /** Trims and validates a custom sandbox label (`null` when blank, max [MAX_SANDBOX_LABEL_LENGTH] chars, no ISO control chars). */
    fun normalizeSandboxLabel(raw: String): Result<String?> {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return Result.success(null)
        if (trimmed.any { it.isISOControl() }) {
            return Result.failure(IllegalArgumentException("Sandbox label contains control characters"))
        }
        if (trimmed.length > MAX_SANDBOX_LABEL_LENGTH) {
            return Result.failure(IllegalArgumentException("Sandbox label exceeds $MAX_SANDBOX_LABEL_LENGTH characters"))
        }
        return Result.success(trimmed)
    }

    /** Normalizes [raw] for duplicate URL checks: lowercases scheme/host, drops default `:443`/`:80`, and strips trailing `/` on empty path. */
    fun canonicalCompareUrl(raw: String): String {
        val parsed = parseNormalizedHttpUrl(raw).getOrNull() ?: return raw.trim().lowercase(Locale.ROOT)
        val canonical = parsed.toString()
        return if (
            parsed.encodedPath == "/" &&
            parsed.encodedQuery == null &&
            parsed.fragment == null &&
            canonical.endsWith('/')
        ) {
            canonical.dropLast(1)
        } else {
            canonical
        }
    }

    private fun parseNormalizedHttpUrl(raw: String): Result<HttpUrl> {
        if (raw.any { it.isISOControl() }) {
            return Result.failure(IllegalArgumentException("URL contains control characters"))
        }
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) {
            return Result.failure(IllegalArgumentException("URL cannot be blank or contain whitespace"))
        }

        val lower = trimmed.lowercase(Locale.ROOT)
        if (NON_HTTP_SCHEMES.any { lower.startsWith(it) }) {
            return Result.failure(IllegalArgumentException("Unsupported URL scheme"))
        }
        if ((lower.startsWith("http:") && !lower.startsWith("http://")) ||
            (lower.startsWith("https:") && !lower.startsWith("https://"))
        ) {
            return Result.failure(IllegalArgumentException("Invalid HTTP(S) URL format"))
        }

        val candidate = if (SCHEME_WITH_SLASHES_REGEX.containsMatchIn(lower)) {
            trimmed
        } else {
            "https://$trimmed"
        }

        val parsed = candidate.toHttpUrlOrNull()
            ?: return Result.failure(IllegalArgumentException("Invalid URL"))
        if (parsed.scheme != "http" && parsed.scheme != "https") {
            return Result.failure(IllegalArgumentException("Only http and https URLs are supported"))
        }
        if (parsed.host.isBlank()) {
            return Result.failure(IllegalArgumentException("URL must contain a valid host"))
        }
        if (hasAuthorityUserinfo(candidate, parsed)) {
            return Result.failure(IllegalArgumentException("URL must not contain userinfo"))
        }
        return Result.success(parsed)
    }

    private fun hasAuthorityUserinfo(urlWithScheme: String, parsed: HttpUrl): Boolean {
        if (parsed.username.isNotEmpty() || parsed.password.isNotEmpty()) return true
        val authority = urlWithScheme
            .substringAfter("://", missingDelimiterValue = "")
            .substringBefore('/')
            .substringBefore('?')
            .substringBefore('#')
        return '@' in authority
    }

    private fun uniquePlaceholderToken(source: String): String {
        val lowerSource = source.lowercase(Locale.ROOT)
        var token = "liteboxquerytoken"
        while (token in lowerSource) {
            token += "x"
        }
        return token
    }
}
