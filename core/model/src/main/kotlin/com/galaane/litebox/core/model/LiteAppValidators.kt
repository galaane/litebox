package com.galaane.litebox.core.model

import java.net.URI
import java.net.URISyntaxException
import java.util.Locale

/** Pure-Kotlin validation guards for Lite-App storage keys, URLs, colors, and tags. */
object LiteAppValidators {
    private const val MAX_STORAGE_KEY_LENGTH: Int = 128
    const val MAX_TAG_LENGTH: Int = 64
    const val MAX_FOLDER_LENGTH: Int = 40

    private val THEME_HEX_REGEX = Regex("^#([0-9a-fA-F]{3}|[0-9a-fA-F]{6})$")
    private val LOOPBACK_HOSTS = setOf("localhost", "127.0.0.1", "::1", "0:0:0:0:0:0:0:1")

    enum class TagValidationFailure {
        BLANK,
        TOO_LONG,
        CONTROL_CHARS,
    }

    sealed interface TagValidationResult {
        data class Valid(val normalized: String) : TagValidationResult
        data class Invalid(val reason: TagValidationFailure) : TagValidationResult
    }

    enum class FolderValidationFailure {
        BLANK,
        TOO_LONG,
        CONTROL_CHARS,
    }

    sealed interface FolderValidationResult {
        data class Valid(val normalized: String) : FolderValidationResult
        data class Invalid(val reason: FolderValidationFailure) : FolderValidationResult
    }

    /** Validates that [key] is a safe, non-reserved storage identifier (`<= 128` chars, no traversal). */
    fun isValidStorageKey(key: String): Boolean {
        if (key.isBlank() || key.length > MAX_STORAGE_KEY_LENGTH) return false
        if (key.equals(DEFAULT_LITE_APP_KEY, ignoreCase = true)) return false
        if (key.startsWith('.')) return false
        if ('/' in key || '\\' in key || ".." in key || '\u0000' in key) return false
        if (key.any { it.isISOControl() }) return false
        return true
    }

    /** Validates that [url] is a trimmed `http://` or `https://` URL with a non-blank host and no userinfo. */
    fun isNavigableStartUrl(url: String): Boolean = parseNavigableHttpUri(url) != null

    /**
     * Returns `true` when [url] is a trimmed, navigable `https://` URL or loopback `http://`
     * URL (`localhost`, `127.0.0.1`, `::1`, `0:0:0:0:0:0:0:1`) without userinfo, whitespace, or
     * ISO control characters.
     */
    fun isAllowedHttpsOrLoopbackUrl(url: String): Boolean {
        val uri = parseNavigableHttpUri(url) ?: return false
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return false
        if (scheme == "https") return true
        if (scheme != "http") return false
        val host = uri.host?.lowercase(Locale.ROOT)?.removePrefix("[")?.removeSuffix("]") ?: return false
        return host in LOOPBACK_HOSTS
    }

    /** Validates opaque `#RGB` or `#RRGGBB` [raw] color strings and normalizes to uppercase `#RRGGBB`, or returns `null`. */
    fun normalizeThemeColorHex(raw: String?): String? {
        val trimmed = raw?.trim() ?: return null
        if (!THEME_HEX_REGEX.matches(trimmed)) return null
        val digits = trimmed.substring(1)
        val expanded = if (digits.length == 3) {
            buildString(6) {
                for (ch in digits) {
                    append(ch)
                    append(ch)
                }
            }
        } else {
            digits
        }
        return "#${expanded.uppercase(Locale.ROOT)}"
    }

    /** Trims and validates a Lite-App tag name (`1..maxLength` chars, no ISO control characters). */
    fun validateTagName(
        raw: String,
        maxLength: Int = MAX_TAG_LENGTH,
    ): TagValidationResult {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            return TagValidationResult.Invalid(TagValidationFailure.BLANK)
        }
        if (trimmed.length > maxLength) {
            return TagValidationResult.Invalid(TagValidationFailure.TOO_LONG)
        }
        if (trimmed.any { it.isISOControl() }) {
            return TagValidationResult.Invalid(TagValidationFailure.CONTROL_CHARS)
        }
        return TagValidationResult.Valid(trimmed)
    }

    /** Trims and validates a Home folder name (`1..maxLength` chars, no ISO control characters). */
    fun validateFolderName(
        raw: String,
        maxLength: Int = MAX_FOLDER_LENGTH,
    ): FolderValidationResult {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) {
            return FolderValidationResult.Invalid(FolderValidationFailure.BLANK)
        }
        if (trimmed.length > maxLength) {
            return FolderValidationResult.Invalid(FolderValidationFailure.TOO_LONG)
        }
        if (trimmed.any { it.isISOControl() }) {
            return FolderValidationResult.Invalid(FolderValidationFailure.CONTROL_CHARS)
        }
        return FolderValidationResult.Valid(trimmed)
    }

    private fun parseNavigableHttpUri(url: String): URI? {
        if (url.isEmpty() || url != url.trim()) return null
        if (url.any { it.isWhitespace() || it.isISOControl() }) return null

        val uri = try {
            URI(url)
        } catch (_: URISyntaxException) {
            return null
        }

        if (uri.isOpaque) return null
        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return null
        if (scheme != "http" && scheme != "https") return null
        if (uri.rawUserInfo != null) return null

        val host = uri.host ?: return null
        return if (host.isNotBlank()) uri else null
    }
}
