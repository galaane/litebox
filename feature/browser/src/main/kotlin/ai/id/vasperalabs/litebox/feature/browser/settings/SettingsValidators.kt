package ai.id.vasperalabs.litebox.feature.browser.settings

import ai.id.vasperalabs.litebox.core.model.BlockList
import ai.id.vasperalabs.litebox.core.model.DomainUserAgentRuleValidator
import ai.id.vasperalabs.litebox.core.model.Endpoint
import ai.id.vasperalabs.litebox.core.model.EndpointRole
import ai.id.vasperalabs.litebox.core.model.LiteAppValidators
import ai.id.vasperalabs.litebox.core.model.UserAgentPreset
import java.net.URI
import java.net.URISyntaxException

/** Result wrapper returned by pure [SettingsValidators] functions. */
sealed interface ValidationResult<out T> {
    data class Valid<T>(val value: T) : ValidationResult<T>
    data class Invalid(val error: SettingsValidationError) : ValidationResult<Nothing>
}

/** Normalized Lite-App identity inputs verified by [SettingsValidators.validateIdentity]. */
data class ValidatedIdentity(
    val name: String,
    val startUrl: String,
)

/** Normalized endpoint inputs verified by [SettingsValidators.validateEndpoint]. */
data class ValidatedEndpoint(
    val name: String,
    val url: String,
    val selector: String?,
)

/** Normalized blocklist inputs verified by [SettingsValidators.validateBlockList]. */
data class ValidatedBlockList(
    val name: String,
    val sourceUrl: String,
)

/** Normalized User-Agent preset inputs verified by [SettingsValidators.validateUserAgentPreset]. */
data class ValidatedUserAgentPreset(
    val title: String,
    val userAgent: String,
)

/**
 * Pure-Kotlin validators for Lite-App identity, theme hex colors, endpoints, blocklists,
 * User-Agent presets, and tags with zero Android framework or Rust FFI dependencies.
 */
object SettingsValidators {
    const val MAX_NAME_LENGTH: Int = 128
    const val MAX_SELECTOR_LENGTH: Int = 256
    const val MAX_USER_AGENT_LENGTH: Int = 512
    const val MAX_TAG_LENGTH: Int = LiteAppValidators.MAX_TAG_LENGTH

    private val CONTROL_CHAR_RUN_REGEX = Regex("[\\u0000-\\u001F\\u007F-\\u009F]+")

    /**
     * Returns `true` when [rawUrl] is a trimmed, navigable `https://` URL or loopback `http://`
     * URL (`localhost`, `127.0.0.1`, `::1`) without userinfo, whitespace, or control characters.
     */
    fun isAllowedHttpsOrLoopbackUrl(rawUrl: String): Boolean =
        LiteAppValidators.isAllowedHttpsOrLoopbackUrl(rawUrl)

    /** Validates and trims Lite-App display [name] (`1..128` chars) and navigable [startUrl]. */
    fun validateIdentity(name: String, startUrl: String): ValidationResult<ValidatedIdentity> {
        val trimmedName = validateTrimmedName(name)
            ?: return ValidationResult.Invalid(
                if (name.trim().isEmpty()) SettingsValidationError.NAME_BLANK else SettingsValidationError.NAME_TOO_LONG,
            )
        val trimmedUrl = startUrl.trim()
        if (!LiteAppValidators.isNavigableStartUrl(trimmedUrl)) {
            return ValidationResult.Invalid(SettingsValidationError.URL_INVALID)
        }
        return ValidationResult.Valid(ValidatedIdentity(name = trimmedName, startUrl = trimmedUrl))
    }

    /** Validates opaque `#RGB` or `#RRGGBB` [rawHex] and normalizes to uppercase `#RRGGBB`. */
    fun validateThemeHex(rawHex: String): ValidationResult<String> {
        val normalized = LiteAppValidators.normalizeThemeColorHex(rawHex)
        return if (normalized != null) {
            ValidationResult.Valid(normalized)
        } else {
            ValidationResult.Invalid(SettingsValidationError.THEME_HEX_INVALID)
        }
    }

    /** Validates endpoint metadata, role-specific URL rules, `MONITOR` selector length, and `(role, url)` uniqueness. */
    fun validateEndpoint(
        role: EndpointRole,
        name: String,
        rawUrl: String,
        selector: String?,
        existingEndpoints: List<Endpoint>,
        editingId: Long? = null,
    ): ValidationResult<ValidatedEndpoint> {
        val trimmedName = validateTrimmedName(name)
            ?: return ValidationResult.Invalid(
                if (name.trim().isEmpty()) SettingsValidationError.NAME_BLANK else SettingsValidationError.NAME_TOO_LONG,
            )
        val trimmedUrl = rawUrl.trim()
        if (trimmedUrl.isEmpty() || trimmedUrl.any { it.isWhitespace() || it.isISOControl() }) {
            return ValidationResult.Invalid(SettingsValidationError.URL_INVALID)
        }

        val urlValidationError = validateEndpointUrlForRole(role, trimmedUrl)
        if (urlValidationError != null) {
            return ValidationResult.Invalid(urlValidationError)
        }

        val normalizedSelector = if (role == EndpointRole.MONITOR) {
            val candidate = selector?.trim()?.takeIf { it.isNotEmpty() }
            if (candidate != null && candidate.length > MAX_SELECTOR_LENGTH) {
                return ValidationResult.Invalid(SettingsValidationError.SELECTOR_TOO_LONG)
            }
            candidate
        } else {
            null
        }

        val duplicateExists = existingEndpoints.any { endpoint ->
            endpoint.role == role && endpoint.url == trimmedUrl && endpoint.id != editingId
        }
        if (duplicateExists) {
            return ValidationResult.Invalid(SettingsValidationError.ENDPOINT_DUPLICATE)
        }

        return ValidationResult.Valid(
            ValidatedEndpoint(
                name = trimmedName,
                url = trimmedUrl,
                selector = normalizedSelector,
            ),
        )
    }

    /** Validates custom blocklist HTTPS/loopback [rawUrl], duplicate `sourceUrl`, and optional [name] with host fallback. */
    fun validateBlockList(
        name: String,
        rawUrl: String,
        existingLists: List<BlockList>,
    ): ValidationResult<ValidatedBlockList> {
        val trimmedUrl = rawUrl.trim()
        if (!LiteAppValidators.isNavigableStartUrl(trimmedUrl)) {
            return ValidationResult.Invalid(SettingsValidationError.URL_INVALID)
        }
        if (!isAllowedHttpsOrLoopbackUrl(trimmedUrl)) {
            return ValidationResult.Invalid(SettingsValidationError.URL_REQUIRES_HTTPS_OR_LOOPBACK)
        }
        if (existingLists.any { it.sourceUrl == trimmedUrl }) {
            return ValidationResult.Invalid(SettingsValidationError.BLOCKLIST_DUPLICATE)
        }

        val trimmedName = name.trim()
        if (trimmedName.length > MAX_NAME_LENGTH) {
            return ValidationResult.Invalid(SettingsValidationError.NAME_TOO_LONG)
        }
        val resolvedName = trimmedName.ifEmpty { deriveHostFallback(trimmedUrl) }

        return ValidationResult.Valid(ValidatedBlockList(name = resolvedName, sourceUrl = trimmedUrl))
    }

    /** Sanitizes control-character runs, validates title/UA bounds, and rejects duplicate User-Agent strings. */
    fun validateUserAgentPreset(
        title: String,
        userAgent: String,
        existingPresets: List<UserAgentPreset>,
        editingId: Long? = null,
    ): ValidationResult<ValidatedUserAgentPreset> {
        val sanitizedTitle = sanitizeHeaderText(title)
        if (sanitizedTitle.isEmpty()) {
            return ValidationResult.Invalid(SettingsValidationError.USER_AGENT_TITLE_BLANK)
        }
        if (sanitizedTitle.length > MAX_NAME_LENGTH) {
            return ValidationResult.Invalid(SettingsValidationError.USER_AGENT_TITLE_TOO_LONG)
        }

        val sanitizedUserAgent = DomainUserAgentRuleValidator
            .sanitizeAndValidateUserAgent(userAgent)
            .getOrElse {
                val normalizedLen = sanitizeHeaderText(userAgent).length
                return ValidationResult.Invalid(
                    if (normalizedLen > MAX_USER_AGENT_LENGTH) {
                        SettingsValidationError.USER_AGENT_TOO_LONG
                    } else {
                        SettingsValidationError.USER_AGENT_BLANK
                    },
                )
            }
        if (sanitizedUserAgent.length > MAX_USER_AGENT_LENGTH) {
            return ValidationResult.Invalid(SettingsValidationError.USER_AGENT_TOO_LONG)
        }

        if (existingPresets.any { it.userAgent == sanitizedUserAgent && it.id != editingId }) {
            return ValidationResult.Invalid(SettingsValidationError.USER_AGENT_DUPLICATE)
        }

        return ValidationResult.Valid(
            ValidatedUserAgentPreset(
                title = sanitizedTitle,
                userAgent = sanitizedUserAgent,
            ),
        )
    }

    /** Validates and trims a Lite-App tag name (`1..64` chars, no ISO control characters). */
    fun validateTagName(rawName: String): ValidationResult<String> =
        when (val result = LiteAppValidators.validateTagName(rawName, maxLength = MAX_TAG_LENGTH)) {
            is LiteAppValidators.TagValidationResult.Valid -> ValidationResult.Valid(result.normalized)
            is LiteAppValidators.TagValidationResult.Invalid -> ValidationResult.Invalid(
                when (result.reason) {
                    LiteAppValidators.TagValidationFailure.BLANK -> SettingsValidationError.TAG_BLANK
                    LiteAppValidators.TagValidationFailure.TOO_LONG -> SettingsValidationError.TAG_TOO_LONG
                    LiteAppValidators.TagValidationFailure.CONTROL_CHARS -> SettingsValidationError.TAG_CONTROL_CHARS
                },
            )
        }

    private fun validateTrimmedName(rawName: String): String? {
        val trimmed = rawName.trim()
        return trimmed.takeIf { it.isNotEmpty() && it.length <= MAX_NAME_LENGTH }
    }

    private fun validateEndpointUrlForRole(
        role: EndpointRole,
        trimmedUrl: String,
    ): SettingsValidationError? = when (role) {
        EndpointRole.SEARCH,
        EndpointRole.SHARE,
        -> {
            val sampleExpanded = expandTemplateForValidation(trimmedUrl)
            if (LiteAppValidators.isNavigableStartUrl(sampleExpanded)) {
                null
            } else {
                SettingsValidationError.URL_INVALID
            }
        }

        EndpointRole.BOOKMARK -> {
            if (LiteAppValidators.isNavigableStartUrl(trimmedUrl)) {
                null
            } else {
                SettingsValidationError.URL_INVALID
            }
        }

        EndpointRole.FEED,
        EndpointRole.MONITOR,
        -> when {
            !LiteAppValidators.isNavigableStartUrl(trimmedUrl) -> SettingsValidationError.URL_INVALID
            !isAllowedHttpsOrLoopbackUrl(trimmedUrl) -> SettingsValidationError.URL_REQUIRES_HTTPS_OR_LOOPBACK
            else -> null
        }
    }

    private fun expandTemplateForValidation(templateUrl: String): String {
        val out = StringBuilder(templateUrl.length + 16)
        var i = 0
        while (i < templateUrl.length) {
            if (templateUrl[i] == '%' && i + 1 < templateUrl.length) {
                val next = templateUrl[i + 1]
                if (next == 's' || next == 'u' || next == 't') {
                    out.append("sample")
                    i += 2
                    continue
                }
            }
            out.append(templateUrl[i])
            i++
        }
        return out.toString()
    }

    private fun deriveHostFallback(url: String): String {
        val host = try {
            URI(url).host?.removePrefix("[")?.removeSuffix("]")
        } catch (_: URISyntaxException) {
            null
        }
        return host?.takeIf { it.isNotBlank() } ?: url
    }

    private fun sanitizeHeaderText(raw: String): String =
        raw.replace(CONTROL_CHAR_RUN_REGEX, " ").trim()
}
