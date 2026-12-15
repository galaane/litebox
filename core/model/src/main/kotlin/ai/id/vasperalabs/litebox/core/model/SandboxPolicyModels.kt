package ai.id.vasperalabs.litebox.core.model

import java.text.Normalizer
import java.util.Locale
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** WebView Multi-Profile custom container definition stored in `litebox.db`. */
@Serializable
data class CustomSandboxProfile(
    @SerialName("profile_id")
    val profileId: String,
    @SerialName("display_name")
    val displayName: String,
    @SerialName("color_hex")
    val colorHex: String,
    val enabled: Boolean = true,
    @SerialName("created_at_ms")
    val createdAtMs: Long = 0L,
    @SerialName("updated_at_ms")
    val updatedAtMs: Long = 0L,
)

/** Pure-Kotlin slug allocator, display-name sanitizer, and `#RRGGBB` normalizer for custom containers. */
object SandboxProfileValidator {
    const val MAX_DISPLAY_NAME_LENGTH: Int = 40
    const val MAX_SANDBOX_LABEL_LENGTH: Int = 32
    private const val MAX_SLUG_LENGTH: Int = 32
    private const val FALLBACK_SLUG: String = "container"
    private val COMBINING_MARKS_REGEX: Regex = Regex("\\p{InCombiningDiacriticalMarks}+")
    private val NON_SLUG_RUN_REGEX: Regex = Regex("[^a-z0-9_-]+")

    /** Allocates a unique `profile.<slug>` ID from [displayName] avoiding collisions in [existingIds]. */
    fun allocateProfileId(displayName: String, existingIds: Collection<String>): String {
        val ascii = Normalizer.normalize(displayName, Normalizer.Form.NFKD)
            .replace(COMBINING_MARKS_REGEX, "")
            .lowercase(Locale.ROOT)
        var baseSlug = ascii
            .replace(NON_SLUG_RUN_REGEX, "-")
            .trim('-', '_')

        if (baseSlug.isEmpty()) {
            baseSlug = FALLBACK_SLUG
        } else if (baseSlug.length == 1) {
            baseSlug = "$baseSlug-1"
        }
        if (baseSlug.length > MAX_SLUG_LENGTH) {
            baseSlug = baseSlug.take(MAX_SLUG_LENGTH).trimEnd('-', '_').ifEmpty { FALLBACK_SLUG }
            if (baseSlug.length == 1) baseSlug = "$baseSlug-1"
        }

        val initialCandidate = "${SandboxId.CUSTOM_PROFILE_PREFIX}$baseSlug"
        if (initialCandidate !in existingIds && SandboxId.isValidCustomProfileId(initialCandidate)) {
            return initialCandidate
        }

        var counter = 2
        while (true) {
            val suffix = "-$counter"
            val prefixBudget = MAX_SLUG_LENGTH - suffix.length
            val truncatedSlug = baseSlug.take(prefixBudget).trimEnd('-', '_').ifEmpty { "c" }
            val candidate = "${SandboxId.CUSTOM_PROFILE_PREFIX}$truncatedSlug$suffix"
            if (candidate !in existingIds && SandboxId.isValidCustomProfileId(candidate)) {
                return candidate
            }
            counter++
        }
    }

    /** Sanitizes control-character runs, trims [raw], and validates length `1..40`. */
    fun validateDisplayName(raw: String): Result<String> {
        val sanitized = DomainUserAgentRuleValidator.sanitizeHeaderText(raw)
        if (sanitized.isEmpty()) {
            return Result.failure(IllegalArgumentException("Display name must not be blank"))
        }
        if (sanitized.length > MAX_DISPLAY_NAME_LENGTH) {
            return Result.failure(
                IllegalArgumentException("Display name exceeds $MAX_DISPLAY_NAME_LENGTH characters"),
            )
        }
        return Result.success(sanitized)
    }

    /** Sanitizes control-character runs, trims, and truncates [raw] to [MAX_SANDBOX_LABEL_LENGTH], returning `null` if blank. */
    fun sanitizeSandboxLabel(raw: String?): String? =
        raw?.let {
            DomainUserAgentRuleValidator.sanitizeHeaderText(it)
                .take(MAX_SANDBOX_LABEL_LENGTH)
                .trim()
                .ifEmpty { null }
        }

    /** Normalizes `#RGB` or `#RRGGBB` to uppercase `#RRGGBB`. */
    fun normalizeHexColor(raw: String?): Result<String> {
        val normalized = LiteAppValidators.normalizeThemeColorHex(raw)
        if (normalized != null) return Result.success(normalized)
        val trimmed = raw?.trim() ?: return Result.failure(IllegalArgumentException("Color hex is null"))
        if (!trimmed.startsWith('#')) {
            return Result.failure(IllegalArgumentException("Color hex must start with '#'"))
        }
        val hex = trimmed.substring(1)
        return if (!hex.all { it in '0'..'9' || it in 'a'..'f' || it in 'A'..'F' }) {
            Result.failure(IllegalArgumentException("Color hex contains non-hex characters: $raw"))
        } else {
            Result.failure(IllegalArgumentException("Color hex must be #RGB or #RRGGBB: $raw"))
        }
    }
}

/** Supported per-sandbox proxy transport protocols. */
@Serializable
enum class ProxyScheme {
    HTTP,
    HTTPS,
    SOCKS5,
}

/** Per-sandbox fail-closed proxy configuration applied in `:sandbox.<color>` and `:incognito`. */
@Serializable
data class SandboxProxyConfig(
    val scheme: ProxyScheme,
    val host: String,
    val port: Int,
    @SerialName("bypass_rules")
    val bypassRules: List<String> = emptyList(),
    @SerialName("reverse_bypass")
    val reverseBypass: Boolean = false,
) {
    /** Formats this proxy endpoint as `scheme://host:port` (bracketing IPv6 literals). */
    fun toProxyRuleUrl(): String {
        val normalizedHost = SandboxPolicyValidator.normalizeProxyHost(host)
        val formattedHost = if (':' in normalizedHost && !normalizedHost.startsWith('[')) {
            "[$normalizedHost]"
        } else {
            normalizedHost
        }
        val schemePrefix = when (scheme) {
            ProxyScheme.HTTP -> "http"
            ProxyScheme.HTTPS -> "https"
            ProxyScheme.SOCKS5 -> "socks5"
        }
        return "$schemePrefix://$formattedHost:$port"
    }
}

/** Cross-container outbound link containment behavior for a sandbox. */
@Serializable
enum class OutboundContainmentMode {
    ALLOW_ALL,
    ROUTE_TO_INCOGNITO,
    ROUTE_EXTERNAL_BROWSER,
    BLOCK,
}

/** In-memory re-authentication grace timeout options for locked containers. */
@Serializable
enum class SandboxAuthTimeout(val seconds: Int) {
    IMMEDIATE(0),
    ONE_MINUTE(60),
    FIVE_MINUTES(300),
    FIFTEEN_MINUTES(900),
    SESSION(-1);

    companion object {
        /** Maps persisted [seconds] to [SandboxAuthTimeout], defaulting to [FIVE_MINUTES]. */
        fun fromSeconds(seconds: Int): SandboxAuthTimeout =
            entries.firstOrNull { it.seconds == seconds } ?: FIVE_MINUTES
    }
}

/** Unified security, proxy, ephemeral, and outbound containment policy for a [SandboxId]. */
@Serializable
data class SandboxPolicy(
    @SerialName("sandbox_id")
    val sandboxId: SandboxId,
    val proxy: SandboxProxyConfig? = null,
    val ephemeral: Boolean = false,
    @SerialName("flag_secure")
    val flagSecure: Boolean = false,
    @SerialName("require_auth")
    val requireAuth: Boolean = false,
    @SerialName("auth_timeout")
    val authTimeout: SandboxAuthTimeout = SandboxAuthTimeout.FIVE_MINUTES,
    @SerialName("outbound_mode")
    val outboundMode: OutboundContainmentMode = OutboundContainmentMode.ALLOW_ALL,
    @SerialName("updated_at_ms")
    val updatedAtMs: Long = 0L,
) {
    companion object {
        /** Returns `true` only for built-in colored sandboxes and Incognito (`:sandbox.<color>` / `:incognito`). */
        fun supportsPerSandboxProxy(sandboxId: SandboxId): Boolean =
            SandboxPolicyValidator.supportsPerSandboxProxy(sandboxId)
    }
}

/** Pure-Kotlin validator and normalizer for [SandboxPolicy], [SandboxProxyConfig], and [SandboxDomainRule]. */
object SandboxPolicyValidator {
    const val MAX_PROXY_PORT: Int = 65_535
    const val MAX_PROXY_BYPASS_RULES: Int = 32
    const val MAX_BYPASS_RULE_LENGTH: Int = 253

    private val FORBIDDEN_HOST_CHARS = charArrayOf('@', '/', '\\', '?', '#')

    /** Returns `true` only for built-in colored sandboxes and `:incognito`. */
    fun supportsPerSandboxProxy(sandboxId: SandboxId): Boolean =
        sandboxId is SandboxId.BuiltIn && sandboxId.sandbox != Sandbox.DEFAULT

    /** Enforces container capability and ephemeral invariants on [policy], stripping invalid proxies. */
    fun normalizePolicy(policy: SandboxPolicy): SandboxPolicy {
        val effectiveEphemeral = if (policy.sandboxId == SandboxId.BuiltIn(Sandbox.INCOGNITO)) {
            true
        } else {
            policy.ephemeral
        }
        val effectiveProxy = if (!supportsPerSandboxProxy(policy.sandboxId) || policy.proxy == null) {
            null
        } else {
            validateProxy(policy.proxy).getOrNull()
        }
        return policy.copy(
            proxy = effectiveProxy,
            ephemeral = effectiveEphemeral,
        )
    }

    /** Validates proxy host, port `1..65535`, and `0..32` credential-free bypass rules. */
    fun validateProxy(config: SandboxProxyConfig): Result<SandboxProxyConfig> {
        val validatedHost = validateProxyHost(config.host).getOrElse { return Result.failure(it) }
        if (config.port !in 1..MAX_PROXY_PORT) {
            return Result.failure(IllegalArgumentException("Proxy port must be in 1..$MAX_PROXY_PORT"))
        }
        if (config.bypassRules.size > MAX_PROXY_BYPASS_RULES) {
            return Result.failure(
                IllegalArgumentException("Proxy bypass rules exceed $MAX_PROXY_BYPASS_RULES"),
            )
        }
        val normalizedBypassRules = ArrayList<String>(config.bypassRules.size)
        for (rawRule in config.bypassRules) {
            val validatedRule = validateBypassRule(rawRule).getOrElse { return Result.failure(it) }
            normalizedBypassRules.add(validatedRule)
        }
        return Result.success(
            config.copy(
                host = validatedHost,
                bypassRules = normalizedBypassRules,
            ),
        )
    }

    /** Parses comma/semicolon/newline-separated bypass rules, deduping and enforcing `<= 32` rules. */
    fun parseBypassRules(raw: String): Result<List<String>> {
        if (raw.isBlank()) return Result.success(emptyList())
        val entries = raw.split(',', ';', '\n', '\r')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()
        if (entries.size > MAX_PROXY_BYPASS_RULES) {
            return Result.failure(
                IllegalArgumentException("Proxy bypass rules exceed $MAX_PROXY_BYPASS_RULES"),
            )
        }
        val validated = ArrayList<String>(entries.size)
        for (entry in entries) {
            validated.add(validateBypassRule(entry).getOrElse { return Result.failure(it) })
        }
        return Result.success(validated)
    }

    /** Validates whether [sandboxId] is an allowed target for a [SandboxDomainRule]. */
    fun isAllowedDomainRuleTarget(
        sandboxId: SandboxId,
        existingCustomProfileIds: Set<String>? = null,
    ): Boolean = when (sandboxId) {
        is SandboxId.BuiltIn -> sandboxId.sandbox != Sandbox.DEFAULT
        is SandboxId.CustomProfile ->
            existingCustomProfileIds == null || sandboxId.profileId in existingCustomProfileIds
    }

    /** Normalizes [rule.hostPattern] and validates its target container. */
    fun normalizeAndValidateDomainRule(
        rule: SandboxDomainRule,
        existingCustomProfileIds: Set<String>? = null,
    ): Result<SandboxDomainRule> {
        if (!isAllowedDomainRuleTarget(rule.sandboxId, existingCustomProfileIds)) {
            return Result.failure(
                IllegalArgumentException("Invalid domain containment target: ${rule.sandboxId.routeKey}"),
            )
        }
        val normalizedHost = DomainUserAgentRuleValidator
            .normalizeAndValidateHostPattern(rule.hostPattern)
            .getOrElse { return Result.failure(it) }
        return Result.success(rule.copy(hostPattern = normalizedHost))
    }

    internal fun normalizeProxyHost(rawHost: String): String {
        val trimmed = rawHost.trim()
        val unbracketed = if (trimmed.startsWith('[') && trimmed.endsWith(']') && trimmed.length > 2) {
            trimmed.substring(1, trimmed.length - 1)
        } else {
            trimmed
        }
        return unbracketed.lowercase(Locale.ROOT)
    }

    private fun validateProxyHost(rawHost: String): Result<String> {
        if (rawHost.isEmpty() || rawHost.any { it.isWhitespace() || it.isISOControl() }) {
            return Result.failure(IllegalArgumentException("Proxy host must not be blank or contain whitespace"))
        }
        if (rawHost.any { it in FORBIDDEN_HOST_CHARS }) {
            return Result.failure(IllegalArgumentException("Proxy host contains forbidden authority characters"))
        }

        val hasBrackets = rawHost.startsWith('[') || rawHost.endsWith(']')
        if (hasBrackets) {
            if (!rawHost.startsWith('[') || !rawHost.endsWith(']') || rawHost.length <= 2) {
                return Result.failure(IllegalArgumentException("Invalid bracketed IPv6 proxy host: $rawHost"))
            }
            val inner = rawHost.substring(1, rawHost.length - 1).lowercase(Locale.ROOT)
            if ('[' in inner || ']' in inner || !isValidIpv6Literal(inner)) {
                return Result.failure(IllegalArgumentException("Invalid IPv6 proxy host: $rawHost"))
            }
            return Result.success(inner)
        }

        val lower = rawHost.lowercase(Locale.ROOT)
        if (':' in lower) {
            // Unbracketed IPv6 contains at least 2 colons; host:port has only 1 and must be rejected.
            if (isValidIpv6Literal(lower)) {
                return Result.success(lower)
            }
            return Result.failure(IllegalArgumentException("Proxy host must not include port or credentials: $rawHost"))
        }

        val withoutTrailingDot = if (lower.endsWith('.')) lower.dropLast(1) else lower
        val isValid = withoutTrailingDot.isNotEmpty() &&
            withoutTrailingDot.length <= DomainUserAgentRuleValidator.MAX_HOST_PATTERN_LENGTH &&
            (
                withoutTrailingDot == "localhost" ||
                    DomainUserAgentRuleValidator.isValidIpv4(withoutTrailingDot) ||
                    (
                        '.' in withoutTrailingDot &&
                            DomainUserAgentRuleValidator.hasValidDnsLabels(withoutTrailingDot) &&
                            !DomainUserAgentRuleValidator.isAllDigitsLastLabel(withoutTrailingDot)
                        )
                )

        return if (isValid) {
            Result.success(withoutTrailingDot)
        } else {
            Result.failure(IllegalArgumentException("Invalid proxy host: $rawHost"))
        }
    }

    private fun validateBypassRule(rawRule: String): Result<String> {
        if (rawRule.any { it.isISOControl() }) {
            return Result.failure(IllegalArgumentException("Bypass rule must not contain control characters"))
        }
        val trimmed = rawRule.trim()
        if (trimmed.isEmpty() || trimmed.length > MAX_BYPASS_RULE_LENGTH) {
            return Result.failure(
                IllegalArgumentException("Bypass rule length must be in 1..$MAX_BYPASS_RULE_LENGTH"),
            )
        }
        if (trimmed.any { it.isWhitespace() }) {
            return Result.failure(IllegalArgumentException("Bypass rule must not contain whitespace"))
        }
        if ('@' in trimmed) {
            return Result.failure(IllegalArgumentException("Bypass rule must not contain credentials"))
        }
        return Result.success(trimmed)
    }

    private fun isValidIpv6Literal(host: String): Boolean {
        if (host.count { it == ':' } < 2) return false
        val doubleColonCount = host.windowed(2).count { it == "::" }
        if (doubleColonCount > 1 || ":::" in host) return false

        val halves = host.split("::", limit = 2)
        val leftGroups = if (halves[0].isEmpty()) emptyList() else halves[0].split(':')
        val rightGroups = if (halves.size == 2 && halves[1].isNotEmpty()) halves[1].split(':') else emptyList()

        // Optional IPv4-mapped tail can only appear as the last group on the right side (or left if no ::).
        val (checkGroups, ipv4TailWeight) = if (halves.size == 1) {
            val last = leftGroups.lastOrNull()
            if (last != null && '.' in last) {
                if (!DomainUserAgentRuleValidator.isValidIpv4(last)) return false
                leftGroups.dropLast(1) to 2
            } else {
                leftGroups to 0
            }
        } else {
            val last = rightGroups.lastOrNull()
            if (last != null && '.' in last) {
                if (!DomainUserAgentRuleValidator.isValidIpv4(last)) return false
                (leftGroups + rightGroups.dropLast(1)) to 2
            } else {
                (leftGroups + rightGroups) to 0
            }
        }

        if (!checkGroups.all(::isValidIpv6Hextet)) return false
        val totalGroups = checkGroups.size + ipv4TailWeight
        return if (doubleColonCount == 0) totalGroups == 8 else totalGroups < 8
    }

    private fun isValidIpv6Hextet(group: String): Boolean =
        group.length in 1..4 && group.all { it in '0'..'9' || it in 'a'..'f' }
}

/** Domain containment rule binding a host or `*.suffix` pattern to a target [SandboxId]. */
@Serializable
data class SandboxDomainRule(
    @SerialName("host_pattern")
    val hostPattern: String,
    @SerialName("sandbox_id")
    val sandboxId: SandboxId,
    val enabled: Boolean = true,
    @SerialName("created_at_ms")
    val createdAtMs: Long = 0L,
    @SerialName("updated_at_ms")
    val updatedAtMs: Long = 0L,
) {
    companion object {
        const val MAX_DOMAIN_RULES: Int = 500
        const val MAX_RULES_PER_SANDBOX: Int = 100
    }
}

/** Match result returned by [CompiledDomainContainmentIndex.resolveOwner]. */
data class DomainContainmentMatch(
    val matchedPattern: String,
    val ownerSandboxId: SandboxId,
)

/**
 * Pre-compiled `O(1)` exact + `O(label-depth)` wildcard-suffix containment matcher enforcing:
 * exact normalized host > longest matching `*.suffix` wildcard (apex or subdomain).
 */
class CompiledDomainContainmentIndex(rules: List<SandboxDomainRule>) {
    private val hostIndex: CompiledHostIndex<SandboxId> = CompiledHostIndex.compile(rules) { rule ->
        if (!rule.enabled) return@compile null
        if (!SandboxPolicyValidator.isAllowedDomainRuleTarget(rule.sandboxId)) return@compile null
        rule.hostPattern to rule.sandboxId
    }

    /** Resolves the owning container for HTTP(S) [url], or `null` when no enabled rule matches. */
    fun resolveOwner(url: String?): DomainContainmentMatch? {
        val host = UserAgentRuleMatcher.extractNormalizedHttpHost(url) ?: return null
        return resolveOwnerForNormalizedHost(host)
    }

    /** Resolves the owning container for a pre-normalized [normalizedHost] without re-parsing a URL. */
    fun resolveOwnerForNormalizedHost(normalizedHost: String?): DomainContainmentMatch? {
        val host = normalizedHost?.takeIf { it.isNotEmpty() } ?: return null
        val match = hostIndex.match(host) ?: return null
        return DomainContainmentMatch(
            matchedPattern = match.normalizedPattern,
            ownerSandboxId = match.value,
        )
    }
}
