package ai.id.vasperalabs.litebox.core.network

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import okhttp3.CacheControl
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.ResponseBody
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import kotlin.coroutines.coroutineContext

/** Result of an HTTP GET byte fetch, capturing final post-redirect URL and status code. */
data class HttpFetchResult(
    val statusCode: Int,
    val finalUrl: String,
    val bodyBytes: ByteArray,
    val contentType: String?,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is HttpFetchResult) return false
        return statusCode == other.statusCode &&
            finalUrl == other.finalUrl &&
            bodyBytes.contentEquals(other.bodyBytes) &&
            contentType == other.contentType
    }

    override fun hashCode(): Int {
        var result = statusCode
        result = 31 * result + finalUrl.hashCode()
        result = 31 * result + bodyBytes.contentHashCode()
        result = 31 * result + (contentType?.hashCode() ?: 0)
        return result
    }
}

/** Abstraction for bounded HTTP byte fetches and streaming file downloads. */
interface HttpFetcher {
    /** Fetches [url] into memory up to [maxBytes], optionally bypassing cache or overriding `User-Agent`. */
    suspend fun fetchBytes(
        url: String,
        forceNetwork: Boolean = false,
        userAgent: String? = null,
        maxBytes: Long = DEFAULT_MAX_BYTES,
    ): Result<HttpFetchResult>

    /** Streams a successful HTTP response from [url] into [targetFile] up to [maxBytes], returning the HTTP status code. */
    suspend fun downloadToFile(
        url: String,
        targetFile: File,
        maxBytes: Long = DEFAULT_ASSET_MAX_BYTES,
    ): Result<Int>

    companion object {
        /** Default in-memory payload cap (`32 MiB`) for feeds, host lists, and JSON configs. */
        const val DEFAULT_MAX_BYTES: Long = 32L * 1024L * 1024L

        /** Default file download cap (`16 MiB`) for downloadable fonts and assets. */
        const val DEFAULT_ASSET_MAX_BYTES: Long = 16L * 1024L * 1024L
    }
}

/** [HttpFetcher] backed by [OkHttpClient] with strict streaming byte limits. */
class OkHttpFetcher(
    clientProvider: () -> OkHttpClient,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : HttpFetcher {
    constructor(
        client: OkHttpClient,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    ) : this(
        clientProvider = { client },
        ioDispatcher = ioDispatcher,
    )

    private val client: OkHttpClient by lazy(LazyThreadSafetyMode.SYNCHRONIZED, clientProvider)
    override suspend fun fetchBytes(
        url: String,
        forceNetwork: Boolean,
        userAgent: String?,
        maxBytes: Long,
    ): Result<HttpFetchResult> = withContext(ioDispatcher) {
        runCancellableCatching {
            require(maxBytes >= 0L) { "maxBytes must be non-negative: $maxBytes" }
            val request = buildRequest(url = url, forceNetwork = forceNetwork, userAgent = userAgent)
            client.newCall(request).execute().use { response ->
                val body = response.body
                val bytes = readBoundedBytes(body = body, maxBytes = maxBytes)
                HttpFetchResult(
                    statusCode = response.code,
                    finalUrl = response.request.url.toString(),
                    bodyBytes = bytes,
                    contentType = body.contentType()?.toString(),
                )
            }
        }
    }

    override suspend fun downloadToFile(
        url: String,
        targetFile: File,
        maxBytes: Long,
    ): Result<Int> = withContext(ioDispatcher) {
        runCancellableCatching {
            require(maxBytes >= 0L) { "maxBytes must be non-negative: $maxBytes" }
            val request = buildRequest(url = url, forceNetwork = false, userAgent = null)
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException("HTTP ${response.code} downloading $url")
                }
                val body = response.body
                val contentLength = body.contentLength()
                if (contentLength > maxBytes) {
                    throw IOException("Response Content-Length $contentLength exceeds maxBytes=$maxBytes")
                }
                targetFile.parentFile?.mkdirs()
                try {
                    streamBoundedToFile(body = body, targetFile = targetFile, maxBytes = maxBytes)
                } catch (t: Throwable) {
                    if (targetFile.exists()) {
                        targetFile.delete()
                    }
                    throw t
                }
                response.code
            }
        }
    }

    private fun buildRequest(
        url: String,
        forceNetwork: Boolean,
        userAgent: String?,
    ): Request = Request.Builder()
        .url(url)
        .apply {
            if (forceNetwork) {
                cacheControl(CacheControl.FORCE_NETWORK)
            }
            if (!userAgent.isNullOrBlank()) {
                header("User-Agent", userAgent)
            }
        }
        .build()

    private suspend fun readBoundedBytes(body: ResponseBody, maxBytes: Long): ByteArray {
        val contentLength = body.contentLength()
        if (contentLength > maxBytes) {
            throw IOException("Response Content-Length $contentLength exceeds maxBytes=$maxBytes")
        }
        val initialCapacity = if (contentLength in 1L..65_536L) contentLength.toInt() else BUFFER_SIZE
        val output = ByteArrayOutputStream(initialCapacity)
        val buffer = ByteArray(BUFFER_SIZE)
        var total = 0L
        body.byteStream().use { input ->
            while (true) {
                coroutineContext.ensureActive()
                val read = input.read(buffer)
                if (read == -1) break
                total += read
                if (total > maxBytes) {
                    throw IOException("Response body exceeded maxBytes=$maxBytes")
                }
                output.write(buffer, 0, read)
            }
        }
        return output.toByteArray()
    }

    private suspend fun streamBoundedToFile(
        body: ResponseBody,
        targetFile: File,
        maxBytes: Long,
    ) {
        val buffer = ByteArray(BUFFER_SIZE)
        var total = 0L
        body.byteStream().use { input ->
            FileOutputStream(targetFile).use { output ->
                while (true) {
                    coroutineContext.ensureActive()
                    val read = input.read(buffer)
                    if (read == -1) break
                    total += read
                    if (total > maxBytes) {
                        throw IOException("Download body exceeded maxBytes=$maxBytes")
                    }
                    output.write(buffer, 0, read)
                }
                output.flush()
            }
        }
    }

    private inline fun <T> runCancellableCatching(block: () -> T): Result<T> = try {
        Result.success(block())
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        Result.failure(e)
    }

    private companion object {
        const val BUFFER_SIZE = 8 * 1024
    }
}
