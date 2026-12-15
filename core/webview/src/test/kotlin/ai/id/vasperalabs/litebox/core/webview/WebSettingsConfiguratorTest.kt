package ai.id.vasperalabs.litebox.core.webview

import androidx.webkit.UserAgentMetadata
import ai.id.vasperalabs.litebox.core.model.DayNightMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import uniffi.litebox_core.UserAgentBrandVersion
import uniffi.litebox_core.resolveUserAgentWithMode
import java.io.File

class WebSettingsConfiguratorTest {
    @get:Rule
    val tempFolder: TemporaryFolder = TemporaryFolder()

    @Test
    fun isWebContentDark_dayNightAndSystem_evaluatesAllCases() {
        assertFalse(WebSettingsConfigurator.isWebContentDark(DayNightMode.DAY, isSystemNightMode = false))
        assertFalse(WebSettingsConfigurator.isWebContentDark(DayNightMode.DAY, isSystemNightMode = true))

        assertTrue(WebSettingsConfigurator.isWebContentDark(DayNightMode.NIGHT, isSystemNightMode = false))
        assertTrue(WebSettingsConfigurator.isWebContentDark(DayNightMode.NIGHT, isSystemNightMode = true))

        assertFalse(WebSettingsConfigurator.isWebContentDark(DayNightMode.SYSTEM, isSystemNightMode = false))
        assertTrue(WebSettingsConfigurator.isWebContentDark(DayNightMode.SYSTEM, isSystemNightMode = true))
    }

    @Test
    fun computeDarkBackgroundColor_darkAndAllowDarkening_returnsBlackElseWhite() {
        assertEquals(
            -16777216,
            WebSettingsConfigurator.computeDarkBackgroundColor(
                isWebContentDark = true,
                allowDarkening = true,
            ),
        )
        assertEquals(
            -1,
            WebSettingsConfigurator.computeDarkBackgroundColor(
                isWebContentDark = true,
                allowDarkening = false,
            ),
        )
        assertEquals(
            -1,
            WebSettingsConfigurator.computeDarkBackgroundColor(
                isWebContentDark = false,
                allowDarkening = true,
            ),
        )
        assertEquals(
            -1,
            WebSettingsConfigurator.computeDarkBackgroundColor(
                isWebContentDark = false,
                allowDarkening = false,
            ),
        )
    }

    @Test
    fun shouldEnableMultipleWindows_blockPopupsAndSupportsPopupFlag_requiresBoth() {
        assertTrue(
            WebSettingsConfigurator.shouldEnableMultipleWindows(
                blockPopups = false,
                hasPopupSupport = true,
            ),
        )
        assertFalse(
            WebSettingsConfigurator.shouldEnableMultipleWindows(
                blockPopups = false,
                hasPopupSupport = false,
            ),
        )
        assertFalse(
            WebSettingsConfigurator.shouldEnableMultipleWindows(
                blockPopups = true,
                hasPopupSupport = true,
            ),
        )
        assertFalse(
            WebSettingsConfigurator.shouldEnableMultipleWindows(
                blockPopups = true,
                hasPopupSupport = false,
            ),
        )
    }

    @Test
    fun shouldUseTextAutosizing_only100UsesTextAutosizingAndZoomIsClamped() {
        assertTrue(WebSettingsConfigurator.shouldUseTextAutosizing(100))
        assertFalse(WebSettingsConfigurator.shouldUseTextAutosizing(50))
        assertFalse(WebSettingsConfigurator.shouldUseTextAutosizing(99))
        assertFalse(WebSettingsConfigurator.shouldUseTextAutosizing(125))
        assertFalse(WebSettingsConfigurator.shouldUseTextAutosizing(250))

        assertEquals(50, WebSettingsConfigurator.clampTextZoom(10))
        assertEquals(50, WebSettingsConfigurator.clampTextZoom(50))
        assertEquals(100, WebSettingsConfigurator.clampTextZoom(100))
        assertEquals(175, WebSettingsConfigurator.clampTextZoom(175))
        assertEquals(250, WebSettingsConfigurator.clampTextZoom(250))
        assertEquals(250, WebSettingsConfigurator.clampTextZoom(400))
    }

    @Test
    fun shouldReplaceFavicon_strictlyHigherWidthAndHeight_preservesLargerBitmap() {
        // Initial valid bitmap replaces missing favicon.
        assertTrue(WebSettingsConfigurator.shouldReplaceFavicon(0, 0, 32, 32))
        // Rejects empty/invalid candidate bitmaps.
        assertFalse(WebSettingsConfigurator.shouldReplaceFavicon(0, 0, 0, 32))
        assertFalse(WebSettingsConfigurator.shouldReplaceFavicon(32, 32, 64, 0))
        // Rejects equal or one-dimension-only larger bitmaps.
        assertFalse(WebSettingsConfigurator.shouldReplaceFavicon(64, 64, 64, 64))
        assertFalse(WebSettingsConfigurator.shouldReplaceFavicon(64, 64, 128, 64))
        assertFalse(WebSettingsConfigurator.shouldReplaceFavicon(64, 64, 64, 128))
        assertFalse(WebSettingsConfigurator.shouldReplaceFavicon(64, 64, 32, 32))
        // Accepts strictly higher width AND height.
        assertTrue(WebSettingsConfigurator.shouldReplaceFavicon(64, 64, 128, 128))
    }

    @Test
    fun resolveSafeIncognitoDir_validDataDir_resolvesStrictChildAppWebviewIncognito() {
        val dataDir = tempFolder.newFolder("app_data")
        val resolved = IncognitoDataCleaner.resolveSafeIncognitoDir(dataDir)

        assertEquals(dataDir.canonicalFile, resolved.parentFile)
        assertEquals("app_webview_incognito", resolved.name)
        assertEquals(File(dataDir.canonicalFile, "app_webview_incognito"), resolved)
    }

    @Test
    fun resolveInputLoadAction_urlAndHtml_usesInjectedBlockerAndNormalizer() {
        var blockerCalls = 0
        var capturedInput: String? = null
        var capturedTemplate: String? = null
        val fakeBlocker = {
            blockerCalls++
            null
        }
        val fakeNormalizer: (String, String, uniffi.litebox_core.ContentBlockerEngine?) -> String? =
            { input, template, blocker ->
                capturedInput = input
                capturedTemplate = template
                assertEquals(null, blocker)
                if (input == "reject") null else "https://$input"
            }

        assertEquals(
            CoreWebView.InputLoadAction.Ignore,
            CoreWebView.resolveInputLoadAction("   ", "https://duckduckgo.com/?q=%s", fakeNormalizer, fakeBlocker),
        )
        assertEquals(0, blockerCalls)

        val html = "  <html><body>Hello</body></html>"
        assertEquals(
            CoreWebView.InputLoadAction.LoadHtml(html),
            CoreWebView.resolveInputLoadAction(html, "https://duckduckgo.com/?q=%s", fakeNormalizer, fakeBlocker),
        )
        assertEquals(0, blockerCalls)

        assertEquals(
            CoreWebView.InputLoadAction.LoadUrl("https://example.com"),
            CoreWebView.resolveInputLoadAction(
                "  example.com  ",
                "https://duckduckgo.com/?q=%s",
                fakeNormalizer,
                fakeBlocker,
            ),
        )
        assertEquals(1, blockerCalls)
        assertEquals("example.com", capturedInput)
        assertEquals("https://duckduckgo.com/?q=%s", capturedTemplate)

        assertEquals(
            CoreWebView.InputLoadAction.Ignore,
            CoreWebView.resolveInputLoadAction(
                "reject",
                "https://duckduckgo.com/?q=%s",
                fakeNormalizer,
                fakeBlocker,
            ),
        )
        assertEquals(2, blockerCalls)
    }

    @Test
    fun resolveUserAgentMetadataAction_andSpec_enforcesOption1AAndOmitsBlankStrings() {
        val chromeMobile = resolveUserAgentWithMode("135", "mobile", false)
        assertEquals(
            UserAgentMetadataAction.APPLY_CHROMIUM_FULL,
            WebSettingsConfigurator.resolveUserAgentMetadataAction(chromeMobile, hasAppliedOverridePreviously = false),
        )
        val mobileSpec = WebSettingsConfigurator.buildUserAgentMetadataSpec(
            chromeMobile,
            UserAgentMetadataAction.APPLY_CHROMIUM_FULL,
        )!!
        assertEquals("Android", mobileSpec.platform)
        assertEquals("135.0.0.0", mobileSpec.fullVersion)
        assertNull(mobileSpec.platformVersion) // blank converted to null
        assertNull(mobileSpec.architecture)
        assertNull(mobileSpec.model)
        assertTrue(mobileSpec.isMobile)
        assertEquals(UserAgentMetadata.BITNESS_DEFAULT, mobileSpec.bitness)
        assertEquals(3, mobileSpec.brands.size)

        val chromeDesktop = resolveUserAgentWithMode("135", "desktop", false)
        assertEquals(
            UserAgentMetadataAction.APPLY_CHROMIUM_FULL,
            WebSettingsConfigurator.resolveUserAgentMetadataAction(chromeDesktop, hasAppliedOverridePreviously = false),
        )
        val desktopSpec = WebSettingsConfigurator.buildUserAgentMetadataSpec(
            chromeDesktop,
            UserAgentMetadataAction.APPLY_CHROMIUM_FULL,
        )!!
        assertEquals("Linux", desktopSpec.platform)
        assertEquals("6.6.0", desktopSpec.platformVersion)
        assertEquals("x86", desktopSpec.architecture)
        assertNull(desktopSpec.model)
        assertFalse(desktopSpec.isMobile)
        assertEquals(64, desktopSpec.bitness)

        val firefox = resolveUserAgentWithMode(
            "135",
            "Mozilla/5.0 (X11; Linux x86_64; rv:136.0) Gecko/20100101 Firefox/136.0",
            false,
        )
        // Cold-start non-Chromium skips setUserAgentMetadata entirely
        assertEquals(
            UserAgentMetadataAction.SKIP_COLD_START_NON_CHROMIUM,
            WebSettingsConfigurator.resolveUserAgentMetadataAction(firefox, hasAppliedOverridePreviously = false),
        )
        assertNull(
            WebSettingsConfigurator.buildUserAgentMetadataSpec(
                firefox,
                UserAgentMetadataAction.SKIP_COLD_START_NON_CHROMIUM,
            ),
        )
        // Dynamic Chromium -> Firefox switch aligns mobile=false & platform="Linux" without Chrome brands
        assertEquals(
            UserAgentMetadataAction.APPLY_ALIGNED_NON_CHROMIUM_FALLBACK,
            WebSettingsConfigurator.resolveUserAgentMetadataAction(firefox, hasAppliedOverridePreviously = true),
        )
        val ffFallbackSpec = WebSettingsConfigurator.buildUserAgentMetadataSpec(
            firefox,
            UserAgentMetadataAction.APPLY_ALIGNED_NON_CHROMIUM_FALLBACK,
        )!!
        assertTrue(ffFallbackSpec.brands.isEmpty())
        assertNull(ffFallbackSpec.fullVersion)
        assertEquals("Linux", ffFallbackSpec.platform)
        assertEquals("6.6.0", ffFallbackSpec.platformVersion)
        assertEquals("x86", ffFallbackSpec.architecture)
        assertNull(ffFallbackSpec.model)
        assertFalse(ffFallbackSpec.isMobile)
        assertEquals(64, ffFallbackSpec.bitness)

        // Review Focus #1: unknown bot UA on dynamic switch yields null platform & fullVersion (never "")
        val unknownBot = resolveUserAgentWithMode("135", "MyCustomBot/1.0", false)
        val botSpec = WebSettingsConfigurator.buildUserAgentMetadataSpec(
            unknownBot,
            UserAgentMetadataAction.APPLY_ALIGNED_NON_CHROMIUM_FALLBACK,
        )!!
        assertNull(botSpec.platform)
        assertNull(botSpec.fullVersion)
        assertNull(botSpec.platformVersion)
        assertNull(botSpec.architecture)
        assertNull(botSpec.model)
        assertFalse(botSpec.isMobile)
        assertEquals(UserAgentMetadata.BITNESS_DEFAULT, botSpec.bitness)
    }

    @Test
    fun buildPlatformUserAgentMetadata_handlesBlankAndFallbackSpecsWithoutThrowing() {
        val chromeMobile = resolveUserAgentWithMode("135", "mobile", false)
        val mobileSpec = WebSettingsConfigurator.buildUserAgentMetadataSpec(
            chromeMobile,
            UserAgentMetadataAction.APPLY_CHROMIUM_FULL,
        )!!
        val mobileMeta = WebSettingsConfigurator.buildPlatformUserAgentMetadata(mobileSpec)
        assertEquals("Android", mobileMeta.platform)
        assertEquals("135.0.0.0", mobileMeta.fullVersion)
        assertNull(mobileMeta.platformVersion)
        assertNull(mobileMeta.architecture)
        assertNull(mobileMeta.model)
        assertTrue(mobileMeta.isMobile)
        assertEquals(3, mobileMeta.brandVersionList.size)

        val unknownBot = resolveUserAgentWithMode("135", "MyCustomBot/1.0", false)
        val botSpec = WebSettingsConfigurator.buildUserAgentMetadataSpec(
            unknownBot,
            UserAgentMetadataAction.APPLY_ALIGNED_NON_CHROMIUM_FALLBACK,
        )!!
        val botMeta = WebSettingsConfigurator.buildPlatformUserAgentMetadata(botSpec)
        assertNull(botMeta.platform)
        assertNull(botMeta.fullVersion)
        assertFalse(botMeta.isMobile)
        assertTrue(botMeta.brandVersionList.isEmpty())

        // Defensive check even if blank strings are passed directly in a spec
        val dirtySpec = UserAgentMetadataSpec(
            brands = listOf(UserAgentBrandVersion("", "1", "1.0.0.0")),
            fullVersion = "   ",
            platform = "",
            platformVersion = "\t",
            architecture = " ",
            model = "",
            isMobile = false,
            bitness = UserAgentMetadata.BITNESS_DEFAULT,
            wow64 = false,
        )
        val cleanMeta = WebSettingsConfigurator.buildPlatformUserAgentMetadata(dirtySpec)
        assertNull(cleanMeta.platform)
        assertNull(cleanMeta.fullVersion)
        assertNull(cleanMeta.platformVersion)
        assertNull(cleanMeta.architecture)
        assertNull(cleanMeta.model)
        assertTrue(cleanMeta.brandVersionList.isEmpty())
        assertFalse(cleanMeta.isMobile)
    }
}
