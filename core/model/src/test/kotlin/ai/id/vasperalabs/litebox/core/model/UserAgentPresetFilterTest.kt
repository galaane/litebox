package ai.id.vasperalabs.litebox.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UserAgentPresetFilterTest {
    private val androidChromeMobile = UserAgentPreset(
        id = 1L,
        title = "Chrome on Android (Mobile)",
        userAgent = "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.0.0 Mobile Safari/537.36",
        source = UserAgentSource.BUNDLED,
    )
    private val androidFirefox = UserAgentPreset(
        id = 2L,
        title = "Firefox on Android",
        userAgent = "Mozilla/5.0 (Android 14; Mobile; rv:136.0) Gecko/136.0 Firefox/136.0",
        source = UserAgentSource.BUNDLED,
    )
    private val iphoneSafari = UserAgentPreset(
        id = 3L,
        title = "Safari on iPhone",
        userAgent = "Mozilla/5.0 (iPhone; CPU iPhone OS 18_3 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.3 Mobile/15E148 Safari/604.1",
        source = UserAgentSource.BUNDLED,
    )
    private val ipodSafari = UserAgentPreset(
        id = 4L,
        title = "Safari on iPod",
        userAgent = "Mozilla/5.0 (iPod touch; CPU iPhone OS 15_0 like Mac OS X) AppleWebKit/605.1.15",
        source = UserAgentSource.USER,
    )
    private val linuxChrome = UserAgentPreset(
        id = 5L,
        title = "Chrome on Linux (Desktop)",
        userAgent = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.0.0 Safari/537.36",
        source = UserAgentSource.BUNDLED,
    )
    private val windowsChrome = UserAgentPreset(
        id = 6L,
        title = "Chrome on Windows",
        userAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.0.0 Safari/537.36",
        source = UserAgentSource.BUNDLED,
    )
    private val windowsEdge = UserAgentPreset(
        id = 7L,
        title = "Edge on Windows",
        userAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/136.0.0.0 Safari/537.36 Edg/136.0.0.0",
        source = UserAgentSource.BUNDLED,
    )
    private val linuxFirefox = UserAgentPreset(
        id = 8L,
        title = "Firefox on Linux (Desktop)",
        userAgent = "Mozilla/5.0 (X11; Linux x86_64; rv:136.0) Gecko/20100101 Firefox/136.0",
        source = UserAgentSource.BUNDLED,
    )
    private val macSafari = UserAgentPreset(
        id = 9L,
        title = "Safari on macOS (Desktop)",
        userAgent = "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_7_1) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.1 Safari/605.1.15",
        source = UserAgentSource.BUNDLED,
    )
    private val ipadSafari = UserAgentPreset(
        id = 10L,
        title = "Safari on iPad",
        userAgent = "Mozilla/5.0 (iPad; CPU OS 18_3 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.3 Mobile/15E148 Safari/604.1",
        source = UserAgentSource.BUNDLED,
    )
    private val customDesktop = UserAgentPreset(
        id = 11L,
        title = "My Custom Desktop",
        userAgent = "MyDesktopBrowser/1.0",
        source = UserAgentSource.USER,
    )

    @Test
    fun isMobileUserAgent_matchesMobileAndDesktopProfilesAccurately() {
        assertTrue(UserAgentPresetClassifier.isMobileUserAgent(androidChromeMobile.userAgent))
        assertTrue(UserAgentPresetClassifier.isMobileUserAgent(androidFirefox.userAgent))
        assertTrue(UserAgentPresetClassifier.isMobileUserAgent(iphoneSafari.userAgent))
        assertTrue(UserAgentPresetClassifier.isMobileUserAgent(ipodSafari.userAgent))

        assertFalse(UserAgentPresetClassifier.isMobileUserAgent(linuxChrome.userAgent))
        assertFalse(UserAgentPresetClassifier.isMobileUserAgent(windowsChrome.userAgent))
        assertFalse(UserAgentPresetClassifier.isMobileUserAgent(windowsEdge.userAgent))
        assertFalse(UserAgentPresetClassifier.isMobileUserAgent(linuxFirefox.userAgent))
        assertFalse(UserAgentPresetClassifier.isMobileUserAgent(macSafari.userAgent))
        assertFalse(UserAgentPresetClassifier.isMobileUserAgent(ipadSafari.userAgent))
        assertFalse(UserAgentPresetClassifier.isMobileUserAgent(customDesktop.userAgent))
    }

    @Test
    fun classifyCategory_returnsMobileOrDesktop() {
        assertEquals(UserAgentCategoryFilter.MOBILE, UserAgentPresetClassifier.classifyCategory(androidChromeMobile))
        assertEquals(UserAgentCategoryFilter.MOBILE, UserAgentPresetClassifier.classifyCategory(iphoneSafari))
        assertEquals(UserAgentCategoryFilter.DESKTOP, UserAgentPresetClassifier.classifyCategory(ipadSafari))
        assertEquals(UserAgentCategoryFilter.DESKTOP, UserAgentPresetClassifier.classifyCategory(customDesktop))
    }

    @Test
    fun filterPresets_appliesCategoryAndCaseInsensitiveQuery() {
        val allPresets = listOf(
            androidChromeMobile,
            androidFirefox,
            iphoneSafari,
            ipodSafari,
            linuxChrome,
            windowsChrome,
            windowsEdge,
            linuxFirefox,
            macSafari,
            ipadSafari,
            customDesktop,
        )

        assertEquals(allPresets, UserAgentPresetClassifier.filterPresets(allPresets, UserAgentCategoryFilter.ALL, ""))
        assertEquals(
            listOf(androidChromeMobile, androidFirefox, iphoneSafari, ipodSafari),
            UserAgentPresetClassifier.filterPresets(allPresets, UserAgentCategoryFilter.MOBILE, "   "),
        )
        assertEquals(
            listOf(linuxChrome, windowsChrome, windowsEdge, linuxFirefox, macSafari, ipadSafari, customDesktop),
            UserAgentPresetClassifier.filterPresets(allPresets, UserAgentCategoryFilter.DESKTOP, ""),
        )
        assertEquals(
            listOf(ipodSafari, customDesktop),
            UserAgentPresetClassifier.filterPresets(allPresets, UserAgentCategoryFilter.CUSTOM, ""),
        )

        // Query matches title case-insensitively within category
        assertEquals(
            listOf(androidFirefox),
            UserAgentPresetClassifier.filterPresets(allPresets, UserAgentCategoryFilter.MOBILE, " firefox "),
        )
        // Query matches userAgent substring case-insensitively
        assertEquals(
            listOf(windowsEdge),
            UserAgentPresetClassifier.filterPresets(allPresets, UserAgentCategoryFilter.DESKTOP, "edg/136"),
        )
        // Query combined with CUSTOM category
        assertEquals(
            listOf(customDesktop),
            UserAgentPresetClassifier.filterPresets(allPresets, UserAgentCategoryFilter.CUSTOM, "mydesktopbrowser"),
        )
    }
}
