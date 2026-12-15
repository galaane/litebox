package ai.id.vasperalabs.litebox.core.webview

import ai.id.vasperalabs.litebox.core.model.CoreWebViewSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.litebox_core.resolveUserAgentWithMode

class UserAgentHeaderBuilderTest {
    private val builder = UserAgentHeaderBuilder(
        resolveUserAgent = ::resolveUserAgentWithMode,
    )

    @Test
    fun build_mobileDesktopAndCustomProfiles_mapsClientHintsAndOmitsSaveDataWhenFalse() {
        val mobile = builder.build(
            chromeMajorVersion = "134",
            settings = CoreWebViewSettings(
                userAgent = CoreWebViewSettings.USER_AGENT_MOBILE,
                saveData = false,
            ),
        )
        assertTrue(mobile.userAgentString.contains("Chrome/134.0.0.0 Mobile"))
        assertEquals("?1", mobile.requestHeaders["Sec-CH-UA-Mobile"])
        assertEquals("\"Android\"", mobile.requestHeaders["Sec-CH-UA-Platform"])
        assertTrue(mobile.requestHeaders["Sec-CH-UA"].orEmpty().contains("v=\"134\""))
        assertFalse(mobile.requestHeaders.containsKey("Save-Data"))
        assertNull(mobile.navigatorSyncScript)
        assertTrue(mobile.resolution.sendClientHints)

        val desktop = builder.build(
            chromeMajorVersion = "134",
            settings = CoreWebViewSettings(
                userAgent = CoreWebViewSettings.USER_AGENT_DESKTOP,
                saveData = false,
            ),
        )
        assertTrue(desktop.userAgentString.contains("X11; Linux x86_64"))
        assertEquals("?0", desktop.requestHeaders["Sec-CH-UA-Mobile"])
        assertEquals("\"Linux\"", desktop.requestHeaders["Sec-CH-UA-Platform"])
        assertTrue(desktop.requestHeaders["Sec-CH-UA"].orEmpty().contains("v=\"134\""))
        assertFalse(desktop.requestHeaders.containsKey("Save-Data"))
        assertNotNull(desktop.navigatorSyncScript)

        val customChromium = builder.build(
            chromeMajorVersion = "134",
            settings = CoreWebViewSettings(
                userAgent = "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36",
                saveData = false,
            ),
        )
        assertEquals(
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_7) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Safari/537.36",
            customChromium.userAgentString,
        )
        assertEquals("?0", customChromium.requestHeaders["Sec-CH-UA-Mobile"])
        assertEquals("\"macOS\"", customChromium.requestHeaders["Sec-CH-UA-Platform"])
        assertTrue(customChromium.requestHeaders["Sec-CH-UA"].orEmpty().contains("v=\"134\""))
        assertFalse(customChromium.requestHeaders.containsKey("Save-Data"))
        assertNotNull(customChromium.navigatorSyncScript)

        val customNonChromium = builder.build(
            chromeMajorVersion = "134",
            settings = CoreWebViewSettings(
                userAgent = "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_7) CustomBrowser/1.0",
                saveData = false,
            ),
        )
        assertEquals(
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_7) CustomBrowser/1.0",
            customNonChromium.userAgentString,
        )
        assertTrue(customNonChromium.requestHeaders.isEmpty())
        assertFalse(customNonChromium.resolution.sendClientHints)
        assertNotNull(customNonChromium.navigatorSyncScript)
    }

    @Test
    fun build_saveDataEnabled_addsSaveDataOnHeader() {
        val resolved = builder.build(
            chromeMajorVersion = "131",
            settings = CoreWebViewSettings(saveData = true),
        )
        assertEquals("on", resolved.requestHeaders["Save-Data"])
        assertEquals("?1", resolved.requestHeaders["Sec-CH-UA-Mobile"])
    }

    @Test
    fun build_supportsUserAgentMetadataTrue_omitsClientHintsButPreservesSaveData() {
        val withSaveData = builder.build(
            chromeMajorVersion = "135",
            settings = CoreWebViewSettings(
                userAgent = CoreWebViewSettings.USER_AGENT_MOBILE,
                saveData = true,
            ),
            supportsUserAgentMetadata = true,
        )
        assertEquals(mapOf("Save-Data" to "on"), withSaveData.requestHeaders)
        assertFalse(withSaveData.requestHeaders.containsKey("Sec-CH-UA"))
        assertFalse(withSaveData.requestHeaders.containsKey("Sec-CH-UA-Mobile"))
        assertFalse(withSaveData.requestHeaders.containsKey("Sec-CH-UA-Platform"))
        assertTrue(withSaveData.resolution.sendClientHints)
        assertNull(withSaveData.navigatorSyncScript)

        val desktopWithoutSaveData = builder.build(
            chromeMajorVersion = "135",
            settings = CoreWebViewSettings(
                userAgent = CoreWebViewSettings.USER_AGENT_DESKTOP,
                saveData = false,
            ),
            supportsUserAgentMetadata = true,
        )
        assertTrue(desktopWithoutSaveData.requestHeaders.isEmpty())
        assertTrue(desktopWithoutSaveData.resolution.sendClientHints)
        assertNotNull(desktopWithoutSaveData.navigatorSyncScript)
    }

    @Test
    fun build_supportsUserAgentMetadataFalse_emitsClientHintsForChromiumAndOmitsForNonChromium() {
        val chromiumDesktop = builder.build(
            chromeMajorVersion = "135",
            settings = CoreWebViewSettings(userAgent = CoreWebViewSettings.USER_AGENT_DESKTOP),
            supportsUserAgentMetadata = false,
        )
        assertEquals("?0", chromiumDesktop.requestHeaders["Sec-CH-UA-Mobile"])
        assertEquals("\"Linux\"", chromiumDesktop.requestHeaders["Sec-CH-UA-Platform"])
        assertTrue(chromiumDesktop.requestHeaders["Sec-CH-UA"].orEmpty().contains("v=\"135\""))

        val firefox = builder.build(
            chromeMajorVersion = "135",
            settings = CoreWebViewSettings(
                userAgent = "Mozilla/5.0 (X11; Linux x86_64; rv:136.0) Gecko/20100101 Firefox/136.0",
            ),
            supportsUserAgentMetadata = false,
        )
        assertTrue(firefox.requestHeaders.isEmpty())
        assertFalse(firefox.resolution.sendClientHints)
        assertNotNull(firefox.navigatorSyncScript)

        val safari = builder.build(
            chromeMajorVersion = "135",
            settings = CoreWebViewSettings(
                userAgent = "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_7_1) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.1 Safari/605.1.15",
            ),
            supportsUserAgentMetadata = false,
        )
        assertTrue(safari.requestHeaders.isEmpty())
        assertFalse(safari.resolution.sendClientHints)
        assertNotNull(safari.navigatorSyncScript)
    }

    @Test
    fun build_desktopModeTrueWithCustomMobileUa_producesDesktopChromeAndNavigatorSync() {
        val customMobileUa =
            "Mozilla/5.0 (Linux; Android 15; Pixel 9) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/134.0.0.0 Mobile Safari/537.36"
        val resolved = builder.build(
            chromeMajorVersion = "135",
            settings = CoreWebViewSettings(
                userAgent = customMobileUa,
                desktopMode = true,
            ),
            supportsUserAgentMetadata = false,
        )
        assertTrue(resolved.userAgentString.contains("X11; Linux x86_64"))
        assertTrue(resolved.userAgentString.contains("Chrome/135.0.0.0 Safari/537.36"))
        assertEquals("?0", resolved.requestHeaders["Sec-CH-UA-Mobile"])
        assertEquals("\"Linux\"", resolved.requestHeaders["Sec-CH-UA-Platform"])
        assertNotNull(resolved.navigatorSyncScript)

        val firefoxDesktop = "Mozilla/5.0 (X11; Linux x86_64; rv:136.0) Gecko/20100101 Firefox/136.0"
        val preservedFirefox = builder.build(
            chromeMajorVersion = "135",
            settings = CoreWebViewSettings(
                userAgent = firefoxDesktop,
                desktopMode = true,
            ),
            supportsUserAgentMetadata = false,
        )
        assertEquals(firefoxDesktop, preservedFirefox.userAgentString)
        assertTrue(preservedFirefox.requestHeaders.isEmpty())
        assertNotNull(preservedFirefox.navigatorSyncScript)
    }
}
