package ai.id.vasperalabs.litebox.workers

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import ai.id.vasperalabs.litebox.TestHttpFetcher
import ai.id.vasperalabs.litebox.core.database.FeedRepository
import ai.id.vasperalabs.litebox.core.database.LiteAppRepository
import ai.id.vasperalabs.litebox.openInMemoryLiteBoxDb
import ai.id.vasperalabs.litebox.openInMemoryPrefsDb
import ai.id.vasperalabs.litebox.core.model.CoreWebViewSettings
import ai.id.vasperalabs.litebox.core.model.DomainUserAgentRule
import ai.id.vasperalabs.litebox.core.model.EnabledEndpoint
import ai.id.vasperalabs.litebox.core.model.Endpoint
import ai.id.vasperalabs.litebox.core.model.EndpointRole
import ai.id.vasperalabs.litebox.core.model.FeedEntry
import ai.id.vasperalabs.litebox.core.model.LiteApp
import ai.id.vasperalabs.litebox.core.model.ProxyScheme
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.model.SandboxPolicy
import ai.id.vasperalabs.litebox.core.model.SandboxProxyConfig
import ai.id.vasperalabs.litebox.core.network.HttpFetchResult
import ai.id.vasperalabs.litebox.core.network.HttpFetcher
import ai.id.vasperalabs.litebox.core.network.OAuthHostsMatcher
import ai.id.vasperalabs.litebox.core.database.DomainUserAgentRuleRepository
import ai.id.vasperalabs.litebox.core.prefs.PrefsRepository
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import uniffi.litebox_core.FeedArticleItem
import uniffi.litebox_core.deduplicateTitleIndices
import uniffi.litebox_core.extractMonitorEntries
import uniffi.litebox_core.parseSyndicationFeed
import uniffi.litebox_core.resolveUserAgentWithMode
import uniffi.litebox_core.urlCacheMd532
import java.io.IOException

class FeedSyncCoordinatorTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var liteBoxDriver: JdbcSqliteDriver
    private lateinit var prefsDriver: JdbcSqliteDriver
    private lateinit var liteAppRepository: LiteAppRepository
    private lateinit var feedRepository: FeedRepository
    private lateinit var prefsRepository: PrefsRepository
    private lateinit var domainRuleRepository: DomainUserAgentRuleRepository

    private val rustFeedParserBridge = object : FeedParserBridge {
        override suspend fun parseSyndicationFeed(
            feedBytes: ByteArray,
            sourceUrl: String,
            nowMs: Long,
        ): List<FeedArticleItem> = uniffi.litebox_core.parseSyndicationFeed(feedBytes, sourceUrl, nowMs)

        override suspend fun extractMonitorEntries(
            html: String,
            pageUrl: String,
            cssSelector: String?,
            nowMs: Long,
        ): List<FeedArticleItem> =
            uniffi.litebox_core.extractMonitorEntries(html, pageUrl, cssSelector, nowMs)

        override suspend fun deduplicateTitleIndices(
            candidateTitles: List<String>,
            existingTitles: List<String>,
        ): List<Int> = uniffi.litebox_core.deduplicateTitleIndices(candidateTitles, existingTitles)
            .map { it.toInt() }
    }

    @Before
    fun setUp() {
        val liteBox = openInMemoryLiteBoxDb()
        liteBoxDriver = liteBox.driver
        val liteBoxDb = liteBox.db
        liteAppRepository = LiteAppRepository(liteBoxDb, liteBoxDriver, testDispatcher)
        feedRepository = FeedRepository(liteBoxDb, testDispatcher)

        val prefs = openInMemoryPrefsDb()
        prefsDriver = prefs.driver
        prefsRepository = PrefsRepository(prefs.db, ioDispatcher = testDispatcher)
        domainRuleRepository = DomainUserAgentRuleRepository(liteBoxDb, ioDispatcher = testDispatcher)
    }

    @After
    fun tearDown() {
        liteBoxDriver.close()
        prefsDriver.close()
    }

    @Test
    fun sync_notificationsDisabled_returnsDisabledWithoutFetchingNetwork() = runTest(testDispatcher) {
        val feedUrl = "https://news.example/rss.xml"
        seedLiteAppWithEndpoint(
            liteAppKey = "news-app",
            liteAppName = "News App",
            role = EndpointRole.FEED,
            url = feedUrl,
            endpointName = "Top Stories",
        )
        prefsRepository.setFeedNotificationsEnabled(false)

        val fakeFetcher = TestHttpFetcher { url, _, _, _ ->
            Result.failure(AssertionError("Network must not be called when disabled: $url"))
        }
        val fakePresenter = FakeFeedNotificationPresenter(canPost = true)
        val coordinator = createCoordinator(fakeFetcher, fakePresenter)

        val outcome = coordinator.sync()

        assertEquals(FeedSyncOutcome.Disabled, outcome)
        assertTrue(fakeFetcher.recordedCalls.isEmpty())
        assertTrue(fakePresenter.presentedBatches.isEmpty())
        assertTrue(feedRepository.getEntriesForFeed(feedUrl).isEmpty())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun sync_overlappingConcurrentCalls_serializesWithSingleFlightMutex() = runTest(testDispatcher) {
        val feedUrl = "https://mutex.example/rss.xml"
        seedLiteAppWithEndpoint(
            liteAppKey = "mutex-app",
            liteAppName = "Mutex App",
            role = EndpointRole.FEED,
            url = feedUrl,
            endpointName = "Mutex Feed",
        )

        val gate = CompletableDeferred<Result<HttpFetchResult>>()
        var fetchAttempt = 0
        val fakeFetcher = TestHttpFetcher { url, _, _, _ ->
            fetchAttempt++
            if (fetchAttempt == 1) {
                gate.await()
            } else {
                Result.success(
                    HttpFetchResult(
                        statusCode = 200,
                        finalUrl = url,
                        bodyBytes = singleItemRss("Follow-Up Story", "/posts/2"),
                        contentType = "application/rss+xml",
                    ),
                )
            }
        }
        val fakePresenter = FakeFeedNotificationPresenter(canPost = true)
        val coordinator = createCoordinator(
            httpFetcher = fakeFetcher,
            notificationPresenter = fakePresenter,
            clock = { 1_750_000_000_000L },
        )

        val firstDeferred = async { coordinator.sync() }
        runCurrent()

        val overlappingOutcome = coordinator.sync()
        assertEquals(FeedSyncOutcome.AlreadyRunning, overlappingOutcome)

        gate.complete(
            Result.success(
                HttpFetchResult(
                    statusCode = 200,
                    finalUrl = feedUrl,
                    bodyBytes = singleItemRss("Initial Mutex Story", "/posts/1"),
                    contentType = "application/rss+xml",
                ),
            ),
        )

        val firstOutcome = firstDeferred.await()
        assertEquals(FeedSyncOutcome.Completed(insertedCount = 1, notifiedCount = 1), firstOutcome)

        val subsequentOutcome = coordinator.sync()
        assertEquals(FeedSyncOutcome.Completed(insertedCount = 1, notifiedCount = 1), subsequentOutcome)
        assertEquals(2, feedRepository.getEntriesForFeed(feedUrl).size)
    }

    @Test
    fun sync_rssFeedAndCssMonitor_parsesInRustDeduplicatesAndDispatchesNotifications() = runTest(testDispatcher) {
        val nowMs = 1_750_000_000_000L
        val feedUrl = "https://tech.example/feed.xml"
        val monitorUrl = "https://tech.example/releases"
        val monitorUa = "LiteBoxMonitor/1.0"

        liteAppRepository.upsertLiteApp(
            LiteApp(
                key = "tech-app",
                name = "Tech Digest",
                startUrl = "https://tech.example/",
                themeColorHex = "#1565C0",
            ),
        )
        liteAppRepository.insertEndpoint(
            Endpoint(
                liteAppKey = "tech-app",
                role = EndpointRole.FEED,
                url = feedUrl,
                enabled = true,
                name = "RSS Feed",
            ),
        )
        liteAppRepository.insertEndpoint(
            Endpoint(
                liteAppKey = "tech-app",
                role = EndpointRole.MONITOR,
                url = monitorUrl,
                enabled = true,
                name = "Release Monitor",
                selector = ".release-card",
            ),
        )

        var runNumber = 1
        val fakeFetcher = TestHttpFetcher { url, _, _, _ ->
            when (url) {
                feedUrl -> {
                    val title = if (runNumber == 1) {
                        "Kernel 6.18 Security Release"
                    } else {
                        "Kernel 6.18 Security Release!"
                    }
                    Result.success(
                        HttpFetchResult(
                            statusCode = 200,
                            finalUrl = url,
                            bodyBytes = singleItemRss(title, "/kernel-6-18"),
                            contentType = "application/rss+xml; charset=utf-8",
                        ),
                    )
                }

                monitorUrl -> Result.success(
                    HttpFetchResult(
                        statusCode = 200,
                        finalUrl = url,
                        bodyBytes = """
                            <html><body>
                              <div class="release-card">
                                <a href="/releases/v2">LiteBox v2.0 Released</a>
                                <img src="/img/v2.png"/>
                              </div>
                            </body></html>
                        """.trimIndent().toByteArray(Charsets.UTF_8),
                        contentType = "text/html; charset=utf-8",
                    ),
                )

                else -> Result.failure(IOException("Unexpected URL $url"))
            }
        }
        val fakePresenter = FakeFeedNotificationPresenter(canPost = true)
        val coordinator = createCoordinator(
            httpFetcher = fakeFetcher,
            notificationPresenter = fakePresenter,
            monitorUserAgentProvider = { monitorUa },
            clock = { nowMs },
        )

        val firstOutcome = coordinator.sync()
        assertEquals(FeedSyncOutcome.Completed(insertedCount = 2, notifiedCount = 2), firstOutcome)
        assertTrue(fakeFetcher.recordedCalls.all { it.forceNetwork })
        val monitorCall = fakeFetcher.recordedCalls.single { it.url == monitorUrl }
        assertEquals(monitorUa, monitorCall.userAgent)

        val feedEntries = feedRepository.getEntriesForFeed(feedUrl)
        val monitorEntries = feedRepository.getEntriesForFeed(monitorUrl)
        assertEquals(1, feedEntries.size)
        assertEquals("Kernel 6.18 Security Release", feedEntries.single().title)
        assertEquals("https://tech.example/kernel-6-18", feedEntries.single().url)
        assertEquals(nowMs, feedEntries.single().notifiedAtMs)

        assertEquals(1, monitorEntries.size)
        assertEquals("LiteBox v2.0 Released", monitorEntries.single().title)
        assertEquals("https://tech.example/releases/v2", monitorEntries.single().url)
        assertEquals("https://tech.example/img/v2.png", monitorEntries.single().imageUrl)
        assertEquals(nowMs, monitorEntries.single().notifiedAtMs)
        assertEquals(2, fakePresenter.presentedBatches.size)
        assertTrue(
            fakePresenter.presentedBatches.all { batch ->
                batch.entries.all { it.id > 0L && it.notificationId == it.id }
            },
        )

        runNumber = 2
        fakePresenter.presentedBatches.clear()
        val secondOutcome = coordinator.sync()
        assertEquals(FeedSyncOutcome.Completed(insertedCount = 0, notifiedCount = 0), secondOutcome)
        assertTrue(fakePresenter.presentedBatches.isEmpty())
        assertEquals(1, feedRepository.getEntriesForFeed(feedUrl).size)
        assertEquals(1, feedRepository.getEntriesForFeed(monitorUrl).size)
    }

    @Test
    fun sync_feedAndMonitor_passesOwningLiteAppResolvedUaAndDomainRuleOverride() = runTest(testDispatcher) {
        val nowMs = 1_750_000_000_000L
        val baseFeedUrl = "https://base.example.org/rss.xml"
        val baseMonitorUrl = "https://base.example.org/releases"
        val overrideFeedUrl = "https://override.example.org/rss.xml"
        val overrideMonitorUrl = "https://override.example.org/releases"
        val firefoxUa = "Mozilla/5.0 (X11; Linux x86_64; rv:136.0) Gecko/20100101 Firefox/136.0"
        val safariUa = "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_7_1) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.1 Safari/605.1.15"

        liteAppRepository.upsertLiteApp(
            LiteApp(
                key = "firefox-app",
                name = "Firefox App",
                startUrl = "https://base.example.org/",
                settings = CoreWebViewSettings(userAgent = firefoxUa, desktopMode = false),
            ),
        )
        liteAppRepository.insertEndpoint(
            Endpoint(liteAppKey = "firefox-app", role = EndpointRole.FEED, url = baseFeedUrl, enabled = true, name = "Base Feed"),
        )
        liteAppRepository.insertEndpoint(
            Endpoint(liteAppKey = "firefox-app", role = EndpointRole.MONITOR, url = baseMonitorUrl, enabled = true, name = "Base Monitor", selector = ".item"),
        )
        liteAppRepository.insertEndpoint(
            Endpoint(liteAppKey = "firefox-app", role = EndpointRole.FEED, url = overrideFeedUrl, enabled = true, name = "Override Feed"),
        )
        liteAppRepository.insertEndpoint(
            Endpoint(liteAppKey = "firefox-app", role = EndpointRole.MONITOR, url = overrideMonitorUrl, enabled = true, name = "Override Monitor", selector = ".item"),
        )

        domainRuleRepository.upsertRule(
            DomainUserAgentRule(
                hostPattern = "*.override.example.org",
                userAgent = safariUa,
                enabled = true,
            ),
        )

        val fakeFetcher = TestHttpFetcher { url, _, _, _ ->
            when (url) {
                baseFeedUrl, overrideFeedUrl -> Result.success(
                    HttpFetchResult(
                        statusCode = 200,
                        finalUrl = url,
                        bodyBytes = singleItemRss("Story $url", "/post"),
                        contentType = "application/rss+xml",
                    ),
                )
                baseMonitorUrl, overrideMonitorUrl -> Result.success(
                    HttpFetchResult(
                        statusCode = 200,
                        finalUrl = url,
                        bodyBytes = """<html><body><div class="item"><a href="/rel">Release</a></div></body></html>"""
                            .toByteArray(Charsets.UTF_8),
                        contentType = "text/html; charset=utf-8",
                    ),
                )
                else -> Result.failure(IOException("Unexpected URL $url"))
            }
        }
        val fakePresenter = FakeFeedNotificationPresenter(canPost = true)
        val oAuthMatcher = OAuthHostsMatcher(
            bundledJsonProvider = { """{"hosts":["accounts.google.com"]}""" },
            cacheDir = null,
            httpFetcher = fakeFetcher,
            md5Hex32 = ::urlCacheMd532,
        )
        val endpointUaResolver = EndpointUserAgentResolver(
            domainUserAgentRuleRepository = domainRuleRepository,
            prefsRepository = prefsRepository,
            oAuthHostsMatcher = oAuthMatcher,
            chromeMajorVersionProvider = { "135" },
            resolveUserAgentFn = ::resolveUserAgentWithMode,
            ioDispatcher = testDispatcher,
        )
        val coordinator = FeedSyncCoordinator(
            feedRepository = feedRepository,
            prefsRepository = prefsRepository,
            httpFetcher = fakeFetcher,
            feedParserBridge = rustFeedParserBridge,
            notificationPresenter = fakePresenter,
            monitorUserAgentProvider = { "FallbackMonitor/1.0" },
            clock = { nowMs },
            ioDispatcher = testDispatcher,
            endpointUserAgentResolver = endpointUaResolver::resolveForUrl,
        )

        val outcome = coordinator.sync()
        assertEquals(FeedSyncOutcome.Completed(insertedCount = 4, notifiedCount = 4), outcome)

        val callsByUrl = fakeFetcher.recordedCalls.associateBy { it.url }
        assertEquals(firefoxUa, callsByUrl[baseFeedUrl]?.userAgent)
        assertEquals(firefoxUa, callsByUrl[baseMonitorUrl]?.userAgent)
        assertEquals(safariUa, callsByUrl[overrideFeedUrl]?.userAgent)
        assertEquals(safariUa, callsByUrl[overrideMonitorUrl]?.userAgent)
    }

    @Test
    fun sync_permissionDeniedThenGranted_dispatchesOnlyCurrentRunEntriesWithoutStaleFlood() = runTest(testDispatcher) {
        val nowMs = 1_750_000_000_000L
        val feedUrl = "https://perm.example/rss.xml"
        seedLiteAppWithEndpoint(
            liteAppKey = "perm-app",
            liteAppName = "Perm App",
            role = EndpointRole.FEED,
            url = feedUrl,
            endpointName = "Updates",
        )

        var includeThirdArticle = false
        val fakeFetcher = TestHttpFetcher { url, _, _, _ ->
            val itemsXml = buildString {
                append(
                    """
                    <item>
                      <title>First Offline Update</title>
                      <link>https://perm.example/1</link>
                      <description>Summary 1</description>
                    </item>
                    <item>
                      <title>Second Completely Different Headline</title>
                      <link>https://perm.example/2</link>
                      <description>Summary 2</description>
                    </item>
                    """.trimIndent(),
                )
                if (includeThirdArticle) {
                    append(
                        """
                        <item>
                          <title>Third Freshly Published Dispatch</title>
                          <link>https://perm.example/3</link>
                          <description>Summary 3</description>
                        </item>
                        """.trimIndent(),
                    )
                }
            }
            val rss = """<?xml version="1.0" encoding="UTF-8"?><rss version="2.0"><channel><title>P</title>$itemsXml</channel></rss>"""
            Result.success(
                HttpFetchResult(
                    statusCode = 200,
                    finalUrl = url,
                    bodyBytes = rss.toByteArray(Charsets.UTF_8),
                    contentType = "application/rss+xml",
                ),
            )
        }
        val fakePresenter = FakeFeedNotificationPresenter(canPost = false)
        val coordinator = createCoordinator(
            httpFetcher = fakeFetcher,
            notificationPresenter = fakePresenter,
            clock = { nowMs },
        )

        val deniedOutcome = coordinator.sync()
        assertEquals(FeedSyncOutcome.Completed(insertedCount = 2, notifiedCount = 0), deniedOutcome)
        assertTrue(fakePresenter.presentedBatches.isEmpty())
        val afterRunOne = feedRepository.getEntriesForFeed(feedUrl)
        assertEquals(2, afterRunOne.size)
        assertTrue(afterRunOne.all { it.notifiedAtMs == null })

        fakePresenter.canPost = true
        includeThirdArticle = true
        val grantedOutcome = coordinator.sync()
        assertEquals(FeedSyncOutcome.Completed(insertedCount = 1, notifiedCount = 1), grantedOutcome)
        assertEquals(1, fakePresenter.presentedBatches.size)
        val dispatchedEntries = fakePresenter.presentedBatches.single().entries
        assertEquals(listOf("Third Freshly Published Dispatch"), dispatchedEntries.map { it.title })

        val afterRunTwo = feedRepository.getEntriesForFeed(feedUrl)
        assertEquals(3, afterRunTwo.size)
        assertNull(afterRunTwo[0].notifiedAtMs)
        assertNull(afterRunTwo[1].notifiedAtMs)
        assertNotNull(afterRunTwo[2].notifiedAtMs)
    }

    @Test
    fun sync_fourteenDayRetention_prunesOldNotifiedAndOldUnnotifiedEntries() = runTest(testDispatcher) {
        val nowMs = 2_000_000_000_000L
        val fifteenDaysMs = 15L * 24L * 60L * 60L * 1000L
        val oneDayMs = 24L * 60L * 60L * 1000L
        val feedUrl = "https://retention.example/rss.xml"

        assertEquals(1_209_600_000L, FeedSyncCoordinator.RETENTION_MS)
        feedRepository.insertEntries(
            feedSourceUrl = feedUrl,
            entries = listOf(
                FeedEntry(
                    title = "Old Notified Story",
                    publishedAtMs = nowMs - fifteenDaysMs - 5_000L,
                    notifiedAtMs = nowMs - fifteenDaysMs,
                ),
                FeedEntry(
                    title = "Old Unnotified Story",
                    publishedAtMs = nowMs - fifteenDaysMs,
                    notifiedAtMs = null,
                ),
                FeedEntry(
                    title = "Fresh Story",
                    publishedAtMs = nowMs - oneDayMs,
                    notifiedAtMs = nowMs - oneDayMs,
                ),
                FeedEntry(
                    title = "Fresh Unnotified Story",
                    publishedAtMs = nowMs - oneDayMs,
                    notifiedAtMs = null,
                ),
            ),
        )

        val coordinator = createCoordinator(
            httpFetcher = TestHttpFetcher { _, _, _, _ -> Result.failure(IOException("unused")) },
            notificationPresenter = FakeFeedNotificationPresenter(canPost = true),
            clock = { nowMs },
        )

        val outcome = coordinator.sync()
        assertEquals(FeedSyncOutcome.Completed(insertedCount = 0, notifiedCount = 0), outcome)
        val remaining = feedRepository.getEntriesForFeed(feedUrl)
        assertEquals(listOf("Fresh Story", "Fresh Unnotified Story"), remaining.mapNotNull { it.title })
    }

    @Test
    fun sync_unsafeSchemeAndMalformedFeed_skipsFailingEndpointWithoutBlockingHealthyOne() = runTest(testDispatcher) {
        val nowMs = 1_750_000_000_000L
        val unsafeUrl = "http://insecure.example/rss.xml"
        val brokenXmlUrl = "https://broken.example/rss.xml"
        val healthyUrl = "https://healthy.example/rss.xml"

        liteAppRepository.upsertLiteApp(
            LiteApp(key = "resilience-app", name = "Resilience", startUrl = "https://healthy.example/"),
        )
        liteAppRepository.insertEndpoint(
            Endpoint(liteAppKey = "resilience-app", role = EndpointRole.FEED, url = unsafeUrl, enabled = true, name = "Unsafe"),
        )
        liteAppRepository.insertEndpoint(
            Endpoint(liteAppKey = "resilience-app", role = EndpointRole.FEED, url = brokenXmlUrl, enabled = true, name = "Broken"),
        )
        liteAppRepository.insertEndpoint(
            Endpoint(liteAppKey = "resilience-app", role = EndpointRole.FEED, url = healthyUrl, enabled = true, name = "Healthy"),
        )

        val fakeFetcher = TestHttpFetcher { url, _, _, _ ->
            when (url) {
                brokenXmlUrl -> Result.success(
                    HttpFetchResult(200, url, "<not valid xml".toByteArray(Charsets.UTF_8), "application/xml"),
                )
                healthyUrl -> Result.success(
                    HttpFetchResult(200, url, singleItemRss("Healthy Feed Item", "/ok"), "application/rss+xml"),
                )
                else -> Result.failure(AssertionError("Unexpected fetch for $url"))
            }
        }
        val fakePresenter = FakeFeedNotificationPresenter(canPost = true)
        val coordinator = createCoordinator(fakeFetcher, fakePresenter, clock = { nowMs })

        val outcome = coordinator.sync()
        assertEquals(FeedSyncOutcome.Completed(insertedCount = 1, notifiedCount = 1), outcome)
        assertTrue(fakeFetcher.recordedCalls.none { it.url == unsafeUrl })
        assertEquals(listOf("Healthy Feed Item"), feedRepository.getEntriesForFeed(healthyUrl).mapNotNull { it.title })
    }

    @Test
    fun sync_oversizedDescription_truncatesStoredDescriptionTo4096Chars() = runTest(testDispatcher) {
        val nowMs = 1_750_000_000_000L
        val feedUrl = "https://long.example/rss.xml"
        val longDescription = "X".repeat(5_000)
        seedLiteAppWithEndpoint(
            liteAppKey = "long-app",
            liteAppName = "Long App",
            role = EndpointRole.FEED,
            url = feedUrl,
            endpointName = "Long Feed",
        )
        val rssBytes = """
            <?xml version="1.0" encoding="UTF-8"?>
            <rss version="2.0">
              <channel>
                <title>Long Feed</title>
                <link>https://long.example/</link>
                <item>
                  <title>Verbose Entry</title>
                  <link>https://long.example/post</link>
                  <description>$longDescription</description>
                </item>
              </channel>
            </rss>
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val fakeFetcher = TestHttpFetcher { url, _, _, _ ->
            Result.success(HttpFetchResult(200, url, rssBytes, "application/rss+xml"))
        }
        val fakePresenter = FakeFeedNotificationPresenter(canPost = true)
        val coordinator = createCoordinator(fakeFetcher, fakePresenter, clock = { nowMs })

        val outcome = coordinator.sync()
        assertEquals(FeedSyncOutcome.Completed(insertedCount = 1, notifiedCount = 1), outcome)
        val stored = feedRepository.getEntriesForFeed(feedUrl).single()
        assertEquals(FeedSyncCoordinator.MAX_CONTENT_CHARS, stored.description?.length)
        assertEquals(4096, stored.description?.length)
    }

    @Test
    fun sync_oversizedMonitorAndFeedTitle_capsTitleTo4096CharsInDbNotificationAndDedup() = runTest(testDispatcher) {
        val nowMs = 1_750_000_000_000L
        val monitorUrl = "https://long-title.example/monitor"
        val feedUrl = "https://long-title.example/rss.xml"
        val oversizedMonitorTitle = "A".repeat(4_096) + "B".repeat(904)
        val oversizedFeedTitle = "C".repeat(4_096) + "D".repeat(904)

        liteAppRepository.upsertLiteApp(
            LiteApp(
                key = "long-title-app",
                name = "Long Title App",
                startUrl = "https://long-title.example/",
                themeColorHex = "#224466",
            ),
        )
        liteAppRepository.insertEndpoint(
            Endpoint(
                liteAppKey = "long-title-app",
                role = EndpointRole.MONITOR,
                url = monitorUrl,
                enabled = true,
                name = "Long Monitor",
                selector = ".headline",
            ),
        )
        liteAppRepository.insertEndpoint(
            Endpoint(
                liteAppKey = "long-title-app",
                role = EndpointRole.FEED,
                url = feedUrl,
                enabled = true,
                name = "Long Feed",
            ),
        )

        val htmlBytes = """
            <html><body>
              <div class="headline"><a href="/post-1">$oversizedMonitorTitle</a></div>
            </body></html>
        """.trimIndent().toByteArray(Charsets.UTF_8)
        val rssBytes = singleItemRss(oversizedFeedTitle, "/rss-1")

        val fakeFetcher = TestHttpFetcher { url, _, _, _ ->
            when (url) {
                monitorUrl -> Result.success(HttpFetchResult(200, url, htmlBytes, "text/html; charset=utf-8"))
                feedUrl -> Result.success(HttpFetchResult(200, url, rssBytes, "application/rss+xml"))
                else -> Result.failure(IOException("Unexpected URL $url"))
            }
        }
        val fakePresenter = FakeFeedNotificationPresenter(canPost = true)
        val coordinator = createCoordinator(fakeFetcher, fakePresenter, clock = { nowMs })

        val firstOutcome = coordinator.sync()
        assertEquals(FeedSyncOutcome.Completed(insertedCount = 2, notifiedCount = 2), firstOutcome)

        val storedMonitor = feedRepository.getEntriesForFeed(monitorUrl).single()
        assertEquals(4096, storedMonitor.title?.length)
        assertEquals("A".repeat(4096), storedMonitor.title)
        assertEquals(4096, storedMonitor.description?.length)

        val storedFeed = feedRepository.getEntriesForFeed(feedUrl).single()
        assertEquals(4096, storedFeed.title?.length)
        assertEquals("C".repeat(4096), storedFeed.title)

        assertEquals(2, fakePresenter.presentedBatches.size)
        val dispatchedFeed = fakePresenter.presentedBatches.first { it.endpoint.url == feedUrl }.entries.single()
        val dispatchedMonitor = fakePresenter.presentedBatches.first { it.endpoint.url == monitorUrl }.entries.single()
        assertEquals(4096, dispatchedFeed.title?.length)
        assertEquals("C".repeat(4096), dispatchedFeed.title)
        assertEquals(4096, dispatchedMonitor.title?.length)
        assertEquals("A".repeat(4096), dispatchedMonitor.title)

        // Second sync with the same 5,000-char payloads must match stored 4,096-char titles and dedup cleanly.
        val secondOutcome = coordinator.sync()
        assertEquals(FeedSyncOutcome.Completed(insertedCount = 0, notifiedCount = 0), secondOutcome)
        assertEquals(2, fakePresenter.presentedBatches.size)
        assertEquals(1, feedRepository.getEntriesForFeed(monitorUrl).size)
        assertEquals(1, feedRepository.getEntriesForFeed(feedUrl).size)
    }

    @Test
    fun syncSkipsIncognitoLiteAppEndpoints() = runTest(testDispatcher) {
        val nowMs = 1_750_000_000_000L
        val incognitoFeedUrl = "https://incognito.example/rss.xml"
        val normalFeedUrl = "https://default.example/rss.xml"

        seedLiteAppWithEndpoint(
            liteAppKey = "incognito-app",
            liteAppName = "Incognito App",
            role = EndpointRole.FEED,
            url = incognitoFeedUrl,
            endpointName = "Secret Feed",
            sandbox = SandboxId.BuiltIn(Sandbox.INCOGNITO).storageKey,
        )
        seedLiteAppWithEndpoint(
            liteAppKey = "default-app",
            liteAppName = "Default App",
            role = EndpointRole.FEED,
            url = normalFeedUrl,
            endpointName = "Normal Feed",
            sandbox = null,
        )

        val fakeFetcher = TestHttpFetcher { url, _, _, _ ->
            if (url == normalFeedUrl) {
                Result.success(
                    HttpFetchResult(
                        statusCode = 200,
                        finalUrl = url,
                        bodyBytes = singleItemRss("Public Story", "/public"),
                        contentType = "application/rss+xml",
                    ),
                )
            } else {
                Result.failure(AssertionError("Incognito endpoint must never be fetched: $url"))
            }
        }
        val fakePresenter = FakeFeedNotificationPresenter(canPost = true)
        val coordinator = createCoordinator(fakeFetcher, fakePresenter, clock = { nowMs })

        val outcome = coordinator.sync()

        assertEquals(FeedSyncOutcome.Completed(insertedCount = 1, notifiedCount = 1), outcome)
        assertTrue(fakeFetcher.recordedCalls.none { it.url == incognitoFeedUrl })
        assertEquals(listOf(normalFeedUrl), fakeFetcher.recordedCalls.map { it.url })
        assertTrue(feedRepository.getEntriesForFeed(incognitoFeedUrl).isEmpty())
        assertEquals(1, feedRepository.getEntriesForFeed(normalFeedUrl).size)
    }

    @Test
    fun syncRoutesProxiedSandboxEndpointsThroughSandboxProxyAndFailsClosedWithoutFactory() = runTest(testDispatcher) {
        val nowMs = 1_750_000_000_000L
        val redFeedUrl = "https://red.example/rss.xml"
        val redProxy = SandboxProxyConfig(
            scheme = ProxyScheme.HTTP,
            host = "127.0.0.1",
            port = 8888,
        )
        seedLiteAppWithEndpoint(
            liteAppKey = "red-app",
            liteAppName = "Red App",
            role = EndpointRole.FEED,
            url = redFeedUrl,
            endpointName = "Red Feed",
            sandbox = SandboxId.BuiltIn(Sandbox.RED).storageKey,
        )

        val mainFetcher = TestHttpFetcher { url, _, _, _ ->
            Result.failure(AssertionError("Main direct httpFetcher must never fetch proxied sandbox endpoint: $url"))
        }
        val proxiedFetcher = TestHttpFetcher { url, _, _, _ ->
            Result.success(
                HttpFetchResult(
                    statusCode = 200,
                    finalUrl = url,
                    bodyBytes = singleItemRss("Red Story", "/red-1"),
                    contentType = "application/rss+xml",
                ),
            )
        }
        val fakePresenter = FakeFeedNotificationPresenter(canPost = true)

        // 1. Missing proxiedFetcherFactory -> fails closed with 0 entries and never calls mainFetcher.
        val failClosedNoFactoryCoordinator = FeedSyncCoordinator(
            feedRepository = feedRepository,
            prefsRepository = prefsRepository,
            httpFetcher = mainFetcher,
            feedParserBridge = rustFeedParserBridge,
            notificationPresenter = fakePresenter,
            monitorUserAgentProvider = { "Mozilla/5.0 LiteBoxTest" },
            clock = { nowMs },
            ioDispatcher = testDispatcher,
            sandboxPolicyProvider = { sandboxId ->
                if (sandboxId == SandboxId.BuiltIn(Sandbox.RED)) {
                    SandboxPolicy(sandboxId = sandboxId, proxy = redProxy)
                } else {
                    null
                }
            },
            proxiedFetcherFactory = null,
        )
        val noFactoryOutcome = failClosedNoFactoryCoordinator.sync()
        assertEquals(FeedSyncOutcome.Completed(insertedCount = 0, notifiedCount = 0), noFactoryOutcome)
        assertTrue(mainFetcher.recordedCalls.isEmpty())
        assertTrue(feedRepository.getEntriesForFeed(redFeedUrl).isEmpty())

        // 2. Invalid proxy configuration -> fails closed with 0 entries and never calls mainFetcher or factory.
        var factoryCallsForInvalid = 0
        val invalidProxyCoordinator = FeedSyncCoordinator(
            feedRepository = feedRepository,
            prefsRepository = prefsRepository,
            httpFetcher = mainFetcher,
            feedParserBridge = rustFeedParserBridge,
            notificationPresenter = fakePresenter,
            monitorUserAgentProvider = { "Mozilla/5.0 LiteBoxTest" },
            clock = { nowMs },
            ioDispatcher = testDispatcher,
            sandboxPolicyProvider = { sandboxId ->
                if (sandboxId == SandboxId.BuiltIn(Sandbox.RED)) {
                    SandboxPolicy(
                        sandboxId = sandboxId,
                        proxy = SandboxProxyConfig(scheme = ProxyScheme.HTTP, host = "127.0.0.1", port = 0),
                    )
                } else {
                    null
                }
            },
            proxiedFetcherFactory = {
                factoryCallsForInvalid++
                proxiedFetcher
            },
        )
        val invalidOutcome = invalidProxyCoordinator.sync()
        assertEquals(FeedSyncOutcome.Completed(insertedCount = 0, notifiedCount = 0), invalidOutcome)
        assertEquals(0, factoryCallsForInvalid)
        assertTrue(mainFetcher.recordedCalls.isEmpty())

        // 3. Valid proxy + proxiedFetcherFactory -> routes exclusively via proxiedFetcher.
        val capturedProxies = mutableListOf<SandboxProxyConfig>()
        val proxiedCoordinator = FeedSyncCoordinator(
            feedRepository = feedRepository,
            prefsRepository = prefsRepository,
            httpFetcher = mainFetcher,
            feedParserBridge = rustFeedParserBridge,
            notificationPresenter = fakePresenter,
            monitorUserAgentProvider = { "Mozilla/5.0 LiteBoxTest" },
            clock = { nowMs },
            ioDispatcher = testDispatcher,
            sandboxPolicyProvider = { sandboxId ->
                if (sandboxId == SandboxId.BuiltIn(Sandbox.RED)) {
                    SandboxPolicy(sandboxId = sandboxId, proxy = redProxy)
                } else {
                    null
                }
            },
            proxiedFetcherFactory = { proxy ->
                capturedProxies += proxy
                proxiedFetcher
            },
        )
        val proxiedOutcome = proxiedCoordinator.sync()
        assertEquals(FeedSyncOutcome.Completed(insertedCount = 1, notifiedCount = 1), proxiedOutcome)
        assertTrue(mainFetcher.recordedCalls.isEmpty())
        assertEquals(listOf(redProxy), capturedProxies)
        assertEquals(listOf(redFeedUrl), proxiedFetcher.recordedCalls.map { it.url })
        assertEquals(1, feedRepository.getEntriesForFeed(redFeedUrl).size)
    }

    private suspend fun seedLiteAppWithEndpoint(
        liteAppKey: String,
        liteAppName: String,
        role: EndpointRole,
        url: String,
        endpointName: String,
        selector: String? = null,
        sandbox: String? = null,
    ) {
        liteAppRepository.upsertLiteApp(
            LiteApp(
                key = liteAppKey,
                name = liteAppName,
                startUrl = "https://example.org/",
                sandbox = sandbox,
                themeColorHex = "#224466",
            ),
        )
        liteAppRepository.insertEndpoint(
            Endpoint(
                liteAppKey = liteAppKey,
                role = role,
                url = url,
                enabled = true,
                name = endpointName,
                selector = selector,
            ),
        )
    }

    private fun createCoordinator(
        httpFetcher: HttpFetcher,
        notificationPresenter: FeedNotificationPresenter,
        monitorUserAgentProvider: () -> String = { "Mozilla/5.0 LiteBoxTest" },
        clock: () -> Long = { 1_750_000_000_000L },
    ): FeedSyncCoordinator = FeedSyncCoordinator(
        feedRepository = feedRepository,
        prefsRepository = prefsRepository,
        httpFetcher = httpFetcher,
        feedParserBridge = rustFeedParserBridge,
        notificationPresenter = notificationPresenter,
        monitorUserAgentProvider = monitorUserAgentProvider,
        clock = clock,
        ioDispatcher = testDispatcher,
    )

    private fun singleItemRss(title: String, linkPath: String): ByteArray = """
        <?xml version="1.0" encoding="UTF-8"?>
        <rss version="2.0">
          <channel>
            <title>Test Feed</title>
            <link>https://example.org/</link>
            <item>
              <title>$title</title>
              <link>$linkPath</link>
              <description>Article body for $title</description>
            </item>
          </channel>
        </rss>
    """.trimIndent().toByteArray(Charsets.UTF_8)

    private data class PresentedBatch(
        val endpoint: EnabledEndpoint,
        val entries: List<FeedEntry>,
    )

    private class FakeFeedNotificationPresenter(
        var canPost: Boolean,
    ) : FeedNotificationPresenter {
        val presentedBatches = mutableListOf<PresentedBatch>()
        var cancelAllCalls = 0

        override fun canPostNotifications(): Boolean = canPost

        override fun present(endpoint: EnabledEndpoint, newEntries: List<FeedEntry>) {
            presentedBatches += PresentedBatch(endpoint, newEntries)
        }

        override fun cancelAll() {
            cancelAllCalls++
        }
    }
}
