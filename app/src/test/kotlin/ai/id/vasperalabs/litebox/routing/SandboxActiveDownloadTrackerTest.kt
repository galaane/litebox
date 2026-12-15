package ai.id.vasperalabs.litebox.routing

import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.webview.NoOpActiveDownloadLeaseRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileLock

class SandboxActiveDownloadTrackerTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun nestedLeases_keepActiveUntilBothClosedAndPreserveLockFileWithoutUnlinking() {
        val locksDir = tempFolder.newFolder("download_locks")
        val tracker = SandboxActiveDownloadTracker(locksDir)
        val expectedLockFile = File(locksDir, "${Sandbox.RED.suffix}.lock")

        assertFalse(tracker.hasActiveDownload(Sandbox.RED))

        val lease1 = tracker.acquireLease(Sandbox.RED)
        assertTrue(expectedLockFile.exists())
        assertTrue(tracker.hasActiveDownload(Sandbox.RED))

        val lease2 = tracker.acquireLease(Sandbox.RED)
        assertTrue(tracker.hasActiveDownload(Sandbox.RED))

        // Closing lease1 (and double-closing it) keeps lease2 active.
        lease1.close()
        lease1.close()
        assertTrue(tracker.hasActiveDownload(Sandbox.RED))
        assertTrue(expectedLockFile.exists())

        // Closing lease2 releases the OS lock while keeping the fixed lock file on disk.
        lease2.close()
        assertFalse(tracker.hasActiveDownload(Sandbox.RED))
        assertTrue("Lock file must never be unlinked on release", expectedLockFile.exists())
    }

    @Test
    fun sameProcessCheck_doesNotThrowOverlappingFileLockException() {
        val locksDir = tempFolder.newFolder("same_process_locks")
        val tracker = SandboxActiveDownloadTracker(locksDir)

        tracker.acquireLease(Sandbox.GREEN).use {
            repeat(5) {
                assertTrue(tracker.hasActiveDownload(Sandbox.GREEN))
            }
        }
        assertFalse(tracker.hasActiveDownload(Sandbox.GREEN))
    }

    @Test
    fun externalLock_reportsHasActiveDownloadTrueForBothOverlappingAndCrossProcessNullTryLock() {
        val locksDir = tempFolder.newFolder("cross_process_locks")
        val tracker = SandboxActiveDownloadTracker(locksDir)

        // 1. Same-JVM external FileChannel lock triggers OverlappingFileLockException -> treated as locked (true).
        val blueLockFile = File(locksDir, "${Sandbox.BLUE.suffix}.lock")
        RandomAccessFile(blueLockFile, "rw").use { raf ->
            val externalLock: FileLock = requireNotNull(raf.channel.tryLock())
            try {
                assertTrue(tracker.hasActiveDownload(Sandbox.BLUE))
            } finally {
                externalLock.release()
            }
        }
        assertFalse(tracker.hasActiveDownload(Sandbox.BLUE))

        // 2. Cross-process POSIX lock simulation: tryLock() returns null -> hasActiveDownload == true.
        val greenLockFile = File(locksDir, "${Sandbox.GREEN.suffix}.lock").apply { writeBytes(ByteArray(0)) }
        assertTrue(greenLockFile.exists())
        val simulatedCrossProcessTracker = SandboxActiveDownloadTracker(
            locksDir = locksDir,
            tryLockOp = { null },
        )
        assertTrue(simulatedCrossProcessTracker.hasActiveDownload(Sandbox.GREEN))
    }

    @Test
    fun registryFor_tracksColoredSandboxesAndNoOpsDefaultAndIncognito() {
        val locksDir = tempFolder.newFolder("registry_locks")
        val tracker = SandboxActiveDownloadTracker(locksDir)

        assertSame(NoOpActiveDownloadLeaseRegistry, tracker.registryFor(Sandbox.DEFAULT))
        assertSame(NoOpActiveDownloadLeaseRegistry, tracker.registryFor(Sandbox.INCOGNITO))

        val redRegistry = tracker.registryFor(Sandbox.RED)
        redRegistry.acquireLease().use {
            assertTrue(tracker.hasActiveDownload(Sandbox.RED))
        }
        assertFalse(tracker.hasActiveDownload(Sandbox.RED))
    }
}
