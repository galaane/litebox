package ai.id.vasperalabs.litebox.core.webview

import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxId
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@OptIn(ExperimentalCoroutinesApi::class)
class EphemeralCleanupCoordinatorTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun awaitPendingCleanupBlocksUntilInFlightTeardownFinishes() = runTest {
        val coordinator = EphemeralCleanupCoordinator()
        val cleanupStarted = CompletableDeferred<Unit>()
        val releaseCleanup = CompletableDeferred<Unit>()
        val cleanupFinished = AtomicBoolean(false)
        val reopenProceeded = AtomicBoolean(false)

        val cleanupJob = coordinator.launchCleanup(
            routeKey = "incognito",
            isContainerStillInactive = { true },
            scope = this,
        ) {
            cleanupStarted.complete(Unit)
            releaseCleanup.await()
            cleanupFinished.set(true)
        }

        cleanupStarted.await()

        val reopenJob = launch {
            coordinator.awaitPendingCleanup("incognito")
            reopenProceeded.set(true)
        }
        advanceUntilIdle()

        assertFalse("Reopen must block while teardown is still in flight", reopenProceeded.get())
        assertFalse(cleanupFinished.get())

        releaseCleanup.complete(Unit)
        advanceUntilIdle()

        cleanupJob.join()
        reopenJob.join()
        assertTrue(cleanupFinished.get())
        assertTrue(reopenProceeded.get())
    }

    @Test
    fun cleanupAbortsDestructiveStepsWhenContainerBecomesActiveAgain() = runTest {
        val coordinator = EphemeralCleanupCoordinator()
        val containerInactive = AtomicBoolean(true)
        var destructiveWipeExecuted = false

        // Simulate container reopening before the queued cleanup block executes its destructive step.
        val prepareStarted = CompletableDeferred<Unit>()
        val releaseGate = CompletableDeferred<Unit>()
        val cleanupJob = coordinator.launchCleanup(
            routeKey = "sandbox.red",
            isContainerStillInactive = { containerInactive.get() },
            scope = this,
        ) { isStillInactive ->
            prepareStarted.complete(Unit)
            releaseGate.await()
            if (!isStillInactive()) {
                return@launchCleanup
            }
            destructiveWipeExecuted = true
        }

        prepareStarted.await()
        containerInactive.set(false)
        releaseGate.complete(Unit)
        cleanupJob.join()

        assertFalse("Destructive wipe must not run after container becomes active again", destructiveWipeExecuted)

        // Verify runEphemeralStorageCleanup also aborts disk + SSL wipe when shouldContinue() returns false.
        val root = tempFolder.newFolder("reopened-red")
        val dataDir = File(root, "data").apply { mkdirs() }
        val cacheDir = File(root, "cache").apply { mkdirs() }
        val redDownloadsDir = IncognitoDataCleaner.resolveSafeEphemeralDownloadsDir(
            cacheDir = cacheDir,
            storageKey = Sandbox.RED.suffix,
        ).apply { mkdirs() }
        val downloadedFile = File(redDownloadsDir, "keep-after-reopen.pdf").apply { writeText("keep") }
        val clearedSsl = mutableListOf<SandboxId>()
        val sslRepo = object : SslOverrideRepository {
            override suspend fun isAllowed(host: String, spkiSha256Hex: String, nowMs: Long): Boolean = false
            override suspend fun grantOverride(host: String, spkiSha256Hex: String, ttlSeconds: Long, nowMs: Long) = Unit
            override suspend fun clearForSandbox(sandboxId: SandboxId) {
                clearedSsl += sandboxId
            }
        }

        runEphemeralStorageCleanup(
            shouldRun = true,
            sandboxId = SandboxId.BuiltIn(Sandbox.RED),
            boundProfileName = null,
            dataDir = dataDir,
            cacheDir = cacheDir,
            sslOverrides = sslRepo,
            shouldContinue = { false },
        )

        assertTrue(downloadedFile.exists())
        assertEquals(emptyList<SandboxId>(), clearedSsl)
    }

    @Test
    fun launchSerializedWorkSerializesConcurrentWorkForSameRouteKeyWithoutActiveGating() = runTest {
        val coordinator = EphemeralCleanupCoordinator()
        val firstStarted = CompletableDeferred<Unit>()
        val releaseFirst = CompletableDeferred<Unit>()
        val secondStarted = AtomicBoolean(false)
        val inFlight = AtomicInteger(0)
        val maxConcurrent = AtomicInteger(0)
        val executionOrder = mutableListOf<String>()

        val firstJob = coordinator.launchSerializedWork(
            routeKey = "incognito",
            scope = this,
        ) {
            val current = inFlight.incrementAndGet()
            maxConcurrent.updateAndGet { maxOf(it, current) }
            executionOrder += "first:start"
            firstStarted.complete(Unit)
            releaseFirst.await()
            executionOrder += "first:end"
            inFlight.decrementAndGet()
        }

        firstStarted.await()

        val secondJob = coordinator.launchSerializedWork(
            routeKey = "incognito",
            scope = this,
        ) {
            secondStarted.set(true)
            val current = inFlight.incrementAndGet()
            maxConcurrent.updateAndGet { maxOf(it, current) }
            executionOrder += "second:start"
            executionOrder += "second:end"
            inFlight.decrementAndGet()
        }

        val awaitDone = AtomicBoolean(false)
        val awaitJob = launch {
            coordinator.awaitPendingCleanup("incognito")
            awaitDone.set(true)
        }
        advanceUntilIdle()

        assertFalse("Second serialized work must wait for first mutex release", secondStarted.get())
        assertFalse("awaitPendingCleanup must wait for serialized work", awaitDone.get())

        releaseFirst.complete(Unit)
        advanceUntilIdle()
        firstJob.join()
        secondJob.join()
        awaitJob.join()

        assertTrue(secondStarted.get())
        assertTrue(awaitDone.get())
        assertEquals(1, maxConcurrent.get())
        assertEquals(listOf("first:start", "first:end", "second:start", "second:end"), executionOrder)
    }

    @Test
    fun cancelPendingCleanupIfActiveCancelsTeardownCleanupWithoutCancellingSerializedWork() = runTest {
        val coordinator = EphemeralCleanupCoordinator()
        val serializedStarted = CompletableDeferred<Unit>()
        val releaseSerialized = CompletableDeferred<Unit>()
        val serializedCompleted = AtomicBoolean(false)
        val teardownExecuted = AtomicBoolean(false)

        val serializedJob = coordinator.launchSerializedWork(
            routeKey = "sandbox.red",
            scope = this,
        ) {
            serializedStarted.complete(Unit)
            releaseSerialized.await()
            serializedCompleted.set(true)
        }
        serializedStarted.await()

        val cleanupJob = coordinator.launchCleanup(
            routeKey = "sandbox.red",
            isContainerStillInactive = { true },
            scope = this,
        ) {
            teardownExecuted.set(true)
        }

        coordinator.cancelPendingCleanupIfActive("sandbox.red")
        releaseSerialized.complete(Unit)
        advanceUntilIdle()
        serializedJob.join()
        cleanupJob.join()

        assertTrue(serializedCompleted.get())
        assertFalse(serializedJob.isCancelled)
        assertTrue(cleanupJob.isCancelled)
        assertFalse(teardownExecuted.get())
    }
}
