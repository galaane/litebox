package ai.id.vasperalabs.litebox.workers

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import ai.id.vasperalabs.litebox.TestHttpFetcher
import ai.id.vasperalabs.litebox.core.database.DomainUserAgentRuleRepository
import ai.id.vasperalabs.litebox.core.model.CoreWebViewSettings
import ai.id.vasperalabs.litebox.core.model.DomainUserAgentRule
import ai.id.vasperalabs.litebox.core.network.OAuthHostsMatcher
import ai.id.vasperalabs.litebox.core.prefs.PrefsRepository
import ai.id.vasperalabs.litebox.openInMemoryLiteBoxDb
import ai.id.vasperalabs.litebox.openInMemoryPrefsDb
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import uniffi.litebox_core.resolveUserAgentWithMode
import uniffi.litebox_core.urlCacheMd532
import java.io.IOException

class EndpointUserAgentResolverTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var prefsDriver: JdbcSqliteDriver
    private lateinit var liteBoxDriver: JdbcSqliteDriver
    private lateinit var prefsRepository: PrefsRepository
    private lateinit var domainRuleRepository: DomainUserAgentRuleRepository

    @Before
    fun setUp() {
        val prefs = openInMemoryPrefsDb()
        prefsDriver = prefs.driver
        prefsRepository = PrefsRepository(prefs.db, ioDispatcher = testDispatcher)

        val liteBox = openInMemoryLiteBoxDb()
        liteBoxDriver = liteBox.driver
        domainRuleRepository = DomainUserAgentRuleRepository(liteBox.db, ioDispatcher = testDispatcher)
    }

    @After
    fun tearDown() {
        liteBoxDriver.close()
        prefsDriver.close()
    }

    @Test
    fun resolveForUrl_usesBaseLiteAppUaWithChromeMajorExpansionAndDesktopMode() = runTest(testDispatcher) {
        val resolver = createResolver(chromeMajorVersion = "135")
        val linuxChromeTemplate =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/{CHROME_MAJOR}.0.0.0 Safari/537.36"

        val expanded = resolver.resolveForUrl(
            url = "https://news.example.org/rss.xml",
            baseSettings = CoreWebViewSettings(userAgent = linuxChromeTemplate, desktopMode = false),
        )
        assertEquals(
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/135.0.0.0 Safari/537.36",
            expanded,
        )

        val desktopFallback = resolver.resolveForUrl(
            url = "https://news.example.org/monitor.html",
            baseSettings = CoreWebViewSettings(
                userAgent = CoreWebViewSettings.USER_AGENT_MOBILE,
                desktopMode = true,
            ),
        )
        assertEquals(
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/135.0.0.0 Safari/537.36",
            desktopFallback,
        )
    }

    @Test
    fun resolveForUrl_honorsDomainRuleOverrideOverBaseSettingsAndDesktopMode() = runTest(testDispatcher) {
        domainRuleRepository.upsertRule(
            DomainUserAgentRule(
                hostPattern = "*.override.example",
                userAgent = SAFARI_MAC_UA,
                enabled = true,
            ),
        )
        val resolver = createResolver(chromeMajorVersion = "135")
        val baseSettings = CoreWebViewSettings(
            userAgent = FIREFOX_LINUX_UA,
            desktopMode = true,
        )

        val overridden = resolver.resolveForUrl(
            url = "https://feeds.override.example/atom.xml",
            baseSettings = baseSettings,
        )
        assertEquals(SAFARI_MAC_UA, overridden)
    }

    @Test
    fun resolveForUrl_oauthCompatEnabledAndWarmUpFails_fallsBackGracefullyToChromeMobileWithoutThrowing() =
        runTest(testDispatcher) {
            val failingWarmUpMatcher = OAuthHostsMatcher(
                bundledJsonProvider = { """{"hosts":["accounts.google.com"]}""" },
                cacheDir = null,
                httpFetcher = failingHttpFetcher(),
                customUrlProvider = { throw IllegalStateException("remote custom URL lookup failed") },
                md5Hex32 = ::urlCacheMd532,
            )
            val resolver = createResolver(
                chromeMajorVersion = "135",
                oAuthHostsMatcher = failingWarmUpMatcher,
            )
            val baseSettings = CoreWebViewSettings(
                userAgent = FIREFOX_LINUX_UA,
                desktopMode = false,
            )

            // Default OAuth compat is true: even when warmUp throws internally, bundled OAuth hosts apply.
            val oauthResolved = resolver.resolveForUrl(
                url = "https://accounts.google.com/o/oauth2/v2/auth",
                baseSettings = baseSettings,
            )
            assertEquals(
                "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/135.0.0.0 Mobile Safari/537.36",
                oauthResolved,
            )

            // Explicit domain rule still wins over OAuth auto-fallback.
            domainRuleRepository.upsertRule(
                DomainUserAgentRule(
                    hostPattern = "accounts.google.com",
                    userAgent = SAFARI_MAC_UA,
                ),
            )
            assertEquals(
                SAFARI_MAC_UA,
                resolver.resolveForUrl("https://accounts.google.com/o/oauth2/v2/auth", baseSettings),
            )

            // Disabling OAuth compat falls back to base profile when no domain rule matches.
            domainRuleRepository.deleteRule("accounts.google.com")
            prefsRepository.setOAuthUaCompatEnabled(false)
            assertEquals(
                FIREFOX_LINUX_UA,
                resolver.resolveForUrl("https://accounts.google.com/o/oauth2/v2/auth", baseSettings),
            )
        }

    @Test
    fun resolveForUrl_stripsCrAndLfFromResolvedUserAgent() = runTest(testDispatcher) {
        val resolver = EndpointUserAgentResolver(
            domainUserAgentRuleRepository = domainRuleRepository,
            prefsRepository = prefsRepository,
            oAuthHostsMatcher = createBundledOnlyMatcher(),
            chromeMajorVersionProvider = { "135" },
            resolveUserAgentFn = { major, value, desktop ->
                resolveUserAgentWithMode(major, value, desktop).copy(
                    userAgent = "  CustomAgent/1.0\r\nX-Injected: evil\nTail  ",
                )
            },
            ioDispatcher = testDispatcher,
        )

        val resolved = resolver.resolveForUrl(
            url = "https://feeds.example.org/rss.xml",
            baseSettings = CoreWebViewSettings(),
        )
        assertEquals("CustomAgent/1.0 X-Injected: evil Tail", resolved)
        assertFalse('\r' in resolved)
        assertFalse('\n' in resolved)
    }

    @Test
    fun resolveForUrl_propagatesCancellationExceptionFromWarmUp() = runTest(testDispatcher) {
        val cancellingMatcher = OAuthHostsMatcher(
            bundledJsonProvider = { """{"hosts":["accounts.google.com"]}""" },
            cacheDir = null,
            httpFetcher = failingHttpFetcher(),
            customUrlProvider = { throw CancellationException("cancelled during warmUp") },
            md5Hex32 = ::urlCacheMd532,
        )
        val resolver = createResolver(
            chromeMajorVersion = "135",
            oAuthHostsMatcher = cancellingMatcher,
        )

        var cancelled = false
        try {
            resolver.resolveForUrl(
                url = "https://accounts.google.com/signin",
                baseSettings = CoreWebViewSettings(userAgent = FIREFOX_LINUX_UA),
            )
        } catch (_: CancellationException) {
            cancelled = true
        }
        assertTrue(cancelled)
    }

    @Test
    fun resolveForUrl_prefersV2RepositoryAndRunsMigrationOnIoDispatcher() = runTest(testDispatcher) {
            val liteBox = openInMemoryLiteBoxDb()
            val liteBoxDriver = liteBox.driver
            try {
                val v2Repo = ai.id.vasperalabs.litebox.core.database.DomainUserAgentRuleRepository(liteBox.db, ioDispatcher = testDispatcher)
            v2Repo.upsertRule(
                DomainUserAgentRule(
                    hostPattern = "*.v2.example",
                    userAgent = SAFARI_MAC_UA,
                    enabled = true,
                ),
            )
            var migratedCalls = 0
            val resolver = EndpointUserAgentResolver(
                prefsRepository = prefsRepository,
                oAuthHostsMatcher = createBundledOnlyMatcher(),
                chromeMajorVersionProvider = { "135" },
                resolveUserAgentFn = ::resolveUserAgentWithMode,
                ioDispatcher = testDispatcher,
                domainUserAgentRuleRepository = v2Repo,
                ensureMigratedFn = { migratedCalls++ },
            )

            val resolved = resolver.resolveForUrl(
                url = "https://sub.v2.example/feed.xml",
                baseSettings = CoreWebViewSettings(userAgent = FIREFOX_LINUX_UA),
            )
            assertEquals(1, migratedCalls)
            assertEquals(SAFARI_MAC_UA, resolved)
        } finally {
            liteBoxDriver.close()
        }
    }

    private fun createResolver(
        chromeMajorVersion: String = "135",
        oAuthHostsMatcher: OAuthHostsMatcher = createBundledOnlyMatcher(),
    ): EndpointUserAgentResolver = EndpointUserAgentResolver(
        domainUserAgentRuleRepository = domainRuleRepository,
        prefsRepository = prefsRepository,
        oAuthHostsMatcher = oAuthHostsMatcher,
        chromeMajorVersionProvider = { chromeMajorVersion },
        resolveUserAgentFn = ::resolveUserAgentWithMode,
        ioDispatcher = testDispatcher,
    )

    private fun createBundledOnlyMatcher(): OAuthHostsMatcher = OAuthHostsMatcher(
        bundledJsonProvider = { """{"hosts":["accounts.google.com"]}""" },
        cacheDir = null,
        httpFetcher = failingHttpFetcher(),
        md5Hex32 = ::urlCacheMd532,
    )

    private fun failingHttpFetcher(): TestHttpFetcher = TestHttpFetcher(
        onFetch = { _, _, _, _ -> Result.failure(IOException("offline test")) },
    )

    private companion object {
        const val FIREFOX_LINUX_UA =
            "Mozilla/5.0 (X11; Linux x86_64; rv:136.0) Gecko/20100101 Firefox/136.0"
        const val SAFARI_MAC_UA =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_7_1) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.1 Safari/605.1.15"
    }
}
