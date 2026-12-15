package ai.id.vasperalabs.litebox.routing

import android.content.Intent
import app.cash.sqldelight.Query
import app.cash.sqldelight.Transacter
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import ai.id.vasperalabs.litebox.AdminActivity
import ai.id.vasperalabs.litebox.BrowserActivity
import ai.id.vasperalabs.litebox.BrowserActivityBlue
import ai.id.vasperalabs.litebox.BrowserActivityRed
import ai.id.vasperalabs.litebox.IncognitoActivity
import ai.id.vasperalabs.litebox.core.database.FeedRepository
import ai.id.vasperalabs.litebox.core.database.LiteAppRepository
import ai.id.vasperalabs.litebox.core.database.SandboxPolicyRepository
import ai.id.vasperalabs.litebox.core.model.BrowserDestination
import ai.id.vasperalabs.litebox.core.model.DomainContainmentMatch
import ai.id.vasperalabs.litebox.core.model.FeedEntry
import ai.id.vasperalabs.litebox.core.model.LaunchIntentExtras
import ai.id.vasperalabs.litebox.core.model.LiteApp
import ai.id.vasperalabs.litebox.core.model.LiteAppLaunchRequest
import ai.id.vasperalabs.litebox.core.model.PendingUrlAction
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxDomainRule
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.prefs.PrefsRepository
import ai.id.vasperalabs.litebox.core.webview.DomainContainmentPolicyEvaluator
import ai.id.vasperalabs.litebox.openInMemoryLiteBoxDb
import ai.id.vasperalabs.litebox.openInMemoryPrefsDb
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import uniffi.litebox_core.ContentBlockerEngine
import uniffi.litebox_core.cleanUrl
import java.io.File

class MultiWindowRouterTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var rawLiteBoxDriver: JdbcSqliteDriver
    private lateinit var interceptedLiteBoxDriver: InterceptingSqlDriver
    private lateinit var prefsDriver: JdbcSqliteDriver
    private lateinit var liteAppRepository: LiteAppRepository
    private lateinit var feedRepository: FeedRepository
    private lateinit var sandboxPolicyRepository: SandboxPolicyRepository
    private lateinit var prefsRepository: PrefsRepository
    private lateinit var blockerEngine: ContentBlockerEngine
    private lateinit var fakeTasks: MutableList<AppTaskSnapshot>
    private lateinit var fakeLauncher: FakeActivityLauncher
    private var currentClockMs: Long = 1_750_000_000_000L

    @Before
    fun setUp() {
        val liteBox = openInMemoryLiteBoxDb()
        rawLiteBoxDriver = liteBox.driver
        interceptedLiteBoxDriver = InterceptingSqlDriver(rawLiteBoxDriver)
        val liteBoxDb = ai.id.vasperalabs.litebox.core.database.DatabaseFactory.createLiteBoxDatabase(interceptedLiteBoxDriver)
        liteAppRepository = LiteAppRepository(liteBoxDb, interceptedLiteBoxDriver, testDispatcher)
        feedRepository = FeedRepository(liteBoxDb, testDispatcher)
        sandboxPolicyRepository = SandboxPolicyRepository(liteBoxDb, testDispatcher)

        val prefs = openInMemoryPrefsDb()
        prefsDriver = prefs.driver
        prefsRepository = PrefsRepository(prefs.db, ioDispatcher = testDispatcher)

        val pslBytes = File(requireNotNull(System.getProperty("litebox.pslAssetPath"))).readBytes()
        blockerEngine = ContentBlockerEngine(pslBytes)

        fakeTasks = mutableListOf()
        fakeLauncher = FakeActivityLauncher()
    }

    @After
    fun tearDown() {
        blockerEngine.close()
        rawLiteBoxDriver.close()
        prefsDriver.close()
    }

    @Test
    fun routeExternalIntent_trackingEnabled_unwrapsStripsParamsIncrementsCounterAndMatches3TierHost() =
        runTest(testDispatcher) {
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = "news-app",
                    name = "News App",
                    startUrl = "https://www.example.co.uk/",
                    sandbox = Sandbox.BLUE.suffix,
                ),
            )
            prefsRepository.setTrackingProtectionEnabled(true)

            val router = createRouter()
            val parsed = WebIntentParser.parseRaw(
                intentDataString = "https://www.google.com/url?q=https%3A%2F%2Fm.example.co.uk%2Fstory%3Futm_source%3Dx%26id%3D5",
                pageExtra = null,
                urlExtra = null,
                explicitKeyExtra = null,
                destinationExtra = null,
                hasAppBrowserCategory = false,
                feedSourceUrlExtra = null,
                entryIdsExtra = null,
                hasNotificationId = false,
                notificationIdExtra = 0,
            )

            val outcome = router.routeExternalIntent(parsed)

            assertEquals(
                RouteOutcome.LaunchedNewDocument(
                    targetClass = BrowserActivityBlue::class.java,
                    liteAppKey = "news-app",
                    url = "https://m.example.co.uk/story?id=5",
                    destination = BrowserDestination.WEB,
                ),
                outcome,
            )
            assertEquals(1, fakeLauncher.browserLaunches.size)
            assertEquals(
                LaunchCall(
                    targetClass = BrowserActivityBlue::class.java,
                    url = "https://m.example.co.uk/story?id=5",
                    liteAppKey = "news-app",
                    destination = BrowserDestination.WEB,
                ),
                fakeLauncher.browserLaunches.single(),
            )
            assertEquals(
                PendingUrlAction(
                    liteAppKey = "news-app",
                    url = "https://m.example.co.uk/story?id=5",
                    navigateToSettings = false,
                ),
                liteAppRepository.consumePendingUrl("news-app"),
            )
            assertTrue(prefsRepository.getTrackingUrlsRemovedCount() > 0L)
        }

    @Test
    fun routeExternalIntent_matchingRunningTask_reusesOnlyWhenSandboxClassMatches() =
        runTest(testDispatcher) {
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = "news-app",
                    name = "News App",
                    startUrl = "https://www.example.co.uk/",
                    sandbox = Sandbox.BLUE.suffix,
                ),
            )

            var staleDefaultMoved = 0
            var ignoredAdminMoved = 0
            fakeTasks += AppTaskSnapshot(
                componentClassName = AdminActivity::class.java.name,
                categories = setOf("news-app"),
                dataHost = "www.example.co.uk",
                moveToFront = { ignoredAdminMoved++ },
            )
            fakeTasks += AppTaskSnapshot(
                componentClassName = BrowserActivity::class.java.name,
                categories = setOf("news-app"),
                dataHost = "www.example.co.uk",
                moveToFront = { staleDefaultMoved++ },
            )

            val router = createRouter()
            val intentForNews = WebIntentParser.parseRaw(
                intentDataString = "https://m.example.co.uk/article",
                pageExtra = null,
                urlExtra = null,
                explicitKeyExtra = null,
                destinationExtra = null,
                hasAppBrowserCategory = false,
                feedSourceUrlExtra = null,
                entryIdsExtra = null,
                hasNotificationId = false,
                notificationIdExtra = 0,
            )

            // Wrong sandbox class task must NOT be reused.
            val firstOutcome = router.routeExternalIntent(intentForNews)
            assertTrue(firstOutcome is RouteOutcome.LaunchedNewDocument)
            assertEquals(BrowserActivityBlue::class.java, (firstOutcome as RouteOutcome.LaunchedNewDocument).targetClass)
            assertEquals(0, staleDefaultMoved)
            assertEquals(0, ignoredAdminMoved)
            assertEquals(1, fakeLauncher.browserLaunches.size)

            // Task on BrowserActivityBlue with category "news-app" must be reused.
            var blueCategoryTaskMoved = 0
            fakeTasks.clear()
            fakeTasks += AppTaskSnapshot(
                componentClassName = BrowserActivityBlue::class.java.name,
                categories = setOf("news-app"),
                dataHost = null,
                moveToFront = { blueCategoryTaskMoved++ },
            )

            val categoryOutcome = router.routeExternalIntent(intentForNews)
            assertEquals(
                RouteOutcome.ReusedTask(
                    targetClass = BrowserActivityBlue::class.java,
                    liteAppKey = "news-app",
                    url = "https://m.example.co.uk/article",
                ),
                categoryOutcome,
            )
            assertEquals(1, blueCategoryTaskMoved)
            assertEquals(1, fakeLauncher.browserLaunches.size)

            // Task on BrowserActivityBlue with another Lite-App category must NOT be reused even if host matches.
            var otherAppTaskMoved = 0
            var noCategoryHostTaskMoved = 0
            fakeTasks.clear()
            fakeTasks += AppTaskSnapshot(
                componentClassName = BrowserActivityBlue::class.java.name,
                categories = setOf("other-app"),
                dataHost = "m.example.co.uk",
                moveToFront = { otherAppTaskMoved++ },
            )
            fakeTasks += AppTaskSnapshot(
                componentClassName = BrowserActivityBlue::class.java.name,
                categories = setOf(Intent.CATEGORY_DEFAULT, Intent.CATEGORY_BROWSABLE),
                dataHost = "M.EXAMPLE.CO.UK.",
                moveToFront = { noCategoryHostTaskMoved++ },
            )

            val hostFallbackOutcome = router.routeExternalIntent(intentForNews)
            assertEquals(
                RouteOutcome.LaunchedNewDocument(
                    targetClass = BrowserActivityBlue::class.java,
                    liteAppKey = "news-app",
                    url = "https://m.example.co.uk/article",
                    destination = BrowserDestination.WEB,
                ),
                hostFallbackOutcome,
            )
            assertEquals(0, otherAppTaskMoved)
            assertEquals(0, noCategoryHostTaskMoved)
            assertEquals(2, fakeLauncher.browserLaunches.size)
        }

    @Test
    fun routeExternalIntent_unmatchedUrl_opensIncognitoAndNeverReusesExistingIncognitoTask() =
        runTest(testDispatcher) {
            var incognitoMoved = 0
            fakeTasks += AppTaskSnapshot(
                componentClassName = IncognitoActivity::class.java.name,
                categories = emptySet(),
                dataHost = "unmatched.example",
                moveToFront = { incognitoMoved++ },
            )

            val router = createRouter()
            val parsed = WebIntentParser.parseRaw(
                intentDataString = "https://unmatched.example/2",
                pageExtra = null,
                urlExtra = null,
                explicitKeyExtra = null,
                destinationExtra = null,
                hasAppBrowserCategory = false,
                feedSourceUrlExtra = null,
                entryIdsExtra = null,
                hasNotificationId = false,
                notificationIdExtra = 0,
            )

            val outcome = router.routeExternalIntent(parsed)

            assertEquals(
                RouteOutcome.LaunchedNewDocument(
                    targetClass = IncognitoActivity::class.java,
                    liteAppKey = null,
                    url = "https://unmatched.example/2",
                    destination = BrowserDestination.WEB,
                ),
                outcome,
            )
            assertEquals(0, incognitoMoved)
            assertEquals(1, fakeLauncher.browserLaunches.size)

            // forceIncognito = true on a saved Lite-App must also bypass its sandbox and task reuse.
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = "work-app",
                    name = "Work App",
                    startUrl = "https://work.example/",
                    sandbox = Sandbox.BLUE.suffix,
                ),
            )
            var workMoved = 0
            fakeTasks += AppTaskSnapshot(
                componentClassName = BrowserActivityBlue::class.java.name,
                categories = setOf("work-app"),
                dataHost = "work.example",
                moveToFront = { workMoved++ },
            )
            val forcedIncognito = router.routeLaunchRequest(
                LiteAppLaunchRequest(
                    liteAppKey = "work-app",
                    url = "https://work.example/doc",
                    destination = BrowserDestination.WEB,
                    forceIncognito = true,
                ),
            )
            assertEquals(
                RouteOutcome.LaunchedNewDocument(
                    targetClass = IncognitoActivity::class.java,
                    liteAppKey = null,
                    url = "https://work.example/doc",
                    destination = BrowserDestination.WEB,
                ),
                forcedIncognito,
            )
            assertEquals(0, workMoved)
            assertNull(liteAppRepository.consumePendingUrl("work-app"))
        }

    @Test
    fun routeLaunchRequest_readerDestination_skipsTaskReuseAndPassesReaderDestination() =
        runTest(testDispatcher) {
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = "news-app",
                    name = "News App",
                    startUrl = "https://www.example.co.uk/",
                    sandbox = Sandbox.BLUE.suffix,
                ),
            )
            var blueTaskMoved = 0
            fakeTasks += AppTaskSnapshot(
                componentClassName = BrowserActivityBlue::class.java.name,
                categories = setOf("news-app"),
                dataHost = "www.example.co.uk",
                moveToFront = { blueTaskMoved++ },
            )

            val router = createRouter()
            val outcome = router.routeLaunchRequest(
                LiteAppLaunchRequest(
                    liteAppKey = "news-app",
                    url = null,
                    destination = BrowserDestination.READER,
                    forceIncognito = false,
                ),
            )

            assertEquals(
                RouteOutcome.LaunchedNewDocument(
                    targetClass = BrowserActivityBlue::class.java,
                    liteAppKey = "news-app",
                    url = "https://www.example.co.uk/",
                    destination = BrowserDestination.READER,
                ),
                outcome,
            )
            assertEquals(0, blueTaskMoved)
            assertNull(liteAppRepository.consumePendingUrl("news-app"))
            assertEquals(1, fakeLauncher.browserLaunches.size)

            // LITE_APP_SETTINGS destination persists navigateToSettings = true in PendingUrlAction.
            val settingsOutcome = router.routeLaunchRequest(
                LiteAppLaunchRequest(
                    liteAppKey = "news-app",
                    url = null,
                    destination = BrowserDestination.LITE_APP_SETTINGS,
                    forceIncognito = false,
                ),
            )
            assertEquals(
                RouteOutcome.ReusedTask(
                    targetClass = BrowserActivityBlue::class.java,
                    liteAppKey = "news-app",
                    url = "https://www.example.co.uk/",
                ),
                settingsOutcome,
            )
            assertEquals(1, blueTaskMoved)
            assertEquals(
                PendingUrlAction(
                    liteAppKey = "news-app",
                    url = "https://www.example.co.uk/",
                    navigateToSettings = true,
                ),
                liteAppRepository.consumePendingUrl("news-app"),
            )
        }

    @Test
    fun routeExternalIntent_keyOnlyIntent_fallsBackToStartUrlAndRejectsStaleKey() =
        runTest(testDispatcher) {
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = "news-app",
                    name = "News App",
                    startUrl = "https://www.example.co.uk/",
                    sandbox = Sandbox.BLUE.suffix,
                ),
            )

            val router = createRouter()

            val keyOnlyOutcome = router.routeExternalIntent(
                WebIntentParser.parseRaw(
                    intentDataString = null,
                    pageExtra = null,
                    urlExtra = null,
                    explicitKeyExtra = "news-app",
                    destinationExtra = null,
                    hasAppBrowserCategory = false,
                    feedSourceUrlExtra = null,
                    entryIdsExtra = null,
                    hasNotificationId = false,
                    notificationIdExtra = 0,
                ),
            )
            assertEquals(
                RouteOutcome.LaunchedNewDocument(
                    targetClass = BrowserActivityBlue::class.java,
                    liteAppKey = "news-app",
                    url = "https://www.example.co.uk/",
                    destination = BrowserDestination.WEB,
                ),
                keyOnlyOutcome,
            )

            val staleKeyOutcome = router.routeExternalIntent(
                WebIntentParser.parseRaw(
                    intentDataString = null,
                    pageExtra = null,
                    urlExtra = null,
                    explicitKeyExtra = "deleted-app",
                    destinationExtra = null,
                    hasAppBrowserCategory = false,
                    feedSourceUrlExtra = null,
                    entryIdsExtra = null,
                    hasNotificationId = false,
                    notificationIdExtra = 0,
                ),
            )
            assertEquals(RouteOutcome.Rejected, staleKeyOutcome)

            val emptyOutcome = router.routeExternalIntent(
                WebIntentParser.parseRaw(
                    intentDataString = null,
                    pageExtra = null,
                    urlExtra = null,
                    explicitKeyExtra = null,
                    destinationExtra = null,
                    hasAppBrowserCategory = false,
                    feedSourceUrlExtra = null,
                    entryIdsExtra = null,
                    hasNotificationId = false,
                    notificationIdExtra = 0,
                ),
            )
            assertEquals(RouteOutcome.Rejected, emptyOutcome)

            val adminOutcome = router.routeExternalIntent(
                WebIntentParser.parseRaw(
                    intentDataString = null,
                    pageExtra = null,
                    urlExtra = null,
                    explicitKeyExtra = null,
                    destinationExtra = null,
                    hasAppBrowserCategory = true,
                    feedSourceUrlExtra = null,
                    entryIdsExtra = null,
                    hasNotificationId = false,
                    notificationIdExtra = 0,
                ),
            )
            assertEquals(RouteOutcome.OpenedAdmin, adminOutcome)
            assertEquals(1, fakeLauncher.adminHomeLaunches)
            assertEquals(1, fakeLauncher.browserLaunches.size)
        }

    @Test
    fun routeExternalIntent_notificationAck_marksEntriesAcknowledgedAndIsolatesFailure() =
        runTest(testDispatcher) {
            val feedUrl = "https://feed.example/rss.xml"
            val inserted = feedRepository.insertEntries(
                feedSourceUrl = feedUrl,
                entries = listOf(
                    FeedEntry(title = "Entry 1", url = "https://feed.example/1"),
                    FeedEntry(title = "Entry 2", url = "https://feed.example/2"),
                ),
            )

            val router = createRouter()
            val ackIntent = WebIntentParser.parseRaw(
                intentDataString = "https://feed.example/1",
                pageExtra = null,
                urlExtra = null,
                explicitKeyExtra = null,
                destinationExtra = null,
                hasAppBrowserCategory = false,
                feedSourceUrlExtra = feedUrl,
                entryIdsExtra = longArrayOf(inserted[0].id),
                hasNotificationId = true,
                notificationIdExtra = 11,
            )

            val successOutcome = router.routeExternalIntent(ackIntent)
            assertTrue(successOutcome is RouteOutcome.LaunchedNewDocument)

            val afterAck = feedRepository.getEntriesForFeed(feedUrl)
            assertNotNull(afterAck[0].acknowledgedAtMs)
            assertEquals(currentClockMs, afterAck[0].acknowledgedAtMs)
            assertNull(afterAck[1].acknowledgedAtMs)

            // Non-cancellation DB failure must be isolated and routing must proceed.
            interceptedLiteBoxDriver.onAckExecute = {
                throw IllegalStateException("Simulated transient SQLITE_BUSY on ack")
            }
            val isolatedOutcome = router.routeExternalIntent(ackIntent)
            assertTrue(isolatedOutcome is RouteOutcome.LaunchedNewDocument)
            assertEquals(2, fakeLauncher.browserLaunches.size)

            // CancellationException must propagate cleanly without being swallowed.
            interceptedLiteBoxDriver.onAckExecute = {
                throw CancellationException("Simulated coroutine cancellation")
            }
            var caughtCancellation = false
            try {
                router.routeExternalIntent(ackIntent)
            } catch (_: CancellationException) {
                caughtCancellation = true
            }
            assertTrue("Expected CancellationException to rethrow", caughtCancellation)
        }

    @Test
    fun routeLaunchRequest_coloredSandboxNewDocument_invokesLaunchReaperStrictlyBeforeStartActivity() =
        runTest(testDispatcher) {
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = "red-app",
                    name = "Red App",
                    startUrl = "https://red.example/",
                    sandbox = Sandbox.RED.suffix,
                ),
            )
            val events = mutableListOf<String>()
            val trackingLauncher = object : ActivityLauncher {
                override fun startBrowserActivity(
                    targetClass: Class<out BrowserActivity>,
                    url: String?,
                    liteAppKey: String?,
                    destination: BrowserDestination,
                ) {
                    events += "launch:${targetClass.simpleName}"
                }

                override fun startAdminHome() {
                    events += "admin"
                }
            }
            val router = createRouter(
                activityLauncher = trackingLauncher,
                beforeSandboxLaunchReapFn = { sandbox ->
                    events += "reap:${sandbox.name}"
                },
            )

            val outcome = router.routeLaunchRequest(
                LiteAppLaunchRequest(
                    liteAppKey = "red-app",
                    url = null,
                    destination = BrowserDestination.WEB,
                    forceIncognito = false,
                ),
            )

            assertEquals(
                RouteOutcome.LaunchedNewDocument(
                    targetClass = BrowserActivityRed::class.java,
                    liteAppKey = "red-app",
                    url = "https://red.example/",
                    destination = BrowserDestination.WEB,
                ),
                outcome,
            )
            assertEquals(listOf("reap:RED", "launch:BrowserActivityRed"), events)
        }

    @Test
    fun routeLaunchRequest_reusedTaskDefaultAndIncognito_skipBeforeSandboxLaunchReaper() =
        runTest(testDispatcher) {
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = "red-app",
                    name = "Red App",
                    startUrl = "https://red.example/",
                    sandbox = Sandbox.RED.suffix,
                ),
            )
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = "default-app",
                    name = "Default App",
                    startUrl = "https://default.example/",
                    sandbox = Sandbox.DEFAULT.suffix,
                ),
            )
            fakeTasks += AppTaskSnapshot(
                componentClassName = BrowserActivityRed::class.java.name,
                categories = setOf("red-app"),
                dataHost = "red.example",
                moveToFront = {},
            )

            val reaped = mutableListOf<Sandbox>()
            val router = createRouter(
                beforeSandboxLaunchReapFn = { sandbox -> reaped += sandbox },
            )

            val reusedOutcome = router.routeLaunchRequest(
                LiteAppLaunchRequest(liteAppKey = "red-app", url = null, destination = BrowserDestination.WEB),
            )
            assertTrue(reusedOutcome is RouteOutcome.ReusedTask)

            val defaultOutcome = router.routeLaunchRequest(
                LiteAppLaunchRequest(liteAppKey = "default-app", url = null, destination = BrowserDestination.WEB),
            )
            assertTrue(defaultOutcome is RouteOutcome.LaunchedNewDocument)
            assertEquals(BrowserActivity::class.java, (defaultOutcome as RouteOutcome.LaunchedNewDocument).targetClass)

            val incognitoOutcome = router.routeLaunchRequest(
                LiteAppLaunchRequest(
                    liteAppKey = null,
                    url = "https://unmatched.example/",
                    destination = BrowserDestination.WEB,
                    forceIncognito = true,
                ),
            )
            assertTrue(incognitoOutcome is RouteOutcome.LaunchedNewDocument)
            assertEquals(IncognitoActivity::class.java, (incognitoOutcome as RouteOutcome.LaunchedNewDocument).targetClass)

            assertTrue("Expected launch reaper not to run, got $reaped", reaped.isEmpty())
        }

    @Test
    fun routeLaunchRequest_beforeSandboxLaunchReapFailure_isolatesErrorsAndPropagatesCancellation() =
        runTest(testDispatcher) {
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = "red-app",
                    name = "Red App",
                    startUrl = "https://red.example/",
                    sandbox = Sandbox.RED.suffix,
                ),
            )

            val failingRouter = createRouter(
                beforeSandboxLaunchReapFn = { throw IllegalStateException("Simulated reaper failure") },
            )
            val outcome = failingRouter.routeLaunchRequest(
                LiteAppLaunchRequest(liteAppKey = "red-app", url = null, destination = BrowserDestination.WEB),
            )
            assertEquals(
                RouteOutcome.LaunchedNewDocument(
                    targetClass = BrowserActivityRed::class.java,
                    liteAppKey = "red-app",
                    url = "https://red.example/",
                    destination = BrowserDestination.WEB,
                ),
                outcome,
            )
            assertEquals(1, fakeLauncher.browserLaunches.size)

            val cancellingRouter = createRouter(
                beforeSandboxLaunchReapFn = { throw CancellationException("Cancelled during launch reap") },
            )
            var cancelled = false
            try {
                cancellingRouter.routeLaunchRequest(
                    LiteAppLaunchRequest(liteAppKey = "red-app", url = null, destination = BrowserDestination.WEB),
                )
            } catch (_: CancellationException) {
                cancelled = true
            }
            assertTrue("Expected CancellationException to propagate", cancelled)
            assertEquals(1, fakeLauncher.browserLaunches.size)
        }

    @Test
    fun routePrecedence_domainRuleBeatsHostMatcher_explicitKeyAndOverrideTakePrecedence() =
        runTest(testDispatcher) {
            val workProfile = sandboxPolicyRepository.createCustomProfile("Work", "#1E88E5")
            val workId = SandboxId.CustomProfile(workProfile.profileId)
            val personalProfile = sandboxPolicyRepository.createCustomProfile("Personal", "#43A047")
            val personalId = SandboxId.CustomProfile(personalProfile.profileId)

            // Saved LiteApp on DEFAULT for example.com; containment rule binds example.com to RED.
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = "example-default",
                    name = "Example Default",
                    startUrl = "https://example.com/",
                    sandbox = Sandbox.DEFAULT.suffix,
                ),
            )
            // Saved LiteApp on RED for news.example.com.
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = "news-red",
                    name = "News Red",
                    startUrl = "https://news.example.com/",
                    sandbox = Sandbox.RED.suffix,
                ),
            )
            // Saved LiteApp on Work profile.
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = "work-app",
                    name = "Work App",
                    startUrl = "https://work.example.com/",
                    sandbox = workProfile.profileId,
                ),
            )
            sandboxPolicyRepository.upsertDomainRule(
                SandboxDomainRule(
                    hostPattern = "example.com",
                    sandboxId = SandboxId.BuiltIn(Sandbox.RED),
                    enabled = true,
                ),
            )
            sandboxPolicyRepository.upsertDomainRule(
                SandboxDomainRule(
                    hostPattern = "news.example.com",
                    sandboxId = SandboxId.BuiltIn(Sandbox.RED),
                    enabled = true,
                ),
            )
            sandboxPolicyRepository.upsertDomainRule(
                SandboxDomainRule(
                    hostPattern = "disabled.unmatched.example",
                    sandboxId = SandboxId.BuiltIn(Sandbox.BLUE),
                    enabled = false,
                ),
            )

            val router = createRouter(multiProfileSupportedProvider = { true })

            // 1. Generic inbound URL matching enabled SandboxDomainRule overrides LiteAppHostMatcher (example.com is on DEFAULT, rule says RED).
            // Since matched LiteApp's sandbox != RED, effectiveLiteApp must NOT attach.
            val domainRuleOutcome = router.routeExternalIntent(
                WebIntentParser.parseRaw(
                    intentDataString = "https://example.com/inbox",
                    pageExtra = null,
                    urlExtra = null,
                    explicitKeyExtra = null,
                    destinationExtra = null,
                    hasAppBrowserCategory = false,
                    feedSourceUrlExtra = null,
                    entryIdsExtra = null,
                    hasNotificationId = false,
                    notificationIdExtra = 0,
                ),
            )
            assertEquals(
                RouteOutcome.LaunchedNewDocument(
                    targetClass = BrowserActivityRed::class.java,
                    liteAppKey = null,
                    url = "https://example.com/inbox",
                    destination = BrowserDestination.WEB,
                ),
                domainRuleOutcome,
            )
            assertEquals("sandbox.red", fakeLauncher.detailedLaunches.last().sandboxIdRouteKey)
            assertEquals(false, fakeLauncher.detailedLaunches.last().launchedExplicitlyByKey)

            // 2. When matched LiteApp's sandbox EQUALS matchedRule.sandboxId, LiteApp attaches automatically.
            val matchedInRuleOutcome = router.routeExternalIntent(
                WebIntentParser.parseRaw(
                    intentDataString = "https://news.example.com/feed",
                    pageExtra = null,
                    urlExtra = null,
                    explicitKeyExtra = null,
                    destinationExtra = null,
                    hasAppBrowserCategory = false,
                    feedSourceUrlExtra = null,
                    entryIdsExtra = null,
                    hasNotificationId = false,
                    notificationIdExtra = 0,
                ),
            )
            assertEquals("news-red", (matchedInRuleOutcome as RouteOutcome.LaunchedNewDocument).liteAppKey)
            assertEquals("sandbox.red", fakeLauncher.detailedLaunches.last().sandboxIdRouteKey)
            assertEquals(false, fakeLauncher.detailedLaunches.last().launchedExplicitlyByKey)

            // 3. Disabled SandboxDomainRule is ignored; unmatched URL falls back to :incognito.
            val disabledRuleOutcome = router.routeExternalIntent(
                WebIntentParser.parseRaw(
                    intentDataString = "https://disabled.unmatched.example/page",
                    pageExtra = null,
                    urlExtra = null,
                    explicitKeyExtra = null,
                    destinationExtra = null,
                    hasAppBrowserCategory = false,
                    feedSourceUrlExtra = null,
                    entryIdsExtra = null,
                    hasNotificationId = false,
                    notificationIdExtra = 0,
                ),
            )
            assertEquals(IncognitoActivity::class.java, (disabledRuleOutcome as RouteOutcome.LaunchedNewDocument).targetClass)
            assertEquals("incognito", fakeLauncher.detailedLaunches.last().sandboxIdRouteKey)

            // 4. Explicit EXTRA_LITE_APP_KEY preserves LiteApp.sandbox even when a domain rule targets a different sandbox.
            sandboxPolicyRepository.upsertDomainRule(
                SandboxDomainRule(
                    hostPattern = "work.example.com",
                    sandboxId = personalId,
                    enabled = true,
                ),
            )
            val explicitKeyOutcome = router.routeLaunchRequest(
                LiteAppLaunchRequest(
                    liteAppKey = "work-app",
                    url = null,
                    destination = BrowserDestination.WEB,
                ),
            )
            assertEquals(BrowserActivity::class.java, (explicitKeyOutcome as RouteOutcome.LaunchedNewDocument).targetClass)
            assertEquals("work-app", explicitKeyOutcome.liteAppKey)
            assertEquals(workId.routeKey, fakeLauncher.detailedLaunches.last().sandboxIdRouteKey)
            assertEquals(true, fakeLauncher.detailedLaunches.last().launchedExplicitlyByKey)

            // 5. sandboxIdOverride beats explicit key & domain rule, and only attaches LiteApp when sandbox matches targetSandboxId.
            val overrideOutcome = router.routeLaunchRequest(
                LiteAppLaunchRequest(
                    liteAppKey = "example-default",
                    url = "https://work.example.com/docs",
                    destination = BrowserDestination.WEB,
                    sandboxIdOverride = workId.routeKey,
                ),
            )
            assertEquals(BrowserActivity::class.java, (overrideOutcome as RouteOutcome.LaunchedNewDocument).targetClass)
            assertEquals("work-app", overrideOutcome.liteAppKey)
            assertEquals(workId.routeKey, fakeLauncher.detailedLaunches.last().sandboxIdRouteKey)

            val overrideMismatchOutcome = router.routeLaunchRequest(
                LiteAppLaunchRequest(
                    liteAppKey = "work-app",
                    url = "https://work.example.com/docs",
                    destination = BrowserDestination.WEB,
                    sandboxIdOverride = personalId.routeKey,
                ),
            )
            assertNull((overrideMismatchOutcome as RouteOutcome.LaunchedNewDocument).liteAppKey)
            assertEquals(personalId.routeKey, fakeLauncher.detailedLaunches.last().sandboxIdRouteKey)

            // 6. Deleted custom profile referenced by LiteApp falls back cleanly to DEFAULT.
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = "orphan-app",
                    name = "Orphan App",
                    startUrl = "https://orphan.example.com/",
                    sandbox = "profile.deleted_profile",
                ),
            )
            val orphanOutcome = router.routeLaunchRequest(
                LiteAppLaunchRequest(liteAppKey = "orphan-app", url = null),
            )
            assertEquals(BrowserActivity::class.java, (orphanOutcome as RouteOutcome.LaunchedNewDocument).targetClass)
            assertEquals(SandboxId.DEFAULT_ROUTE_KEY, fakeLauncher.detailedLaunches.last().sandboxIdRouteKey)
        }

    @Test
    fun customProfileTaskReuseAndMultiProfileFallback_scopingAndFailClosedBehavior() =
        runTest(testDispatcher) {
            val workProfile = sandboxPolicyRepository.createCustomProfile("Work", "#1E88E5")
            val personalProfile = sandboxPolicyRepository.createCustomProfile("Personal", "#43A047")
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = "portal-work",
                    name = "Portal Work",
                    startUrl = "https://portal.example.com/",
                    sandbox = workProfile.profileId,
                ),
            )
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = "portal-personal",
                    name = "Portal Personal",
                    startUrl = "https://portal.example.com/",
                    sandbox = personalProfile.profileId,
                ),
            )
            sandboxPolicyRepository.upsertDomainRule(
                SandboxDomainRule(
                    hostPattern = "anon.example.com",
                    sandboxId = SandboxId.CustomProfile(workProfile.profileId),
                    enabled = true,
                ),
            )

            // Existing task on BrowserActivity for personalProfile + existing anonymous task with sandbox category only.
            var personalMoved = 0
            var workHostMoved = 0
            var anonWorkMoved = 0
            fakeTasks += AppTaskSnapshot(
                componentClassName = BrowserActivity::class.java.name,
                categories = setOf(
                    "portal-personal",
                    "${LaunchIntentExtras.SANDBOX_CATEGORY_PREFIX}${personalProfile.profileId}",
                ),
                dataHost = "portal.example.com",
                moveToFront = { personalMoved++ },
            )
            fakeTasks += AppTaskSnapshot(
                componentClassName = BrowserActivity::class.java.name,
                categories = setOf(
                    "${LaunchIntentExtras.SANDBOX_CATEGORY_PREFIX}${workProfile.profileId}",
                ),
                dataHost = "anon.example.com",
                moveToFront = { anonWorkMoved++ },
            )

            val router = createRouter(multiProfileSupportedProvider = { true })

            // Must NOT reuse personalProfile task when launching portal-work!
            val workLaunch = router.routeLaunchRequest(
                LiteAppLaunchRequest(liteAppKey = "portal-work", url = "https://portal.example.com/home"),
            )
            assertTrue(workLaunch is RouteOutcome.LaunchedNewDocument)
            assertEquals(0, personalMoved)
            assertEquals(workProfile.profileId, fakeLauncher.detailedLaunches.last().sandboxIdRouteKey)

            // Task with ONLY "litebox.sandbox:profile.work" (no LiteApp category) and matching host must NOT be reused
            // because keyless anonymous tasks lack liteAppKey and would drop PendingUrlAction.
            fakeTasks += AppTaskSnapshot(
                componentClassName = BrowserActivity::class.java.name,
                categories = setOf("${LaunchIntentExtras.SANDBOX_CATEGORY_PREFIX}${workProfile.profileId}"),
                dataHost = "portal.example.com",
                moveToFront = { workHostMoved++ },
            )
            val keylessWork = router.routeLaunchRequest(
                LiteAppLaunchRequest(liteAppKey = "portal-work", url = "https://portal.example.com/tab"),
            )
            assertTrue(keylessWork is RouteOutcome.LaunchedNewDocument)
            assertEquals(0, workHostMoved)

            // Keyed task with both "portal-work" and "litebox.sandbox:profile.work" IS reused.
            var workKeyedMoved = 0
            fakeTasks += AppTaskSnapshot(
                componentClassName = BrowserActivity::class.java.name,
                categories = setOf(
                    "portal-work",
                    "${LaunchIntentExtras.SANDBOX_CATEGORY_PREFIX}${workProfile.profileId}",
                ),
                dataHost = "portal.example.com",
                moveToFront = { workKeyedMoved++ },
            )
            val reusedWork = router.routeLaunchRequest(
                LiteAppLaunchRequest(liteAppKey = "portal-work", url = "https://portal.example.com/tab"),
            )
            assertTrue(reusedWork is RouteOutcome.ReusedTask)
            assertEquals(1, workKeyedMoved)

            // Anonymous domain containment launch (effectiveKey == null) MUST NEVER reuse existing tasks (Builder Call #1).
            val anonOutcome = router.routeExternalIntent(
                WebIntentParser.parseRaw(
                    intentDataString = "https://anon.example.com/2",
                    pageExtra = null,
                    urlExtra = null,
                    explicitKeyExtra = null,
                    destinationExtra = null,
                    hasAppBrowserCategory = false,
                    feedSourceUrlExtra = null,
                    entryIdsExtra = null,
                    hasNotificationId = false,
                    notificationIdExtra = 0,
                ),
            )
            assertTrue(anonOutcome is RouteOutcome.LaunchedNewDocument)
            assertEquals(0, anonWorkMoved)
            assertEquals(workProfile.profileId, fakeLauncher.detailedLaunches.last().sandboxIdRouteKey)

            // Fail-closed fallback when MULTI_PROFILE is unsupported -> IncognitoActivity + EXTRA_MULTI_PROFILE_FALLBACK = true.
            val fallbackRouter = createRouter(multiProfileSupportedProvider = { false })
            val fallbackOutcome = fallbackRouter.routeLaunchRequest(
                LiteAppLaunchRequest(liteAppKey = "portal-work", url = null),
            )
            assertEquals(
                IncognitoActivity::class.java,
                (fallbackOutcome as RouteOutcome.LaunchedNewDocument).targetClass,
            )
            assertTrue(fakeLauncher.detailedLaunches.last().multiProfileFallbackNotice)
            assertEquals("incognito", fakeLauncher.detailedLaunches.last().sandboxIdRouteKey)
        }

    @Test
    fun resolveDomainContainmentOwnerReadsAuthoritativeDbOverStaleEvaluator() =
        runTest(testDispatcher) {
            sandboxPolicyRepository.upsertDomainRule(
                SandboxDomainRule(
                    hostPattern = "example.com",
                    sandboxId = SandboxId.BuiltIn(Sandbox.BLUE),
                    enabled = true,
                ),
            )
            val staleEvaluator = object : DomainContainmentPolicyEvaluator {
                override fun resolveOwnerForUrl(url: String?): DomainContainmentMatch =
                    DomainContainmentMatch(
                        matchedPattern = "example.com",
                        ownerSandboxId = SandboxId.BuiltIn(Sandbox.RED),
                    )
            }
            val router = createRouter(domainContainmentEvaluatorProvider = { staleEvaluator })
            val parsed = WebIntentParser.parseRaw(
                intentDataString = "https://example.com/login",
                pageExtra = null,
                urlExtra = null,
                explicitKeyExtra = null,
                destinationExtra = null,
                hasAppBrowserCategory = false,
                feedSourceUrlExtra = null,
                entryIdsExtra = null,
                hasNotificationId = false,
                notificationIdExtra = 0,
            )

            val outcome = router.routeExternalIntent(parsed)

            assertEquals(
                RouteOutcome.LaunchedNewDocument(
                    targetClass = BrowserActivityBlue::class.java,
                    liteAppKey = null,
                    url = "https://example.com/login",
                    destination = BrowserDestination.WEB,
                ),
                outcome,
            )
        }

    private fun createRouter(
        activityLauncher: ActivityLauncher = fakeLauncher,
        beforeSandboxLaunchReapFn: suspend (Sandbox) -> Unit = {},
        domainContainmentEvaluatorProvider: (() -> DomainContainmentPolicyEvaluator)? = null,
        multiProfileSupportedProvider: () -> Boolean = { true },
    ): MultiWindowRouter =
        MultiWindowRouter(
            liteAppRepository = liteAppRepository,
            feedRepository = feedRepository,
            prefsRepository = prefsRepository,
            appTaskGateway = AppTaskGateway { fakeTasks.toList() },
            activityLauncher = activityLauncher,
            effectiveTldPlusOneFn = blockerEngine::effectiveTldPlusOne,
            cleanUrlFn = ::cleanUrl,
            ioDispatcher = testDispatcher,
            clock = { currentClockMs },
            beforeSandboxLaunchReapFn = beforeSandboxLaunchReapFn,
            sandboxPolicyRepository = sandboxPolicyRepository,
            domainContainmentEvaluatorProvider = domainContainmentEvaluatorProvider,
            multiProfileSupportedProvider = multiProfileSupportedProvider,
        )

    private data class LaunchCall(
        val targetClass: Class<out BrowserActivity>,
        val url: String?,
        val liteAppKey: String?,
        val destination: BrowserDestination,
    )

    private data class DetailedLaunchCall(
        val targetClass: Class<out BrowserActivity>,
        val url: String?,
        val liteAppKey: String?,
        val destination: BrowserDestination,
        val sandboxIdRouteKey: String?,
        val multiProfileFallbackNotice: Boolean,
        val launchedExplicitlyByKey: Boolean,
    )

    private class FakeActivityLauncher : ActivityLauncher {
        val browserLaunches = mutableListOf<LaunchCall>()
        val detailedLaunches = mutableListOf<DetailedLaunchCall>()
        var adminHomeLaunches = 0

        override fun startBrowserActivity(
            targetClass: Class<out BrowserActivity>,
            url: String?,
            liteAppKey: String?,
            destination: BrowserDestination,
        ) {
            browserLaunches += LaunchCall(targetClass, url, liteAppKey, destination)
        }

        override fun startBrowserActivity(
            targetClass: Class<out BrowserActivity>,
            url: String?,
            liteAppKey: String?,
            destination: BrowserDestination,
            sandboxIdRouteKey: String?,
            multiProfileFallbackNotice: Boolean,
            launchedExplicitlyByKey: Boolean,
        ) {
            browserLaunches += LaunchCall(targetClass, url, liteAppKey, destination)
            detailedLaunches += DetailedLaunchCall(
                targetClass = targetClass,
                url = url,
                liteAppKey = liteAppKey,
                destination = destination,
                sandboxIdRouteKey = sandboxIdRouteKey,
                multiProfileFallbackNotice = multiProfileFallbackNotice,
                launchedExplicitlyByKey = launchedExplicitlyByKey,
            )
        }

        override fun startAdminHome() {
            adminHomeLaunches++
        }
    }

    private class InterceptingSqlDriver(
        private val delegate: SqlDriver,
    ) : SqlDriver {
        @Volatile
        var onAckExecute: (() -> Unit)? = null

        override fun <R> executeQuery(
            identifier: Int?,
            sql: String,
            mapper: (SqlCursor) -> QueryResult<R>,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<R> = delegate.executeQuery(identifier, sql, mapper, parameters, binders)

        override fun execute(
            identifier: Int?,
            sql: String,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<Long> {
            if (sql.contains("acknowledgedAtMs")) {
                onAckExecute?.invoke()
            }
            return delegate.execute(identifier, sql, parameters, binders)
        }

        override fun newTransaction(): QueryResult<Transacter.Transaction> = delegate.newTransaction()

        override fun currentTransaction(): Transacter.Transaction? = delegate.currentTransaction()

        override fun addListener(vararg queryKeys: String, listener: Query.Listener) =
            delegate.addListener(*queryKeys, listener = listener)

        override fun removeListener(vararg queryKeys: String, listener: Query.Listener) =
            delegate.removeListener(*queryKeys, listener = listener)

        override fun notifyListeners(vararg queryKeys: String) = delegate.notifyListeners(*queryKeys)

        override fun close() = delegate.close()
    }
}
