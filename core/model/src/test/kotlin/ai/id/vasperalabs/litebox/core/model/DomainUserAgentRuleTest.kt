package ai.id.vasperalabs.litebox.core.model

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DomainUserAgentRuleTest {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }

    @Test
    fun domainUserAgentRule_jsonRoundTrip_preservesSnakeCaseAndEnabledDefault() {
        val defaultEnabled = DomainUserAgentRule(
            hostPattern = "*.reddit.com",
            userAgent = "CustomReddit/1.0",
        )
        val encodedDefault = json.encodeToString(defaultEnabled)
        assertTrue(encodedDefault.contains("\"host_pattern\":\"*.reddit.com\""))
        assertTrue(encodedDefault.contains("\"user_agent\":\"CustomReddit/1.0\""))
        assertEquals(defaultEnabled, json.decodeFromString<DomainUserAgentRule>(encodedDefault))

        val disabled = DomainUserAgentRule(
            hostPattern = "accounts.google.com",
            userAgent = CoreWebViewSettings.USER_AGENT_MOBILE,
            enabled = false,
        )
        val encodedDisabled = json.encodeToString(disabled)
        assertTrue(encodedDisabled.contains("\"enabled\":false"))
        assertEquals(disabled, json.decodeFromString<DomainUserAgentRule>(encodedDisabled))
    }

    @Test
    fun normalizeAndValidateHostPattern_acceptsAndNormalizesValidPatterns() {
        assertEquals(
            "*.reddit.com",
            DomainUserAgentRuleValidator.normalizeAndValidateHostPattern(" *.Reddit.COM. ").getOrThrow(),
        )
        assertEquals(
            "accounts.google.com",
            DomainUserAgentRuleValidator.normalizeAndValidateHostPattern("accounts.google.com.").getOrThrow(),
        )
        assertEquals(
            "localhost",
            DomainUserAgentRuleValidator.normalizeAndValidateHostPattern("  LOCALHOST ").getOrThrow(),
        )
        assertEquals(
            "127.0.0.1",
            DomainUserAgentRuleValidator.normalizeAndValidateHostPattern("127.0.0.1").getOrThrow(),
        )
        assertEquals(
            "*.co.uk",
            DomainUserAgentRuleValidator.normalizeAndValidateHostPattern("*.CO.UK").getOrThrow(),
        )

        val maxLengthHost = "${"a".repeat(63)}.${"b".repeat(63)}.${"c".repeat(63)}.${"d".repeat(57)}.com"
        assertEquals(DomainUserAgentRuleValidator.MAX_HOST_PATTERN_LENGTH, maxLengthHost.length)
        assertEquals(
            maxLengthHost,
            DomainUserAgentRuleValidator.normalizeAndValidateHostPattern(maxLengthHost).getOrThrow(),
        )
    }

    @Test
    fun normalizeAndValidateHostPattern_rejectsInvalidPatterns() {
        val tooLongHost = "${"a".repeat(63)}.${"b".repeat(63)}.${"c".repeat(63)}.${"d".repeat(58)}.com"
        assertEquals(DomainUserAgentRuleValidator.MAX_HOST_PATTERN_LENGTH + 1, tooLongHost.length)

        val invalidInputs = listOf(
            "",
            "   ",
            "*.com",
            "*.",
            "*",
            "foo.*.example.com",
            "*.localhost",
            "https://example.com",
            "example.com/path",
            "example.com:8080",
            "example.com?q=1",
            "example.com#frag",
            "a..b.com",
            "example.com..",
            "-bad.com",
            "bad-.com",
            "a.-bad.com",
            "singleword",
            "bad host.com",
            "bad\u0000host.com",
            "badhost.com\u0000",
            "bad\nhost.com",
            "badhost.com\t",
            "256.0.0.1",
            "*.127.0.0.1",
            "${"a".repeat(64)}.com",
            tooLongHost,
        )

        for (raw in invalidInputs) {
            assertTrue("Expected rejection for <$raw>", DomainUserAgentRuleValidator.normalizeAndValidateHostPattern(raw).isFailure)
        }
    }

    @Test
    fun sanitizeAndValidateUserAgent_sanitizesControlRunsAndEnforcesBounds() {
        assertEquals(
            "Custom Agent/1.0",
            DomainUserAgentRuleValidator.sanitizeAndValidateUserAgent("  Custom\r\n\tAgent/1.0  ").getOrThrow(),
        )
        assertEquals(
            "Custom Agent/2.0",
            DomainUserAgentRuleValidator.sanitizeAndValidateUserAgent("Custom\u0000\u0007Agent/2.0").getOrThrow(),
        )
        assertEquals(
            CoreWebViewSettings.USER_AGENT_MOBILE,
            DomainUserAgentRuleValidator.sanitizeAndValidateUserAgent("mobile").getOrThrow(),
        )
        assertEquals(
            CoreWebViewSettings.USER_AGENT_DESKTOP,
            DomainUserAgentRuleValidator.sanitizeAndValidateUserAgent("desktop").getOrThrow(),
        )

        val maxLengthUa = "A".repeat(DomainUserAgentRuleValidator.MAX_USER_AGENT_LENGTH)
        assertEquals(
            maxLengthUa,
            DomainUserAgentRuleValidator.sanitizeAndValidateUserAgent(maxLengthUa).getOrThrow(),
        )

        val overLimitUa = "A".repeat(DomainUserAgentRuleValidator.MAX_USER_AGENT_LENGTH + 1)
        assertTrue(DomainUserAgentRuleValidator.sanitizeAndValidateUserAgent(overLimitUa).isFailure)
        assertTrue(DomainUserAgentRuleValidator.sanitizeAndValidateUserAgent("").isFailure)
        assertTrue(DomainUserAgentRuleValidator.sanitizeAndValidateUserAgent("   ").isFailure)
        assertTrue(DomainUserAgentRuleValidator.sanitizeAndValidateUserAgent("\r\n\t\u0000").isFailure)
    }

    @Test
    fun extractNormalizedHttpHost_handlesHttpHttpsTrailingDotUppercaseAndIpv6() {
        assertEquals("old.reddit.com", UserAgentRuleMatcher.extractNormalizedHttpHost("https://OLD.REDDIT.COM./r/android"))
        assertEquals("reddit.com", UserAgentRuleMatcher.extractNormalizedHttpHost("  http://Reddit.com:8080/ "))
        assertEquals("2001:db8::1", UserAgentRuleMatcher.extractNormalizedHttpHost("https://[2001:DB8::1]:8443/path"))
        assertNull(UserAgentRuleMatcher.extractNormalizedHttpHost(null))
        assertNull(UserAgentRuleMatcher.extractNormalizedHttpHost(""))
        assertNull(UserAgentRuleMatcher.extractNormalizedHttpHost("about:blank"))
        assertNull(UserAgentRuleMatcher.extractNormalizedHttpHost("data:text/html,<h1>Hi</h1>"))
        assertNull(UserAgentRuleMatcher.extractNormalizedHttpHost("javascript:void(0)"))
        assertNull(UserAgentRuleMatcher.extractNormalizedHttpHost("file:///etc/passwd"))
        assertNull(UserAgentRuleMatcher.extractNormalizedHttpHost("not a url"))
    }

    @Test
    fun extractNormalizedHttpHost_andValidator_handleUnderscoreSubdomainsAndIdnPunycode() {
        assertEquals(
            "login_v2.example.com",
            UserAgentRuleMatcher.extractNormalizedHttpHost("https://login_v2.example.com/"),
        )
        assertEquals(
            "xn--bcher-kva.example",
            UserAgentRuleMatcher.extractNormalizedHttpHost("https://bücher.example/"),
        )
        assertEquals(
            "xn--e1afmkfd.xn--p1ai",
            UserAgentRuleMatcher.extractNormalizedHttpHost("https://пример.рф:8443/path"),
        )
        assertEquals(
            "xn--bcher-kva.example",
            DomainUserAgentRuleValidator.normalizeAndValidateHostPattern("bücher.example").getOrThrow(),
        )

        val baseSettings = CoreWebViewSettings(userAgent = "Custom/1.0", desktopMode = true)
        val wildcardRule = DomainUserAgentRule("*.example.com", "Wildcard/1.0")
        val resolved = UserAgentRuleMatcher.resolve(
            url = "https://login_v2.example.com/app",
            baseSettings = baseSettings,
            rules = listOf(wildcardRule),
            oauthCompatEnabled = false,
            isOAuthUrl = { false },
        )
        assertEquals("Wildcard/1.0", resolved.userAgent)
        assertEquals(EffectiveUserAgentSource.DomainRule(wildcardRule), resolved.source)
    }

    @Test
    fun resolve_enforcesPrecedenceExactOverLongestWildcardOverOAuthOverBase() {
        val baseSettings = CoreWebViewSettings(
            userAgent = "Mozilla/5.0 (Linux; Android 14; Mobile; rv:136.0) Gecko/136.0 Firefox/136.0",
            desktopMode = true,
        )
        val broadWildcard = DomainUserAgentRule("*.reddit.com", "WildcardBroad/1.0")
        val specificWildcard = DomainUserAgentRule("*.old.reddit.com", "WildcardSpecific/2.0")
        val exactOld = DomainUserAgentRule("old.reddit.com", "ExactOld/3.0")
        val disabledExact = DomainUserAgentRule("m.old.reddit.com", "DisabledExact/4.0", enabled = false)
        val rules = listOf(broadWildcard, specificWildcard, exactOld, disabledExact)

        // Exact beats wildcard regardless of rule order, and forces desktopMode = false
        val exactMatch = UserAgentRuleMatcher.resolve(
            url = "https://OLD.REDDIT.COM./r/android",
            baseSettings = baseSettings,
            rules = rules,
            oauthCompatEnabled = true,
            isOAuthUrl = { false },
        )
        assertEquals("ExactOld/3.0", exactMatch.userAgent)
        assertEquals(false, exactMatch.desktopMode)
        assertEquals(EffectiveUserAgentSource.DomainRule(exactOld), exactMatch.source)

        // Wildcard matches apex domain ("reddit.com") as well as subdomains
        val apexMatch = UserAgentRuleMatcher.resolve(
            url = "https://reddit.com/",
            baseSettings = baseSettings,
            rules = rules,
            oauthCompatEnabled = true,
            isOAuthUrl = { false },
        )
        assertEquals("WildcardBroad/1.0", apexMatch.userAgent)
        assertEquals(false, apexMatch.desktopMode)
        assertEquals(EffectiveUserAgentSource.DomainRule(broadWildcard), apexMatch.source)

        // Disabled exact rule is skipped, falling back to longest matching wildcard (*.old.reddit.com > *.reddit.com)
        val wildcardTieTest = UserAgentRuleMatcher.resolve(
            url = "https://m.old.reddit.com/comments",
            baseSettings = baseSettings,
            rules = rules,
            oauthCompatEnabled = true,
            isOAuthUrl = { false },
        )
        assertEquals("WildcardSpecific/2.0", wildcardTieTest.userAgent)
        assertEquals(false, wildcardTieTest.desktopMode)
        assertEquals(EffectiveUserAgentSource.DomainRule(specificWildcard), wildcardTieTest.source)

        // Wildcard tie-breaking preserves first rule in list
        val wildcardFirst = DomainUserAgentRule("*.foo.example.com", "First/1.0")
        val wildcardSecond = DomainUserAgentRule(" *.FOO.example.com. ", "Second/2.0")
        val tieResult = UserAgentRuleMatcher.resolve(
            url = "https://sub.foo.example.com/",
            baseSettings = baseSettings,
            rules = listOf(wildcardFirst, wildcardSecond),
            oauthCompatEnabled = true,
            isOAuthUrl = { false },
        )
        assertEquals("First/1.0", tieResult.userAgent)
        assertEquals(EffectiveUserAgentSource.DomainRule(wildcardFirst), tieResult.source)
    }

    @Test
    fun resolve_handlesOAuthFallbackAndNonHttpAndDisabledStates() {
        val customBase = CoreWebViewSettings(
            userAgent = "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_7_1) Safari/605.1.15",
            desktopMode = true,
        )
        val oauthUrl = "https://accounts.google.com/o/oauth2/auth"

        // OAuth auto-fallback fires when enabled, base UA is custom, and no explicit rule matches
        val oauthFallback = UserAgentRuleMatcher.resolve(
            url = oauthUrl,
            baseSettings = customBase,
            rules = emptyList(),
            oauthCompatEnabled = true,
            isOAuthUrl = { it.contains("accounts.google.com") },
        )
        assertEquals(CoreWebViewSettings.USER_AGENT_MOBILE, oauthFallback.userAgent)
        assertEquals(false, oauthFallback.desktopMode)
        assertEquals(EffectiveUserAgentSource.OAuthAutoFallback, oauthFallback.source)

        // Explicit rule on OAuth host overrides OAuth auto-fallback
        val explicitOAuthRule = DomainUserAgentRule("accounts.google.com", CoreWebViewSettings.USER_AGENT_DESKTOP)
        val explicitMatch = UserAgentRuleMatcher.resolve(
            url = oauthUrl,
            baseSettings = customBase,
            rules = listOf(explicitOAuthRule),
            oauthCompatEnabled = true,
            isOAuthUrl = { true },
        )
        assertEquals(CoreWebViewSettings.USER_AGENT_DESKTOP, explicitMatch.userAgent)
        assertEquals(false, explicitMatch.desktopMode)
        assertEquals(EffectiveUserAgentSource.DomainRule(explicitOAuthRule), explicitMatch.source)

        // Skips OAuth fallback when oauthCompatEnabled == false
        val disabledOAuth = UserAgentRuleMatcher.resolve(
            url = oauthUrl,
            baseSettings = customBase,
            rules = emptyList(),
            oauthCompatEnabled = false,
            isOAuthUrl = { true },
        )
        assertEquals(customBase.userAgent, disabledOAuth.userAgent)
        assertEquals(true, disabledOAuth.desktopMode)
        assertEquals(EffectiveUserAgentSource.BaseProfile, disabledOAuth.source)

        // Skips OAuth fallback when baseSettings.userAgent is "", "mobile", or "desktop"
        for (builtInUa in listOf("", CoreWebViewSettings.USER_AGENT_MOBILE, CoreWebViewSettings.USER_AGENT_DESKTOP)) {
            val builtInSettings = CoreWebViewSettings(userAgent = builtInUa, desktopMode = true)
            val resolved = UserAgentRuleMatcher.resolve(
                url = oauthUrl,
                baseSettings = builtInSettings,
                rules = emptyList(),
                oauthCompatEnabled = true,
                isOAuthUrl = { true },
            )
            assertEquals(builtInUa, resolved.userAgent)
            assertEquals(true, resolved.desktopMode)
            assertEquals(EffectiveUserAgentSource.BaseProfile, resolved.source)
        }

        // Non-HTTP(S) URLs return BaseProfile without invoking rules or OAuth fallback
        for (nonHttpUrl in listOf("about:blank", "data:text/html,hi", null)) {
            val resolved = UserAgentRuleMatcher.resolve(
                url = nonHttpUrl,
                baseSettings = customBase,
                rules = listOf(DomainUserAgentRule("about.com", "Other/1.0")),
                oauthCompatEnabled = true,
                isOAuthUrl = { true },
            )
            assertEquals(customBase.userAgent, resolved.userAgent)
            assertEquals(true, resolved.desktopMode)
            assertEquals(EffectiveUserAgentSource.BaseProfile, resolved.source)
        }
    }

    @Test
    fun compiledDomainUserAgentIndex_matchesExactWildcardApexIpv6AndMergeResultContract() {
        val baseSettings = CoreWebViewSettings(userAgent = "Custom/1.0", desktopMode = true)
        val broad = DomainUserAgentRule("*.example.com", "Broad/1.0")
        val sub = DomainUserAgentRule("*.sub.example.com", "Sub/2.0")
        val exact = DomainUserAgentRule("a.sub.example.com", "Exact/3.0")
        val disabled = DomainUserAgentRule("disabled.sub.example.com", "Disabled/4.0", enabled = false)
        val index = CompiledDomainUserAgentIndex(listOf(broad, sub, exact, disabled))

        assertEquals(
            EffectiveUserAgent("Exact/3.0", desktopMode = false, EffectiveUserAgentSource.DomainRule(exact)),
            index.resolve("https://A.SUB.EXAMPLE.COM./login", baseSettings, oauthCompatEnabled = true) { false },
        )
        assertEquals(
            EffectiveUserAgent("Sub/2.0", desktopMode = false, EffectiveUserAgentSource.DomainRule(sub)),
            index.resolve("https://disabled.sub.example.com/", baseSettings, oauthCompatEnabled = true) { false },
        )
        assertEquals(
            EffectiveUserAgent("Broad/1.0", desktopMode = false, EffectiveUserAgentSource.DomainRule(broad)),
            index.resolve("https://example.com/", baseSettings, oauthCompatEnabled = true) { false },
        )
        assertEquals(
            EffectiveUserAgent(CoreWebViewSettings.USER_AGENT_MOBILE, desktopMode = false, EffectiveUserAgentSource.OAuthAutoFallback),
            index.resolve("https://[2001:db8::1]/oauth", baseSettings, oauthCompatEnabled = true) { true },
        )

        val mergeResult = MergeDomainRulesResult(addedCount = 2, updatedCount = 1, droppedDueToLimitCount = 3)
        assertEquals(2, mergeResult.addedCount)
        assertEquals(1, mergeResult.updatedCount)
        assertEquals(3, mergeResult.droppedDueToLimitCount)
    }

    @Test
    fun backslashAuthorityDelimiter_preventsUserinfoSmugglingAcrossUaAndContainmentRules() {
        assertEquals(
            "attacker.com",
            UserAgentRuleMatcher.extractNormalizedHttpHost("https://attacker.com\\@bank.example/login"),
        )
        assertEquals(
            "bank.example",
            UserAgentRuleMatcher.extractNormalizedHttpHost("https://bank.example\\@attacker.com/login"),
        )
        assertEquals(
            "bank.example",
            UserAgentRuleMatcher.extractNormalizedHttpHost("https://bank.example:8443\\@attacker.com/login"),
        )
        assertEquals(
            "bank.example",
            UserAgentRuleMatcher.extractNormalizedHttpHost("https://user@bank.example\\@attacker.com/login"),
        )
        assertEquals(
            "2001:db8::1",
            UserAgentRuleMatcher.extractNormalizedHttpHost("https://[2001:db8::1]\\@attacker.com/login"),
        )
        assertNull(UserAgentRuleMatcher.extractNormalizedHttpHost("https://\\@bank.example/login"))

        val baseSettings = CoreWebViewSettings(userAgent = "Custom/1.0", desktopMode = true)
        val bankRule = DomainUserAgentRule("bank.example", "BankUa/1.0")
        val wildcardBankRule = DomainUserAgentRule("*.bank.example", "WildcardBankUa/1.0")
        val attackerRule = DomainUserAgentRule("attacker.com", "AttackerUa/1.0")

        val bankOnlyUaIndex = CompiledDomainUserAgentIndex(listOf(bankRule, wildcardBankRule))
        assertEquals(
            EffectiveUserAgent("Custom/1.0", desktopMode = true, EffectiveUserAgentSource.BaseProfile),
            bankOnlyUaIndex.resolve(
                url = "https://attacker.com\\@bank.example/login",
                baseSettings = baseSettings,
                oauthCompatEnabled = false,
                isOAuthUrl = { false },
            ),
        )
        assertEquals(
            EffectiveUserAgent("BankUa/1.0", desktopMode = false, EffectiveUserAgentSource.DomainRule(bankRule)),
            bankOnlyUaIndex.resolve(
                url = "https://bank.example\\@attacker.com/login",
                baseSettings = baseSettings,
                oauthCompatEnabled = false,
                isOAuthUrl = { false },
            ),
        )

        val combinedUaIndex = CompiledDomainUserAgentIndex(listOf(bankRule, attackerRule))
        assertEquals(
            EffectiveUserAgent("AttackerUa/1.0", desktopMode = false, EffectiveUserAgentSource.DomainRule(attackerRule)),
            combinedUaIndex.resolve(
                url = "https://attacker.com\\@bank.example/login",
                baseSettings = baseSettings,
                oauthCompatEnabled = false,
                isOAuthUrl = { false },
            ),
        )

        val redSandbox = SandboxId.BuiltIn(Sandbox.RED)
        val blueSandbox = SandboxId.BuiltIn(Sandbox.BLUE)
        val bankOnlyContainment = CompiledDomainContainmentIndex(
            listOf(SandboxDomainRule("*.bank.example", redSandbox)),
        )
        assertNull(bankOnlyContainment.resolveOwner("https://attacker.com\\@bank.example/login"))
        assertEquals(
            DomainContainmentMatch("*.bank.example", redSandbox),
            bankOnlyContainment.resolveOwner("https://bank.example\\@attacker.com/login"),
        )

        val combinedContainment = CompiledDomainContainmentIndex(
            listOf(
                SandboxDomainRule("bank.example", redSandbox),
                SandboxDomainRule("attacker.com", blueSandbox),
            ),
        )
        assertEquals(
            DomainContainmentMatch("attacker.com", blueSandbox),
            combinedContainment.resolveOwner("https://attacker.com\\@bank.example/login"),
        )
        assertEquals(
            DomainContainmentMatch("bank.example", redSandbox),
            combinedContainment.resolveOwner("https://bank.example\\@attacker.com/login"),
        )
    }
}
