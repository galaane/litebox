package ai.id.vasperalabs.litebox

import android.content.ComponentCallbacks2
import coil3.ImageLoader
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.model.SandboxPolicy
import ai.id.vasperalabs.litebox.core.model.SandboxReapTrigger
import ai.id.vasperalabs.litebox.routing.StartupPolicySnapshot
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicReference

@OptIn(ExperimentalCoroutinesApi::class)
class LiteBoxApplicationTest {
    private val testDispatcher = StandardTestDispatcher()

    @Test
    fun scheduleStartupWorkSafely_nonCancellationFailure_catchesExceptionAndLogsOnlyInDebug() = runTest(testDispatcher) {
        val uncaught = mutableListOf<Throwable>()
        val scope = CoroutineScope(
            SupervisorJob() + testDispatcher + CoroutineExceptionHandler { _, throwable ->
                uncaught += throwable
            },
        )
        val logged = mutableListOf<Triple<String, String, Throwable>>()

        scope.launch {
            LiteBoxApplication.scheduleStartupWorkSafely(
                schedule = { throw IllegalStateException("WorkManager init failed") },
                isDebug = true,
                logWarning = { tag, message, throwable ->
                    logged += Triple(tag, message, throwable)
                },
            )
        }
        advanceUntilIdle()

        assertTrue("Expected startup exception to be caught, got $uncaught", uncaught.isEmpty())
        assertEquals(1, logged.size)
        assertEquals("LiteBoxApplication", logged.single().first)
        assertEquals("Startup periodic scheduling failed", logged.single().second)
        assertTrue(logged.single().third is IllegalStateException)

        logged.clear()
        scope.launch {
            LiteBoxApplication.scheduleStartupWorkSafely(
                schedule = { throw IllegalStateException("release mode failure") },
                isDebug = false,
                logWarning = { tag, message, throwable ->
                    logged += Triple(tag, message, throwable)
                },
            )
        }
        advanceUntilIdle()

        assertTrue(uncaught.isEmpty())
        assertTrue("Expected no warning log when isDebug is false", logged.isEmpty())
    }

    @Test
    fun scheduleStartupWorkSafely_cancellationException_rethrowsWithoutLogging() = runTest(testDispatcher) {
        val logged = mutableListOf<Throwable>()
        var rethrown = false

        try {
            LiteBoxApplication.scheduleStartupWorkSafely(
                schedule = { throw CancellationException("scope cancelled") },
                isDebug = true,
                logWarning = { _, _, throwable -> logged += throwable },
            )
        } catch (_: CancellationException) {
            rethrown = true
        }

        assertTrue("Expected CancellationException to rethrow", rethrown)
        assertTrue(logged.isEmpty())
    }

    @Test
    fun resolveImageLoaderSafely_phoenixAndNormalProcesses_bypassesContainerOnlyInPhoenix() {
        val fallbackLoader = fakeImageLoader("fallback")
        val containerLoader = fakeImageLoader("container")
        var containerInvoked = false
        var fallbackInvoked = false

        val phoenixResult = LiteBoxApplication.resolveImageLoaderSafely(
            isPhoenix = true,
            fallbackProvider = {
                fallbackInvoked = true
                fallbackLoader
            },
            containerProvider = {
                containerInvoked = true
                containerLoader
            },
        )
        assertTrue(fallbackInvoked)
        assertFalse(containerInvoked)
        assertSame(fallbackLoader, phoenixResult)

        fallbackInvoked = false
        containerInvoked = false

        val normalResult = LiteBoxApplication.resolveImageLoaderSafely(
            isPhoenix = false,
            fallbackProvider = {
                fallbackInvoked = true
                fallbackLoader
            },
            containerProvider = {
                containerInvoked = true
                containerLoader
            },
        )
        assertFalse(fallbackInvoked)
        assertTrue(containerInvoked)
        assertSame(containerLoader, normalResult)
    }

    @Suppress("DEPRECATION")
    @Test
    fun classifyTrimMemoryTrigger_ignoresUiHiddenAndMapsNonCriticalVsCriticalPressure() {
        assertNull(LiteBoxApplication.classifyTrimMemoryTrigger(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN))
        assertNull(LiteBoxApplication.classifyTrimMemoryTrigger(ComponentCallbacks2.TRIM_MEMORY_RUNNING_MODERATE))
        assertNull(LiteBoxApplication.classifyTrimMemoryTrigger(0))
        assertNull(LiteBoxApplication.classifyTrimMemoryTrigger(25))

        assertEquals(
            SandboxReapTrigger.MemoryPressure(critical = false),
            LiteBoxApplication.classifyTrimMemoryTrigger(ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW),
        )
        assertEquals(
            SandboxReapTrigger.MemoryPressure(critical = false),
            LiteBoxApplication.classifyTrimMemoryTrigger(ComponentCallbacks2.TRIM_MEMORY_BACKGROUND),
        )
        assertEquals(
            SandboxReapTrigger.MemoryPressure(critical = false),
            LiteBoxApplication.classifyTrimMemoryTrigger(ComponentCallbacks2.TRIM_MEMORY_MODERATE),
        )

        assertEquals(
            SandboxReapTrigger.MemoryPressure(critical = true),
            LiteBoxApplication.classifyTrimMemoryTrigger(ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL),
        )
        assertEquals(
            SandboxReapTrigger.MemoryPressure(critical = true),
            LiteBoxApplication.classifyTrimMemoryTrigger(ComponentCallbacks2.TRIM_MEMORY_COMPLETE),
        )
    }

    @Test
    fun shouldSweepEphemeralColoredSandboxOnStartup_onlyTargetsEphemeralColoredSandboxes() {
        assertFalse(
            LiteBoxApplication.shouldSweepEphemeralColoredSandboxOnStartup(
                sandbox = Sandbox.DEFAULT,
                isEphemeralFn = { true },
            ),
        )
        assertFalse(
            LiteBoxApplication.shouldSweepEphemeralColoredSandboxOnStartup(
                sandbox = Sandbox.INCOGNITO,
                isEphemeralFn = { true },
            ),
        )
        assertFalse(
            LiteBoxApplication.shouldSweepEphemeralColoredSandboxOnStartup(
                sandbox = Sandbox.RED,
                isEphemeralFn = { false },
            ),
        )
        assertTrue(
            LiteBoxApplication.shouldSweepEphemeralColoredSandboxOnStartup(
                sandbox = Sandbox.RED,
                isEphemeralFn = { true },
            ),
        )
        assertFalse(
            LiteBoxApplication.shouldSweepEphemeralColoredSandboxOnStartup(
                sandbox = Sandbox.BLUE,
                isEphemeralFn = { throw IllegalStateException("DB not ready") },
            ),
        )
    }

    @Test
    fun sweepStaleEphemeralCustomProfiles_deletesOnlyZeroTaskZeroHostEphemeralProfilesOnMain() = runTest(testDispatcher) {
        val workId = SandboxId.CustomProfile("profile.work")
        val tempId = SandboxId.CustomProfile("profile.temp")
        val activeTaskId = SandboxId.CustomProfile("profile.active_task")
        val activeHostId = SandboxId.CustomProfile("profile.active_host")

        val policies = listOf(
            SandboxPolicy(sandboxId = SandboxId.BuiltIn(Sandbox.RED), ephemeral = true),
            SandboxPolicy(sandboxId = workId, ephemeral = false),
            SandboxPolicy(sandboxId = tempId, ephemeral = true),
            SandboxPolicy(sandboxId = activeTaskId, ephemeral = true),
            SandboxPolicy(sandboxId = activeHostId, ephemeral = true),
        )

        val selected = LiteBoxApplication.selectStaleEphemeralCustomProfileIds(
            policies = policies,
            activeTaskCountFn = { id -> if (id == activeTaskId.profileId) 1 else 0 },
            activeHostCountFn = { id -> if (id == activeHostId.profileId) 1 else 0 },
        )
        assertEquals(listOf("profile.temp"), selected)

        val events = mutableListOf<String>()
        LiteBoxApplication.sweepStaleEphemeralCustomProfiles(
            isMultiProfileSupported = { true },
            loadPolicies = { policies },
            activeTaskCountFn = { id -> if (id == activeTaskId.profileId) 1 else 0 },
            activeHostCountFn = { id -> if (id == activeHostId.profileId) 1 else 0 },
            deleteProfileOnMain = { id ->
                events += "deleteProfile:$id"
                true
            },
            clearDownloads = { id -> events += "clearDownloads:$id" },
            clearSslOverrides = { id -> events += "clearSsl:${id.profileId}" },
            ioDispatcher = testDispatcher,
            mainDispatcher = testDispatcher,
        )

        assertEquals(
            listOf(
                "deleteProfile:profile.temp",
                "clearDownloads:profile.temp",
                "clearSsl:profile.temp",
            ),
            events,
        )

        // When MULTI_PROFILE is unsupported, ProfileStore.deleteProfile is skipped while residue cleanup still runs.
        events.clear()
        LiteBoxApplication.sweepStaleEphemeralCustomProfiles(
            isMultiProfileSupported = { false },
            loadPolicies = { policies },
            activeTaskCountFn = { 0 },
            activeHostCountFn = { 0 },
            deleteProfileOnMain = { id ->
                events += "deleteProfile:$id"
                true
            },
            clearDownloads = { id -> events += "clearDownloads:$id" },
            clearSslOverrides = { id -> events += "clearSsl:${id.profileId}" },
            ioDispatcher = testDispatcher,
            mainDispatcher = testDispatcher,
        )

        assertFalse(events.any { it.startsWith("deleteProfile:") })
        assertTrue("clearDownloads:profile.temp" in events)
        assertTrue("clearSsl:profile.temp" in events)
    }

    @Test
    fun sweepStaleEphemeralDefaultSandbox_clearsOnlyWhenEphemeralAndZeroTasksAndZeroHosts() = runTest(testDispatcher) {
        val events = mutableListOf<String>()

        // Persistent DEFAULT -> no-op
        LiteBoxApplication.sweepStaleEphemeralDefaultSandbox(
            isDefaultEphemeral = { false },
            activeTaskCountFn = { 0 },
            activeHostCountFn = { 0 },
            clearDefaultWebKitStateOnMain = { events += "clearWebKit" },
            clearDownloads = { events += "clearDownloads" },
            clearSslOverrides = { events += "clearSsl" },
            ioDispatcher = testDispatcher,
            mainDispatcher = testDispatcher,
        )
        assertTrue(events.isEmpty())

        // Active DEFAULT task -> no-op
        LiteBoxApplication.sweepStaleEphemeralDefaultSandbox(
            isDefaultEphemeral = { true },
            activeTaskCountFn = { 1 },
            activeHostCountFn = { 0 },
            clearDefaultWebKitStateOnMain = { events += "clearWebKit" },
            clearDownloads = { events += "clearDownloads" },
            clearSslOverrides = { events += "clearSsl" },
            ioDispatcher = testDispatcher,
            mainDispatcher = testDispatcher,
        )
        assertTrue(events.isEmpty())

        // Active DEFAULT host -> no-op
        LiteBoxApplication.sweepStaleEphemeralDefaultSandbox(
            isDefaultEphemeral = { true },
            activeTaskCountFn = { 0 },
            activeHostCountFn = { 1 },
            clearDefaultWebKitStateOnMain = { events += "clearWebKit" },
            clearDownloads = { events += "clearDownloads" },
            clearSslOverrides = { events += "clearSsl" },
            ioDispatcher = testDispatcher,
            mainDispatcher = testDispatcher,
        )
        assertTrue(events.isEmpty())

        // Ephemeral DEFAULT with zero tasks & zero hosts -> clears WebKit on Main then downloads + SSL on IO
        LiteBoxApplication.sweepStaleEphemeralDefaultSandbox(
            isDefaultEphemeral = { true },
            activeTaskCountFn = { 0 },
            activeHostCountFn = { 0 },
            clearDefaultWebKitStateOnMain = { events += "clearWebKit" },
            clearDownloads = { events += "clearDownloads" },
            clearSslOverrides = { events += "clearSsl" },
            ioDispatcher = testDispatcher,
            mainDispatcher = testDispatcher,
        )
        assertEquals(listOf("clearWebKit", "clearDownloads", "clearSsl"), events)
    }

    @Test
    fun launchStartupEphemeralSslCleanup_registersJobSynchronouslyAndMigratesBeforeClearing() = runTest(testDispatcher) {
        val registeredJob = AtomicReference<Job?>(null)
        val clearGate = CompletableDeferred<Unit>()
        val events = mutableListOf<String>()

        val scope = CoroutineScope(SupervisorJob() + testDispatcher)
        val returnedJob = LiteBoxApplication.launchStartupEphemeralSslCleanup(
            sandbox = Sandbox.RED,
            scope = scope,
            registerJob = { job -> registeredJob.set(job) },
            migrateIfNeeded = { events += "migrate" },
            clearSslOverrides = { sandboxId ->
                events += "clear:begin:${(sandboxId as SandboxId.BuiltIn).sandbox.suffix}"
                clearGate.await()
                events += "clear:end:${sandboxId.sandbox.suffix}"
            },
            ioDispatcher = testDispatcher,
            isDebug = true,
            logWarning = { _, _, _ -> },
        )

        // Registered synchronously before IO runs.
        assertSame(returnedJob, registeredJob.get())
        assertNotNull(registeredJob.get())
        assertTrue(events.isEmpty())

        var waiterFinished = false
        val waiter = launch {
            registeredJob.get()?.join()
            waiterFinished = true
        }
        testScheduler.runCurrent()

        assertEquals(listOf("migrate", "clear:begin:sandbox.red"), events)
        assertFalse("Barrier must wait until clearSslOverrides completes", waiterFinished)

        clearGate.complete(Unit)
        advanceUntilIdle()
        waiter.join()

        assertTrue(waiterFinished)
        assertEquals(
            listOf("migrate", "clear:begin:sandbox.red", "clear:end:sandbox.red"),
            events,
        )
    }

    @Test
    fun launchStartupEphemeralSslCleanup_migrationFailureDoesNotSkipSslClear() = runTest(testDispatcher) {
        val registeredJob = AtomicReference<Job?>(null)
        val cleared = mutableListOf<SandboxId>()
        val logged = mutableListOf<String>()

        val scope = CoroutineScope(SupervisorJob() + testDispatcher)
        val job = LiteBoxApplication.launchStartupEphemeralSslCleanup(
            sandbox = Sandbox.BLUE,
            scope = scope,
            registerJob = { registeredJob.set(it) },
            migrateIfNeeded = { throw IllegalStateException("migration error") },
            clearSslOverrides = { sandboxId -> cleared += sandboxId },
            ioDispatcher = testDispatcher,
            isDebug = true,
            logWarning = { _, msg, _ -> logged += msg },
        )
        advanceUntilIdle()
        job.join()

        assertEquals(listOf(SandboxId.BuiltIn(Sandbox.BLUE)), cleared)
        assertEquals(listOf("Storage v2 migration failed"), logged)
    }

    @Test
    fun resolveColoredSandboxStartupAction_shortCircuitsSafelyAcrossSnapshotDiskAndMissingDb() {
        val redId = SandboxId.BuiltIn(Sandbox.RED)
        var dbChecks = 0

        // Missing DB -> skip completely without touching DB or SSL.
        assertEquals(
            LiteBoxApplication.ColoredSandboxStartupAction.SKIP_ALL,
            LiteBoxApplication.resolveColoredSandboxStartupAction(
                sandbox = Sandbox.RED,
                hasLiteBoxDb = false,
                snapshot = null,
                hasStaleDiskStorage = { true },
                isEphemeralDbSync = {
                    dbChecks++
                    true
                },
            ),
        )
        assertEquals(0, dbChecks)

        // Snapshot present with ephemeral=false -> skip completely without touching DB.
        assertEquals(
            LiteBoxApplication.ColoredSandboxStartupAction.SKIP_ALL,
            LiteBoxApplication.resolveColoredSandboxStartupAction(
                sandbox = Sandbox.RED,
                hasLiteBoxDb = true,
                snapshot = StartupPolicySnapshot(
                    policies = mapOf(redId.storageKey to SandboxPolicy(sandboxId = redId, ephemeral = false)),
                ),
                hasStaleDiskStorage = { true },
                isEphemeralDbSync = {
                    dbChecks++
                    true
                },
            ),
        )
        assertEquals(0, dbChecks)

        // Snapshot present with ephemeral=true -> synchronous sweep + async SSL clear without Main DB read.
        assertEquals(
            LiteBoxApplication.ColoredSandboxStartupAction.SWEEP_SYNC_AND_CLEAR_SSL,
            LiteBoxApplication.resolveColoredSandboxStartupAction(
                sandbox = Sandbox.RED,
                hasLiteBoxDb = true,
                snapshot = StartupPolicySnapshot(
                    policies = mapOf(redId.storageKey to SandboxPolicy(sandboxId = redId, ephemeral = true)),
                ),
                hasStaleDiskStorage = { false },
                isEphemeralDbSync = {
                    dbChecks++
                    false
                },
            ),
        )
        assertEquals(0, dbChecks)

        // Snapshot absent AND no stale disk storage -> defer DB check off-Main while preserving SSL barrier.
        assertEquals(
            LiteBoxApplication.ColoredSandboxStartupAction.CHECK_SSL_ONLY_ASYNC,
            LiteBoxApplication.resolveColoredSandboxStartupAction(
                sandbox = Sandbox.RED,
                hasLiteBoxDb = true,
                snapshot = null,
                hasStaleDiskStorage = { false },
                isEphemeralDbSync = {
                    dbChecks++
                    true
                },
            ),
        )
        assertEquals(0, dbChecks)

        // Snapshot absent WITH stale disk storage -> fall back to sync DB read.
        assertEquals(
            LiteBoxApplication.ColoredSandboxStartupAction.SWEEP_SYNC_AND_CLEAR_SSL,
            LiteBoxApplication.resolveColoredSandboxStartupAction(
                sandbox = Sandbox.RED,
                hasLiteBoxDb = true,
                snapshot = null,
                hasStaleDiskStorage = { true },
                isEphemeralDbSync = {
                    dbChecks++
                    true
                },
            ),
        )
        assertEquals(1, dbChecks)
    }

    @Test
    fun launchConditionalStartupEphemeralSslCleanup_clearsOnlyWhenEphemeralTrue() = runTest(testDispatcher) {
        val cleared = mutableListOf<SandboxId>()
        val registered = AtomicReference<Job?>(null)

        val scope = CoroutineScope(SupervisorJob() + testDispatcher)
        val nonEphemeralJob = LiteBoxApplication.launchConditionalStartupEphemeralSslCleanup(
            sandbox = Sandbox.GREEN,
            scope = scope,
            registerJob = { registered.set(it) },
            isEphemeralAsync = { false },
            migrateIfNeeded = { error("Should not migrate when non-ephemeral") },
            clearSslOverrides = { cleared += it },
            ioDispatcher = testDispatcher,
            isDebug = true,
            logWarning = { _, _, _ -> },
        )
        assertSame(nonEphemeralJob, registered.get())
        advanceUntilIdle()
        nonEphemeralJob.join()
        assertTrue(cleared.isEmpty())

        var migrated = false
        val ephemeralJob = LiteBoxApplication.launchConditionalStartupEphemeralSslCleanup(
            sandbox = Sandbox.GREEN,
            scope = scope,
            registerJob = { registered.set(it) },
            isEphemeralAsync = { true },
            migrateIfNeeded = { migrated = true },
            clearSslOverrides = { cleared += it },
            ioDispatcher = testDispatcher,
            isDebug = true,
            logWarning = { _, _, _ -> },
        )
        advanceUntilIdle()
        ephemeralJob.join()
        assertTrue(migrated)
        assertEquals(listOf(SandboxId.BuiltIn(Sandbox.GREEN)), cleared)
    }

    private fun fakeImageLoader(label: String): ImageLoader =
        Proxy.newProxyInstance(
            ImageLoader::class.java.classLoader,
            arrayOf(ImageLoader::class.java),
        ) { proxy, method, args ->
            when (method.name) {
                "equals" -> proxy === args?.firstOrNull()
                "hashCode" -> System.identityHashCode(proxy)
                "toString" -> label
                else -> throw UnsupportedOperationException("Unexpected call: ${method.name}")
            }
        } as ImageLoader
}
