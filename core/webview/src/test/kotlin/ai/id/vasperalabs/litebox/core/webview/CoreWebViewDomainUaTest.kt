package ai.id.vasperalabs.litebox.core.webview

import android.content.Intent
import android.net.Uri
import ai.id.vasperalabs.litebox.core.model.CoreWebViewSettings
import ai.id.vasperalabs.litebox.core.model.DayNightMode
import ai.id.vasperalabs.litebox.core.model.DomainUserAgentRule
import ai.id.vasperalabs.litebox.core.model.EffectiveUserAgent
import ai.id.vasperalabs.litebox.core.model.EffectiveUserAgentSource
import ai.id.vasperalabs.litebox.core.model.OpenLinksMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.litebox_core.CleanedUrlResult
import uniffi.litebox_core.resolveUserAgentWithMode

class CoreWebViewDomainUaTest {
    @Test
    fun noOpDomainUserAgentPolicyEvaluator_returnsBaseProfileUnchanged() {
        val baseSettings = CoreWebViewSettings(
            userAgent = FIREFOX_LINUX_UA,
            desktopMode = true,
        )
        val effective = NoOpDomainUserAgentPolicyEvaluator.resolveForUrl(
            url = "https://accounts.google.com/signin",
            baseSettings = baseSettings,
        )
        assertEquals(FIREFOX_LINUX_UA, effective.userAgent)
        assertTrue(effective.desktopMode)
        assertEquals(EffectiveUserAgentSource.BaseProfile, effective.source)

        val deps = createDependencies()
        assertEquals(NoOpDomainUserAgentPolicyEvaluator, deps.domainUserAgentPolicy)
        val callbacks = object : WebViewHostCallbacks {}
        callbacks.onEffectiveUserAgentChanged(EffectiveUserAgentSource.OAuthAutoFallback)
    }

    @Test
    fun applyDomainPolicyToSettings_appliesEffectiveUaAndClearsDesktopModeWhilePreservingOtherSettings() {
        val baseSettings = CoreWebViewSettings(
            dayNightMode = DayNightMode.NIGHT,
            allowDarkening = false,
            loadImages = false,
            userAgent = FIREFOX_LINUX_UA,
            textZoom = 140,
            saveData = true,
            javascript = false,
            blockMalware = false,
            blockPopups = true,
            blockThirdPartyCookies = true,
            allowAppLaunches = false,
            allowAppInstalls = false,
            fullScreen = true,
            frameless = true,
            pullToRefresh = true,
            openLinks = OpenLinksMode.BROWSER,
            desktopMode = true,
        )

        val rule = DomainUserAgentRule(
            hostPattern = "*.reddit.com",
            userAgent = SAFARI_MAC_UA,
        )
        val domainEffective = EffectiveUserAgent(
            userAgent = SAFARI_MAC_UA,
            desktopMode = false,
            source = EffectiveUserAgentSource.DomainRule(rule),
        )
        val domainApplied = CoreWebView.applyDomainPolicyToSettings(baseSettings, domainEffective)
        assertEquals(SAFARI_MAC_UA, domainApplied.userAgent)
        assertFalse(domainApplied.desktopMode)
        assertEquals(baseSettings.saveData, domainApplied.saveData)
        assertEquals(baseSettings.textZoom, domainApplied.textZoom)
        assertEquals(baseSettings.javascript, domainApplied.javascript)
        assertEquals(baseSettings.dayNightMode, domainApplied.dayNightMode)
        assertEquals(baseSettings.blockThirdPartyCookies, domainApplied.blockThirdPartyCookies)
        assertEquals(baseSettings.openLinks, domainApplied.openLinks)

        val oauthEffective = EffectiveUserAgent(
            userAgent = CoreWebViewSettings.USER_AGENT_MOBILE,
            desktopMode = false,
            source = EffectiveUserAgentSource.OAuthAutoFallback,
        )
        val oauthApplied = CoreWebView.applyDomainPolicyToSettings(baseSettings, oauthEffective)
        assertEquals(CoreWebViewSettings.USER_AGENT_MOBILE, oauthApplied.userAgent)
        assertFalse(oauthApplied.desktopMode)
        assertTrue(oauthApplied.saveData)
        assertEquals(140, oauthApplied.textZoom)
        assertFalse(oauthApplied.javascript)
    }

    @Test
    fun shouldSwitchEffectiveUa_switchesOnlyWhenCurrentPresentFingerprintChangesAndUrlNotRepeated() {
        val firefoxFingerprint = CoreWebView.EffectiveUaFingerprint(
            userAgentString = FIREFOX_LINUX_UA,
            requestHeaders = emptyMap(),
            sendClientHints = false,
            isMobile = false,
            platform = "Linux",
            navigatorSyncScript = "sync-firefox",
        )
        val chromeMobileFingerprint = CoreWebView.EffectiveUaFingerprint(
            userAgentString = "Mozilla/5.0 (Linux; Android 10; K) Chrome/135.0.0.0 Mobile Safari/537.36",
            requestHeaders = emptyMap(),
            sendClientHints = true,
            isMobile = true,
            platform = "Android",
            navigatorSyncScript = null,
        )
        val targetUrl = "https://accounts.google.com/o/oauth2/v2/auth"

        // Initial null fingerprint must not trigger an override reload.
        assertFalse(
            CoreWebView.shouldSwitchEffectiveUa(
                currentFingerprint = null,
                nextFingerprint = chromeMobileFingerprint,
                targetUrl = targetUrl,
                lastDispatchedUrl = null,
            ),
        )

        // Identical fingerprint must let Chromium navigate natively without reload.
        assertFalse(
            CoreWebView.shouldSwitchEffectiveUa(
                currentFingerprint = firefoxFingerprint,
                nextFingerprint = firefoxFingerprint.copy(),
                targetUrl = targetUrl,
                lastDispatchedUrl = null,
            ),
        )

        // Duplicate targetUrl anti-loop guard blocks repeat dispatch.
        assertFalse(
            CoreWebView.shouldSwitchEffectiveUa(
                currentFingerprint = firefoxFingerprint,
                nextFingerprint = chromeMobileFingerprint,
                targetUrl = targetUrl,
                lastDispatchedUrl = targetUrl,
            ),
        )

        // Boundary crossed with non-null current fingerprint and fresh targetUrl triggers switch.
        assertTrue(
            CoreWebView.shouldSwitchEffectiveUa(
                currentFingerprint = firefoxFingerprint,
                nextFingerprint = chromeMobileFingerprint,
                targetUrl = targetUrl,
                lastDispatchedUrl = null,
            ),
        )
        assertTrue(
            CoreWebView.shouldSwitchEffectiveUa(
                currentFingerprint = firefoxFingerprint,
                nextFingerprint = chromeMobileFingerprint,
                targetUrl = targetUrl,
                lastDispatchedUrl = "https://other.example/",
            ),
        )
    }

    @Test
    fun dispatchNavigationDecision_allowInApp_respectsUaBoundaryHookAndUpdatesHeadersBeforePostLoadUrl() {
        val postedLoads = mutableListOf<Pair<String, Map<String, String>>>()
        var currentHeaders = mapOf("X-Profile" to "firefox")
        val deps = createDependencies()
        val callbacks = object : WebViewHostCallbacks {}

        val unchangedHandled = CoreWebViewClient.dispatchNavigationDecision(
            decision = NavigationDecision.AllowInApp("https://app.example/feed"),
            dependencies = deps,
            callbacks = callbacks,
            extraHeadersProvider = { currentHeaders },
            postLoadUrl = { url, headers -> postedLoads += url to headers },
            launchSpecialHandler = { _, _ -> },
            onBeforeMainFrameUrlLoad = { false },
        )
        assertFalse(unchangedHandled)
        assertTrue(postedLoads.isEmpty())

        val events = mutableListOf<String>()
        val switchedHandled = CoreWebViewClient.dispatchNavigationDecision(
            decision = NavigationDecision.AllowInApp("https://accounts.google.com/signin"),
            dependencies = deps,
            callbacks = callbacks,
            extraHeadersProvider = {
                events += "readHeaders"
                currentHeaders
            },
            postLoadUrl = { url, headers ->
                events += "postLoadUrl"
                postedLoads += url to headers
            },
            launchSpecialHandler = { _, _ -> },
            onBeforeMainFrameUrlLoad = { targetUrl ->
                events += "beforeLoad:$targetUrl"
                currentHeaders = mapOf("Sec-CH-UA-Mobile" to "?1", "Save-Data" to "on")
                true
            },
        )
        assertTrue(switchedHandled)
        assertEquals(
            listOf("beforeLoad:https://accounts.google.com/signin", "readHeaders", "postLoadUrl"),
            events,
        )
        assertEquals(
            listOf("https://accounts.google.com/signin" to mapOf("Sec-CH-UA-Mobile" to "?1", "Save-Data" to "on")),
            postedLoads,
        )
    }

    @Test
    fun dispatchNavigationDecision_reloadCleanedUrl_invokesUaHookBeforeReadingUpdatedHeadersAndPostingLoad() {
        val postedLoads = mutableListOf<Pair<String, Map<String, String>>>()
        val events = mutableListOf<String>()
        var currentHeaders = mapOf("Save-Data" to "on")
        val deps = createDependencies()

        val handled = CoreWebViewClient.dispatchNavigationDecision(
            decision = NavigationDecision.ReloadCleanedUrl(
                cleanedUrl = "https://accounts.google.com/signin?flow=1",
                removedParamCount = 3,
            ),
            dependencies = deps,
            callbacks = object : WebViewHostCallbacks {},
            extraHeadersProvider = {
                events += "readHeaders"
                currentHeaders
            },
            postLoadUrl = { url, headers ->
                events += "postLoadUrl"
                postedLoads += url to headers
            },
            launchSpecialHandler = { _, _ -> },
            onBeforeMainFrameUrlLoad = { cleanedUrl ->
                events += "beforeLoad:$cleanedUrl"
                currentHeaders = mapOf("Sec-CH-UA-Mobile" to "?1", "Save-Data" to "on")
                true
            },
        )

        assertTrue(handled)
        assertEquals(
            listOf("beforeLoad:https://accounts.google.com/signin?flow=1", "readHeaders", "postLoadUrl"),
            events,
        )
        assertEquals(
            listOf(
                "https://accounts.google.com/signin?flow=1" to
                    mapOf("Sec-CH-UA-Mobile" to "?1", "Save-Data" to "on"),
            ),
            postedLoads,
        )
    }

    @Test
    fun buildDownloadHeaderSnapshot_populatesClientHintsOnlyWhenSendClientHintsTrueAndNonBlank() {
        val chromeMobile = resolveUserAgentWithMode("135", CoreWebViewSettings.USER_AGENT_MOBILE, false)
        val mobileSnapshot = CoreWebView.buildDownloadHeaderSnapshot(
            resolution = chromeMobile,
            pageUrl = "https://app.example/downloads",
        )
        assertEquals(chromeMobile.userAgent, mobileSnapshot.userAgent)
        assertEquals("https://app.example/downloads", mobileSnapshot.referrerUrl)
        assertEquals(chromeMobile.secChUa, mobileSnapshot.clientHintHeaders["Sec-CH-UA"])
        assertEquals("?1", mobileSnapshot.clientHintHeaders["Sec-CH-UA-Mobile"])
        assertEquals("\"Android\"", mobileSnapshot.clientHintHeaders["Sec-CH-UA-Platform"])

        val firefoxResolution = resolveUserAgentWithMode("135", FIREFOX_LINUX_UA, false)
        val firefoxSnapshot = CoreWebView.buildDownloadHeaderSnapshot(
            resolution = firefoxResolution,
            pageUrl = "https://app.example/downloads",
        )
        assertEquals(FIREFOX_LINUX_UA, firefoxSnapshot.userAgent)
        assertEquals("https://app.example/downloads", firefoxSnapshot.referrerUrl)
        assertTrue(firefoxSnapshot.clientHintHeaders.isEmpty())

        val partialResolution = chromeMobile.copy(
            secChUa = "",
            secChUaPlatform = "   ",
        )
        val partialSnapshot = CoreWebView.buildDownloadHeaderSnapshot(
            resolution = partialResolution,
            pageUrl = "  ",
        )
        assertEquals(null, partialSnapshot.referrerUrl)
        assertEquals(mapOf("Sec-CH-UA-Mobile" to "?1"), partialSnapshot.clientHintHeaders)

        val nullResolutionSnapshot = CoreWebView.buildDownloadHeaderSnapshot(
            resolution = null,
            pageUrl = "https://app.example/page",
        )
        assertEquals(null, nullResolutionSnapshot.userAgent)
        assertEquals("https://app.example/page", nullResolutionSnapshot.referrerUrl)
        assertTrue(nullResolutionSnapshot.clientHintHeaders.isEmpty())
    }

    private fun createDependencies(): WebViewDependencies = WebViewDependencies(
        contentBlocker = object : ContentBlockerEvaluator {
            override suspend fun ensureHydratedForSubresource(timeoutMs: Long) = Unit
            override fun isHostBlocked(host: String?, checkEtld: Boolean): Boolean = false
            override fun isUrlBlocked(url: String, checkEtld: Boolean): Boolean = false
            override fun effectiveTldPlusOne(host: String): String? = null
        },
        trackingCleaner = object : TrackingUrlCleaner {
            override fun isEnabled(): Boolean = false
            override suspend fun refreshEnabled() = Unit
            override fun cleanUrl(rawUrl: String): CleanedUrlResult = CleanedUrlResult(
                cleanedUrl = rawUrl,
                changed = false,
                removedParamCount = 0u,
                finalHost = null,
            )
            override fun onTrackingParamsRemoved(removedCount: Int) = Unit
        },
        sslOverrides = object : SslOverrideRepository {
            override suspend fun isAllowed(host: String, spkiSha256Hex: String, nowMs: Long): Boolean = false
            override suspend fun grantOverride(host: String, spkiSha256Hex: String, ttlSeconds: Long, nowMs: Long) = Unit
        },
        oAuthAllowlist = object : OAuthAllowlistEvaluator {
            override suspend fun warmUp() = Unit
            override fun isOAuthUrlImmediate(url: String): Boolean = false
        },
        pageMetadataFetcher = object : PageMetadataFetcher {
            override suspend fun fetchManifestJson(url: String, maxBytes: Long): Result<String> =
                Result.failure(UnsupportedOperationException())
        },
        downloadPreferences = object : WebDownloadPreferenceProvider {
            override suspend fun isOpenAfterDownloading(): Boolean = false
        },
        notificationHelper = object : WebNotificationHelper {
            override fun notifyBlobSaved(
                filename: String,
                mimeType: String,
                contentUri: Uri,
                autoOpenIntent: Intent?,
            ) = Unit
        },
        externalIntentLauncher = object : ExternalIntentLauncher {
            override fun launchNonHttpUri(rawUri: String): Boolean = false
            override fun launchExternalHttpUrl(url: String): Boolean = false
        },
        chromeMajorVersionProvider = { "135" },
        searchTemplateProvider = { "https://example.com/search?q=" },
    )

    private companion object {
        const val FIREFOX_LINUX_UA: String =
            "Mozilla/5.0 (X11; Linux x86_64; rv:136.0) Gecko/20100101 Firefox/136.0"
        const val SAFARI_MAC_UA: String =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_7_1) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.1 Safari/605.1.15"
    }
}
