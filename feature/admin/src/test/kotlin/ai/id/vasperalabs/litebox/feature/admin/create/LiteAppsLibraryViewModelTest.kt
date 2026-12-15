package ai.id.vasperalabs.litebox.feature.admin.create

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import ai.id.vasperalabs.litebox.core.database.LiteAppRepository
import ai.id.vasperalabs.litebox.core.model.BrowserDestination
import ai.id.vasperalabs.litebox.core.model.EndpointRole
import ai.id.vasperalabs.litebox.core.model.LiteApp
import ai.id.vasperalabs.litebox.core.model.LiteAppLaunchRequest
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.network.HttpFetchResult
import ai.id.vasperalabs.litebox.core.prefs.PrefsRepository
import ai.id.vasperalabs.litebox.feature.admin.AdminRoute
import ai.id.vasperalabs.litebox.feature.admin.AdminToastKey
import ai.id.vasperalabs.litebox.feature.admin.FakeShortcutPinGateway
import ai.id.vasperalabs.litebox.feature.admin.PinShortcutOutcome
import ai.id.vasperalabs.litebox.feature.admin.TestHttpFetcher
import ai.id.vasperalabs.litebox.feature.admin.collectFlow
import ai.id.vasperalabs.litebox.feature.admin.openInMemoryLiteBoxDb
import ai.id.vasperalabs.litebox.feature.admin.openInMemoryPrefsDb
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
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
import uniffi.litebox_core.generateLiteAppKey
import java.io.File
import kotlin.coroutines.CoroutineContext

@OptIn(ExperimentalCoroutinesApi::class)
class LiteAppsLibraryViewModelTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var liteBoxDriver: JdbcSqliteDriver
    private lateinit var prefsDriver: JdbcSqliteDriver
    private lateinit var liteAppRepository: LiteAppRepository
    private lateinit var prefsRepository: PrefsRepository
    private lateinit var filesDir: File
    private lateinit var fakeHttpFetcher: TestHttpFetcher
    private lateinit var fakeShortcutGateway: FakeShortcutPinGateway
    private var bundledLibraryJson: String = DEFAULT_BUNDLED_LIBRARY_JSON

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        val liteBox = openInMemoryLiteBoxDb()
        val prefs = openInMemoryPrefsDb()
        liteBoxDriver = liteBox.driver
        prefsDriver = prefs.driver

        liteAppRepository = LiteAppRepository(liteBox.db, liteBoxDriver, testDispatcher)
        prefsRepository = PrefsRepository(prefs.db, ioDispatcher = testDispatcher)
        filesDir = tempFolder.newFolder("litebox-library-files")
        fakeHttpFetcher = TestHttpFetcher()
        fakeShortcutGateway = FakeShortcutPinGateway()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        liteBoxDriver.close()
        prefsDriver.close()
    }

    @Test
    fun library_bundledLoadCategorySearchAndOneTapInstall_tracksInstalledState() = runTest(testDispatcher) {
        val gate = CompletableDeferred<Unit>()
        fakeShortcutGateway.onRequest = {
            gate.await()
            PinShortcutOutcome.REQUESTED
        }

        val vm = createViewModel()
        val effects = mutableListOf<LiteAppsLibraryEffect>()
        val collectJob = collectEffects(vm, effects)

        vm.onEvent(LiteAppsLibraryEvent.LoadLibrary())
        advanceUntilIdle()

        val loaded = vm.state.value
        assertFalse(loaded.isLoading)
        assertFalse(loaded.usingCustomCatalog)
        assertNull(loaded.bannerMessage)
        // Malicious javascript: item in fixture must be stripped by sanitizer
        assertEquals(3, loaded.recipes.size)
        assertEquals(listOf("Reference", "News", "Privacy & Search"), loaded.categories)

        // Filter by category and search query
        vm.onEvent(LiteAppsLibraryEvent.SelectLibraryCategory("Reference"))
        assertEquals(listOf("Encyclopedia"), vm.state.value.visibleRecipes.map { it.item.name })

        vm.onEvent(LiteAppsLibraryEvent.SelectLibraryCategory(null))
        vm.onEvent(LiteAppsLibraryEvent.UpdateLibrarySearch("planet"))
        assertEquals(listOf("Planet News"), vm.state.value.visibleRecipes.map { it.item.name })
        vm.onEvent(LiteAppsLibraryEvent.UpdateLibrarySearch(""))

        // One-tap install with single-flight installingUrl guard
        val wikiItem = loaded.recipes.first { it.item.name == "Encyclopedia" }.item
        val searchItem = loaded.recipes.first { it.item.name == "Safe Search" }.item
        vm.onEvent(LiteAppsLibraryEvent.InstallRecipe(wikiItem))
        runCurrent()
        assertEquals("https://en.wikipedia.org/", vm.state.value.installingUrl)

        // Second concurrent install tap must be ignored while installingUrl != null
        vm.onEvent(LiteAppsLibraryEvent.InstallRecipe(searchItem))
        runCurrent()
        assertEquals("https://en.wikipedia.org/", vm.state.value.installingUrl)

        gate.complete(Unit)
        advanceUntilIdle()

        assertNull(vm.state.value.installingUrl)
        val installedApp = liteAppRepository.getByStartUrl("https://en.wikipedia.org/")
        assertNotNull(installedApp)
        installedApp!!
        assertEquals(Sandbox.DEFAULT.suffix, installedApp.sandbox)
        assertEquals("#3366CC", installedApp.themeColorHex)

        val searchEndpoints = liteAppRepository.getEndpoints(installedApp.key, EndpointRole.SEARCH)
        assertEquals(listOf("https://en.wikipedia.org/w/index.php?search=%s"), searchEndpoints.map { it.url })
        val feedEndpoints = liteAppRepository.getEndpoints(installedApp.key, EndpointRole.FEED)
        assertEquals(listOf("https://en.wikipedia.org/w/api.php?action=featuredfeed"), feedEndpoints.map { it.url })

        val updatedWikiUi = vm.state.value.recipes.first { it.item.name == "Encyclopedia" }
        assertEquals(installedApp.key, updatedWikiUi.installedLiteAppKey)
        assertTrue(LiteAppsLibraryEffect.NotifyHomeChanged in effects)
        assertTrue(
            effects.any {
                it is LiteAppsLibraryEffect.ShowToast &&
                    it.key == AdminToastKey.LITE_APP_INSTALLED &&
                    it.arg == "Encyclopedia"
            },
        )

        // OpenInstalledRecipe emits LaunchLiteApp
        effects.clear()
        vm.onEvent(LiteAppsLibraryEvent.OpenInstalledRecipe(installedApp.key))
        runCurrent()
        assertEquals(
            listOf(
                LiteAppsLibraryEffect.LaunchLiteApp(
                    LiteAppLaunchRequest(liteAppKey = installedApp.key, destination = BrowserDestination.WEB),
                ),
            ),
            effects,
        )

        // CustomizeRecipe emits NavigateToCreateWithPrefill
        effects.clear()
        val newsItem = vm.state.value.recipes.first { it.item.name == "Planet News" }.item
        vm.onEvent(LiteAppsLibraryEvent.CustomizeRecipe(newsItem))
        runCurrent()
        val prefillEffect = effects.single() as? LiteAppsLibraryEffect.NavigateToCreateWithPrefill
        assertNotNull(prefillEffect)
        assertEquals(
            AdminRoute.CreateLiteApp(
                prefillName = "Planet News",
                prefillUrl = "https://planet.example/",
                prefillThemeColorHex = "#2E7D32",
                prefillSearchUrl = null,
                prefillFeedUrl = "https://planet.example/rss.xml",
            ),
            prefillEffect!!.route,
        )

        collectJob.cancel()
    }

    @Test
    fun library_customCatalogUrl_rejectsCleartextAndFallsBackGracefullyOnFetchFailure() =
        runTest(testDispatcher) {
            var remoteResponse: Result<HttpFetchResult> = Result.success(
                HttpFetchResult(
                    statusCode = 200,
                    finalUrl = "https://custom.example/lib.json",
                    bodyBytes = """
                        {
                          "apps": [
                            {
                              "name": "Custom Docs",
                              "start_url": "https://docs.custom.example/",
                              "category": "Developer"
                            },
                            {
                              "name": "Evil File Link",
                              "start_url": "file:///etc/passwd",
                              "category": "Developer"
                            }
                          ]
                        }
                    """.trimIndent().toByteArray(Charsets.UTF_8),
                    contentType = "application/json",
                ),
            )
            fakeHttpFetcher.onFetch = { _, _, _, _ -> remoteResponse }

            val vm = createViewModel()
            val effects = mutableListOf<LiteAppsLibraryEffect>()
            val collectJob = collectEffects(vm, effects)

            vm.onEvent(LiteAppsLibraryEvent.LoadLibrary())
            advanceUntilIdle()
            assertEquals(3, vm.state.value.recipes.size)

            // Reject external cleartext HTTP custom catalog URL without touching fetcher or prefs
            vm.onEvent(LiteAppsLibraryEvent.OpenCustomCatalogModal)
            vm.onEvent(LiteAppsLibraryEvent.UpdateCustomCatalogDraft("http://evil.example/lib.json"))
            vm.onEvent(LiteAppsLibraryEvent.SubmitCustomCatalogUrl)
            advanceUntilIdle()

            val modalWithError = vm.state.value.activeModal as? LiteAppsLibraryModal.CustomCatalogUrl
            assertNotNull(modalWithError?.error)
            assertNull(prefsRepository.getCustomLiteAppsLibraryUrl())
            assertTrue(fakeHttpFetcher.recordedCalls.isEmpty())

            // Accept HTTPS custom catalog URL and enforce 1 MiB byte cap
            vm.onEvent(LiteAppsLibraryEvent.UpdateCustomCatalogDraft("https://custom.example/lib.json"))
            vm.onEvent(LiteAppsLibraryEvent.SubmitCustomCatalogUrl)
            advanceUntilIdle()

            assertNull(vm.state.value.activeModal)
            assertEquals("https://custom.example/lib.json", prefsRepository.getCustomLiteAppsLibraryUrl())
            assertEquals(1, fakeHttpFetcher.recordedCalls.size)
            assertEquals(1_048_576L, fakeHttpFetcher.recordedCalls.single().maxBytes)
            assertTrue(vm.state.value.usingCustomCatalog)
            assertNull(vm.state.value.bannerMessage)
            assertEquals(listOf("Custom Docs"), vm.state.value.recipes.map { it.item.name })

            // Remote HTTP 500 falls back cleanly to bundled catalog with non-blocking banner
            remoteResponse = Result.success(
                HttpFetchResult(
                    statusCode = 500,
                    finalUrl = "https://custom.example/lib.json",
                    bodyBytes = "Server Error".toByteArray(Charsets.UTF_8),
                    contentType = "text/plain",
                ),
            )
            vm.onEvent(LiteAppsLibraryEvent.LoadLibrary(forceNetwork = true))
            advanceUntilIdle()

            assertFalse(vm.state.value.usingCustomCatalog)
            assertEquals("https://custom.example/lib.json", vm.state.value.customCatalogUrl)
            assertNotNull(vm.state.value.bannerMessage)
            assertEquals(3, vm.state.value.recipes.size)

            // Reset to bundled clears pref, clears banner, and emits CATALOG_RESET toast
            effects.clear()
            vm.onEvent(LiteAppsLibraryEvent.ResetCustomCatalogToBundled)
            advanceUntilIdle()

            assertNull(prefsRepository.getCustomLiteAppsLibraryUrl())
            assertNull(vm.state.value.customCatalogUrl)
            assertFalse(vm.state.value.usingCustomCatalog)
            assertNull(vm.state.value.bannerMessage)
            assertEquals(3, vm.state.value.recipes.size)
            assertTrue(
                effects.any { it is LiteAppsLibraryEffect.ShowToast && it.key == AdminToastKey.CATALOG_RESET },
            )

            collectJob.cancel()
        }

    @Test
    fun cleartextRedirectFallbackAndPersistenceRefresh_behaveSafely() = runTest(testDispatcher) {
        val vm = createViewModel()
        vm.onEvent(LiteAppsLibraryEvent.LoadLibrary())
        advanceUntilIdle()

        // Unsafe cleartext redirect on custom catalog falls back to bundled catalog cleanly
        prefsRepository.setCustomLiteAppsLibraryUrl("https://custom.example/lib.json")
        fakeHttpFetcher.onFetch = { _, _, _, _ ->
            Result.success(
                HttpFetchResult(
                    statusCode = 200,
                    finalUrl = "http://downgraded.example/lib.json",
                    bodyBytes = DEFAULT_BUNDLED_LIBRARY_JSON.toByteArray(),
                    contentType = "application/json",
                ),
            )
        }
        vm.onEvent(LiteAppsLibraryEvent.LoadLibrary(forceNetwork = true))
        advanceUntilIdle()
        assertFalse(vm.state.value.usingCustomCatalog)
        assertNotNull(vm.state.value.bannerMessage)
        assertEquals(3, vm.state.value.recipes.size)

        // External DB change reflected on refreshFromPersistence()
        liteAppRepository.upsertLiteApp(
            LiteApp(key = "ext-wiki", name = "Wiki", startUrl = "https://en.wikipedia.org/"),
        )
        vm.refreshFromPersistence()
        advanceUntilIdle()
        assertEquals(
            "ext-wiki",
            vm.state.value.recipes.first { it.item.name == "Encyclopedia" }.installedLiteAppKey,
        )
    }

    @Test
    fun customCatalogUrl_dismissMidValidation_cancelsSaveReloadAndToast() = runTest(testDispatcher) {
        val prefsIo = PausableDispatcher(testDispatcher)
        val vm = createViewModel(
            overridePrefsRepository = PrefsRepository(
                ai.id.vasperalabs.litebox.core.database.DatabaseFactory.createPrefsDatabase(prefsDriver),
                ioDispatcher = prefsIo,
            ),
        )
        val effects = mutableListOf<LiteAppsLibraryEffect>()
        val collectJob = collectEffects(vm, effects)

        vm.onEvent(LiteAppsLibraryEvent.LoadLibrary())
        advanceUntilIdle()
        fakeHttpFetcher.recordedCalls.clear()
        effects.clear()

        vm.onEvent(LiteAppsLibraryEvent.OpenCustomCatalogModal)
        vm.onEvent(LiteAppsLibraryEvent.UpdateCustomCatalogDraft("https://custom.example/lib.json"))

        prefsIo.paused = true
        vm.onEvent(LiteAppsLibraryEvent.SubmitCustomCatalogUrl)
        runCurrent()
        assertTrue((vm.state.value.activeModal as? LiteAppsLibraryModal.CustomCatalogUrl)?.isValidating == true)

        vm.onEvent(LiteAppsLibraryEvent.DismissModal)
        assertNull(vm.state.value.activeModal)

        prefsIo.paused = false
        prefsIo.drainAll()
        advanceUntilIdle()

        assertNull(prefsRepository.getCustomLiteAppsLibraryUrl())
        assertTrue(fakeHttpFetcher.recordedCalls.isEmpty())
        assertTrue(
            effects.none { it is LiteAppsLibraryEffect.ShowToast && it.key == AdminToastKey.CATALOG_UPDATED },
        )

        collectJob.cancel()
    }

    @Test
    fun oversizedCatalog_isRejectedAndFallsBackToBundledCatalog() = runTest(testDispatcher) {
        fakeHttpFetcher.onFetch = { url, _, _, _ ->
            Result.success(
                HttpFetchResult(
                    statusCode = 200,
                    finalUrl = url,
                    bodyBytes = ByteArray(LiteAppsLibraryViewModel.MAX_CATALOG_BYTES.toInt() + 1) { ' '.code.toByte() },
                    contentType = "application/json",
                ),
            )
        }

        val vm = createViewModel()
        vm.onEvent(LiteAppsLibraryEvent.LoadLibrary())
        advanceUntilIdle()

        // Custom catalog exceeding MAX_CATALOG_BYTES is rejected and falls back to bundled catalog
        prefsRepository.setCustomLiteAppsLibraryUrl("https://oversized.example/lib.json")
        vm.onEvent(LiteAppsLibraryEvent.LoadLibrary(forceNetwork = true))
        advanceUntilIdle()
        assertFalse(vm.state.value.usingCustomCatalog)
        assertTrue(vm.state.value.bannerMessage?.contains("exceeds") == true)
        assertEquals(3, vm.state.value.recipes.size)
    }

    @Test
    fun refreshOnHostStart_updatesLibraryInstalledStateWhilePreservingFilters() =
        runTest(testDispatcher) {
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = "wiki-installed",
                    name = "Encyclopedia",
                    startUrl = "https://en.wikipedia.org/",
                ),
            )

            val vm = createViewModel()
            vm.onEvent(LiteAppsLibraryEvent.LoadLibrary())
            advanceUntilIdle()

            assertEquals(
                "wiki-installed",
                vm.state.value.recipes.first { it.item.startUrl == "https://en.wikipedia.org/" }.installedLiteAppKey,
            )

            liteAppRepository.deleteLiteAppByKey("wiki-installed")

            vm.refreshOnHostStart()
            advanceUntilIdle()

            assertNull(
                vm.state.value.recipes.first { it.item.startUrl == "https://en.wikipedia.org/" }.installedLiteAppKey,
            )
        }

    private fun createViewModel(
        overrideFilesDir: File = filesDir,
        overridePrefsRepository: PrefsRepository = prefsRepository,
        generateLiteAppKeyFn: (String) -> String = ::generateLiteAppKey,
    ): LiteAppsLibraryViewModel = LiteAppsLibraryViewModel(
        liteAppRepository = liteAppRepository,
        prefsRepository = overridePrefsRepository,
        httpFetcher = fakeHttpFetcher,
        shortcutPinGateway = fakeShortcutGateway,
        filesDir = overrideFilesDir,
        bundledLibraryJsonProvider = { bundledLibraryJson },
        generateLiteAppKeyFn = generateLiteAppKeyFn,
        ioDispatcher = testDispatcher,
        defaultDispatcher = testDispatcher,
    )

    private fun TestScope.collectEffects(
        vm: LiteAppsLibraryViewModel,
        target: MutableList<LiteAppsLibraryEffect>,
    ): Job = collectFlow(vm.effects, target)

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

    companion object {
        private val DEFAULT_BUNDLED_LIBRARY_JSON: String = """
            {
              "apps": [
                {
                  "name": "Encyclopedia",
                  "start_url": "https://en.wikipedia.org/",
                  "category": "Reference",
                  "theme_color": "#3366CC",
                  "description": "Free online encyclopedia",
                  "search_url": "https://en.wikipedia.org/w/index.php?search=%s",
                  "feed_url": "https://en.wikipedia.org/w/api.php?action=featuredfeed"
                },
                {
                  "name": "Planet News",
                  "start_url": "https://planet.example/",
                  "category": "News",
                  "theme_color": "#2E7D32",
                  "description": "Independent science and world news",
                  "feed_url": "https://planet.example/rss.xml"
                },
                {
                  "name": "Safe Search",
                  "start_url": "https://duckduckgo.com/",
                  "category": "Privacy & Search",
                  "theme_color": "#DE5833",
                  "description": "Private web search",
                  "search_url": "https://duckduckgo.com/?q=%s"
                },
                {
                  "name": "Blocked Script",
                  "start_url": "javascript:alert(1)",
                  "category": "Unsafe"
                }
              ]
            }
        """.trimIndent()
    }
}
