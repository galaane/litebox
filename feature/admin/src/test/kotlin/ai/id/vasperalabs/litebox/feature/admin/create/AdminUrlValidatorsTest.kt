package ai.id.vasperalabs.litebox.feature.admin.create

import ai.id.vasperalabs.litebox.core.model.SandboxProfileValidator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AdminUrlValidatorsTest {
    @Test
    fun normalizeStartUrl_prependsHttpsForBareHostsAndAcceptsValidHttpAndHttps() {
        assertEquals(
            "https://example.com/news",
            AdminUrlValidators.normalizeStartUrl("example.com/news").getOrThrow(),
        )
        assertEquals(
            "https://example.com/news",
            AdminUrlValidators.normalizeStartUrl("  example.com/news  ").getOrThrow(),
        )
        assertEquals(
            "https://example.com/",
            AdminUrlValidators.normalizeStartUrl("example.com").getOrThrow(),
        )
        assertEquals(
            "http://127.0.0.1:8080/app",
            AdminUrlValidators.normalizeStartUrl("http://127.0.0.1:8080/app").getOrThrow(),
        )
        assertEquals(
            "http://[::1]:8080/app",
            AdminUrlValidators.normalizeStartUrl("http://[::1]:8080/app").getOrThrow(),
        )
        assertEquals(
            "https://[::1]:8443/app",
            AdminUrlValidators.normalizeStartUrl("[::1]:8443/app").getOrThrow(),
        )
        assertEquals(
            "https://localhost:8443/app",
            AdminUrlValidators.normalizeStartUrl("localhost:8443/app").getOrThrow(),
        )
        assertEquals(
            "https://example.com/Path",
            AdminUrlValidators.normalizeStartUrl("HTTPS://Example.COM/Path").getOrThrow(),
        )
    }

    @Test
    fun normalizeStartUrl_rejectsUnsafeSchemesControlCharsWhitespaceAndUserinfo() {
        val rejectedInputs = listOf(
            "",
            "   ",
            "javascript:alert(1)",
            "JAVASCRIPT:alert(1)",
            "file:///etc/passwd",
            "content://x",
            "data:text/html,hi",
            "mailto:user@example.com",
            "tel:+123456",
            "intent://scan/#Intent;end",
            "jar:https://example.com/",
            "about:blank",
            "ftp://example.com/archive.zip",
            "https://user:pass@example.com",
            "https://user@example.com",
            "https://@example.com",
            "https://example.com/line1\r\nline2",
            "https://example.com/\n",
            "https://example.com/path with space",
            "https://",
        )

        rejectedInputs.forEach { input ->
            assertTrue(
                "Expected '$input' to be rejected",
                AdminUrlValidators.normalizeStartUrl(input).isFailure,
            )
        }
    }

    @Test
    fun isAllowedHttpsOrLoopbackUrl_enforcesHttpsAndLoopbackHttpOnly() {
        assertTrue(AdminUrlValidators.isAllowedHttpsOrLoopbackUrl("https://example.com/a"))
        assertTrue(AdminUrlValidators.isAllowedHttpsOrLoopbackUrl("http://localhost/a"))
        assertTrue(AdminUrlValidators.isAllowedHttpsOrLoopbackUrl("http://127.0.0.1:8080/a"))
        assertTrue(AdminUrlValidators.isAllowedHttpsOrLoopbackUrl("http://[::1]:9000/a"))
        assertTrue(AdminUrlValidators.isAllowedHttpsOrLoopbackUrl("http://[0:0:0:0:0:0:0:1]:9000/a"))

        assertFalse(AdminUrlValidators.isAllowedHttpsOrLoopbackUrl("http://example.com/a"))
        assertFalse(AdminUrlValidators.isAllowedHttpsOrLoopbackUrl("http://192.168.1.1/a"))
        assertFalse(AdminUrlValidators.isAllowedHttpsOrLoopbackUrl(" https://example.com/a"))
        assertFalse(AdminUrlValidators.isAllowedHttpsOrLoopbackUrl("https://u:p@example.com/a"))
        assertFalse(AdminUrlValidators.isAllowedHttpsOrLoopbackUrl("ftp://localhost/a"))
        assertFalse(AdminUrlValidators.isAllowedHttpsOrLoopbackUrl("javascript:alert(1)"))
        assertFalse(AdminUrlValidators.isAllowedHttpsOrLoopbackUrl("jar:https://example.com/"))
    }

    @Test
    fun normalizeThemeColorHex_expandsRgbAndRejectsInvalidHex() {
        assertEquals("#AABBCC", AdminUrlValidators.normalizeThemeColorHex("#abc"))
        assertEquals("#007FEF", AdminUrlValidators.normalizeThemeColorHex("  #007fef  "))
        assertEquals("#FF00AA", AdminUrlValidators.normalizeThemeColorHex("#F0a"))

        assertNull(AdminUrlValidators.normalizeThemeColorHex(null))
        assertNull(AdminUrlValidators.normalizeThemeColorHex(""))
        assertNull(AdminUrlValidators.normalizeThemeColorHex("   "))
        assertNull(AdminUrlValidators.normalizeThemeColorHex("123456"))
        assertNull(AdminUrlValidators.normalizeThemeColorHex("#1234"))
        assertNull(AdminUrlValidators.normalizeThemeColorHex("#11223344"))
        assertNull(AdminUrlValidators.normalizeThemeColorHex("#ZZZZZZ"))
        assertNull(AdminUrlValidators.normalizeThemeColorHex("rgb(1, 2, 3)"))
    }

    @Test
    fun normalizeSearchQueryUrl_enforcesHttpsOrLoopbackAndPreservesPlaceholder() {
        assertEquals(
            "https://duckduckgo.com/?q=",
            AdminUrlValidators.normalizeSearchQueryUrl("  https://duckduckgo.com/?q=  ").getOrThrow(),
        )
        assertEquals(
            "https://site.test/search?q=%s",
            AdminUrlValidators.normalizeSearchQueryUrl("  https://site.test/search?q=%s  ").getOrThrow(),
        )
        assertEquals(
            "https://site.test/search?q=%s",
            AdminUrlValidators.normalizeSearchQueryUrl("site.test/search?q=%s").getOrThrow(),
        )
        assertEquals(
            "http://127.0.0.1:8080/search?q=%s",
            AdminUrlValidators.normalizeSearchQueryUrl("http://127.0.0.1:8080/search?q=%s").getOrThrow(),
        )
        assertEquals(
            "http://[::1]:9000/?q=",
            AdminUrlValidators.normalizeSearchQueryUrl("http://[::1]:9000/?q=").getOrThrow(),
        )

        assertTrue(AdminUrlValidators.normalizeSearchQueryUrl("http://example.com/?q=%s").isFailure)
        assertTrue(AdminUrlValidators.normalizeSearchQueryUrl("javascript:%s").isFailure)
        assertTrue(AdminUrlValidators.normalizeSearchQueryUrl("https://u:p@example.com/?q=%s").isFailure)
        assertTrue(AdminUrlValidators.normalizeSearchQueryUrl("https://%s.example.com/search?q=1").isFailure)
        assertTrue(AdminUrlValidators.normalizeSearchQueryUrl("https://example.%s/search").isFailure)
        assertTrue(AdminUrlValidators.normalizeSearchQueryUrl("https://example.com/\n?q=").isFailure)
        assertTrue(AdminUrlValidators.normalizeSearchQueryUrl("   ").isFailure)
    }

    @Test
    fun normalizeUrlTemplate_preservesAllowedPlaceholdersAndRejectsUnsafeSchemes() {
        assertEquals(
            "https://site.test/search?q=%s",
            AdminUrlValidators.normalizeUrlTemplate("  https://site.test/search?q=%s  ", setOf('s')).getOrThrow(),
        )
        assertEquals(
            "http://example.com/search?q=%s",
            AdminUrlValidators.normalizeUrlTemplate("http://example.com/search?q=%s", setOf('s')).getOrThrow(),
        )
        assertEquals(
            "https://example.com/search?q=%s&space=%20",
            AdminUrlValidators.normalizeUrlTemplate("example.com/search?q=%s&space=%20", setOf('s')).getOrThrow(),
        )
        assertEquals(
            "https://share.example/post?url=%u&title=%t&raw=%s",
            AdminUrlValidators.normalizeUrlTemplate(
                "https://share.example/post?url=%u&title=%t&raw=%s",
                setOf('s', 'u', 't'),
            ).getOrThrow(),
        )
        assertEquals(
            "http://share.example/post?u=%u&t=%t",
            AdminUrlValidators.normalizeUrlTemplate(
                "http://share.example/post?u=%u&t=%t",
                setOf('s', 'u', 't'),
            ).getOrThrow(),
        )
        assertEquals(
            "https://liteboxquerytoken0z.example.com/search?q=%s",
            AdminUrlValidators.normalizeUrlTemplate(
                "https://LITEBOXQUERYTOKEN0Z.example.com/search?q=%s",
                setOf('s'),
            ).getOrThrow(),
        )

        val rejectedTemplates = listOf(
            "",
            "   ",
            "%s",
            "%s://example.com/search",
            "https://%s.example.com/search?q=1",
            "https://example.%s/search",
            "https://%u.example.com/share",
            "https://user:%s@example.com/search",
            "https://user@example.com/share?u=%u",
            "https://example.com/search?q=%s\r\n",
            "https://example.com/search?q=%s bad",
            "javascript:%s",
            "content://ai.id.vasperalabs.litebox/%u",
            "file:///%s",
        )
        rejectedTemplates.forEach { input ->
            assertTrue(
                "Expected '$input' to be rejected",
                AdminUrlValidators.normalizeUrlTemplate(input, setOf('s', 'u', 't')).isFailure,
            )
        }
    }

    @Test
    fun normalizeUrl_ipv6BareHostNestedJarSchemeAndPlaceholderInHost_validatedSafely() {
        assertEquals(
            "https://[::1]:8443/app",
            AdminUrlValidators.normalizeStartUrl("[::1]:8443/app").getOrThrow(),
        )
        assertTrue(AdminUrlValidators.normalizeStartUrl("jar:https://example.com/").isFailure)
        assertFalse(AdminUrlValidators.isAllowedHttpsOrLoopbackUrl("jar:https://example.com/"))
        assertTrue(AdminUrlValidators.normalizeSearchQueryUrl("https://%s.example.com/?q=test").isFailure)
    }

    @Test
    fun normalizeTagName_and_normalizeSandboxLabel_enforceBoundsAndBlankHandling() {
        assertEquals(40, AdminUrlValidators.MAX_TAG_LENGTH)
        assertEquals(32, AdminUrlValidators.MAX_SANDBOX_LABEL_LENGTH)
        assertEquals(SandboxProfileValidator.MAX_SANDBOX_LABEL_LENGTH, AdminUrlValidators.MAX_SANDBOX_LABEL_LENGTH)

        assertEquals("News", AdminUrlValidators.normalizeTagName("  News  ").getOrThrow())
        assertEquals("T".repeat(40), AdminUrlValidators.normalizeTagName("T".repeat(40)).getOrThrow())
        assertTrue(AdminUrlValidators.normalizeTagName("").isFailure)
        assertTrue(AdminUrlValidators.normalizeTagName("   ").isFailure)
        assertTrue(AdminUrlValidators.normalizeTagName("T".repeat(41)).isFailure)
        assertTrue(AdminUrlValidators.normalizeTagName("Bad\u0007Tag").isFailure)

        assertNull(AdminUrlValidators.normalizeSandboxLabel("").getOrThrow())
        assertNull(AdminUrlValidators.normalizeSandboxLabel("   ").getOrThrow())
        assertEquals("Work", AdminUrlValidators.normalizeSandboxLabel("  Work  ").getOrThrow())
        assertEquals("S".repeat(32), AdminUrlValidators.normalizeSandboxLabel("S".repeat(32)).getOrThrow())
        assertTrue(AdminUrlValidators.normalizeSandboxLabel("S".repeat(33)).isFailure)
        assertTrue(AdminUrlValidators.normalizeSandboxLabel("Bad\nLabel").isFailure)
    }

    @Test
    fun canonicalCompareUrl_normalizesSchemeHostPortsAndEmptyPathSlash() {
        assertEquals(
            AdminUrlValidators.canonicalCompareUrl("https://Example.COM/"),
            AdminUrlValidators.canonicalCompareUrl("https://example.com"),
        )
        assertEquals(
            "https://example.com",
            AdminUrlValidators.canonicalCompareUrl("https://example.com:443/"),
        )
        assertEquals(
            "http://localhost",
            AdminUrlValidators.canonicalCompareUrl("http://LOCALHOST:80/"),
        )
        assertEquals(
            "https://example.com:8443/App",
            AdminUrlValidators.canonicalCompareUrl("https://Example.COM:8443/App"),
        )
        assertNotEquals(
            AdminUrlValidators.canonicalCompareUrl("https://example.com/news"),
            AdminUrlValidators.canonicalCompareUrl("https://example.com/news/"),
        )
    }
}
