package ai.id.vasperalabs.litebox.core.rustbridge

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import uniffi.litebox_core.ArchiveExtractOptions
import uniffi.litebox_core.FeedArticleItem
import uniffi.litebox_core.LiteBoxCoreException
import uniffi.litebox_core.UserScriptHeaderEntry
import uniffi.litebox_core.UserScriptMatchDescriptor
import uniffi.litebox_core.UserScriptRecord
import uniffi.litebox_core.UserScriptRunAt
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream
import kotlin.coroutines.CoroutineContext

class RustCoreBridgeFfiTest {
    @Before
    fun setUp() {
        RustCoreBridge.resetForTests()
        ProcessGuard.setProcessNameProviderForTests { "ai.id.vasperalabs.litebox" }
    }

    @After
    fun tearDown() {
        RustCoreBridge.resetForTests()
    }

    @Test
    fun coreVersion_defaultProcess_returnsPackageVersion() {
        assertEquals("0.1.0", RustCoreBridge.coreVersion())
    }

    @Test
    fun blocker_initFromPslBytesAndEngineOperations_filtersExcludedHostsAndAppliesExceptions() {
        assertNull(RustCoreBridge.currentBlockerOrNull())

        val engine = RustCoreBridge.initBlockerFromPslBytes(readRealPslBytes())
        assertSame(engine, RustCoreBridge.currentBlockerOrNull())

        val parsed = engine.parseHostsText(
            "0.0.0.0 localhost\n0.0.0.0 blockedsite.com\n0.0.0.0 telemetry.example.com\n0.0.0.0 tracker.example.org",
        )
        assertEquals(3uL, parsed.hostCount)

        engine.replaceHosts(parsed.hostsNewlineJoined)
        assertEquals(3uL, engine.hostCount())

        engine.setExceptionHosts(listOf("tracker.example.org"))

        assertTrue(engine.isHostBlocked("blockedsite.com", false))
        assertTrue(engine.isHostBlocked("sub.blockedsite.com", true))
        assertFalse(engine.isHostBlocked("sub.blockedsite.com", false))
        assertTrue(engine.isHostBlocked("sub.telemetry.example.com", true))
        assertFalse(engine.isHostBlocked("sub.telemetry.example.com", false))
        assertFalse(engine.isHostBlocked("tracker.example.org", true))
        assertTrue(engine.isBlocked("https://sub.blockedsite.com/ad.js", true))
        assertEquals("example.co.uk", engine.effectiveTldPlusOne("a.b.example.co.uk"))
    }

    @Test
    fun blocker_snapshotCompileAndLoad_roundTripsViaTempFileAndGuardsPhoenix() = runTest {
        assertEquals("content-blocker.bin", RustCoreBridge.CONTENT_BLOCKER_SNAPSHOT_FILENAME)

        val tempDir = Files.createTempDirectory("litebox-blocker-ffi-test").toFile()
        try {
            val snapshotFile = File(tempDir, RustCoreBridge.CONTENT_BLOCKER_SNAPSHOT_FILENAME)
            val context = allocateStubContext()

            val countingDefault = CountingDispatcher(StandardTestDispatcher(testScheduler))
            val countingIo = CountingDispatcher(StandardTestDispatcher(testScheduler))
            RustCoreBridge.setDispatchersForTests(default = countingDefault, io = countingIo)

            RustCoreBridge.initBlockerFromPslBytes(readRealPslBytes())
            assertFalse(RustCoreBridge.isBlockerSnapshotBacked(context))

            val compiledCount = RustCoreBridge.compileAndWriteBlockedSnapshot(
                context = context,
                snapshotFile = snapshotFile,
                mergedHostsNewlineSeparated = "blockedsite.com\ntracker.co.uk\ntelemetry.example.com\nallowed.tracker.co.uk\n",
                exceptionHosts = listOf("allowed.tracker.co.uk", "safe.telemetry.example.com"),
            )
            assertEquals(4uL, compiledCount)
            assertTrue(snapshotFile.isFile)
            assertTrue(RustCoreBridge.isBlockerSnapshotBacked(context))
            assertEquals(4uL, RustCoreBridge.blockedHostCount(context))
            assertTrue(RustCoreBridge.isRequestHostBlocked(context, "sub.blockedsite.com", true))
            assertFalse(RustCoreBridge.isRequestHostBlocked(context, "allowed.tracker.co.uk", true))

            RustCoreBridge.resetForTests()
            ProcessGuard.setProcessNameProviderForTests { "ai.id.vasperalabs.litebox" }
            RustCoreBridge.setDispatchersForTests(default = countingDefault, io = countingIo)
            RustCoreBridge.initBlockerFromPslBytes(readRealPslBytes())
            assertFalse(RustCoreBridge.isBlockerSnapshotBacked(context))

            RustCoreBridge.loadBlockedSnapshot(context, snapshotFile)
            assertTrue(RustCoreBridge.isBlockerSnapshotBacked(context))
            assertEquals(4uL, RustCoreBridge.blockedHostCount(context))
            assertTrue(RustCoreBridge.isRequestHostBlocked(context, "sub.tracker.co.uk", true))
            assertFalse(RustCoreBridge.isRequestHostBlocked(context, "allowed.tracker.co.uk", true))
            assertTrue(RustCoreBridge.isRequestHostBlocked(context, "a.b.telemetry.example.com", true))
            assertFalse(RustCoreBridge.isRequestHostBlocked(context, "cdn.safe.telemetry.example.com", true))
            assertFalse(RustCoreBridge.isRequestHostBlocked(context, "a.b.telemetry.example.com", false))
            assertEquals(2, countingIo.dispatchCount.get())
            assertEquals(0, countingDefault.dispatchCount.get())
        } finally {
            tempDir.deleteRecursively()
        }
    }

    @Test
    fun tracking_cleanUrlAndStripParams_unwrapsGoogleRedirectAndStripsTrackers() {
        val rawUrl =
            "https://www.google.com/url?q=https%3A%2F%2Fnews.example.com%2Fp%3Futm_source%3Dx%26fbclid%3D1%26id%3D9&sa=t"

        val cleaned = RustCoreBridge.cleanUrl(rawUrl)
        assertEquals("https://news.example.com/p?id=9", cleaned.cleanedUrl)
        assertTrue(cleaned.changed)
        assertTrue(cleaned.removedParamCount >= 2u)
        assertEquals("news.example.com", cleaned.finalHost)
        assertEquals("https://news.example.com/p?id=9", RustCoreBridge.stripTrackingParams(rawUrl))
    }

    @Test
    fun userscript_parseSerializeValidateMatchSelect_preservesMetadataAndFilters() = runTest {
        val rawSource = """
            // ==UserScript==
            // @name Night Reader
            // @match https://example.com/*
            // @exclude https://example.com/private/*
            // @run-at document-end
            // @grant none
            // ==/UserScript==
            console.log('night');
        """.trimIndent()

        val parsed = RustCoreBridge.parseUserscript(rawSource, "night-reader.user.js")
        assertEquals("night-reader.user.js", parsed.fileName)
        assertEquals("Night Reader", parsed.displayName)
        assertEquals(UserScriptRunAt.DOCUMENT_END, parsed.runAt)
        assertTrue(parsed.isCompatible)

        val serialized = RustCoreBridge.serializeUserscript(parsed)
        val reparsed = RustCoreBridge.parseUserscript(serialized, parsed.fileName)
        assertEquals(parsed.displayName, reparsed.displayName)
        assertEquals(parsed.runAt, reparsed.runAt)
        assertEquals(parsed.script, reparsed.script)
        assertEquals(parsed.headers, reparsed.headers)

        assertTrue(RustCoreBridge.validateUserscriptCompatibility(parsed.headers))
        assertFalse(
            RustCoreBridge.validateUserscriptCompatibility(
                listOf(
                    UserScriptHeaderEntry(
                        key = "@require",
                        values = listOf("https://cdn.example.com/lib.js"),
                    ),
                ),
            ),
        )

        assertTrue(RustCoreBridge.matchUserscriptUrl("https://example.com/article", "https://example.com/*"))
        assertFalse(RustCoreBridge.matchUserscriptUrl("https://other.org/article", "https://example.com/*"))
        assertTrue(RustCoreBridge.matchUserscriptUrl("https://sub.пример.рф/page", "https://*.пример.рф/*"))
        assertTrue(RustCoreBridge.matchUserscriptUrl("https://bücher.example/catalog", "https://Bücher.Example/*"))
        assertFalse(RustCoreBridge.matchUserscriptUrl("https://other-пример.рф/page", "https://*.пример.рф/*"))

        val matching = RustCoreBridge.selectMatchingScripts(
            scripts = listOf(parsed),
            pageUrl = "https://example.com/article",
            runAt = UserScriptRunAt.DOCUMENT_END,
        )
        assertEquals(1, matching.size)
        assertTrue(
            RustCoreBridge.selectMatchingScripts(
                scripts = listOf(parsed),
                pageUrl = "https://example.com/private/settings",
                runAt = UserScriptRunAt.DOCUMENT_END,
            ).isEmpty(),
        )
        assertTrue(
            RustCoreBridge.selectMatchingScripts(
                scripts = listOf(parsed),
                pageUrl = "https://example.com/article",
                runAt = UserScriptRunAt.DOCUMENT_START,
            ).isEmpty(),
        )
    }

    @Test
    fun readability_extractArticleMetadataAndManifest_computesWpmAndThrowsTypedErrors() = runTest {
        val articleHtml = """
            <!doctype html>
            <html>
              <head>
                <title>Offline Browser Architecture | LiteBox Engineering</title>
                <meta name="description" content="How sandbox isolation works"/>
                <link rel="manifest" href="/app.webmanifest"/>
                <link rel="alternate" type="application/rss+xml" href="/rss.xml"/>
                <link rel="alternate" type="application/atom+xml" href="/atom.xml"/>
              </head>
              <body>
                <article class="post-content">
                  <h1>Offline Browser Architecture</h1>
                  <p>Modern mobile browsers benefit from deterministic native libraries that isolate parsing, filtering, and archive decryption away from untrusted content processes while maintaining fast startup and predictable memory bounds.</p>
                </article>
              </body>
            </html>
        """.trimIndent()

        val article = RustCoreBridge.extractArticle(articleHtml, "https://example.com/post")
        assertTrue(article.wordCount > 0u)
        assertEquals(1u, article.readingTimeMinutes)
        assertTrue(article.blocks.isNotEmpty())

        try {
            RustCoreBridge.extractArticle(articleHtml, "ftp://example.com/post")
            fail("Expected LiteBoxCoreException.InvalidUrl for ftp:// baseUrl")
        } catch (expected: LiteBoxCoreException.InvalidUrl) {
            assertTrue(expected.reason.isNotBlank())
        }

        val metadataHtml = """
            <!doctype html>
            <html>
              <head>
                <title>Breaking Story Headline Here | Daily Gazette</title>
                <link rel="manifest" href="/app.webmanifest"/>
                <link rel="alternate" type="application/rss+xml" href="/rss.xml"/>
                <link rel="alternate" type="application/atom+xml" href="/atom.xml"/>
              </head>
              <body></body>
            </html>
        """.trimIndent()
        val metadata = RustCoreBridge.extractPageMetadata(metadataHtml, "https://example.com/post")
        assertEquals("Breaking Story Headline Here", metadata.title)
        assertEquals(listOf("https://example.com/rss.xml"), metadata.rssFeedUrls)
        assertEquals(listOf("https://example.com/atom.xml"), metadata.atomFeedUrls)
        assertEquals("https://example.com/app.webmanifest", metadata.manifestUrl)

        val validManifest = """
            {
              "name": "LiteBox Reader",
              "icons": [
                { "src": "/icons/48.png", "sizes": "48x48" },
                { "src": "/icons/192.png", "sizes": "96x96 192x192" }
              ]
            }
        """.trimIndent()
        val manifestResult = RustCoreBridge.parseWebManifest(validManifest, "https://example.com/app.webmanifest")
        assertEquals("LiteBox Reader", manifestResult.name)
        assertEquals("https://example.com/icons/192.png", manifestResult.bestIconUrl)

        try {
            RustCoreBridge.parseWebManifest("{invalid", "https://example.com/app.webmanifest")
            fail("Expected LiteBoxCoreException.InvalidManifest for invalid JSON")
        } catch (expected: LiteBoxCoreException.InvalidManifest) {
            assertTrue(expected.reason.isNotBlank())
        }
    }

    @Test
    fun feeds_parseFeedExtractMonitorAndDedup_normalizesAndDeduplicates() = runTest {
        val rssXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <rss version="2.0">
              <channel>
                <title>LiteBox News</title>
                <link>https://example.com/</link>
                <item>
                  <title>Offline RSS Parser Launch</title>
                  <link>/posts/rss-launch</link>
                  <description>Deterministic RSS parsing in Rust.</description>
                </item>
              </channel>
            </rss>
        """.trimIndent().toByteArray()

        val nowMs = 1_733_616_000_000L
        val feedItems = RustCoreBridge.parseSyndicationFeed(rssXml, "https://example.com/rss.xml", nowMs)
        assertEquals(1, feedItems.size)
        assertEquals("Offline RSS Parser Launch", feedItems.first().title)
        assertEquals("https://example.com/posts/rss-launch", feedItems.first().url)

        val monitorHtml = """
            <html><body>
              <section>
                <article class="entry"><a href="/m/1">First Monitored Item</a><img src="/thumb.png"/></article>
                <article class="entry"><a href="/m/2">Second Monitored Item</a></article>
              </section>
            </body></html>
        """.trimIndent()
        val selectedMonitor = RustCoreBridge.extractMonitorEntries(
            html = monitorHtml,
            pageUrl = "https://example.com/news",
            cssSelector = "article.entry",
            nowMs = nowMs,
        )
        assertEquals(2, selectedMonitor.size)
        assertEquals("https://example.com/m/1", selectedMonitor[0].url)
        assertEquals("https://example.com/thumb.png", selectedMonitor[0].imageUrl)
        assertEquals(nowMs, selectedMonitor[0].publishedAtMs)

        val wildcardMonitor = RustCoreBridge.extractMonitorEntries(
            html = monitorHtml,
            pageUrl = "https://example.com/news",
            cssSelector = null,
            nowMs = nowMs,
        )
        assertTrue(wildcardMonitor.isNotEmpty())

        val candidates = listOf(
            FeedArticleItem(
                title = "Offline RSS Parser Launch!",
                description = null,
                url = "https://example.com/posts/1",
                imageUrl = null,
                publishedAtMs = nowMs,
            ),
            FeedArticleItem(
                title = "Distinct Hardware Security Audit Report",
                description = null,
                url = "https://example.com/posts/2",
                imageUrl = null,
                publishedAtMs = nowMs,
            ),
        )
        val deduplicated = RustCoreBridge.deduplicateEntries(
            candidates = candidates,
            existingTitles = listOf("Offline RSS Parser Launch"),
        )
        assertEquals(1, deduplicated.size)
        assertEquals("Distinct Hardware Security Audit Report", deduplicated.single().title)
    }

    @Test
    fun backup_plainAndEncryptedArchivesAndDigests_enforceSecurityGuards() = runTest {
        val defaultOptions = RustCoreBridge.defaultArchiveExtractOptions()
        assertNull(defaultOptions.passphrase)
        assertEquals(64u, defaultOptions.maxEntries)
        assertEquals(16UL * 1024UL * 1024UL, defaultOptions.maxUncompressedBytes)

        val manifestJson =
            """{"manifest_version":5,"name":"LiteBox News","start_url":"https://news.example.com/","key":"news-1234abcd"}"""
        val iconBytes = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

        val plainArchive = RustCoreBridge.createLiteboxArchive(manifestJson, iconBytes, passphrase = null)
        val extractedPlain = RustCoreBridge.extractLiteboxArchive(plainArchive)
        assertTrue(extractedPlain.manifestJson.contains("LiteBox News"))
        assertArrayEquals(iconBytes, extractedPlain.iconPngBytes)
        assertEquals(2.toUByte(), extractedPlain.iconSourceStep)

        val passphrase = "correct-horse-battery-staple"
        val encryptedArchive = RustCoreBridge.createLiteboxArchive(manifestJson, iconBytes, passphrase)
        assertEquals("LBENC1\u0000\u0000", encryptedArchive.copyOfRange(0, 8).decodeToString())

        val extractedEncrypted = RustCoreBridge.extractLiteboxArchive(
            archiveBytes = encryptedArchive,
            options = RustCoreBridge.defaultArchiveExtractOptions(passphrase = passphrase),
        )
        assertArrayEquals(iconBytes, extractedEncrypted.iconPngBytes)
        assertEquals(2.toUByte(), extractedEncrypted.iconSourceStep)

        try {
            RustCoreBridge.extractLiteboxArchive(
                archiveBytes = encryptedArchive,
                options = RustCoreBridge.defaultArchiveExtractOptions(passphrase = "wrong-passphrase"),
            )
            fail("Expected LiteBoxCoreException.DecryptionFailed")
        } catch (_: LiteBoxCoreException.DecryptionFailed) {
            // Expected typed decryption failure
        }

        val traversalZipBytes = ByteArrayOutputStream().use { baos ->
            ZipOutputStream(baos).use { zos ->
                zos.putNextEntry(ZipEntry("../evil.txt"))
                zos.write("blocked".toByteArray())
                zos.closeEntry()
            }
            baos.toByteArray()
        }
        try {
            RustCoreBridge.extractLiteboxArchive(traversalZipBytes)
            fail("Expected LiteBoxCoreException.ArchiveSecurityViolation")
        } catch (expected: LiteBoxCoreException.ArchiveSecurityViolation) {
            assertTrue(expected.reason.isNotBlank())
        }

        val payload = "hello".toByteArray()
        val helloSha256 = "2cf24dba5fb0a30e26e83b2ac5b9e29e1b161e5c1fa7425e73043362938b9824"
        val helloMd5 = "5d41402abc4b2a76b9719d911017c592"
        assertTrue(RustCoreBridge.verifySha256(payload, helloSha256))
        assertFalse(RustCoreBridge.verifySha256(payload, "0".repeat(64)))
        assertTrue(RustCoreBridge.verifyMd5(payload, helloMd5))
        assertFalse(RustCoreBridge.verifyMd5(payload, "0".repeat(32)))
        assertTrue(RustCoreBridge.verifyChecksums(payload, helloSha256, helloMd5))
        assertTrue(RustCoreBridge.verifyChecksums(payload, helloSha256, null))
        assertTrue(RustCoreBridge.verifyChecksums(payload, null, helloMd5))
        assertFalse(RustCoreBridge.verifyChecksums(payload, helloSha256, "0".repeat(32)))

        val checksumDir = Files.createTempDirectory("litebox-checksum-test").toFile()
        try {
            val regularFile = File(checksumDir, "payload.bin").apply { writeBytes(payload) }
            val symlinkPath = File(checksumDir, "payload.link").toPath()
            Files.createSymbolicLink(symlinkPath, regularFile.toPath())

            assertTrue(RustCoreBridge.verifyFileChecksums(regularFile.absolutePath, helloSha256, helloMd5))
            assertFalse(RustCoreBridge.verifyFileChecksums(regularFile.absolutePath, "0".repeat(64), helloMd5))
            assertFalse(RustCoreBridge.verifyFileChecksums(symlinkPath.toAbsolutePath().toString(), helloSha256, helloMd5))
        } finally {
            checksumDir.deleteRecursively()
        }
    }

    @Test
    fun stage3AdditiveExports_andBlockerCacheInvalidation_workAccurately() = runTest {
        val context = allocateStubContext()
        val engine = RustCoreBridge.initBlockerFromPslBytes(readRealPslBytes())
        RustCoreBridge.replaceBlockedHosts(context, "blockedsite.com\ntracker.example.org")

        assertTrue(RustCoreBridge.isRequestHostBlocked(context, "blockedsite.com", true))
        assertTrue(RustCoreBridge.isRequestHostBlocked(context, "BLOCKEDSITE.COM.", true))
        assertFalse(RustCoreBridge.isRequestHostBlocked(context, "blockedsite.com..", true))
        assertEquals(
            engine.isHostBlocked("blockedsite.com..", true),
            RustCoreBridge.isRequestHostBlocked(context, "blockedsite.com..", true),
        )
        assertTrue(RustCoreBridge.isUrlBlocked(context, "https://sub.blockedsite.com/a.js", true))
        assertEquals("example.co.uk", RustCoreBridge.effectiveTldPlusOne(context, "A.B.EXAMPLE.CO.UK."))
        assertNull(RustCoreBridge.effectiveTldPlusOne(context, "127.0.0.1"))

        // Exception mutation immediately invalidates cached hits.
        RustCoreBridge.setExceptionHosts(context, listOf("blockedsite.com"))
        assertFalse(RustCoreBridge.isRequestHostBlocked(context, "blockedsite.com", true))
        assertFalse(RustCoreBridge.isUrlBlocked(context, "https://sub.blockedsite.com/a.js", true))

        // Host replacement immediately updates cached results.
        RustCoreBridge.replaceBlockedHosts(context, "newblocked.example")
        assertTrue(RustCoreBridge.isRequestHostBlocked(context, "newblocked.example", true))
        assertFalse(RustCoreBridge.isRequestHostBlocked(context, "tracker.example.org", true))

        // Snapshot compile and load also invalidate lookup caches cleanly.
        val snapDir = Files.createTempDirectory("litebox-cache-snap").toFile()
        try {
            val snapFile = File(snapDir, "snap.bin")
            RustCoreBridge.compileAndWriteBlockedSnapshot(context, snapFile, "snaponly.example", emptyList())
            assertTrue(RustCoreBridge.isRequestHostBlocked(context, "snaponly.example", true))
            assertFalse(RustCoreBridge.isRequestHostBlocked(context, "newblocked.example", true))

            val altFile = File(snapDir, "alt.bin")
            RustCoreBridge.compileAndWriteBlockedSnapshot(context, altFile, "alt.example", emptyList())
            assertFalse(RustCoreBridge.isRequestHostBlocked(context, "snaponly.example", true))
            RustCoreBridge.loadBlockedSnapshot(context, snapFile)
            assertTrue(RustCoreBridge.isRequestHostBlocked(context, "snaponly.example", true))
            assertFalse(RustCoreBridge.isRequestHostBlocked(context, "alt.example", true))
        } finally {
            snapDir.deleteRecursively()
        }

        // selectMatchingScriptIndices (single phase + null all phases)
        val descriptors = listOf(
            UserScriptMatchDescriptor(
                runAt = UserScriptRunAt.DOCUMENT_START,
                headers = listOf(UserScriptHeaderEntry(key = "@match", values = listOf("https://example.com/*"))),
                isCompatible = true,
            ),
            UserScriptMatchDescriptor(
                runAt = UserScriptRunAt.DOCUMENT_END,
                headers = listOf(UserScriptHeaderEntry(key = "@match", values = listOf("https://example.com/*"))),
                isCompatible = true,
            ),
            UserScriptMatchDescriptor(
                runAt = UserScriptRunAt.DOCUMENT_IDLE,
                headers = listOf(UserScriptHeaderEntry(key = "@match", values = listOf("https://other.example/*"))),
                isCompatible = true,
            ),
        )
        assertEquals(
            listOf(1),
            RustCoreBridge.selectMatchingScriptIndices(
                descriptors,
                "https://example.com/path",
                UserScriptRunAt.DOCUMENT_END,
            ),
        )
        assertEquals(
            listOf(0, 1),
            RustCoreBridge.selectMatchingScriptIndices(descriptors, "https://example.com/path", null),
        )

        // extractPageSourceBundle (metadata-only vs metadata+article)
        val paragraphs = List(8) { idx ->
            "<p>Paragraph ${idx + 1}: Single-pass readability extraction avoids parsing the full HTML DOM twice across FFI.</p>"
        }.joinToString("\n")
        val bundleHtml = "<html><head><title>Bundle | Site</title></head><body><article><h1>Bundle</h1>$paragraphs</article></body></html>"
        val metaOnly = RustCoreBridge.extractPageSourceBundle(bundleHtml, "https://example.com/a", false)
        assertEquals("Bundle", metaOnly.metadata.title)
        assertNull(metaOnly.article)
        val withArticle = RustCoreBridge.extractPageSourceBundle(bundleHtml, "https://example.com/a", true)
        assertEquals("Bundle", withArticle.metadata.title)
        assertTrue((withArticle.article?.wordCount ?: 0u) > 0u)

        // deduplicateTitleIndices
        assertEquals(
            listOf(1),
            RustCoreBridge.deduplicateTitleIndices(
                candidateTitles = listOf("Existing Story Headline", "Completely Distinct Breaking Report"),
                existingTitles = listOf("Existing Story Headline"),
            ),
        )

        // Warm caches in :phoenix must still reject immediately before consulting cached entries.
        val cleaned = RustCoreBridge.cleanUrl("https://example.com/?utm_source=test")
        assertEquals("https://example.com/", cleaned.cleanedUrl)
        val ua = RustCoreBridge.resolveUserAgent("135", null, false)
        assertTrue(ua.userAgent.isNotEmpty())
        ProcessGuard.setProcessNameProviderForTests { "ai.id.vasperalabs.litebox:phoenix" }
        assertThrowsPhoenixIllegalStateSync { RustCoreBridge.cleanUrl("https://example.com/?utm_source=test") }
        assertThrowsPhoenixIllegalStateSync { RustCoreBridge.resolveUserAgent("135", null, false) }
        assertThrowsPhoenixIllegalStateSync { RustCoreBridge.isRequestHostBlocked(context, "snaponly.example", true) }
        assertThrowsPhoenixIllegalStateSync { RustCoreBridge.isUrlBlocked(context, "https://sub.blockedsite.com/a.js", true) }
        assertThrowsPhoenixIllegalStateSync { RustCoreBridge.effectiveTldPlusOne(context, "A.B.EXAMPLE.CO.UK.") }
    }

    @Test
    fun utils_allHelpers_behaveDeterministically() {
        val key = RustCoreBridge.generateLiteAppKey("https://News.Example.com/app")
        assertTrue(key.startsWith("news.example.com-"))
        assertEquals(8, key.substringAfter("news.example.com-").length)

        assertEquals("My App v1 test", RustCoreBridge.sanitizeFilename("  My: App / v1? [test]  "))
        assertEquals("", RustCoreBridge.sanitizeFilename(".."))
        assertEquals("", RustCoreBridge.sanitizeFilename("."))
        assertEquals("report.tar.gz", RustCoreBridge.sanitizeFilename("..report.tar.gz.."))
        assertEquals("etc passwd", RustCoreBridge.sanitizeFilename("../etc/passwd"))
        assertEquals("a b c.pdf", RustCoreBridge.sanitizeFilename("a\u0000b\nc.pdf"))
        assertEquals("report.pdf", RustCoreBridge.sanitizeFilename("report.pdf"))
        assertEquals(
            "https://example.com/a?b=1#top",
            RustCoreBridge.extractFirstUrl("Check https://example.com/a?b=1#top now"),
        )
        assertNull(RustCoreBridge.extractFirstUrl("no url present"))

        val searchTemplate = "https://duckduckgo.com/?q=%s"
        RustCoreBridge.initBlockerFromPslBytes(readRealPslBytes())
        assertEquals(
            "https://example.co.uk",
            RustCoreBridge.normalizeUrlOrSearch("example.co.uk", searchTemplate),
        )
        assertEquals(
            "https://duckduckgo.com/?q=unknown%20query",
            RustCoreBridge.normalizeUrlOrSearch("unknown query", searchTemplate),
        )
        assertEquals(
            "https://example.com",
            RustCoreBridge.normalizeUrlOrSearch("example.com", searchTemplate, blocker = null),
        )
        assertEquals(
            "https://en.wikipedia.org/wiki/Rust_(programming_language)",
            RustCoreBridge.normalizeUrlOrSearch(
                "https://en.wikipedia.org/wiki/Rust_(programming_language)",
                searchTemplate,
            ),
        )
        assertEquals(
            "https://example.com/news/café",
            RustCoreBridge.normalizeUrlOrSearch("https://example.com/news/café", searchTemplate),
        )
        assertEquals(
            "https://[::1]:8080/health",
            RustCoreBridge.normalizeUrlOrSearch("[::1]:8080/health", searchTemplate),
        )
        assertEquals(
            "http://localhost:8080/api",
            RustCoreBridge.normalizeUrlOrSearch("http://localhost:8080/api", searchTemplate),
        )
        assertEquals(
            "https://en.wikipedia.org/wiki/Rust_(programming_language)",
            RustCoreBridge.extractFirstUrl("Check https://en.wikipedia.org/wiki/Rust_(programming_language) now!"),
        )

        val md5 = RustCoreBridge.urlCacheMd532("")
        assertEquals("d41d8cd98f00b204e9800998ecf8427e", md5)
        assertEquals(32, md5.length)

        assertEquals(192u, RustCoreBridge.parseIconSize("48x48 192x192"))
        assertEquals(0u, RustCoreBridge.parseIconSize(null))

        val desktopUa = RustCoreBridge.resolveUserAgent("131", "desktop")
        assertEquals("?0", desktopUa.secChUaMobile)
        assertEquals("\"Linux\"", desktopUa.secChUaPlatform)
        assertTrue(desktopUa.userAgent.contains("Chrome/131.0.0.0"))

        val mobileUa = RustCoreBridge.resolveUserAgent("135", null)
        assertTrue(mobileUa.userAgent.contains("Linux; Android 10; K"))
        assertTrue(mobileUa.sendClientHints)
        assertFalse(mobileUa.needsJsSync)

        val desktopOverride = RustCoreBridge.resolveUserAgent("135", "mobile", desktopMode = true)
        assertEquals("?0", desktopOverride.secChUaMobile)
        assertEquals("\"Linux\"", desktopOverride.secChUaPlatform)
        assertTrue(desktopOverride.userAgent.contains("Chrome/135.0.0.0"))
        assertTrue(desktopOverride.needsJsSync)
        assertEquals("Linux x86_64", desktopOverride.jsPlatform)

        val firefoxUa = RustCoreBridge.resolveUserAgent(
            "135",
            "Mozilla/5.0 (X11; Linux x86_64; rv:136.0) Gecko/20100101 Firefox/136.0",
        )
        assertFalse(firefoxUa.sendClientHints)
        assertTrue(firefoxUa.hideUserAgentData)
        assertEquals("", firefoxUa.secChUa)
    }

    @Test
    fun suspendMethods_dispatchViaInjectedDefaultDispatcher() = runTest {
        val countingDefault = CountingDispatcher(StandardTestDispatcher(testScheduler))
        val countingIo = CountingDispatcher(StandardTestDispatcher(testScheduler))
        RustCoreBridge.setDispatchersForTests(default = countingDefault, io = countingIo)

        val nowMs = 1_733_616_000_000L
        val script = RustCoreBridge.parseUserscript(
            rawSource = "// ==UserScript==\n// @name S\n// ==/UserScript==\nconsole.log(1);",
            fileName = null,
        )
        assertEquals("S", script.displayName)

        val articleHtml = "<html><body><article><p>Sufficient readable text content across several words for dispatcher testing in LiteBox reader mode.</p></article></body></html>"
        val article = RustCoreBridge.extractArticle(articleHtml, "https://example.com/a")
        assertTrue(article.wordCount > 0u)

        val metadata = RustCoreBridge.extractPageMetadata(articleHtml, "https://example.com/a")
        assertEquals("https://example.com/a", metadata.canonicalUrl)

        val manifest = RustCoreBridge.parseWebManifest("""{"name":"App"}""", "https://example.com/m.json")
        assertEquals("App", manifest.name)

        val rssBytes = """<?xml version="1.0"?><rss version="2.0"><channel><title>F</title><item><title>Item</title><link>https://example.com/1</link></item></channel></rss>""".toByteArray()
        val feedItems = RustCoreBridge.parseSyndicationFeed(rssBytes, "https://example.com/rss.xml", nowMs)
        assertEquals(1, feedItems.size)

        val monitorItems = RustCoreBridge.extractMonitorEntries(
            html = "<html><body><p class='m'>Entry</p></body></html>",
            pageUrl = "https://example.com/m",
            cssSelector = "p.m",
            nowMs = nowMs,
        )
        assertEquals(1, monitorItems.size)

        val deduped = RustCoreBridge.deduplicateEntries(monitorItems, emptyList())
        assertEquals(1, deduped.size)

        val archiveBytes = RustCoreBridge.createLiteboxArchive(
            manifestJson = """{"manifest_version":5,"name":"App","start_url":"https://example.com/"}""",
            iconPngBytes = null,
            passphrase = null,
        )
        val extracted = RustCoreBridge.extractLiteboxArchive(archiveBytes)
        assertTrue(extracted.manifestJson.contains("App"))

        assertEquals(9, countingDefault.dispatchCount.get())
        assertEquals(0, countingIo.dispatchCount.get())

        RustCoreBridge.resetForTests()
        ProcessGuard.setProcessNameProviderForTests { "ai.id.vasperalabs.litebox" }
        RustCoreBridge.extractPageMetadata(articleHtml, "https://example.com/a")
        assertEquals(9, countingDefault.dispatchCount.get())
    }

    @Test
    fun allEntryPoints_phoenixProcess_throwIllegalStateWithoutDispatching() = runTest {
        val countingDefault = CountingDispatcher(Dispatchers.Default)
        val countingIo = CountingDispatcher(Dispatchers.IO)
        RustCoreBridge.setDispatchersForTests(default = countingDefault, io = countingIo)
        ProcessGuard.setProcessNameProviderForTests { "ai.id.vasperalabs.litebox:phoenix" }

        val dummyScript = UserScriptRecord(
            fileName = "test.user.js",
            displayName = "Test",
            runAt = UserScriptRunAt.DOCUMENT_END,
            headers = emptyList(),
            script = "",
            iconUrl = null,
            isCompatible = true,
        )
        val dummyFeedItem = FeedArticleItem(
            title = "Item",
            description = null,
            url = "https://example.com/1",
            imageUrl = null,
            publishedAtMs = 0L,
        )
        val dummyExtractOptions = ArchiveExtractOptions(
            passphrase = null,
            maxEntries = 64u,
            maxUncompressedBytes = 1024uL,
        )

        assertThrowsPhoenixIllegalStateSync { RustCoreBridge.coreVersion() }
        assertThrowsPhoenixIllegalStateSync { RustCoreBridge.initBlockerFromPslBytes(ByteArray(0)) }
        assertThrowsPhoenixIllegalStateSync { RustCoreBridge.currentBlockerOrNull() }
        val dummyContext = allocateStubContext()
        val dummySnapshotFile = File("content-blocker.bin")
        assertThrowsPhoenixIllegalState {
            RustCoreBridge.compileAndWriteBlockedSnapshot(dummyContext, dummySnapshotFile, "", emptyList())
        }
        assertThrowsPhoenixIllegalState {
            RustCoreBridge.loadBlockedSnapshot(dummyContext, dummySnapshotFile)
        }
        assertThrowsPhoenixIllegalStateSync {
            RustCoreBridge.isBlockerSnapshotBacked(dummyContext)
        }
        assertThrowsPhoenixIllegalStateSync { RustCoreBridge.cleanUrl("https://example.com/?utm_source=1") }
        assertThrowsPhoenixIllegalStateSync { RustCoreBridge.stripTrackingParams("https://example.com/?utm_source=1") }
        assertThrowsPhoenixIllegalState { RustCoreBridge.parseUserscript("console.log(1);", null) }
        assertThrowsPhoenixIllegalStateSync { RustCoreBridge.serializeUserscript(dummyScript) }
        assertThrowsPhoenixIllegalStateSync { RustCoreBridge.validateUserscriptCompatibility(emptyList()) }
        assertThrowsPhoenixIllegalStateSync {
            RustCoreBridge.matchUserscriptUrl("https://example.com/", "https://example.com/*")
        }
        assertThrowsPhoenixIllegalStateSync {
            RustCoreBridge.selectMatchingScripts(
                listOf(dummyScript),
                "https://example.com/",
                UserScriptRunAt.DOCUMENT_END,
            )
        }
        assertThrowsPhoenixIllegalStateSync {
            RustCoreBridge.selectMatchingScriptIndices(
                emptyList(),
                "https://example.com/",
                null,
            )
        }
        assertThrowsPhoenixIllegalState {
            RustCoreBridge.extractArticle("<html><body><p>Text</p></body></html>", "https://example.com/")
        }
        assertThrowsPhoenixIllegalState {
            RustCoreBridge.extractPageSourceBundle("<html></html>", "https://example.com/", true)
        }
        assertThrowsPhoenixIllegalState {
            RustCoreBridge.extractPageMetadata("<html></html>", "https://example.com/")
        }
        assertThrowsPhoenixIllegalState {
            RustCoreBridge.parseWebManifest("{}", "https://example.com/manifest.json")
        }
        assertThrowsPhoenixIllegalState {
            RustCoreBridge.parseSyndicationFeed(ByteArray(0), "https://example.com/rss.xml", 0L)
        }
        assertThrowsPhoenixIllegalState {
            RustCoreBridge.extractMonitorEntries("<html></html>", "https://example.com/", null, 0L)
        }
        assertThrowsPhoenixIllegalState {
            RustCoreBridge.deduplicateEntries(listOf(dummyFeedItem), emptyList())
        }
        assertThrowsPhoenixIllegalState {
            RustCoreBridge.deduplicateTitleIndices(emptyList(), emptyList())
        }
        assertThrowsPhoenixIllegalStateSync { RustCoreBridge.defaultArchiveExtractOptions() }
        assertThrowsPhoenixIllegalState { RustCoreBridge.createLiteboxArchive("{}", null, null) }
        assertThrowsPhoenixIllegalState {
            RustCoreBridge.extractLiteboxArchive(ByteArray(0), dummyExtractOptions)
        }
        assertThrowsPhoenixIllegalState {
            RustCoreBridge.extractLiteboxArchive(ByteArray(0))
        }
        assertThrowsPhoenixIllegalStateSync { RustCoreBridge.verifyChecksums(ByteArray(0), null, null) }
        assertThrowsPhoenixIllegalStateSync { RustCoreBridge.verifyFileChecksums("/tmp/a", null, null) }
        assertThrowsPhoenixIllegalStateSync { RustCoreBridge.verifySha256(ByteArray(0), "0".repeat(64)) }
        assertThrowsPhoenixIllegalStateSync { RustCoreBridge.verifyMd5(ByteArray(0), "0".repeat(32)) }
        assertThrowsPhoenixIllegalStateSync { RustCoreBridge.generateLiteAppKey("https://example.com/") }
        assertThrowsPhoenixIllegalStateSync { RustCoreBridge.sanitizeFilename("name") }
        assertThrowsPhoenixIllegalStateSync { RustCoreBridge.extractFirstUrl("https://example.com/") }
        assertThrowsPhoenixIllegalStateSync {
            RustCoreBridge.normalizeUrlOrSearch("example.com", "https://duckduckgo.com/?q=%s", null)
        }
        assertThrowsPhoenixIllegalStateSync {
            RustCoreBridge.normalizeUrlOrSearch("example.com", "https://duckduckgo.com/?q=%s")
        }
        assertThrowsPhoenixIllegalStateSync { RustCoreBridge.urlCacheMd532("https://example.com/") }
        assertThrowsPhoenixIllegalStateSync { RustCoreBridge.parseIconSize("48x48") }
        assertThrowsPhoenixIllegalStateSync { RustCoreBridge.resolveUserAgent("131", null) }
        assertThrowsPhoenixIllegalStateSync { RustCoreBridge.resolveUserAgent("131", null, desktopMode = true) }

        assertEquals(0, countingDefault.dispatchCount.get())
        assertEquals(0, countingIo.dispatchCount.get())
    }

    private fun readRealPslBytes(): ByteArray {
        val path = requireNotNull(System.getProperty("litebox.pslAssetPath")) {
            "litebox.pslAssetPath system property must be set"
        }
        val file = File(path)
        assertTrue("Expected PSL asset file at $path", file.isFile)
        return file.readBytes()
    }

    private fun assertThrowsPhoenixIllegalStateSync(block: () -> Unit) {
        val error = assertThrows(IllegalStateException::class.java) {
            block()
        }
        assertTrue(
            "Expected :phoenix in exception message, got: ${error.message}",
            error.message.orEmpty().contains(":phoenix"),
        )
    }

    private suspend fun assertThrowsPhoenixIllegalState(block: suspend () -> Unit) {
        val error = try {
            block()
            fail("Expected IllegalStateException in :phoenix process")
            return
        } catch (e: IllegalStateException) {
            e
        }
        assertTrue(
            "Expected :phoenix in exception message, got: ${error.message}",
            error.message.orEmpty().contains(":phoenix"),
        )
    }

    private class CountingDispatcher(
        private val delegate: CoroutineDispatcher,
    ) : CoroutineDispatcher() {
        val dispatchCount = AtomicInteger(0)

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            dispatchCount.incrementAndGet()
            delegate.dispatch(context, block)
        }

        override fun isDispatchNeeded(context: CoroutineContext): Boolean =
            delegate.isDispatchNeeded(context)
    }

    private fun allocateStubContext(): android.content.Context {
        val unsafeClass = Class.forName("sun.misc.Unsafe")
        val field = unsafeClass.getDeclaredField("theUnsafe").apply { isAccessible = true }
        val unsafe = field.get(null)
        val allocateInstance = unsafeClass.getMethod("allocateInstance", Class::class.java)
        return allocateInstance.invoke(unsafe, android.content.ContextWrapper::class.java) as android.content.Context
    }
}
