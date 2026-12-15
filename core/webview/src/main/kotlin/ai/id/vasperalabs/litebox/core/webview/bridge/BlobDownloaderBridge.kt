package ai.id.vasperalabs.litebox.core.webview.bridge

import android.content.ContentValues
import android.content.Context
import android.net.Uri
import android.os.Environment
import android.provider.MediaStore
import android.webkit.JavascriptInterface
import ai.id.vasperalabs.litebox.core.rustbridge.RustCoreBridge
import ai.id.vasperalabs.litebox.core.webview.ActiveDownloadLeaseRegistry
import ai.id.vasperalabs.litebox.core.webview.DataUriDecoder
import ai.id.vasperalabs.litebox.core.webview.DecodedDataUri
import ai.id.vasperalabs.litebox.core.webview.DownloadCompletionEvent
import ai.id.vasperalabs.litebox.core.webview.DownloadScheme
import ai.id.vasperalabs.litebox.core.webview.IncognitoDataCleaner
import ai.id.vasperalabs.litebox.core.webview.NoOpActiveDownloadLeaseRegistry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.io.OutputStream
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.concurrent.Semaphore
import kotlin.coroutines.coroutineContext

/** Writes decoded `blob:`/`data:` payloads into Android `Downloads` storage and returns a content URI string. */
interface BlobMediaStoreWriter {
    /** Persists [decoded] to Downloads storage and returns the resulting content URI string on success. */
    suspend fun writeToDownloads(decoded: DecodedDataUri): Result<String>

    /**
     * Streams [sourceFile] into Downloads storage as [filename] with [mimeType] and returns
     * the resulting content URI string on success.
     */
    suspend fun writeFileToDownloads(
        sourceFile: File,
        filename: String,
        mimeType: String,
    ): Result<String> {
        val decoded = try {
            DecodedDataUri(
                bytes = sourceFile.readBytes(),
                mimeType = mimeType,
                suggestedFilename = filename,
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            return Result.failure(t)
        }
        return writeToDownloads(decoded)
    }
}

/** [BlobMediaStoreWriter] backed by [MediaStore.Downloads] using pending-row atomic visibility. */
class AndroidBlobMediaStoreWriter(
    private val context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : BlobMediaStoreWriter {
    override suspend fun writeToDownloads(decoded: DecodedDataUri): Result<String> = withContext(ioDispatcher) {
        writeStreamToDownloads(
            filename = decoded.suggestedFilename,
            mimeType = decoded.mimeType,
        ) { output ->
            output.write(decoded.bytes)
        }
    }

    override suspend fun writeFileToDownloads(
        sourceFile: File,
        filename: String,
        mimeType: String,
    ): Result<String> = withContext(ioDispatcher) {
        if (!sourceFile.isFile) {
            return@withContext Result.failure(
                FileNotFoundException("Source file does not exist: ${sourceFile.name}"),
            )
        }
        writeStreamToDownloads(
            filename = filename,
            mimeType = mimeType,
        ) { output ->
            val buffer = ByteArray(STREAM_BUFFER_SIZE)
            sourceFile.inputStream().use { input ->
                while (true) {
                    coroutineContext.ensureActive()
                    val read = input.read(buffer)
                    if (read == -1) break
                    output.write(buffer, 0, read)
                }
            }
        }
    }

    private suspend fun writeStreamToDownloads(
        filename: String,
        mimeType: String,
        writeBody: suspend (OutputStream) -> Unit,
    ): Result<String> {
        val resolver = (context.applicationContext ?: context).contentResolver
        val pendingValues = ContentValues().apply {
            put(MediaStore.Downloads.DISPLAY_NAME, filename)
            put(MediaStore.Downloads.MIME_TYPE, mimeType)
            put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS)
            put(MediaStore.Downloads.IS_PENDING, 1)
        }
        var insertedUri: Uri? = null
        return try {
            val uri = resolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, pendingValues)
                ?: return Result.failure(IOException("Failed to insert MediaStore.Downloads entry"))
            insertedUri = uri

            val stream = resolver.openOutputStream(uri)
                ?: throw IOException("Unable to open MediaStore output stream for $uri")
            stream.use { output ->
                writeBody(output)
                output.flush()
            }
            val completedValues = ContentValues().apply {
                put(MediaStore.Downloads.IS_PENDING, 0)
            }
            val updatedRows = resolver.update(uri, completedValues, null, null)
            if (updatedRows <= 0) {
                try {
                    resolver.delete(uri, null, null)
                } catch (_: Throwable) {
                }
                return Result.failure(
                    IOException("Failed to publish MediaStore.Downloads entry $uri"),
                )
            }
            Result.success(uri.toString())
        } catch (ce: CancellationException) {
            insertedUri?.let { uri ->
                try {
                    resolver.delete(uri, null, null)
                } catch (_: Throwable) {
                }
            }
            throw ce
        } catch (t: Throwable) {
            insertedUri?.let { uri ->
                try {
                    resolver.delete(uri, null, null)
                } catch (_: Throwable) {
                }
            }
            Result.failure(t)
        }
    }

    private companion object {
        const val STREAM_BUFFER_SIZE = 8 * 1024
    }
}

/**
 * `@JavascriptInterface` bridge registered as `"blobdownloader"` on `CoreWebView`.
 *
 * Validates `blob:` URLs, decodes `data:` URI payloads off Chromium's JS thread via [DataUriDecoder],
 * persists files through [BlobMediaStoreWriter], and delivers results on [mainDispatcher].
 */
class BlobDownloaderBridge(
    private val scope: CoroutineScope,
    private val mediaStoreWriter: BlobMediaStoreWriter,
    private val sanitizeFilename: (String) -> String = RustCoreBridge::sanitizeFilename,
    private val clock: () -> Long = System::currentTimeMillis,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val onBlobSaved: (filename: String, mimeType: String, contentUriString: String) -> Unit = { _, _, _ -> },
    private val onCompleted: (DownloadCompletionEvent) -> Unit = {},
    private val isEphemeralIncognito: Boolean = false,
    private val isEphemeralContainer: Boolean = isEphemeralIncognito,
    val ephemeralSubDirSegments: List<String> = IncognitoDataCleaner.INCOGNITO_DOWNLOADS_SUBDIR_SEGMENTS,
    private val activeDownloadLeases: ActiveDownloadLeaseRegistry = NoOpActiveDownloadLeaseRegistry,
) {
    private val effectiveEphemeral: Boolean = isEphemeralIncognito || isEphemeralContainer
    private val secureRandom = SecureRandom()
    private val tokenLock = Any()
    private val pendingTokens = LinkedHashMap<String, AuthorizedBlobEntry>()
    private val decodeSemaphore = Semaphore(MAX_CONCURRENT_DECODES)

    private data class AuthorizedBlobEntry(
        val blobUrl: String,
        val createdAtMs: Long,
    )

    /**
     * Registers a single-use CSPRNG nonce bound to normalized [blobUrl] with a 60s TTL and
     * bounded pending table (evicting oldest beyond 16 entries), or returns `null` for invalid URLs.
     */
    fun registerAuthorizedBlobDownload(blobUrl: String): String? {
        val normalizedUrl = normalizeBlobUrl(blobUrl) ?: return null
        val tokenBytes = ByteArray(TOKEN_BYTES)
        secureRandom.nextBytes(tokenBytes)
        val token = Base64.getUrlEncoder().withoutPadding().encodeToString(tokenBytes)
        val nowMs = clock()
        synchronized(tokenLock) {
            pruneExpiredTokensLocked(nowMs)
            while (pendingTokens.size >= MAX_PENDING_TOKENS) {
                val oldestKey = pendingTokens.entries.firstOrNull()?.key ?: break
                pendingTokens.remove(oldestKey)
            }
            pendingTokens[token] = AuthorizedBlobEntry(
                blobUrl = normalizedUrl,
                createdAtMs = nowMs,
            )
        }
        return token
    }

    /** Rejects unauthenticated legacy 2-arg bridge calls without touching storage or callbacks. */
    @JavascriptInterface
    fun onReceiveBlobContents(url: String?, contentsBase64: String?) {
        return
    }

    /** Receives a tokenized `data:` URI exported by JS XHR for [url] and writes it asynchronously to Downloads. */
    @JavascriptInterface
    fun onReceiveBlobContents(url: String?, contentsBase64: String?, token: String?) {
        val normalizedUrl = normalizeBlobUrl(url) ?: return
        val rawToken = token?.trim()?.takeIf { it.isNotEmpty() } ?: return
        if (!consumeAuthorizedToken(normalizedUrl, rawToken)) {
            return
        }
        if (!decodeSemaphore.tryAcquire()) {
            return
        }
        var launched = false
        try {
            val job = scope.launch(ioDispatcher) {
                activeDownloadLeases.acquireLease().use {
                    val payload = contentsBase64
                    if (payload.isNullOrBlank()) {
                        emitFailure(
                            filename = "",
                            mimeType = DEFAULT_MIME_TYPE,
                            errorMessage = "Missing blob data URI payload",
                        )
                        return@use
                    }

                    val decoded = DataUriDecoder.decode(
                        dataUri = payload,
                        nowMs = clock(),
                        sanitizeFilename = sanitizeFilename,
                    ).getOrElse { error ->
                        emitFailure(
                            filename = "",
                            mimeType = DEFAULT_MIME_TYPE,
                            errorMessage = error.message ?: "Invalid blob data URI payload",
                        )
                        return@use
                    }

                    val writeResult = try {
                        mediaStoreWriter.writeToDownloads(decoded)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        Result.failure(t)
                    }

                    writeResult.fold(
                        onSuccess = { contentUriString ->
                            withContext(mainDispatcher) {
                                onBlobSaved(decoded.suggestedFilename, decoded.mimeType, contentUriString)
                                onCompleted(
                                    DownloadCompletionEvent(
                                        scheme = DownloadScheme.BLOB,
                                        filename = decoded.suggestedFilename,
                                        mimeType = decoded.mimeType,
                                        contentUriString = contentUriString,
                                        downloadManagerId = null,
                                        success = true,
                                        errorMessage = null,
                                        isEphemeralIncognito = effectiveEphemeral,
                                        isEphemeralContainer = effectiveEphemeral,
                                    ),
                                )
                            }
                        },
                        onFailure = { error ->
                            emitFailure(
                                filename = decoded.suggestedFilename,
                                mimeType = decoded.mimeType,
                                errorMessage = error.message ?: "Failed to save blob download",
                            )
                        },
                    )
                }
            }
            launched = true
            job.invokeOnCompletion { decodeSemaphore.release() }
        } finally {
            if (!launched) {
                decodeSemaphore.release()
            }
        }
    }

    private fun normalizeBlobUrl(rawUrl: String?): String? {
        if (rawUrl == null || rawUrl.any { it == '\r' || it == '\n' || it == '\u0000' }) {
            return null
        }
        val trimmed = rawUrl.trim()
        if (!trimmed.startsWith(BLOB_PREFIX, ignoreCase = true) || trimmed.length <= BLOB_PREFIX.length) {
            return null
        }
        return BLOB_PREFIX + trimmed.substring(BLOB_PREFIX.length)
    }

    private fun consumeAuthorizedToken(normalizedBlobUrl: String, candidateToken: String): Boolean {
        val nowMs = clock()
        val candidateBytes = candidateToken.toByteArray(Charsets.UTF_8)
        synchronized(tokenLock) {
            pruneExpiredTokensLocked(nowMs)
            var matchedKey: String? = null
            for (key in pendingTokens.keys) {
                if (MessageDigest.isEqual(key.toByteArray(Charsets.UTF_8), candidateBytes)) {
                    matchedKey = key
                }
            }
            val key = matchedKey ?: return false
            val entry = pendingTokens.remove(key) ?: return false
            if (nowMs - entry.createdAtMs > TOKEN_TTL_MS) {
                return false
            }
            return entry.blobUrl == normalizedBlobUrl
        }
    }

    private fun pruneExpiredTokensLocked(nowMs: Long) {
        val iterator = pendingTokens.entries.iterator()
        while (iterator.hasNext()) {
            val entry = iterator.next().value
            if (nowMs - entry.createdAtMs > TOKEN_TTL_MS) {
                iterator.remove()
            }
        }
    }

    private suspend fun emitFailure(
        filename: String,
        mimeType: String,
        errorMessage: String,
    ) {
        withContext(mainDispatcher) {
            onCompleted(
                DownloadCompletionEvent(
                    scheme = DownloadScheme.BLOB,
                    filename = filename,
                    mimeType = mimeType,
                    contentUriString = null,
                    downloadManagerId = null,
                    success = false,
                    errorMessage = errorMessage,
                    isEphemeralIncognito = effectiveEphemeral,
                    isEphemeralContainer = effectiveEphemeral,
                ),
            )
        }
    }

    private companion object {
        private const val BLOB_PREFIX: String = "blob:"
        private const val DEFAULT_MIME_TYPE: String = "application/octet-stream"
        private const val TOKEN_TTL_MS: Long = 60_000L
        private const val MAX_PENDING_TOKENS: Int = 16
        private const val TOKEN_BYTES: Int = 24
        private const val MAX_CONCURRENT_DECODES: Int = 2
    }
}
