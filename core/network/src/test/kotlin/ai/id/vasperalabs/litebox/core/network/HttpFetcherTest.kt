package ai.id.vasperalabs.litebox.core.network

import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class HttpFetcherTest {
    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    @Test
    fun fetchBytes_forceNetworkAndCustomUserAgent_setsHeadersAndReturnsFinalUrl() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val cacheDir = tempFolder.newFolder("okhttp-cache")
        var observedCacheControl: String? = null
        var observedUserAgent: String? = null

        val clientWithoutCache = NetworkClientProvider.createClient()
        assertNull(clientWithoutCache.cache)

        val client = NetworkClientProvider.createClient(cacheDir)
            .newBuilder()
            .addInterceptor(
                Interceptor { chain ->
                    val request = chain.request()
                    observedCacheControl = request.header("Cache-Control")
                    observedUserAgent = request.header("User-Agent")
                    val redirectedRequest = request.newBuilder()
                        .url("https://cdn.example.org/final-resource.json")
                        .build()
                    Response.Builder()
                        .request(redirectedRequest)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body("""{"ok":true}""".toResponseBody("application/json".toMediaType()))
                        .build()
                },
            )
            .build()

        assertNotNull(client.cache)
        assertEquals(File(cacheDir, "http_cache"), client.cache?.directory)

        val fetcher = OkHttpFetcher(client = client, ioDispatcher = dispatcher)
        val result = fetcher.fetchBytes(
            url = "https://example.org/initial",
            forceNetwork = true,
            userAgent = "LiteBoxTest/1.0",
        )

        assertTrue(result.isSuccess)
        val fetchResult = result.getOrThrow()
        assertEquals("no-cache", observedCacheControl)
        assertEquals("LiteBoxTest/1.0", observedUserAgent)
        assertEquals(200, fetchResult.statusCode)
        assertEquals("https://cdn.example.org/final-resource.json", fetchResult.finalUrl)
        assertEquals("application/json; charset=utf-8", fetchResult.contentType)
        assertEquals("""{"ok":true}""", fetchResult.bodyBytes.toString(Charsets.UTF_8))
    }

    @Test
    fun fetchBytes_responseExceedsMaxBytes_failsWithoutOom() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val payload = ByteArray(1024) { (it % 127).toByte() }

        val knownLengthClient = NetworkClientProvider.createClient()
            .newBuilder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(payload.toResponseBody("application/octet-stream".toMediaType()))
                    .build()
            }
            .build()

        val unknownLengthClient = NetworkClientProvider.createClient()
            .newBuilder()
            .addInterceptor { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(streamingBodyWithoutLength(payload))
                    .build()
            }
            .build()

        val knownResult = OkHttpFetcher(knownLengthClient, dispatcher)
            .fetchBytes("https://example.org/known.bin", maxBytes = 128L)
        assertTrue(knownResult.isFailure)

        val unknownResult = OkHttpFetcher(unknownLengthClient, dispatcher)
            .fetchBytes("https://example.org/stream.bin", maxBytes = 128L)
        assertTrue(unknownResult.isFailure)
    }

    @Test
    fun downloadToFile_successAndOversizedFailure_writesOrCleansPartialFile() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val smallPayload = "font-binary-payload".toByteArray(Charsets.UTF_8)
        val largePayload = ByteArray(1024) { 0x42 }

        val client = NetworkClientProvider.createClient()
            .newBuilder()
            .addInterceptor { chain ->
                val request = chain.request()
                when (request.url.encodedPath) {
                    "/ok.bin" -> Response.Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(smallPayload.toResponseBody("application/octet-stream".toMediaType()))
                        .build()

                    "/oversized-stream.bin" -> Response.Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(streamingBodyWithoutLength(largePayload))
                        .build()

                    else -> Response.Builder()
                        .request(request)
                        .protocol(Protocol.HTTP_1_1)
                        .code(404)
                        .message("Not Found")
                        .body("missing".toResponseBody("text/plain".toMediaType()))
                        .build()
                }
            }
            .build()

        val fetcher = OkHttpFetcher(client = client, ioDispatcher = dispatcher)
        val workDir = tempFolder.newFolder("downloads")

        val okFile = File(workDir, "ok.tmp")
        val okResult = fetcher.downloadToFile(
            url = "https://example.org/ok.bin",
            targetFile = okFile,
            maxBytes = 128L,
        )
        assertTrue(okResult.isSuccess)
        assertEquals(200, okResult.getOrThrow())
        assertArrayEquals(smallPayload, okFile.readBytes())

        val oversizedFile = File(workDir, "oversized.tmp")
        val oversizedResult = fetcher.downloadToFile(
            url = "https://example.org/oversized-stream.bin",
            targetFile = oversizedFile,
            maxBytes = 128L,
        )
        assertTrue(oversizedResult.isFailure)
        assertFalse(oversizedFile.exists())

        val missingFile = File(workDir, "missing.tmp")
        val missingResult = fetcher.downloadToFile(
            url = "https://example.org/missing.bin",
            targetFile = missingFile,
            maxBytes = 128L,
        )
        assertTrue(missingResult.isFailure)
        assertFalse(missingFile.exists())
    }

    @Test
    fun createClient_withDefaultUserAgentProvider_setsSanitizedHeaderOnlyWhenAbsent() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val observedUserAgents = mutableListOf<String?>()
        val client = NetworkClientProvider.createClient(
            defaultUserAgentProvider = { "  Mozilla/5.0 Chrome/160\r\nX-Injected: 1  " },
        )
            .newBuilder()
            .addInterceptor { chain ->
                val request = chain.request()
                observedUserAgents += request.header("User-Agent")
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("ok".toResponseBody("text/plain".toMediaType()))
                    .build()
            }
            .build()

        val fetcher = OkHttpFetcher(client = client, ioDispatcher = dispatcher)
        assertTrue(fetcher.fetchBytes(url = "https://example.org/default", userAgent = null).isSuccess)
        assertTrue(fetcher.fetchBytes(url = "https://example.org/explicit", userAgent = "ExplicitAgent/2.0").isSuccess)

        assertEquals(
            listOf("Mozilla/5.0 Chrome/160 X-Injected: 1", "ExplicitAgent/2.0"),
            observedUserAgents,
        )
    }

    @Test
    fun createClient_withThrowingDefaultUserAgentProvider_proceedsWithoutCrashing() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var observedUserAgent: String? = "sentinel"
        val client = NetworkClientProvider.createClient(
            defaultUserAgentProvider = { throw IllegalStateException("provider failed") },
        )
            .newBuilder()
            .addInterceptor { chain ->
                val request = chain.request()
                observedUserAgent = request.header("User-Agent")
                Response.Builder()
                    .request(request)
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body("ok".toResponseBody("text/plain".toMediaType()))
                    .build()
            }
            .build()

        val fetcher = OkHttpFetcher(client = client, ioDispatcher = dispatcher)
        val result = fetcher.fetchBytes(url = "https://example.org/fallback")

        assertTrue(result.isSuccess)
        assertEquals(200, result.getOrThrow().statusCode)
        assertNull(observedUserAgent)
    }

    private fun streamingBodyWithoutLength(bytes: ByteArray): ResponseBody = object : ResponseBody() {
        override fun contentType() = "application/octet-stream".toMediaType()
        override fun contentLength(): Long = -1L
        override fun source(): BufferedSource = Buffer().write(bytes)
    }
}
