package ai.id.vasperalabs.litebox.routing

import android.app.ActivityManager
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import ai.id.vasperalabs.litebox.core.database.SandboxActivityRepository
import ai.id.vasperalabs.litebox.core.database.SandboxPolicyRepository
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.model.SandboxPolicy
import ai.id.vasperalabs.litebox.core.model.SandboxReapTrigger
import ai.id.vasperalabs.litebox.core.prefs.PrefsRepository
import ai.id.vasperalabs.litebox.openInMemoryLiteBoxDb
import ai.id.vasperalabs.litebox.openInMemoryPrefsDb
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

class SandboxIdleReaperTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var driver: JdbcSqliteDriver
    private lateinit var liteBoxDriver: JdbcSqliteDriver
    private lateinit var prefsRepository: PrefsRepository
    private lateinit var activityRepository: SandboxActivityRepository

    @Before
    fun setUp() {
        val prefs = openInMemoryPrefsDb()
        driver = prefs.driver
        val ioDispatcher = kotlinx.coroutines.Dispatchers.IO
        prefsRepository = PrefsRepository(prefs.db, ioDispatcher = ioDispatcher)

        val liteBox = openInMemoryLiteBoxDb()
        liteBoxDriver = liteBox.driver
        activityRepository = SandboxActivityRepository(liteBox.db, ioDispatcher = ioDispatcher)
    }

    @After
    fun tearDown() {
        liteBoxDriver.close()
        driver.close()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun reap_enforcesPolicyClearsTerminatedTimestampsKeepsTimedOutAndPreservesStorage() = runTest {
        val pkg = "ai.id.vasperalabs.litebox"
        val myUid = 10_000
        val nowMs = 1_700_000_000_000L
        val dispatcher = UnconfinedTestDispatcher(testScheduler)

        prefsRepository.setSandboxMaxConcurrentProcesses(2)
        prefsRepository.setSandboxIdleTimeoutMinutes(30)

        // Seed activity timestamps: RED is oldest (idle > 30m), BLUE is timed out in kill test, GREEN is foreground.
        activityRepository.recordActive(Sandbox.RED, nowMs - 45 * 60_000L)
        activityRepository.recordActive(Sandbox.BLUE, nowMs - 40 * 60_000L)
        activityRepository.recordActive(Sandbox.GREEN, nowMs - 5 * 60_000L)

        // Create storage files that MUST NEVER be touched by the idle reaper.
        val dataDir = tempFolder.newFolder("data")
        val redCookies = File(File(dataDir, "app_webview_${Sandbox.RED.suffix}").apply { mkdirs() }, "Cookies").apply {
            writeText("keep-red-cookies")
        }
        val blueCookies = File(File(dataDir, "app_webview_${Sandbox.BLUE.suffix}").apply { mkdirs() }, "Cookies").apply {
            writeText("keep-blue-cookies")
        }

        val killedPids = mutableListOf<Int>()
        var fakeClockMs = 0L
        val liveProcesses = mutableListOf(
            SandboxProcessController.RunningProcessRecord(
                pid = 10,
                uid = myUid,
                processName = pkg,
                importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_FOREGROUND,
            ),
            SandboxProcessController.RunningProcessRecord(
                pid = 11,
                uid = myUid,
                processName = "$pkg:incognito",
                importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED,
            ),
            SandboxProcessController.RunningProcessRecord(
                pid = 21,
                uid = myUid,
                processName = "$pkg:sandbox.red",
                importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED,
            ),
            SandboxProcessController.RunningProcessRecord(
                pid = 22,
                uid = myUid,
                processName = "$pkg:sandbox.blue",
                importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED,
            ),
            SandboxProcessController.RunningProcessRecord(
                pid = 23,
                uid = myUid,
                processName = "$pkg:sandbox.green",
                importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE,
            ),
        )

        val controller = SandboxProcessController(
            packageName = pkg,
            myUidProvider = { myUid },
            myPidProvider = { 10 },
            runningProcessesProvider = { liveProcesses.toList() },
            readProcStatusFn = { null },
            pssKbFallbackFn = { null },
            closeSandboxTasksFn = { 1 },
            killPidFn = { pid ->
                killedPids += pid
                // RED (21) exits on signal; BLUE (22) stubbornly stays alive to test TimedOut.
                if (pid == 21) {
                    liveProcesses.removeAll { it.pid == 21 }
                }
            },
            clockMs = { fakeClockMs },
            delayFn = { ms -> fakeClockMs += ms },
        )

        val reaper = SandboxIdleReaper(
            processController = controller,
            activityRepository = activityRepository,
            prefsRepository = prefsRepository,
            clock = { nowMs },
            ioDispatcher = dispatcher,
        )

        val report = reaper.reap(SandboxReapTrigger.PeriodicOrResume)

        assertEquals(listOf(Sandbox.RED), report.reapedSandboxes)
        assertEquals(listOf(Sandbox.BLUE), report.timedOutSandboxes)
        // Incognito (11), Default (10), and foreground Green (23) were never targeted.
        assertFalse(10 in killedPids)
        assertFalse(11 in killedPids)
        assertFalse(23 in killedPids)

        // Activity timestamp cleared for terminated RED, preserved for timed-out BLUE and running GREEN.
        val remainingTimestamps = activityRepository.getAllLastActiveMs()
        assertNull(remainingTimestamps[Sandbox.RED])
        assertEquals(nowMs - 40 * 60_000L, remainingTimestamps[Sandbox.BLUE])
        assertEquals(nowMs - 5 * 60_000L, remainingTimestamps[Sandbox.GREEN])

        // Storage directories remain completely untouched.
        assertTrue(redCookies.exists())
        assertTrue(blueCookies.exists())
    }

    @Test
    fun reap_runsBothSnapshotAndTerminationOnInjectedIoDispatcher() = runBlocking {
        val pkg = "ai.id.vasperalabs.litebox"
        val myUid = 10_000
        val nowMs = 1_700_000_000_000L

        prefsRepository.setSandboxMaxConcurrentProcesses(1)
        prefsRepository.setSandboxIdleTimeoutMinutes(30)
        activityRepository.recordActive(Sandbox.RED, nowMs - 45 * 60_000L)

        val callerExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "reaper-caller-thread") }
        val ioExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "reaper-io-thread") }
        val callerDispatcher = callerExecutor.asCoroutineDispatcher()
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()

        try {
            val snapshotThreads = CopyOnWriteArrayList<String>()
            val closeTasksThreads = CopyOnWriteArrayList<String>()
            val killThreads = CopyOnWriteArrayList<String>()
            val liveProcesses = mutableListOf(
                SandboxProcessController.RunningProcessRecord(
                    pid = 21,
                    uid = myUid,
                    processName = "$pkg:sandbox.red",
                    importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED,
                ),
            )
            var fakeClockMs = 0L
            val controller = SandboxProcessController(
                packageName = pkg,
                myUidProvider = { myUid },
                myPidProvider = { 10 },
                runningProcessesProvider = {
                    snapshotThreads += Thread.currentThread().name
                    liveProcesses.toList()
                },
                readProcStatusFn = { null },
                pssKbFallbackFn = { null },
                closeSandboxTasksFn = {
                    closeTasksThreads += Thread.currentThread().name
                    1
                },
                killPidFn = { pid ->
                    killThreads += Thread.currentThread().name
                    liveProcesses.removeAll { it.pid == pid }
                },
                clockMs = { fakeClockMs },
                delayFn = { ms -> fakeClockMs += ms },
            )

            val reaper = SandboxIdleReaper(
                processController = controller,
                activityRepository = activityRepository,
                prefsRepository = prefsRepository,
                clock = { nowMs },
                ioDispatcher = ioDispatcher,
            )

            val report = withContext(callerDispatcher) {
                reaper.reap(SandboxReapTrigger.PeriodicOrResume)
            }

            assertEquals(listOf(Sandbox.RED), report.reapedSandboxes)
            assertTrue(snapshotThreads.isNotEmpty())
            assertTrue(
                "Expected all snapshot calls on reaper-io-thread, got $snapshotThreads",
                snapshotThreads.all { it.startsWith("reaper-io-thread") },
            )
            assertTrue(
                "Expected closeTasks on reaper-io-thread, got $closeTasksThreads",
                closeTasksThreads.size == 1 && closeTasksThreads.all { it.startsWith("reaper-io-thread") },
            )
            assertTrue(
                "Expected kill on reaper-io-thread, got $killThreads",
                killThreads.size == 1 && killThreads.all { it.startsWith("reaper-io-thread") },
            )
        } finally {
            callerDispatcher.close()
            ioDispatcher.close()
            callerExecutor.shutdownNow()
            ioExecutor.shutdownNow()
        }
    }

    @Test
    fun reap_prefersV2ActivityRepositoryAndRunsMigrationOnIoDispatcher() = runBlocking {
        val liteBox = openInMemoryLiteBoxDb()
        val liteBoxDriver = liteBox.driver
        val liteBoxDb = liteBox.db
        val ioExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "v2-reaper-io") }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        try {
            val activityRepo = ai.id.vasperalabs.litebox.core.database.SandboxActivityRepository(liteBoxDb, ioDispatcher = ioDispatcher)
            val nowMs = 1_700_000_000_000L
            prefsRepository.setSandboxMaxConcurrentProcesses(1)
            prefsRepository.setSandboxIdleTimeoutMinutes(30)
            activityRepo.recordActive(Sandbox.RED, nowMs - 45 * 60_000L)

            val pkg = "ai.id.vasperalabs.litebox"
            val myUid = 10_000
            val liveProcesses = mutableListOf(
                SandboxProcessController.RunningProcessRecord(
                    pid = 21,
                    uid = myUid,
                    processName = "$pkg:sandbox.red",
                    importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED,
                ),
            )
            var fakeClockMs = 0L
            val controller = SandboxProcessController(
                packageName = pkg,
                myUidProvider = { myUid },
                myPidProvider = { 10 },
                runningProcessesProvider = { liveProcesses.toList() },
                readProcStatusFn = { null },
                pssKbFallbackFn = { null },
                closeSandboxTasksFn = { 1 },
                killPidFn = { pid -> liveProcesses.removeAll { it.pid == pid } },
                clockMs = { fakeClockMs },
                delayFn = { ms -> fakeClockMs += ms },
            )

            val migrationThreads = CopyOnWriteArrayList<String>()
            val reaper = SandboxIdleReaper(
                processController = controller,
                prefsRepository = prefsRepository,
                clock = { nowMs },
                ioDispatcher = ioDispatcher,
                activityRepository = activityRepo,
                ensureMigratedFn = { migrationThreads += Thread.currentThread().name },
            )

            val report = reaper.reap(SandboxReapTrigger.PeriodicOrResume)
            assertEquals(listOf(Sandbox.RED), report.reapedSandboxes)
            assertTrue(migrationThreads.size == 1 && migrationThreads.all { it.startsWith("v2-reaper-io") })
            assertTrue(activityRepo.getAllLastActiveMs().isEmpty())
        } finally {
            ioDispatcher.close()
            ioExecutor.shutdownNow()
            liteBoxDriver.close()
        }
    }

    @Test
    fun reapWipesOnDiskStateAndSslOverridesWhenTerminatingEphemeralColoredSandbox() = runBlocking {
        val liteBox = openInMemoryLiteBoxDb()
        val liteBoxDriver = liteBox.driver
        val liteBoxDb = liteBox.db
        val ioExecutor = Executors.newSingleThreadExecutor { r -> Thread(r, "ephemeral-reaper-io") }
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()

        try {
            val policyRepo = SandboxPolicyRepository(liteBoxDb, ioDispatcher = ioDispatcher)
            policyRepo.upsertPolicy(
                SandboxPolicy(
                    sandboxId = SandboxId.BuiltIn(Sandbox.RED),
                    ephemeral = true,
                ),
            )
            policyRepo.upsertPolicy(
                SandboxPolicy(
                    sandboxId = SandboxId.BuiltIn(Sandbox.BLUE),
                    ephemeral = false,
                ),
            )
            policyRepo.upsertPolicy(
                SandboxPolicy(
                    sandboxId = SandboxId.BuiltIn(Sandbox.GREEN),
                    ephemeral = true,
                ),
            )

            val pkg = "ai.id.vasperalabs.litebox"
            val myUid = 10_000
            val nowMs = 1_700_000_000_000L
            prefsRepository.setSandboxMaxConcurrentProcesses(1)
            prefsRepository.setSandboxIdleTimeoutMinutes(30)
            activityRepository.recordActive(Sandbox.RED, nowMs - 50 * 60_000L)
            activityRepository.recordActive(Sandbox.BLUE, nowMs - 45 * 60_000L)
            activityRepository.recordActive(Sandbox.GREEN, nowMs - 40 * 60_000L)

            val liveProcesses = mutableListOf(
                SandboxProcessController.RunningProcessRecord(
                    pid = 21,
                    uid = myUid,
                    processName = "$pkg:sandbox.red",
                    importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED,
                ),
                SandboxProcessController.RunningProcessRecord(
                    pid = 22,
                    uid = myUid,
                    processName = "$pkg:sandbox.blue",
                    importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED,
                ),
                SandboxProcessController.RunningProcessRecord(
                    pid = 23,
                    uid = myUid,
                    processName = "$pkg:sandbox.green",
                    importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED,
                ),
            )
            var fakeClockMs = 0L
            val controller = SandboxProcessController(
                packageName = pkg,
                myUidProvider = { myUid },
                myPidProvider = { 10 },
                runningProcessesProvider = { liveProcesses.toList() },
                readProcStatusFn = { null },
                pssKbFallbackFn = { null },
                closeSandboxTasksFn = { 1 },
                killPidFn = { pid ->
                    // RED (21) and BLUE (22) terminate; GREEN (23) stays alive -> TimedOut.
                    if (pid == 21 || pid == 22) {
                        liveProcesses.removeAll { it.pid == pid }
                    }
                },
                clockMs = { fakeClockMs },
                delayFn = { ms -> fakeClockMs += ms },
            )

            val wipedSandboxes = CopyOnWriteArrayList<Sandbox>()
            val wipeThreads = CopyOnWriteArrayList<String>()
            val reaper = SandboxIdleReaper(
                processController = controller,
                activityRepository = activityRepository,
                prefsRepository = prefsRepository,
                clock = { nowMs },
                ioDispatcher = ioDispatcher,
                sandboxPolicyRepository = policyRepo,
                wipeEphemeralColoredSandboxFn = { sandbox ->
                    wipeThreads += Thread.currentThread().name
                    wipedSandboxes += sandbox
                },
            )

            val report = reaper.reap(SandboxReapTrigger.PeriodicOrResume)

            assertEquals(listOf(Sandbox.RED, Sandbox.BLUE), report.reapedSandboxes)
            assertEquals(listOf(Sandbox.GREEN), report.timedOutSandboxes)
            assertEquals(listOf(Sandbox.RED), wipedSandboxes.toList())
            assertTrue(
                "Expected wipe on ephemeral-reaper-io, got $wipeThreads",
                wipeThreads.size == 1 && wipeThreads.all { it.startsWith("ephemeral-reaper-io") },
            )
        } finally {
            ioDispatcher.close()
            ioExecutor.shutdownNow()
            liteBoxDriver.close()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun reap_skipsSandboxWithActiveDownloadDuringNonCriticalReap() = runTest {
        val pkg = "ai.id.vasperalabs.litebox"
        val myUid = 10_000
        val nowMs = 1_700_000_000_000L
        val dispatcher = UnconfinedTestDispatcher(testScheduler)

        prefsRepository.setSandboxMaxConcurrentProcesses(2)
        prefsRepository.setSandboxIdleTimeoutMinutes(30)
        activityRepository.recordActive(Sandbox.RED, nowMs - 60 * 60_000L)
        activityRepository.recordActive(Sandbox.BLUE, nowMs - 45 * 60_000L)

        val killedPids = mutableListOf<Int>()
        var fakeClockMs = 0L
        val liveProcesses = mutableListOf(
            SandboxProcessController.RunningProcessRecord(
                pid = 21,
                uid = myUid,
                processName = "$pkg:sandbox.red",
                importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED,
            ),
            SandboxProcessController.RunningProcessRecord(
                pid = 22,
                uid = myUid,
                processName = "$pkg:sandbox.blue",
                importance = ActivityManager.RunningAppProcessInfo.IMPORTANCE_CACHED,
            ),
        )

        val controller = SandboxProcessController(
            packageName = pkg,
            myUidProvider = { myUid },
            myPidProvider = { 10 },
            runningProcessesProvider = { liveProcesses.toList() },
            readProcStatusFn = { null },
            pssKbFallbackFn = { null },
            closeSandboxTasksFn = { 1 },
            killPidFn = { pid ->
                killedPids += pid
                liveProcesses.removeAll { it.pid == pid }
            },
            clockMs = { fakeClockMs },
            delayFn = { ms -> fakeClockMs += ms },
        )

        val reaper = SandboxIdleReaper(
            processController = controller,
            activityRepository = activityRepository,
            prefsRepository = prefsRepository,
            clock = { nowMs },
            ioDispatcher = dispatcher,
            hasActiveDownloadFn = { sandbox -> sandbox == Sandbox.RED },
        )

        val report = reaper.reap(SandboxReapTrigger.PeriodicOrResume)

        assertEquals(listOf(Sandbox.BLUE), report.reapedSandboxes)
        assertFalse(21 in killedPids)
        assertTrue(22 in killedPids)
    }
}
