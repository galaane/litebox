package ai.id.vasperalabs.litebox.core.webview

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.litebox_core.resolveUserAgentWithMode

class JsInjectionScriptsTest {
    @Test
    fun wrapIife_wrapsBodySafely() {
        assertEquals("(function(){alert(1);\n})();", JsInjectionScripts.wrapIife("alert(1);"))
    }

    @Test
    fun wrapIife_trailingSingleLineComment_doesNotCommentOutClosingWrapper() {
        val wrapped = JsInjectionScripts.wrapIife("window.x = 1;\n// trailing comment")
        val lastLine = wrapped.lines().last()
        assertEquals("})();", lastLine)
        assertFalse(lastLine.startsWith("//"))
        assertEquals(
            JsInjectionScripts.wrapIife(JsInjectionScripts.CLIPBOARD_POLYFILL_JS),
            JsInjectionScripts.CLIPBOARD_POLYFILL_IIFE_JS,
        )
        assertEquals(
            JsInjectionScripts.wrapIife(JsInjectionScripts.WINDOW_PRINT_POLYFILL_JS),
            JsInjectionScripts.WINDOW_PRINT_POLYFILL_IIFE_JS,
        )
        assertEquals(
            JsInjectionScripts.wrapIife(JsInjectionScripts.PAGE_SOURCE_SCRIPT_JS),
            JsInjectionScripts.PAGE_SOURCE_SCRIPT_IIFE_JS,
        )
    }

    @Test
    fun quoteJsString_specialAndControlCharacters_escapesRfc8259() {
        val raw = "a\\b\"c'd\ne\rf\u0000g<script></script>\uD83D\uDE00"
        val quoted = JsInjectionScripts.quoteJsString(raw)

        assertTrue(quoted.startsWith("\"") && quoted.endsWith("\""))
        assertTrue(quoted.contains("\\\\"))
        assertTrue(quoted.contains("\\\""))
        assertTrue(quoted.contains("\\n"))
        assertTrue(quoted.contains("\\r"))
        assertTrue(quoted.contains("\\u0000"))
        assertTrue(quoted.contains("\\u003Cscript\\u003E\\u003C/script\\u003E"))
        assertTrue(quoted.contains("\uD83D\uDE00"))
        val inner = quoted.substring(1, quoted.length - 1)
        assertFalse("Raw single quote should be escaped", inner.contains("'"))
        assertFalse("Raw '<' must not appear", inner.contains("<"))
        assertFalse("Raw '>' must not appear", inner.contains(">"))
        assertFalse("Raw newline must not appear", inner.contains("\n"))
        assertFalse("Raw CR must not appear", inner.contains("\r"))
        assertFalse("Raw NUL must not appear", inner.contains("\u0000"))
    }

    @Test
    fun buildBlobDownloadScript_validAndMaliciousBlobUrls_enforcesSchemeTokenIifeAndEscaping() {
        val validScript = JsInjectionScripts.buildBlobDownloadScript("blob:https://example.com/uuid", "tok-123")
        assertNotNull(validScript)
        assertTrue(validScript!!.startsWith("(function(){"))
        assertTrue(validScript.endsWith("})();"))
        assertTrue(validScript.contains("xhr.onerror"))
        assertTrue(validScript.contains("reader.onerror"))
        assertTrue(validScript.contains("this.status !== 200"))
        assertTrue(validScript.contains("window.blobdownloader.onReceiveBlobContents(blobUrl, reader.result, requestToken)"))
        assertTrue(validScript.contains("initiateBlobDownload(\"blob:https://example.com/uuid\", \"tok-123\")"))

        val breakoutPayload = "blob:https://example.com/');alert(1);//"
        val escapedScript = JsInjectionScripts.buildBlobDownloadScript(breakoutPayload, "tok'quote")
        assertNotNull(escapedScript)
        assertFalse(escapedScript!!.contains("');alert(1);//"))
        assertTrue(
            escapedScript.contains(
                "initiateBlobDownload(\"blob:https://example.com/\\u0027);alert(1);//\", \"tok\\u0027quote\")",
            ),
        )

        assertNull(JsInjectionScripts.buildBlobDownloadScript("https://evil", "tok-1"))
        assertNull(JsInjectionScripts.buildBlobDownloadScript("", "tok-1"))
        assertNull(JsInjectionScripts.buildBlobDownloadScript("blob:", "tok-1"))
        assertNull(JsInjectionScripts.buildBlobDownloadScript("javascript:alert(1)", "tok-1"))
        assertNull(JsInjectionScripts.buildBlobDownloadScript("blob:https://example.com/a\rb", "tok-1"))
        assertNull(JsInjectionScripts.buildBlobDownloadScript("blob:https://example.com/a\nb", "tok-1"))
        assertNull(JsInjectionScripts.buildBlobDownloadScript("blob:https://example.com/a\u0000b", "tok-1"))
        assertNull(JsInjectionScripts.buildBlobDownloadScript("blob:https://example.com/uuid", ""))
        assertNull(JsInjectionScripts.buildBlobDownloadScript("blob:https://example.com/uuid", "   "))
        assertNull(JsInjectionScripts.buildBlobDownloadScript("blob:https://example.com/uuid", "tok\n1"))
    }

    @Test
    fun extractChromeMajorVersion_validAndFallbackUa_extractsMajorOrDefault() {
        val androidUa =
            "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.6998.135 Mobile Safari/537.36"
        assertEquals("134", JsInjectionScripts.extractChromeMajorVersion(androidUa))
        assertEquals("131", JsInjectionScripts.extractChromeMajorVersion("Chrome/abc.0.0 Chrome/131"))
        assertEquals("135", JsInjectionScripts.extractChromeMajorVersion("Chrome/bad Chrome/135.0.0.0"))
        assertEquals("131", JsInjectionScripts.extractChromeMajorVersion(null))
        assertEquals("131", JsInjectionScripts.extractChromeMajorVersion("   "))
        assertEquals("131", JsInjectionScripts.extractChromeMajorVersion("Mozilla/5.0 (Android 14; Mobile) Firefox/130.0"))
    }

    @Test
    fun buildNavigatorSyncScript_defaultMobileReturnsNull_desktopAndNonChromiumGenerateSafeScripts() {
        val mobile = resolveUserAgentWithMode("135", "mobile", false)
        assertNull(JsInjectionScripts.buildNavigatorSyncScript(mobile))

        val androidPreset = resolveUserAgentWithMode(
            "135",
            "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/{CHROME_MAJOR}.0.0.0 Mobile Safari/537.36",
            false,
        )
        assertNull(JsInjectionScripts.buildNavigatorSyncScript(androidPreset))

        val desktop = resolveUserAgentWithMode("135", "desktop", false)
        val desktopJs = JsInjectionScripts.buildNavigatorSyncScript(desktop)
        assertNotNull(desktopJs)
        assertTrue(desktopJs!!.contains("Navigator.prototype"))
        assertTrue(desktopJs.contains("\"Linux x86_64\""))
        assertTrue(desktopJs.contains("\"Google Inc.\""))
        assertTrue(desktopJs.contains("maxTouchPoints"))
        assertTrue(desktopJs.contains("return 0"))
        assertFalse(desktopJs.contains("userAgentData"))

        val firefox = resolveUserAgentWithMode(
            "135",
            "Mozilla/5.0 (X11; Linux x86_64; rv:136.0) Gecko/20100101 Firefox/136.0",
            false,
        )
        val ffJs = JsInjectionScripts.buildNavigatorSyncScript(firefox)!!
        assertTrue(ffJs.contains("delete proto.userAgentData"))
        assertTrue(ffJs.contains("return undefined"))
        assertTrue(ffJs.contains("return \"\"")) // empty vendor for Firefox

        val safari = resolveUserAgentWithMode(
            "135",
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_7_1) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.1 Safari/605.1.15",
            false,
        )
        val safariJs = JsInjectionScripts.buildNavigatorSyncScript(safari)!!
        assertTrue(safariJs.contains("\"MacIntel\""))
        assertTrue(safariJs.contains("\"Apple Computer, Inc.\""))
        assertTrue(safariJs.contains("delete proto.userAgentData"))
        assertTrue(safariJs.contains("return undefined"))

        val unknownBot = resolveUserAgentWithMode("135", "MyCustomBot/1.0", false)
        val botJs = JsInjectionScripts.buildNavigatorSyncScript(unknownBot)!!
        assertFalse(botJs.contains("\"platform\""))
        assertTrue(botJs.contains("\"vendor\""))
        assertTrue(botJs.contains("delete proto.userAgentData"))

        // Escaping guard against hostile platform/vendor strings
        val hostile = firefox.copy(
            jsPlatform = "Win32';alert(1);//</script>",
            jsVendor = "Bad\"Vendor</script>",
        )
        val hostileJs = JsInjectionScripts.buildNavigatorSyncScript(hostile)!!
        assertFalse(hostileJs.contains("';alert(1)"))
        assertFalse(hostileJs.contains("</script>"))
        assertFalse(hostileJs.contains("<"))
        assertTrue(hostileJs.contains("\\u0027"))
        assertTrue(hostileJs.contains("\\u003C"))
    }
}
