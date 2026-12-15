package ai.id.vasperalabs.litebox.feature.browser.settings

import ai.id.vasperalabs.litebox.core.model.EndpointRole
import ai.id.vasperalabs.litebox.core.network.HttpFetchResult
import ai.id.vasperalabs.litebox.core.network.HttpFetcher
import ai.id.vasperalabs.litebox.feature.browser.TestHttpFetcher
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.litebox_core.extractMonitorEntries
import uniffi.litebox_core.parseSyndicationFeed
import java.io.IOException

class EndpointTesterTest {
    private val testDispatcher = StandardTestDispatcher()

    @Test
    fun test_rssAndAtomFeeds_parsesWithRealRustAndCapsPreviewTo5() = runTest(testDispatcher) {
        val rssItems = (1..7).joinToString(separator = "\n") { idx ->
            """
            <item>
              <title>RSS Headline $idx</title>
              <link>/rss/article-$idx</link>
              <description>Summary $idx</description>
            </item>
            """.trimIndent()
        }
        val rssXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <rss version="2.0">
              <channel>
                <title>Seven Item RSS</title>
                <link>https://rss.example/</link>
                $rssItems
              </channel>
            </rss>
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val atomEntries = (1..7).joinToString(separator = "\n") { idx ->
            """
            <entry>
              <title>Atom Headline $idx</title>
              <link href="/atom/entry-$idx"/>
              <id>urn:uuid:atom-$idx</id>
              <updated>2026-12-09T0${idx}:00:00Z</updated>
            </entry>
            """.trimIndent()
        }
        val atomXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <feed xmlns="http://www.w3.org/2005/Atom">
              <title>Seven Item Atom</title>
              <id>urn:uuid:atom-feed</id>
              <updated>2026-12-09T07:00:00Z</updated>
              $atomEntries
            </feed>
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val fakeFetcher = TestHttpFetcher { url, _, _, _ ->
            when (url) {
                "https://rss.example/feed.xml" -> Result.success(
                    HttpFetchResult(
                        statusCode = 200,
                        finalUrl = "https://cdn.rss.example/feed.xml",
                        bodyBytes = rssXml,
                        contentType = "application/rss+xml; charset=utf-8",
                    ),
                )
                "https://atom.example/atom.xml" -> Result.success(
                    HttpFetchResult(
                        statusCode = 200,
                        finalUrl = url,
                        bodyBytes = atomXml,
                        contentType = "application/atom+xml; charset=utf-8",
                    ),
                )
                else -> Result.failure(IOException("Unexpected URL: $url"))
            }
        }

        val tester = createTester(fakeFetcher)

        val rssOutcome = tester.test(
            role = EndpointRole.FEED,
            rawUrl = "  https://rss.example/feed.xml  ",
        )
        assertTrue(rssOutcome is EndpointTestOutcome.Success)
        rssOutcome as EndpointTestOutcome.Success
        assertEquals(7, rssOutcome.totalCount)
        assertEquals(5, rssOutcome.preview.size)
        assertEquals("RSS Headline 1", rssOutcome.preview.first().title)
        assertEquals("https://cdn.rss.example/rss/article-1", rssOutcome.preview.first().url)

        val atomOutcome = tester.test(
            role = EndpointRole.FEED,
            rawUrl = "https://atom.example/atom.xml",
        )
        assertTrue(atomOutcome is EndpointTestOutcome.Success)
        atomOutcome as EndpointTestOutcome.Success
        assertEquals(7, atomOutcome.totalCount)
        assertEquals(5, atomOutcome.preview.size)
        assertEquals("Atom Headline 1", atomOutcome.preview.first().title)
        assertEquals("https://atom.example/atom/entry-1", atomOutcome.preview.first().url)

        assertEquals(2, fakeFetcher.recordedCalls.size)
        assertTrue(fakeFetcher.recordedCalls.all { it.forceNetwork })
        assertTrue(fakeFetcher.recordedCalls.all { it.maxBytes == EndpointTester.MAX_TEST_RESPONSE_BYTES })
        assertEquals(2_097_152L, EndpointTester.MAX_TEST_RESPONSE_BYTES)
    }

    @Test
    fun test_cssMonitorWithCustomSelectorAndCharset_extractsMatchingItemsAndPassesSanitizedUa() =
        runTest(testDispatcher) {
            val html = """
                <html>
                  <body>
                    <div class="ignored"><a href="/ignore">Should Not Match</a></div>
                    <article class="news"><a href="/a">Caf\u00e9 Headline One</a></article>
                    <article class="news"><a href="/b">Headline Two</a></article>
                  </body>
                </html>
            """.trimIndent().replace("\\u00e9", "\u00e9")
            val latin1Bytes = html.toByteArray(Charsets.ISO_8859_1)

            val fakeFetcher = TestHttpFetcher { url, _, _, _ ->
                Result.success(
                    HttpFetchResult(
                        statusCode = 200,
                        finalUrl = url,
                        bodyBytes = latin1Bytes,
                        contentType = "text/html; charset=ISO-8859-1",
                    ),
                )
            }
            val tester = createTester(
                httpFetcher = fakeFetcher,
                monitorUserAgentProvider = { "  LiteBoxMonitor/1.0\r\nX-Injected: bad  " },
            )

            val outcome = tester.test(
                role = EndpointRole.MONITOR,
                rawUrl = "http://127.0.0.1:8080/news",
                cssSelector = "  .news a  ",
            )

            assertTrue(outcome is EndpointTestOutcome.Success)
            outcome as EndpointTestOutcome.Success
            assertEquals(2, outcome.totalCount)
            assertEquals(2, outcome.preview.size)
            assertEquals("Café Headline One", outcome.preview[0].title)
            assertEquals("http://127.0.0.1:8080/a", outcome.preview[0].url)
            assertEquals("Headline Two", outcome.preview[1].title)

            val call = fakeFetcher.recordedCalls.single()
            assertTrue(call.forceNetwork)
            assertEquals(2_097_152L, call.maxBytes)
            assertEquals("LiteBoxMonitor/1.0 X-Injected: bad", call.userAgent)
        }

    @Test
    fun test_invalidSchemeHttpErrorEmptyBodyOversizedOrUnsupportedRole_failsTyped() =
        runTest(testDispatcher) {
            val fakeFetcher = TestHttpFetcher { url, _, _, _ ->
                when (url) {
                    "https://notfound.example/feed.xml" -> Result.success(
                        HttpFetchResult(404, url, "Not Found".toByteArray(), "text/plain"),
                    )
                    "https://empty.example/feed.xml" -> Result.success(
                        HttpFetchResult(200, url, ByteArray(0), "application/xml"),
                    )
                    "https://oversized.example/feed.xml" -> Result.failure(
                        IOException("Response body exceeded maxBytes=2097152"),
                    )
                    else -> Result.failure(IOException("Connection timed out"))
                }
            }
            val tester = createTester(fakeFetcher)

            val unsupportedBookmark = tester.test(EndpointRole.BOOKMARK, "https://example.com")
            assertEquals(
                EndpointTestFailureReason.UNSUPPORTED_ROLE,
                (unsupportedBookmark as EndpointTestOutcome.Failure).reason,
            )

            val cleartextRemote = tester.test(EndpointRole.FEED, "http://remote.test/feed")
            assertEquals(
                EndpointTestFailureReason.INVALID_URL,
                (cleartextRemote as EndpointTestOutcome.Failure).reason,
            )

            assertTrue(fakeFetcher.recordedCalls.isEmpty())

            val http404 = tester.test(EndpointRole.FEED, "https://notfound.example/feed.xml")
            assertEquals(
                EndpointTestFailureReason.HTTP_ERROR,
                (http404 as EndpointTestOutcome.Failure).reason,
            )

            val emptyBody = tester.test(EndpointRole.FEED, "https://empty.example/feed.xml")
            assertEquals(
                EndpointTestFailureReason.EMPTY_BODY,
                (emptyBody as EndpointTestOutcome.Failure).reason,
            )

            val oversizedIo = tester.test(EndpointRole.FEED, "https://oversized.example/feed.xml")
            assertEquals(
                EndpointTestFailureReason.NETWORK_ERROR,
                (oversizedIo as EndpointTestOutcome.Failure).reason,
            )

            val networkIo = tester.test(EndpointRole.MONITOR, "https://offline.example/page")
            assertEquals(
                EndpointTestFailureReason.NETWORK_ERROR,
                (networkIo as EndpointTestOutcome.Failure).reason,
            )
        }

    @Test
    fun test_malformedFeedOrInvalidCssSelector_returnsParseError() = runTest(testDispatcher) {
        val fakeFetcher = TestHttpFetcher { url, _, _, _ ->
            when (url) {
                "https://malformed.example/feed.xml" -> Result.success(
                    HttpFetchResult(
                        statusCode = 200,
                        finalUrl = url,
                        bodyBytes = "<not valid xml".toByteArray(Charsets.UTF_8),
                        contentType = "application/xml",
                    ),
                )
                "https://selector.example/page" -> Result.success(
                    HttpFetchResult(
                        statusCode = 200,
                        finalUrl = url,
                        bodyBytes = "<html><body><p>Hello</p></body></html>".toByteArray(Charsets.UTF_8),
                        contentType = "text/html; charset=utf-8",
                    ),
                )
                else -> Result.failure(IOException("Unexpected URL: $url"))
            }
        }
        val tester = createTester(fakeFetcher)

        val badFeed = tester.test(EndpointRole.FEED, "https://malformed.example/feed.xml")
        assertTrue(badFeed is EndpointTestOutcome.Failure)
        assertEquals(EndpointTestFailureReason.PARSE_ERROR, (badFeed as EndpointTestOutcome.Failure).reason)

        val badSelector = tester.test(
            role = EndpointRole.MONITOR,
            rawUrl = "https://selector.example/page",
            cssSelector = "[[",
        )
        assertTrue(badSelector is EndpointTestOutcome.Failure)
        assertEquals(EndpointTestFailureReason.PARSE_ERROR, (badSelector as EndpointTestOutcome.Failure).reason)
    }

    @Test
    fun test_nonHttpsRedirectFinalUrl_fallsBackToTrimmedUrlAsParseBaseUrl() = runTest(testDispatcher) {
        val rssXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <rss version="2.0">
              <channel>
                <title>Fallback Feed</title>
                <item>
                  <title>Relative Item</title>
                  <link>/articles/relative-1</link>
                </item>
              </channel>
            </rss>
        """.trimIndent().toByteArray(Charsets.UTF_8)
        val monitorHtml = """
            <html><body><a class="story" href="/stories/42">Relative Story</a></body></html>
        """.trimIndent().toByteArray(Charsets.UTF_8)

        val fakeFetcher = TestHttpFetcher { url, _, _, _ ->
            when (url) {
                "https://origin.example/feed.xml" -> Result.success(
                    HttpFetchResult(
                        statusCode = 200,
                        finalUrl = "http://insecure-redirect.example/feed.xml",
                        bodyBytes = rssXml,
                        contentType = "application/rss+xml",
                    ),
                )
                "https://origin.example/news" -> Result.success(
                    HttpFetchResult(
                        statusCode = 200,
                        finalUrl = "http://insecure-redirect.example/news",
                        bodyBytes = monitorHtml,
                        contentType = "text/html; charset=utf-8",
                    ),
                )
                else -> Result.failure(IOException("Unexpected URL: $url"))
            }
        }
        val tester = createTester(fakeFetcher)

        val feedOutcome = tester.test(
            role = EndpointRole.FEED,
            rawUrl = "  https://origin.example/feed.xml  ",
        )
        assertTrue(feedOutcome is EndpointTestOutcome.Success)
        feedOutcome as EndpointTestOutcome.Success
        assertEquals("https://origin.example/articles/relative-1", feedOutcome.preview.single().url)

        val monitorOutcome = tester.test(
            role = EndpointRole.MONITOR,
            rawUrl = "  https://origin.example/news  ",
            cssSelector = "a.story",
        )
        assertTrue(monitorOutcome is EndpointTestOutcome.Success)
        monitorOutcome as EndpointTestOutcome.Success
        assertEquals("https://origin.example/stories/42", monitorOutcome.preview.single().url)
    }

    @Test
    fun test_userAgentOverride_isSanitizedAndSentOnFeedAndMonitorWhileNullPreservesLegacy() =
        runTest(testDispatcher) {
            val rssXml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <rss version="2.0"><channel><title>Feed</title>
                  <item><title>Item 1</title><link>https://ua.example/1</link></item>
                </channel></rss>
            """.trimIndent().toByteArray(Charsets.UTF_8)
            val monitorHtml = """
                <html><body><a class="story" href="/s/1">Story 1</a></body></html>
            """.trimIndent().toByteArray(Charsets.UTF_8)

            val fakeFetcher = TestHttpFetcher { url, _, _, _ ->
                when (url) {
                    "https://ua.example/feed.xml" -> Result.success(
                        HttpFetchResult(200, url, rssXml, "application/rss+xml"),
                    )
                    "https://ua.example/page" -> Result.success(
                        HttpFetchResult(200, url, monitorHtml, "text/html; charset=utf-8"),
                    )
                    else -> Result.failure(IOException("Unexpected URL: $url"))
                }
            }
            val tester = createTester(
                httpFetcher = fakeFetcher,
                monitorUserAgentProvider = { "LegacyMonitorUA/1.0" },
            )

            val feedOverrideOutcome = tester.test(
                role = EndpointRole.FEED,
                rawUrl = "https://ua.example/feed.xml",
                userAgentOverride = "  CustomFeedUA/2.0\r\nX-Bad: 1  ",
            )
            assertTrue(feedOverrideOutcome is EndpointTestOutcome.Success)

            val monitorOverrideOutcome = tester.test(
                role = EndpointRole.MONITOR,
                rawUrl = "https://ua.example/page",
                cssSelector = "a.story",
                userAgentOverride = "  CustomMonitorUA/3.0\nEvil: 2  ",
            )
            assertTrue(monitorOverrideOutcome is EndpointTestOutcome.Success)

            val feedLegacyOutcome = tester.test(
                role = EndpointRole.FEED,
                rawUrl = "https://ua.example/feed.xml",
                userAgentOverride = null,
            )
            assertTrue(feedLegacyOutcome is EndpointTestOutcome.Success)

            val monitorLegacyOutcome = tester.test(
                role = EndpointRole.MONITOR,
                rawUrl = "https://ua.example/page",
                cssSelector = "a.story",
                userAgentOverride = null,
            )
            assertTrue(monitorLegacyOutcome is EndpointTestOutcome.Success)

            assertEquals(4, fakeFetcher.recordedCalls.size)
            assertEquals("CustomFeedUA/2.0 X-Bad: 1", fakeFetcher.recordedCalls[0].userAgent)
            assertEquals("CustomMonitorUA/3.0 Evil: 2", fakeFetcher.recordedCalls[1].userAgent)
            assertEquals(null, fakeFetcher.recordedCalls[2].userAgent)
            assertEquals("LegacyMonitorUA/1.0", fakeFetcher.recordedCalls[3].userAgent)
        }

    private fun createTester(
        httpFetcher: HttpFetcher,
        monitorUserAgentProvider: () -> String = { "Mozilla/5.0 LiteBoxTest" },
        clock: () -> Long = { 1_750_000_000_000L },
    ): EndpointTester = EndpointTester(
        httpFetcher = httpFetcher,
        parseSyndicationFeedFn = { bytes, sourceUrl, nowMs ->
            parseSyndicationFeed(bytes, sourceUrl, nowMs)
        },
        extractMonitorEntriesFn = { html, pageUrl, cssSelector, nowMs ->
            extractMonitorEntries(html, pageUrl, cssSelector, nowMs)
        },
        monitorUserAgentProvider = monitorUserAgentProvider,
        clock = clock,
        ioDispatcher = testDispatcher,
        defaultDispatcher = testDispatcher,
    )
}
