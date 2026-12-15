package ai.id.vasperalabs.litebox.core.webview

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.litebox_core.ExtractedArticle
import uniffi.litebox_core.PageSourceBundle
import uniffi.litebox_core.extractArticle
import uniffi.litebox_core.extractPageMetadata
import uniffi.litebox_core.extractPageSourceBundle
import uniffi.litebox_core.parseWebManifest
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class PageSourceProcessorTest {
    @Test
    fun processAsync_htmlArticleWithFeedsAndManifest_emitsMetadataManifestAndArticle() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var requestedManifestUrl: String? = null
        var requestedMaxBytes: Long? = null
        val fetcher = object : PageMetadataFetcher {
            override suspend fun fetchManifestJson(url: String, maxBytes: Long): Result<String> {
                requestedManifestUrl = url
                requestedMaxBytes = maxBytes
                return Result.success(
                    """
                    {
                      "name": "Example Journal",
                      "theme_color": "#1E88E5",
                      "background_color": "#FFFFFF",
                      "icons": [
                        { "src": "/icons/icon-192.png", "sizes": "192x192", "type": "image/png" },
                        { "src": "/icons/icon-512.png", "sizes": "512x512", "type": "image/png" }
                      ]
                    }
                    """.trimIndent(),
                )
            }
        }

        val processor = PageSourceProcessor(
            metadataFetcher = fetcher,
            extractMetadataFn = { html, baseUrl -> extractPageMetadata(html, baseUrl) },
            parseManifestFn = { json, manifestUrl -> parseWebManifest(json, manifestUrl) },
            extractArticleFn = { html, baseUrl -> extractArticle(html, baseUrl) },
            defaultDispatcher = dispatcher,
            mainDispatcher = dispatcher,
        )

        val articleParagraphs = List(8) { index ->
            "<p>Paragraph ${index + 1}: Deterministic local-first engineering in Kotlin and Rust keeps browser sandboxes responsive, auditable, and strictly isolated from external telemetry endpoints across mobile devices.</p>"
        }.joinToString("\n")
        val html = """
            <!doctype html>
            <html lang="en">
            <head>
              <meta charset="utf-8">
              <title>Clean-Room Browser Architecture | Example Journal</title>
              <meta name="description" content="How multi-process isolation protects mobile browsing.">
              <meta name="author" content="LiteBox Engineering">
              <link rel="canonical" href="https://example.com/posts/clean-room-architecture">
              <link rel="alternate" type="application/rss+xml" title="RSS" href="/feed.xml">
              <link rel="alternate" type="application/atom+xml" title="Atom" href="https://example.com/atom.xml">
              <link rel="manifest" href="/manifest.webmanifest">
              <link rel="icon" sizes="192x192" href="/icons/icon-192.png">
            </head>
            <body>
              <article>
                <h1>Clean-Room Browser Architecture</h1>
                $articleParagraphs
              </article>
            </body>
            </html>
        """.trimIndent()

        val events = mutableListOf<WebViewPageMetadataEvent>()
        processor.processAsync(
            scope = this,
            url = "https://example.com/posts/clean-room-architecture",
            html = html,
            shouldFetchFaviconsAggressively = true,
        ) { event ->
            events += event
        }
        advanceUntilIdle()

        assertEquals(1, events.size)
        val event = events.single()
        assertEquals("https://example.com/posts/clean-room-architecture", event.pageUrl)
        assertEquals("https://example.com/manifest.webmanifest", requestedManifestUrl)
        assertEquals(PageSourceProcessor.MANIFEST_MAX_BYTES, requestedMaxBytes)
        assertEquals(listOf("https://example.com/feed.xml"), event.metadata.rssFeedUrls)
        assertEquals(listOf("https://example.com/atom.xml"), event.metadata.atomFeedUrls)
        assertEquals("https://example.com/manifest.webmanifest", event.metadata.manifestUrl)

        val manifest = event.manifest
        assertNotNull(manifest)
        assertEquals("#1E88E5", manifest!!.themeColorHex)
        assertEquals("https://example.com/icons/icon-512.png", manifest.bestIconUrl)

        val article = event.article
        assertNotNull(article)
        assertTrue(article!!.wordCount > 0u)
        assertTrue(article.blocks.isNotEmpty())
        assertTrue(article.readingTimeMinutes >= 1u)
    }

    @Test
    fun processAsync_binaryExtensionAndOversizedHtml_skipsArticleAndTruncatesOrDropsOversized() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var extractMetadataInvocations = 0
        var extractArticleInvocations = 0
        val failingFetcher = object : PageMetadataFetcher {
            override suspend fun fetchManifestJson(url: String, maxBytes: Long): Result<String> =
                Result.failure(IOException("manifest fetch failed"))
        }

        val processor = PageSourceProcessor(
            metadataFetcher = failingFetcher,
            extractMetadataFn = { html, baseUrl ->
                extractMetadataInvocations++
                extractPageMetadata(html, baseUrl)
            },
            parseManifestFn = { json, manifestUrl -> parseWebManifest(json, manifestUrl) },
            extractArticleFn = { html, baseUrl ->
                extractArticleInvocations++
                extractArticle(html, baseUrl)
            },
            defaultDispatcher = dispatcher,
            mainDispatcher = dispatcher,
        )

        assertFalse(processor.isReaderEligibleUrl("https://example.com/image.png"))
        assertFalse(processor.isReaderEligibleUrl("https://example.com/report.PDF?download=1"))
        assertFalse(processor.isReaderEligibleUrl("https://example.com/archive.zip"))
        assertFalse(processor.isReaderEligibleUrl("ftp://example.com/article.html"))
        assertTrue(processor.isReaderEligibleUrl("https://example.com/articles/overview"))

        val htmlWithManifest = """
            <html>
              <head>
                <title>Preview Asset</title>
                <link rel="manifest" href="/manifest.json">
              </head>
              <body><article><p>Long enough text that would otherwise be parsed if eligible.</p></article></body>
            </html>
        """.trimIndent()

        val events = mutableListOf<WebViewPageMetadataEvent>()
        processor.processAsync(
            scope = this,
            url = "https://example.com/assets/diagram.png",
            html = htmlWithManifest,
            shouldFetchFaviconsAggressively = true,
        ) { events += it }
        advanceUntilIdle()

        assertEquals(1, events.size)
        assertEquals(1, extractMetadataInvocations)
        assertEquals(0, extractArticleInvocations)
        assertNull(events.single().manifest)
        assertNull(events.single().article)

        processor.processAsync(
            scope = this,
            url = "https://example.com/articles/too-large",
            html = "a".repeat(PageSourceProcessor.MAX_HTML_CHARS + 1),
            shouldFetchFaviconsAggressively = false,
        ) { events += it }
        advanceUntilIdle()

        processor.processAsync(
            scope = this,
            url = "https://example.com/articles/too-large-blank",
            html = " ".repeat(PageSourceProcessor.MAX_HTML_CHARS + 1),
            shouldFetchFaviconsAggressively = false,
        ) { events += it }
        advanceUntilIdle()

        processor.processAsync(
            scope = this,
            url = "about:blank",
            html = "<html><body>blank</body></html>",
            shouldFetchFaviconsAggressively = false,
        ) { events += it }
        advanceUntilIdle()

        assertEquals(1, events.size)
        assertEquals(1, extractMetadataInvocations)
    }

    @Test
    fun processAsync_rapidNavigation_cancelsPriorExtraction() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val firstExtractionStarted = CompletableDeferred<Unit>()
        val allowFirstExtractionToProceed = CompletableDeferred<Unit>()

        val processor = PageSourceProcessor(
            metadataFetcher = null,
            extractMetadataFn = { html, baseUrl -> extractPageMetadata(html, baseUrl) },
            parseManifestFn = { json, manifestUrl -> parseWebManifest(json, manifestUrl) },
            extractArticleFn = { html, baseUrl ->
                if (baseUrl.endsWith("/first")) {
                    firstExtractionStarted.complete(Unit)
                    allowFirstExtractionToProceed.await()
                }
                extractArticle(html, baseUrl)
            },
            defaultDispatcher = dispatcher,
            mainDispatcher = dispatcher,
        )

        val paragraphs = List(6) { index ->
            "<p>Section ${index + 1}: Fast navigation cancellation prevents stale article extraction events from overwriting the active page metadata state.</p>"
        }.joinToString("\n")
        val firstHtml = "<html><head><title>First</title></head><body><article><h1>First</h1>$paragraphs</article></body></html>"
        val secondHtml = "<html><head><title>Second</title></head><body><article><h1>Second</h1>$paragraphs</article></body></html>"

        val emittedEvents = mutableListOf<WebViewPageMetadataEvent>()
        val firstJob = processor.processAsync(
            scope = this,
            url = "https://example.com/first",
            html = firstHtml,
            shouldFetchFaviconsAggressively = false,
        ) { emittedEvents += it }

        runCurrent()
        assertTrue(firstExtractionStarted.isCompleted)

        val secondJob = processor.processAsync(
            scope = this,
            url = "https://example.com/second",
            html = secondHtml,
            shouldFetchFaviconsAggressively = false,
        ) { emittedEvents += it }

        assertTrue(firstJob.isCancelled)
        allowFirstExtractionToProceed.complete(Unit)
        advanceUntilIdle()

        assertTrue(secondJob.isCompleted)
        assertEquals(1, emittedEvents.size)
        assertEquals("https://example.com/second", emittedEvents.single().pageUrl)
        assertNotNull(emittedEvents.single().article)
    }

    @Test
    fun processAsync_whenExtractMetadataThrows_absorbsFailureWithoutCrashingScope() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var uncaughtError: Throwable? = null
        val handler = CoroutineExceptionHandler { _, throwable ->
            uncaughtError = throwable
        }
        val childScope = CoroutineScope(SupervisorJob() + dispatcher + handler)

        val processor = PageSourceProcessor(
            metadataFetcher = null,
            extractMetadataFn = { _, _ -> throw IllegalStateException("metadata extraction failed") },
            parseManifestFn = { json, manifestUrl -> parseWebManifest(json, manifestUrl) },
            extractArticleFn = { html, baseUrl -> extractArticle(html, baseUrl) },
            defaultDispatcher = dispatcher,
            mainDispatcher = dispatcher,
        )

        val emittedEvents = mutableListOf<WebViewPageMetadataEvent>()
        val job = processor.processAsync(
            scope = childScope,
            url = "https://example.com/redirect-target",
            html = "<html><head><title>Redirected</title></head><body><p>Content</p></body></html>",
            shouldFetchFaviconsAggressively = false,
        ) { event ->
            emittedEvents += event
        }
        advanceUntilIdle()

        assertTrue(job.isCompleted)
        assertFalse(job.isCancelled)
        assertNull(uncaughtError)
        assertTrue(emittedEvents.isEmpty())
        childScope.cancel()
    }

    @Test
    fun processAsync_defaultSinglePassBundlePath_extractsArticleOnlyForReaderEligibleUrls() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val bundleCalls = mutableListOf<Pair<String, Boolean>>()
        val processor = PageSourceProcessor(
            metadataFetcher = null,
            parseManifestFn = { json, manifestUrl -> parseWebManifest(json, manifestUrl) },
            defaultDispatcher = dispatcher,
            mainDispatcher = dispatcher,
            extractPageBundleFn = { html, baseUrl, extractReader ->
                bundleCalls += baseUrl to extractReader
                extractPageSourceBundle(html, baseUrl, extractReader)
            },
        )

        val paragraphs = List(8) { index ->
            "<p>Paragraph ${index + 1}: Single-pass bundle extraction parses the HTML document only once in Rust.</p>"
        }.joinToString("\n")
        val html = "<html><head><title>Article | Example</title></head><body><article><h1>Article</h1>$paragraphs</article></body></html>"

        val events = mutableListOf<WebViewPageMetadataEvent>()
        processor.processAsync(
            scope = this,
            url = "https://example.com/posts/single-pass",
            html = html,
            shouldFetchFaviconsAggressively = false,
        ) { events += it }
        advanceUntilIdle()

        processor.processAsync(
            scope = this,
            url = "https://example.com/photo.png",
            html = html,
            shouldFetchFaviconsAggressively = false,
        ) { events += it }
        advanceUntilIdle()

        assertEquals(
            listOf(
                "https://example.com/posts/single-pass" to true,
                "https://example.com/photo.png" to false,
            ),
            bundleCalls,
        )
        assertEquals(2, events.size)
        assertNotNull(events[0].article)
        assertNull(events[1].article)
    }
}
