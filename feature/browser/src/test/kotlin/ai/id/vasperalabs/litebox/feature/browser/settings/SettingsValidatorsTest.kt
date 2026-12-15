package ai.id.vasperalabs.litebox.feature.browser.settings

import ai.id.vasperalabs.litebox.core.model.BlockList
import ai.id.vasperalabs.litebox.core.model.BlockListSource
import ai.id.vasperalabs.litebox.core.model.Endpoint
import ai.id.vasperalabs.litebox.core.model.EndpointRole
import ai.id.vasperalabs.litebox.core.model.UserAgentPreset
import ai.id.vasperalabs.litebox.core.model.UserAgentSource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsValidatorsTest {
    @Test
    fun validateIdentity_validAndInvalidCases() {
        val validHttps = SettingsValidators.validateIdentity(
            name = "  News Reader  ",
            startUrl = "  https://news.example.com/start  ",
        )
        assertEquals(
            ValidationResult.Valid(
                ValidatedIdentity(
                    name = "News Reader",
                    startUrl = "https://news.example.com/start",
                ),
            ),
            validHttps,
        )

        val validMaxName = SettingsValidators.validateIdentity(
            name = "A".repeat(128),
            startUrl = "http://localhost:8080/app",
        )
        assertTrue(validMaxName is ValidationResult.Valid)

        assertEquals(
            ValidationResult.Invalid(SettingsValidationError.NAME_BLANK),
            SettingsValidators.validateIdentity("   ", "https://example.com"),
        )
        assertEquals(
            ValidationResult.Invalid(SettingsValidationError.NAME_TOO_LONG),
            SettingsValidators.validateIdentity("A".repeat(129), "https://example.com"),
        )
        assertEquals(
            ValidationResult.Invalid(SettingsValidationError.URL_INVALID),
            SettingsValidators.validateIdentity("App", ""),
        )
        assertEquals(
            ValidationResult.Invalid(SettingsValidationError.URL_INVALID),
            SettingsValidators.validateIdentity("App", "javascript:alert(1)"),
        )
        assertEquals(
            ValidationResult.Invalid(SettingsValidationError.URL_INVALID),
            SettingsValidators.validateIdentity("App", "https://user:pass@example.com/"),
        )
        assertEquals(
            ValidationResult.Invalid(SettingsValidationError.URL_INVALID),
            SettingsValidators.validateIdentity("App", "https://example.com/path with spaces"),
        )
    }

    @Test
    fun validateThemeHex_opaqueRgbAndRrggbb_normalizesUppercaseAndRejectsAlpha() {
        assertEquals(
            ValidationResult.Valid("#AABBCC"),
            SettingsValidators.validateThemeHex("#abc"),
        )
        assertEquals(
            ValidationResult.Valid("#007FEF"),
            SettingsValidators.validateThemeHex("  #007fef  "),
        )
        assertEquals(
            ValidationResult.Valid("#FF00AA"),
            SettingsValidators.validateThemeHex("#F0a"),
        )

        assertEquals(
            ValidationResult.Invalid(SettingsValidationError.THEME_HEX_INVALID),
            SettingsValidators.validateThemeHex("#11223344"),
        )
        assertEquals(
            ValidationResult.Invalid(SettingsValidationError.THEME_HEX_INVALID),
            SettingsValidators.validateThemeHex("#1234"),
        )
        assertEquals(
            ValidationResult.Invalid(SettingsValidationError.THEME_HEX_INVALID),
            SettingsValidators.validateThemeHex("123456"),
        )
        assertEquals(
            ValidationResult.Invalid(SettingsValidationError.THEME_HEX_INVALID),
            SettingsValidators.validateThemeHex("#ZZZZZZ"),
        )
        assertEquals(
            ValidationResult.Invalid(SettingsValidationError.THEME_HEX_INVALID),
            SettingsValidators.validateThemeHex(""),
        )
    }

    @Test
    fun validateEndpoint_enforcesRoleUrlRulesTemplatesSelectorsAndDuplicates() {
        val existing = listOf(
            Endpoint(
                id = 10L,
                liteAppKey = "app-1",
                role = EndpointRole.FEED,
                url = "https://existing.example/rss.xml",
                name = "Existing Feed",
            ),
            Endpoint(
                id = 20L,
                liteAppKey = "app-1",
                role = EndpointRole.MONITOR,
                url = "http://localhost/mon",
                name = "Local Monitor",
                selector = ".item",
            ),
        )

        // SEARCH & SHARE templates
        assertEquals(
            ValidationResult.Valid(
                ValidatedEndpoint(
                    name = "Site Search",
                    url = "https://site.test/search?q=%s",
                    selector = null,
                ),
            ),
            SettingsValidators.validateEndpoint(
                role = EndpointRole.SEARCH,
                name = "  Site Search  ",
                rawUrl = "  https://site.test/search?q=%s  ",
                selector = ".ignored",
                existingEndpoints = existing,
                editingId = null,
            ),
        )
        assertEquals(
            ValidationResult.Valid(
                ValidatedEndpoint(
                    name = "Share Target",
                    url = "https://share.test/?u=%u&t=%t",
                    selector = null,
                ),
            ),
            SettingsValidators.validateEndpoint(
                role = EndpointRole.SHARE,
                name = "Share Target",
                rawUrl = "https://share.test/?u=%u&t=%t",
                selector = null,
                existingEndpoints = existing,
                editingId = null,
            ),
        )
        assertEquals(
            ValidationResult.Invalid(SettingsValidationError.URL_INVALID),
            SettingsValidators.validateEndpoint(
                role = EndpointRole.SEARCH,
                name = "Bad JS",
                rawUrl = "javascript:%s",
                selector = null,
                existingEndpoints = existing,
                editingId = null,
            ),
        )
        assertEquals(
            ValidationResult.Invalid(SettingsValidationError.URL_INVALID),
            SettingsValidators.validateEndpoint(
                role = EndpointRole.SEARCH,
                name = "Bad Userinfo",
                rawUrl = "https://u:p@site.test/?q=%s",
                selector = null,
                existingEndpoints = existing,
                editingId = null,
            ),
        )

        // FEED & MONITOR HTTPS / loopback rules
        assertEquals(
            ValidationResult.Invalid(SettingsValidationError.URL_REQUIRES_HTTPS_OR_LOOPBACK),
            SettingsValidators.validateEndpoint(
                role = EndpointRole.FEED,
                name = "Cleartext Remote",
                rawUrl = "http://example.com/feed.xml",
                selector = null,
                existingEndpoints = existing,
                editingId = null,
            ),
        )
        assertEquals(
            ValidationResult.Invalid(SettingsValidationError.URL_REQUIRES_HTTPS_OR_LOOPBACK),
            SettingsValidators.validateEndpoint(
                role = EndpointRole.MONITOR,
                name = "Cleartext Remote Monitor",
                rawUrl = "http://example.com/news",
                selector = ".news",
                existingEndpoints = existing,
                editingId = null,
            ),
        )
        assertTrue(
            SettingsValidators.validateEndpoint(
                role = EndpointRole.FEED,
                name = "Loopback IPv4",
                rawUrl = "http://127.0.0.1:8080/feed.xml",
                selector = null,
                existingEndpoints = existing,
                editingId = null,
            ) is ValidationResult.Valid,
        )
        assertTrue(
            SettingsValidators.validateEndpoint(
                role = EndpointRole.MONITOR,
                name = "Loopback Host",
                rawUrl = "http://localhost/new-mon",
                selector = "   ",
                existingEndpoints = existing,
                editingId = null,
            ) == ValidationResult.Valid(
                ValidatedEndpoint(
                    name = "Loopback Host",
                    url = "http://localhost/new-mon",
                    selector = null,
                ),
            ),
        )
        assertTrue(
            SettingsValidators.validateEndpoint(
                role = EndpointRole.FEED,
                name = "Loopback IPv6",
                rawUrl = "http://[::1]:9000/feed",
                selector = null,
                existingEndpoints = existing,
                editingId = null,
            ) is ValidationResult.Valid,
        )

        // BOOKMARK allows cleartext HTTP navigable URLs and ignores selector
        assertEquals(
            ValidationResult.Valid(
                ValidatedEndpoint(
                    name = "HTTP Bookmark",
                    url = "http://example.com/docs",
                    selector = null,
                ),
            ),
            SettingsValidators.validateEndpoint(
                role = EndpointRole.BOOKMARK,
                name = "HTTP Bookmark",
                rawUrl = "http://example.com/docs",
                selector = ".ignored",
                existingEndpoints = existing,
                editingId = null,
            ),
        )

        // MONITOR selector length limit (256)
        assertEquals(
            ValidationResult.Invalid(SettingsValidationError.SELECTOR_TOO_LONG),
            SettingsValidators.validateEndpoint(
                role = EndpointRole.MONITOR,
                name = "Long Selector",
                rawUrl = "https://example.com/page",
                selector = "a".repeat(257),
                existingEndpoints = existing,
                editingId = null,
            ),
        )
        assertEquals(
            ValidationResult.Valid(
                ValidatedEndpoint(
                    name = "Exact 256 Selector",
                    url = "https://example.com/page",
                    selector = "a".repeat(256),
                ),
            ),
            SettingsValidators.validateEndpoint(
                role = EndpointRole.MONITOR,
                name = "Exact 256 Selector",
                rawUrl = "https://example.com/page",
                selector = " " + "a".repeat(256) + " ",
                existingEndpoints = existing,
                editingId = null,
            ),
        )

        // Duplicate check with editingId
        assertEquals(
            ValidationResult.Invalid(SettingsValidationError.ENDPOINT_DUPLICATE),
            SettingsValidators.validateEndpoint(
                role = EndpointRole.FEED,
                name = "Dup Feed",
                rawUrl = "https://existing.example/rss.xml",
                selector = null,
                existingEndpoints = existing,
                editingId = null,
            ),
        )
        assertEquals(
            ValidationResult.Invalid(SettingsValidationError.ENDPOINT_DUPLICATE),
            SettingsValidators.validateEndpoint(
                role = EndpointRole.FEED,
                name = "Dup Feed Different ID",
                rawUrl = "https://existing.example/rss.xml",
                selector = null,
                existingEndpoints = existing,
                editingId = 99L,
            ),
        )
        assertEquals(
            ValidationResult.Valid(
                ValidatedEndpoint(
                    name = "Renamed Existing Feed",
                    url = "https://existing.example/rss.xml",
                    selector = null,
                ),
            ),
            SettingsValidators.validateEndpoint(
                role = EndpointRole.FEED,
                name = "Renamed Existing Feed",
                rawUrl = "https://existing.example/rss.xml",
                selector = null,
                existingEndpoints = existing,
                editingId = 10L,
            ),
        )
        assertTrue(
            SettingsValidators.validateEndpoint(
                role = EndpointRole.BOOKMARK,
                name = "Same URL Different Role",
                rawUrl = "https://existing.example/rss.xml",
                selector = null,
                existingEndpoints = existing,
                editingId = null,
            ) is ValidationResult.Valid,
        )
    }

    @Test
    fun validateBlockListUserAgentAndTag_enforcesHttpsSanitizesCrlfAndGuardsDuplicates() {
        assertTrue(SettingsValidators.isAllowedHttpsOrLoopbackUrl("https://example.com/a"))
        assertTrue(SettingsValidators.isAllowedHttpsOrLoopbackUrl("http://localhost/a"))
        assertTrue(SettingsValidators.isAllowedHttpsOrLoopbackUrl("http://127.0.0.1:8080/a"))
        assertTrue(SettingsValidators.isAllowedHttpsOrLoopbackUrl("http://[::1]:9000/a"))
        assertFalse(SettingsValidators.isAllowedHttpsOrLoopbackUrl("http://example.com/a"))
        assertFalse(SettingsValidators.isAllowedHttpsOrLoopbackUrl(" https://example.com/a"))
        assertFalse(SettingsValidators.isAllowedHttpsOrLoopbackUrl("https://u:p@example.com/a"))

        val existingLists = listOf(
            BlockList(
                id = 1L,
                name = "Bundled",
                sourceUrl = "https://filters.example/bundled.txt",
                source = BlockListSource.BUNDLED,
            ),
        )
        assertEquals(
            ValidationResult.Valid(
                ValidatedBlockList(
                    name = "custom.example",
                    sourceUrl = "https://custom.example/hosts.txt",
                ),
            ),
            SettingsValidators.validateBlockList(
                name = "   ",
                rawUrl = "  https://custom.example/hosts.txt  ",
                existingLists = existingLists,
            ),
        )
        assertEquals(
            ValidationResult.Invalid(SettingsValidationError.URL_REQUIRES_HTTPS_OR_LOOPBACK),
            SettingsValidators.validateBlockList(
                name = "Remote HTTP",
                rawUrl = "http://custom.example/hosts.txt",
                existingLists = existingLists,
            ),
        )
        assertEquals(
            ValidationResult.Invalid(SettingsValidationError.BLOCKLIST_DUPLICATE),
            SettingsValidators.validateBlockList(
                name = "Duplicate",
                rawUrl = "https://filters.example/bundled.txt",
                existingLists = existingLists,
            ),
        )

        val existingPresets = listOf(
            UserAgentPreset(
                id = 5L,
                userAgent = "Mozilla/5.0 Custom",
                title = "Custom",
                source = UserAgentSource.USER,
            ),
        )
        assertEquals(
            ValidationResult.Valid(
                ValidatedUserAgentPreset(
                    title = "My Browser",
                    userAgent = "Mozilla/5.0 X-Test: 1",
                ),
            ),
            SettingsValidators.validateUserAgentPreset(
                title = "  My\r\nBrowser  ",
                userAgent = "Mozilla/5.0\r\nX-Test: 1",
                existingPresets = existingPresets,
                editingId = null,
            ),
        )
        assertEquals(
            ValidationResult.Valid(
                ValidatedUserAgentPreset(
                    title = "Tab Title",
                    userAgent = "Agent 1.0",
                ),
            ),
            SettingsValidators.validateUserAgentPreset(
                title = "  Tab\tTitle  ",
                userAgent = "Agent\t1.0",
                existingPresets = existingPresets,
                editingId = null,
            ),
        )
        assertEquals(
            ValidationResult.Invalid(SettingsValidationError.USER_AGENT_BLANK),
            SettingsValidators.validateUserAgentPreset(
                title = "Control Only",
                userAgent = "\t\u0007\u001F",
                existingPresets = existingPresets,
                editingId = null,
            ),
        )
        assertEquals(
            ValidationResult.Invalid(SettingsValidationError.USER_AGENT_DUPLICATE),
            SettingsValidators.validateUserAgentPreset(
                title = "Other",
                userAgent = "Mozilla/5.0 Custom",
                existingPresets = existingPresets,
                editingId = 99L,
            ),
        )
        assertEquals(
            ValidationResult.Valid(
                ValidatedUserAgentPreset(
                    title = "Renamed",
                    userAgent = "Mozilla/5.0 Custom",
                ),
            ),
            SettingsValidators.validateUserAgentPreset(
                title = "Renamed",
                userAgent = "Mozilla/5.0 Custom",
                existingPresets = existingPresets,
                editingId = 5L,
            ),
        )

        assertEquals(
            ValidationResult.Valid("News"),
            SettingsValidators.validateTagName("  News  "),
        )
        assertEquals(
            ValidationResult.Valid("T".repeat(64)),
            SettingsValidators.validateTagName("T".repeat(64)),
        )
        assertEquals(
            ValidationResult.Invalid(SettingsValidationError.TAG_BLANK),
            SettingsValidators.validateTagName("   "),
        )
        assertEquals(
            ValidationResult.Invalid(SettingsValidationError.TAG_TOO_LONG),
            SettingsValidators.validateTagName("T".repeat(65)),
        )
        assertEquals(
            ValidationResult.Invalid(SettingsValidationError.TAG_CONTROL_CHARS),
            SettingsValidators.validateTagName("Bad\u0007Tag"),
        )
    }
}
