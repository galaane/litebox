package ai.id.vasperalabs.litebox.di

import ai.id.vasperalabs.litebox.core.model.ProxyScheme
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.model.SandboxProxyConfig
import ai.id.vasperalabs.litebox.core.network.DynamicSandboxProxySelector
import ai.id.vasperalabs.litebox.core.network.NetworkClientProvider
import ai.id.vasperalabs.litebox.routing.ProxyApplyOutcome
import ai.id.vasperalabs.litebox.routing.SandboxProxyController
import ai.id.vasperalabs.litebox.routing.WebViewProxyAdapter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.nio.file.Files
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class OkHttpEphemeralHttpDownloaderTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var serverSocket: ServerSocket
    private var port: Int = 0
    private val capturedHeaders = CopyOnWriteArrayList<Map<String, String>>()
    private val executor = Executors.newCachedThreadPool()

    @Volatile
    private var routeHandler: (pathAndQuery: String, headers: Map<String, String>) -> TestHttpResponse =
        { _, _ -> TestHttpResponse(404, emptyMap(), "Not Found".toByteArray()) }

    private data class TestHttpResponse(
        val statusCode: Int,
        val headers: Map<String, String> = emptyMap(),
        val body: ByteArray = ByteArray(0),
        val streamWriter: ((OutputStream) -> Unit)? = null,
    )

    @Before
    fun setUp() {
        serverSocket = ServerSocket(0, 16, InetAddress.getByName("127.0.0.1"))
        port = serverSocket.localPort
        thread(isDaemon = true) {
            while (!serverSocket.isClosed) {
                val socket = try {
                    serverSocket.accept()
                } catch (_: SocketException) {
                    break
                }
                executor.execute {
                    socket.use { client ->
                        val reader = BufferedReader(InputStreamReader(client.getInputStream(), Charsets.ISO_8859_1))
                        val requestLine = reader.readLine() ?: return@use
                        val parts = requestLine.split(' ')
                        val pathAndQuery = parts.getOrNull(1) ?: "/"
                        val headers = LinkedHashMap<String, String>()
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            val colonIdx = line.indexOf(':')
                            if (colonIdx > 0) {
                                val name = line.substring(0, colonIdx).trim()
                                val value = line.substring(colonIdx + 1).trim()
                                headers[name] = value
                            }
                        }
                        val resp = routeHandler(pathAndQuery, headers)
                        val out = client.getOutputStream()
                        val sb = StringBuilder()
                        sb.append("HTTP/1.1 ${resp.statusCode} OK\r\n")
                        if (resp.headers.keys.none { it.equals("Content-Length", ignoreCase = true) }) {
                            sb.append("Content-Length: ${resp.body.size}\r\n")
                        }
                        sb.append("Connection: close\r\n")
                        for ((k, v) in resp.headers) {
                            sb.append("$k: $v\r\n")
                        }
                        sb.append("\r\n")
                        out.write(sb.toString().toByteArray(Charsets.ISO_8859_1))
                        if (resp.streamWriter != null) {
                            resp.streamWriter.invoke(out)
                        } else if (resp.body.isNotEmpty()) {
                            out.write(resp.body)
                        }
                        out.flush()
                    }
                }
            }
        }
    }

    @After
    fun tearDown() {
        try {
            serverSocket.close()
        } catch (_: Throwable) {
        }
        executor.shutdownNow()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun downloadToFile_sendsNoStoreHeadersReplacesReservedFileAndStreamsBytes() = runTest {
        val payload = "incognito-payload-1234567890".toByteArray(Charsets.UTF_8)
        routeHandler = { path, headers ->
            if (path == "/file.bin") {
                capturedHeaders += headers
                TestHttpResponse(
                    statusCode = 200,
                    headers = mapOf("Content-Type" to "application/octet-stream"),
                    body = payload,
                )
            } else {
                TestHttpResponse(404)
            }
        }

        val targetFile = File(tempFolder.newFolder("dl"), "file.bin")
        // Simulate IncognitoEphemeralFileWriter.allocateTargetFile atomic placeholder reservation.
        Files.createFile(targetFile.toPath())

        val downloader = OkHttpEphemeralHttpDownloader(
            okHttpClient = NetworkClientProvider.createClient(),
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
        )
        val result = downloader.downloadToFile(
            url = "http://127.0.0.1:$port/file.bin",
            headers = mapOf(
                "User-Agent" to "LiteBoxTest/1.0",
                "Referer" to "https://origin.example/page",
                "Cookie" to "session=secret",
                "Sec-CH-UA" to "\"Chromium\";v=\"131\"",
            ),
            targetFile = targetFile,
            maxBytes = 1024L,
        )

        assertTrue(result.isSuccess)
        assertArrayEquals(payload, targetFile.readBytes())
        assertFalse(File(targetFile.parentFile, "${targetFile.name}.part").exists())

        val reqHeaders = capturedHeaders.single()
        val cacheControl = reqHeaders.entries.first { it.key.equals("Cache-Control", ignoreCase = true) }.value
        assertTrue(cacheControl.contains("no-store", ignoreCase = true))
        assertTrue(cacheControl.contains("no-cache", ignoreCase = true))
        assertEquals("LiteBoxTest/1.0", reqHeaders["User-Agent"])
        assertEquals("https://origin.example/page", reqHeaders["Referer"])
        assertEquals("session=secret", reqHeaders["Cookie"])
        assertEquals("\"Chromium\";v=\"131\"", reqHeaders["Sec-CH-UA"])
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun downloadToFile_rejectsNonHttpSchemesAndRespectsMaxRedirects() = runTest {
        val downloader = OkHttpEphemeralHttpDownloader(
            okHttpClient = NetworkClientProvider.createClient(),
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
        )

        val nonHttpTarget = File(tempFolder.newFolder("scheme"), "bad.bin")
        Files.createFile(nonHttpTarget.toPath())
        val schemeResult = downloader.downloadToFile(
            url = "file:///etc/passwd",
            headers = emptyMap(),
            targetFile = nonHttpTarget,
            maxBytes = 1024L,
        )
        assertTrue(schemeResult.isFailure)
        assertFalse(nonHttpTarget.exists())

        routeHandler = { path, _ ->
            val step = path.substringAfter("n=", "0").toIntOrNull() ?: 0
            if (step <= 6) {
                TestHttpResponse(302, headers = mapOf("Location" to "/hop?n=${step + 1}"))
            } else {
                TestHttpResponse(200, body = "ok".toByteArray())
            }
        }

        // 5 redirects succeed (start at n=2 -> 2->3->4->5->6->7 = 5 hops).
        val fiveHopFile = File(tempFolder.newFolder("five"), "five.bin")
        Files.createFile(fiveHopFile.toPath())
        val fiveHopResult = downloader.downloadToFile(
            url = "http://127.0.0.1:$port/hop?n=2",
            headers = emptyMap(),
            targetFile = fiveHopFile,
            maxBytes = 1024L,
        )
        assertTrue(fiveHopResult.isSuccess)
        assertEquals("ok", fiveHopFile.readText())

        // 6 redirects fail (start at n=1 -> 6 hops > MAX_REDIRECTS=5).
        val sixHopFile = File(tempFolder.newFolder("six"), "six.bin")
        Files.createFile(sixHopFile.toPath())
        val sixHopResult = downloader.downloadToFile(
            url = "http://127.0.0.1:$port/hop?n=1",
            headers = emptyMap(),
            targetFile = sixHopFile,
            maxBytes = 1024L,
        )
        assertTrue(sixHopResult.isFailure)
        assertFalse(sixHopFile.exists())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun downloadToFile_stripsCookieCrossHostAndDropsCookieAndRefererOnHttpsDowngrade() = runTest {
        routeHandler = { path, headers ->
            when (path) {
                "/start" -> TestHttpResponse(302, headers = mapOf("Location" to "http://localhost:$port/final"))
                "/final" -> {
                    capturedHeaders += headers
                    TestHttpResponse(200, body = "redirected".toByteArray())
                }
                else -> TestHttpResponse(404)
            }
        }

        val downloader = OkHttpEphemeralHttpDownloader(
            okHttpClient = NetworkClientProvider.createClient(),
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
        )
        val crossHostFile = File(tempFolder.newFolder("cross-host"), "cross.bin")
        Files.createFile(crossHostFile.toPath())

        val crossHostResult = downloader.downloadToFile(
            url = "http://127.0.0.1:$port/start",
            headers = mapOf(
                "Cookie" to "sid=123",
                "Referer" to "http://127.0.0.1:$port/origin",
                "User-Agent" to "LiteBoxTest/1.0",
            ),
            targetFile = crossHostFile,
            maxBytes = 1024L,
        )
        assertTrue(crossHostResult.isSuccess)
        val finalHeaders = capturedHeaders.single()
        assertNull(finalHeaders.entries.firstOrNull { it.key.equals("Cookie", ignoreCase = true) })
        assertEquals("http://127.0.0.1:$port/origin", finalHeaders["Referer"])

        // Now verify HTTPS -> HTTP downgrade drops both Cookie and Referer (even on same host).
        capturedHeaders.clear()
        val downgradeClient = NetworkClientProvider.createClient().newBuilder()
            .addInterceptor(
                Interceptor { chain ->
                    val req = chain.request()
                    if (req.url.isHttps) {
                        Response.Builder()
                            .request(req)
                            .protocol(Protocol.HTTP_1_1)
                            .code(302)
                            .message("Found")
                            .header("Location", "http://127.0.0.1:$port/final")
                            .body(ByteArray(0).toResponseBody(null))
                            .build()
                    } else {
                        chain.proceed(req)
                    }
                },
            )
            .build()

        val downgradeDownloader = OkHttpEphemeralHttpDownloader(
            okHttpClient = downgradeClient,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
        )
        val downgradeFile = File(tempFolder.newFolder("downgrade"), "down.bin")
        Files.createFile(downgradeFile.toPath())

        val downgradeResult = downgradeDownloader.downloadToFile(
            url = "https://127.0.0.1/secure-download",
            headers = mapOf(
                "Cookie" to "sid=secure",
                "Referer" to "https://127.0.0.1/page",
                "User-Agent" to "LiteBoxTest/1.0",
            ),
            targetFile = downgradeFile,
            maxBytes = 1024L,
        )
        assertTrue(downgradeResult.isSuccess)
        val downgradeHeaders = capturedHeaders.single()
        assertNull(downgradeHeaders.entries.firstOrNull { it.key.equals("Cookie", ignoreCase = true) })
        assertNull(downgradeHeaders.entries.firstOrNull { it.key.equals("Referer", ignoreCase = true) })
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun downloadToFile_failsClosedAndDeletesTargetFileOnMaxBytesOrErrorStatus() = runTest {
        val largeBytes = ByteArray(512) { 0x2A }
        routeHandler = { path, _ ->
            when (path) {
                "/large.bin" -> TestHttpResponse(200, body = largeBytes)
                "/not-found" -> TestHttpResponse(404, body = "missing".toByteArray())
                "/server-error" -> TestHttpResponse(500, body = "boom".toByteArray())
                else -> TestHttpResponse(404)
            }
        }

        val downloader = OkHttpEphemeralHttpDownloader(
            okHttpClient = NetworkClientProvider.createClient(),
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
        )
        val dir = tempFolder.newFolder("failures")

        val largeTarget = File(dir, "large.bin")
        Files.createFile(largeTarget.toPath())
        assertTrue(
            downloader.downloadToFile(
                url = "http://127.0.0.1:$port/large.bin",
                headers = emptyMap(),
                targetFile = largeTarget,
                maxBytes = 128L,
            ).isFailure,
        )
        assertFalse(largeTarget.exists())
        assertFalse(File(dir, "large.bin.part").exists())

        val notFoundTarget = File(dir, "missing.bin")
        Files.createFile(notFoundTarget.toPath())
        assertTrue(
            downloader.downloadToFile(
                url = "http://127.0.0.1:$port/not-found",
                headers = emptyMap(),
                targetFile = notFoundTarget,
                maxBytes = 1024L,
            ).isFailure,
        )
        assertFalse(notFoundTarget.exists())

        val errorTarget = File(dir, "error.bin")
        Files.createFile(errorTarget.toPath())
        assertTrue(
            downloader.downloadToFile(
                url = "http://127.0.0.1:$port/server-error",
                headers = emptyMap(),
                targetFile = errorTarget,
                maxBytes = 1024L,
            ).isFailure,
        )
        assertFalse(errorTarget.exists())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun downloadToFile_enforcesNoStoreCacheControlOverCallerHeaderAndPreservesOtherHeaders() = runTest {
        routeHandler = { path, headers ->
            if (path == "/cache-test.bin") {
                capturedHeaders += headers
                TestHttpResponse(statusCode = 200, body = "fresh".toByteArray())
            } else {
                TestHttpResponse(404)
            }
        }

        val targetFile = File(tempFolder.newFolder("cache"), "cache-test.bin")
        Files.createFile(targetFile.toPath())

        val downloader = OkHttpEphemeralHttpDownloader(
            okHttpClient = NetworkClientProvider.createClient(),
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
        )
        val result = downloader.downloadToFile(
            url = "http://127.0.0.1:$port/cache-test.bin",
            headers = mapOf(
                "Cache-Control" to "public, max-age=3600",
                "User-Agent" to "LiteBoxTest/2.0",
                "X-Custom" to "keep-me",
            ),
            targetFile = targetFile,
            maxBytes = 1024L,
        )

        assertTrue(result.isSuccess)
        val reqHeaders = capturedHeaders.single()
        val cacheControl = reqHeaders.entries.first { it.key.equals("Cache-Control", ignoreCase = true) }.value
        assertTrue("Expected no-cache in Cache-Control, was: $cacheControl", cacheControl.contains("no-cache", ignoreCase = true))
        assertTrue("Expected no-store in Cache-Control, was: $cacheControl", cacheControl.contains("no-store", ignoreCase = true))
        assertFalse("Caller max-age must not leak into wire Cache-Control: $cacheControl", cacheControl.contains("max-age", ignoreCase = true))
        assertFalse("Caller public must not leak into wire Cache-Control: $cacheControl", cacheControl.contains("public", ignoreCase = true))
        assertEquals("LiteBoxTest/2.0", reqHeaders["User-Agent"])
        assertEquals("keep-me", reqHeaders["X-Custom"])
    }

    @Test
    fun downloadToFile_cancellingCoroutineMidResponseCleansUpPartAndTargetAndRethrowsCancellation() = runBlocking {
        val firstChunkWrittenToPart = CountDownLatch(1)
        val allowServerToFinish = CountDownLatch(1)
        val totalLength = 64 * 1024
        val firstChunk = ByteArray(1024) { 0x41 }

        routeHandler = { path, _ ->
            if (path == "/slow.bin") {
                TestHttpResponse(
                    statusCode = 200,
                    headers = mapOf("Content-Length" to totalLength.toString()),
                    streamWriter = { out ->
                        out.write(firstChunk)
                        out.flush()
                        allowServerToFinish.await(30, TimeUnit.SECONDS)
                    },
                )
            } else {
                TestHttpResponse(404)
            }
        }

        val dir = tempFolder.newFolder("cancel")
        val targetFile = File(dir, "slow.bin")
        val partFile = File(dir, "slow.bin.part")
        Files.createFile(targetFile.toPath())

        val downloader = OkHttpEphemeralHttpDownloader(
            okHttpClient = NetworkClientProvider.createClient(),
            ioDispatcher = Dispatchers.IO,
        )

        var returnedResult: Result<Unit>? = null
        var thrown: Throwable? = null
        val job = launch(Dispatchers.IO) {
            try {
                returnedResult = downloader.downloadToFile(
                    url = "http://127.0.0.1:$port/slow.bin",
                    headers = emptyMap(),
                    targetFile = targetFile,
                    maxBytes = 1024L * 1024L,
                )
            } catch (t: Throwable) {
                thrown = t
                throw t
            }
        }

        try {
            val deadlineNs = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (System.nanoTime() < deadlineNs) {
                if (partFile.exists() && partFile.length() > 0L) {
                    firstChunkWrittenToPart.countDown()
                    break
                }
                delay(10)
            }
            assertEquals(0L, firstChunkWrittenToPart.count)

            job.cancel()
            job.join()

            assertTrue("Expected coroutine job to be cancelled", job.isCancelled)
            assertNull("Cancelled download must not return Result.failure", returnedResult)
            assertTrue("Expected CancellationException, got $thrown", thrown is CancellationException)
            assertFalse(partFile.exists())
            assertFalse(targetFile.exists())
        } finally {
            allowServerToFinish.countDown()
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun okHttpClientFailsClosedWhenSandboxProxyControllerIsBlocked() = runTest {
        val serverHitCount = AtomicInteger(0)
        routeHandler = { _, _ ->
            serverHitCount.incrementAndGet()
            TestHttpResponse(statusCode = 200, body = "should-not-reach".toByteArray())
        }

        val selector = DynamicSandboxProxySelector()
        val okHttpClient = NetworkClientProvider.createClient(
            proxySelector = selector,
            proxyBlockedProvider = selector::isBlocked,
        )
        val unsupportedAdapter = object : WebViewProxyAdapter {
            override fun isProxyOverrideSupported(): Boolean = false
            override fun isReverseBypassSupported(): Boolean = false
            override fun setProxyOverride(
                proxyUrl: String,
                bypassRules: List<String>,
                reverseBypass: Boolean,
                onApplied: () -> Unit,
            ) = Unit

            override fun clearProxyOverride(onCleared: () -> Unit) = onCleared()
        }
        val controller = SandboxProxyController(
            processSandbox = Sandbox.RED,
            dynamicProxySelector = selector,
            proxyAdapter = unsupportedAdapter,
            evictAllFn = { okHttpClient.connectionPool.evictAll() },
        )

        val applyOutcome = controller.applyPolicyProxy(
            sandboxId = SandboxId.BuiltIn(Sandbox.RED),
            proxy = SandboxProxyConfig(
                scheme = ProxyScheme.HTTP,
                host = "127.0.0.1",
                port = 8080,
            ),
        )
        assertTrue(applyOutcome is ProxyApplyOutcome.Failed)
        assertTrue(controller.isProxyBlocked())

        val targetFile = File(tempFolder.newFolder("blocked"), "blocked.bin")
        Files.createFile(targetFile.toPath())
        val downloader = OkHttpEphemeralHttpDownloader(
            okHttpClient = okHttpClient,
            ioDispatcher = UnconfinedTestDispatcher(testScheduler),
        )
        val result = downloader.downloadToFile(
            url = "http://127.0.0.1:$port/blocked.bin",
            headers = emptyMap(),
            targetFile = targetFile,
            maxBytes = 1024L,
        )

        assertTrue(result.isFailure)
        assertEquals(0, serverHitCount.get())
        assertFalse(targetFile.exists())
    }
}
