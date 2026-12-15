package ai.id.vasperalabs.litebox.core.webview

import android.content.Intent
import android.net.Uri
import ai.id.vasperalabs.litebox.core.model.CoreWebViewSettings
import ai.id.vasperalabs.litebox.core.model.OpenLinksMode
import ai.id.vasperalabs.litebox.core.model.OutboundContainmentMode
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.litebox_core.CleanedUrlResult

class CoreWebViewClientTest {
    @Test
    fun evaluateSubresourceBlocked_whenIsHostBlockedThrows_failsOpenToFalse() {
        val illegalStateBlocker = FakeContentBlockerEvaluator(
            isHostBlockedFn = { _, _ -> throw IllegalStateException("blocker init failed") },
        )
        assertFalse(CoreWebViewClient.evaluateSubresourceBlocked(illegalStateBlocker, "ads.example"))

        val linkageErrorBlocker = FakeContentBlockerEvaluator(
            isHostBlockedFn = { _, _ -> throw UnsatisfiedLinkError("native lib missing") },
        )
        assertFalse(CoreWebViewClient.evaluateSubresourceBlocked(linkageErrorBlocker, "ads.example"))
    }

    @Test
    fun evaluateSubresourceBlocked_whenHydrationThrows_stillChecksHostBlocking() {
        val blocker = FakeContentBlockerEvaluator(
            ensureHydratedFn = { throw IllegalStateException("hydration failed") },
            isHostBlockedFn = { _, _ -> true },
        )
        assertTrue(CoreWebViewClient.evaluateSubresourceBlocked(blocker, "ads.example"))
        assertFalse(blocker.isHydrated())
    }

    @Test
    fun evaluateSubresourceBlocked_whenAlreadyHydrated_skipsSuspendingHydration() {
        var hydrated = false
        var ensureHydratedCalls = 0
        var blockingCalls = 0
        val blocker = object : ContentBlockerEvaluator {
            override fun isHydrated(): Boolean = hydrated

            override suspend fun ensureHydratedForSubresource(timeoutMs: Long) {
                ensureHydratedCalls++
                hydrated = true
            }

            override fun ensureHydratedForSubresourceBlocking(timeoutMs: Long) {
                blockingCalls++
                super.ensureHydratedForSubresourceBlocking(timeoutMs)
            }

            override fun isHostBlocked(host: String?, checkEtld: Boolean): Boolean = host == "ads.example"

            override fun isUrlBlocked(url: String, checkEtld: Boolean): Boolean = false

            override fun effectiveTldPlusOne(host: String): String? = null
        }

        repeat(5) {
            assertTrue(CoreWebViewClient.evaluateSubresourceBlocked(blocker, "ads.example"))
        }
        assertEquals(1, ensureHydratedCalls)
        assertEquals(1, blockingCalls)
    }

    @Test
    fun evaluateSubresourceBlocked_passesCheckEtldTrueAndReturnsResult() {
        var observedCheckEtld: Boolean? = null
        val blockingEvaluator = FakeContentBlockerEvaluator(
            isHostBlockedFn = { _, checkEtld ->
                observedCheckEtld = checkEtld
                true
            },
        )
        assertTrue(CoreWebViewClient.evaluateSubresourceBlocked(blockingEvaluator, "ads.example"))
        assertTrue(observedCheckEtld == true)

        observedCheckEtld = null
        val allowingEvaluator = FakeContentBlockerEvaluator(
            isHostBlockedFn = { _, checkEtld ->
                observedCheckEtld = checkEtld
                false
            },
        )
        assertFalse(CoreWebViewClient.evaluateSubresourceBlocked(allowingEvaluator, "safe.example"))
        assertTrue(observedCheckEtld == true)
    }

    @Test
    fun dispatchNavigationDecision_allowInApp_returnsFalseWithoutCallingPostLoadUrl() {
        val postedLoads = mutableListOf<Pair<String, Map<String, String>>>()
        val deps = createDependencies()
        val callbacks = object : WebViewHostCallbacks {}

        for (url in listOf("https://other.example/redirect", "http://example.com/step", "about:blank")) {
            val handled = CoreWebViewClient.dispatchNavigationDecision(
                decision = NavigationDecision.AllowInApp(url),
                dependencies = deps,
                callbacks = callbacks,
                extraHeadersProvider = { mapOf("Sec-CH-UA" to "\"Chromium\"") },
                postLoadUrl = { targetUrl, headers -> postedLoads += targetUrl to headers },
                launchSpecialHandler = { _, _ -> },
            )
            assertFalse("Expected AllowInApp($url) to let Chromium handle navigation natively", handled)
        }
        assertTrue("AllowInApp must never call loadUrl synchronously or via postLoadUrl", postedLoads.isEmpty())
    }

    @Test
    fun dispatchNavigationDecision_reloadCleanedUrl_recordsCountPostsCleanedLoadAndReturnsTrue() {
        val recordedCounts = mutableListOf<Int>()
        val postedLoads = mutableListOf<Pair<String, Map<String, String>>>()
        val expectedHeaders = mapOf("Save-Data" to "on", "Sec-CH-UA-Mobile" to "?1")
        val deps = createDependencies(onTrackingRemoved = { count -> recordedCounts += count })

        val handled = CoreWebViewClient.dispatchNavigationDecision(
            decision = NavigationDecision.ReloadCleanedUrl(
                cleanedUrl = "https://other.example/landing?id=7",
                removedParamCount = 2,
            ),
            dependencies = deps,
            callbacks = object : WebViewHostCallbacks {},
            extraHeadersProvider = { expectedHeaders },
            postLoadUrl = { targetUrl, headers -> postedLoads += targetUrl to headers },
            launchSpecialHandler = { _, _ -> },
        )

        assertTrue(handled)
        assertEquals(listOf(2), recordedCounts)
        assertEquals(listOf("https://other.example/landing?id=7" to expectedHeaders), postedLoads)
    }

    @Test
    fun dispatchNavigationDecision_routeExternalBrowser_respectsHostHandlerBeforeFallback() {
        val launchedFallbackUrls = mutableListOf<String>()
        val hostHandledUrls = mutableListOf<String>()
        val deps = createDependencies(onLaunchExternalHttp = { url ->
            launchedFallbackUrls += url
            true
        })

        val handledByHost = CoreWebViewClient.dispatchNavigationDecision(
            decision = NavigationDecision.RouteExternalBrowser("https://external.example/a"),
            dependencies = deps,
            callbacks = object : WebViewHostCallbacks {
                override fun onOpenExternalHttpUrl(url: String): Boolean {
                    hostHandledUrls += url
                    return true
                }
            },
            extraHeadersProvider = { emptyMap() },
            postLoadUrl = { _, _ -> },
            launchSpecialHandler = { _, _ -> },
        )
        assertTrue(handledByHost)
        assertEquals(listOf("https://external.example/a"), hostHandledUrls)
        assertTrue(launchedFallbackUrls.isEmpty())

        val handledViaFallback = CoreWebViewClient.dispatchNavigationDecision(
            decision = NavigationDecision.RouteExternalBrowser("https://external.example/b"),
            dependencies = deps,
            callbacks = object : WebViewHostCallbacks {
                override fun onOpenExternalHttpUrl(url: String): Boolean = false
            },
            extraHeadersProvider = { emptyMap() },
            postLoadUrl = { _, _ -> },
            launchSpecialHandler = { _, _ -> },
        )
        assertTrue(handledViaFallback)
        assertEquals(listOf("https://external.example/b"), launchedFallbackUrls)
    }

    @Test
    fun dispatchNavigationDecision_routeToSandboxAndRouteToIncognito_invokeCallbacksAndCancelLoad() {
        val routedSandboxes = mutableListOf<Triple<String, SandboxId, String>>()
        val routedIncognito = mutableListOf<String>()
        val deps = createDependencies()
        val callbacks = object : WebViewHostCallbacks {
            override fun onRouteToSandbox(url: String, targetSandboxId: SandboxId, matchedPattern: String) {
                routedSandboxes += Triple(url, targetSandboxId, matchedPattern)
            }

            override fun onRouteToIncognito(url: String) {
                routedIncognito += url
            }
        }

        val workId = SandboxId.CustomProfile("profile.work")
        assertTrue(
            CoreWebViewClient.dispatchNavigationDecision(
                decision = NavigationDecision.RouteToSandbox(
                    url = "https://jira.work.example/issue/1",
                    targetSandboxId = workId,
                    matchedPattern = "*.work.example",
                ),
                dependencies = deps,
                callbacks = callbacks,
                extraHeadersProvider = { emptyMap() },
                postLoadUrl = { _, _ -> },
                launchSpecialHandler = { _, _ -> },
            ),
        )
        assertEquals(
            listOf(Triple("https://jira.work.example/issue/1", workId, "*.work.example")),
            routedSandboxes,
        )

        assertTrue(
            CoreWebViewClient.dispatchNavigationDecision(
                decision = NavigationDecision.RouteToIncognito("https://outbound.example/post"),
                dependencies = deps,
                callbacks = callbacks,
                extraHeadersProvider = { emptyMap() },
                postLoadUrl = { _, _ -> },
                launchSpecialHandler = { _, _ -> },
            ),
        )
        assertEquals(listOf("https://outbound.example/post"), routedIncognito)
    }

    @Test
    fun shouldBlockHttpForProxy_blocksHttpAndHttpsOnlyWhenProxyGateActive() {
        val blockedGate = object : ProxyGateProvider {
            override fun isProxyBlocked(): Boolean = true
        }
        val openGate = object : ProxyGateProvider {
            override fun isProxyBlocked(): Boolean = false
        }

        assertTrue(CoreWebViewClient.shouldBlockHttpForProxy(blockedGate, "https"))
        assertTrue(CoreWebViewClient.shouldBlockHttpForProxy(blockedGate, "HTTP"))
        assertFalse(CoreWebViewClient.shouldBlockHttpForProxy(blockedGate, "data"))
        assertFalse(CoreWebViewClient.shouldBlockHttpForProxy(blockedGate, null))
        assertFalse(CoreWebViewClient.shouldBlockHttpForProxy(openGate, "https"))
    }

    @Test
    fun computeIsExplicitLiteAppHomeHost_etldNullFallback_matchesIpIpv6LocalhostAndIntranet() {
        val blueId = SandboxId.BuiltIn(ai.id.vasperalabs.litebox.core.model.Sandbox.BLUE)
        val cases = listOf(
            "http://192.168.1.1:8080/settings" to "192.168.1.1",
            "http://[::1]:8080/settings" to "::1",
            "http://localhost:3000/a" to "localhost",
            "http://intranet/home" to "intranet",
        )
        for ((url, primaryHost) in cases) {
            assertTrue(
                "Expected true when effectiveTldPlusOne returns null for $url",
                CoreWebViewClient.computeIsExplicitLiteAppHomeHost(
                    url = url,
                    isLaunchedExplicitlyByKey = true,
                    assignedLiteAppSandboxKey = blueId.storageKey,
                    currentSandboxId = blueId,
                    primaryHostEtldPlusOne = primaryHost,
                    effectiveTldPlusOne = { null },
                ),
            )
        }
        assertFalse(
            CoreWebViewClient.computeIsExplicitLiteAppHomeHost(
                url = "http://192.168.1.2:8080/settings",
                isLaunchedExplicitlyByKey = true,
                assignedLiteAppSandboxKey = blueId.storageKey,
                currentSandboxId = blueId,
                primaryHostEtldPlusOne = "192.168.1.1",
                effectiveTldPlusOne = { null },
            ),
        )
    }

    @Test
    fun primaryHostEtldPlusOneProvider_updatesIsSamePrimarySiteAndExplicitHomeHostWithoutNewClient() {
        val blueId = SandboxId.BuiltIn(Sandbox.BLUE)
        val deps = createDependencies(
            effectiveTldPlusOneFn = { host ->
                host.split('.').takeLast(2).joinToString(".")
            },
        )
        val navEngine = NavigationDecisionEngine(
            contentBlocker = deps.contentBlocker,
            trackingCleaner = deps.trackingCleaner,
            oAuthAllowlist = deps.oAuthAllowlist,
        )
        val settings = CoreWebViewSettings(
            blockMalware = false,
            openLinks = OpenLinksMode.BROWSER,
        )
        var livePrimaryHost: String? = "alpha.example"
        val hostProvider: () -> String? = { livePrimaryHost }

        val alphaBefore = CoreWebViewClient.evaluateNavigationRequest(
            url = "https://app.alpha.example/home",
            dependencies = deps,
            navigationEngine = navEngine,
            incognito = false,
            primaryHostEtldPlusOneProvider = hostProvider,
            settings = settings,
            currentSandboxId = blueId,
            outboundContainmentMode = OutboundContainmentMode.ROUTE_TO_INCOGNITO,
            isLaunchedExplicitlyByKey = true,
            assignedLiteAppSandboxKey = blueId.storageKey,
        )
        assertEquals(NavigationDecision.AllowInApp("https://app.alpha.example/home"), alphaBefore)

        val betaBefore = CoreWebViewClient.evaluateNavigationRequest(
            url = "https://app.beta.example/home",
            dependencies = deps,
            navigationEngine = navEngine,
            incognito = false,
            primaryHostEtldPlusOneProvider = hostProvider,
            settings = settings,
            currentSandboxId = blueId,
            outboundContainmentMode = OutboundContainmentMode.ROUTE_TO_INCOGNITO,
            isLaunchedExplicitlyByKey = true,
            assignedLiteAppSandboxKey = blueId.storageKey,
        )
        assertEquals(NavigationDecision.RouteToIncognito("https://app.beta.example/home"), betaBefore)

        // Mutate the live provider return value without reconstructing client/engine.
        livePrimaryHost = "beta.example"

        val betaAfter = CoreWebViewClient.evaluateNavigationRequest(
            url = "https://app.beta.example/home",
            dependencies = deps,
            navigationEngine = navEngine,
            incognito = false,
            primaryHostEtldPlusOneProvider = hostProvider,
            settings = settings,
            currentSandboxId = blueId,
            outboundContainmentMode = OutboundContainmentMode.ROUTE_TO_INCOGNITO,
            isLaunchedExplicitlyByKey = true,
            assignedLiteAppSandboxKey = blueId.storageKey,
        )
        assertEquals(NavigationDecision.AllowInApp("https://app.beta.example/home"), betaAfter)

        val alphaAfter = CoreWebViewClient.evaluateNavigationRequest(
            url = "https://app.alpha.example/home",
            dependencies = deps,
            navigationEngine = navEngine,
            incognito = false,
            primaryHostEtldPlusOneProvider = hostProvider,
            settings = settings,
            currentSandboxId = blueId,
            outboundContainmentMode = OutboundContainmentMode.ROUTE_TO_INCOGNITO,
            isLaunchedExplicitlyByKey = true,
            assignedLiteAppSandboxKey = blueId.storageKey,
        )
        assertEquals(NavigationDecision.RouteToIncognito("https://app.alpha.example/home"), alphaAfter)
    }

    private fun createDependencies(
        onTrackingRemoved: (Int) -> Unit = {},
        onLaunchExternalHttp: (String) -> Boolean = { true },
        effectiveTldPlusOneFn: (String) -> String? = { null },
    ): WebViewDependencies = WebViewDependencies(
        contentBlocker = FakeContentBlockerEvaluator(effectiveTldPlusOneFn = effectiveTldPlusOneFn),
        trackingCleaner = object : TrackingUrlCleaner {
            override fun isEnabled(): Boolean = false
            override suspend fun refreshEnabled() = Unit
            override fun cleanUrl(rawUrl: String): CleanedUrlResult = CleanedUrlResult(
                cleanedUrl = rawUrl,
                changed = false,
                removedParamCount = 0u,
                finalHost = null,
            )
            override fun onTrackingParamsRemoved(removedCount: Int) = onTrackingRemoved(removedCount)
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
            override fun launchExternalHttpUrl(url: String): Boolean = onLaunchExternalHttp(url)
        },
        chromeMajorVersionProvider = { "131" },
        searchTemplateProvider = { "https://example.com/search?q=" },
    )

    private class FakeContentBlockerEvaluator(
        private val ensureHydratedFn: suspend (Long) -> Unit = {},
        private val isHostBlockedFn: (String?, Boolean) -> Boolean = { _, _ -> false },
        private val effectiveTldPlusOneFn: (String) -> String? = { null },
    ) : ContentBlockerEvaluator {
        override suspend fun ensureHydratedForSubresource(timeoutMs: Long) {
            ensureHydratedFn(timeoutMs)
        }

        override fun isHostBlocked(host: String?, checkEtld: Boolean): Boolean =
            isHostBlockedFn(host, checkEtld)

        override fun isUrlBlocked(url: String, checkEtld: Boolean): Boolean = false

        override fun effectiveTldPlusOne(host: String): String? = effectiveTldPlusOneFn(host)
    }
}
