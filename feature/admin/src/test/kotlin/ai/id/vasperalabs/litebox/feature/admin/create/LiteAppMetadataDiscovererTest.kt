package ai.id.vasperalabs.litebox.feature.admin.create

import ai.id.vasperalabs.litebox.core.network.HttpFetchResult
import ai.id.vasperalabs.litebox.core.network.HttpFetcher
import ai.id.vasperalabs.litebox.feature.admin.IconDecodeGateway
import ai.id.vasperalabs.litebox.feature.admin.TestHttpFetcher
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.litebox_core.extractPageMetadata
import uniffi.litebox_core.parseWebManifest
import java.io.IOException

class LiteAppMetadataDiscovererTest {
    private val testDispatcher = StandardTestDispatcher()

    @Test
    fun discover_validHtmlAndManifest_extractsNameColorFeedsAndIconPriority() = runTest(testDispatcher) {
        val html = """
            <!doctype html>
            <html>
              <head>
                <title>Fallback HTML Title</title>
                <meta name="theme-color" content="#123456">
                <link rel="manifest" href="/app/manifest.webmanifest">
                <link rel="icon" sizes="192x192" href="/assets/page-icon.png">
                <link rel="alternate" type="application/rss+xml" href="/rss.xml">
                <link rel="alternate" type="application/atom+xml" href="https://feeds.example.com/atom.xml">
                <link rel="alternate" type="application/rss+xml" href="http://insecure-feed.example.com/rss.xml">
              </head>
              <body><p>Home</p></body>
            </html>
        """.trimIndent()
        val manifestJson = """
            {
              "name": "Manifest App Name",
              "theme_color": "#abc",
              "icons": [
                { "src": "icons/small-64.png", "sizes": "64x64" },
                { "src": "icons/best-512.png", "sizes": "512x512" }
              ]
            }
        """.trimIndent()
        val expectedPng = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3, 4)

        val fakeFetcher = TestHttpFetcher { url, _, _, _ ->
            when (url) {
                "https://news.example.com/" -> Result.success(
                    HttpFetchResult(
                        statusCode = 200,
                        finalUrl = "https://news.example.com/",
                        bodyBytes = html.toByteArray(Charsets.UTF_8),
                        contentType = "text/html; charset=utf-8",
                    ),
                )
                "https://news.example.com/app/manifest.webmanifest" -> Result.success(
                    HttpFetchResult(
                        statusCode = 200,
                        finalUrl = url,
                        bodyBytes = manifestJson.toByteArray(Charsets.UTF_8),
                        contentType = "application/manifest+json; charset=utf-8",
                    ),
                )
                else -> Result.failure(IOException("Unexpected URL: $url"))
            }
        }
        val requestedIconUrls = mutableListOf<String>()
        val fakeIconGateway = iconGateway { url ->
            requestedIconUrls += url
            Result.success(expectedPng)
        }

        val discoverer = createDiscoverer(
            httpFetcher = fakeFetcher,
            iconDecodeGateway = fakeIconGateway,
            monitorUserAgentProvider = { "LiteBoxMonitor/1.0\r\nX-Ignored: bad" },
        )

        val outcome = discoverer.discover("news.example.com")
        assertTrue(outcome is DiscoveryOutcome.Discovered)
        outcome as DiscoveryOutcome.Discovered

        assertEquals("https://news.example.com/", outcome.startUrl)
        assertEquals("Manifest App Name", outcome.suggestedName)
        assertEquals("#AABBCC", outcome.themeColorHex)
        assertEquals(
            listOf(
                "https://news.example.com/app/icons/best-512.png",
                "https://news.example.com/assets/page-icon.png",
                "https://news.example.com/favicon.ico",
            ),
            outcome.iconCandidates,
        )
        assertTrue(outcome.iconCandidates.size <= 4)
        assertEquals("https://news.example.com/app/icons/best-512.png", outcome.bestIconUrl)
        assertArrayEquals(expectedPng, outcome.bestIconPngBytes)
        assertEquals(
            listOf(
                "https://news.example.com/rss.xml",
                "https://feeds.example.com/atom.xml",
            ),
            outcome.discoveredFeedUrls,
        )
        assertEquals(listOf("https://news.example.com/app/icons/best-512.png"), requestedIconUrls)

        assertEquals(2, fakeFetcher.recordedCalls.size)
        assertEquals(2_097_152L, fakeFetcher.recordedCalls[0].maxBytes)
        assertEquals(1_048_576L, fakeFetcher.recordedCalls[1].maxBytes)
        assertTrue(fakeFetcher.recordedCalls.all { it.userAgent == "LiteBoxMonitor/1.0 X-Ignored: bad" })
    }

    @Test
    fun discover_cleartextExternalHttp_returnsManualOnlyWithoutFetching() = runTest(testDispatcher) {
        val fakeFetcher = TestHttpFetcher { _, _, _, _ ->
            error("HttpFetcher must not be called for cleartext external HTTP")
        }
        val discoverer = createDiscoverer(
            httpFetcher = fakeFetcher,
            iconDecodeGateway = iconGateway { Result.failure(IOException("Unused")) },
        )

        val outcome = discoverer.discover("http://example.com/news")
        assertTrue(outcome is DiscoveryOutcome.ManualOnly)
        outcome as DiscoveryOutcome.ManualOnly

        assertEquals("http://example.com/news", outcome.startUrl)
        assertEquals("example.com", outcome.suggestedName)
        assertEquals(DiscoveryNotice.CLEARTEXT_HTTP_MANUAL_ONLY, outcome.reason)
        assertTrue(fakeFetcher.recordedCalls.isEmpty())
    }

    @Test
    fun discover_networkErrorOrHttp500_returnsPartialOrFailedWithHostFallback() = runTest(testDispatcher) {
        val fakeFetcher = TestHttpFetcher { url, _, _, _ ->
            when (url) {
                "https://offline.example.com/app" -> Result.failure(IOException("Timeout"))
                "https://broken.example.com/app" -> Result.success(
                    HttpFetchResult(
                        statusCode = 500,
                        finalUrl = url,
                        bodyBytes = "Internal Error".toByteArray(Charsets.UTF_8),
                        contentType = "text/plain",
                    ),
                )
                else -> Result.failure(IOException("Unexpected URL: $url"))
            }
        }
        val discoverer = createDiscoverer(
            httpFetcher = fakeFetcher,
            iconDecodeGateway = iconGateway { Result.failure(IOException("Unused")) },
        )

        val networkOutcome = discoverer.discover("https://offline.example.com/app")
        assertTrue(networkOutcome is DiscoveryOutcome.PartialOrFailed)
        networkOutcome as DiscoveryOutcome.PartialOrFailed
        assertEquals("https://offline.example.com/app", networkOutcome.startUrl)
        assertEquals("offline.example.com", networkOutcome.suggestedName)
        assertTrue(networkOutcome.errorMessage.contains("Timeout"))

        val http500Outcome = discoverer.discover("https://broken.example.com/app")
        assertTrue(http500Outcome is DiscoveryOutcome.PartialOrFailed)
        http500Outcome as DiscoveryOutcome.PartialOrFailed
        assertEquals("https://broken.example.com/app", http500Outcome.startUrl)
        assertEquals("broken.example.com", http500Outcome.suggestedName)
        assertTrue(http500Outcome.errorMessage.contains("500"))
    }

    @Test
    fun discover_cleartextRedirectLatin1CharsetAndIconFallback_enforcesHttpsAndFallsBackCleanly() =
        runTest(testDispatcher) {
            val html = """
                <html>
                  <head>
                    <title>Caf\u00e9 Portal</title>
                    <meta name="theme-color" content="#def">
                    <link rel="manifest" href="/bad-manifest.json">
                    <link rel="icon" href="/icon.png">
                  </head>
                  <body></body>
                </html>
            """.trimIndent().replace("\\u00e9", "\u00e9")
            val fallbackPng = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 9, 8, 7)

            val fakeFetcher = TestHttpFetcher { url, _, _, _ ->
                when (url) {
                    "https://cafe.example.com/start" -> Result.success(
                        HttpFetchResult(
                            statusCode = 200,
                            finalUrl = "http://insecure-redirect.example/start",
                            bodyBytes = html.toByteArray(Charsets.ISO_8859_1),
                            contentType = "text/html; charset=ISO-8859-1",
                        ),
                    )
                    "https://cafe.example.com/bad-manifest.json" -> Result.success(
                        HttpFetchResult(
                            statusCode = 200,
                            finalUrl = url,
                            bodyBytes = "{not valid json".toByteArray(Charsets.UTF_8),
                            contentType = "application/json",
                        ),
                    )
                    else -> Result.failure(IOException("Unexpected URL: $url"))
                }
            }
            val fakeIconGateway = iconGateway { url ->
                if (url == "https://cafe.example.com/icon.png") {
                    Result.failure(IOException("Decode failed"))
                } else {
                    Result.success(fallbackPng)
                }
            }
            val discoverer = createDiscoverer(fakeFetcher, fakeIconGateway)

            val outcome = discoverer.discover("https://cafe.example.com/start")
            assertTrue(outcome is DiscoveryOutcome.Discovered)
            outcome as DiscoveryOutcome.Discovered

            assertEquals("https://cafe.example.com/start", outcome.startUrl)
            assertEquals("Café Portal", outcome.suggestedName)
            assertEquals("#DDEEFF", outcome.themeColorHex)
            assertEquals(
                listOf(
                    "https://cafe.example.com/icon.png",
                    "https://cafe.example.com/favicon.ico",
                ),
                outcome.iconCandidates,
            )
            assertEquals("https://cafe.example.com/favicon.ico", outcome.bestIconUrl)
            assertArrayEquals(fallbackPng, outcome.bestIconPngBytes)
            assertTrue(outcome.discoveredFeedUrls.isEmpty())

            // When all icon fetches fail, bestIconPngBytes is null while bestIconUrl keeps top candidate.
            val failingIconDiscoverer = createDiscoverer(
                httpFetcher = fakeFetcher,
                iconDecodeGateway = iconGateway { Result.failure(IOException("Offline")) },
            )
            val noIconOutcome = failingIconDiscoverer.discover("https://cafe.example.com/start")
            assertTrue(noIconOutcome is DiscoveryOutcome.Discovered)
            noIconOutcome as DiscoveryOutcome.Discovered
            assertEquals("https://cafe.example.com/icon.png", noIconOutcome.bestIconUrl)
            assertNull(noIconOutcome.bestIconPngBytes)
        }

    @Test
    fun discover_cancellationException_isRethrown() = runTest(testDispatcher) {
        val fakeFetcher = TestHttpFetcher { _, _, _, _ ->
            throw kotlinx.coroutines.CancellationException("Cancelled fetch")
        }
        val discoverer = createDiscoverer(
            httpFetcher = fakeFetcher,
            iconDecodeGateway = iconGateway { Result.failure(IOException("Unused")) },
        )

        val cancelled = try {
            discoverer.discover("https://example.com")
            false
        } catch (_: kotlinx.coroutines.CancellationException) {
            true
        }
        assertTrue(cancelled)
    }

    @Test
    fun discover_ipv6Loopback_fetchesAndExtractsMetadataWithLoopbackFaviconFallback() =
        runTest(testDispatcher) {
            val html = """
                <html>
                  <head>
                    <title>Local IPv6 App</title>
                    <link rel="alternate" type="application/rss+xml" href="/local.rss">
                  </head>
                  <body></body>
                </html>
            """.trimIndent()
            val fakeFetcher = TestHttpFetcher { url, _, _, _ ->
                Result.success(
                    HttpFetchResult(
                        statusCode = 200,
                        finalUrl = url,
                        bodyBytes = html.toByteArray(Charsets.UTF_8),
                        contentType = "text/html; charset=utf-8",
                    ),
                )
            }
            val discoverer = createDiscoverer(
                httpFetcher = fakeFetcher,
                iconDecodeGateway = iconGateway { Result.failure(IOException("None")) },
            )

            val outcome = discoverer.discover("http://[::1]:8080/nested/app")
            assertTrue(outcome is DiscoveryOutcome.Discovered)
            outcome as DiscoveryOutcome.Discovered

            assertEquals("http://[::1]:8080/nested/app", outcome.startUrl)
            assertEquals("Local IPv6 App", outcome.suggestedName)
            assertEquals(listOf("http://[::1]:8080/favicon.ico"), outcome.iconCandidates)
            assertEquals("http://[::1]:8080/favicon.ico", outcome.bestIconUrl)
            assertEquals(listOf("http://[::1]:8080/local.rss"), outcome.discoveredFeedUrls)
        }

    private fun iconGateway(
        onFetch: suspend (String) -> Result<ByteArray>,
    ): IconDecodeGateway = object : IconDecodeGateway {
        override suspend fun fetchRemoteIconPng(url: String): Result<ByteArray> = onFetch(url)

        override suspend fun decodeIconBytesToPng(rawBytes: ByteArray): Result<ByteArray> =
            Result.failure(UnsupportedOperationException("Unused in LiteAppMetadataDiscovererTest"))
    }

    private fun createDiscoverer(
        httpFetcher: HttpFetcher,
        iconDecodeGateway: IconDecodeGateway,
        monitorUserAgentProvider: () -> String = { "Mozilla/5.0 LiteBoxTest" },
    ): LiteAppMetadataDiscoverer = LiteAppMetadataDiscoverer(
        httpFetcher = httpFetcher,
        iconDecodeGateway = iconDecodeGateway,
        monitorUserAgentProvider = monitorUserAgentProvider,
        extractPageMetadataFn = { html, baseUrl -> extractPageMetadata(html, baseUrl) },
        parseWebManifestFn = { json, manifestUrl -> parseWebManifest(json, manifestUrl) },
        ioDispatcher = testDispatcher,
        defaultDispatcher = testDispatcher,
    )
}
