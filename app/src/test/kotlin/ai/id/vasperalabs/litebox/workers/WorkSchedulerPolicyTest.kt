package ai.id.vasperalabs.litebox.workers

import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.NetworkType
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequest
import androidx.work.WorkRequest
import androidx.work.workDataOf
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import ai.id.vasperalabs.litebox.openInMemoryLiteBoxDb
import ai.id.vasperalabs.litebox.openInMemoryPrefsDb
import ai.id.vasperalabs.litebox.core.database.FeedRepository
import ai.id.vasperalabs.litebox.core.model.EnabledEndpoint
import ai.id.vasperalabs.litebox.core.model.FeedEntry
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.prefs.PrefsRepository
import ai.id.vasperalabs.litebox.feeds.NotificationDismissReceiver
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.util.concurrent.TimeUnit

class WorkSchedulerPolicyTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var liteBoxDriver: JdbcSqliteDriver
    private lateinit var prefsDriver: JdbcSqliteDriver
    private lateinit var feedRepository: FeedRepository
    private lateinit var prefsRepository: PrefsRepository

    @Before
    fun setUp() {
        val liteBox = openInMemoryLiteBoxDb()
        liteBoxDriver = liteBox.driver
        feedRepository = FeedRepository(liteBox.db, testDispatcher)

        val prefs = openInMemoryPrefsDb()
        prefsDriver = prefs.driver
        prefsRepository = PrefsRepository(prefs.db, ioDispatcher = testDispatcher)
    }

    @After
    fun tearDown() {
        liteBoxDriver.close()
        prefsDriver.close()
    }

    @Test
    fun clampNotificationIntervalSec_belowMinimumAndDisabled_clampsOrDisables() {
        assertNull(WorkScheduler.clampNotificationIntervalSec(-1L))
        assertNull(WorkScheduler.clampNotificationIntervalSec(0L))
        assertNull(WorkScheduler.clampNotificationIntervalSec(-900L))
        assertEquals(900L, WorkScheduler.clampNotificationIntervalSec(1L))
        assertEquals(900L, WorkScheduler.clampNotificationIntervalSec(60L))
        assertEquals(900L, WorkScheduler.clampNotificationIntervalSec(899L))
        assertEquals(900L, WorkScheduler.clampNotificationIntervalSec(900L))
        assertEquals(10_800L, WorkScheduler.clampNotificationIntervalSec(10_800L))
    }

    @Test
    fun assetDownloadRequestConfig_expeditedAndNormal_neverCombinesExpeditedWithDelay() {
        val expeditedConfig = WorkScheduler.assetDownloadRequestConfig(isExpedited = true)
        assertTrue(expeditedConfig.expedited)
        assertEquals(0L, expeditedConfig.initialDelayMinutes)

        val normalConfig = WorkScheduler.assetDownloadRequestConfig(isExpedited = false)
        assertFalse(normalConfig.expedited)
        assertEquals(1L, normalConfig.initialDelayMinutes)
    }

    @Test
    fun shouldSchedulePeriodicWork_onlyMainProcess_skipsPhoenixIncognitoAndSandboxes() {
        assertTrue(WorkScheduler.shouldSchedulePeriodicWork(Sandbox.DEFAULT))
        assertFalse(WorkScheduler.shouldSchedulePeriodicWork(Sandbox.INCOGNITO))
        assertFalse(WorkScheduler.shouldSchedulePeriodicWork(Sandbox.RED))
        assertFalse(WorkScheduler.shouldSchedulePeriodicWork(Sandbox.BLUE))
        Sandbox.entries
            .filter { it != Sandbox.DEFAULT }
            .forEach { sandbox ->
                assertFalse("Expected false for $sandbox", WorkScheduler.shouldSchedulePeriodicWork(sandbox))
            }

        val packageName = "ai.id.vasperalabs.litebox"
        assertTrue(WorkScheduler.shouldSchedulePeriodicWork(processName = packageName, packageName = packageName))
        assertFalse(WorkScheduler.shouldSchedulePeriodicWork("$packageName:phoenix", packageName))
        assertFalse(WorkScheduler.shouldSchedulePeriodicWork("$packageName:incognito", packageName))
        assertFalse(WorkScheduler.shouldSchedulePeriodicWork("$packageName:sandbox.red", packageName))
        assertFalse(WorkScheduler.shouldSchedulePeriodicWork("$packageName:other", packageName))
    }

    @Test
    fun workScheduler_startupAndDisableAndAssetEnqueue_enforcesPoliciesAndAcknowledgesOnCancel() = runTest(testDispatcher) {
        val nowMs = 1_760_000_000_000L
        val fakeWorkOps = RecordingWorkOperations()
        val fakePresenter = RecordingNotificationPresenter()
        val scheduler = WorkScheduler(
            prefsRepository = prefsRepository,
            feedRepository = feedRepository,
            notificationPresenter = fakePresenter,
            workOperations = fakeWorkOps,
            isPhoenixProcess = { false },
            clock = { nowMs },
        )

        prefsRepository.setFeedNotificationsEnabled(true)
        prefsRepository.setNotificationsSyncFrequencySec(60L)
        scheduler.scheduleStartupPeriodicWork()

        assertEquals(3, fakeWorkOps.periodicEnqueues.size)
        val blockerReq = fakeWorkOps.periodicEnqueues.single { it.uniqueWorkName == WorkScheduler.WORK_CONTENT_BLOCKER }
        assertEquals(ExistingPeriodicWorkPolicy.KEEP, blockerReq.policy)
        assertTrue(WorkScheduler.WORK_CONTENT_BLOCKER in blockerReq.request.tags)
        assertEquals(TimeUnit.DAYS.toMillis(7), blockerReq.request.workSpec.intervalDuration)
        assertEquals(NetworkType.CONNECTED, blockerReq.request.workSpec.constraints.requiredNetworkType)

        val uaReq = fakeWorkOps.periodicEnqueues.single { it.uniqueWorkName == WorkScheduler.WORK_USER_AGENT_PRESETS }
        assertEquals(ExistingPeriodicWorkPolicy.KEEP, uaReq.policy)
        assertTrue(WorkScheduler.WORK_USER_AGENT_PRESETS in uaReq.request.tags)
        assertEquals(TimeUnit.DAYS.toMillis(7), uaReq.request.workSpec.intervalDuration)
        assertEquals(NetworkType.CONNECTED, uaReq.request.workSpec.constraints.requiredNetworkType)

        val notifReq = fakeWorkOps.periodicEnqueues.single { it.uniqueWorkName == WorkScheduler.WORK_NOTIFICATIONS }
        assertEquals(ExistingPeriodicWorkPolicy.KEEP, notifReq.policy)
        assertTrue(WorkScheduler.WORK_NOTIFICATIONS in notifReq.request.tags)
        assertEquals(TimeUnit.SECONDS.toMillis(900L), notifReq.request.workSpec.intervalDuration)
        assertEquals(NetworkType.CONNECTED, notifReq.request.workSpec.constraints.requiredNetworkType)

        // Replace policy updates NotificationsWork when settings change.
        scheduler.scheduleOrCancelNotificationsSync(enabled = true, frequencySec = 10_800L, replace = true)
        val replacedNotif = fakeWorkOps.periodicEnqueues.last()
        assertEquals(ExistingPeriodicWorkPolicy.UPDATE, replacedNotif.policy)
        assertEquals(TimeUnit.SECONDS.toMillis(10_800L), replacedNotif.request.workSpec.intervalDuration)

        // Disabling notifications cancels unique work + tag, marks entries acknowledged, and cancels active notifications.
        val feedUrl = "https://news.example/rss.xml"
        feedRepository.insertEntries(
            feedSourceUrl = feedUrl,
            entries = listOf(FeedEntry(title = "Pending Item", url = "https://news.example/1")),
        )
        scheduler.scheduleOrCancelNotificationsSync(enabled = false, frequencySec = 10_800L)
        assertEquals(listOf(WorkScheduler.WORK_NOTIFICATIONS), fakeWorkOps.cancelledUniqueWorks)
        assertEquals(listOf(WorkScheduler.WORK_NOTIFICATIONS), fakeWorkOps.cancelledTags)
        assertEquals(1, fakePresenter.cancelAllCount)
        assertEquals(nowMs, feedRepository.getEntriesForFeed(feedUrl).single().acknowledgedAtMs)

        // One-time AssetDownloadWorker never combines setExpedited with setInitialDelay.
        scheduler.enqueueAssetDownload(bundledAssetPath = "fonts/v1/index.json", isExpedited = true)
        scheduler.enqueueAssetDownload(assetsJsonUrl = "https://example.org/fonts.json", isExpedited = false)
        assertEquals(2, fakeWorkOps.enqueuedRequests.size)

        val expeditedSpec = fakeWorkOps.enqueuedRequests[0].workSpec
        assertTrue(expeditedSpec.expedited)
        assertEquals(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST, expeditedSpec.outOfQuotaPolicy)
        assertEquals(0L, expeditedSpec.initialDelay)
        assertEquals("fonts/v1/index.json", expeditedSpec.input.getString(AssetDownloadWorker.KEY_BUNDLED_ASSET_PATH))
        assertEquals(setOf(AssetDownloadWorker::class.java.name), fakeWorkOps.enqueuedRequests[0].tags)

        val delayedSpec = fakeWorkOps.enqueuedRequests[1].workSpec
        assertFalse(delayedSpec.expedited)
        assertEquals(TimeUnit.MINUTES.toMillis(1), delayedSpec.initialDelay)
        assertEquals("https://example.org/fonts.json", delayedSpec.input.getString(AssetDownloadWorker.KEY_ASSETS_JSON_URL))
        assertEquals(setOf(AssetDownloadWorker::class.java.name), fakeWorkOps.enqueuedRequests[1].tags)
    }

    @Test
    fun workScheduler_phoenixProcess_skipsStartupScheduling() = runTest(testDispatcher) {
        val fakeWorkOps = RecordingWorkOperations()
        val scheduler = WorkScheduler(
            prefsRepository = prefsRepository,
            feedRepository = feedRepository,
            notificationPresenter = RecordingNotificationPresenter(),
            workOperations = fakeWorkOps,
            isPhoenixProcess = { true },
        )

        scheduler.scheduleStartupPeriodicWork()

        assertTrue(fakeWorkOps.periodicEnqueues.isEmpty())
        assertTrue(fakeWorkOps.enqueuedRequests.isEmpty())
    }

    @Test
    fun workers_mapOutcomeToResult_mapsSuccessRetryAndFailureCorrectly() {
        assertEquals(
            ListenableWorker.Result.success(),
            ContentBlockerFetcher.mapOutcomeToResult(SyncOutcome.SkippedFresh),
        )
        assertEquals(
            ListenableWorker.Result.success(),
            ContentBlockerFetcher.mapOutcomeToResult(SyncOutcome.Success),
        )
        assertEquals(
            ListenableWorker.Result.retry(),
            ContentBlockerFetcher.mapOutcomeToResult(SyncOutcome.Retry("network")),
        )
        assertEquals(
            ListenableWorker.Result.failure(workDataOf(ContentBlockerFetcher.KEY_ERROR to "bad catalog")),
            ContentBlockerFetcher.mapOutcomeToResult(SyncOutcome.Failure("bad catalog")),
        )

        assertEquals(
            ListenableWorker.Result.retry(),
            UserAgentPresetsFetcher.mapOutcomeToResult(SyncOutcome.Retry("timeout")),
        )
        assertEquals(
            ListenableWorker.Result.failure(workDataOf(UserAgentPresetsFetcher.KEY_ERROR to "invalid bundled")),
            UserAgentPresetsFetcher.mapOutcomeToResult(SyncOutcome.Failure("invalid bundled")),
        )

        assertEquals(ListenableWorker.Result.success(), NotificationsWork.mapOutcomeToResult(FeedSyncOutcome.Disabled))
        assertEquals(
            ListenableWorker.Result.success(),
            NotificationsWork.mapOutcomeToResult(FeedSyncOutcome.AlreadyRunning),
        )
        val completed = NotificationsWork.mapOutcomeToResult(FeedSyncOutcome.Completed(insertedCount = 3, notifiedCount = 2))
        assertEquals(
            ListenableWorker.Result.success(
                workDataOf(
                    NotificationsWork.KEY_INSERTED_COUNT to 3,
                    NotificationsWork.KEY_NOTIFIED_COUNT to 2,
                ),
            ),
            completed,
        )

        assertEquals(
            ListenableWorker.Result.success(),
            AssetDownloadWorker.mapOutcomeToResult(SyncOutcome.Success, runAttemptCount = 0),
        )
        assertEquals(
            ListenableWorker.Result.retry(),
            AssetDownloadWorker.mapOutcomeToResult(SyncOutcome.Retry("transient"), runAttemptCount = 2),
        )
        assertEquals(
            ListenableWorker.Result.failure(workDataOf(AssetDownloadWorker.KEY_ASSET_DOWNLOAD_ERROR to "still failing")),
            AssetDownloadWorker.mapOutcomeToResult(SyncOutcome.Retry("still failing"), runAttemptCount = 3),
        )
        assertEquals(
            ListenableWorker.Result.failure(
                workDataOf(AssetDownloadWorker.KEY_ASSET_DOWNLOAD_ERROR to "traversal blocked"),
            ),
            AssetDownloadWorker.mapOutcomeToResult(SyncOutcome.Failure("traversal blocked"), runAttemptCount = 0),
        )
    }

    @Test
    fun notificationDismissReceiver_sanitizeDismissPayload_validatesActionAndExtras() {
        assertNull(
            NotificationDismissReceiver.sanitizeDismissPayload(
                action = "com.evil.WRONG_ACTION",
                feedSourceUrl = "https://news.example/rss.xml",
                entryIds = longArrayOf(1L, 2L),
                hasNotificationId = true,
                notificationId = 0,
            ),
        )

        assertNull(
            NotificationDismissReceiver.sanitizeDismissPayload(
                action = AndroidFeedNotificationPresenter.ACTION_DISMISS_NOTIFICATION,
                feedSourceUrl = "   ",
                entryIds = longArrayOf(-5L, 0L),
                hasNotificationId = false,
                notificationId = -1,
            ),
        )

        val valid = NotificationDismissReceiver.sanitizeDismissPayload(
            action = AndroidFeedNotificationPresenter.ACTION_DISMISS_NOTIFICATION,
            feedSourceUrl = "  https://news.example/rss.xml  ",
            entryIds = longArrayOf(10L, -1L, 0L, 10L, 20L),
            hasNotificationId = true,
            notificationId = 0,
        )
        assertNotNull(valid)
        assertEquals("https://news.example/rss.xml", valid?.feedSourceUrl)
        assertArrayEquals(longArrayOf(10L, 20L), valid?.entryIds)
        assertEquals(0, valid?.notificationId)
    }

    private class RecordingNotificationPresenter : FeedNotificationPresenter {
        var cancelAllCount = 0

        override fun canPostNotifications(): Boolean = true

        override fun present(endpoint: EnabledEndpoint, newEntries: List<FeedEntry>) = Unit

        override fun cancelAll() {
            cancelAllCount++
        }
    }

    private data class RecordedPeriodicEnqueue(
        val uniqueWorkName: String,
        val policy: ExistingPeriodicWorkPolicy,
        val request: PeriodicWorkRequest,
    )

    private class RecordingWorkOperations : WorkScheduler.WorkOperations {
        val periodicEnqueues = mutableListOf<RecordedPeriodicEnqueue>()
        val enqueuedRequests = mutableListOf<WorkRequest>()
        val cancelledUniqueWorks = mutableListOf<String>()
        val cancelledTags = mutableListOf<String>()

        override fun enqueue(request: WorkRequest) {
            enqueuedRequests += request
        }

        override fun enqueueUniquePeriodicWork(
            uniqueWorkName: String,
            existingPeriodicWorkPolicy: ExistingPeriodicWorkPolicy,
            request: PeriodicWorkRequest,
        ) {
            periodicEnqueues += RecordedPeriodicEnqueue(uniqueWorkName, existingPeriodicWorkPolicy, request)
        }

        override fun cancelUniqueWork(uniqueWorkName: String) {
            cancelledUniqueWorks += uniqueWorkName
        }

        override fun cancelAllWorkByTag(tag: String) {
            cancelledTags += tag
        }
    }
}
