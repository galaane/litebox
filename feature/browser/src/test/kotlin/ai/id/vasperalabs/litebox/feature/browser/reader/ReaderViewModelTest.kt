package ai.id.vasperalabs.litebox.feature.browser.reader

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import ai.id.vasperalabs.litebox.core.model.ReaderColorTheme
import ai.id.vasperalabs.litebox.core.network.HttpFetchResult
import ai.id.vasperalabs.litebox.core.prefs.PrefsRepository
import ai.id.vasperalabs.litebox.feature.browser.TestHttpFetcher
import ai.id.vasperalabs.litebox.feature.browser.openInMemoryPrefsDb
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import uniffi.litebox_core.ArticleBlock
import uniffi.litebox_core.ExtractedArticle
import uniffi.litebox_core.TextSpan
import uniffi.litebox_core.extractArticle
import java.io.File
import kotlin.coroutines.CoroutineContext

@OptIn(ExperimentalCoroutinesApi::class)
class ReaderViewModelTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var prefsDriver: JdbcSqliteDriver
    private lateinit var prefsRepository: PrefsRepository
    private lateinit var filesDir: File
    private lateinit var fakeHttpFetcher: TestHttpFetcher

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        val prefs = openInMemoryPrefsDb()
        prefsDriver = prefs.driver
        prefsRepository = PrefsRepository(
            database = prefs.db,
            ioDispatcher = testDispatcher,
        )
        filesDir = tempFolder.newFolder("litebox-files")
        fakeHttpFetcher = TestHttpFetcher()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        prefsDriver.close()
    }

    @Test
    fun openArticle_preExtractedMatchingUrl_entersReadyWithoutHttpFetch() = runTest(testDispatcher) {
        val url = "https://news.example/pre-extracted"
        val preExtracted = ExtractedArticle(
            url = url,
            title = "Pre-Extracted Story",
            byline = "Reporter",
            bannerImageUrl = null,
            faviconUrl = null,
            wordCount = 120u,
            readingTimeMinutes = 1u,
            blocks = listOf(
                ArticleBlock.Text(
                    headingLevel = 0u,
                    isPreformatted = false,
                    spans = listOf(
                        TextSpan(
                            text = "Body text from passive DOM extraction.",
                            bold = false,
                            italic = false,
                            underline = false,
                            strikethrough = false,
                            monospace = false,
                            linkUrl = null,
                        ),
                    ),
                ),
            ),
        )

        val vm = createViewModel(isIncognito = false)
        vm.openArticle(url = url, preExtractedArticle = preExtracted)
        advanceUntilIdle()

        val state = vm.state.value
        assertEquals(ReaderLoadStatus.READY, state.status)
        assertEquals(preExtracted, state.article)
        assertEquals(0, fakeHttpFetcher.fetchCallCount)
    }

    @Test
    fun openArticle_validHtmlFetch_runsRustExtractArticleAndStaleFontCleanup() = runTest(testDispatcher) {
        val staleFontPath = File(filesDir, "fonts/missing-font.ttf").canonicalPath
        prefsRepository.setReaderFontFile(staleFontPath)

        val url = "https://blog.example/2026/reader-article"
        val words = (1..276).joinToString(separator = " ") { "word$it" }
        val html = """
            <!doctype html>
            <html>
              <head><title>Longform Essay | Blog Example</title></head>
              <body>
                <article>
                  <h1>Longform Essay</h1>
                  <p>$words</p>
                </article>
              </body>
            </html>
        """.trimIndent()
        fakeHttpFetcher.responses[url] = Result.success(
            HttpFetchResult(
                statusCode = 200,
                finalUrl = url,
                bodyBytes = html.toByteArray(Charsets.UTF_8),
                contentType = "text/html; charset=utf-8",
            ),
        )

        val vm = createViewModel(isIncognito = false)
        vm.openArticle(url = url, preExtractedArticle = null)
        advanceUntilIdle()

        val state = vm.state.value
        assertEquals(ReaderLoadStatus.READY, state.status)
        val article = state.article
        assertNotNull(article)
        assertTrue((article?.wordCount ?: 0u) >= 276u)
        assertEquals(2u, article?.readingTimeMinutes)
        assertNull(state.selectedFontPath)
        assertNull(prefsRepository.getReaderFontFile())
        assertEquals(1, fakeHttpFetcher.fetchCallCount)
    }

    @Test
    fun openArticle_invalidUrlHttpFailureAndEmptyArticle_mapsExactErrorStatuses() = runTest(testDispatcher) {
        val vm = createViewModel(isIncognito = false)

        vm.openArticle(url = "ftp://bad", preExtractedArticle = null)
        advanceUntilIdle()
        assertEquals(ReaderLoadStatus.INVALID_URL, vm.state.value.status)

        val errorUrl = "https://err.example/500"
        fakeHttpFetcher.responses[errorUrl] = Result.success(
            HttpFetchResult(
                statusCode = 500,
                finalUrl = errorUrl,
                bodyBytes = "Server Error".toByteArray(Charsets.UTF_8),
                contentType = "text/plain",
            ),
        )
        vm.openArticle(url = errorUrl, preExtractedArticle = null)
        advanceUntilIdle()
        assertEquals(ReaderLoadStatus.FETCH_OR_EMPTY_ERROR, vm.state.value.status)

        val emptyBodyUrl = "https://err.example/empty"
        fakeHttpFetcher.responses[emptyBodyUrl] = Result.success(
            HttpFetchResult(
                statusCode = 200,
                finalUrl = emptyBodyUrl,
                bodyBytes = ByteArray(0),
                contentType = "text/html",
            ),
        )
        vm.openArticle(url = emptyBodyUrl, preExtractedArticle = null)
        advanceUntilIdle()
        assertEquals(ReaderLoadStatus.FETCH_OR_EMPTY_ERROR, vm.state.value.status)

        val scriptOnlyUrl = "https://err.example/script-only"
        fakeHttpFetcher.responses[scriptOnlyUrl] = Result.success(
            HttpFetchResult(
                statusCode = 200,
                finalUrl = scriptOnlyUrl,
                bodyBytes = "<html><body><script>x</script></body></html>".toByteArray(Charsets.UTF_8),
                contentType = "text/html",
            ),
        )
        vm.openArticle(url = scriptOnlyUrl, preExtractedArticle = null)
        advanceUntilIdle()
        assertEquals(ReaderLoadStatus.PARSE_ERROR, vm.state.value.status)
    }

    @Test
    fun preferences_incognitoVsNormal_persistsOnlyOutsideIncognitoAndBlocksDownloads() = runTest(testDispatcher) {
        val normalDownloadCalls = intArrayOf(0)
        val normalVm = createViewModel(
            isIncognito = false,
            onDownloadBundledFonts = {
                normalDownloadCalls[0]++
                Result.success(Unit)
            },
        )
        assertTrue(normalVm.state.value.allowFontDownload)
        assertFalse(normalVm.state.value.isIncognito)

        normalVm.selectTheme(ReaderColorTheme.SEPIA)
        normalVm.stepTextZoom(+10)
        advanceUntilIdle()

        assertEquals(ReaderColorTheme.SEPIA, normalVm.state.value.colorTheme)
        assertEquals(110, normalVm.state.value.textZoomPercent)
        assertEquals(ReaderColorTheme.SEPIA, prefsRepository.getReaderColor())
        assertEquals(110L, prefsRepository.getReaderTextZoomPercent())

        normalVm.downloadBundledFonts()
        advanceUntilIdle()
        assertEquals(1, normalDownloadCalls[0])

        val staleFontPath = File(filesDir, "fonts/missing.ttf").canonicalPath
        prefsRepository.setReaderFontFile(staleFontPath)

        val incognitoDownloadCalls = intArrayOf(0)
        val incognitoVm = createViewModel(
            isIncognito = true,
            onDownloadBundledFonts = {
                incognitoDownloadCalls[0]++
                Result.success(Unit)
            },
        )
        assertFalse(incognitoVm.state.value.allowFontDownload)
        assertTrue(incognitoVm.state.value.isIncognito)

        incognitoVm.selectTheme(ReaderColorTheme.LIGHT)
        incognitoVm.stepTextZoom(+20)
        incognitoVm.downloadBundledFonts()
        advanceUntilIdle()

        assertEquals(ReaderColorTheme.LIGHT, incognitoVm.state.value.colorTheme)
        assertEquals(120, incognitoVm.state.value.textZoomPercent)
        assertEquals(0, incognitoDownloadCalls[0])
        assertEquals(ReaderColorTheme.SEPIA, prefsRepository.getReaderColor())
        assertEquals(110L, prefsRepository.getReaderTextZoomPercent())
        assertEquals(staleFontPath, prefsRepository.getReaderFontFile())
    }

    @Test
    fun openArticle_rapidCalls_cancelsPriorFetchAndKeepsLatestArticle() = runTest(testDispatcher) {
        val firstUrl = "https://news.example/first"
        val secondUrl = "https://news.example/second"
        val firstGate = CompletableDeferred<Unit>()
        fakeHttpFetcher.gates[firstUrl] = firstGate
        fakeHttpFetcher.responses[firstUrl] = Result.success(
            HttpFetchResult(
                statusCode = 200,
                finalUrl = firstUrl,
                bodyBytes = "<html><body><article><h1>First</h1><p>${"alpha ".repeat(80)}</p></article></body></html>".toByteArray(),
                contentType = "text/html",
            ),
        )
        fakeHttpFetcher.responses[secondUrl] = Result.success(
            HttpFetchResult(
                statusCode = 200,
                finalUrl = secondUrl,
                bodyBytes = "<html><body><article><h1>Second</h1><p>${"beta ".repeat(80)}</p></article></body></html>".toByteArray(),
                contentType = "text/html",
            ),
        )

        val vm = createViewModel(isIncognito = false)
        vm.openArticle(firstUrl, preExtractedArticle = null)
        testDispatcher.scheduler.runCurrent()

        vm.openArticle(secondUrl, preExtractedArticle = null)
        advanceUntilIdle()
        firstGate.complete(Unit)
        advanceUntilIdle()

        assertEquals(ReaderLoadStatus.READY, vm.state.value.status)
        assertEquals(secondUrl, vm.state.value.url)
        assertEquals("Second", vm.state.value.article?.title)
    }

    @Test
    fun selectFont_customThenSystemDefault_staleCustomJobDoesNotOverwriteNull() = runTest(testDispatcher) {
        val fontsDir = File(filesDir, "fonts").apply { mkdirs() }
        val sansFont = File(fontsDir, "Open-Sans.ttf").apply {
            writeBytes(byteArrayOf(0, 1, 0, 0, 1, 2, 3, 4))
        }
        val serifFont = File(fontsDir, "Libre-Baskerville.ttf").apply {
            writeBytes(byteArrayOf(0, 1, 0, 0, 5, 6, 7, 8))
        }
        prefsRepository.setReaderFontFile(sansFont.canonicalPath)

        val pausableIo = PausableDispatcher(testDispatcher)
        val vm = createViewModel(isIncognito = false, ioDispatcher = pausableIo)

        pausableIo.paused = true
        vm.selectFont(serifFont.canonicalPath)
        runCurrent()

        vm.selectFont(null)
        advanceUntilIdle()

        pausableIo.paused = false
        pausableIo.drainAll()
        advanceUntilIdle()

        assertNull(vm.state.value.selectedFontPath)
        assertNull(prefsRepository.getReaderFontFile())
    }

    @Test
    fun openArticle_passesSanitizedResolvedUserAgentToHttpFetcher() = runTest(testDispatcher) {
        val url = "https://en.wikipedia.org/wiki/Android_(operating_system)"
        val words = (1..276).joinToString(separator = " ") { "word$it" }
        fakeHttpFetcher.responses[url] = Result.success(
            HttpFetchResult(
                statusCode = 200,
                finalUrl = url,
                bodyBytes = "<html><body><article><h1>Android</h1><p>$words</p></article></body></html>".toByteArray(),
                contentType = "text/html; charset=utf-8",
            ),
        )

        val vm = createViewModel(
            isIncognito = false,
            resolveUserAgentFn = { "  Mozilla/5.0 (Linux; Android 10; K) Chrome/160.0.0.0\r\nX-Injected: 1  " },
        )
        vm.openArticle(url = url, preExtractedArticle = null)
        advanceUntilIdle()

        assertEquals(ReaderLoadStatus.READY, vm.state.value.status)
        assertEquals(
            "Mozilla/5.0 (Linux; Android 10; K) Chrome/160.0.0.0 X-Injected: 1",
            fakeHttpFetcher.recordedCalls.single().userAgent,
        )
    }

    @Test
    fun openArticle_whenUserAgentResolverFails_fallsBackToNullAndStillFetches() = runTest(testDispatcher) {
        val url = "https://blog.example/fallback-ua"
        val words = (1..276).joinToString(separator = " ") { "word$it" }
        fakeHttpFetcher.responses[url] = Result.success(
            HttpFetchResult(
                statusCode = 200,
                finalUrl = url,
                bodyBytes = "<html><body><article><h1>Fallback</h1><p>$words</p></article></body></html>".toByteArray(),
                contentType = "text/html; charset=utf-8",
            ),
        )

        val vm = createViewModel(
            isIncognito = false,
            resolveUserAgentFn = { throw IllegalStateException("resolver unavailable") },
        )
        vm.openArticle(url = url, preExtractedArticle = null)
        advanceUntilIdle()

        assertEquals(ReaderLoadStatus.READY, vm.state.value.status)
        assertNull(fakeHttpFetcher.recordedCalls.single().userAgent)
    }

    private fun createViewModel(
        isIncognito: Boolean,
        onDownloadBundledFonts: suspend () -> Result<Unit> = { Result.success(Unit) },
        ioDispatcher: CoroutineDispatcher = testDispatcher,
        resolveUserAgentFn: suspend (String) -> String? = { null },
    ): ReaderViewModel = ReaderViewModel(
        prefsRepository = prefsRepository,
        httpFetcher = fakeHttpFetcher,
        filesDir = filesDir,
        isIncognito = isIncognito,
        onDownloadBundledFonts = onDownloadBundledFonts,
        extractArticleFn = { html, baseUrl -> extractArticle(html, baseUrl) },
        ioDispatcher = ioDispatcher,
        defaultDispatcher = testDispatcher,
        resolveUserAgentFn = resolveUserAgentFn,
    )

    private class PausableDispatcher(
        private val delegate: CoroutineDispatcher,
    ) : CoroutineDispatcher() {
        var paused: Boolean = false
        private val pending = ArrayDeque<Pair<CoroutineContext, Runnable>>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            if (paused) {
                pending.addLast(context to block)
            } else {
                delegate.dispatch(context, block)
            }
        }

        fun drainAll() {
            while (pending.isNotEmpty()) {
                val (ctx, runnable) = pending.removeFirst()
                delegate.dispatch(ctx, runnable)
            }
        }
    }
}
