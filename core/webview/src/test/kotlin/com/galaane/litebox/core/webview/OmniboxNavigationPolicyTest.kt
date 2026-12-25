package com.galaane.litebox.core.webview

import com.galaane.litebox.core.model.CoreWebViewSettings
import com.galaane.litebox.core.model.OpenLinksMode
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import uniffi.litebox_core.CleanedUrlResult
import uniffi.litebox_core.ContentBlockerEngine
import uniffi.litebox_core.cleanUrl as rustCleanUrl
import uniffi.litebox_core.normalizeUrlOrSearch as rustNormalizeUrlOrSearch
import java.io.File

class OmniboxNavigationPolicyTest {
    private lateinit var blockerEngine: ContentBlockerEngine
    private lateinit var contentBlocker: ContentBlockerEvaluator
    private var trackingEnabled: Boolean = true
    private var customCleaner: ((String) -> CleanedUrlResult)? = null
    private var proxyBlocked: Boolean = false

    private val trackingCleaner = object : TrackingUrlCleaner {
        override fun isEnabled(): Boolean = trackingEnabled
        override suspend fun refreshEnabled() = Unit
        override fun cleanUrl(rawUrl: String): CleanedUrlResult =
            customCleaner?.invoke(rawUrl) ?: rustCleanUrl(rawUrl)

        override fun onTrackingParamsRemoved(removedCount: Int) = Unit
    }

    private val proxyGate = object : ProxyGateProvider {
        override fun isProxyBlocked(): Boolean = proxyBlocked
    }

    @Before
    fun setUp() {
        trackingEnabled = true
        customCleaner = null
        proxyBlocked = false

        val pslPath = requireNotNull(System.getProperty("litebox.pslAssetPath")) {
            "litebox.pslAssetPath system property must be set"
        }
        val pslFile = File(pslPath)
        assertTrue("Expected PSL asset file at $pslPath", pslFile.isFile)
        blockerEngine = ContentBlockerEngine(pslFile.readBytes())
        val parsed = blockerEngine.parseHostsText(
            "0.0.0.0 blockedsite.com\n0.0.0.0 malware.example.org",
        )
        blockerEngine.replaceHosts(parsed.hostsNewlineJoined)

        contentBlocker = object : ContentBlockerEvaluator {
            override suspend fun ensureHydratedForSubresource(timeoutMs: Long) = Unit
            override fun isHostBlocked(host: String?, checkEtld: Boolean): Boolean =
                !host.isNullOrEmpty() && blockerEngine.isHostBlocked(host, checkEtld)

            override fun isUrlBlocked(url: String, checkEtld: Boolean): Boolean =
                blockerEngine.isBlocked(url, checkEtld)

            override fun effectiveTldPlusOne(host: String): String? =
                blockerEngine.effectiveTldPlusOne(host)
        }
    }

    @After
    fun tearDown() {
        blockerEngine.close()
    }

    private fun evaluate(
        rawInput: String,
        settings: CoreWebViewSettings = CoreWebViewSettings(blockMalware = true),
        searchTemplate: String = "https://search.brave.com/search?q=",
        normalizeUrl: (String, String, ContentBlockerEngine?) -> String? = ::rustNormalizeUrlOrSearch,
    ): OmniboxNavigationDecision = evaluateOmniboxNavigation(
        rawInput = rawInput,
        searchTemplate = searchTemplate,
        settings = settings,
        contentBlocker = contentBlocker,
        trackingCleaner = trackingCleaner,
        proxyGate = proxyGate,
        normalizeUrl = normalizeUrl,
        currentBlocker = { blockerEngine },
    )

    @Test
    fun evaluateOmniboxNavigation_blankAndWhitespace_returnsIgnore() {
        assertEquals(OmniboxNavigationDecision.Ignore, evaluate(""))
        assertEquals(OmniboxNavigationDecision.Ignore, evaluate("   \t\n  "))
    }

    @Test
    fun evaluateOmniboxNavigation_bareDomain_normalizesToHttpsLoadUrl() {
        assertEquals(
            OmniboxNavigationDecision.LoadUrl("https://example.org/docs", removedTrackingParamCount = 0),
            evaluate("example.org/docs"),
        )
    }

    @Test
    fun evaluateOmniboxNavigation_searchQuery_encodesWithSearchTemplate() {
        val decision = evaluate("hello world")
        assertTrue("Expected LoadUrl, got $decision", decision is OmniboxNavigationDecision.LoadUrl)
        val url = (decision as OmniboxNavigationDecision.LoadUrl).url
        assertTrue("Expected Brave search prefix, got $url", url.startsWith("https://search.brave.com/search?q="))
        assertTrue("Expected encoded query in $url", url.contains("hello") && url.contains("world"))
    }

    @Test
    fun evaluateOmniboxNavigation_htmlLikeInput_neverLoadsHtmlAndEncodesAsSearch() {
        val decision = evaluate("<script>alert(1)</script>")
        assertTrue("Expected LoadUrl search query, got $decision", decision is OmniboxNavigationDecision.LoadUrl)
        val url = (decision as OmniboxNavigationDecision.LoadUrl).url
        assertTrue("Expected search template prefix, got $url", url.startsWith("https://search.brave.com/search?q="))
        assertTrue("Raw angle bracket must be encoded in $url", !url.contains("<script>"))
    }

    @Test
    fun evaluateOmniboxNavigation_nonHttpAndUnsafeSchemes_returnsInvalidScheme() {
        val rejectedInputs = listOf(
            "javascript:alert(1)",
            "data:text/html,hi",
            "file:///etc/passwd",
            "content://com.example/item",
            "about:blank",
            "chrome://settings",
            "ftp://example.com/file",
            "mailto:user@example.com",
            "tel:123456",
        )
        for (input in rejectedInputs) {
            val decision = evaluate(input)
            assertTrue(
                "Expected InvalidScheme for '$input', got $decision",
                decision is OmniboxNavigationDecision.InvalidScheme,
            )
        }
        // Rust encodes intent:// as a search query instead of passing the scheme through;
        // if a normalizer ever returns intent:// directly, our policy still rejects it.
        val intentFromRust = evaluate("intent://foo#Intent;scheme=https;end")
        assertTrue(
            "Rust-normalized intent:// must be encoded as HTTPS search query, got $intentFromRust",
            intentFromRust is OmniboxNavigationDecision.LoadUrl &&
                intentFromRust.url.startsWith("https://search.brave.com/search?q="),
        )
        val intentPassThrough = evaluate(
            rawInput = "intent://foo#Intent;scheme=https;end",
            normalizeUrl = { raw, _, _ -> raw },
        )
        assertTrue(
            "Direct intent:// must return InvalidScheme, got $intentPassThrough",
            intentPassThrough is OmniboxNavigationDecision.InvalidScheme,
        )
    }

    @Test
    fun evaluateOmniboxNavigation_proxyBlocked_failsClosed() {
        proxyBlocked = true
        assertEquals(
            OmniboxNavigationDecision.Blocked(
                url = "https://example.org",
                reason = PageBlockReason.PROXY_UNAVAILABLE,
            ),
            evaluate("https://example.org"),
        )
    }

    @Test
    fun evaluateOmniboxNavigation_contentBlocker_blocksWhenEnabledAndAllowsWhenDisabled() {
        assertEquals(
            OmniboxNavigationDecision.Blocked(
                url = "https://blockedsite.com/page",
                reason = PageBlockReason.CONTENT_BLOCKER,
            ),
            evaluate("https://blockedsite.com/page", settings = CoreWebViewSettings(blockMalware = true)),
        )
        assertEquals(
            OmniboxNavigationDecision.LoadUrl(
                url = "https://blockedsite.com/page",
                removedTrackingParamCount = 0,
            ),
            evaluate("https://blockedsite.com/page", settings = CoreWebViewSettings(blockMalware = false)),
        )
    }

    @Test
    fun evaluateOmniboxNavigation_trackingCleaner_stripsParamsAndRevalidatesTarget() {
        val stripped = evaluate("https://example.org/page?utm_source=newsletter&keep=1")
        assertTrue("Expected LoadUrl, got $stripped", stripped is OmniboxNavigationDecision.LoadUrl)
        val strippedLoad = stripped as OmniboxNavigationDecision.LoadUrl
        assertEquals("https://example.org/page?keep=1", strippedLoad.url)
        assertEquals(1, strippedLoad.removedTrackingParamCount)

        // Post-clean URL targeting a blocked host must still be blocked.
        customCleaner = {
            CleanedUrlResult(
                cleanedUrl = "https://malware.example.org/payload",
                changed = true,
                removedParamCount = 2u,
                finalHost = "malware.example.org",
            )
        }
        assertEquals(
            OmniboxNavigationDecision.Blocked(
                url = "https://malware.example.org/payload",
                reason = PageBlockReason.CONTENT_BLOCKER,
                removedTrackingParamCount = 2,
            ),
            evaluate("https://clean-redirector.example/out?target=1"),
        )

        // Post-clean URL resolving to an unsafe scheme must be rejected.
        customCleaner = {
            CleanedUrlResult(
                cleanedUrl = "javascript:alert(1)",
                changed = true,
                removedParamCount = 1u,
                finalHost = null,
            )
        }
        val unsafeDecision = evaluate("https://clean-redirector.example/out?next=js")
        assertTrue(
            "Expected InvalidScheme after cleaning, got $unsafeDecision",
            unsafeDecision is OmniboxNavigationDecision.InvalidScheme,
        )

        // Post-clean URL when proxy blocks must remain fail-closed.
        customCleaner = {
            CleanedUrlResult(
                cleanedUrl = "https://example.org/after",
                changed = true,
                removedParamCount = 1u,
                finalHost = "example.org",
            )
        }
        // Only trip proxy when re-checking after clean.
        var checks = 0
        val flippingProxyGate = object : ProxyGateProvider {
            override fun isProxyBlocked(): Boolean = ++checks >= 2
        }
        val postCleanProxyBlocked = evaluateOmniboxNavigation(
            rawInput = "https://example.org/before?utm_source=x",
            searchTemplate = "https://search.brave.com/search?q=",
            settings = CoreWebViewSettings(blockMalware = true),
            contentBlocker = contentBlocker,
            trackingCleaner = trackingCleaner,
            proxyGate = flippingProxyGate,
            normalizeUrl = ::rustNormalizeUrlOrSearch,
            currentBlocker = { blockerEngine },
        )
        assertEquals(
            OmniboxNavigationDecision.Blocked(
                url = "https://example.org/after",
                reason = PageBlockReason.PROXY_UNAVAILABLE,
                removedTrackingParamCount = 1,
            ),
            postCleanProxyBlocked,
        )
    }

    @Test
    fun evaluateOmniboxNavigation_externalBrowserOpenLinks_staysInActiveContainer() {
        val externalSettings = CoreWebViewSettings(
            blockMalware = true,
            openLinks = OpenLinksMode.BROWSER,
        )
        assertEquals(
            OmniboxNavigationDecision.LoadUrl("https://other-domain.org/path", removedTrackingParamCount = 0),
            evaluate("https://other-domain.org/path", settings = externalSettings),
        )
    }

    @Test
    fun evaluateOmniboxNavigation_trackingCleanerDisabled_preservesQueryParams() {
        trackingEnabled = false
        assertEquals(
            OmniboxNavigationDecision.LoadUrl(
                url = "https://example.org/page?utm_source=newsletter&keep=1",
                removedTrackingParamCount = 0,
            ),
            evaluate("https://example.org/page?utm_source=newsletter&keep=1"),
        )
    }

    @Test
    fun evaluateOmniboxNavigation_normalizerReturnsNullOrThrows_returnsInvalidScheme() {
        assertEquals(
            OmniboxNavigationDecision.InvalidScheme("bad-input"),
            evaluate("bad-input", normalizeUrl = { _, _, _ -> null }),
        )
        assertEquals(
            OmniboxNavigationDecision.InvalidScheme("boom-input"),
            evaluate("boom-input", normalizeUrl = { _, _, _ -> error("boom") }),
        )
    }

    @Test
    fun evaluateOmniboxNavigation_proxyGateThrows_failsClosed() {
        val throwingProxyGate = object : ProxyGateProvider {
            override fun isProxyBlocked(): Boolean = error("proxy state unavailable")
        }
        val decision = evaluateOmniboxNavigation(
            rawInput = "https://example.org",
            searchTemplate = "https://search.brave.com/search?q=",
            settings = CoreWebViewSettings(blockMalware = true),
            contentBlocker = contentBlocker,
            trackingCleaner = trackingCleaner,
            proxyGate = throwingProxyGate,
            normalizeUrl = ::rustNormalizeUrlOrSearch,
            currentBlocker = { blockerEngine },
        )
        assertEquals(
            OmniboxNavigationDecision.Blocked(
                url = "https://example.org",
                reason = PageBlockReason.PROXY_UNAVAILABLE,
            ),
            decision,
        )
    }

    @Test
    fun dispatchOmniboxDecision_blocked_stopsLoadingBeforeReportingBlock() {
        val calls = mutableListOf<String>()
        val result = dispatchOmniboxDecision(
            decision = OmniboxNavigationDecision.Blocked(
                url = "https://blockedsite.com/page",
                reason = PageBlockReason.CONTENT_BLOCKER,
                removedTrackingParamCount = 2,
            ),
            recordTrackingParamsRemoved = { calls += "tracking:$it" },
            stopLoading = { calls += "stopLoading" },
            onPageBlocked = { url, reason -> calls += "blocked:$url:$reason" },
            onLoadUrl = { calls += "load:$it" },
        )
        assertEquals(OmniboxLoadResult.BLOCKED, result)
        assertEquals(
            listOf("tracking:2", "stopLoading", "blocked:https://blockedsite.com/page:CONTENT_BLOCKER"),
            calls,
        )
    }
}
