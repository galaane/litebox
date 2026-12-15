package ai.id.vasperalabs.litebox.core.webview

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import uniffi.litebox_core.sanitizeFilename
import java.io.File
import java.nio.file.Files

@OptIn(ExperimentalCoroutinesApi::class)
class IncognitoEphemeralFileWriterTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun writeToDownloads_sanitizesTraversalDeduplicatesAndReturnsContentUri() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val cacheDir = tempFolder.newFolder("cache")
        val writer = IncognitoEphemeralFileWriter(
            cacheDirProvider = { cacheDir },
            fileUriProvider = { file -> "content://ai.id.vasperalabs.litebox.provider/incognito/${file.name}" },
            sanitizeFilename = ::sanitizeFilename,
            ioDispatcher = dispatcher,
        )

        val evilPayload = DecodedDataUri(
            bytes = byteArrayOf(1, 2, 3, 4),
            mimeType = "application/pdf",
            suggestedFilename = "../../evil.pdf",
        )
        val evilResult = writer.writeToDownloads(evilPayload)
        assertTrue(evilResult.isSuccess)
        val expectedDir = IncognitoDataCleaner.resolveSafeIncognitoDownloadsDir(cacheDir)
        val evilFile = File(expectedDir, "evil.pdf")
        assertTrue(evilFile.exists())
        assertArrayEquals(byteArrayOf(1, 2, 3, 4), evilFile.readBytes())
        assertEquals("content://ai.id.vasperalabs.litebox.provider/incognito/evil.pdf", evilResult.getOrNull())

        val firstReport = writer.writeToDownloads(
            DecodedDataUri("first".toByteArray(), "application/pdf", "report.pdf"),
        )
        val secondReport = writer.writeToDownloads(
            DecodedDataUri("second".toByteArray(), "application/pdf", "report.pdf"),
        )
        assertTrue(firstReport.isSuccess)
        assertTrue(secondReport.isSuccess)
        assertEquals("content://ai.id.vasperalabs.litebox.provider/incognito/report.pdf", firstReport.getOrNull())
        assertEquals("content://ai.id.vasperalabs.litebox.provider/incognito/report-1.pdf", secondReport.getOrNull())
        assertTrue(File(expectedDir, "report.pdf").exists())
        assertTrue(File(expectedDir, "report-1.pdf").exists())
    }

    @Test
    fun writeToDownloads_rejectsPayloadsExceedingMaxBytesWithoutLeavingFiles() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val cacheDir = tempFolder.newFolder("cache-limit")
        val writer = IncognitoEphemeralFileWriter(
            cacheDirProvider = { cacheDir },
            fileUriProvider = { file -> "content://ai.id.vasperalabs.litebox.provider/incognito/${file.name}" },
            sanitizeFilename = ::sanitizeFilename,
            maxBytes = 4L,
            ioDispatcher = dispatcher,
        )

        val oversized = DecodedDataUri(
            bytes = byteArrayOf(1, 2, 3, 4, 5),
            mimeType = "application/octet-stream",
            suggestedFilename = "too-big.bin",
        )
        val result = writer.writeToDownloads(oversized)
        assertTrue(result.isFailure)

        val downloadsDir = IncognitoDataCleaner.resolveSafeIncognitoDownloadsDir(cacheDir)
        assertFalse(File(downloadsDir, "too-big.bin").exists())
        assertFalse(File(downloadsDir, "too-big.bin.part").exists())
    }

    @Test
    fun toContentUriString_rejectsFilesOutsideIncognitoDownloadsDir() {
        val root = tempFolder.newFolder("uri-root")
        val cacheDir = File(root, "cache").apply { mkdirs() }
        val outsideFile = File(root, "secret.txt").apply { writeText("nope") }
        val writer = IncognitoEphemeralFileWriter(
            cacheDirProvider = { cacheDir },
            fileUriProvider = { file -> "content://ai.id.vasperalabs.litebox.provider/incognito/${file.name}" },
            sanitizeFilename = ::sanitizeFilename,
        )

        var threw = false
        try {
            writer.toContentUriString(outsideFile)
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue("Expected toContentUriString to reject file outside incognito downloads dir", threw)
    }

    @Test
    fun allocateTargetFile_repeatedAndConcurrentCallsReserveDistinctFiles() = runTest {
        val cacheDir = tempFolder.newFolder("concurrent-alloc")
        val writer = IncognitoEphemeralFileWriter(
            cacheDirProvider = { cacheDir },
            fileUriProvider = { file -> "content://ai.id.vasperalabs.litebox.provider/incognito/${file.name}" },
            sanitizeFilename = ::sanitizeFilename,
        )

        val first = writer.allocateTargetFile("report.pdf")
        val second = writer.allocateTargetFile("report.pdf")
        assertEquals("report.pdf", first.name)
        assertEquals("report-1.pdf", second.name)
        assertTrue(first.exists())
        assertTrue(second.exists())

        val concurrentAllocations = (1..16).map {
            async(Dispatchers.Default) {
                writer.allocateTargetFile("concurrent.bin")
            }
        }.awaitAll()

        assertEquals(16, concurrentAllocations.map { it.name }.toSet().size)
        assertTrue(concurrentAllocations.all { it.exists() })
    }

    @Test
    fun writeToDownloads_cleansUpReservedTargetOnWriteFailure() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val cacheDir = tempFolder.newFolder("cleanup-on-failure")
        val writer = IncognitoEphemeralFileWriter(
            cacheDirProvider = { cacheDir },
            fileUriProvider = { throw IllegalStateException("FileProvider failure") },
            sanitizeFilename = ::sanitizeFilename,
            ioDispatcher = dispatcher,
        )

        val result = writer.writeToDownloads(
            DecodedDataUri("payload".toByteArray(), "text/plain", "secret.txt"),
        )
        assertTrue(result.isFailure)

        val downloadsDir = IncognitoDataCleaner.resolveSafeIncognitoDownloadsDir(cacheDir)
        assertFalse(File(downloadsDir, "secret.txt").exists())
        assertFalse(File(downloadsDir, "secret.txt.part").exists())
    }

    @Test
    fun writeToDownloads_customEphemeralSubDirSegments_usesCanonicalEphemeralDownloadsAndRejectsSymlinks() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val root = tempFolder.newFolder("custom-ephemeral-root")
        val cacheDir = File(root, "cache").apply { mkdirs() }
        val segments = IncognitoDataCleaner.ephemeralDownloadsSubDirSegments("sandbox.red")
        assertEquals(listOf("ephemeral_downloads", "sandbox_red"), segments)

        val writer = IncognitoEphemeralFileWriter(
            cacheDirProvider = { cacheDir },
            fileUriProvider = { file -> "content://ai.id.vasperalabs.litebox.provider/ephemeral_downloads/sandbox_red/${file.name}" },
            sanitizeFilename = ::sanitizeFilename,
            ioDispatcher = dispatcher,
            subDirSegments = segments,
        )

        val ok = writer.writeToDownloads(
            DecodedDataUri("hello".toByteArray(), "text/plain", "note.txt"),
        )
        assertTrue(ok.isSuccess)
        val expectedDir = IncognitoDataCleaner.resolveSafeEphemeralDownloadsDir(cacheDir, "sandbox.red")
        assertTrue(File(expectedDir, "note.txt").exists())
        assertEquals(
            "content://ai.id.vasperalabs.litebox.provider/ephemeral_downloads/sandbox_red/note.txt",
            ok.getOrNull(),
        )

        // Symlinked target inside ephemeral_downloads must be rejected by toContentUriString
        val outsideFile = File(root, "outside.txt").apply { writeText("secret") }
        val symlinkInside = File(expectedDir, "escape.txt").toPath()
        Files.createSymbolicLink(symlinkInside, outsideFile.toPath())
        var threw = false
        try {
            writer.toContentUriString(symlinkInside.toFile())
        } catch (_: IllegalArgumentException) {
            threw = true
        }
        assertTrue(threw)
    }
}
