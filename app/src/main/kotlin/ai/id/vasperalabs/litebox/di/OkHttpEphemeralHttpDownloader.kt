package ai.id.vasperalabs.litebox.di

import ai.id.vasperalabs.litebox.core.webview.EphemeralHttpDownloader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.CacheControl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.coroutines.coroutineContext

/**
 * Ephemeral [EphemeralHttpDownloader] backed by a redirect-controlled, cache-disabled [OkHttpClient].
 *
 * Writes into a sibling `.part` file and atomically replaces the pre-reserved [targetFile],
 * deleting both files on any error, size-cap breach, or coroutine cancellation.
 */
class OkHttpEphemeralHttpDownloader(
    okHttpClientProvider: () -> OkHttpClient,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : EphemeralHttpDownloader {
    constructor(
        okHttpClient: OkHttpClient,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    ) : this(
        okHttpClientProvider = { okHttpClient },
        ioDispatcher = ioDispatcher,
    )

    private val client: OkHttpClient by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        okHttpClientProvider().newBuilder()
            .followRedirects(false)
            .followSslRedirects(false)
            .cache(null)
            .build()
    }

    override suspend fun downloadToFile(
        url: String,
        headers: Map<String, String>,
        targetFile: File,
        maxBytes: Long,
    ): Result<Unit> = withContext(ioDispatcher) {
        val partFile = File(targetFile.parentFile, "${targetFile.name}.part")
        try {
            require(maxBytes >= 0L) { "maxBytes must be non-negative: $maxBytes" }
            val targetPath = targetFile.toPath()
            val partPath = partFile.toPath()
            require(!Files.isSymbolicLink(targetPath)) {
                "Refusing to write through symbolic link target: $targetFile"
            }
            require(!Files.isSymbolicLink(partPath)) {
                "Refusing to write through symbolic link part file: $partFile"
            }

            val initialUrl = url.trim().toHttpUrlOrNull()
                ?: throw IllegalArgumentException("Only HTTP(S) URLs are supported for ephemeral download")
            if (!initialUrl.scheme.equals("http", ignoreCase = true) &&
                !initialUrl.scheme.equals("https", ignoreCase = true)
            ) {
                throw IllegalArgumentException("Unsupported URL scheme: ${initialUrl.scheme}")
            }

            val activeHeaders = sanitizeHeaders(headers)
            val initialHost = initialUrl.host
            var currentUrl = initialUrl
            var redirectCount = 0

            while (true) {
                coroutineContext.ensureActive()
                val request = Request.Builder()
                    .url(currentUrl)
                    .apply {
                        for ((name, value) in activeHeaders) {
                            header(name, value)
                        }
                    }
                    .cacheControl(NO_STORE_FORCE_NETWORK)
                    .build()

                val call = client.newCall(request)
                val callCompleted = AtomicBoolean(false)
                // Watchdog uses Unconfined+UNDISPATCHED so cancellation calls call.cancel() immediately while ioDispatcher blocks.
                val cancelWatcher = CoroutineScope(coroutineContext).launch(
                    context = Dispatchers.Unconfined,
                    start = CoroutineStart.UNDISPATCHED,
                ) {
                    try {
                        awaitCancellation()
                    } finally {
                        if (!callCompleted.get()) {
                            call.cancel()
                        }
                    }
                }
                var nextRedirectUrl: okhttp3.HttpUrl? = null
                try {
                    call.execute().use { response ->
                        if (response.code in REDIRECT_STATUS_CODES) {
                            redirectCount++
                            if (redirectCount > MAX_REDIRECTS) {
                                throw IOException("Too many redirects (>$MAX_REDIRECTS)")
                            }
                            val location = response.header("Location")?.trim()
                                ?.takeIf { it.isNotEmpty() }
                                ?: throw IOException("Redirect ${response.code} missing Location header")
                            val resolvedUrl = currentUrl.resolve(location)
                                ?: throw IOException("Invalid or non-HTTP(S) redirect target")
                            if (!resolvedUrl.host.equals(initialHost, ignoreCase = true)) {
                                removeHeaderCaseInsensitive(activeHeaders, "Cookie")
                            }
                            if (currentUrl.isHttps && !resolvedUrl.isHttps) {
                                removeHeaderCaseInsensitive(activeHeaders, "Cookie")
                                removeHeaderCaseInsensitive(activeHeaders, "Referer")
                            }
                            nextRedirectUrl = resolvedUrl
                        } else {
                            if (!response.isSuccessful) {
                                throw IOException("HTTP ${response.code} downloading ephemeral file")
                            }
                            val body = response.body
                            val contentLength = body.contentLength()
                            if (contentLength > maxBytes) {
                                throw IOException("Response Content-Length $contentLength exceeds maxBytes=$maxBytes")
                            }
                            targetFile.parentFile?.mkdirs()
                            streamBoundedToFile(body = body, partFile = partFile, maxBytes = maxBytes)
                            Files.move(partPath, targetPath, StandardCopyOption.REPLACE_EXISTING)
                        }
                    }
                } finally {
                    callCompleted.set(true)
                    cancelWatcher.cancel()
                }

                val redirectTarget = nextRedirectUrl
                if (redirectTarget != null) {
                    currentUrl = redirectTarget
                } else {
                    break
                }
            }
            Result.success(Unit)
        } catch (ce: CancellationException) {
            cleanupTempAndTarget(partFile, targetFile)
            throw ce
        } catch (t: Throwable) {
            cleanupTempAndTarget(partFile, targetFile)
            coroutineContext.ensureActive()
            Result.failure(t)
        }
    }

    private suspend fun streamBoundedToFile(
        body: ResponseBody,
        partFile: File,
        maxBytes: Long,
    ) {
        val buffer = ByteArray(BUFFER_SIZE)
        var total = 0L
        body.byteStream().use { input ->
            FileOutputStream(partFile, false).use { output ->
                while (true) {
                    coroutineContext.ensureActive()
                    val read = input.read(buffer)
                    if (read == -1) break
                    total += read
                    if (total > maxBytes) {
                        throw IOException("Ephemeral download exceeded maxBytes=$maxBytes")
                    }
                    output.write(buffer, 0, read)
                }
                output.flush()
            }
        }
    }

    private fun sanitizeHeaders(raw: Map<String, String>): LinkedHashMap<String, String> {
        val result = LinkedHashMap<String, String>(raw.size)
        for ((name, value) in raw) {
            val cleanName = name.replace(CONTROL_CHARS_REGEX, "").trim()
            val cleanValue = value.replace(CONTROL_CHARS_REGEX, " ").trim()
            if (cleanName.isNotEmpty() && cleanValue.isNotEmpty()) {
                result[cleanName] = cleanValue
            }
        }
        return result
    }

    private fun removeHeaderCaseInsensitive(headers: MutableMap<String, String>, targetName: String) {
        val iterator = headers.keys.iterator()
        while (iterator.hasNext()) {
            if (iterator.next().equals(targetName, ignoreCase = true)) {
                iterator.remove()
            }
        }
    }

    private fun cleanupTempAndTarget(partFile: File, targetFile: File) {
        try {
            Files.deleteIfExists(partFile.toPath())
        } catch (_: Throwable) {
        }
        try {
            Files.deleteIfExists(targetFile.toPath())
        } catch (_: Throwable) {
        }
    }

    private companion object {
        const val MAX_REDIRECTS = 5
        const val BUFFER_SIZE = 8 * 1024
        val REDIRECT_STATUS_CODES = setOf(301, 302, 303, 307, 308)
        val CONTROL_CHARS_REGEX = Regex("[\\r\\n\\u0000]")
        val NO_STORE_FORCE_NETWORK: CacheControl = CacheControl.Builder()
            .noCache()
            .noStore()
            .build()
    }
}
