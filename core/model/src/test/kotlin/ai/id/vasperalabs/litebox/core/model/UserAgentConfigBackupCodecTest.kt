package ai.id.vasperalabs.litebox.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class UserAgentConfigBackupCodecTest {
    @Test
    fun encodeAndDecode_roundTripsAllFieldsAndSetsSchemaVersion1() {
        val backup = UserAgentConfigBackup(
            exportedAtMs = 1_733_900_000_000L,
            defaultUserAgent = "CustomDefault/1.0",
            defaultDesktopMode = true,
            oauthUaCompatEnabled = false,
            customPresets = listOf(
                BundledUserAgentItem(title = "Preset One", userAgent = "PresetUA/1.0"),
            ),
            domainRules = listOf(
                DomainUserAgentRule(
                    hostPattern = "*.reddit.com",
                    userAgent = "RedditUA/1.0",
                    enabled = false,
                ),
            ),
        )

        val encoded = UserAgentConfigBackupCodec.encode(backup)
        assertTrue(encoded.contains("\"schema_version\": 1"))
        assertTrue(encoded.contains("\"exported_at_ms\": 1733900000000"))
        assertTrue(encoded.contains("\"default_user_agent\": \"CustomDefault/1.0\""))
        assertTrue(encoded.contains("\"default_desktop_mode\": true"))
        assertTrue(encoded.contains("\"oauth_ua_compat_enabled\": false"))

        val parsed = UserAgentConfigBackupCodec.decodeAndNormalize(encoded).getOrThrow()
        assertEquals(backup, parsed.backup)
        assertEquals(0, parsed.skippedPresets)
        assertEquals(0, parsed.skippedRules)
    }

    @Test
    fun decodeAndNormalize_rejectsOversizedInvalidJsonAndInvalidSchemaVersion() {
        val oversized = "{\"schema_version\":1,\"pad\":\"${"x".repeat(UserAgentConfigBackup.MAX_BACKUP_BYTES)}\"}"
        assertTrue(oversized.toByteArray(Charsets.UTF_8).size > UserAgentConfigBackup.MAX_BACKUP_BYTES)
        assertTrue(UserAgentConfigBackupCodec.decodeAndNormalize(oversized).isFailure)

        // Multi-byte UTF-8 character count below limit, but UTF-8 byte count above 1 MiB
        val multiBytePad = "\u00E9".repeat(600_000) // 600k chars, 1.2M UTF-8 bytes
        assertTrue(multiBytePad.length < UserAgentConfigBackup.MAX_BACKUP_BYTES)
        val multiByteOversized = "{\"schema_version\":1,\"pad\":\"$multiBytePad\"}"
        assertTrue(UserAgentConfigBackupCodec.decodeAndNormalize(multiByteOversized).isFailure)

        assertTrue(UserAgentConfigBackupCodec.decodeAndNormalize("").isFailure)
        assertTrue(UserAgentConfigBackupCodec.decodeAndNormalize("{not-json").isFailure)
        assertTrue(UserAgentConfigBackupCodec.decodeAndNormalize("[1,2,3]").isFailure)
        assertTrue(UserAgentConfigBackupCodec.decodeAndNormalize("{}").isFailure)
        assertTrue(UserAgentConfigBackupCodec.decodeAndNormalize("""{"schema_version":null}""").isFailure)
        assertTrue(UserAgentConfigBackupCodec.decodeAndNormalize("""{"schema_version":"1"}""").isFailure)
        assertTrue(UserAgentConfigBackupCodec.decodeAndNormalize("""{"schema_version":2}""").isFailure)
        assertTrue(UserAgentConfigBackupCodec.decodeAndNormalize("""{"schema_version":0}""").isFailure)

        val minimal = UserAgentConfigBackupCodec.decodeAndNormalize("""{"schema_version":1}""").getOrThrow()
        assertEquals(UserAgentConfigBackup(), minimal.backup)
        assertEquals(0, minimal.skippedPresets)
        assertEquals(0, minimal.skippedRules)
    }

    @Test
    fun decodeAndNormalize_skipsMalformedArrayItemsWithoutFailingBackup() {
        val raw = """
            {
              "schema_version": 1,
              "custom_presets": [
                {"title": "Missing UA"},
                {"title": "Good Preset", "user_agent": "GoodUA/1.0"}
              ],
              "domain_rules": [
                {"host_pattern": "missing-ua.example.com"},
                {"host_pattern": "example.com", "user_agent": "ExampleUA/1.0"}
              ]
            }
        """.trimIndent()

        val parsed = UserAgentConfigBackupCodec.decodeAndNormalize(raw).getOrThrow()
        assertEquals(1, parsed.backup.customPresets.size)
        assertEquals(BundledUserAgentItem("Good Preset", "GoodUA/1.0"), parsed.backup.customPresets.single())
        assertEquals(1, parsed.skippedPresets)
        assertEquals(1, parsed.backup.domainRules.size)
        assertEquals(DomainUserAgentRule("example.com", "ExampleUA/1.0"), parsed.backup.domainRules.single())
        assertEquals(1, parsed.skippedRules)
    }

    @Test
    fun decodeAndNormalize_normalizesValidItemsSkipsInvalidAndCapsAt200() {
        val tooLongUa = "U".repeat(DomainUserAgentRuleValidator.MAX_USER_AGENT_LENGTH + 1)
        val validPresets = (1..205).map { idx ->
            BundledUserAgentItem(title = "Preset $idx", userAgent = "Agent/$idx")
        }
        val validRules = (1..205).map { idx ->
            DomainUserAgentRule(hostPattern = "site$idx.example.com", userAgent = "RuleAgent/$idx")
        }

        val payload = UserAgentConfigBackupCodec.encode(
            UserAgentConfigBackup(
                defaultUserAgent = "  \r\n  ",
                defaultDesktopMode = true,
                oauthUaCompatEnabled = true,
                customPresets = listOf(
                    BundledUserAgentItem(title = "  Clean\r\nTitle  ", userAgent = "  Clean\tUA/1.0  "),
                    BundledUserAgentItem(title = "   ", userAgent = "ValidUA/1.0"),
                    BundledUserAgentItem(title = "Blank UA", userAgent = "\r\n"),
                    BundledUserAgentItem(title = "Too Long UA", userAgent = tooLongUa),
                    BundledUserAgentItem(title = "Duplicate UA", userAgent = "Clean UA/1.0"),
                ) + validPresets,
                domainRules = listOf(
                    DomainUserAgentRule(hostPattern = " *.Reddit.COM. ", userAgent = " Reddit\r\nUA/1.0 "),
                    DomainUserAgentRule(hostPattern = "*.com", userAgent = "InvalidPattern/1.0"),
                    DomainUserAgentRule(hostPattern = "*.reddit.com", userAgent = "DuplicateHost/2.0"),
                    DomainUserAgentRule(hostPattern = "blank-ua.example.com", userAgent = "  "),
                ) + validRules,
            ),
        )

        val parsed = UserAgentConfigBackupCodec.decodeAndNormalize(payload).getOrThrow()

        assertEquals(CoreWebViewSettings.USER_AGENT_MOBILE, parsed.backup.defaultUserAgent)
        assertEquals(UserAgentConfigBackup.MAX_IMPORT_PRESETS, parsed.backup.customPresets.size)
        assertEquals(
            BundledUserAgentItem(title = "Clean Title", userAgent = "Clean UA/1.0"),
            parsed.backup.customPresets.first(),
        )
        // 4 invalid/duplicate presets + 6 beyond 200 cap (1 kept + 199 of 205 = 200) = 10 skipped
        assertEquals(10, parsed.skippedPresets)

        assertEquals(DomainUserAgentRuleValidator.MAX_RULES, parsed.backup.domainRules.size)
        assertEquals(
            DomainUserAgentRule(hostPattern = "*.reddit.com", userAgent = "Reddit UA/1.0", enabled = true),
            parsed.backup.domainRules.first(),
        )
        // 3 invalid/duplicate rules + 6 beyond 200 cap (1 kept + 199 of 205 = 200) = 9 skipped
        assertEquals(9, parsed.skippedRules)
    }
}
