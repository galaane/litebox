package ai.id.vasperalabs.litebox.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SandboxConfigBackupCodecTest {
    @Test
    fun encodeAndDecode_roundTripsAllFieldsAndSetsSchemaVersion1() {
        val backup = SandboxConfigBackup(
            schemaVersion = 1,
            customProfiles = listOf(
                CustomSandboxProfile(
                    profileId = "profile.work-1",
                    displayName = "Work",
                    colorHex = "#2979FF",
                    enabled = true,
                    createdAtMs = 100L,
                    updatedAtMs = 200L,
                ),
            ),
            sandboxMetadata = listOf(
                ManifestScopedSandboxMetadata(
                    sandbox = Sandbox.RED,
                    label = "Finance",
                    enabled = false,
                ),
            ),
            policies = listOf(
                SandboxPolicy(
                    sandboxId = SandboxId.BuiltIn(Sandbox.RED),
                    proxy = SandboxProxyConfig(
                        scheme = ProxyScheme.SOCKS5,
                        host = "127.0.0.1",
                        port = 9050,
                        bypassRules = listOf("<local>", "*.corp.local"),
                        reverseBypass = true,
                    ),
                    ephemeral = true,
                    flagSecure = true,
                    requireAuth = true,
                    authTimeout = SandboxAuthTimeout.FIFTEEN_MINUTES,
                    outboundMode = OutboundContainmentMode.ROUTE_TO_INCOGNITO,
                    updatedAtMs = 300L,
                ),
            ),
            domainRules = listOf(
                SandboxDomainRule(
                    hostPattern = "*.bank.com",
                    sandboxId = SandboxId.BuiltIn(Sandbox.RED),
                    enabled = true,
                    createdAtMs = 400L,
                    updatedAtMs = 500L,
                ),
            ),
        )

        val encoded = SandboxConfigBackupCodec.encode(backup)
        assertTrue(encoded.contains("\"schema_version\": 1"))
        val parsed = SandboxConfigBackupCodec.decodeAndNormalize(encoded).getOrThrow()
        assertEquals(backup, parsed.backup)
        assertEquals(0, parsed.totalSkipped)
    }

    @Test
    fun decodeAndNormalize_enforcesByteLimitAndStrictSchemaVersion() {
        val oversized = "{\"schema_version\":1,\"pad\":\"${"x".repeat(SandboxConfigBackup.MAX_BACKUP_BYTES)}\"}"
        assertTrue(oversized.toByteArray(Charsets.UTF_8).size > SandboxConfigBackup.MAX_BACKUP_BYTES)
        assertTrue(SandboxConfigBackupCodec.decodeAndNormalize(oversized).isFailure)

        val multiBytePad = "\u00E9".repeat(600_000)
        assertTrue(multiBytePad.length < SandboxConfigBackup.MAX_BACKUP_BYTES)
        assertTrue(
            SandboxConfigBackupCodec.decodeAndNormalize("{\"schema_version\":1,\"pad\":\"$multiBytePad\"}").isFailure,
        )

        assertTrue(SandboxConfigBackupCodec.decodeAndNormalize("").isFailure)
        assertTrue(SandboxConfigBackupCodec.decodeAndNormalize("{not-json").isFailure)
        assertTrue(SandboxConfigBackupCodec.decodeAndNormalize("[1,2,3]").isFailure)
        assertTrue(SandboxConfigBackupCodec.decodeAndNormalize("{}").isFailure)
        assertTrue(SandboxConfigBackupCodec.decodeAndNormalize("""{"schema_version":"1"}""").isFailure)
        assertTrue(SandboxConfigBackupCodec.decodeAndNormalize("""{"schema_version":2}""").isFailure)
        assertTrue(SandboxConfigBackupCodec.decodeAndNormalize("""{"schema_version":1,"policies":{}}""").isFailure)

        val minimal = SandboxConfigBackupCodec.decodeAndNormalize("""{"schema_version":1}""").getOrThrow()
        assertEquals(SandboxConfigBackup(), minimal.backup)
    }

    @Test
    fun decodeAndNormalize_andEncode_stripProxyCredentialsAndEnforcePolicyInvariantsAndCaps() {
        val credentialBackup = SandboxConfigBackup(
            policies = listOf(
                SandboxPolicy(
                    sandboxId = SandboxId.BuiltIn(Sandbox.RED),
                    proxy = SandboxProxyConfig(
                        scheme = ProxyScheme.HTTP,
                        host = "alice:secret@proxy.corp.local",
                        port = 8080,
                    ),
                    flagSecure = true,
                ),
                SandboxPolicy(
                    sandboxId = SandboxId.BuiltIn(Sandbox.BLUE),
                    proxy = SandboxProxyConfig(
                        scheme = ProxyScheme.HTTP,
                        host = "proxy.corp.local",
                        port = 8080,
                        bypassRules = listOf("bob:pass@internal.local"),
                    ),
                ),
                SandboxPolicy(
                    sandboxId = SandboxId.BuiltIn(Sandbox.INCOGNITO),
                    ephemeral = false,
                ),
            ),
        )

        val encoded = SandboxConfigBackupCodec.encode(credentialBackup)
        assertFalse(encoded.contains("alice:secret"))
        assertFalse(encoded.contains("bob:pass"))

        val parsed = SandboxConfigBackupCodec.decodeAndNormalize(encoded).getOrThrow()
        val redPolicy = parsed.backup.policies.first { it.sandboxId == SandboxId.BuiltIn(Sandbox.RED) }
        assertNull(redPolicy.proxy)
        assertTrue(redPolicy.flagSecure)
        val bluePolicy = parsed.backup.policies.first { it.sandboxId == SandboxId.BuiltIn(Sandbox.BLUE) }
        assertNull(bluePolicy.proxy)
        val incognitoPolicy = parsed.backup.policies.first { it.sandboxId == SandboxId.BuiltIn(Sandbox.INCOGNITO) }
        assertTrue(incognitoPolicy.ephemeral)

        // Raw JSON with credentials in proxy host is also stripped on decode
        val rawWithCreds = """
            {
              "schema_version": 1,
              "policies": [
                {
                  "sandbox_id": {
                    "type": "ai.id.vasperalabs.litebox.core.model.SandboxId.BuiltIn",
                    "sandbox": "GREEN"
                  },
                  "proxy": {
                    "scheme": "HTTP",
                    "host": "user:pw@proxy.example.com",
                    "port": 3128
                  },
                  "require_auth": true
                }
              ],
              "domain_rules": [
                {
                  "host_pattern": " *.Example.COM. ",
                  "sandbox_id": {
                    "type": "ai.id.vasperalabs.litebox.core.model.SandboxId.BuiltIn",
                    "sandbox": "GREEN"
                  }
                },
                {
                  "host_pattern": "default-target.example.com",
                  "sandbox_id": {
                    "type": "ai.id.vasperalabs.litebox.core.model.SandboxId.BuiltIn",
                    "sandbox": "DEFAULT"
                  }
                }
              ]
            }
        """.trimIndent()
        val decodedRaw = SandboxConfigBackupCodec.decodeAndNormalize(rawWithCreds).getOrThrow()
        val greenPolicy = decodedRaw.backup.policies.single()
        assertNull(greenPolicy.proxy)
        assertTrue(greenPolicy.requireAuth)
        assertEquals(1, decodedRaw.backup.domainRules.size)
        assertEquals("*.example.com", decodedRaw.backup.domainRules.single().hostPattern)
        assertEquals(1, decodedRaw.skippedRules)
    }

    @Test
    fun decodeAndNormalize_capsCustomProfilesAt64AndDomainRulesAt500() {
        val profiles = (1..70).map { idx ->
            CustomSandboxProfile(
                profileId = "profile.work-$idx",
                displayName = "Work $idx",
                colorHex = "#007fef",
            )
        }
        val rules = (1..510).map { idx ->
            SandboxDomainRule(
                hostPattern = "site$idx.example.com",
                sandboxId = when (idx % 6) {
                    0 -> SandboxId.BuiltIn(Sandbox.RED)
                    1 -> SandboxId.BuiltIn(Sandbox.GREEN)
                    2 -> SandboxId.BuiltIn(Sandbox.BLUE)
                    3 -> SandboxId.BuiltIn(Sandbox.PURPLE)
                    4 -> SandboxId.BuiltIn(Sandbox.ORANGE)
                    else -> SandboxId.BuiltIn(Sandbox.TEAL)
                },
            )
        }

        val parsed = SandboxConfigBackupCodec.decodeAndNormalize(
            SandboxConfigBackupCodec.encode(
                SandboxConfigBackup(
                    customProfiles = profiles,
                    domainRules = rules,
                ),
            ),
        ).getOrThrow()

        assertEquals(SandboxId.MAX_CUSTOM_PROFILES, parsed.backup.customProfiles.size)
        assertEquals(6, parsed.skippedProfiles)
        assertEquals(SandboxDomainRule.MAX_DOMAIN_RULES, parsed.backup.domainRules.size)
        assertEquals(10, parsed.skippedRules)
    }

    @Test
    fun decodeAndNormalize_duplicateDomainRules_doNotConsumePerSandboxQuota() {
        val duplicateRules = (1..SandboxDomainRule.MAX_RULES_PER_SANDBOX).map {
            SandboxDomainRule(
                hostPattern = "dup.example.com",
                sandboxId = SandboxId.BuiltIn(Sandbox.RED),
            )
        }
        val uniqueRule = SandboxDomainRule(
            hostPattern = "unique.example.com",
            sandboxId = SandboxId.BuiltIn(Sandbox.RED),
        )
        val encoded = SandboxConfigBackupCodec.encode(
            SandboxConfigBackup(domainRules = duplicateRules + uniqueRule),
        )

        val parsed = SandboxConfigBackupCodec.decodeAndNormalize(encoded).getOrThrow()

        assertEquals(
            listOf("dup.example.com", "unique.example.com"),
            parsed.backup.domainRules.map { it.hostPattern },
        )
        assertEquals(SandboxDomainRule.MAX_RULES_PER_SANDBOX - 1, parsed.skippedRules)
    }

    @Test
    fun decodeAndNormalize_sandboxMetadataLabel_truncatesTo32Chars() {
        val encoded = SandboxConfigBackupCodec.encode(
            SandboxConfigBackup(
                sandboxMetadata = listOf(
                    ManifestScopedSandboxMetadata(Sandbox.RED, label = "A".repeat(36)),
                    ManifestScopedSandboxMetadata(Sandbox.GREEN, label = "  \u0007\n\t  "),
                    ManifestScopedSandboxMetadata(Sandbox.BLUE, label = "${"B".repeat(31)} CD"),
                ),
            ),
        )

        val parsed = SandboxConfigBackupCodec.decodeAndNormalize(encoded).getOrThrow()
        val byColor = parsed.backup.sandboxMetadata.associateBy { it.sandbox }

        assertEquals("A".repeat(32), byColor[Sandbox.RED]?.label)
        assertEquals(32, byColor[Sandbox.RED]?.label?.length)
        assertNull(byColor[Sandbox.GREEN]?.label)
        assertEquals("B".repeat(31), byColor[Sandbox.BLUE]?.label)
    }
}
