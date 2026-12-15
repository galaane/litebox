package ai.id.vasperalabs.litebox.core.webview

import android.content.Intent
import android.net.Uri
import ai.id.vasperalabs.litebox.core.webview.bridge.BlobMediaStoreWriter
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import uniffi.litebox_core.CleanedUrlResult
import uniffi.litebox_core.sanitizeFilename
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

@OptIn(ExperimentalCoroutinesApi::class)
class WebDownloadManagerTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun confirmHttpDownloadFailsClosedWhenProxyIsBlocked() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var systemEnqueueCount = 0
        var downloaderCallCount = 0
        val completedEvents = mutableListOf<DownloadCompletionEvent>()

        val manager = WebDownloadManager(
            context = null,
            scope = this,
            webViewProvider = { null },
            dependencies = createTestDependencies(
                proxyGate = object : ProxyGateProvider {
                    override fun isProxyBlocked(): Boolean = true
                    override fun isProxyActive(): Boolean = false
                },
                ephemeralHttpDownloader = object : EphemeralHttpDownloader {
                    override suspend fun downloadToFile(
                        url: String,
                        headers: Map<String, String>,
                        targetFile: File,
                        maxBytes: Long,
                    ): Result<Unit> {
                        downloaderCallCount++
                        return Result.success(Unit)
                    }
                },
            ),
            callbacks = object : WebViewHostCallbacks {
                override fun onDownloadCompleted(event: DownloadCompletionEvent) {
                    completedEvents += event
                }
            },
            mediaStoreWriter = object : BlobMediaStoreWriter {
                override suspend fun writeToDownloads(decoded: DecodedDataUri): Result<String> =
                    Result.failure(AssertionError("MediaStore must not be called when proxy is blocked"))
            },
            sanitizeFilename = ::sanitizeFilename,
            ioDispatcher = dispatcher,
            mainDispatcher = dispatcher,
            incognito = false,
            systemDownloadEnqueuer = { _, _, _, _ -> systemEnqueueCount++ },
        )

        manager.confirmHttpDownload(
            DownloadRequest(
                url = "https://cdn.example/report.pdf",
                suggestedFilename = "report.pdf",
                mimeType = "application/pdf",
                scheme = DownloadScheme.HTTPS,
            ),
        )
        advanceUntilIdle()

        assertEquals(0, systemEnqueueCount)
        assertEquals(0, downloaderCallCount)
        assertEquals(1, completedEvents.size)
        val event = completedEvents.single()
        assertFalse(event.success)
        assertEquals("Proxy unavailable", event.errorMessage)
        assertNull(event.contentUriString)
        assertNull(event.downloadManagerId)
    }

    @Test
    fun confirmHttpDownloadRoutesThroughOkHttpAndMediaStoreWhenNonEphemeralSandboxHasActiveProxy() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val cacheDir = tempFolder.newFolder("proxied-cache")
        var systemEnqueueCount = 0
        var capturedUrl: String? = null
        var capturedHeaders: Map<String, String> = emptyMap()
        var capturedTempFile: File? = null
        var mediaStoreWrittenFile: File? = null
        var mediaStoreFilename: String? = null
        var mediaStoreMimeType: String? = null
        val savedNotifications = mutableListOf<Triple<String, String, String>>()
        val completedEvents = mutableListOf<DownloadCompletionEvent>()

        val downloader = object : EphemeralHttpDownloader {
            override suspend fun downloadToFile(
                url: String,
                headers: Map<String, String>,
                targetFile: File,
                maxBytes: Long,
            ): Result<Unit> {
                capturedUrl = url
                capturedHeaders = headers
                capturedTempFile = targetFile
                targetFile.writeText("proxied-payload-bytes")
                return Result.success(Unit)
            }
        }
        val mediaStoreWriter = object : BlobMediaStoreWriter {
            override suspend fun writeToDownloads(decoded: DecodedDataUri): Result<String> =
                Result.failure(AssertionError("writeFileToDownloads must be used for streaming temp files"))

            override suspend fun writeFileToDownloads(
                sourceFile: File,
                filename: String,
                mimeType: String,
            ): Result<String> {
                mediaStoreWrittenFile = sourceFile
                mediaStoreFilename = filename
                mediaStoreMimeType = mimeType
                assertEquals("proxied-payload-bytes", sourceFile.readText())
                return Result.success("content://media/external/downloads/99")
            }
        }

        val manager = WebDownloadManager(
            context = null,
            scope = this,
            webViewProvider = { null },
            dependencies = createTestDependencies(
                openAfterDownloading = false,
                ephemeralHttpDownloader = downloader,
                proxyGate = object : ProxyGateProvider {
                    override fun isProxyBlocked(): Boolean = false
                    override fun isProxyActive(): Boolean = true
                },
            ),
            callbacks = object : WebViewHostCallbacks {
                override fun onDownloadCompleted(event: DownloadCompletionEvent) {
                    completedEvents += event
                }
            },
            mediaStoreWriter = mediaStoreWriter,
            sanitizeFilename = ::sanitizeFilename,
            ioDispatcher = dispatcher,
            mainDispatcher = dispatcher,
            incognito = false,
            systemDownloadEnqueuer = { _, _, _, _ ->
                systemEnqueueCount++
                error("DownloadManager must not be invoked when sandbox proxy is active")
            },
            isEphemeralContainer = false,
            tempDir = cacheDir,
            blobSavedNotifier = { filename, mimeType, uriString ->
                savedNotifications += Triple(filename, mimeType, uriString)
            },
        )

        manager.confirmHttpDownload(
            DownloadRequest(
                url = "https://cdn.example/archive.zip",
                suggestedFilename = "archive.zip",
                mimeType = "application/zip",
                scheme = DownloadScheme.HTTPS,
                userAgent = "LiteBox/1.0",
                referrerCookie = "sid=abc",
            ),
        )
        advanceUntilIdle()

        assertEquals(0, systemEnqueueCount)
        assertEquals("https://cdn.example/archive.zip", capturedUrl)
        assertEquals("LiteBox/1.0", capturedHeaders["User-Agent"])
        assertEquals("sid=abc", capturedHeaders["Cookie"])

        val expectedTempParent = File(cacheDir, "proxied_downloads").canonicalFile
        assertEquals(expectedTempParent, capturedTempFile?.parentFile?.canonicalFile)
        assertEquals(capturedTempFile, mediaStoreWrittenFile)
        assertEquals("archive.zip", mediaStoreFilename)
        assertEquals("application/zip", mediaStoreMimeType)
        assertFalse("Temp file must be deleted after MediaStore publish", capturedTempFile!!.exists())

        assertEquals(
            listOf(Triple("archive.zip", "application/zip", "content://media/external/downloads/99")),
            savedNotifications,
        )
        assertEquals(1, completedEvents.size)
        val event = completedEvents.single()
        assertTrue(event.success)
        assertFalse(event.isEphemeralIncognito)
        assertNull(event.downloadManagerId)
        assertEquals("content://media/external/downloads/99", event.contentUriString)
    }

    @Test
    fun confirmHttpDownloadNonEphemeralWithActiveProxyCleansUpTempFileOnMediaStoreFailure() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val cacheDir = tempFolder.newFolder("proxied-fail-cache")
        var systemEnqueueCount = 0
        var capturedTempFile: File? = null
        val completedEvents = mutableListOf<DownloadCompletionEvent>()

        val manager = WebDownloadManager(
            context = null,
            scope = this,
            webViewProvider = { null },
            dependencies = createTestDependencies(
                ephemeralHttpDownloader = object : EphemeralHttpDownloader {
                    override suspend fun downloadToFile(
                        url: String,
                        headers: Map<String, String>,
                        targetFile: File,
                        maxBytes: Long,
                    ): Result<Unit> {
                        capturedTempFile = targetFile
                        targetFile.writeText("temp-content")
                        return Result.success(Unit)
                    }
                },
                proxyGate = object : ProxyGateProvider {
                    override fun isProxyBlocked(): Boolean = false
                    override fun isProxyActive(): Boolean = true
                },
            ),
            callbacks = object : WebViewHostCallbacks {
                override fun onDownloadCompleted(event: DownloadCompletionEvent) {
                    completedEvents += event
                }
            },
            mediaStoreWriter = object : BlobMediaStoreWriter {
                override suspend fun writeToDownloads(decoded: DecodedDataUri): Result<String> =
                    Result.failure(IOException("unused"))

                override suspend fun writeFileToDownloads(
                    sourceFile: File,
                    filename: String,
                    mimeType: String,
                ): Result<String> = Result.failure(IOException("MediaStore disk full"))
            },
            sanitizeFilename = ::sanitizeFilename,
            ioDispatcher = dispatcher,
            mainDispatcher = dispatcher,
            incognito = false,
            systemDownloadEnqueuer = { _, _, _, _ -> systemEnqueueCount++ },
            isEphemeralContainer = false,
            tempDir = cacheDir,
        )

        manager.confirmHttpDownload(
            DownloadRequest(
                url = "https://cdn.example/fail.bin",
                suggestedFilename = "fail.bin",
                mimeType = "application/octet-stream",
                scheme = DownloadScheme.HTTPS,
            ),
        )
        advanceUntilIdle()

        assertEquals(0, systemEnqueueCount)
        assertTrue(capturedTempFile != null)
        assertFalse(capturedTempFile!!.exists())
        assertEquals(1, completedEvents.size)
        val event = completedEvents.single()
        assertFalse(event.success)
        assertNull(event.contentUriString)
    }

    @Test
    fun onDownloadStart_blobUrl_authorizesAndEvaluatesTokenizedScript() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val authorizedUrls = mutableListOf<String>()
        val evaluatedScripts = mutableListOf<String>()
        var nextToken: String? = "nonce-blob-42"

        val manager = WebDownloadManager(
            context = null,
            scope = this,
            webViewProvider = { null },
            dependencies = createTestDependencies(),
            callbacks = object : WebViewHostCallbacks {},
            mediaStoreWriter = object : BlobMediaStoreWriter {
                override suspend fun writeToDownloads(decoded: DecodedDataUri): Result<String> =
                    Result.failure(AssertionError("unused"))
            },
            sanitizeFilename = ::sanitizeFilename,
            ioDispatcher = dispatcher,
            mainDispatcher = dispatcher,
            authorizeBlobDownload = { url ->
                authorizedUrls += url
                nextToken
            },
            javascriptEvaluator = { script ->
                evaluatedScripts += script
            },
        )

        manager.onDownloadStart(
            url = "blob:https://example.com/asset-1",
            userAgent = null,
            contentDisposition = null,
            mimetype = "application/octet-stream",
            contentLength = -1L,
        )

        assertEquals(listOf("blob:https://example.com/asset-1"), authorizedUrls)
        assertEquals(1, evaluatedScripts.size)
        val script = evaluatedScripts.single()
        assertTrue(script.startsWith("(function(){"))
        assertTrue(script.endsWith("})();"))
        assertTrue(script.contains("\"nonce-blob-42\""))
        assertTrue(script.contains("onReceiveBlobContents(blobUrl, reader.result, requestToken)"))

        // Null token from authorizeBlobDownload fails closed without evaluating JS.
        nextToken = null
        manager.onDownloadStart(
            url = "blob:https://example.com/asset-2",
            userAgent = null,
            contentDisposition = null,
            mimetype = null,
            contentLength = -1L,
        )
        assertEquals(1, evaluatedScripts.size)
    }

    @Test
    fun activeDownloadLeases_acquiredDuringDownloadAndClosedOnSuccessFailureAndCancellation() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val cacheDir = tempFolder.newFolder("lease-cache")
        var acquireCount = 0
        var closeCount = 0
        val registry = object : ActiveDownloadLeaseRegistry {
            override fun acquireLease(): AutoCloseable {
                acquireCount++
                return AutoCloseable { closeCount++ }
            }
        }

        // 1. Proxied HTTP download: held while in-flight, closed on success & failure.
        val gate = CompletableDeferred<Unit>()
        var failDownload = false
        val manager = WebDownloadManager(
            context = null,
            scope = this,
            webViewProvider = { null },
            dependencies = createTestDependencies(
                ephemeralHttpDownloader = object : EphemeralHttpDownloader {
                    override suspend fun downloadToFile(
                        url: String,
                        headers: Map<String, String>,
                        targetFile: File,
                        maxBytes: Long,
                    ): Result<Unit> {
                        gate.await()
                        if (failDownload) throw IOException("network drop")
                        targetFile.writeText("ok")
                        return Result.success(Unit)
                    }
                },
                proxyGate = object : ProxyGateProvider {
                    override fun isProxyBlocked(): Boolean = false
                    override fun isProxyActive(): Boolean = true
                },
                activeDownloadLeases = registry,
            ),
            callbacks = object : WebViewHostCallbacks {},
            mediaStoreWriter = object : BlobMediaStoreWriter {
                override suspend fun writeToDownloads(decoded: DecodedDataUri): Result<String> =
                    Result.success("content://media/external/downloads/data")

                override suspend fun writeFileToDownloads(
                    sourceFile: File,
                    filename: String,
                    mimeType: String,
                ): Result<String> = Result.success("content://media/external/downloads/file")
            },
            sanitizeFilename = ::sanitizeFilename,
            ioDispatcher = dispatcher,
            mainDispatcher = dispatcher,
            tempDir = cacheDir,
            blobSavedNotifier = { _, _, _ -> },
        )

        manager.confirmHttpDownload(
            DownloadRequest(
                url = "https://cdn.example/a.bin",
                suggestedFilename = "a.bin",
                mimeType = "application/octet-stream",
                scheme = DownloadScheme.HTTPS,
            ),
        )
        testScheduler.runCurrent()
        assertEquals(1, acquireCount)
        assertEquals(0, closeCount)

        gate.complete(Unit)
        advanceUntilIdle()
        assertEquals(1, acquireCount)
        assertEquals(1, closeCount)

        // 2. Failure closes lease.
        failDownload = true
        manager.confirmHttpDownload(
            DownloadRequest(
                url = "https://cdn.example/b.bin",
                suggestedFilename = "b.bin",
                mimeType = "application/octet-stream",
                scheme = DownloadScheme.HTTPS,
            ),
        )
        advanceUntilIdle()
        assertEquals(2, acquireCount)
        assertEquals(2, closeCount)

        // 3. Ephemeral HTTP download acquires and closes lease.
        val ephemeralCacheDir = tempFolder.newFolder("lease-ephemeral-cache")
        val ephemeralManager = WebDownloadManager(
            context = null,
            scope = this,
            webViewProvider = { null },
            dependencies = createTestDependencies(
                ephemeralHttpDownloader = object : EphemeralHttpDownloader {
                    override suspend fun downloadToFile(
                        url: String,
                        headers: Map<String, String>,
                        targetFile: File,
                        maxBytes: Long,
                    ): Result<Unit> {
                        targetFile.writeText("ephemeral-ok")
                        return Result.success(Unit)
                    }
                },
                activeDownloadLeases = registry,
            ),
            callbacks = object : WebViewHostCallbacks {},
            mediaStoreWriter = object : BlobMediaStoreWriter {
                override suspend fun writeToDownloads(decoded: DecodedDataUri): Result<String> =
                    Result.success("unused")
            },
            sanitizeFilename = ::sanitizeFilename,
            ioDispatcher = dispatcher,
            mainDispatcher = dispatcher,
            incognito = true,
            incognitoFileWriter = IncognitoEphemeralFileWriter(
                cacheDirProvider = { ephemeralCacheDir },
                fileUriProvider = { file -> "content://ai.id.vasperalabs.litebox.provider/ephemeral/${file.name}" },
                sanitizeFilename = ::sanitizeFilename,
            ),
            blobSavedNotifier = { _, _, _ -> },
        )
        ephemeralManager.confirmHttpDownload(
            DownloadRequest(
                url = "https://cdn.example/ephemeral.bin",
                suggestedFilename = "ephemeral.bin",
                mimeType = "application/octet-stream",
                scheme = DownloadScheme.HTTPS,
            ),
        )
        advanceUntilIdle()
        assertEquals(3, acquireCount)
        assertEquals(3, closeCount)

        // 4. Data URI download acquires and closes lease.
        manager.onDownloadStart(
            url = "data:text/plain;base64,SGVsbG8=",
            userAgent = null,
            contentDisposition = null,
            mimetype = "text/plain",
            contentLength = -1L,
        )
        advanceUntilIdle()
        assertEquals(4, acquireCount)
        assertEquals(4, closeCount)

        // 5. Cancellation while in-flight still closes lease in finally.
        val cancelGate = CompletableDeferred<Unit>()
        val childScope = kotlinx.coroutines.CoroutineScope(dispatcher + kotlinx.coroutines.Job())
        val cancelManager = WebDownloadManager(
            context = null,
            scope = childScope,
            webViewProvider = { null },
            dependencies = createTestDependencies(
                ephemeralHttpDownloader = object : EphemeralHttpDownloader {
                    override suspend fun downloadToFile(
                        url: String,
                        headers: Map<String, String>,
                        targetFile: File,
                        maxBytes: Long,
                    ): Result<Unit> {
                        cancelGate.await()
                        return Result.success(Unit)
                    }
                },
                proxyGate = object : ProxyGateProvider {
                    override fun isProxyBlocked(): Boolean = false
                    override fun isProxyActive(): Boolean = true
                },
                activeDownloadLeases = registry,
            ),
            callbacks = object : WebViewHostCallbacks {},
            mediaStoreWriter = object : BlobMediaStoreWriter {
                override suspend fun writeToDownloads(decoded: DecodedDataUri): Result<String> =
                    Result.success("unused")
            },
            sanitizeFilename = ::sanitizeFilename,
            ioDispatcher = dispatcher,
            mainDispatcher = dispatcher,
            tempDir = cacheDir,
            blobSavedNotifier = { _, _, _ -> },
        )
        cancelManager.confirmHttpDownload(
            DownloadRequest(
                url = "https://cdn.example/cancel.bin",
                suggestedFilename = "cancel.bin",
                mimeType = "application/octet-stream",
                scheme = DownloadScheme.HTTPS,
            ),
        )
        testScheduler.runCurrent()
        assertEquals(5, acquireCount)
        assertEquals(4, closeCount)

        childScope.coroutineContext[kotlinx.coroutines.Job]!!.cancel()
        advanceUntilIdle()
        assertEquals(5, acquireCount)
        assertEquals(5, closeCount)
    }

    @Test
    fun normalizeSafeDownloadFilename_dotDotAndDots_fallsBackToDefaultDownload() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val enqueuedFilenames = mutableListOf<String>()
        val requestedFilenames = mutableListOf<String>()
        var guessedFilename = ".."

        val manager = WebDownloadManager(
            context = null,
            scope = this,
            webViewProvider = { null },
            dependencies = createTestDependencies(),
            callbacks = object : WebViewHostCallbacks {
                override fun onDownloadRequested(
                    request: DownloadRequest,
                    confirmHttpDownload: (filename: String, mimeType: String) -> Unit,
                ) {
                    requestedFilenames += request.suggestedFilename
                }
            },
            mediaStoreWriter = object : BlobMediaStoreWriter {
                override suspend fun writeToDownloads(decoded: DecodedDataUri): Result<String> =
                    Result.failure(AssertionError("unused"))
            },
            sanitizeFilename = { it },
            ioDispatcher = dispatcher,
            mainDispatcher = dispatcher,
            systemDownloadEnqueuer = { _, safeFilename, _, _ ->
                enqueuedFilenames += safeFilename
            },
            filenameGuesser = { _, _, _ -> guessedFilename },
        )

        for (raw in listOf("..", ".", "...", "  ..  ", ". .", "")) {
            manager.confirmHttpDownload(
                request = DownloadRequest(
                    url = "https://cdn.example/file",
                    suggestedFilename = "safe.bin",
                    mimeType = "application/octet-stream",
                    scheme = DownloadScheme.HTTPS,
                ),
                filename = raw,
            )
            guessedFilename = raw
            manager.onDownloadStart(
                url = "https://cdn.example/file",
                userAgent = null,
                contentDisposition = null,
                mimetype = "application/octet-stream",
                contentLength = -1L,
            )
        }

        assertEquals(List(6) { "download" }, enqueuedFilenames)
        assertEquals(List(6) { "download" }, requestedFilenames)

        manager.confirmHttpDownload(
            request = DownloadRequest(
                url = "https://cdn.example/report.pdf",
                suggestedFilename = "report.pdf",
                mimeType = "application/pdf",
                scheme = DownloadScheme.HTTPS,
            ),
            filename = "..report.pdf..",
        )
        assertEquals("report.pdf", enqueuedFilenames.last())
    }

    @Test
    fun processDownloadCompleteSignal_ignoresNonTerminalStatusesAndUnregistersOnlyOnTerminal() = runTest {
        val completedFlag = AtomicBoolean(false)
        var unregisterCount = 0
        val completedEvents = mutableListOf<DownloadCompletionEvent>()
        var currentOutcome = DownloadQueryOutcome(DownloadQueryStatus.IN_PROGRESS, null)

        val successEvent = DownloadCompletionEvent(
            scheme = DownloadScheme.HTTPS,
            filename = "archive.zip",
            mimeType = "application/zip",
            contentUriString = "content://downloads/public_downloads/7",
            downloadManagerId = 7L,
            success = true,
        )

        WebDownloadManager.processDownloadCompleteSignal(
            completedFlag = completedFlag,
            queryStatus = { currentOutcome },
            onUnregister = { unregisterCount++ },
            onTerminal = { event -> completedEvents += event },
        )
        assertEquals(0, unregisterCount)
        assertTrue(completedEvents.isEmpty())
        assertFalse(completedFlag.get())

        currentOutcome = DownloadQueryOutcome(DownloadQueryStatus.SUCCESSFUL, successEvent)
        WebDownloadManager.processDownloadCompleteSignal(
            completedFlag = completedFlag,
            queryStatus = { currentOutcome },
            onUnregister = { unregisterCount++ },
            onTerminal = { event -> completedEvents += event },
        )
        assertEquals(1, unregisterCount)
        assertEquals(1, completedEvents.size)
        assertTrue(completedEvents.single().success)
        assertTrue(completedFlag.get())

        // Duplicate broadcast after terminal completion is a no-op.
        WebDownloadManager.processDownloadCompleteSignal(
            completedFlag = completedFlag,
            queryStatus = { currentOutcome },
            onUnregister = { unregisterCount++ },
            onTerminal = { event -> completedEvents += event },
        )
        assertEquals(1, unregisterCount)
        assertEquals(1, completedEvents.size)

        // FAILED terminal status unregisters once and emits success = false.
        val failedFlag = AtomicBoolean(false)
        var failedUnregisterCount = 0
        val failedEvents = mutableListOf<DownloadCompletionEvent>()
        val failedEvent = DownloadCompletionEvent(
            scheme = DownloadScheme.HTTPS,
            filename = "broken.bin",
            mimeType = "application/octet-stream",
            contentUriString = null,
            downloadManagerId = 8L,
            success = false,
            errorMessage = "Download failed with status 16",
        )
        WebDownloadManager.processDownloadCompleteSignal(
            completedFlag = failedFlag,
            queryStatus = { DownloadQueryOutcome(DownloadQueryStatus.FAILED, failedEvent) },
            onUnregister = { failedUnregisterCount++ },
            onTerminal = { event -> failedEvents += event },
        )
        assertEquals(1, failedUnregisterCount)
        assertEquals(1, failedEvents.size)
        assertFalse(failedEvents.single().success)

        // MISSING terminal status unregisters once and emits success = false.
        val missingFlag = AtomicBoolean(false)
        var missingUnregisterCount = 0
        val missingEvents = mutableListOf<DownloadCompletionEvent>()
        val missingEvent = DownloadCompletionEvent(
            scheme = DownloadScheme.HTTPS,
            filename = "cancelled.bin",
            mimeType = "application/octet-stream",
            contentUriString = null,
            downloadManagerId = 9L,
            success = false,
            errorMessage = "Download cancelled or missing",
        )
        WebDownloadManager.processDownloadCompleteSignal(
            completedFlag = missingFlag,
            queryStatus = { DownloadQueryOutcome(DownloadQueryStatus.MISSING, missingEvent) },
            onUnregister = { missingUnregisterCount++ },
            onTerminal = { event -> missingEvents += event },
        )
        assertEquals(1, missingUnregisterCount)
        assertEquals(1, missingEvents.size)
        assertFalse(missingEvents.single().success)
    }

    @Test
    fun cancelActiveDownloads_cancelsInFlightEphemeralHttpDownload() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val ephemeralCacheDir = tempFolder.newFolder("cancel-active-ephemeral")
        val downloadStarted = CompletableDeferred<Unit>()
        val downloadGate = CompletableDeferred<Unit>()
        var downloadCancelled = false
        var allocatedTargetFile: File? = null
        var leaseAcquireCount = 0
        var leaseCloseCount = 0
        val completedEvents = mutableListOf<DownloadCompletionEvent>()

        val manager = WebDownloadManager(
            context = null,
            scope = this,
            webViewProvider = { null },
            dependencies = createTestDependencies(
                ephemeralHttpDownloader = object : EphemeralHttpDownloader {
                    override suspend fun downloadToFile(
                        url: String,
                        headers: Map<String, String>,
                        targetFile: File,
                        maxBytes: Long,
                    ): Result<Unit> {
                        allocatedTargetFile = targetFile
                        downloadStarted.complete(Unit)
                        try {
                            downloadGate.await()
                            return Result.success(Unit)
                        } catch (ce: kotlinx.coroutines.CancellationException) {
                            downloadCancelled = true
                            throw ce
                        }
                    }
                },
                activeDownloadLeases = object : ActiveDownloadLeaseRegistry {
                    override fun acquireLease(): AutoCloseable {
                        leaseAcquireCount++
                        return AutoCloseable { leaseCloseCount++ }
                    }
                },
            ),
            callbacks = object : WebViewHostCallbacks {
                override fun onDownloadCompleted(event: DownloadCompletionEvent) {
                    completedEvents += event
                }
            },
            mediaStoreWriter = object : BlobMediaStoreWriter {
                override suspend fun writeToDownloads(decoded: DecodedDataUri): Result<String> =
                    Result.failure(AssertionError("unused"))
            },
            sanitizeFilename = ::sanitizeFilename,
            ioDispatcher = dispatcher,
            mainDispatcher = dispatcher,
            incognito = true,
            incognitoFileWriter = IncognitoEphemeralFileWriter(
                cacheDirProvider = { ephemeralCacheDir },
                fileUriProvider = { file -> "content://ai.id.vasperalabs.litebox.provider/ephemeral/${file.name}" },
                sanitizeFilename = ::sanitizeFilename,
                ioDispatcher = dispatcher,
            ),
        )

        manager.confirmHttpDownload(
            DownloadRequest(
                url = "https://cdn.example/secret.pdf",
                suggestedFilename = "secret.pdf",
                mimeType = "application/pdf",
                scheme = DownloadScheme.HTTPS,
                isEphemeralIncognito = true,
            ),
        )
        testScheduler.runCurrent()
        assertTrue(downloadStarted.isCompleted)
        assertTrue(allocatedTargetFile?.exists() == true)
        assertEquals(1, leaseAcquireCount)
        assertEquals(0, leaseCloseCount)

        manager.cancelActiveDownloads()
        advanceUntilIdle()

        assertTrue(downloadCancelled)
        assertTrue(completedEvents.isEmpty())
        assertEquals(1, leaseCloseCount)
        assertFalse(allocatedTargetFile!!.exists())
        assertTrue(ephemeralCacheDir.walkTopDown().none { it.isFile })
    }

    private fun createTestDependencies(
        openAfterDownloading: Boolean = false,
        ephemeralHttpDownloader: EphemeralHttpDownloader? = null,
        proxyGate: ProxyGateProvider = NoOpProxyGateProvider,
        activeDownloadLeases: ActiveDownloadLeaseRegistry = NoOpActiveDownloadLeaseRegistry,
    ): WebViewDependencies = WebViewDependencies(
        contentBlocker = object : ContentBlockerEvaluator {
            override suspend fun ensureHydratedForSubresource(timeoutMs: Long) = Unit
            override fun isHostBlocked(host: String?, checkEtld: Boolean): Boolean = false
            override fun isUrlBlocked(url: String, checkEtld: Boolean): Boolean = false
            override fun effectiveTldPlusOne(host: String): String? = null
        },
        trackingCleaner = object : TrackingUrlCleaner {
            override fun isEnabled(): Boolean = false
            override suspend fun refreshEnabled() = Unit
            override fun cleanUrl(rawUrl: String): CleanedUrlResult = CleanedUrlResult(
                cleanedUrl = rawUrl,
                changed = false,
                removedParamCount = 0u,
                finalHost = null,
            )
            override fun onTrackingParamsRemoved(removedCount: Int) = Unit
        },
        sslOverrides = object : SslOverrideRepository {
            override suspend fun isAllowed(host: String, spkiSha256Hex: String, nowMs: Long): Boolean = false
            override suspend fun grantOverride(host: String, spkiSha256Hex: String, ttlSeconds: Long, nowMs: Long) = Unit
        },
        oAuthAllowlist = object : OAuthAllowlistEvaluator {
            override suspend fun warmUp() = Unit
            override fun isOAuthUrlImmediate(url: String): Boolean = false
        },
        pageMetadataFetcher = object : PageMetadataFetcher {
            override suspend fun fetchManifestJson(url: String, maxBytes: Long): Result<String> =
                Result.failure(UnsupportedOperationException())
        },
        downloadPreferences = object : WebDownloadPreferenceProvider {
            override suspend fun isOpenAfterDownloading(): Boolean = openAfterDownloading
        },
        notificationHelper = object : WebNotificationHelper {
            override fun notifyBlobSaved(
                filename: String,
                mimeType: String,
                contentUri: Uri,
                autoOpenIntent: Intent?,
            ) = Unit
        },
        externalIntentLauncher = object : ExternalIntentLauncher {
            override fun launchNonHttpUri(rawUri: String): Boolean = false
            override fun launchExternalHttpUrl(url: String): Boolean = false
        },
        chromeMajorVersionProvider = { "135" },
        searchTemplateProvider = { "https://example.com/search?q=" },
        ephemeralHttpDownloader = ephemeralHttpDownloader,
        proxyGate = proxyGate,
        activeDownloadLeases = activeDownloadLeases,
    )
}
