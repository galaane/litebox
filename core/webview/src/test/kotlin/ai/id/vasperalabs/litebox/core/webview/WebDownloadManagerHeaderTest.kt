package ai.id.vasperalabs.litebox.core.webview

import android.content.Intent
import android.net.Uri
import kotlinx.coroutines.ExperimentalCoroutinesApi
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

@OptIn(ExperimentalCoroutinesApi::class)
class WebDownloadManagerHeaderTest {
    @get:Rule
    val tempFolder = TemporaryFolder()
    @Test
    fun sanitizeDownloadReferer_stripsFragmentsOnHttpsAndHttpSameOrUpgradedSchemes() {
        assertEquals(
            "https://app.example/docs/view?id=42",
            WebDownloadManager.sanitizeDownloadReferer(
                pageUrl = "https://app.example/docs/view?id=42#token=secret",
                downloadUrl = "https://cdn.example/files/report.pdf",
            ),
        )
        assertEquals(
            "http://legacy.example/page?a=1",
            WebDownloadManager.sanitizeDownloadReferer(
                pageUrl = "http://legacy.example/page?a=1#section",
                downloadUrl = "https://cdn.example/files/report.pdf",
            ),
        )
        assertEquals(
            "http://legacy.example/page",
            WebDownloadManager.sanitizeDownloadReferer(
                pageUrl = "http://legacy.example/page#anchor",
                downloadUrl = "http://legacy.example/archive.zip",
            ),
        )
    }

    @Test
    fun sanitizeDownloadReferer_returnsNullOnHttpsToHttpDowngrade() {
        assertNull(
            WebDownloadManager.sanitizeDownloadReferer(
                pageUrl = "https://secure.example/private?session=123#frag",
                downloadUrl = "http://cdn.example/insecure.bin",
            ),
        )
    }

    @Test
    fun sanitizeDownloadReferer_returnsNullOnNonHttpOrMalformedUrls() {
        assertNull(WebDownloadManager.sanitizeDownloadReferer(null, "https://cdn.example/file.zip"))
        assertNull(WebDownloadManager.sanitizeDownloadReferer("   ", "https://cdn.example/file.zip"))
        assertNull(WebDownloadManager.sanitizeDownloadReferer("about:blank", "https://cdn.example/file.zip"))
        assertNull(WebDownloadManager.sanitizeDownloadReferer("data:text/plain,hello", "https://cdn.example/file.zip"))
        assertNull(WebDownloadManager.sanitizeDownloadReferer("not a valid url", "https://cdn.example/file.zip"))
        assertNull(WebDownloadManager.sanitizeDownloadReferer("https://app.example/page", "not a valid url"))
    }

    @Test
    fun sanitizeDownloadReferer_stripsCrLfCharacters() {
        val sanitizedWithTrailingCrLf = WebDownloadManager.sanitizeDownloadReferer(
            pageUrl = "https://app.example/page\r\n#secret",
            downloadUrl = "https://cdn.example/file.zip",
        )
        assertEquals("https://app.example/page", sanitizedWithTrailingCrLf)

        val sanitizedWithEmbeddedCrLf = WebDownloadManager.sanitizeDownloadReferer(
            pageUrl = "https://app.example/path\r\nX-Injected: evil",
            downloadUrl = "https://cdn.example/file.zip",
        )
        assertFalse(sanitizedWithEmbeddedCrLf.orEmpty().contains('\r'))
        assertFalse(sanitizedWithEmbeddedCrLf.orEmpty().contains('\n'))
    }

    @Test
    fun buildDownloadRequestHeaders_usesSanitizedRequestUaOrFallbackAndSafeRefererAndCookie() {
        val withRequestUa = DownloadRequest(
            url = "https://cdn.example/file.pdf",
            suggestedFilename = "file.pdf",
            mimeType = "application/pdf",
            scheme = DownloadScheme.HTTPS,
            userAgent = "CustomAgent/1.0\r\nX-Evil: 1",
            referrerCookie = "sid=abc123\r\n",
            referrerUrl = "https://app.example/item?id=9#private",
        )
        val headersWithRequestUa = WebDownloadManager.buildDownloadRequestHeaders(
            request = withRequestUa,
            fallbackUserAgent = "FallbackAgent/2.0",
        )
        assertEquals("CustomAgent/1.0 X-Evil: 1", headersWithRequestUa["User-Agent"])
        assertEquals("sid=abc123", headersWithRequestUa["Cookie"])
        assertEquals("https://app.example/item?id=9", headersWithRequestUa["Referer"])

        val withBlankRequestUa = withRequestUa.copy(
            url = "http://cdn.example/file.pdf",
            userAgent = "  \r\n  ",
            referrerCookie = "   ",
        )
        val headersWithFallback = WebDownloadManager.buildDownloadRequestHeaders(
            request = withBlankRequestUa,
            fallbackUserAgent = "FallbackAgent/2.0\r\n",
        )
        assertEquals("FallbackAgent/2.0", headersWithFallback["User-Agent"])
        assertFalse(headersWithFallback.containsKey("Cookie"))
        // https -> http downgrade must omit Referer.
        assertFalse(headersWithFallback.containsKey("Referer"))

        val withoutAnyUa = withRequestUa.copy(
            userAgent = null,
            referrerCookie = null,
            referrerUrl = null,
        )
        val emptyHeaders = WebDownloadManager.buildDownloadRequestHeaders(
            request = withoutAnyUa,
            fallbackUserAgent = "   ",
        )
        assertEquals(emptyMap<String, String>(), emptyHeaders)
    }

    @Test
    fun buildDownloadRequestHeaders_forwardsOnlyAllowedClientHintHeadersWithCrLfSanitization() {
        val request = DownloadRequest(
            url = "https://cdn.example/archive.zip",
            suggestedFilename = "archive.zip",
            mimeType = "application/zip",
            scheme = DownloadScheme.HTTPS,
            userAgent = "Chrome/135",
            clientHintHeaders = mapOf(
                "Sec-CH-UA" to "\"Chromium\";v=\"135\"\r\nX-Injected: 1",
                "Sec-CH-UA-Mobile" to "?1\n",
                "Sec-CH-UA-Platform" to " \r\n ",
                "Sec-CH-UA-Full-Version" to "\"135.0.0.0\"",
                "X-Evil-Header" to "bad",
                "Cookie" to "hijacked=1",
                "User-Agent" to "Spoofed",
                "Referer" to "https://spoofed.example/",
            ),
        )

        val headers = WebDownloadManager.buildDownloadRequestHeaders(
            request = request,
            fallbackUserAgent = null,
        )

        assertEquals(
            mapOf(
                "User-Agent" to "Chrome/135",
                "Sec-CH-UA" to "\"Chromium\";v=\"135\" X-Injected: 1",
                "Sec-CH-UA-Mobile" to "?1",
            ),
            headers,
        )
    }

    @Test
    fun sanitizeDownloadReferer_stripsUserinfoAndFragment() {
        assertEquals(
            "https://app.example/docs?a=1",
            WebDownloadManager.sanitizeDownloadReferer(
                pageUrl = "https://user:secret@app.example/docs?a=1#frag",
                downloadUrl = "https://cdn.example/f",
            ),
        )
    }

    @Test
    fun confirmHttpDownload_incognito_downloadsEphemerallyWithoutSystemDownloadManager() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val cacheDir = tempFolder.newFolder("incognito-http-cache")
        val writer = IncognitoEphemeralFileWriter(
            cacheDirProvider = { cacheDir },
            fileUriProvider = { file -> "content://ai.id.vasperalabs.litebox.provider/incognito/${file.name}" },
            sanitizeFilename = ::sanitizeFilename,
            ioDispatcher = dispatcher,
        )

        var systemEnqueued = false
        var capturedUrl: String? = null
        var capturedHeaders: Map<String, String> = emptyMap()
        var capturedTargetFile: File? = null
        val downloader = object : EphemeralHttpDownloader {
            override suspend fun downloadToFile(
                url: String,
                headers: Map<String, String>,
                targetFile: File,
                maxBytes: Long,
            ): Result<Unit> {
                capturedUrl = url
                capturedHeaders = headers
                capturedTargetFile = targetFile
                targetFile.writeText("ephemeral-pdf-data")
                return Result.success(Unit)
            }
        }

        val completedEvents = mutableListOf<DownloadCompletionEvent>()
        val openedUris = mutableListOf<Pair<String, String>>()
        val manager = WebDownloadManager(
            context = null,
            scope = this,
            webViewProvider = { null },
            dependencies = createTestDependencies(
                openAfterDownloading = true,
                ephemeralHttpDownloader = downloader,
            ),
            callbacks = object : WebViewHostCallbacks {
                override fun onDownloadCompleted(event: DownloadCompletionEvent) {
                    completedEvents += event
                }
            },
            mediaStoreWriter = writer,
            sanitizeFilename = ::sanitizeFilename,
            ioDispatcher = dispatcher,
            mainDispatcher = dispatcher,
            incognito = true,
            incognitoFileWriter = writer,
            systemDownloadEnqueuer = { _, _, _, _ ->
                systemEnqueued = true
                error("System DownloadManager must never be called in incognito")
            },
            contentUriOpener = { uri, mime -> openedUris += uri to mime },
        )

        val request = DownloadRequest(
            url = "https://cdn.example/report.pdf",
            suggestedFilename = "report.pdf",
            mimeType = "application/pdf",
            scheme = DownloadScheme.HTTPS,
            userAgent = "LiteBox/1.0",
            referrerCookie = "session=xyz",
            referrerUrl = "https://user:pass@app.example/docs?a=1#frag",
            clientHintHeaders = mapOf("Sec-CH-UA" to "\"Chromium\";v=\"135\""),
            isEphemeralIncognito = true,
        )

        manager.confirmHttpDownload(request)
        advanceUntilIdle()

        assertFalse(systemEnqueued)
        assertEquals("https://cdn.example/report.pdf", capturedUrl)
        assertEquals(
            mapOf(
                "Cookie" to "session=xyz",
                "User-Agent" to "LiteBox/1.0",
                "Referer" to "https://app.example/docs?a=1",
                "Sec-CH-UA" to "\"Chromium\";v=\"135\"",
            ),
            capturedHeaders,
        )
        val expectedDir = IncognitoDataCleaner.resolveSafeIncognitoDownloadsDir(cacheDir)
        assertEquals(expectedDir.canonicalFile, capturedTargetFile?.parentFile?.canonicalFile)
        assertTrue(capturedTargetFile?.exists() == true)

        assertEquals(1, completedEvents.size)
        val event = completedEvents.single()
        assertTrue(event.success)
        assertTrue(event.isEphemeralIncognito)
        assertNull(event.downloadManagerId)
        assertEquals("content://ai.id.vasperalabs.litebox.provider/incognito/report.pdf", event.contentUriString)
        assertEquals(listOf("content://ai.id.vasperalabs.litebox.provider/incognito/report.pdf" to "application/pdf"), openedUris)
    }

    @Test
    fun confirmHttpDownload_incognitoWithoutDownloader_failsClosedWithoutSystemDownloadManager() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val cacheDir = tempFolder.newFolder("incognito-no-downloader")
        val writer = IncognitoEphemeralFileWriter(
            cacheDirProvider = { cacheDir },
            fileUriProvider = { file -> "content://ai.id.vasperalabs.litebox.provider/incognito/${file.name}" },
            sanitizeFilename = ::sanitizeFilename,
            ioDispatcher = dispatcher,
        )

        var systemEnqueued = false
        val completedEvents = mutableListOf<DownloadCompletionEvent>()
        val manager = WebDownloadManager(
            context = null,
            scope = this,
            webViewProvider = { null },
            dependencies = createTestDependencies(ephemeralHttpDownloader = null),
            callbacks = object : WebViewHostCallbacks {
                override fun onDownloadCompleted(event: DownloadCompletionEvent) {
                    completedEvents += event
                }
            },
            mediaStoreWriter = writer,
            sanitizeFilename = ::sanitizeFilename,
            ioDispatcher = dispatcher,
            mainDispatcher = dispatcher,
            incognito = true,
            incognitoFileWriter = writer,
            systemDownloadEnqueuer = { _, _, _, _ ->
                systemEnqueued = true
            },
        )

        manager.confirmHttpDownload(
            DownloadRequest(
                url = "https://cdn.example/secret.zip",
                suggestedFilename = "secret.zip",
                mimeType = "application/zip",
                scheme = DownloadScheme.HTTPS,
                isEphemeralIncognito = true,
            ),
        )
        advanceUntilIdle()

        assertFalse(systemEnqueued)
        assertEquals(1, completedEvents.size)
        val event = completedEvents.single()
        assertFalse(event.success)
        assertTrue(event.isEphemeralIncognito)
        assertNull(event.downloadManagerId)
        assertNull(event.contentUriString)
    }

    @Test
    fun confirmHttpDownload_incognitoDownloadFailure_cleansUpPartialTargetFileAndEmitsFailure() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val cacheDir = tempFolder.newFolder("incognito-fail-cleanup")
        val writer = IncognitoEphemeralFileWriter(
            cacheDirProvider = { cacheDir },
            fileUriProvider = { file -> "content://ai.id.vasperalabs.litebox.provider/incognito/${file.name}" },
            sanitizeFilename = ::sanitizeFilename,
            ioDispatcher = dispatcher,
        )

        var allocatedTarget: File? = null
        val downloader = object : EphemeralHttpDownloader {
            override suspend fun downloadToFile(
                url: String,
                headers: Map<String, String>,
                targetFile: File,
                maxBytes: Long,
            ): Result<Unit> {
                allocatedTarget = targetFile
                targetFile.writeText("partial-bytes")
                return Result.failure(IOException("Network reset"))
            }
        }

        val completedEvents = mutableListOf<DownloadCompletionEvent>()
        val manager = WebDownloadManager(
            context = null,
            scope = this,
            webViewProvider = { null },
            dependencies = createTestDependencies(ephemeralHttpDownloader = downloader),
            callbacks = object : WebViewHostCallbacks {
                override fun onDownloadCompleted(event: DownloadCompletionEvent) {
                    completedEvents += event
                }
            },
            mediaStoreWriter = writer,
            sanitizeFilename = ::sanitizeFilename,
            ioDispatcher = dispatcher,
            mainDispatcher = dispatcher,
            incognito = true,
            incognitoFileWriter = writer,
        )

        manager.confirmHttpDownload(
            DownloadRequest(
                url = "https://cdn.example/broken.bin",
                suggestedFilename = "broken.bin",
                mimeType = "application/octet-stream",
                scheme = DownloadScheme.HTTPS,
                isEphemeralIncognito = true,
            ),
        )
        advanceUntilIdle()

        assertTrue(allocatedTarget != null)
        assertFalse(allocatedTarget!!.exists())
        assertEquals(1, completedEvents.size)
        val event = completedEvents.single()
        assertFalse(event.success)
        assertTrue(event.isEphemeralIncognito)
        assertNull(event.contentUriString)
    }

    @Test
    fun handleDataUriDownload_incognito_skipsNotificationAndEmitsEphemeralEvent() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val cacheDir = tempFolder.newFolder("incognito-data-uri")
        val writer = IncognitoEphemeralFileWriter(
            cacheDirProvider = { cacheDir },
            fileUriProvider = { file -> "content://ai.id.vasperalabs.litebox.provider/incognito/${file.name}" },
            sanitizeFilename = ::sanitizeFilename,
            ioDispatcher = dispatcher,
        )

        var notificationCount = 0
        val completedEvents = mutableListOf<DownloadCompletionEvent>()
        val manager = WebDownloadManager(
            context = null,
            scope = this,
            webViewProvider = { null },
            dependencies = createTestDependencies(
                openAfterDownloading = false,
                onNotifyBlobSaved = { notificationCount++ },
            ),
            callbacks = object : WebViewHostCallbacks {
                override fun onDownloadCompleted(event: DownloadCompletionEvent) {
                    completedEvents += event
                }
            },
            mediaStoreWriter = writer,
            sanitizeFilename = ::sanitizeFilename,
            clock = { 1_765_180_800_000L },
            ioDispatcher = dispatcher,
            mainDispatcher = dispatcher,
            incognito = true,
            incognitoFileWriter = writer,
        )

        manager.onDownloadStart(
            url = "data:text/plain;base64,aGVsbG8=",
            userAgent = null,
            contentDisposition = null,
            mimetype = "text/plain",
            contentLength = 5L,
        )
        advanceUntilIdle()

        assertEquals(0, notificationCount)
        assertEquals(1, completedEvents.size)
        val event = completedEvents.single()
        assertEquals(DownloadScheme.DATA, event.scheme)
        assertTrue(event.success)
        assertTrue(event.isEphemeralIncognito)
        assertTrue(event.contentUriString?.startsWith("content://ai.id.vasperalabs.litebox.provider/incognito/") == true)
    }

    @Test
    fun onDownloadStart_ephemeralContainerAndCustomProfileCookies_routesToEphemeralDownloadsAndForwardsCookies() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val cacheDir = tempFolder.newFolder("ephemeral-container-cache")
        val segments = IncognitoDataCleaner.ephemeralDownloadsSubDirSegments("profile.work")
        val writer = IncognitoEphemeralFileWriter(
            cacheDirProvider = { cacheDir },
            fileUriProvider = { file -> "content://ai.id.vasperalabs.litebox.provider/ephemeral_downloads/profile_work/${file.name}" },
            sanitizeFilename = ::sanitizeFilename,
            ioDispatcher = dispatcher,
            subDirSegments = segments,
        )

        var systemEnqueued = false
        var capturedHeaders: Map<String, String> = emptyMap()
        var capturedTargetFile: File? = null
        val downloader = object : EphemeralHttpDownloader {
            override suspend fun downloadToFile(
                url: String,
                headers: Map<String, String>,
                targetFile: File,
                maxBytes: Long,
            ): Result<Unit> {
                capturedHeaders = headers
                capturedTargetFile = targetFile
                targetFile.writeText("work-report")
                return Result.success(Unit)
            }
        }

        val completedEvents = mutableListOf<DownloadCompletionEvent>()
        val manager = WebDownloadManager(
            context = null,
            scope = this,
            webViewProvider = { null },
            dependencies = createTestDependencies(ephemeralHttpDownloader = downloader),
            callbacks = object : WebViewHostCallbacks {
                override fun onDownloadRequested(
                    request: DownloadRequest,
                    confirmHttpDownload: (filename: String, mimeType: String) -> Unit,
                ) {
                    confirmHttpDownload(request.suggestedFilename, request.mimeType)
                }

                override fun onDownloadCompleted(event: DownloadCompletionEvent) {
                    completedEvents += event
                }
            },
            mediaStoreWriter = writer,
            sanitizeFilename = ::sanitizeFilename,
            ioDispatcher = dispatcher,
            mainDispatcher = dispatcher,
            downloadHeaderProvider = {
                DownloadHeaderSnapshot(
                    userAgent = "LiteBox/1.0",
                    referrerUrl = "https://work.example/portal",
                )
            },
            incognito = false,
            incognitoFileWriter = writer,
            systemDownloadEnqueuer = { _, _, _, _ ->
                systemEnqueued = true
                error("System DownloadManager must never be called in ephemeral container")
            },
            isEphemeralContainer = true,
            cookieLookup = { url ->
                if (url.startsWith("https://work.example/")) "work_sid=secret99" else null
            },
            filenameGuesser = { _, _, _ -> "report.pdf" },
            mimeExtensionLookup = { ext -> if (ext == "pdf") "application/pdf" else null },
        )

        manager.onDownloadStart(
            url = "https://work.example/files/report.pdf",
            userAgent = null,
            contentDisposition = null,
            mimetype = null,
            contentLength = 100L,
        )
        advanceUntilIdle()

        assertFalse(systemEnqueued)
        assertEquals("work_sid=secret99", capturedHeaders["Cookie"])
        val expectedDir = IncognitoDataCleaner.resolveSafeEphemeralDownloadsDir(cacheDir, "profile.work")
        assertEquals(expectedDir.canonicalFile, capturedTargetFile?.parentFile?.canonicalFile)
        val event = completedEvents.single()
        assertTrue(event.success)
        assertTrue(event.isEphemeralIncognito)
        assertEquals("content://ai.id.vasperalabs.litebox.provider/ephemeral_downloads/profile_work/report.pdf", event.contentUriString)
    }

    @Test
    fun confirmHttpDownload_ephemeralContainerWithoutDownloader_failsClosedWithoutSystemDownloadManager() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val cacheDir = tempFolder.newFolder("ephemeral-no-downloader")
        val writer = IncognitoEphemeralFileWriter(
            cacheDirProvider = { cacheDir },
            fileUriProvider = { file -> "content://ai.id.vasperalabs.litebox.provider/ephemeral_downloads/sandbox_red/${file.name}" },
            sanitizeFilename = ::sanitizeFilename,
            ioDispatcher = dispatcher,
            subDirSegments = IncognitoDataCleaner.ephemeralDownloadsSubDirSegments("sandbox.red"),
        )

        var systemEnqueued = false
        val completedEvents = mutableListOf<DownloadCompletionEvent>()
        val manager = WebDownloadManager(
            context = null,
            scope = this,
            webViewProvider = { null },
            dependencies = createTestDependencies(ephemeralHttpDownloader = null),
            callbacks = object : WebViewHostCallbacks {
                override fun onDownloadCompleted(event: DownloadCompletionEvent) {
                    completedEvents += event
                }
            },
            mediaStoreWriter = writer,
            sanitizeFilename = ::sanitizeFilename,
            ioDispatcher = dispatcher,
            mainDispatcher = dispatcher,
            incognito = false,
            incognitoFileWriter = writer,
            systemDownloadEnqueuer = { _, _, _, _ -> systemEnqueued = true },
            isEphemeralContainer = true,
        )

        manager.confirmHttpDownload(
            DownloadRequest(
                url = "https://cdn.example/secret.zip",
                suggestedFilename = "secret.zip",
                mimeType = "application/zip",
                scheme = DownloadScheme.HTTPS,
                isEphemeralIncognito = true,
            ),
        )
        advanceUntilIdle()

        assertFalse(systemEnqueued)
        val event = completedEvents.single()
        assertFalse(event.success)
        assertTrue(event.isEphemeralIncognito)
    }

    private fun createTestDependencies(
        openAfterDownloading: Boolean = false,
        ephemeralHttpDownloader: EphemeralHttpDownloader? = null,
        onNotifyBlobSaved: () -> Unit = {},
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
            ) {
                onNotifyBlobSaved()
            }
        },
        externalIntentLauncher = object : ExternalIntentLauncher {
            override fun launchNonHttpUri(rawUri: String): Boolean = false
            override fun launchExternalHttpUrl(url: String): Boolean = false
        },
        chromeMajorVersionProvider = { "135" },
        searchTemplateProvider = { "https://example.com/search?q=" },
        ephemeralHttpDownloader = ephemeralHttpDownloader,
    )
}
