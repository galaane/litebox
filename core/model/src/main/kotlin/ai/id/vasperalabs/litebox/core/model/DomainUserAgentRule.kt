package ai.id.vasperalabs.litebox.core.model

import java.net.IDN
import java.util.Locale
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Per-domain or wildcard (`*.example.com`) User-Agent override rule stored in `prefs.db`. */
@Serializable
data class DomainUserAgentRule(
    @SerialName("host_pattern")
    val hostPattern: String,
    @SerialName("user_agent")
    val userAgent: String,
    val enabled: Boolean = true,
)

/** Pure-Kotlin normalizer and validator for [DomainUserAgentRule] host patterns and User-Agent strings. */
object DomainUserAgentRuleValidator {
    const val MAX_RULES: Int = 200
    const val MAX_HOST_PATTERN_LENGTH: Int = 253
    const val MAX_USER_AGENT_LENGTH: Int = 1024

    private val CONTROL_CHAR_RUN_REGEX: Regex = Regex("[\\u0000-\\u001F\\u007F-\\u009F]+")
    private const val MAX_DNS_LABEL_LENGTH: Int = 63

    /**
     * Normalizes [raw] (`" *.Reddit.COM. "` -> `"*.reddit.com"`) and validates it as an exact host
     * (`localhost`, valid IPv4, or multi-label DNS host) or a `*.suffix` wildcard with at least
     * two suffix labels.
     */
    fun normalizeAndValidateHostPattern(raw: String): Result<String> {
        if (raw.any { it.isISOControl() }) {
            return Result.failure(IllegalArgumentException("Host pattern must not contain control characters"))
        }
        val trimmed = raw.trim()
        if (trimmed.isEmpty() || trimmed.any { it.isWhitespace() }) {
            return Result.failure(IllegalArgumentException("Host pattern must not be blank or contain whitespace"))
        }
        val withoutTrailingDot = if (trimmed.endsWith('.')) trimmed.dropLast(1) else trimmed
        if (withoutTrailingDot.isEmpty()) {
            return Result.failure(IllegalArgumentException("Invalid host pattern: $raw"))
        }
        val normalized = if (withoutTrailingDot.startsWith("*.")) {
            val rawSuffix = withoutTrailingDot.removePrefix("*.")
            if (rawSuffix.isEmpty() || '*' in rawSuffix) {
                return Result.failure(IllegalArgumentException("Invalid host pattern: $raw"))
            }
            val asciiSuffix = toAsciiLowercase(rawSuffix)
                ?: return Result.failure(IllegalArgumentException("Invalid host pattern: $raw"))
            "*.$asciiSuffix"
        } else {
            if ('*' in withoutTrailingDot) {
                return Result.failure(IllegalArgumentException("Invalid host pattern: $raw"))
            }
            toAsciiLowercase(withoutTrailingDot)
                ?: return Result.failure(IllegalArgumentException("Invalid host pattern: $raw"))
        }
        if (normalized.isEmpty() || normalized.length > MAX_HOST_PATTERN_LENGTH) {
            return Result.failure(
                IllegalArgumentException("Host pattern length must be in 1..$MAX_HOST_PATTERN_LENGTH"),
            )
        }

        val isValid = if (normalized.startsWith("*.")) {
            val suffix = normalized.removePrefix("*.")
            '.' in suffix && hasValidDnsLabels(suffix) && !isAllDigitsLastLabel(suffix)
        } else {
            normalized == "localhost" ||
                isValidIpv4(normalized) ||
                ('.' in normalized && hasValidDnsLabels(normalized) && !isAllDigitsLastLabel(normalized))
        }

        return if (isValid) {
            Result.success(normalized)
        } else {
            Result.failure(IllegalArgumentException("Invalid host pattern: $raw"))
        }
    }

    /** Replaces control-character runs with single spaces, trims [raw], and validates length `1..1024`. */
    fun sanitizeAndValidateUserAgent(raw: String): Result<String> {
        val sanitized = sanitizeHeaderText(raw)
        if (sanitized.isEmpty()) {
            return Result.failure(IllegalArgumentException("User-Agent must not be blank"))
        }
        if (sanitized.length > MAX_USER_AGENT_LENGTH) {
            return Result.failure(
                IllegalArgumentException("User-Agent exceeds $MAX_USER_AGENT_LENGTH characters"),
            )
        }
        return Result.success(sanitized)
    }

    private fun toAsciiLowercase(rawHost: String): String? =
        try {
            IDN.toASCII(rawHost, IDN.ALLOW_UNASSIGNED).lowercase(Locale.ROOT)
        } catch (_: IllegalArgumentException) {
            null
        }

    /** Replaces ISO control-character runs in [raw] with single spaces and trims surrounding whitespace. */
    fun sanitizeHeaderText(raw: String): String =
        raw.replace(CONTROL_CHAR_RUN_REGEX, " ").trim()

    internal fun hasValidDnsLabels(host: String): Boolean {
        val labels = host.split('.')
        return labels.all(::isValidDnsLabel)
    }

    internal fun isValidDnsLabel(label: String): Boolean {
        if (label.isEmpty() || label.length > MAX_DNS_LABEL_LENGTH) return false
        if (label.first() == '-' || label.last() == '-') return false
        return label.all { ch -> ch in 'a'..'z' || ch in '0'..'9' || ch == '-' }
    }

    internal fun isValidIpv4(host: String): Boolean {
        val parts = host.split('.')
        if (parts.size != 4) return false
        return parts.all { part ->
            if (part.isEmpty() || part.length > 3 || !part.all { it in '0'..'9' }) return@all false
            if (part.length > 1 && part.startsWith('0')) return@all false
            part.toInt() in 0..255
        }
    }

    internal fun isAllDigitsLastLabel(host: String): Boolean {
        val lastLabel = host.substringAfterLast('.')
        return lastLabel.isNotEmpty() && lastLabel.all { it in '0'..'9' }
    }
}

/** Summary of an additive import merge of domain rules. */
data class MergeDomainRulesResult(
    val addedCount: Int,
    val updatedCount: Int,
    val droppedDueToLimitCount: Int,
)

internal data class CompiledHostMatch<V>(
    val normalizedPattern: String,
    val value: V,
)

/**
 * Shared pre-compiled `O(1)` exact + `O(label-depth)` wildcard-suffix host matcher used by
 * [CompiledDomainUserAgentIndex] and [CompiledDomainContainmentIndex].
 */
internal class CompiledHostIndex<V> private constructor(
    private val exactRules: Map<String, CompiledHostMatch<V>>,
    private val wildcardRulesBySuffix: Map<String, CompiledHostMatch<V>>,
) {
    /** Matches a pre-normalized lowercase host using exact-first, then longest `*.suffix` precedence. */
    fun match(normalizedHost: String): CompiledHostMatch<V>? {
        exactRules[normalizedHost]?.let { return it }

        // Walk dot boundaries left-to-right so the first hit is the longest matching wildcard suffix.
        wildcardRulesBySuffix[normalizedHost]?.let { return it }
        var dotIndex = normalizedHost.indexOf('.')
        while (dotIndex >= 0 && dotIndex + 1 < normalizedHost.length) {
            val suffix = normalizedHost.substring(dotIndex + 1)
            wildcardRulesBySuffix[suffix]?.let { return it }
            dotIndex = normalizedHost.indexOf('.', dotIndex + 1)
        }
        return null
    }

    companion object {
        inline fun <T, V> compile(
            items: List<T>,
            extractPatternAndValue: (T) -> Pair<String, V>?,
        ): CompiledHostIndex<V> {
            val exact = HashMap<String, CompiledHostMatch<V>>()
            val wildcard = HashMap<String, CompiledHostMatch<V>>()
            for (item in items) {
                val (rawPattern, value) = extractPatternAndValue(item) ?: continue
                val normalized = DomainUserAgentRuleValidator
                    .normalizeAndValidateHostPattern(rawPattern)
                    .getOrNull() ?: continue
                val match = CompiledHostMatch(normalizedPattern = normalized, value = value)
                if (normalized.startsWith("*.")) {
                    val suffix = normalized.removePrefix("*.")
                    wildcard.putIfAbsent(suffix, match)
                } else {
                    exact.putIfAbsent(normalized, match)
                }
            }
            return CompiledHostIndex(exactRules = exact, wildcardRulesBySuffix = wildcard)
        }
    }
}

/** Precedence tier that produced an [EffectiveUserAgent]. */
sealed interface EffectiveUserAgentSource {
    data object BaseProfile : EffectiveUserAgentSource

    data class DomainRule(val rule: DomainUserAgentRule) : EffectiveUserAgentSource

    data object OAuthAutoFallback : EffectiveUserAgentSource
}

/** Resolved runtime User-Agent setting and desktop override flag for a target URL. */
data class EffectiveUserAgent(
    val userAgent: String,
    val desktopMode: Boolean,
    val source: EffectiveUserAgentSource,
)

/**
 * Pre-compiled `O(1)` exact + `O(label-depth)` wildcard-suffix User-Agent rule index enforcing:
 * exact host > longest `*.suffix` wildcard > OAuth auto-fallback > base profile.
 */
class CompiledDomainUserAgentIndex(rules: List<DomainUserAgentRule>) {
    private data class CompiledRule(
        val original: DomainUserAgentRule,
        val sanitizedUserAgent: String,
    )

    private val hostIndex: CompiledHostIndex<CompiledRule> = CompiledHostIndex.compile(rules) { rule ->
        if (!rule.enabled) return@compile null
        val sanitizedUserAgent = DomainUserAgentRuleValidator
            .sanitizeAndValidateUserAgent(rule.userAgent)
            .getOrNull() ?: return@compile null
        rule.hostPattern to CompiledRule(original = rule, sanitizedUserAgent = sanitizedUserAgent)
    }

    /** Resolves the effective User-Agent and desktop-mode flag for [url] against [baseSettings]. */
    fun resolve(
        url: String?,
        baseSettings: CoreWebViewSettings,
        oauthCompatEnabled: Boolean,
        isOAuthUrl: (String) -> Boolean,
    ): EffectiveUserAgent = resolveWithHostOAuth(
        url = url,
        baseSettings = baseSettings,
        oauthCompatEnabled = oauthCompatEnabled,
        isOAuthHost = { _, targetUrl -> isOAuthUrl(targetUrl) },
    )

    /** Resolves effective UA like [resolve], forwarding the already-parsed host to [isOAuthHost] to avoid duplicate URL parsing. */
    fun resolveWithHostOAuth(
        url: String?,
        baseSettings: CoreWebViewSettings,
        oauthCompatEnabled: Boolean,
        isOAuthHost: (normalizedHost: String, fallbackUrl: String) -> Boolean,
    ): EffectiveUserAgent {
        val trimmedUrl = url?.trim()?.takeIf { it.isNotEmpty() }
        val host = UserAgentRuleMatcher.extractNormalizedHttpHost(trimmedUrl)
        if (trimmedUrl == null || host == null) {
            return EffectiveUserAgent(
                userAgent = baseSettings.userAgent,
                desktopMode = baseSettings.desktopMode,
                source = EffectiveUserAgentSource.BaseProfile,
            )
        }

        hostIndex.match(host)?.value?.let { matched ->
            return EffectiveUserAgent(
                userAgent = matched.sanitizedUserAgent,
                desktopMode = false,
                source = EffectiveUserAgentSource.DomainRule(matched.original),
            )
        }

        if (oauthCompatEnabled && isCustomBaseUserAgent(baseSettings.userAgent) && isOAuthHost(host, trimmedUrl)) {
            return EffectiveUserAgent(
                userAgent = CoreWebViewSettings.USER_AGENT_MOBILE,
                desktopMode = false,
                source = EffectiveUserAgentSource.OAuthAutoFallback,
            )
        }

        return EffectiveUserAgent(
            userAgent = baseSettings.userAgent,
            desktopMode = baseSettings.desktopMode,
            source = EffectiveUserAgentSource.BaseProfile,
        )
    }

    private fun isCustomBaseUserAgent(userAgent: String): Boolean {
        val trimmed = userAgent.trim()
        return trimmed.isNotEmpty() &&
            trimmed != CoreWebViewSettings.USER_AGENT_MOBILE &&
            trimmed != CoreWebViewSettings.USER_AGENT_DESKTOP
    }
}

/**
 * Pure-Kotlin rule resolver enforcing:
 * exact host > longest `*.suffix` wildcard > OAuth auto-fallback > base profile.
 */
object UserAgentRuleMatcher {
    /** Extracts a lowercase HTTP(S) host (Punycode for IDN) without IPv6 brackets or a trailing root dot. */
    fun extractNormalizedHttpHost(url: String?): String? =
        HttpUrlHostParser.parseHttpHostAndPort(url)?.normalizedHost

    /** Resolves the effective User-Agent and desktop-mode flag for [url] against [baseSettings] and [rules]. */
    fun resolve(
        url: String?,
        baseSettings: CoreWebViewSettings,
        rules: List<DomainUserAgentRule>,
        oauthCompatEnabled: Boolean,
        isOAuthUrl: (String) -> Boolean,
    ): EffectiveUserAgent =
        CompiledDomainUserAgentIndex(rules).resolve(
            url = url,
            baseSettings = baseSettings,
            oauthCompatEnabled = oauthCompatEnabled,
            isOAuthUrl = isOAuthUrl,
        )
}
