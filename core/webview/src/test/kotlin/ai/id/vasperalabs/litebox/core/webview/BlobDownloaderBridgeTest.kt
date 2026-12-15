package ai.id.vasperalabs.litebox.core.webview

import ai.id.vasperalabs.litebox.core.webview.bridge.BlobDownloaderBridge
import ai.id.vasperalabs.litebox.core.webview.bridge.BlobMediaStoreWriter
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.litebox_core.sanitizeFilename
import java.io.IOException
import java.util.Base64

@OptIn(ExperimentalCoroutinesApi::class)
class BlobDownloaderBridgeTest {
    @Test
    fun onReceiveBlobContents_nonBlobUrlOrInvalidData_rejectsWithoutWriting() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var writerInvocations = 0
        val writer = object : BlobMediaStoreWriter {
            override suspend fun writeToDownloads(decoded: DecodedDataUri): Result<String> {
                writerInvocations++
                return Result.success("content://media/external/downloads/1")
            }
        }
        val savedCallbacks = mutableListOf<Triple<String, String, String>>()
        val completionEvents = mutableListOf<DownloadCompletionEvent>()

        val bridge = BlobDownloaderBridge(
            scope = this,
            mediaStoreWriter = writer,
            sanitizeFilename = ::sanitizeFilename,
            clock = { 1_765_180_800_000L },
            ioDispatcher = dispatcher,
            mainDispatcher = dispatcher,
            onBlobSaved = { filename, mimeType, uri ->
                savedCallbacks += Triple(filename, mimeType, uri)
            },
            onCompleted = { completionEvents += it },
        )

        assertNull(bridge.registerAuthorizedBlobDownload("https://example.com/not-a-blob"))
        bridge.onReceiveBlobContents(
            url = "https://example.com/not-a-blob",
            contentsBase64 = "data:image/png;base64,iVBORw0KGgo=",
            token = "forged-token",
        )
        bridge.onReceiveBlobContents(
            url = null,
            contentsBase64 = "data:image/png;base64,iVBORw0KGgo=",
            token = "forged-token",
        )
        val invalidPayloadUrl = "blob:https://example.com/invalid-payload"
        val invalidPayloadToken = bridge.registerAuthorizedBlobDownload(invalidPayloadUrl)!!
        bridge.onReceiveBlobContents(
            url = invalidPayloadUrl,
            contentsBase64 = "not-a-data-uri",
            token = invalidPayloadToken,
        )
        val missingPayloadUrl = "blob:https://example.com/missing-payload"
        val missingPayloadToken = bridge.registerAuthorizedBlobDownload(missingPayloadUrl)!!
        bridge.onReceiveBlobContents(
            url = missingPayloadUrl,
            contentsBase64 = null,
            token = missingPayloadToken,
        )
        advanceUntilIdle()

        assertEquals(0, writerInvocations)
        assertTrue(savedCallbacks.isEmpty())
        assertEquals(2, completionEvents.size)
        completionEvents.forEach { event ->
            assertEquals(DownloadScheme.BLOB, event.scheme)
            assertFalse(event.success)
            assertNull(event.contentUriString)
            assertTrue(!event.errorMessage.isNullOrBlank())
        }

        val failingWriter = object : BlobMediaStoreWriter {
            override suspend fun writeToDownloads(decoded: DecodedDataUri): Result<String> =
                Result.failure(IOException("MediaStore insert failed"))
        }
        val failingEvents = mutableListOf<DownloadCompletionEvent>()
        val failingBridge = BlobDownloaderBridge(
            scope = this,
            mediaStoreWriter = failingWriter,
            sanitizeFilename = ::sanitizeFilename,
            clock = { 1_765_180_800_000L },
            ioDispatcher = dispatcher,
            mainDispatcher = dispatcher,
            onBlobSaved = { _, _, _ -> error("onBlobSaved must not run when MediaStore write fails") },
            onCompleted = { failingEvents += it },
        )

        val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val dataUri = "data:image/png;base64,${Base64.getEncoder().encodeToString(pngBytes)}"
        val diskFullUrl = "blob:https://example.com/disk-full"
        val diskFullToken = failingBridge.registerAuthorizedBlobDownload(diskFullUrl)!!
        failingBridge.onReceiveBlobContents(diskFullUrl, dataUri, diskFullToken)
        advanceUntilIdle()

        assertEquals(1, failingEvents.size)
        assertFalse(failingEvents.single().success)
        assertNull(failingEvents.single().contentUriString)
        assertTrue(failingEvents.single().filename.endsWith(".png"))
    }

    @Test
    fun onReceiveBlobContents_validBlobAndBase64Png_writesViaWriterAndEmitsSuccess() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val dataUri = "data:image/png;base64,${Base64.getEncoder().encodeToString(pngBytes)}"
        val writtenPayloads = mutableListOf<DecodedDataUri>()
        val writer = object : BlobMediaStoreWriter {
            override suspend fun writeToDownloads(decoded: DecodedDataUri): Result<String> {
                writtenPayloads += decoded
                return Result.success("content://media/external/downloads/42")
            }
        }
        val savedCallbacks = mutableListOf<Triple<String, String, String>>()
        val completionEvents = mutableListOf<DownloadCompletionEvent>()

        val bridge = BlobDownloaderBridge(
            scope = this,
            mediaStoreWriter = writer,
            sanitizeFilename = ::sanitizeFilename,
            clock = { 1_765_180_800_000L },
            ioDispatcher = dispatcher,
            mainDispatcher = dispatcher,
            onBlobSaved = { filename, mimeType, uri ->
                savedCallbacks += Triple(filename, mimeType, uri)
            },
            onCompleted = { completionEvents += it },
        )

        val blobUrl = "blob:https://example.com/550e8400-e29b-41d4-a716-446655440000"
        val token = bridge.registerAuthorizedBlobDownload(blobUrl)!!
        bridge.onReceiveBlobContents(
            url = blobUrl,
            contentsBase64 = dataUri,
            token = token,
        )
        advanceUntilIdle()

        assertEquals(1, writtenPayloads.size)
        val written = writtenPayloads.single()
        assertArrayEquals(pngBytes, written.bytes)
        assertEquals("image/png", written.mimeType)
        assertTrue(written.suggestedFilename.startsWith("LiteBox-"))
        assertTrue(written.suggestedFilename.endsWith(".png"))

        assertEquals(1, savedCallbacks.size)
        assertEquals(
            Triple(written.suggestedFilename, "image/png", "content://media/external/downloads/42"),
            savedCallbacks.single(),
        )

        assertEquals(1, completionEvents.size)
        val completed = completionEvents.single()
        assertEquals(DownloadScheme.BLOB, completed.scheme)
        assertEquals(written.suggestedFilename, completed.filename)
        assertEquals("image/png", completed.mimeType)
        assertEquals("content://media/external/downloads/42", completed.contentUriString)
        assertNull(completed.downloadManagerId)
        assertTrue(completed.success)
        assertNull(completed.errorMessage)
        assertFalse(completed.isEphemeralIncognito)
    }

    @Test
    fun onReceiveBlobContents_ephemeralIncognito_propagatesFlagOnCompletionEvent() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val dataUri = "data:image/png;base64,${Base64.getEncoder().encodeToString(pngBytes)}"
        val writer = object : BlobMediaStoreWriter {
            override suspend fun writeToDownloads(decoded: DecodedDataUri): Result<String> =
                Result.success("content://ai.id.vasperalabs.litebox.provider/incognito/blob.png")
        }
        val completionEvents = mutableListOf<DownloadCompletionEvent>()
        val bridge = BlobDownloaderBridge(
            scope = this,
            mediaStoreWriter = writer,
            sanitizeFilename = ::sanitizeFilename,
            clock = { 1_765_180_800_000L },
            ioDispatcher = dispatcher,
            mainDispatcher = dispatcher,
            onCompleted = { completionEvents += it },
            isEphemeralIncognito = true,
        )

        val ephemeralBlobUrl = "blob:https://example.com/550e8400-e29b-41d4-a716-446655440000"
        val ephemeralToken = bridge.registerAuthorizedBlobDownload(ephemeralBlobUrl)!!
        bridge.onReceiveBlobContents(
            url = ephemeralBlobUrl,
            contentsBase64 = dataUri,
            token = ephemeralToken,
        )
        advanceUntilIdle()

        assertEquals(1, completionEvents.size)
        val completed = completionEvents.single()
        assertEquals(DownloadScheme.BLOB, completed.scheme)
        assertTrue(completed.success)
        assertTrue(completed.isEphemeralIncognito)
        assertEquals("content://ai.id.vasperalabs.litebox.provider/incognito/blob.png", completed.contentUriString)
    }

    @Test
    fun onReceiveBlobContents_ephemeralContainerWithCustomSubDir_propagatesEphemeralFlagAndSubDir() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val dataUri = "data:image/png;base64,${Base64.getEncoder().encodeToString(pngBytes)}"
        val expectedSegments = IncognitoDataCleaner.ephemeralDownloadsSubDirSegments("profile.work")
        val writer = object : BlobMediaStoreWriter {
            override suspend fun writeToDownloads(decoded: DecodedDataUri): Result<String> =
                Result.success("content://ai.id.vasperalabs.litebox.provider/ephemeral_downloads/profile_work/blob.png")
        }
        val completionEvents = mutableListOf<DownloadCompletionEvent>()
        val bridge = BlobDownloaderBridge(
            scope = this,
            mediaStoreWriter = writer,
            sanitizeFilename = ::sanitizeFilename,
            clock = { 1_765_180_800_000L },
            ioDispatcher = dispatcher,
            mainDispatcher = dispatcher,
            onCompleted = { completionEvents += it },
            isEphemeralIncognito = false,
            isEphemeralContainer = true,
            ephemeralSubDirSegments = expectedSegments,
        )

        assertEquals(listOf("ephemeral_downloads", "profile_work"), bridge.ephemeralSubDirSegments)
        val customDirBlobUrl = "blob:https://example.com/550e8400-e29b-41d4-a716-446655440000"
        val customDirToken = bridge.registerAuthorizedBlobDownload(customDirBlobUrl)!!
        bridge.onReceiveBlobContents(
            url = customDirBlobUrl,
            contentsBase64 = dataUri,
            token = customDirToken,
        )
        advanceUntilIdle()

        val completed = completionEvents.single()
        assertTrue(completed.success)
        assertTrue(completed.isEphemeralIncognito)
        assertTrue(completed.isEphemeralContainer)
        assertEquals(
            "content://ai.id.vasperalabs.litebox.provider/ephemeral_downloads/profile_work/blob.png",
            completed.contentUriString,
        )
    }

    @Test
    fun onReceiveBlobContents_unauthenticatedTwoArg_ignoresWithoutWritingOrEmitting() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val dataUri = "data:image/png;base64,${Base64.getEncoder().encodeToString(pngBytes)}"
        var writerInvocations = 0
        val writer = object : BlobMediaStoreWriter {
            override suspend fun writeToDownloads(decoded: DecodedDataUri): Result<String> {
                writerInvocations++
                return Result.success("content://media/external/downloads/1")
            }
        }
        val savedCallbacks = mutableListOf<Triple<String, String, String>>()
        val completionEvents = mutableListOf<DownloadCompletionEvent>()

        val bridge = BlobDownloaderBridge(
            scope = this,
            mediaStoreWriter = writer,
            sanitizeFilename = ::sanitizeFilename,
            clock = { 1_765_180_800_000L },
            ioDispatcher = dispatcher,
            mainDispatcher = dispatcher,
            onBlobSaved = { filename, mimeType, uri ->
                savedCallbacks += Triple(filename, mimeType, uri)
            },
            onCompleted = { completionEvents += it },
        )

        repeat(5) { i ->
            bridge.onReceiveBlobContents(
                url = "blob:https://evil.example/$i",
                contentsBase64 = dataUri,
            )
        }
        advanceUntilIdle()

        assertEquals(0, writerInvocations)
        assertTrue(savedCallbacks.isEmpty())
        assertTrue(completionEvents.isEmpty())
    }

    @Test
    fun onReceiveBlobContents_invalidWrongUrlReplayedExpiredAndEvictedTokens_rejectsWithoutWriteOrCallback() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val dataUri = "data:image/png;base64,${Base64.getEncoder().encodeToString(pngBytes)}"
        var nowMs = 1_000_000L
        var writerInvocations = 0
        val writer = object : BlobMediaStoreWriter {
            override suspend fun writeToDownloads(decoded: DecodedDataUri): Result<String> {
                writerInvocations++
                return Result.success("content://media/external/downloads/$writerInvocations")
            }
        }
        val savedCallbacks = mutableListOf<String>()
        val completionEvents = mutableListOf<DownloadCompletionEvent>()
        val bridge = BlobDownloaderBridge(
            scope = this,
            mediaStoreWriter = writer,
            sanitizeFilename = ::sanitizeFilename,
            clock = { nowMs },
            ioDispatcher = dispatcher,
            mainDispatcher = dispatcher,
            onBlobSaved = { _, _, uri -> savedCallbacks += uri },
            onCompleted = { completionEvents += it },
        )

        // 1. Invalid / blank token -> rejected
        bridge.onReceiveBlobContents("blob:https://example.com/1", dataUri, null)
        bridge.onReceiveBlobContents("blob:https://example.com/1", dataUri, "   ")
        bridge.onReceiveBlobContents("blob:https://example.com/1", dataUri, "unknown-token")

        // 2. Wrong URL for issued token -> rejected (and token consumed)
        val tokenWrongUrl = bridge.registerAuthorizedBlobDownload("blob:https://example.com/expected")!!
        bridge.onReceiveBlobContents("blob:https://evil.example/other", dataUri, tokenWrongUrl)
        bridge.onReceiveBlobContents("blob:https://example.com/expected", dataUri, tokenWrongUrl)

        // 3. Replayed token -> 1st succeeds, 2nd rejected
        val replayUrl = "blob:https://example.com/replay"
        val replayToken = bridge.registerAuthorizedBlobDownload(replayUrl)!!
        bridge.onReceiveBlobContents(replayUrl, dataUri, replayToken)
        advanceUntilIdle()
        assertEquals(1, writerInvocations)
        bridge.onReceiveBlobContents(replayUrl, dataUri, replayToken)

        // 4. Expired token (past 60_000L ms) -> rejected
        val expiredUrl = "blob:https://example.com/expired"
        val expiredToken = bridge.registerAuthorizedBlobDownload(expiredUrl)!!
        nowMs += 60_001L
        bridge.onReceiveBlobContents(expiredUrl, dataUri, expiredToken)

        // 5. >16 pending registrations -> oldest evicted, newest retained
        val url1 = "blob:https://example.com/pending-0"
        val token1 = bridge.registerAuthorizedBlobDownload(url1)!!
        var latestUrl = ""
        var latestToken = ""
        for (i in 1..16) {
            latestUrl = "blob:https://example.com/pending-$i"
            latestToken = bridge.registerAuthorizedBlobDownload(latestUrl)!!
            assertNotEquals(token1, latestToken)
        }
        bridge.onReceiveBlobContents(url1, dataUri, token1)
        bridge.onReceiveBlobContents(latestUrl, dataUri, latestToken)
        advanceUntilIdle()

        assertEquals(2, writerInvocations)
        assertEquals(2, savedCallbacks.size)
        assertEquals(2, completionEvents.size)
        assertTrue(completionEvents.all { it.success })
    }

    @Test
    fun onReceiveBlobContents_concurrencyCapDropsExcessAndReleasesPermitOnThrow() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val dataUri = "data:image/png;base64,${Base64.getEncoder().encodeToString(pngBytes)}"
        val gate = CompletableDeferred<Unit>()
        var shouldWaitOnGate = true
        var throwOnNextWrite = false
        var writerCalls = 0
        val writer = object : BlobMediaStoreWriter {
            override suspend fun writeToDownloads(decoded: DecodedDataUri): Result<String> {
                writerCalls++
                if (shouldWaitOnGate) {
                    gate.await()
                }
                if (throwOnNextWrite) {
                    throw IllegalStateException("Simulated MediaStore crash")
                }
                return Result.success("content://media/external/downloads/$writerCalls")
            }
        }
        val completionEvents = mutableListOf<DownloadCompletionEvent>()
        val bridge = BlobDownloaderBridge(
            scope = this,
            mediaStoreWriter = writer,
            sanitizeFilename = ::sanitizeFilename,
            clock = { 1_765_180_800_000L },
            ioDispatcher = dispatcher,
            mainDispatcher = dispatcher,
            onCompleted = { completionEvents += it },
        )

        // Issue 3 authorized tokens; 3rd must be dropped while 2 permits are held.
        val urls = (1..3).map { "blob:https://example.com/concurrent-$it" }
        val tokens = urls.map { bridge.registerAuthorizedBlobDownload(it)!! }
        bridge.onReceiveBlobContents(urls[0], dataUri, tokens[0])
        bridge.onReceiveBlobContents(urls[1], dataUri, tokens[1])
        bridge.onReceiveBlobContents(urls[2], dataUri, tokens[2])

        testScheduler.runCurrent()
        assertEquals(2, writerCalls)

        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(2, completionEvents.size)
        assertTrue(completionEvents.all { it.success })

        // Verify permit is cleanly released even when mediaStoreWriter throws.
        shouldWaitOnGate = false
        throwOnNextWrite = true
        val throwingUrl = "blob:https://example.com/throwing"
        val throwingToken = bridge.registerAuthorizedBlobDownload(throwingUrl)!!
        bridge.onReceiveBlobContents(throwingUrl, dataUri, throwingToken)
        advanceUntilIdle()
        assertEquals(3, completionEvents.size)
        assertFalse(completionEvents.last().success)

        // Subsequent 2 authorized calls must both run, proving zero leaked permits.
        throwOnNextWrite = false
        val recoveryUrl1 = "blob:https://example.com/recover-1"
        val recoveryUrl2 = "blob:https://example.com/recover-2"
        val recoveryToken1 = bridge.registerAuthorizedBlobDownload(recoveryUrl1)!!
        val recoveryToken2 = bridge.registerAuthorizedBlobDownload(recoveryUrl2)!!
        bridge.onReceiveBlobContents(recoveryUrl1, dataUri, recoveryToken1)
        bridge.onReceiveBlobContents(recoveryUrl2, dataUri, recoveryToken2)
        advanceUntilIdle()

        assertEquals(5, writerCalls)
        assertEquals(5, completionEvents.size)
        assertTrue(completionEvents.takeLast(2).all { it.success })
    }

    @Test
    fun onReceiveBlobContents_acquiresAndClosesActiveDownloadLeaseOnSuccessFailureAndCancellation() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val pngBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
        val dataUri = "data:image/png;base64,${Base64.getEncoder().encodeToString(pngBytes)}"
        var acquireCount = 0
        var closeCount = 0
        val registry = object : ActiveDownloadLeaseRegistry {
            override fun acquireLease(): AutoCloseable {
                acquireCount++
                return AutoCloseable { closeCount++ }
            }
        }
        val gate = CompletableDeferred<Unit>()
        var shouldWait = true
        var failWrite = false
        val writer = object : BlobMediaStoreWriter {
            override suspend fun writeToDownloads(decoded: DecodedDataUri): Result<String> {
                if (shouldWait) gate.await()
                if (failWrite) throw IOException("write failed")
                return Result.success("content://media/external/downloads/10")
            }
        }

        val bridge = BlobDownloaderBridge(
            scope = this,
            mediaStoreWriter = writer,
            sanitizeFilename = ::sanitizeFilename,
            clock = { 1_765_180_800_000L },
            ioDispatcher = dispatcher,
            mainDispatcher = dispatcher,
            activeDownloadLeases = registry,
        )

        // 1. Success path holds lease while writing and closes on completion.
        val url1 = "blob:https://example.com/lease-1"
        val token1 = bridge.registerAuthorizedBlobDownload(url1)!!
        bridge.onReceiveBlobContents(url1, dataUri, token1)
        testScheduler.runCurrent()
        assertEquals(1, acquireCount)
        assertEquals(0, closeCount)
        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(1, closeCount)

        // 2. Failure path closes lease.
        shouldWait = false
        failWrite = true
        val url2 = "blob:https://example.com/lease-2"
        val token2 = bridge.registerAuthorizedBlobDownload(url2)!!
        bridge.onReceiveBlobContents(url2, dataUri, token2)
        advanceUntilIdle()
        assertEquals(2, acquireCount)
        assertEquals(2, closeCount)

        // 3. Cancellation path closes lease.
        val cancelGate = CompletableDeferred<Unit>()
        val childScope = kotlinx.coroutines.CoroutineScope(dispatcher + kotlinx.coroutines.Job())
        val cancelBridge = BlobDownloaderBridge(
            scope = childScope,
            mediaStoreWriter = object : BlobMediaStoreWriter {
                override suspend fun writeToDownloads(decoded: DecodedDataUri): Result<String> {
                    cancelGate.await()
                    return Result.success("unused")
                }
            },
            sanitizeFilename = ::sanitizeFilename,
            clock = { 1_765_180_800_000L },
            ioDispatcher = dispatcher,
            mainDispatcher = dispatcher,
            activeDownloadLeases = registry,
        )
        val url3 = "blob:https://example.com/lease-3"
        val token3 = cancelBridge.registerAuthorizedBlobDownload(url3)!!
        cancelBridge.onReceiveBlobContents(url3, dataUri, token3)
        testScheduler.runCurrent()
        assertEquals(3, acquireCount)
        assertEquals(2, closeCount)
        childScope.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
        advanceUntilIdle()
        assertEquals(3, closeCount)
    }
}
