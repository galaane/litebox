package ai.id.vasperalabs.litebox.core.database

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import ai.id.vasperalabs.litebox.core.database.litebox.LiteBoxDatabase
import ai.id.vasperalabs.litebox.core.model.CoreWebViewSettings
import ai.id.vasperalabs.litebox.core.model.Endpoint
import ai.id.vasperalabs.litebox.core.model.EndpointRole
import ai.id.vasperalabs.litebox.core.model.FeedEntry
import ai.id.vasperalabs.litebox.core.model.LiteApp
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class FeedRepositoryTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var driver: JdbcSqliteDriver
    private lateinit var database: LiteBoxDatabase
    private lateinit var liteAppRepository: LiteAppRepository
    private lateinit var feedRepository: FeedRepository

    @Before
    fun setUp() {
        driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        LiteBoxDatabase.Schema.create(driver)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        database = DatabaseFactory.createLiteBoxDatabase(driver)
        liteAppRepository = LiteAppRepository(database, driver, testDispatcher)
        feedRepository = FeedRepository(database, testDispatcher)
    }

    @After
    fun tearDown() {
        driver.close()
    }

    @Test
    fun getEnabledEndpoints_filtersByRoleAndEnabledFlag_joinsLiteAppMetadata() = runTest(testDispatcher) {
        val customSettings = CoreWebViewSettings(
            userAgent = "FeedCustom/9.0",
            desktopMode = true,
        )
        liteAppRepository.upsertLiteApp(
            LiteApp(
                key = "tech-news",
                name = "Tech News",
                startUrl = "https://tech.example/",
                themeColorHex = "#224466",
                settings = customSettings,
            )
        )
        liteAppRepository.insertEndpoint(
            Endpoint(
                liteAppKey = "tech-news",
                role = EndpointRole.FEED,
                url = "https://tech.example/rss.xml",
                enabled = true,
                name = "Main RSS",
                displayOrder = 1L,
            )
        )
        liteAppRepository.insertEndpoint(
            Endpoint(
                liteAppKey = "tech-news",
                role = EndpointRole.FEED,
                url = "https://tech.example/disabled.xml",
                enabled = false,
                name = "Muted RSS",
                displayOrder = 2L,
            )
        )
        liteAppRepository.insertEndpoint(
            Endpoint(
                liteAppKey = "tech-news",
                role = EndpointRole.MONITOR,
                url = "https://tech.example/releases",
                enabled = true,
                name = "Releases",
                selector = ".release-title",
                displayOrder = 0L,
            )
        )

        val enabledFeeds = feedRepository.getEnabledEndpoints(EndpointRole.FEED)
        assertEquals(1, enabledFeeds.size)
        val feed = enabledFeeds.single()
        assertEquals("tech-news", feed.liteAppKey)
        assertEquals("Tech News", feed.liteAppName)
        assertEquals("https://tech.example/", feed.startUrl)
        assertEquals("#224466", feed.themeColorHex)
        assertEquals("Main RSS", feed.endpointName)
        assertEquals("https://tech.example/rss.xml", feed.url)
        assertEquals(customSettings, feed.liteAppSettings)

        val enabledMonitors = feedRepository.getEnabledEndpoints(EndpointRole.MONITOR)
        assertEquals(1, enabledMonitors.size)
        assertEquals(".release-title", enabledMonitors.single().selector)
        assertEquals(customSettings, enabledMonitors.single().liteAppSettings)
    }

    @Test
    fun insertMarkNotifiedAndAcknowledge_assignsIdsAndUpdatesTimestamps() = runTest(testDispatcher) {
        val feedUrl = "https://tech.example/rss.xml"
        val inserted = feedRepository.insertEntries(
            feedSourceUrl = feedUrl,
            entries = listOf(
                FeedEntry(
                    title = "Article One",
                    description = "Summary 1",
                    url = "https://tech.example/1",
                    publishedAtMs = 1_000L,
                ),
                FeedEntry(
                    title = "Article Two",
                    description = "Summary 2",
                    url = "https://tech.example/2",
                    publishedAtMs = 2_000L,
                ),
            ),
        )

        assertEquals(2, inserted.size)
        assertTrue(inserted.all { it.id > 0L })
        assertEquals(inserted[0].id, inserted[0].notificationId)
        assertEquals(inserted[1].id, inserted[1].notificationId)
        assertEquals(listOf("Article Two", "Article One"), feedRepository.getExistingTitlesForFeed(feedUrl))

        // Empty collections must be safe no-ops.
        feedRepository.markNotified(emptyList(), 5_000L)
        feedRepository.markAcknowledged(emptyList(), 6_000L)

        feedRepository.markNotified(listOf(inserted[0].id), notifiedAtMs = 5_000L)
        feedRepository.markAcknowledged(listOf(inserted[0].id), acknowledgedAtMs = 6_000L)

        val stored = feedRepository.getEntriesForFeed(feedUrl)
        assertEquals(5_000L, stored[0].notifiedAtMs)
        assertEquals(6_000L, stored[0].acknowledgedAtMs)
        assertEquals(null, stored[1].notifiedAtMs)
        assertEquals(null, stored[1].acknowledgedAtMs)

        feedRepository.markAllAcknowledged(acknowledgedAtMs = 7_000L)
        val afterAckAll = feedRepository.getEntriesForFeed(feedUrl)
        assertEquals(6_000L, afterAckAll[0].acknowledgedAtMs)
        assertEquals(7_000L, afterAckAll[1].acknowledgedAtMs)
    }

    @Test
    fun pruneOlderThan_fourteenDayCutoff_removesOldNotifiedAndOldUnnotifiedWhileKeepingRecent() = runTest(testDispatcher) {
        val nowMs = 2_000_000_000_000L
        val cutoffMs = nowMs - FeedRepository.DEFAULT_RETENTION_MS
        val feedUrl = "https://news.example/atom.xml"

        feedRepository.insertEntries(
            feedSourceUrl = feedUrl,
            entries = listOf(
                FeedEntry(
                    title = "Old Notified",
                    publishedAtMs = cutoffMs - 10_000L,
                    notifiedAtMs = cutoffMs - 1L,
                ),
                FeedEntry(
                    title = "Old Unnotified",
                    publishedAtMs = cutoffMs - 1L,
                    notifiedAtMs = null,
                ),
                FeedEntry(
                    title = "Boundary Notified",
                    publishedAtMs = cutoffMs - 5_000L,
                    notifiedAtMs = cutoffMs,
                ),
                FeedEntry(
                    title = "Recent Unnotified",
                    publishedAtMs = cutoffMs + 1_000L,
                    notifiedAtMs = null,
                ),
            ),
        )

        feedRepository.pruneOlderThan(cutoffMs)

        val remainingTitles = feedRepository.getEntriesForFeed(feedUrl).mapNotNull { it.title }
        assertNotNull(remainingTitles)
        assertEquals(listOf("Boundary Notified", "Recent Unnotified"), remainingTitles)
    }

    @Test
    fun getUnacknowledgedEntries_excludesAcknowledgedRows() = runTest(testDispatcher) {
        val feedUrl = "https://updates.example/rss.xml"
        val inserted = feedRepository.insertEntries(
            feedSourceUrl = feedUrl,
            entries = listOf(
                FeedEntry(
                    title = "Read Entry",
                    url = "https://updates.example/1",
                    publishedAtMs = 1_000L,
                ),
                FeedEntry(
                    title = "Unread Entry",
                    url = "https://updates.example/2",
                    publishedAtMs = 2_000L,
                ),
            ),
        )

        feedRepository.markAcknowledged(listOf(inserted[0].id), acknowledgedAtMs = 9_000L)

        val unacknowledged = feedRepository.getUnacknowledgedEntries()
        assertEquals(1, unacknowledged.size)
        assertEquals(inserted[1].id, unacknowledged.single().id)
        assertEquals("Unread Entry", unacknowledged.single().title)
        assertEquals(null, unacknowledged.single().acknowledgedAtMs)
        assertEquals(1, feedRepository.countUnacknowledgedEntries())

        feedRepository.markAllAcknowledged(acknowledgedAtMs = 10_000L)
        assertEquals(0, feedRepository.countUnacknowledgedEntries())
    }
}
