package ai.id.vasperalabs.litebox.core.webview

import ai.id.vasperalabs.litebox.core.model.CompiledDomainContainmentIndex
import ai.id.vasperalabs.litebox.core.model.CoreWebViewSettings
import ai.id.vasperalabs.litebox.core.model.DomainContainmentMatch
import ai.id.vasperalabs.litebox.core.model.OpenLinksMode
import ai.id.vasperalabs.litebox.core.model.OutboundContainmentMode
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxDomainRule
import ai.id.vasperalabs.litebox.core.model.SandboxId
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import uniffi.litebox_core.CleanedUrlResult
import uniffi.litebox_core.ContentBlockerEngine
import uniffi.litebox_core.cleanUrl as rustCleanUrl
import java.io.File

class NavigationDecisionEngineTest {
    private lateinit var blockerEngine: ContentBlockerEngine
    private var trackingEnabled: Boolean = true
    private val oauthHosts = setOf("accounts.google.com", "github.com")
    private val recordedTrackingCounts = mutableListOf<Int>()

    private lateinit var engine: NavigationDecisionEngine

    @Before
    fun setUp() {
        recordedTrackingCounts.clear()
        val pslPath = requireNotNull(System.getProperty("litebox.pslAssetPath")) {
            "litebox.pslAssetPath system property must be set"
        }
        val pslFile = File(pslPath)
        assertTrue("Expected PSL asset file at $pslPath", pslFile.isFile)
        blockerEngine = ContentBlockerEngine(pslFile.readBytes())
        val parsed = blockerEngine.parseHostsText(
            "0.0.0.0 blockedsite.com\n0.0.0.0 malware.example.org\n0.0.0.0 blocked-malware.example",
        )
        blockerEngine.replaceHosts(parsed.hostsNewlineJoined)

        val contentBlocker = object : ContentBlockerEvaluator {
            override suspend fun ensureHydratedForSubresource(timeoutMs: Long) = Unit
            override fun isHostBlocked(host: String?, checkEtld: Boolean): Boolean =
                !host.isNullOrEmpty() && blockerEngine.isHostBlocked(host, checkEtld)

            override fun isUrlBlocked(url: String, checkEtld: Boolean): Boolean =
                blockerEngine.isBlocked(url, checkEtld)

            override fun effectiveTldPlusOne(host: String): String? =
                blockerEngine.effectiveTldPlusOne(host)
        }
        val trackingCleaner = object : TrackingUrlCleaner {
            override fun isEnabled(): Boolean = trackingEnabled
            override suspend fun refreshEnabled() = Unit
            override fun cleanUrl(rawUrl: String): CleanedUrlResult = rustCleanUrl(rawUrl)
            override fun onTrackingParamsRemoved(removedCount: Int) {
                recordedTrackingCounts += removedCount
            }
        }
        val oauthAllowlist = object : OAuthAllowlistEvaluator {
            override suspend fun warmUp() = Unit
            override fun isOAuthUrlImmediate(url: String): Boolean {
                val host = url.substringAfter("://", "").substringBefore('/').substringBefore(':').lowercase()
                return host in oauthHosts
            }
        }
        engine = NavigationDecisionEngine(
            contentBlocker = contentBlocker,
            trackingCleaner = trackingCleaner,
            oAuthAllowlist = oauthAllowlist,
        )
    }

    @After
    fun tearDown() {
        blockerEngine.close()
    }

    @Test
    fun evaluate_mainFrameSixStepPrecedence_enforcesOrder() {
        val userScriptHandler = SpecialUrlHandler(
            id = "userscript",
            matches = { it.endsWith(".user.js", ignoreCase = true) },
            onHandle = {},
        )
        val blockedScriptUrl = "https://blockedsite.com/install.user.js"

        // 1. Special handlers win over blocker even on blocked hosts in main frame
        val specialDecision = engine.evaluate(
            url = blockedScriptUrl,
            settings = CoreWebViewSettings(blockMalware = true),
            incognito = false,
            primaryHostEtldPlusOne = "example.com",
            specialUrlHandlers = listOf(userScriptHandler),
            isForMainFrame = true,
            hasGesture = true,
        )
        assertEquals(
            NavigationDecision.InvokeSpecialHandler(userScriptHandler, blockedScriptUrl),
            specialDecision,
        )

        // 2. about:blank bypasses blocker and routing
        assertEquals(
            NavigationDecision.AllowInApp("about:blank"),
            engine.evaluate(
                url = "about:blank",
                settings = CoreWebViewSettings(openLinks = OpenLinksMode.BROWSER),
                incognito = false,
                primaryHostEtldPlusOne = "example.com",
                specialUrlHandlers = emptyList(),
            ),
        )

        // 3. Full-page content blocker beats Play Store / tracking / routing (including eTLD+1 subdomains)
        assertEquals(
            NavigationDecision.Blocked("https://sub.blockedsite.com/page", PageBlockReason.CONTENT_BLOCKER),
            engine.evaluate(
                url = "https://sub.blockedsite.com/page",
                settings = CoreWebViewSettings(blockMalware = true),
                incognito = false,
                primaryHostEtldPlusOne = "example.com",
                specialUrlHandlers = emptyList(),
            ),
        )

        // 4. Play Store / market:// blocked when allowAppInstalls == false
        assertEquals(
            NavigationDecision.Blocked("https://play.google.com/store/apps/details?id=com.foo", PageBlockReason.APP_INSTALL_ATTEMPT),
            engine.evaluate(
                url = "https://play.google.com/store/apps/details?id=com.foo",
                settings = CoreWebViewSettings(allowAppInstalls = false),
                incognito = false,
                primaryHostEtldPlusOne = "example.com",
                specialUrlHandlers = emptyList(),
            ),
        )
        assertEquals(
            NavigationDecision.Blocked("https://play.app.goo.gl/xyz", PageBlockReason.APP_INSTALL_ATTEMPT),
            engine.evaluate(
                url = "https://play.app.goo.gl/xyz",
                settings = CoreWebViewSettings(allowAppInstalls = false),
                incognito = false,
                primaryHostEtldPlusOne = "example.com",
                specialUrlHandlers = emptyList(),
            ),
        )
        assertEquals(
            NavigationDecision.Blocked("https://play.google.com./store/apps/details?id=x", PageBlockReason.APP_INSTALL_ATTEMPT),
            engine.evaluate(
                url = "https://play.google.com./store/apps/details?id=x",
                settings = CoreWebViewSettings(allowAppInstalls = false),
                incognito = false,
                primaryHostEtldPlusOne = "example.com",
                specialUrlHandlers = emptyList(),
            ),
        )
        assertEquals(
            NavigationDecision.Blocked("https://play.app.goo.gl./xyz", PageBlockReason.APP_INSTALL_ATTEMPT),
            engine.evaluate(
                url = "https://play.app.goo.gl./xyz",
                settings = CoreWebViewSettings(allowAppInstalls = false),
                incognito = false,
                primaryHostEtldPlusOne = "example.com",
                specialUrlHandlers = emptyList(),
            ),
        )
        assertEquals(
            NavigationDecision.Blocked("market://details?id=com.foo", PageBlockReason.APP_INSTALL_ATTEMPT),
            engine.evaluate(
                url = "market://details?id=com.foo",
                settings = CoreWebViewSettings(allowAppInstalls = false, allowAppLaunches = true),
                incognito = false,
                primaryHostEtldPlusOne = "example.com",
                specialUrlHandlers = emptyList(),
            ),
        )

        // 5. Non-HTTP(S) schemes respect allowAppLaunches, except unsafe web schemes
        assertEquals(
            NavigationDecision.LaunchNonHttpIntent("tel:+15551234567"),
            engine.evaluate(
                url = "tel:+15551234567",
                settings = CoreWebViewSettings(allowAppLaunches = true),
                incognito = false,
                primaryHostEtldPlusOne = "example.com",
                specialUrlHandlers = emptyList(),
            ),
        )
        assertEquals(
            NavigationDecision.Blocked("tel:+15551234567", PageBlockReason.NON_HTTP_URL),
            engine.evaluate(
                url = "tel:+15551234567",
                settings = CoreWebViewSettings(allowAppLaunches = false),
                incognito = false,
                primaryHostEtldPlusOne = "example.com",
                specialUrlHandlers = emptyList(),
            ),
        )
        assertEquals(
            NavigationDecision.Blocked("javascript:alert(1)", PageBlockReason.NON_HTTP_URL),
            engine.evaluate(
                url = "javascript:alert(1)",
                settings = CoreWebViewSettings(allowAppLaunches = true),
                incognito = false,
                primaryHostEtldPlusOne = "example.com",
                specialUrlHandlers = emptyList(),
            ),
        )

        // 6. Rust tracking parameter removal triggers ReloadCleanedUrl when staying in-app,
        //    and routes cleaned URL externally when OpenLinksMode.BROWSER applies
        trackingEnabled = true
        val cleanedInAppDecision = engine.evaluate(
            url = "https://external.org/article?utm_source=feed&id=42",
            settings = CoreWebViewSettings(openLinks = OpenLinksMode.IN_APP),
            incognito = false,
            primaryHostEtldPlusOne = "example.com",
            specialUrlHandlers = emptyList(),
        )
        assertEquals(
            NavigationDecision.ReloadCleanedUrl("https://external.org/article?id=42", 1),
            cleanedInAppDecision,
        )
        val cleanedBrowserDecision = engine.evaluate(
            url = "https://external.org/article?utm_source=feed&id=42",
            settings = CoreWebViewSettings(openLinks = OpenLinksMode.BROWSER),
            incognito = false,
            primaryHostEtldPlusOne = "example.com",
            specialUrlHandlers = emptyList(),
        )
        assertEquals(
            NavigationDecision.RouteExternalBrowser("https://external.org/article?id=42"),
            cleanedBrowserDecision,
        )

        // 7. IN_APP vs BROWSER routing (Incognito, same eTLD+1, cached OAuth stay in-app)
        assertEquals(
            NavigationDecision.RouteExternalBrowser("https://external.org/article?id=42"),
            engine.evaluate(
                url = "https://external.org/article?id=42",
                settings = CoreWebViewSettings(openLinks = OpenLinksMode.BROWSER),
                incognito = false,
                primaryHostEtldPlusOne = "example.com",
                specialUrlHandlers = emptyList(),
            ),
        )
        assertEquals(
            NavigationDecision.AllowInApp("https://external.org/article?id=42"),
            engine.evaluate(
                url = "https://external.org/article?id=42",
                settings = CoreWebViewSettings(openLinks = OpenLinksMode.IN_APP),
                incognito = false,
                primaryHostEtldPlusOne = "example.com",
                specialUrlHandlers = emptyList(),
            ),
        )
        assertEquals(
            NavigationDecision.AllowInApp("https://external.org/article?id=42"),
            engine.evaluate(
                url = "https://external.org/article?id=42",
                settings = CoreWebViewSettings(openLinks = OpenLinksMode.BROWSER),
                incognito = true,
                primaryHostEtldPlusOne = "example.com",
                specialUrlHandlers = emptyList(),
            ),
        )
        assertEquals(
            NavigationDecision.AllowInApp("https://sub.example.co.uk/docs"),
            engine.evaluate(
                url = "https://sub.example.co.uk/docs",
                settings = CoreWebViewSettings(openLinks = OpenLinksMode.BROWSER),
                incognito = false,
                primaryHostEtldPlusOne = "example.co.uk",
                specialUrlHandlers = emptyList(),
            ),
        )
        assertEquals(
            NavigationDecision.AllowInApp("https://accounts.google.com/o/oauth2/auth"),
            engine.evaluate(
                url = "https://accounts.google.com/o/oauth2/auth",
                settings = CoreWebViewSettings(openLinks = OpenLinksMode.BROWSER),
                incognito = false,
                primaryHostEtldPlusOne = "example.com",
                specialUrlHandlers = emptyList(),
            ),
        )
    }

    @Test
    fun evaluate_subframeSafetyRules_preventsTopFrameHijackAndGesturelessLaunches() {
        val userScriptHandler = SpecialUrlHandler(
            id = "userscript",
            matches = { it.endsWith(".user.js", ignoreCase = true) },
            onHandle = {},
        )

        // about:blank in subframe -> AllowSubframe
        assertEquals(
            NavigationDecision.AllowSubframe("about:blank"),
            engine.evaluate(
                url = "about:blank",
                settings = CoreWebViewSettings(openLinks = OpenLinksMode.BROWSER),
                incognito = false,
                primaryHostEtldPlusOne = "example.com",
                specialUrlHandlers = listOf(userScriptHandler),
                isForMainFrame = false,
                hasGesture = false,
            ),
        )

        // .user.js special handler is NOT invoked in subframe
        assertEquals(
            NavigationDecision.AllowSubframe("https://cdn.example.org/script.user.js"),
            engine.evaluate(
                url = "https://cdn.example.org/script.user.js",
                settings = CoreWebViewSettings(openLinks = OpenLinksMode.BROWSER),
                incognito = false,
                primaryHostEtldPlusOne = "example.com",
                specialUrlHandlers = listOf(userScriptHandler),
                isForMainFrame = false,
                hasGesture = true,
            ),
        )

        // Blocked host in subframe -> BlockSubframe (NOT Blocked)
        assertEquals(
            NavigationDecision.BlockSubframe("https://malware.example.org/frame", PageBlockReason.CONTENT_BLOCKER),
            engine.evaluate(
                url = "https://malware.example.org/frame",
                settings = CoreWebViewSettings(blockMalware = true),
                incognito = false,
                primaryHostEtldPlusOne = "example.com",
                specialUrlHandlers = emptyList(),
                isForMainFrame = false,
                hasGesture = true,
            ),
        )

        // intent://foo without gesture in subframe -> BlockSubframe even when allowAppLaunches = true
        assertEquals(
            NavigationDecision.BlockSubframe("intent://foo#Intent;scheme=app;end", PageBlockReason.NON_HTTP_URL),
            engine.evaluate(
                url = "intent://foo#Intent;scheme=app;end",
                settings = CoreWebViewSettings(allowAppLaunches = true),
                incognito = false,
                primaryHostEtldPlusOne = "example.com",
                specialUrlHandlers = emptyList(),
                isForMainFrame = false,
                hasGesture = false,
            ),
        )

        // intent://foo WITH gesture in subframe -> LaunchNonHttpIntent
        assertEquals(
            NavigationDecision.LaunchNonHttpIntent("intent://foo#Intent;scheme=app;end"),
            engine.evaluate(
                url = "intent://foo#Intent;scheme=app;end",
                settings = CoreWebViewSettings(allowAppLaunches = true),
                incognito = false,
                primaryHostEtldPlusOne = "example.com",
                specialUrlHandlers = emptyList(),
                isForMainFrame = false,
                hasGesture = true,
            ),
        )

        // Unsafe web schemes rejected unconditionally even when allowAppLaunches = true and hasGesture = true
        val unsafeUrls = listOf(
            "file:///etc/passwd",
            "content://a/b",
            "javascript:alert(1)",
            "data:text/html,x",
            "blob:https://a/b",
            "about:srcdoc",
            "about:config",
        )
        for (unsafeUrl in unsafeUrls) {
            assertEquals(
                "Main frame should block $unsafeUrl",
                NavigationDecision.Blocked(unsafeUrl, PageBlockReason.NON_HTTP_URL),
                engine.evaluate(
                    url = unsafeUrl,
                    settings = CoreWebViewSettings(allowAppLaunches = true),
                    incognito = false,
                    primaryHostEtldPlusOne = "example.com",
                    specialUrlHandlers = emptyList(),
                    isForMainFrame = true,
                    hasGesture = true,
                ),
            )
            assertEquals(
                "Subframe should block $unsafeUrl",
                NavigationDecision.BlockSubframe(unsafeUrl, PageBlockReason.NON_HTTP_URL),
                engine.evaluate(
                    url = unsafeUrl,
                    settings = CoreWebViewSettings(allowAppLaunches = true),
                    incognito = false,
                    primaryHostEtldPlusOne = "example.com",
                    specialUrlHandlers = emptyList(),
                    isForMainFrame = false,
                    hasGesture = true,
                ),
            )
        }

        // Tracking URL or external domain in subframe with openLinks = BROWSER -> AllowSubframe
        assertEquals(
            NavigationDecision.AllowSubframe("https://external.org/embed?utm_source=1"),
            engine.evaluate(
                url = "https://external.org/embed?utm_source=1",
                settings = CoreWebViewSettings(openLinks = OpenLinksMode.BROWSER),
                incognito = false,
                primaryHostEtldPlusOne = "example.com",
                specialUrlHandlers = emptyList(),
                isForMainFrame = false,
                hasGesture = true,
            ),
        )
    }

    @Test
    fun evaluate_whenEvaluatorsThrow_failsOpenSafely() {
        val throwingBlocker = object : ContentBlockerEvaluator {
            override suspend fun ensureHydratedForSubresource(timeoutMs: Long) = Unit
            override fun isHostBlocked(host: String?, checkEtld: Boolean): Boolean =
                throw IllegalStateException("host block failed")

            override fun isUrlBlocked(url: String, checkEtld: Boolean): Boolean =
                throw UnsatisfiedLinkError("blocker ffi unavailable")

            override fun effectiveTldPlusOne(host: String): String? =
                throw IllegalStateException("psl failed")
        }
        val throwingCleaner = object : TrackingUrlCleaner {
            override fun isEnabled(): Boolean = true
            override suspend fun refreshEnabled() = Unit
            override fun cleanUrl(rawUrl: String): CleanedUrlResult =
                throw UnsatisfiedLinkError("clean_url unavailable")

            override fun onTrackingParamsRemoved(removedCount: Int) = Unit
        }
        val throwingOAuth = object : OAuthAllowlistEvaluator {
            override suspend fun warmUp() = Unit
            override fun isOAuthUrlImmediate(url: String): Boolean =
                throw IllegalStateException("oauth json error")
        }

        val failingEngine = NavigationDecisionEngine(
            contentBlocker = throwingBlocker,
            trackingCleaner = throwingCleaner,
            oAuthAllowlist = throwingOAuth,
        )

        assertEquals(
            NavigationDecision.AllowInApp("https://redirect.example/target"),
            failingEngine.evaluate(
                url = "https://redirect.example/target",
                settings = CoreWebViewSettings(blockMalware = true, openLinks = OpenLinksMode.IN_APP),
                incognito = false,
                primaryHostEtldPlusOne = "example.com",
                specialUrlHandlers = emptyList(),
                isForMainFrame = true,
                hasGesture = true,
            ),
        )

        val cleanerToggleThrowsEngine = NavigationDecisionEngine(
            contentBlocker = throwingBlocker,
            trackingCleaner = object : TrackingUrlCleaner {
                override fun isEnabled(): Boolean = throw IllegalStateException("pref read failed")
                override suspend fun refreshEnabled() = Unit
                override fun cleanUrl(rawUrl: String): CleanedUrlResult =
                    throw AssertionError("cleanUrl must not run when isEnabled throws")

                override fun onTrackingParamsRemoved(removedCount: Int) = Unit
            },
            oAuthAllowlist = throwingOAuth,
        )
        assertEquals(
            NavigationDecision.RouteExternalBrowser("https://external.example/next"),
            cleanerToggleThrowsEngine.evaluate(
                url = "https://external.example/next",
                settings = CoreWebViewSettings(blockMalware = true, openLinks = OpenLinksMode.BROWSER),
                incognito = false,
                primaryHostEtldPlusOne = "example.com",
                specialUrlHandlers = emptyList(),
                isForMainFrame = true,
                hasGesture = true,
            ),
        )
    }

    @Test
    fun evaluate_proxyBlocked_blocksMainAndSubframeHttpBeforeOtherRouting() {
        val workId = SandboxId.CustomProfile("profile.work")
        // Main frame blocked even if allowInApp / tracking / domain rule would otherwise apply
        assertEquals(
            NavigationDecision.Blocked("https://example.com/app?utm_source=1", PageBlockReason.PROXY_UNAVAILABLE),
            engine.evaluate(
                url = "https://example.com/app?utm_source=1",
                settings = CoreWebViewSettings(openLinks = OpenLinksMode.IN_APP),
                incognito = true,
                primaryHostEtldPlusOne = "example.com",
                specialUrlHandlers = emptyList(),
                isForMainFrame = true,
                currentSandboxId = SandboxId.BuiltIn(Sandbox.INCOGNITO),
                domainContainmentResolver = { DomainContainmentMatch("example.com", workId) },
                isProxyBlocked = true,
            ),
        )
        // Subframe HTTP(S) also blocked fail-closed
        assertEquals(
            NavigationDecision.BlockSubframe("http://cdn.example.org/frame.html", PageBlockReason.PROXY_UNAVAILABLE),
            engine.evaluate(
                url = "http://cdn.example.org/frame.html",
                settings = CoreWebViewSettings(openLinks = OpenLinksMode.IN_APP),
                incognito = false,
                primaryHostEtldPlusOne = "example.com",
                specialUrlHandlers = emptyList(),
                isForMainFrame = false,
                isProxyBlocked = true,
            ),
        )
        // Non-HTTP(S) schemes are not treated as HTTP proxy loads
        assertEquals(
            NavigationDecision.LaunchNonHttpIntent("tel:+15551234567"),
            engine.evaluate(
                url = "tel:+15551234567",
                settings = CoreWebViewSettings(allowAppLaunches = true),
                incognito = false,
                primaryHostEtldPlusOne = "example.com",
                specialUrlHandlers = emptyList(),
                isForMainFrame = true,
                isProxyBlocked = true,
            ),
        )
    }

    @Test
    fun evaluate_oauthExemption_keepsOAuthInActiveContainerDespiteRulesOrOutboundBlock() {
        val workId = SandboxId.CustomProfile("profile.work")
        val blueId = SandboxId.BuiltIn(Sandbox.BLUE)
        val oauthUrl = "https://accounts.google.com/o/oauth2/v2/auth"

        assertEquals(
            NavigationDecision.AllowInApp(oauthUrl),
            engine.evaluate(
                url = oauthUrl,
                settings = CoreWebViewSettings(openLinks = OpenLinksMode.BROWSER),
                incognito = false,
                primaryHostEtldPlusOne = "slack.com",
                specialUrlHandlers = emptyList(),
                currentSandboxId = workId,
                outboundContainmentMode = OutboundContainmentMode.BLOCK,
                domainContainmentResolver = { DomainContainmentMatch("accounts.google.com", blueId) },
            ),
        )
        assertEquals(
            NavigationDecision.AllowInApp(oauthUrl),
            engine.evaluate(
                url = oauthUrl,
                settings = CoreWebViewSettings(openLinks = OpenLinksMode.IN_APP),
                incognito = false,
                primaryHostEtldPlusOne = "slack.com",
                specialUrlHandlers = emptyList(),
                currentSandboxId = workId,
                outboundContainmentMode = OutboundContainmentMode.ROUTE_TO_INCOGNITO,
            ),
        )
    }

    @Test
    fun evaluate_explicitLiteAppHomeHostAndLoopGuard_preventSelfBounceAndRouteExternalRules() {
        val blueId = SandboxId.BuiltIn(Sandbox.BLUE)
        val workId = SandboxId.CustomProfile("profile.work")
        val resolver: (String) -> DomainContainmentMatch? = { url ->
            when {
                "github.com" in url -> DomainContainmentMatch("github.com", workId)
                "gitlab.com" in url -> DomainContainmentMatch("gitlab.com", workId)
                "owned.blue" in url -> DomainContainmentMatch("owned.blue", blueId)
                else -> null
            }
        }

        // Explicit Lite-App home-host exemption: stays in blueId even though github.com -> profile.work rule exists
        assertEquals(
            NavigationDecision.AllowInApp("https://github.com/trending"),
            engine.evaluate(
                url = "https://github.com/trending",
                settings = CoreWebViewSettings(openLinks = OpenLinksMode.IN_APP),
                incognito = false,
                primaryHostEtldPlusOne = "github.com",
                specialUrlHandlers = emptyList(),
                currentSandboxId = blueId,
                isExplicitLiteAppHomeHost = true,
                domainContainmentResolver = resolver,
            ),
        )

        // External link matching a rule still routes to target sandbox
        assertEquals(
            NavigationDecision.RouteToSandbox(
                url = "https://gitlab.com/org/repo",
                targetSandboxId = workId,
                matchedPattern = "gitlab.com",
            ),
            engine.evaluate(
                url = "https://gitlab.com/org/repo",
                settings = CoreWebViewSettings(openLinks = OpenLinksMode.IN_APP),
                incognito = false,
                primaryHostEtldPlusOne = "github.com",
                specialUrlHandlers = emptyList(),
                currentSandboxId = blueId,
                isExplicitLiteAppHomeHost = false,
                domainContainmentResolver = resolver,
            ),
        )

        // Loop guard: URL owned by currentSandboxId never emits RouteToSandbox and stays in-app
        assertEquals(
            NavigationDecision.AllowInApp("https://owned.blue/dashboard"),
            engine.evaluate(
                url = "https://owned.blue/dashboard",
                settings = CoreWebViewSettings(openLinks = OpenLinksMode.BROWSER),
                incognito = false,
                primaryHostEtldPlusOne = "github.com",
                specialUrlHandlers = emptyList(),
                currentSandboxId = blueId,
                outboundContainmentMode = OutboundContainmentMode.BLOCK,
                domainContainmentResolver = resolver,
            ),
        )

        // CoreWebViewClient.computeIsExplicitLiteAppHomeHost helper check
        assertTrue(
            CoreWebViewClient.computeIsExplicitLiteAppHomeHost(
                url = "https://gist.github.com/user/123",
                isLaunchedExplicitlyByKey = true,
                assignedLiteAppSandboxKey = blueId.storageKey,
                currentSandboxId = blueId,
                primaryHostEtldPlusOne = "github.com",
                effectiveTldPlusOne = { host ->
                    if (host == "gist.github.com" || host == "github.com") "github.com" else "gitlab.com"
                },
            ),
        )
        assertFalse(
            CoreWebViewClient.computeIsExplicitLiteAppHomeHost(
                url = "https://gitlab.com/repo",
                isLaunchedExplicitlyByKey = true,
                assignedLiteAppSandboxKey = blueId.storageKey,
                currentSandboxId = blueId,
                primaryHostEtldPlusOne = "github.com",
                effectiveTldPlusOne = { host ->
                    if (host == "gist.github.com" || host == "github.com") "github.com" else "gitlab.com"
                },
            ),
        )
    }

    @Test
    fun evaluate_outboundContainmentModesAndIncognitoExemption_enforcesAllFourModes() {
        val workId = SandboxId.CustomProfile("profile.work")
        val outboundUrl = "https://news.ycombinator.com/item?id=1"

        assertEquals(
            NavigationDecision.AllowInApp(outboundUrl),
            engine.evaluate(
                url = outboundUrl,
                settings = CoreWebViewSettings(openLinks = OpenLinksMode.IN_APP),
                incognito = false,
                primaryHostEtldPlusOne = "slack.com",
                specialUrlHandlers = emptyList(),
                currentSandboxId = workId,
                outboundContainmentMode = OutboundContainmentMode.ALLOW_ALL,
            ),
        )
        assertEquals(
            NavigationDecision.RouteToIncognito(outboundUrl),
            engine.evaluate(
                url = outboundUrl,
                settings = CoreWebViewSettings(openLinks = OpenLinksMode.IN_APP),
                incognito = false,
                primaryHostEtldPlusOne = "slack.com",
                specialUrlHandlers = emptyList(),
                currentSandboxId = workId,
                outboundContainmentMode = OutboundContainmentMode.ROUTE_TO_INCOGNITO,
            ),
        )
        assertEquals(
            NavigationDecision.RouteExternalBrowser(outboundUrl),
            engine.evaluate(
                url = outboundUrl,
                settings = CoreWebViewSettings(openLinks = OpenLinksMode.IN_APP),
                incognito = false,
                primaryHostEtldPlusOne = "slack.com",
                specialUrlHandlers = emptyList(),
                currentSandboxId = workId,
                outboundContainmentMode = OutboundContainmentMode.ROUTE_EXTERNAL_BROWSER,
            ),
        )
        assertEquals(
            NavigationDecision.Blocked(outboundUrl, PageBlockReason.DOMAIN_CONTAINMENT),
            engine.evaluate(
                url = outboundUrl,
                settings = CoreWebViewSettings(openLinks = OpenLinksMode.IN_APP),
                incognito = false,
                primaryHostEtldPlusOne = "slack.com",
                specialUrlHandlers = emptyList(),
                currentSandboxId = workId,
                outboundContainmentMode = OutboundContainmentMode.BLOCK,
            ),
        )
        // Same-primary-site bypasses outbound containment
        assertEquals(
            NavigationDecision.AllowInApp("https://app.slack.com/client"),
            engine.evaluate(
                url = "https://app.slack.com/client",
                settings = CoreWebViewSettings(openLinks = OpenLinksMode.IN_APP),
                incognito = false,
                primaryHostEtldPlusOne = "slack.com",
                specialUrlHandlers = emptyList(),
                currentSandboxId = workId,
                outboundContainmentMode = OutboundContainmentMode.BLOCK,
            ),
        )
        // Incognito bypasses outbound containment and target handoffs
        assertEquals(
            NavigationDecision.AllowInApp(outboundUrl),
            engine.evaluate(
                url = outboundUrl,
                settings = CoreWebViewSettings(openLinks = OpenLinksMode.BROWSER),
                incognito = true,
                primaryHostEtldPlusOne = "slack.com",
                specialUrlHandlers = emptyList(),
                currentSandboxId = SandboxId.BuiltIn(Sandbox.INCOGNITO),
                outboundContainmentMode = OutboundContainmentMode.BLOCK,
                domainContainmentResolver = { DomainContainmentMatch("news.ycombinator.com", workId) },
            ),
        )
    }

    @Test
    fun trackingParamsDoNotBypassRouteToSandbox() {
        trackingEnabled = true
        val redId = SandboxId.BuiltIn(Sandbox.RED)
        val blueId = SandboxId.BuiltIn(Sandbox.BLUE)
        val decision = engine.evaluate(
            url = "https://blue-sandbox.example/?utm_source=1",
            settings = CoreWebViewSettings(openLinks = OpenLinksMode.IN_APP),
            incognito = false,
            primaryHostEtldPlusOne = "red-home.example",
            specialUrlHandlers = emptyList(),
            currentSandboxId = redId,
            domainContainmentResolver = { candidateUrl ->
                if ("blue-sandbox.example" in candidateUrl) {
                    DomainContainmentMatch("blue-sandbox.example", blueId)
                } else {
                    null
                }
            },
        )
        assertEquals(
            NavigationDecision.RouteToSandbox(
                url = "https://blue-sandbox.example/",
                targetSandboxId = blueId,
                matchedPattern = "blue-sandbox.example",
            ),
            decision,
        )
        assertEquals(listOf(1), recordedTrackingCounts)
    }

    @Test
    fun trackingParamsDoNotBypassOutboundBlockOrExternalBrowser() {
        trackingEnabled = true
        val redId = SandboxId.BuiltIn(Sandbox.RED)

        val blockedDecision = engine.evaluate(
            url = "https://external.example/?fbclid=1",
            settings = CoreWebViewSettings(openLinks = OpenLinksMode.IN_APP),
            incognito = false,
            primaryHostEtldPlusOne = "red-home.example",
            specialUrlHandlers = emptyList(),
            currentSandboxId = redId,
            outboundContainmentMode = OutboundContainmentMode.BLOCK,
        )
        assertEquals(
            NavigationDecision.Blocked("https://external.example/", PageBlockReason.DOMAIN_CONTAINMENT),
            blockedDecision,
        )

        val externalBrowserDecision = engine.evaluate(
            url = "https://external.example/?fbclid=1",
            settings = CoreWebViewSettings(openLinks = OpenLinksMode.BROWSER),
            incognito = false,
            primaryHostEtldPlusOne = "red-home.example",
            specialUrlHandlers = emptyList(),
            currentSandboxId = redId,
            outboundContainmentMode = OutboundContainmentMode.ALLOW_ALL,
        )
        assertEquals(
            NavigationDecision.RouteExternalBrowser("https://external.example/"),
            externalBrowserDecision,
        )
        assertEquals(listOf(1, 1), recordedTrackingCounts)
    }

    @Test
    fun redirectUnwrapReEvaluatesPlayStoreMalwareAndUnsafeScheme() {
        trackingEnabled = true

        val playStoreDecision = engine.evaluate(
            url = "https://www.google.com/url?q=https%3A%2F%2Fplay.google.com%2Fstore%2Fapps%2Fdetails%3Fid%3Dcom.foo",
            settings = CoreWebViewSettings(allowAppInstalls = false, openLinks = OpenLinksMode.IN_APP),
            incognito = false,
            primaryHostEtldPlusOne = "google.com",
            specialUrlHandlers = emptyList(),
        )
        assertEquals(
            NavigationDecision.Blocked(
                "https://play.google.com/store/apps/details?id=com.foo",
                PageBlockReason.APP_INSTALL_ATTEMPT,
            ),
            playStoreDecision,
        )

        val malwareDecision = engine.evaluate(
            url = "https://l.facebook.com/l.php?u=https%3A%2F%2Fblocked-malware.example%2F",
            settings = CoreWebViewSettings(blockMalware = true, openLinks = OpenLinksMode.IN_APP),
            incognito = false,
            primaryHostEtldPlusOne = "facebook.com",
            specialUrlHandlers = emptyList(),
        )
        assertEquals(
            NavigationDecision.Blocked(
                "https://blocked-malware.example/",
                PageBlockReason.CONTENT_BLOCKER,
            ),
            malwareDecision,
        )

        // Blocked redirector host itself is rejected immediately before unwrapping.
        val blockedRedirectorDecision = engine.evaluate(
            url = "https://blockedsite.com/url?q=https%3A%2F%2Fexample.com%2F",
            settings = CoreWebViewSettings(blockMalware = true, openLinks = OpenLinksMode.IN_APP),
            incognito = false,
            primaryHostEtldPlusOne = "example.com",
            specialUrlHandlers = emptyList(),
        )
        assertEquals(
            NavigationDecision.Blocked(
                "https://blockedsite.com/url?q=https%3A%2F%2Fexample.com%2F",
                PageBlockReason.CONTENT_BLOCKER,
            ),
            blockedRedirectorDecision,
        )

        // Even if a cleaner unwraps to an unsafe scheme like javascript:, Step 6 blocks it.
        val unsafeUnwrapEngine = NavigationDecisionEngine(
            contentBlocker = object : ContentBlockerEvaluator {
                override suspend fun ensureHydratedForSubresource(timeoutMs: Long) = Unit
                override fun isHostBlocked(host: String?, checkEtld: Boolean): Boolean = false
                override fun isUrlBlocked(url: String, checkEtld: Boolean): Boolean = false
                override fun effectiveTldPlusOne(host: String): String? = null
            },
            trackingCleaner = object : TrackingUrlCleaner {
                override fun isEnabled(): Boolean = true
                override suspend fun refreshEnabled() = Unit
                override fun cleanUrl(rawUrl: String): CleanedUrlResult = CleanedUrlResult(
                    cleanedUrl = "javascript:alert(1)",
                    changed = true,
                    removedParamCount = 0u,
                    finalHost = null,
                )
                override fun onTrackingParamsRemoved(removedCount: Int) = Unit
            },
            oAuthAllowlist = object : OAuthAllowlistEvaluator {
                override suspend fun warmUp() = Unit
                override fun isOAuthUrlImmediate(url: String): Boolean = false
            },
        )
        val unsafeUnwrapDecision = unsafeUnwrapEngine.evaluate(
            url = "https://redirector.example/?u=javascript%3Aalert(1)",
            settings = CoreWebViewSettings(allowAppLaunches = true, openLinks = OpenLinksMode.IN_APP),
            incognito = false,
            primaryHostEtldPlusOne = "redirector.example",
            specialUrlHandlers = emptyList(),
        )
        assertEquals(
            NavigationDecision.Blocked("javascript:alert(1)", PageBlockReason.NON_HTTP_URL),
            unsafeUnwrapDecision,
        )
    }

    @Test
    fun sameSiteTrackingCleaningStillReturnsReloadCleanedUrl() {
        trackingEnabled = true
        val redId = SandboxId.BuiltIn(Sandbox.RED)
        val decision = engine.evaluate(
            url = "https://red-home.example/page?utm_source=1",
            settings = CoreWebViewSettings(openLinks = OpenLinksMode.BROWSER),
            incognito = false,
            primaryHostEtldPlusOne = "red-home.example",
            specialUrlHandlers = emptyList(),
            currentSandboxId = redId,
            outboundContainmentMode = OutboundContainmentMode.BLOCK,
        )
        assertEquals(
            NavigationDecision.ReloadCleanedUrl("https://red-home.example/page", 1),
            decision,
        )
        // ReloadCleanedUrl relies on CoreWebViewClient.dispatchNavigationDecision for tracking count accounting.
        assertTrue(recordedTrackingCounts.isEmpty())
    }

    @Test
    fun redirectUnwrapDoesNotLeakExplicitLiteAppHomeHostExemption() {
        trackingEnabled = true
        val redId = SandboxId.BuiltIn(Sandbox.RED)
        val blueId = SandboxId.BuiltIn(Sandbox.BLUE)

        // Raw URL is on primaryHostEtldPlusOne ("google.com"), so CoreWebViewClient sets
        // isExplicitLiteAppHomeHost = true, but unwrap changes target to blue-sandbox.example.
        val routeToSandboxDecision = engine.evaluate(
            url = "https://www.google.com/url?q=https%3A%2F%2Fblue-sandbox.example%2F",
            settings = CoreWebViewSettings(openLinks = OpenLinksMode.IN_APP),
            incognito = false,
            primaryHostEtldPlusOne = "google.com",
            specialUrlHandlers = emptyList(),
            currentSandboxId = redId,
            outboundContainmentMode = OutboundContainmentMode.ALLOW_ALL,
            isExplicitLiteAppHomeHost = true,
            domainContainmentResolver = { candidateUrl ->
                if ("blue-sandbox.example" in candidateUrl) {
                    DomainContainmentMatch("blue-sandbox.example", blueId)
                } else {
                    null
                }
            },
        )
        assertEquals(
            NavigationDecision.RouteToSandbox(
                url = "https://blue-sandbox.example/",
                targetSandboxId = blueId,
                matchedPattern = "blue-sandbox.example",
            ),
            routeToSandboxDecision,
        )

        // Outbound containment block must also apply after unwrapping off google.com.
        val outboundBlockedDecision = engine.evaluate(
            url = "https://www.google.com/url?q=https%3A%2F%2Fexternal.example%2F",
            settings = CoreWebViewSettings(openLinks = OpenLinksMode.IN_APP),
            incognito = false,
            primaryHostEtldPlusOne = "google.com",
            specialUrlHandlers = emptyList(),
            currentSandboxId = redId,
            outboundContainmentMode = OutboundContainmentMode.BLOCK,
            isExplicitLiteAppHomeHost = true,
        )
        assertEquals(
            NavigationDecision.Blocked("https://external.example/", PageBlockReason.DOMAIN_CONTAINMENT),
            outboundBlockedDecision,
        )
    }

    @Test
    fun evaluate_intentUriGuards_enforcesAppInstallUnsafeSchemeMalwareProxyAndContainment() {
        val settingsInstallBlocked = CoreWebViewSettings(
            allowAppInstalls = false,
            allowAppLaunches = true,
            blockMalware = true,
        )

        // Play Store / market:// via intent:// blocked when allowAppInstalls = false
        assertEquals(
            NavigationDecision.Blocked(
                "intent://details?id=com.evil.app#Intent;scheme=market;end",
                PageBlockReason.APP_INSTALL_ATTEMPT,
            ),
            engine.evaluate(
                url = "intent://details?id=com.evil.app#Intent;scheme=market;end",
                settings = settingsInstallBlocked,
                incognito = false,
                primaryHostEtldPlusOne = "home.example",
                specialUrlHandlers = emptyList(),
            ),
        )
        assertEquals(
            NavigationDecision.Blocked(
                "intent://foo#Intent;package=com.android.vending;end",
                PageBlockReason.APP_INSTALL_ATTEMPT,
            ),
            engine.evaluate(
                url = "intent://foo#Intent;package=com.android.vending;end",
                settings = settingsInstallBlocked,
                incognito = false,
                primaryHostEtldPlusOne = "home.example",
                specialUrlHandlers = emptyList(),
            ),
        )
        val playFallbackIntent =
            "intent://open#Intent;S.browser_fallback_url=https%3A%2F%2Fplay.google.com%2Fstore%2Fapps%2Fdetails%3Fid%3Dcom.evil;end"
        assertEquals(
            NavigationDecision.Blocked(playFallbackIntent, PageBlockReason.APP_INSTALL_ATTEMPT),
            engine.evaluate(
                url = playFallbackIntent,
                settings = settingsInstallBlocked,
                incognito = false,
                primaryHostEtldPlusOne = "home.example",
                specialUrlHandlers = emptyList(),
            ),
        )

        // Unsafe inner schemes (javascript, about, file, content, data, blob, intent) blocked
        for (unsafeScheme in listOf("javascript", "about", "file", "content", "data", "blob", "intent")) {
            val intentUrl = "intent://x#Intent;scheme=$unsafeScheme;end"
            assertEquals(
                "Expected NON_HTTP_URL block for inner scheme=$unsafeScheme",
                NavigationDecision.Blocked(intentUrl, PageBlockReason.NON_HTTP_URL),
                engine.evaluate(
                    url = intentUrl,
                    settings = settingsInstallBlocked,
                    incognito = false,
                    primaryHostEtldPlusOne = "home.example",
                    specialUrlHandlers = emptyList(),
                ),
            )
        }

        // Malware host inside reconstructed URL or browser_fallback_url blocked when blockMalware = true
        val malwareReconstructedIntent = "intent://malware.example.org/path#Intent;scheme=https;end"
        assertEquals(
            NavigationDecision.Blocked(malwareReconstructedIntent, PageBlockReason.CONTENT_BLOCKER),
            engine.evaluate(
                url = malwareReconstructedIntent,
                settings = settingsInstallBlocked,
                incognito = false,
                primaryHostEtldPlusOne = "home.example",
                specialUrlHandlers = emptyList(),
            ),
        )
        val malwareFallbackIntent =
            "intent://x#Intent;S.browser_fallback_url=https%3A%2F%2Fmalware.example.org%2F;end"
        assertEquals(
            NavigationDecision.Blocked(malwareFallbackIntent, PageBlockReason.CONTENT_BLOCKER),
            engine.evaluate(
                url = malwareFallbackIntent,
                settings = settingsInstallBlocked,
                incognito = false,
                primaryHostEtldPlusOne = "home.example",
                specialUrlHandlers = emptyList(),
            ),
        )

        // OutboundContainmentMode.BLOCK rejects external HTTP(S) reconstructed or fallback URLs
        val externalIntent = "intent://external.example/open#Intent;scheme=https;end"
        assertEquals(
            NavigationDecision.Blocked(externalIntent, PageBlockReason.DOMAIN_CONTAINMENT),
            engine.evaluate(
                url = externalIntent,
                settings = settingsInstallBlocked,
                incognito = false,
                primaryHostEtldPlusOne = "home.example",
                specialUrlHandlers = emptyList(),
                outboundContainmentMode = OutboundContainmentMode.BLOCK,
            ),
        )
        val externalFallbackIntent =
            "intent://open#Intent;S.browser_fallback_url=https%3A%2F%2Fexternal.example%2F;end"
        assertEquals(
            NavigationDecision.Blocked(externalFallbackIntent, PageBlockReason.DOMAIN_CONTAINMENT),
            engine.evaluate(
                url = externalFallbackIntent,
                settings = settingsInstallBlocked,
                incognito = false,
                primaryHostEtldPlusOne = "home.example",
                specialUrlHandlers = emptyList(),
                outboundContainmentMode = OutboundContainmentMode.BLOCK,
            ),
        )

        // Proxy blocked rejects intent:// carrying HTTP(S) target or fallback
        assertEquals(
            NavigationDecision.Blocked(externalIntent, PageBlockReason.PROXY_UNAVAILABLE),
            engine.evaluate(
                url = externalIntent,
                settings = settingsInstallBlocked,
                incognito = false,
                primaryHostEtldPlusOne = "home.example",
                specialUrlHandlers = emptyList(),
                isProxyBlocked = true,
            ),
        )

        // Multiple #Intent; blocks must inspect the trailing #Intent; block (matching Intent.parseUri's lastIndexOf('#'))
        val smuggledMarket =
            "intent://home.example/#Intent;scheme=https;end;#Intent;scheme=market;package=com.android.vending;end"
        assertEquals(
            NavigationDecision.Blocked(smuggledMarket, PageBlockReason.APP_INSTALL_ATTEMPT),
            engine.evaluate(
                url = smuggledMarket,
                settings = settingsInstallBlocked,
                incognito = false,
                primaryHostEtldPlusOne = "home.example",
                specialUrlHandlers = emptyList(),
                outboundContainmentMode = OutboundContainmentMode.BLOCK,
            ),
        )
        val smuggledMalwareFallback =
            "intent://home.example/#Intent;scheme=https;end;#Intent;S.browser_fallback_url=https%3A%2F%2Fmalware.example.org%2F;end"
        assertEquals(
            NavigationDecision.Blocked(smuggledMalwareFallback, PageBlockReason.CONTENT_BLOCKER),
            engine.evaluate(
                url = smuggledMalwareFallback,
                settings = settingsInstallBlocked,
                incognito = false,
                primaryHostEtldPlusOne = "home.example",
                specialUrlHandlers = emptyList(),
            ),
        )
        val smuggledUnsafeScheme =
            "intent://home.example/#Intent;scheme=https;end;#Intent;scheme=javascript;end"
        assertEquals(
            NavigationDecision.Blocked(smuggledUnsafeScheme, PageBlockReason.NON_HTTP_URL),
            engine.evaluate(
                url = smuggledUnsafeScheme,
                settings = settingsInstallBlocked,
                incognito = false,
                primaryHostEtldPlusOne = "home.example",
                specialUrlHandlers = emptyList(),
            ),
        )
        val smuggledExternalFallback =
            "intent://home.example/#Intent;scheme=https;end;#Intent;S.browser_fallback_url=https%3A%2F%2Fexternal.example%2F;end"
        assertEquals(
            NavigationDecision.Blocked(smuggledExternalFallback, PageBlockReason.DOMAIN_CONTAINMENT),
            engine.evaluate(
                url = smuggledExternalFallback,
                settings = settingsInstallBlocked,
                incognito = false,
                primaryHostEtldPlusOne = "home.example",
                specialUrlHandlers = emptyList(),
                outboundContainmentMode = OutboundContainmentMode.BLOCK,
            ),
        )
    }

    @Test
    fun evaluate_etldNullFallback_keepsIpIpv6LocalhostAndIntranetAsSamePrimarySite() {
        val cases = listOf(
            "http://192.168.1.1:8080/settings" to "192.168.1.1",
            "http://[::1]:8080/settings" to "::1",
            "http://localhost:3000/a" to "localhost",
            "http://intranet/home" to "intranet",
        )
        for ((url, primaryHost) in cases) {
            assertEquals(
                "Expected AllowInApp under OutboundContainmentMode.BLOCK for $url",
                NavigationDecision.AllowInApp(url),
                engine.evaluate(
                    url = url,
                    settings = CoreWebViewSettings(openLinks = OpenLinksMode.IN_APP),
                    incognito = false,
                    primaryHostEtldPlusOne = primaryHost,
                    specialUrlHandlers = emptyList(),
                    outboundContainmentMode = OutboundContainmentMode.BLOCK,
                ),
            )
            assertEquals(
                "Expected AllowInApp under OpenLinksMode.BROWSER for $url",
                NavigationDecision.AllowInApp(url),
                engine.evaluate(
                    url = url,
                    settings = CoreWebViewSettings(openLinks = OpenLinksMode.BROWSER),
                    incognito = false,
                    primaryHostEtldPlusOne = primaryHost,
                    specialUrlHandlers = emptyList(),
                    outboundContainmentMode = OutboundContainmentMode.ALLOW_ALL,
                ),
            )
        }
    }

    @Test
    fun backslashAuthorityDelimiter_alignsIntentUriInspectorMalwareAndContainmentGuards() {
        val smuggledAttackerIntent = "intent://attacker.com\\@bank.example/path#Intent;scheme=https;end"
        val parsedAttacker = IntentUriInspector.parse(smuggledAttackerIntent)
        assertEquals("attacker.com", parsedAttacker?.authorityHost)
        assertEquals("https", parsedAttacker?.innerScheme)
        assertEquals("https://attacker.com\\@bank.example/path", parsedAttacker?.reconstructedUrl)

        val smuggledBankIntent = "intent://bank.example\\@attacker.com/path#Intent;scheme=https;end"
        val parsedBank = IntentUriInspector.parse(smuggledBankIntent)
        assertEquals("bank.example", parsedBank?.authorityHost)
        assertEquals("https", parsedBank?.innerScheme)
        assertEquals("https://bank.example\\@attacker.com/path", parsedBank?.reconstructedUrl)

        assertEquals(
            "bank.example",
            IntentUriInspector.parse("intent://bank.example:8443\\@attacker.com/path#Intent;scheme=https;end")?.authorityHost,
        )
        assertEquals(
            "2001:db8::1",
            IntentUriInspector.parse("intent://[2001:db8::1]\\@attacker.com/path#Intent;scheme=https;end")?.authorityHost,
        )
        assertEquals(
            "bank.example",
            IntentUriInspector.parse("intent://bank.example?q=a\\b#Intent;scheme=https;end")?.authorityHost,
        )
        assertNull(IntentUriInspector.parse("intent://\\@bank.example/path#Intent;scheme=https;end")?.authorityHost)

        val redId = SandboxId.BuiltIn(Sandbox.RED)
        val blueId = SandboxId.BuiltIn(Sandbox.BLUE)
        val containmentIndex = CompiledDomainContainmentIndex(
            listOf(SandboxDomainRule("bank.example", redId)),
        )

        // Direct HTTP(S) URLs against CompiledDomainContainmentIndex must match the real host before '\'.
        assertEquals(
            NavigationDecision.AllowInApp("https://attacker.com\\@bank.example/login"),
            engine.evaluate(
                url = "https://attacker.com\\@bank.example/login",
                settings = CoreWebViewSettings(openLinks = OpenLinksMode.IN_APP),
                incognito = false,
                primaryHostEtldPlusOne = "home.example",
                specialUrlHandlers = emptyList(),
                currentSandboxId = SandboxId.BuiltIn(Sandbox.DEFAULT),
                outboundContainmentMode = OutboundContainmentMode.ALLOW_ALL,
                domainContainmentResolver = containmentIndex::resolveOwner,
            ),
        )
        assertEquals(
            NavigationDecision.RouteToSandbox(
                url = "https://bank.example\\@attacker.com/login",
                targetSandboxId = redId,
                matchedPattern = "bank.example",
            ),
            engine.evaluate(
                url = "https://bank.example\\@attacker.com/login",
                settings = CoreWebViewSettings(openLinks = OpenLinksMode.IN_APP),
                incognito = false,
                primaryHostEtldPlusOne = "home.example",
                specialUrlHandlers = emptyList(),
                currentSandboxId = SandboxId.BuiltIn(Sandbox.DEFAULT),
                outboundContainmentMode = OutboundContainmentMode.ALLOW_ALL,
                domainContainmentResolver = containmentIndex::resolveOwner,
            ),
        )

        // intent:// containment guard under OutboundContainmentMode.BLOCK.
        val allowLaunchSettings = CoreWebViewSettings(
            allowAppInstalls = false,
            allowAppLaunches = true,
            blockMalware = true,
        )
        assertEquals(
            NavigationDecision.Blocked(smuggledAttackerIntent, PageBlockReason.DOMAIN_CONTAINMENT),
            engine.evaluate(
                url = smuggledAttackerIntent,
                settings = allowLaunchSettings,
                incognito = false,
                primaryHostEtldPlusOne = "bank.example",
                specialUrlHandlers = emptyList(),
                currentSandboxId = redId,
                outboundContainmentMode = OutboundContainmentMode.BLOCK,
                domainContainmentResolver = containmentIndex::resolveOwner,
            ),
        )
        assertEquals(
            NavigationDecision.LaunchNonHttpIntent(smuggledBankIntent),
            engine.evaluate(
                url = smuggledBankIntent,
                settings = allowLaunchSettings,
                incognito = false,
                primaryHostEtldPlusOne = "bank.example",
                specialUrlHandlers = emptyList(),
                currentSandboxId = redId,
                outboundContainmentMode = OutboundContainmentMode.BLOCK,
                domainContainmentResolver = containmentIndex::resolveOwner,
            ),
        )
        assertEquals(
            NavigationDecision.LaunchNonHttpIntent(smuggledBankIntent),
            engine.evaluate(
                url = smuggledBankIntent,
                settings = allowLaunchSettings,
                incognito = false,
                primaryHostEtldPlusOne = "home.example",
                specialUrlHandlers = emptyList(),
                currentSandboxId = redId,
                outboundContainmentMode = OutboundContainmentMode.BLOCK,
                domainContainmentResolver = containmentIndex::resolveOwner,
            ),
        )
        assertEquals(
            NavigationDecision.Blocked(smuggledBankIntent, PageBlockReason.DOMAIN_CONTAINMENT),
            engine.evaluate(
                url = smuggledBankIntent,
                settings = allowLaunchSettings,
                incognito = false,
                primaryHostEtldPlusOne = "home.example",
                specialUrlHandlers = emptyList(),
                currentSandboxId = blueId,
                outboundContainmentMode = OutboundContainmentMode.BLOCK,
                domainContainmentResolver = containmentIndex::resolveOwner,
            ),
        )

        // Malware guard on intent:// authorityHost without inner scheme= (reconstructedUrl == null) and with scheme=https.
        val malwareBeforeBackslashNoScheme = "intent://malware.example.org\\@bank.example/path#Intent;package=com.example.app;end"
        assertEquals(
            NavigationDecision.Blocked(malwareBeforeBackslashNoScheme, PageBlockReason.CONTENT_BLOCKER),
            engine.evaluate(
                url = malwareBeforeBackslashNoScheme,
                settings = allowLaunchSettings,
                incognito = false,
                primaryHostEtldPlusOne = "bank.example",
                specialUrlHandlers = emptyList(),
            ),
        )
        val malwareBeforeBackslashHttps = "intent://malware.example.org\\@bank.example/path#Intent;scheme=https;end"
        assertEquals(
            NavigationDecision.Blocked(malwareBeforeBackslashHttps, PageBlockReason.CONTENT_BLOCKER),
            engine.evaluate(
                url = malwareBeforeBackslashHttps,
                settings = allowLaunchSettings,
                incognito = false,
                primaryHostEtldPlusOne = "bank.example",
                specialUrlHandlers = emptyList(),
            ),
        )

        // HTTP(S) malware check treats '\' as authority terminator (matching Rust Url::parse & Chromium).
        val httpsMalwareBeforeBackslash = "https://malware.example.org\\@bank.example/login"
        assertEquals(
            NavigationDecision.Blocked(httpsMalwareBeforeBackslash, PageBlockReason.CONTENT_BLOCKER),
            engine.evaluate(
                url = httpsMalwareBeforeBackslash,
                settings = allowLaunchSettings,
                incognito = false,
                primaryHostEtldPlusOne = "bank.example",
                specialUrlHandlers = emptyList(),
            ),
        )
        val httpsMalwareAfterBackslash = "https://bank.example\\@malware.example.org/login"
        assertEquals(
            NavigationDecision.AllowInApp(httpsMalwareAfterBackslash),
            engine.evaluate(
                url = httpsMalwareAfterBackslash,
                settings = allowLaunchSettings,
                incognito = false,
                primaryHostEtldPlusOne = "bank.example",
                specialUrlHandlers = emptyList(),
                outboundContainmentMode = OutboundContainmentMode.BLOCK,
            ),
        )
        val nonMalwareBankIntentNoScheme = "intent://bank.example\\@attacker.com/path#Intent;package=com.example.app;end"
        assertEquals(
            NavigationDecision.LaunchNonHttpIntent(nonMalwareBankIntentNoScheme),
            engine.evaluate(
                url = nonMalwareBankIntentNoScheme,
                settings = allowLaunchSettings,
                incognito = false,
                primaryHostEtldPlusOne = "bank.example",
                specialUrlHandlers = emptyList(),
            ),
        )
    }
}
