package ai.id.vasperalabs.litebox.core.webview

import android.app.DownloadManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.Environment
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.MimeTypeMap
import android.webkit.URLUtil
import android.webkit.WebView
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import ai.id.vasperalabs.litebox.core.domain.runCancellableCatching
import ai.id.vasperalabs.litebox.core.rustbridge.RustCoreBridge
import ai.id.vasperalabs.litebox.core.webview.bridge.AndroidBlobMediaStoreWriter
import ai.id.vasperalabs.litebox.core.webview.bridge.BlobMediaStoreWriter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean

internal enum class DownloadQueryStatus {
    IN_PROGRESS,
    SUCCESSFUL,
    FAILED,
    MISSING,
}

internal data class DownloadQueryOutcome(
    val status: DownloadQueryStatus,
    val event: DownloadCompletionEvent?,
)

/** Routes `blob:`, `data:`, and `http(s):` WebView downloads to JS bridges, `MediaStore`, `DownloadManager`, and Incognito ephemeral files. */
class WebDownloadManager internal constructor(
    private val context: Context?,
    private val scope: CoroutineScope,
    private val webViewProvider: () -> WebView?,
    private val dependencies: WebViewDependencies,
    private val callbacks: WebViewHostCallbacks,
    private val mediaStoreWriter: BlobMediaStoreWriter,
    private val sanitizeFilename: (String) -> String = RustCoreBridge::sanitizeFilename,
    private val clock: () -> Long = System::currentTimeMillis,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val downloadHeaderProvider: () -> DownloadHeaderSnapshot = { DownloadHeaderSnapshot() },
    private val incognito: Boolean = false,
    private val incognitoFileWriter: IncognitoEphemeralFileWriter? = null,
    private val systemDownloadEnqueuer: ((DownloadRequest, String, String, Map<String, String>) -> Unit)? = null,
    private val contentUriOpener: ((contentUriString: String, mimeType: String) -> Unit)? = null,
    private val cookieManagerProvider: () -> CookieManager = { CookieManager.getInstance() },
    private val isEphemeralContainer: Boolean = incognito,
    private val cookieLookup: (String) -> String? = { url ->
        runCatching { cookieManagerProvider().getCookie(url) }.getOrNull()
    },
    private val filenameGuesser: (String, String?, String?) -> String = URLUtil::guessFileName,
    private val mimeExtensionLookup: (String) -> String? = { ext ->
        MimeTypeMap.getSingleton().getMimeTypeFromExtension(ext)
    },
    private val tempDir: File? = null,
    private val blobSavedNotifier: ((filename: String, mimeType: String, contentUriString: String) -> Unit)? = null,
    private val authorizeBlobDownload: ((String) -> String?)? = null,
    private val javascriptEvaluator: (String) -> Unit = { script ->
        webViewProvider()?.evaluateJavascript(script, null)
    },
) : DownloadListener {
    constructor(
        context: Context,
        scope: CoroutineScope,
        webViewProvider: () -> WebView?,
        dependencies: WebViewDependencies,
        callbacks: WebViewHostCallbacks,
        mediaStoreWriter: BlobMediaStoreWriter = AndroidBlobMediaStoreWriter(context),
        sanitizeFilename: (String) -> String = RustCoreBridge::sanitizeFilename,
        clock: () -> Long = System::currentTimeMillis,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
        downloadHeaderProvider: () -> DownloadHeaderSnapshot = { DownloadHeaderSnapshot() },
        incognito: Boolean = false,
        incognitoFileWriter: IncognitoEphemeralFileWriter? = null,
        cookieManagerProvider: () -> CookieManager = { CookieManager.getInstance() },
        isEphemeralContainer: Boolean = incognito,
        authorizeBlobDownload: ((String) -> String?)? = null,
    ) : this(
        context = context,
        scope = scope,
        webViewProvider = webViewProvider,
        dependencies = dependencies,
        callbacks = callbacks,
        mediaStoreWriter = mediaStoreWriter,
        sanitizeFilename = sanitizeFilename,
        clock = clock,
        ioDispatcher = ioDispatcher,
        mainDispatcher = mainDispatcher,
        downloadHeaderProvider = downloadHeaderProvider,
        incognito = incognito,
        incognitoFileWriter = incognitoFileWriter,
        systemDownloadEnqueuer = null,
        contentUriOpener = null,
        cookieManagerProvider = cookieManagerProvider,
        isEphemeralContainer = isEphemeralContainer,
        authorizeBlobDownload = authorizeBlobDownload,
    )

    private val effectiveEphemeral: Boolean = incognito || isEphemeralContainer
    private val appContext: Context? = context?.let { it.applicationContext ?: it }
    private val activeReceivers = ConcurrentHashMap.newKeySet<BroadcastReceiver>()
    private val activeDownloadJobs = ConcurrentHashMap.newKeySet<Job>()

    override fun onDownloadStart(
        url: String?,
        userAgent: String?,
        contentDisposition: String?,
        mimetype: String?,
        contentLength: Long,
    ) {
        val trimmedUrl = url?.trim().orEmpty()
        if (trimmedUrl.isEmpty()) return

        when {
            trimmedUrl.startsWith(SCHEME_BLOB_PREFIX, ignoreCase = true) -> {
                val requestToken = authorizeBlobDownload?.invoke(trimmedUrl) ?: return
                val script = JsInjectionScripts.buildBlobDownloadScript(trimmedUrl, requestToken) ?: return
                javascriptEvaluator(script)
            }

            trimmedUrl.startsWith(SCHEME_DATA_PREFIX, ignoreCase = true) -> {
                handleDataUriDownload(trimmedUrl)
            }

            trimmedUrl.startsWith(SCHEME_HTTPS_PREFIX, ignoreCase = true) ||
                trimmedUrl.startsWith(SCHEME_HTTP_PREFIX, ignoreCase = true) -> {
                handleHttpDownloadRequest(
                    url = trimmedUrl,
                    userAgent = userAgent,
                    contentDisposition = contentDisposition,
                    rawMimeType = mimetype,
                )
            }
        }
    }

    /** Enqueues a confirmed HTTP(S) [request] in Incognito ephemeral storage, proxied OkHttp+MediaStore, or Android's [DownloadManager]. */
    fun confirmHttpDownload(
        request: DownloadRequest,
        filename: String = request.suggestedFilename,
        mimeType: String = request.mimeType,
    ) {
        val safeFilename = normalizeSafeDownloadFilename(filename)
        val resolvedMime = mimeType.trim().ifBlank { DEFAULT_MIME_TYPE }
        if (dependencies.proxyGate.isProxyBlocked()) {
            callbacks.onDownloadCompleted(
                DownloadCompletionEvent(
                    scheme = request.scheme,
                    filename = safeFilename,
                    mimeType = resolvedMime,
                    contentUriString = null,
                    downloadManagerId = null,
                    success = false,
                    errorMessage = "Proxy unavailable",
                    isEphemeralIncognito = effectiveEphemeral,
                ),
            )
            return
        }
        if (effectiveEphemeral) {
            confirmIncognitoHttpDownload(
                request = request,
                safeFilename = safeFilename,
                resolvedMime = resolvedMime,
            )
            return
        }
        if (dependencies.proxyGate.isProxyActive()) {
            confirmProxiedHttpDownload(
                request = request,
                safeFilename = safeFilename,
                resolvedMime = resolvedMime,
            )
            return
        }

        val fallbackUserAgent = runCatching { downloadHeaderProvider().userAgent }.getOrNull()
        val requestHeaders = buildDownloadRequestHeaders(
            request = request,
            fallbackUserAgent = fallbackUserAgent,
        )
        val testEnqueuer = systemDownloadEnqueuer
        if (testEnqueuer != null) {
            testEnqueuer(request, safeFilename, resolvedMime, requestHeaders)
            return
        }

        val ctx = appContext
        val downloadManager = ctx?.getSystemService(Context.DOWNLOAD_SERVICE) as? DownloadManager
        if (downloadManager == null) {
            callbacks.onDownloadCompleted(
                DownloadCompletionEvent(
                    scheme = request.scheme,
                    filename = safeFilename,
                    mimeType = resolvedMime,
                    contentUriString = null,
                    success = false,
                    errorMessage = "DownloadManager unavailable",
                ),
            )
            return
        }

        val dmRequest = runCatching {
            DownloadManager.Request(request.url.toUri()).apply {
                setMimeType(resolvedMime)
                setTitle(safeFilename)
                setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                setAllowedOverMetered(true)
                setAllowedOverRoaming(true)
                setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, safeFilename)
                for ((headerName, headerValue) in requestHeaders) {
                    addRequestHeader(headerName, headerValue)
                }
            }
        }.getOrElse { error ->
            callbacks.onDownloadCompleted(
                DownloadCompletionEvent(
                    scheme = request.scheme,
                    filename = safeFilename,
                    mimeType = resolvedMime,
                    contentUriString = null,
                    success = false,
                    errorMessage = error.message ?: "Invalid download URL",
                ),
            )
            return
        }

        val downloadId = runCatching { downloadManager.enqueue(dmRequest) }.getOrElse { error ->
            callbacks.onDownloadCompleted(
                DownloadCompletionEvent(
                    scheme = request.scheme,
                    filename = safeFilename,
                    mimeType = resolvedMime,
                    contentUriString = null,
                    success = false,
                    errorMessage = error.message ?: "Failed to enqueue download",
                ),
            )
            return
        }

        registerCompletionReceiver(
            context = ctx,
            downloadManager = downloadManager,
            downloadId = downloadId,
            scheme = request.scheme,
            filename = safeFilename,
            mimeType = resolvedMime,
        )
    }

    private fun confirmIncognitoHttpDownload(
        request: DownloadRequest,
        safeFilename: String,
        resolvedMime: String,
    ) {
        val downloader = dependencies.ephemeralHttpDownloader
        val writer = incognitoFileWriter
        if (downloader == null || writer == null) {
            callbacks.onDownloadCompleted(
                DownloadCompletionEvent(
                    scheme = request.scheme,
                    filename = safeFilename,
                    mimeType = resolvedMime,
                    contentUriString = null,
                    downloadManagerId = null,
                    success = false,
                    errorMessage = "Incognito downloader unavailable",
                    isEphemeralIncognito = true,
                ),
            )
            return
        }

        val fallbackUserAgent = runCatching { downloadHeaderProvider().userAgent }.getOrNull()
        val requestHeaders = buildDownloadRequestHeaders(
            request = request,
            fallbackUserAgent = fallbackUserAgent,
        )

        launchTrackedDownload {
            dependencies.activeDownloadLeases.acquireLease().use {
                var targetFile: File? = null
                try {
                    val allocated = writer.allocateTargetFile(safeFilename)
                    targetFile = allocated
                    downloader.downloadToFile(
                        url = request.url,
                        headers = requestHeaders,
                        targetFile = allocated,
                    ).getOrThrow()
                    val contentUriString = writer.toContentUriString(allocated)
                    val openAfter = resolveOpenAfterDownloading(dependencies.downloadPreferences)
                    withContext(mainDispatcher) {
                        if (openAfter) {
                            openDownloadedContentUri(contentUriString, resolvedMime)
                        }
                        callbacks.onDownloadCompleted(
                            DownloadCompletionEvent(
                                scheme = request.scheme,
                                filename = safeFilename,
                                mimeType = resolvedMime,
                                contentUriString = contentUriString,
                                downloadManagerId = null,
                                success = true,
                                isEphemeralIncognito = true,
                            ),
                        )
                    }
                } catch (ce: CancellationException) {
                    targetFile?.let { file ->
                        try {
                            Files.deleteIfExists(file.toPath())
                        } catch (_: Throwable) {
                        }
                    }
                    throw ce
                } catch (t: Throwable) {
                    targetFile?.let { file ->
                        try {
                            Files.deleteIfExists(file.toPath())
                        } catch (_: Throwable) {
                        }
                    }
                    withContext(mainDispatcher) {
                        callbacks.onDownloadCompleted(
                            DownloadCompletionEvent(
                                scheme = request.scheme,
                                filename = safeFilename,
                                mimeType = resolvedMime,
                                contentUriString = null,
                                downloadManagerId = null,
                                success = false,
                                errorMessage = t.message ?: "Failed to download file in Incognito",
                                isEphemeralIncognito = true,
                            ),
                        )
                    }
                }
            }
        }
    }

    private fun confirmProxiedHttpDownload(
        request: DownloadRequest,
        safeFilename: String,
        resolvedMime: String,
    ) {
        val downloader = dependencies.ephemeralHttpDownloader
        if (downloader == null) {
            callbacks.onDownloadCompleted(
                DownloadCompletionEvent(
                    scheme = request.scheme,
                    filename = safeFilename,
                    mimeType = resolvedMime,
                    contentUriString = null,
                    downloadManagerId = null,
                    success = false,
                    errorMessage = "Proxied downloader unavailable",
                    isEphemeralIncognito = false,
                ),
            )
            return
        }

        val fallbackUserAgent = runCatching { downloadHeaderProvider().userAgent }.getOrNull()
        val requestHeaders = buildDownloadRequestHeaders(
            request = request,
            fallbackUserAgent = fallbackUserAgent,
        )

        launchTrackedDownload {
            dependencies.activeDownloadLeases.acquireLease().use {
                var tempFile: File? = null
                try {
                    val baseCacheDir = appContext?.cacheDir
                        ?: tempDir
                        ?: File(System.getProperty("java.io.tmpdir") ?: ".")
                    val proxiedDir = File(baseCacheDir, PROXIED_DOWNLOADS_DIR)
                    if (!proxiedDir.exists() && !proxiedDir.mkdirs()) {
                        throw IOException("Failed to create proxied downloads directory")
                    }
                    require(!Files.isSymbolicLink(proxiedDir.toPath()) && proxiedDir.isDirectory) {
                        "Proxied downloads path is not a safe directory: $proxiedDir"
                    }
                    val allocatedTemp = Files.createTempFile(proxiedDir.toPath(), "dl-", ".tmp").toFile()
                    tempFile = allocatedTemp

                    downloader.downloadToFile(
                        url = request.url,
                        headers = requestHeaders,
                        targetFile = allocatedTemp,
                    ).getOrThrow()
                    val contentUriString = mediaStoreWriter.writeFileToDownloads(
                        sourceFile = allocatedTemp,
                        filename = safeFilename,
                        mimeType = resolvedMime,
                    ).getOrThrow()
                    val openAfter = resolveOpenAfterDownloading(dependencies.downloadPreferences)
                    withContext(mainDispatcher) {
                        notifySavedAndMaybeOpen(
                            filename = safeFilename,
                            mimeType = resolvedMime,
                            uriString = contentUriString,
                            openAfter = openAfter,
                        )
                        callbacks.onDownloadCompleted(
                            DownloadCompletionEvent(
                                scheme = request.scheme,
                                filename = safeFilename,
                                mimeType = resolvedMime,
                                contentUriString = contentUriString,
                                downloadManagerId = null,
                                success = true,
                                isEphemeralIncognito = false,
                            ),
                        )
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    withContext(mainDispatcher) {
                        callbacks.onDownloadCompleted(
                            DownloadCompletionEvent(
                                scheme = request.scheme,
                                filename = safeFilename,
                                mimeType = resolvedMime,
                                contentUriString = null,
                                downloadManagerId = null,
                                success = false,
                                errorMessage = t.message ?: "Failed to download file through proxy",
                                isEphemeralIncognito = false,
                            ),
                        )
                    }
                } finally {
                    tempFile?.let { file ->
                        try {
                            Files.deleteIfExists(file.toPath())
                        } catch (_: Throwable) {
                        }
                        try {
                            Files.deleteIfExists(File(file.parentFile, "${file.name}.part").toPath())
                        } catch (_: Throwable) {
                        }
                    }
                }
            }
        }
    }

    /** Cancels all active in-flight download coroutines without emitting spurious completion callbacks. */
    fun cancelActiveDownloads() {
        val jobs = activeDownloadJobs.toList()
        activeDownloadJobs.clear()
        for (job in jobs) {
            job.cancel()
        }
    }

    /** Cancels active download coroutines and unregisters all pending `ACTION_DOWNLOAD_COMPLETE` receivers during WebView teardown. */
    fun destroy() {
        cancelActiveDownloads()
        val receivers = activeReceivers.toList()
        activeReceivers.clear()
        val ctx = appContext ?: return
        for (receiver in receivers) {
            try {
                ctx.unregisterReceiver(receiver)
            } catch (_: Throwable) {
            }
        }
    }

    private fun launchTrackedDownload(block: suspend CoroutineScope.() -> Unit): Job {
        val job = scope.launch(ioDispatcher) {
            block()
        }
        activeDownloadJobs.add(job)
        job.invokeOnCompletion {
            activeDownloadJobs.remove(job)
        }
        return job
    }

    private fun normalizeSafeDownloadFilename(raw: String): String {
        val sanitized = sanitizeFilename(raw)
            .trim { it <= ' ' || it == '.' }
        if (sanitized.isBlank() || sanitized == "." || sanitized == "..") {
            return DEFAULT_DOWNLOAD_FILENAME
        }
        return sanitized
    }

    private fun handleDataUriDownload(dataUri: String) {
        launchTrackedDownload {
            dependencies.activeDownloadLeases.acquireLease().use {
                val decoded = DataUriDecoder.decode(
                    dataUri = dataUri,
                    nowMs = clock(),
                    sanitizeFilename = sanitizeFilename,
                ).getOrElse { error ->
                    withContext(mainDispatcher) {
                        callbacks.onDownloadCompleted(
                            DownloadCompletionEvent(
                                scheme = DownloadScheme.DATA,
                                filename = "",
                                mimeType = DEFAULT_MIME_TYPE,
                                contentUriString = null,
                                success = false,
                                errorMessage = error.message ?: "Invalid data URI download",
                                isEphemeralIncognito = effectiveEphemeral,
                            ),
                        )
                    }
                    return@use
                }

                val writeResult = try {
                    mediaStoreWriter.writeToDownloads(decoded)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    Result.failure(t)
                }

                val openAfter = resolveOpenAfterDownloading(dependencies.downloadPreferences)

                withContext(mainDispatcher) {
                    writeResult.fold(
                        onSuccess = { uriString ->
                            if (!effectiveEphemeral) {
                                notifySavedAndMaybeOpen(
                                    filename = decoded.suggestedFilename,
                                    mimeType = decoded.mimeType,
                                    uriString = uriString,
                                    openAfter = openAfter,
                                )
                            } else if (openAfter) {
                                openDownloadedContentUri(uriString, decoded.mimeType)
                            }
                            callbacks.onDownloadCompleted(
                                DownloadCompletionEvent(
                                    scheme = DownloadScheme.DATA,
                                    filename = decoded.suggestedFilename,
                                    mimeType = decoded.mimeType,
                                    contentUriString = uriString,
                                    success = true,
                                    isEphemeralIncognito = effectiveEphemeral,
                                ),
                            )
                        },
                        onFailure = { error ->
                            callbacks.onDownloadCompleted(
                                DownloadCompletionEvent(
                                    scheme = DownloadScheme.DATA,
                                    filename = decoded.suggestedFilename,
                                    mimeType = decoded.mimeType,
                                    contentUriString = null,
                                    success = false,
                                    errorMessage = error.message ?: "Failed to save data URI",
                                    isEphemeralIncognito = effectiveEphemeral,
                                ),
                            )
                        },
                    )
                }
            }
        }
    }

    private fun handleHttpDownloadRequest(
        url: String,
        userAgent: String?,
        contentDisposition: String?,
        rawMimeType: String?,
    ) {
        val guessed = filenameGuesser(url, contentDisposition, rawMimeType)
        val safeFilename = normalizeSafeDownloadFilename(guessed)
        val resolvedMime = resolveMimeType(safeFilename, rawMimeType)
        val cookie = runCatching { cookieLookup(url) }.getOrNull()
        val scheme = if (url.startsWith(SCHEME_HTTPS_PREFIX, ignoreCase = true)) {
            DownloadScheme.HTTPS
        } else {
            DownloadScheme.HTTP
        }
        val headerSnapshot = runCatching { downloadHeaderProvider() }.getOrDefault(DownloadHeaderSnapshot())
        val effectiveUserAgent = sanitizeHeaderValue(userAgent)
            .ifEmpty { sanitizeHeaderValue(headerSnapshot.userAgent) }
            .ifEmpty { null }
        val safeReferer = sanitizeDownloadReferer(
            pageUrl = headerSnapshot.referrerUrl,
            downloadUrl = url,
        )
        val safeClientHints = headerSnapshot.clientHintHeaders.filterKeys { it in ALLOWED_CLIENT_HINT_HEADERS }
        val request = DownloadRequest(
            url = url,
            suggestedFilename = safeFilename,
            mimeType = resolvedMime,
            scheme = scheme,
            contentDisposition = contentDisposition,
            userAgent = effectiveUserAgent,
            referrerCookie = cookie,
            referrerUrl = safeReferer,
            clientHintHeaders = safeClientHints,
            isEphemeralIncognito = effectiveEphemeral,
        )
        callbacks.onDownloadRequested(request) { confirmedFilename, confirmedMime ->
            confirmHttpDownload(
                request = request,
                filename = confirmedFilename,
                mimeType = confirmedMime,
            )
        }
    }

    private fun registerCompletionReceiver(
        context: Context,
        downloadManager: DownloadManager,
        downloadId: Long,
        scheme: DownloadScheme,
        filename: String,
        mimeType: String,
    ) {
        val completedFlag = AtomicBoolean(false)
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(ctx: Context?, intent: Intent?) {
                if (intent?.action != DownloadManager.ACTION_DOWNLOAD_COMPLETE) return
                val completedId = intent.getLongExtra(DownloadManager.EXTRA_DOWNLOAD_ID, -1L)
                if (completedId != downloadId) return
                if (completedFlag.get()) return

                val self = this
                scope.launch(ioDispatcher) {
                    processDownloadCompleteSignal(
                        completedFlag = completedFlag,
                        queryStatus = {
                            queryDownloadCompletion(
                                downloadManager = downloadManager,
                                downloadId = downloadId,
                                scheme = scheme,
                                filename = filename,
                                mimeType = mimeType,
                            )
                        },
                        onUnregister = {
                            if (activeReceivers.remove(self)) {
                                try {
                                    context.unregisterReceiver(self)
                                } catch (_: Throwable) {
                                }
                            }
                        },
                        onTerminal = { event ->
                            val openAfterDownloading = if (event.success && event.contentUriString != null) {
                                resolveOpenAfterDownloading(dependencies.downloadPreferences)
                            } else {
                                false
                            }
                            withContext(mainDispatcher) {
                                if (openAfterDownloading && event.contentUriString != null) {
                                    openDownloadedContentUri(event.contentUriString, mimeType)
                                }
                                callbacks.onDownloadCompleted(event)
                            }
                        },
                    )
                }
            }
        }
        activeReceivers.add(receiver)
        try {
            ContextCompat.registerReceiver(
                context,
                receiver,
                IntentFilter(DownloadManager.ACTION_DOWNLOAD_COMPLETE),
                ContextCompat.RECEIVER_EXPORTED,
            )
        } catch (t: Throwable) {
            activeReceivers.remove(receiver)
            throw t
        }
    }

    private fun queryDownloadCompletion(
        downloadManager: DownloadManager,
        downloadId: Long,
        scheme: DownloadScheme,
        filename: String,
        mimeType: String,
    ): DownloadQueryOutcome {
        var observedStatus: Int? = null
        var queryFailureMessage: String? = null
        var queryFailed = false
        runCatching {
            val query = DownloadManager.Query().setFilterById(downloadId)
            downloadManager.query(query)?.use { cursor ->
                if (cursor.moveToFirst()) {
                    val statusIdx = cursor.getColumnIndex(DownloadManager.COLUMN_STATUS)
                    observedStatus = if (statusIdx >= 0) {
                        cursor.getInt(statusIdx)
                    } else {
                        DownloadManager.STATUS_FAILED
                    }
                }
            }
        }.onFailure { error ->
            queryFailed = true
            queryFailureMessage = error.message
        }

        if (queryFailed) {
            return DownloadQueryOutcome(
                status = DownloadQueryStatus.FAILED,
                event = DownloadCompletionEvent(
                    scheme = scheme,
                    filename = filename,
                    mimeType = mimeType,
                    contentUriString = null,
                    downloadManagerId = downloadId,
                    success = false,
                    errorMessage = queryFailureMessage,
                ),
            )
        }

        val status = observedStatus ?: return DownloadQueryOutcome(
            status = DownloadQueryStatus.MISSING,
            event = DownloadCompletionEvent(
                scheme = scheme,
                filename = filename,
                mimeType = mimeType,
                contentUriString = null,
                downloadManagerId = downloadId,
                success = false,
                errorMessage = "Download cancelled or missing",
            ),
        )

        if (status == DownloadManager.STATUS_PENDING ||
            status == DownloadManager.STATUS_RUNNING ||
            status == DownloadManager.STATUS_PAUSED
        ) {
            return DownloadQueryOutcome(DownloadQueryStatus.IN_PROGRESS, null)
        }

        val success = status == DownloadManager.STATUS_SUCCESSFUL
        val uri = if (success) {
            runCatching { downloadManager.getUriForDownloadedFile(downloadId) }.getOrNull()
        } else {
            null
        }
        return DownloadQueryOutcome(
            status = if (success) DownloadQueryStatus.SUCCESSFUL else DownloadQueryStatus.FAILED,
            event = DownloadCompletionEvent(
                scheme = scheme,
                filename = filename,
                mimeType = mimeType,
                contentUriString = uri?.toString(),
                downloadManagerId = downloadId,
                success = success,
                errorMessage = if (success) null else "Download failed with status $status",
            ),
        )
    }

    private fun resolveMimeType(filename: String, rawMimeType: String?): String {
        val candidate = rawMimeType?.trim().orEmpty()
        if (candidate.isNotEmpty() && !candidate.equals(DEFAULT_MIME_TYPE, ignoreCase = true)) {
            return candidate
        }
        val ext = filename.substringAfterLast('.', "").lowercase()
        val inferred = if (ext.isNotEmpty()) {
            mimeExtensionLookup(ext)
        } else {
            null
        }
        return inferred?.takeIf { it.isNotBlank() } ?: DEFAULT_MIME_TYPE
    }

    private fun notifySavedAndMaybeOpen(
        filename: String,
        mimeType: String,
        uriString: String,
        openAfter: Boolean,
    ) {
        val notifier = blobSavedNotifier
        if (notifier != null) {
            notifier(filename, mimeType, uriString)
            if (openAfter) {
                openDownloadedContentUri(uriString, mimeType)
            }
            return
        }
        val contentUri = uriString.toUri()
        val autoOpenIntent = buildViewIntent(contentUri, mimeType)
        dependencies.notificationHelper.notifyBlobSaved(
            filename = filename,
            mimeType = mimeType,
            contentUri = contentUri,
            autoOpenIntent = autoOpenIntent,
        )
        if (openAfter) {
            val opener = contentUriOpener
            if (opener != null) {
                opener(uriString, mimeType)
            } else {
                launchViewIntent(autoOpenIntent)
            }
        }
    }

    private fun openDownloadedContentUri(contentUriString: String, mimeType: String) {
        val opener = contentUriOpener
        if (opener != null) {
            opener(contentUriString, mimeType)
            return
        }
        launchViewIntent(buildViewIntent(contentUriString.toUri(), mimeType))
    }

    private fun buildViewIntent(contentUri: Uri, mimeType: String): Intent =
        Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(contentUri, mimeType)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }

    private fun launchViewIntent(intent: Intent) {
        try {
            appContext?.startActivity(intent)
        } catch (_: Throwable) {
        }
    }

    internal companion object {
        private const val SCHEME_BLOB_PREFIX: String = "blob:"
        private const val SCHEME_DATA_PREFIX: String = "data:"
        private const val SCHEME_HTTP_PREFIX: String = "http:"
        private const val SCHEME_HTTPS_PREFIX: String = "https:"
        private const val DEFAULT_MIME_TYPE: String = "application/octet-stream"
        private const val DEFAULT_DOWNLOAD_FILENAME: String = "download"
        private const val PROXIED_DOWNLOADS_DIR: String = "proxied_downloads"
        private val ALLOWED_CLIENT_HINT_HEADERS: Set<String> = setOf(
            "Sec-CH-UA",
            "Sec-CH-UA-Mobile",
            "Sec-CH-UA-Platform",
        )
        private val HEADER_CONTROL_CHAR_REGEX: Regex = Regex("[\\u0000-\\u001F\\u007F-\\u009F]+")
        private val URL_CONTROL_CHAR_REGEX: Regex = Regex("[\\r\\n\\u0000]+")

        internal fun sanitizeDownloadReferer(pageUrl: String?, downloadUrl: String): String? {
            val cleanPage = pageUrl?.replace(URL_CONTROL_CHAR_REGEX, "")?.trim()?.takeIf { it.isNotEmpty() }
                ?: return null
            val cleanDownload = downloadUrl.replace(URL_CONTROL_CHAR_REGEX, "").trim().takeIf { it.isNotEmpty() }
                ?: return null
            val pageHttpUrl = cleanPage.toHttpUrlOrNull() ?: return null
            val downloadHttpUrl = cleanDownload.toHttpUrlOrNull() ?: return null
            if (pageHttpUrl.isHttps && !downloadHttpUrl.isHttps) {
                return null
            }
            return pageHttpUrl.newBuilder()
                .username("")
                .password("")
                .fragment(null)
                .build()
                .toString()
                .replace(URL_CONTROL_CHAR_REGEX, "")
                .takeIf { it.isNotEmpty() }
        }

        internal fun buildDownloadRequestHeaders(
            request: DownloadRequest,
            fallbackUserAgent: String?,
        ): Map<String, String> = buildMap {
            val cookie = sanitizeHeaderValue(request.referrerCookie)
            if (cookie.isNotEmpty()) {
                put("Cookie", cookie)
            }
            val userAgent = sanitizeHeaderValue(request.userAgent)
                .ifEmpty { sanitizeHeaderValue(fallbackUserAgent) }
            if (userAgent.isNotEmpty()) {
                put("User-Agent", userAgent)
            }
            val referer = sanitizeDownloadReferer(
                pageUrl = request.referrerUrl,
                downloadUrl = request.url,
            )
            if (referer != null) {
                put("Referer", referer)
            }
            for (headerName in ALLOWED_CLIENT_HINT_HEADERS) {
                val value = sanitizeHeaderValue(request.clientHintHeaders[headerName])
                if (value.isNotEmpty()) {
                    put(headerName, value)
                }
            }
        }

        private fun sanitizeHeaderValue(raw: String?): String =
            raw?.replace(HEADER_CONTROL_CHAR_REGEX, " ")?.trim().orEmpty()

        internal suspend fun resolveOpenAfterDownloading(
            preferences: WebDownloadPreferenceProvider,
        ): Boolean = runCancellableCatching {
            preferences.isOpenAfterDownloading()
        }.getOrDefault(true)

        internal suspend fun processDownloadCompleteSignal(
            completedFlag: AtomicBoolean,
            queryStatus: () -> DownloadQueryOutcome,
            onUnregister: () -> Unit,
            onTerminal: suspend (DownloadCompletionEvent) -> Unit,
        ) {
            if (completedFlag.get()) return
            val outcome = queryStatus()
            if (outcome.status == DownloadQueryStatus.IN_PROGRESS) {
                return
            }
            if (completedFlag.compareAndSet(false, true)) {
                onUnregister()
                outcome.event?.let { onTerminal(it) }
            }
        }
    }
}
