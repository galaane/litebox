package ai.id.vasperalabs.litebox.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SandboxPolicyModelsTest {
    @Test
    fun sandboxProfileValidator_allocatesNormalizedSlugsWithCollisionSuffixes() {
        assertEquals(
            "profile.work-finance",
            SandboxProfileValidator.allocateProfileId("Work & Finance!", emptySet()),
        )
        assertEquals(
            "profile.work-finance-2",
            SandboxProfileValidator.allocateProfileId(
                "Work & Finance!",
                setOf("profile.work-finance"),
            ),
        )
        assertEquals(
            "profile.work-finance-3",
            SandboxProfileValidator.allocateProfileId(
                "Work & Finance!",
                setOf("profile.work-finance", "profile.work-finance-2"),
            ),
        )
        assertEquals(
            "profile.container",
            SandboxProfileValidator.allocateProfileId("   !!!   ", emptySet()),
        )
        assertTrue(
            SandboxId.isValidCustomProfileId(
                SandboxProfileValidator.allocateProfileId("X", emptySet()),
            ),
        )
        val longNameId = SandboxProfileValidator.allocateProfileId(
            "Very Long Enterprise Container Name Exceeding Thirty Two Characters",
            emptySet(),
        )
        assertTrue(SandboxId.isValidCustomProfileId(longNameId))
    }

    @Test
    fun sandboxProfileValidator_validatesDisplayNameAndNormalizesHexColor() {
        assertEquals("Work Profile", SandboxProfileValidator.validateDisplayName("  Work\r\nProfile  ").getOrThrow())
        assertTrue(SandboxProfileValidator.validateDisplayName("   ").isFailure)
        assertTrue(SandboxProfileValidator.validateDisplayName("A".repeat(41)).isFailure)
        assertEquals("A".repeat(40), SandboxProfileValidator.validateDisplayName("A".repeat(40)).getOrThrow())

        assertEquals("#007FEF", SandboxProfileValidator.normalizeHexColor(" #007fef ").getOrThrow())
        assertEquals("#FF00AA", SandboxProfileValidator.normalizeHexColor("#f0a").getOrThrow())
        assertTrue(SandboxProfileValidator.normalizeHexColor("007fef").isFailure)
        assertTrue(SandboxProfileValidator.normalizeHexColor("#GGGGGG").isFailure)
        assertTrue(SandboxProfileValidator.normalizeHexColor("#12345").isFailure)
        assertTrue(SandboxProfileValidator.normalizeHexColor(null).isFailure)
    }

    @Test
    fun sandboxPolicyValidator_validatesProxyAndRejectsCredentialsWhitespaceBadPortsAndExcessBypass() {
        val validSocks = SandboxProxyConfig(
            scheme = ProxyScheme.SOCKS5,
            host = "127.0.0.1",
            port = 9050,
            bypassRules = listOf(" <local> ", "*.corp.local", "10.0.0.0/8"),
        )
        val validatedSocks = SandboxPolicyValidator.validateProxy(validSocks).getOrThrow()
        assertEquals("127.0.0.1", validatedSocks.host)
        assertEquals(listOf("<local>", "*.corp.local", "10.0.0.0/8"), validatedSocks.bypassRules)
        assertEquals("socks5://127.0.0.1:9050", validatedSocks.toProxyRuleUrl())

        val ipv6Proxy = SandboxProxyConfig(scheme = ProxyScheme.HTTPS, host = "2001:DB8::1", port = 8443)
        val validatedIpv6 = SandboxPolicyValidator.validateProxy(ipv6Proxy).getOrThrow()
        assertEquals("2001:db8::1", validatedIpv6.host)
        assertEquals("https://[2001:db8::1]:8443", validatedIpv6.toProxyRuleUrl())

        val bracketedIpv6 = SandboxProxyConfig(scheme = ProxyScheme.HTTP, host = "[::1]", port = 8080)
        assertEquals("http://[::1]:8080", SandboxPolicyValidator.validateProxy(bracketedIpv6).getOrThrow().toProxyRuleUrl())

        // Reject invalid hosts, credentials, whitespace, bad ports, and >32 bypass rules
        val invalidProxies = listOf(
            SandboxProxyConfig(ProxyScheme.HTTP, "user:pass@proxy.local", 8080),
            SandboxProxyConfig(ProxyScheme.HTTP, "user@proxy.local", 8080),
            SandboxProxyConfig(ProxyScheme.HTTP, "proxy.local:8080", 8080),
            SandboxProxyConfig(ProxyScheme.HTTP, "bad proxy.local", 8080),
            SandboxProxyConfig(ProxyScheme.HTTP, " proxy.local ", 8080),
            SandboxProxyConfig(ProxyScheme.HTTP, "proxy.local\n", 8080),
            SandboxProxyConfig(ProxyScheme.HTTP, "https://proxy.local", 8080),
            SandboxProxyConfig(ProxyScheme.HTTP, "proxy.local/path", 8080),
            SandboxProxyConfig(ProxyScheme.HTTP, "proxy.local?q=1", 8080),
            SandboxProxyConfig(ProxyScheme.HTTP, "proxy.local#frag", 8080),
            SandboxProxyConfig(ProxyScheme.HTTP, "", 8080),
            SandboxProxyConfig(ProxyScheme.HTTP, "127.0.0.1", 0),
            SandboxProxyConfig(ProxyScheme.HTTP, "127.0.0.1", 65536),
            SandboxProxyConfig(ProxyScheme.HTTP, "127.0.0.1", -1),
            SandboxProxyConfig(
                ProxyScheme.HTTP,
                "127.0.0.1",
                8080,
                bypassRules = (1..33).map { "host$it.local" },
            ),
            SandboxProxyConfig(
                ProxyScheme.HTTP,
                "127.0.0.1",
                8080,
                bypassRules = listOf("user:pass@internal.local"),
            ),
            SandboxProxyConfig(
                ProxyScheme.HTTP,
                "127.0.0.1",
                8080,
                bypassRules = listOf("bad rule"),
            ),
        )
        for (invalid in invalidProxies) {
            assertTrue("Expected failure for $invalid", SandboxPolicyValidator.validateProxy(invalid).isFailure)
        }
    }

    @Test
    fun sandboxPolicyValidator_parseBypassRules_parsesTrimsDedupesAndRejectsExcess() {
        val parsed = SandboxPolicyValidator.parseBypassRules(" <local>, *.corp.local;\n10.0.0.0/8, <local> ").getOrThrow()
        assertEquals(listOf("<local>", "*.corp.local", "10.0.0.0/8"), parsed)
        assertEquals(emptyList<String>(), SandboxPolicyValidator.parseBypassRules("   ").getOrThrow())

        val overLimit = (1..33).joinToString(",") { "host$it.local" }
        assertTrue(SandboxPolicyValidator.parseBypassRules(overLimit).isFailure)
        assertTrue(SandboxPolicyValidator.parseBypassRules("user:pass@corp.local").isFailure)
    }

    @Test
    fun sandboxPolicyValidator_enforcesCapabilityAndEphemeralInvariants() {
        assertFalse(SandboxPolicy.supportsPerSandboxProxy(SandboxId.BuiltIn(Sandbox.DEFAULT)))
        assertFalse(SandboxPolicy.supportsPerSandboxProxy(SandboxId.CustomProfile("profile.work-1")))
        assertTrue(SandboxPolicy.supportsPerSandboxProxy(SandboxId.BuiltIn(Sandbox.RED)))
        assertTrue(SandboxPolicy.supportsPerSandboxProxy(SandboxId.BuiltIn(Sandbox.INCOGNITO)))

        val proxy = SandboxProxyConfig(ProxyScheme.SOCKS5, "127.0.0.1", 9050)

        // DEFAULT clears proxy
        val normalizedDefault = SandboxPolicyValidator.normalizePolicy(
            SandboxPolicy(sandboxId = SandboxId.BuiltIn(Sandbox.DEFAULT), proxy = proxy, ephemeral = true),
        )
        assertNull(normalizedDefault.proxy)
        assertTrue(normalizedDefault.ephemeral)

        // CustomProfile clears proxy
        val normalizedCustom = SandboxPolicyValidator.normalizePolicy(
            SandboxPolicy(sandboxId = SandboxId.CustomProfile("profile.work-1"), proxy = proxy),
        )
        assertNull(normalizedCustom.proxy)

        // Colored sandbox keeps valid proxy
        val normalizedRed = SandboxPolicyValidator.normalizePolicy(
            SandboxPolicy(sandboxId = SandboxId.BuiltIn(Sandbox.RED), proxy = proxy),
        )
        assertEquals(proxy, normalizedRed.proxy)

        // INCOGNITO forces ephemeral = true while keeping valid proxy and security flags
        val normalizedIncognito = SandboxPolicyValidator.normalizePolicy(
            SandboxPolicy(
                sandboxId = SandboxId.BuiltIn(Sandbox.INCOGNITO),
                proxy = proxy,
                ephemeral = false,
                flagSecure = true,
                requireAuth = true,
                authTimeout = SandboxAuthTimeout.IMMEDIATE,
                outboundMode = OutboundContainmentMode.BLOCK,
            ),
        )
        assertTrue(normalizedIncognito.ephemeral)
        assertEquals(proxy, normalizedIncognito.proxy)
        assertTrue(normalizedIncognito.flagSecure)
        assertTrue(normalizedIncognito.requireAuth)
        assertEquals(SandboxAuthTimeout.IMMEDIATE, normalizedIncognito.authTimeout)
        assertEquals(OutboundContainmentMode.BLOCK, normalizedIncognito.outboundMode)
    }

    @Test
    fun sandboxDomainRule_targetValidationRejectsDefaultAndAllowsColoredCustomIncognito() {
        val redRule = SandboxDomainRule(" *.Bank.COM. ", SandboxId.BuiltIn(Sandbox.RED))
        assertEquals("*.bank.com", SandboxPolicyValidator.normalizeAndValidateDomainRule(redRule).getOrThrow().hostPattern)

        val incognitoRule = SandboxDomainRule("tracker.example.com", SandboxId.BuiltIn(Sandbox.INCOGNITO))
        assertTrue(SandboxPolicyValidator.normalizeAndValidateDomainRule(incognitoRule).isSuccess)

        val customRule = SandboxDomainRule("corp.example.com", SandboxId.CustomProfile("profile.work-1"))
        assertTrue(
            SandboxPolicyValidator.normalizeAndValidateDomainRule(
                customRule,
                existingCustomProfileIds = setOf("profile.work-1"),
            ).isSuccess,
        )
        assertTrue(
            SandboxPolicyValidator.normalizeAndValidateDomainRule(
                customRule,
                existingCustomProfileIds = setOf("profile.other"),
            ).isFailure,
        )

        val defaultRule = SandboxDomainRule("example.com", SandboxId.BuiltIn(Sandbox.DEFAULT))
        assertTrue(SandboxPolicyValidator.normalizeAndValidateDomainRule(defaultRule).isFailure)
    }

    @Test
    fun compiledDomainContainmentIndex_enforcesExactOverLongestWildcardAndSkipsDisabledAndDefault() {
        val red = SandboxId.BuiltIn(Sandbox.RED)
        val blue = SandboxId.BuiltIn(Sandbox.BLUE)
        val work = SandboxId.CustomProfile("profile.work-1")
        val incognito = SandboxId.BuiltIn(Sandbox.INCOGNITO)

        val index = CompiledDomainContainmentIndex(
            listOf(
                SandboxDomainRule("*.reddit.com", red),
                SandboxDomainRule("*.old.reddit.com", blue),
                SandboxDomainRule("old.reddit.com", work),
                SandboxDomainRule("m.old.reddit.com", incognito, enabled = false),
                SandboxDomainRule("ignored.example.com", SandboxId.BuiltIn(Sandbox.DEFAULT)),
                SandboxDomainRule("[2001:db8::1]", red), // invalid pattern, skipped
                SandboxDomainRule("127.0.0.1", blue),
            ),
        )

        // Exact match beats wildcard
        assertEquals(
            DomainContainmentMatch("old.reddit.com", work),
            index.resolveOwner("https://OLD.REDDIT.COM./r/android"),
        )
        // Disabled exact falls back to longest wildcard (*.old.reddit.com > *.reddit.com)
        assertEquals(
            DomainContainmentMatch("*.old.reddit.com", blue),
            index.resolveOwner("https://m.old.reddit.com/comments"),
        )
        // Apex domain matches *.reddit.com
        assertEquals(
            DomainContainmentMatch("*.reddit.com", red),
            index.resolveOwner("https://reddit.com/"),
        )
        // IPv4 exact match
        assertEquals(
            DomainContainmentMatch("127.0.0.1", blue),
            index.resolveOwner("http://127.0.0.1:8080/admin"),
        )
        // DEFAULT target rule and non-HTTP URLs do not match
        assertNull(index.resolveOwner("https://ignored.example.com/"))
        assertNull(index.resolveOwner("about:blank"))
        assertNull(index.resolveOwner(null))
    }
}
