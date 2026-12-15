package ai.id.vasperalabs.litebox.feature.browser.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import ai.id.vasperalabs.litebox.core.database.BlockListRepository
import ai.id.vasperalabs.litebox.core.database.DatabaseFactory
import ai.id.vasperalabs.litebox.core.database.DomainUserAgentRuleRepository
import ai.id.vasperalabs.litebox.core.database.LiteAppRepository
import ai.id.vasperalabs.litebox.core.database.SandboxPolicyRepository
import ai.id.vasperalabs.litebox.core.database.UserAgentPresetRepository
import ai.id.vasperalabs.litebox.core.database.blocker.ContentBlockerDatabase
import ai.id.vasperalabs.litebox.core.database.litebox.LiteBoxDatabase
import ai.id.vasperalabs.litebox.core.database.prefs.PrefsDatabase
import ai.id.vasperalabs.litebox.core.model.BlockListConfigItem
import ai.id.vasperalabs.litebox.core.model.BlockListSource
import ai.id.vasperalabs.litebox.core.model.BrowserDestination
import ai.id.vasperalabs.litebox.core.model.BundledUserAgentItem
import ai.id.vasperalabs.litebox.core.model.CoreWebViewSettings
import ai.id.vasperalabs.litebox.core.model.DEFAULT_LITE_APP_KEY
import ai.id.vasperalabs.litebox.core.model.DayNightMode
import ai.id.vasperalabs.litebox.core.model.DomainUserAgentRule
import ai.id.vasperalabs.litebox.core.model.Endpoint
import ai.id.vasperalabs.litebox.core.model.EndpointRole
import ai.id.vasperalabs.litebox.core.model.LiteApp
import ai.id.vasperalabs.litebox.core.model.LiteAppLaunchRequest
import ai.id.vasperalabs.litebox.core.model.OpenLinksMode
import ai.id.vasperalabs.litebox.core.model.PermissionCategory
import ai.id.vasperalabs.litebox.core.model.PermissionState
import ai.id.vasperalabs.litebox.core.model.Permissions
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.model.SandboxMetadata
import ai.id.vasperalabs.litebox.core.model.UserAgentCategoryFilter
import ai.id.vasperalabs.litebox.core.model.UserAgentSource
import ai.id.vasperalabs.litebox.core.model.UserScriptRef
import ai.id.vasperalabs.litebox.core.network.HttpFetchResult
import ai.id.vasperalabs.litebox.core.prefs.PrefsRepository
import ai.id.vasperalabs.litebox.core.ui.icons.LiteAppIconStore
import ai.id.vasperalabs.litebox.feature.browser.DiscoveredPageMetadata
import ai.id.vasperalabs.litebox.feature.browser.OutOfOrderIoDispatcher
import ai.id.vasperalabs.litebox.feature.browser.SAMPLE_PNG_BYTES
import ai.id.vasperalabs.litebox.feature.browser.SAMPLE_PNG_BYTES_ALT
import ai.id.vasperalabs.litebox.feature.browser.TestHttpFetcher
import ai.id.vasperalabs.litebox.feature.browser.collectFlow
import ai.id.vasperalabs.litebox.feature.browser.openInMemoryBlockerDb
import ai.id.vasperalabs.litebox.feature.browser.openInMemoryLiteBoxDb
import ai.id.vasperalabs.litebox.feature.browser.openInMemoryPrefsDb
import kotlinx.coroutines.CancellationException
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
import uniffi.litebox_core.ContentBlockerEngine
import uniffi.litebox_core.extractMonitorEntries
import uniffi.litebox_core.parseSyndicationFeed
import uniffi.litebox_core.resolveUserAgentWithMode
import java.io.File
import java.io.IOException
import kotlin.coroutines.CoroutineContext

@OptIn(ExperimentalCoroutinesApi::class)
class LiteAppSettingsViewModelTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var liteBoxDriver: JdbcSqliteDriver
    private lateinit var prefsDriver: JdbcSqliteDriver
    private lateinit var blockerDriver: JdbcSqliteDriver
    private lateinit var liteBoxDb: LiteBoxDatabase
    private lateinit var liteAppRepository: LiteAppRepository
    private lateinit var userAgentPresetRepository: UserAgentPresetRepository
    private lateinit var blockListRepository: BlockListRepository
    private lateinit var prefsRepository: PrefsRepository
    private lateinit var domainUserAgentRuleRepository: DomainUserAgentRuleRepository
    private lateinit var sandboxPolicyRepository: SandboxPolicyRepository
    private lateinit var blockerEngine: ContentBlockerEngine
    private lateinit var filesDir: File
    private lateinit var fakeHttpFetcher: TestHttpFetcher
    private var fakeClockMs: Long = 1_750_000_000_000L

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        val liteBox = openInMemoryLiteBoxDb()
        val prefs = openInMemoryPrefsDb()
        val blocker = openInMemoryBlockerDb()
        liteBoxDriver = liteBox.driver
        prefsDriver = prefs.driver
        blockerDriver = blocker.driver

        liteBoxDb = liteBox.db
        val prefsDb = prefs.db
        val blockerDb = blocker.db

        liteAppRepository = LiteAppRepository(liteBoxDb, liteBoxDriver, testDispatcher)
        userAgentPresetRepository = UserAgentPresetRepository(liteBoxDb, testDispatcher)
        blockListRepository = BlockListRepository(blockerDb, testDispatcher)
        prefsRepository = PrefsRepository(prefsDb, ioDispatcher = testDispatcher)
        domainUserAgentRuleRepository = DomainUserAgentRuleRepository(liteBoxDb, ioDispatcher = testDispatcher)
        sandboxPolicyRepository = SandboxPolicyRepository(liteBoxDb, ioDispatcher = testDispatcher)

        val pslPath = requireNotNull(System.getProperty("litebox.pslAssetPath")) {
            "litebox.pslAssetPath system property must be set"
        }
        blockerEngine = ContentBlockerEngine(File(pslPath).readBytes())
        filesDir = tempFolder.newFolder("litebox-files")
        fakeHttpFetcher = TestHttpFetcher { url, _, _, _ ->
            Result.failure(IOException("Unexpected network request: $url"))
        }
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        blockerEngine.close()
        liteBoxDriver.close()
        prefsDriver.close()
        blockerDriver.close()
    }

    @Test
    fun incognitoProcess_refusesBindAndEveryMutationFailClosed() = runTest(testDispatcher) {
        val key = "incog-saved-1234"
        liteAppRepository.upsertLiteApp(
            LiteApp(
                key = key,
                name = "Saved App",
                startUrl = "https://saved.example/",
                sandbox = Sandbox.INCOGNITO.suffix,
                themeColorHex = "#007FEF",
                settings = CoreWebViewSettings(javascript = true, blockMalware = true),
            ),
        )
        liteAppRepository.insertTag("Work")
        val workTag = liteAppRepository.getAllTags().single()
        val existingIcon = LiteAppIconStore.writeIconPng(filesDir, key, SAMPLE_PNG_BYTES, testDispatcher).getOrThrow()

        var seedUaCalls = 0
        var seedBlCalls = 0
        var hydrateCalls = 0
        var reloadEngineCalls = 0
        var syncBlockersCalls = 0

        val vm = createViewModel(
            isIncognitoProcess = true,
            seedBundledUserAgentsIfEmptyFn = { seedUaCalls++ },
            seedBundledBlockListsIfEmptyFn = { seedBlCalls++ },
            ensureContentBlockerHydratedFn = {
                hydrateCalls++
                Result.success(Unit)
            },
            reloadContentBlockerEngineFn = {
                reloadEngineCalls++
                Result.success(Unit)
            },
            syncContentBlockersFn = {
                syncBlockersCalls++
                Result.success(Unit)
            },
        )
        val effects = mutableListOf<LiteAppSettingsEffect>()
        val collectJob = collectEffects(vm, effects)

        vm.bindLiteApp(
            liteAppKey = key,
            discoveredPageMetadata = DiscoveredPageMetadata(
                pageUrl = "https://saved.example/page",
                faviconUrl = "https://saved.example/icon.png",
                themeColorHex = "#123456",
                feedUrls = listOf("https://saved.example/rss.xml"),
            ),
            activePageUrl = "https://saved.example/page",
            forceReload = true,
        )
        advanceUntilIdle()

        assertTrue(vm.state.value.isIncognito)
        assertFalse(vm.state.value.canPersistSettings)
        assertNull(vm.state.value.liteAppKey)
        assertEquals(0, seedUaCalls)
        assertEquals(0, seedBlCalls)
        assertEquals(0, hydrateCalls)

        vm.onEvent(LiteAppSettingsEvent.SetJavaScript(false))
        vm.onEvent(LiteAppSettingsEvent.SaveIdentity("Tampered", "https://evil.example/"))
        vm.onEvent(LiteAppSettingsEvent.ConfirmDeleteLiteApp)
        vm.onEvent(LiteAppSettingsEvent.ToggleTag(workTag, assigned = true))
        vm.onEvent(
            LiteAppSettingsEvent.SaveEndpoint(
                role = EndpointRole.BOOKMARK,
                editingId = null,
                name = "Evil Bookmark",
                url = "https://evil.example/bm",
                selector = null,
            ),
        )
        vm.onEvent(LiteAppSettingsEvent.OpenAddBlockListModal)
        vm.onEvent(LiteAppSettingsEvent.UpdateAddBlockListFields("Bad List", "https://bad.example/hosts.txt"))
        vm.onEvent(LiteAppSettingsEvent.SubmitAddBlockList)
        vm.onEvent(LiteAppSettingsEvent.SetPermission(PermissionCategory.LOCATION, PermissionState.GRANTED))
        vm.onEvent(LiteAppSettingsEvent.SelectSandbox(Sandbox.RED))
        vm.onEvent(LiteAppSettingsEvent.RefreshBlockLists)
        vm.onIconPngBytesPicked(SAMPLE_PNG_BYTES)
        vm.onIconPickFailed()
        advanceUntilIdle()

        assertTrue(vm.state.value.isIncognito)
        assertFalse(vm.state.value.canPersistSettings)
        assertEquals("Saved App", liteAppRepository.getByKey(key)!!.name)
        assertTrue(liteAppRepository.getByKey(key)!!.settings.javascript)
        assertTrue(liteAppRepository.getTagNamesForLiteApp(key).isEmpty())
        assertTrue(liteAppRepository.getAllEndpoints(key).isEmpty())
        assertTrue(blockListRepository.getAllBlockLists().isEmpty())
        assertTrue(existingIcon.file.exists())
        assertEquals(0, reloadEngineCalls)
        assertEquals(0, syncBlockersCalls)
        assertTrue(effects.none { it is LiteAppSettingsEffect.NotifyBrowserChanged })
        assertTrue(effects.none { it is LiteAppSettingsEffect.LiteAppDeleted })
        assertTrue(effects.none { it is LiteAppSettingsEffect.RelaunchInSandbox })
        val toastKeys = effects.filterIsInstance<LiteAppSettingsEffect.ShowToast>().map { it.key }
        assertTrue(toastKeys.isNotEmpty())
        assertTrue(toastKeys.all { it == SettingsToastKey.INCOGNITO_LOCKED })

        collectJob.cancel()
    }

    @Test
    fun bindLiteApp_populatesAllSlicesSeedsCatalogsAndHydratesBeforeCounting() = runTest(testDispatcher) {
        val key = "news-app-9001"
        liteAppRepository.upsertLiteApp(
            LiteApp(
                key = key,
                name = "Daily Dispatch",
                startUrl = "https://dispatch.example/",
                sandbox = Sandbox.TEAL.suffix,
                themeColorHex = "#00695C",
                settings = CoreWebViewSettings(
                    dayNightMode = DayNightMode.SYSTEM,
                    userAgent = CoreWebViewSettings.USER_AGENT_DESKTOP,
                    textZoom = 120,
                ),
                permissions = Permissions(location = PermissionState.GRANTED),
            ),
        )
        liteAppRepository.upsertSandboxMetadata(
            SandboxMetadata(sandbox = Sandbox.TEAL, label = "News Isolation", enabled = true),
        )
        liteAppRepository.insertEndpoint(
            Endpoint(liteAppKey = key, role = EndpointRole.BOOKMARK, url = "https://dispatch.example/top", name = "Top"),
        )
        liteAppRepository.insertEndpoint(
            Endpoint(liteAppKey = key, role = EndpointRole.SEARCH, url = "https://dispatch.example/s?q=%s", name = "Search"),
        )
        liteAppRepository.insertEndpoint(
            Endpoint(liteAppKey = key, role = EndpointRole.FEED, url = "https://dispatch.example/rss.xml", name = "RSS"),
        )
        liteAppRepository.insertEndpoint(
            Endpoint(
                liteAppKey = key,
                role = EndpointRole.MONITOR,
                url = "https://dispatch.example/live",
                name = "Live",
                selector = ".headline",
            ),
        )
        liteAppRepository.insertEndpoint(
            Endpoint(liteAppKey = key, role = EndpointRole.SHARE, url = "https://dispatch.example/share?u=%u", name = "Share"),
        )
        liteAppRepository.insertTag("News")
        liteAppRepository.insertTag("Politics")
        val newsTag = liteAppRepository.getAllTags().first { it.name == "News" }
        liteAppRepository.addTagToLiteApp(key, newsTag.id)

        val iconInfo = LiteAppIconStore.writeIconPng(filesDir, key, SAMPLE_PNG_BYTES, testDispatcher).getOrThrow()
        val fontFile = File(filesDir, "fonts/merriweather-regular.ttf").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(0, 1, 0, 0))
        }
        prefsRepository.setDarkMode(DayNightMode.NIGHT)
        prefsRepository.setReaderFontFile(fontFile.canonicalPath)
        prefsRepository.setContentBlockerLastFetchedMs(1_740_000_000_000L)

        val callOrder = mutableListOf<String>()
        val vm = createViewModel(
            chromeMajorVersionProvider = { "134" },
            seedBundledUserAgentsIfEmptyFn = {
                callOrder += "seedUa"
                userAgentPresetRepository.syncBundledPresets(
                    listOf(
                        BundledUserAgentItem(
                            title = "Pixel Tablet",
                            userAgent = "Mozilla/5.0 (Linux; Android 14; Pixel Tablet) Chrome/134.0.0.0 Safari/537.36",
                        ),
                    ),
                )
            },
            seedBundledBlockListsIfEmptyFn = {
                callOrder += "seedBlockLists"
                blockListRepository.syncBundledConfig(
                    listOf(
                        BlockListConfigItem(
                            name = "Bundled Ads",
                            url = "https://bundled.example/hosts.txt",
                            enabled = true,
                        ),
                    ),
                )
            },
            ensureContentBlockerHydratedFn = {
                callOrder += "hydrate"
                Result.success(Unit)
            },
            blockedHostCountFn = {
                callOrder += "count"
                42_123L
            },
        )

        val discovered = DiscoveredPageMetadata(
            pageUrl = "https://dispatch.example/today",
            faviconUrl = "https://dispatch.example/favicon.png",
            themeColorHex = "#1565C0",
            feedUrls = listOf("https://dispatch.example/atom.xml"),
        )
        vm.bindLiteApp(key, discovered, activePageUrl = "https://dispatch.example/today")
        advanceUntilIdle()

        val state = vm.state.value
        assertFalse(state.isLoading)
        assertFalse(state.isIncognito)
        assertTrue(state.canPersistSettings)
        assertEquals(key, state.liteAppKey)
        assertEquals("Daily Dispatch", state.liteAppName)
        assertEquals("https://dispatch.example/", state.startUrl)
        assertEquals(Sandbox.TEAL, state.sandbox)
        assertEquals("News Isolation", state.sandboxLabels[Sandbox.TEAL])
        assertEquals("#00695C", state.themeColorHex)
        assertEquals(iconInfo.file.canonicalPath, state.iconFile?.canonicalPath)
        assertEquals(iconInfo.lastModifiedMs, state.iconVersion)
        assertEquals(discovered, state.discoveredPageMetadata)
        assertEquals(DayNightMode.NIGHT, state.globalDayNightMode)
        assertEquals(DayNightMode.NIGHT, state.effectiveDayNightMode)
        assertEquals(120, state.settings.textZoom)
        assertEquals(PermissionState.GRANTED, state.permissions.location)
        assertEquals(1, state.userAgentPresets.size)
        assertEquals("Pixel Tablet", state.userAgentPresets.single().title)
        assertEquals("134", state.chromeMajorVersion)
        assertNotNull(state.userAgentPreview)
        assertEquals("?0", state.userAgentPreview?.secChUaMobile)
        assertEquals("\"Linux\"", state.userAgentPreview?.secChUaPlatform)
        assertEquals(listOf("News", "Politics"), state.allTags.map { it.name })
        assertEquals(setOf("News"), state.assignedTagNames)
        assertEquals(1, state.endpointsByRole[EndpointRole.BOOKMARK]?.size)
        assertEquals(1, state.endpointsByRole[EndpointRole.SEARCH]?.size)
        assertEquals(1, state.endpointsByRole[EndpointRole.FEED]?.size)
        assertEquals(1, state.endpointsByRole[EndpointRole.MONITOR]?.size)
        assertEquals(1, state.endpointsByRole[EndpointRole.SHARE]?.size)
        assertEquals(1, state.blockLists.size)
        assertEquals("Bundled Ads", state.blockLists.single().name)
        assertEquals(42_123L, state.blockedHostCount)
        assertEquals(1_740_000_000_000L, state.contentBlockerLastFetchedMs)
        assertEquals(1, state.installedFonts.size)
        assertEquals("merriweather regular", state.installedFonts.single().displayName)
        assertEquals(fontFile.canonicalPath, state.selectedReaderFontPath)

        val seedBlIdx = callOrder.indexOf("seedBlockLists")
        val hydrateIdx = callOrder.indexOf("hydrate")
        val countIdx = callOrder.indexOf("count")
        assertTrue(seedBlIdx >= 0)
        assertTrue(hydrateIdx > seedBlIdx)
        assertTrue(countIdx > hydrateIdx)
        assertTrue("seedUa" in callOrder)
    }

    @Test
    fun fifoQueue_andAll16SettingsReloadClassification_preserveOrderAndReloadFlags() = runTest(testDispatcher) {
        val key = "fifo-settings-16"
        liteAppRepository.upsertLiteApp(
            LiteApp(
                key = key,
                name = "Initial Name",
                startUrl = "https://initial.example/",
                themeColorHex = "#007FEF",
                settings = CoreWebViewSettings(),
            ),
        )
        prefsRepository.setDarkMode(DayNightMode.NIGHT)

        val outOfOrderIo = OutOfOrderIoDispatcher(testDispatcher)
        val repoWithOutOfOrder = LiteAppRepository(
            DatabaseFactory.createLiteBoxDatabase(liteBoxDriver),
            liteBoxDriver,
            outOfOrderIo,
        )
        val uaRepoWithOutOfOrder = UserAgentPresetRepository(
            DatabaseFactory.createLiteBoxDatabase(liteBoxDriver),
            outOfOrderIo,
        )
        val blRepoWithOutOfOrder = BlockListRepository(
            DatabaseFactory.createContentBlockerDatabase(blockerDriver),
            outOfOrderIo,
        )
        val prefsWithOutOfOrder = PrefsRepository(
            DatabaseFactory.createPrefsDatabase(prefsDriver),
            ioDispatcher = outOfOrderIo,
        )

        val vm = LiteAppSettingsViewModel(
            liteAppRepository = repoWithOutOfOrder,
            userAgentPresetRepository = uaRepoWithOutOfOrder,
            blockListRepository = blRepoWithOutOfOrder,
            prefsRepository = prefsWithOutOfOrder,
            httpFetcher = fakeHttpFetcher,
            endpointTester = createEndpointTester(outOfOrderIo),
            filesDir = filesDir,
            isIncognitoProcess = false,
            resolveUserAgentFn = { major, value, desktop -> resolveUserAgentWithMode(major, value, desktop) },
            parseHostsTextFn = { raw -> blockerEngine.parseHostsText(raw) },
            ioDispatcher = outOfOrderIo,
            defaultDispatcher = testDispatcher,
            clock = { fakeClockMs },
        )
        val effects = mutableListOf<LiteAppSettingsEffect>()
        val collectJob = collectEffects(vm, effects)

        vm.bindLiteApp(key, discoveredPageMetadata = null)
        advanceUntilIdle()

        outOfOrderIo.reverseQueuedBlocks = true
        for (zoom in listOf(100, 110, 120, 130, 140, 150, 160, 170, 180, 190)) {
            vm.onEvent(LiteAppSettingsEvent.SetTextZoom(zoom))
        }
        vm.onEvent(LiteAppSettingsEvent.SetFrameless(true))
        vm.onEvent(LiteAppSettingsEvent.SaveIdentity("Updated FIFO", "https://fifo.example/"))
        vm.onEvent(LiteAppSettingsEvent.ApplyCustomThemeColorHex("#abc"))
        vm.onEvent(LiteAppSettingsEvent.SetJavaScript(false))
        outOfOrderIo.drainLifoUntilIdle { advanceUntilIdle() }
        vm.awaitPendingPersistenceWrites()

        val afterFifo = liteAppRepository.getByKey(key)!!
        assertEquals(190, afterFifo.settings.textZoom)
        assertTrue(afterFifo.settings.frameless)
        assertFalse(afterFifo.settings.javascript)
        assertEquals("Updated FIFO", afterFifo.name)
        assertEquals("https://fifo.example/", afterFifo.startUrl)
        assertEquals("#AABBCC", afterFifo.themeColorHex)

        // Reset settings to known defaults and verify all 16 CoreWebViewSettings reload classifications.
        outOfOrderIo.reverseQueuedBlocks = false
        liteAppRepository.updateSettings(key, CoreWebViewSettings())
        vm.bindLiteApp(key, discoveredPageMetadata = null, forceReload = true)
        advanceUntilIdle()
        assertEquals(DayNightMode.NIGHT, vm.state.value.effectiveDayNightMode)

        val expectedReloads = listOf(
            LiteAppSettingsEvent.SelectUserAgent(CoreWebViewSettings.USER_AGENT_DESKTOP) to true,
            LiteAppSettingsEvent.SetJavaScript(false) to true,
            LiteAppSettingsEvent.SetLoadImages(false) to true,
            LiteAppSettingsEvent.SetSaveData(true) to true,
            LiteAppSettingsEvent.SetBlockMalware(false) to true,
            LiteAppSettingsEvent.SetBlockThirdPartyCookies(true) to true,
            LiteAppSettingsEvent.SetDayNightMode(DayNightMode.DAY) to false,
            LiteAppSettingsEvent.SetAllowDarkening(false) to false,
            LiteAppSettingsEvent.SetTextZoom(150) to false,
            LiteAppSettingsEvent.SetBlockPopups(true) to false,
            LiteAppSettingsEvent.SetAllowAppLaunches(false) to false,
            LiteAppSettingsEvent.SetAllowAppInstalls(false) to false,
            LiteAppSettingsEvent.SetFullScreen(true) to false,
            LiteAppSettingsEvent.SetFrameless(true) to false,
            LiteAppSettingsEvent.SetPullToRefresh(true) to false,
            LiteAppSettingsEvent.SetOpenLinksMode(OpenLinksMode.BROWSER) to false,
        )

        effects.clear()
        for ((event, expectedReload) in expectedReloads) {
            val beforeCount = effects.size
            vm.onEvent(event)
            advanceUntilIdle()
            val newReloadEffects = effects.drop(beforeCount).filterIsInstance<LiteAppSettingsEffect.NotifyBrowserChanged>()
            assertEquals("Expected single NotifyBrowserChanged for $event", 1, newReloadEffects.size)
            assertEquals("Reload flag mismatch for $event", expectedReload, newReloadEffects.single().reloadWebView)
            if (event is LiteAppSettingsEvent.SetDayNightMode) {
                assertEquals(DayNightMode.DAY, vm.state.value.effectiveDayNightMode)
            }
        }

        // Switching back to SYSTEM must resolve effectiveDayNightMode dynamically from globalDayNightMode (NIGHT).
        vm.onEvent(LiteAppSettingsEvent.SetDayNightMode(DayNightMode.SYSTEM))
        advanceUntilIdle()
        assertEquals(DayNightMode.NIGHT, vm.state.value.effectiveDayNightMode)

        val persisted16 = liteAppRepository.getByKey(key)!!.settings
        assertEquals(CoreWebViewSettings.USER_AGENT_DESKTOP, persisted16.userAgent)
        assertFalse(persisted16.javascript)
        assertFalse(persisted16.loadImages)
        assertTrue(persisted16.saveData)
        assertFalse(persisted16.blockMalware)
        assertTrue(persisted16.blockThirdPartyCookies)
        assertEquals(DayNightMode.SYSTEM, persisted16.dayNightMode)
        assertFalse(persisted16.allowDarkening)
        assertEquals(150, persisted16.textZoom)
        assertTrue(persisted16.blockPopups)
        assertFalse(persisted16.allowAppLaunches)
        assertFalse(persisted16.allowAppInstalls)
        assertTrue(persisted16.fullScreen)
        assertTrue(persisted16.frameless)
        assertTrue(persisted16.pullToRefresh)
        assertEquals(OpenLinksMode.BROWSER, persisted16.openLinks)

        collectJob.cancel()
    }

    @Test
    fun permissionsAndIdentityAndDelete_updateDbPreserveFksAndEmitLifecycleEffects() = runTest(testDispatcher) {
        val key = "lifecycle-fk-app"
        liteAppRepository.upsertLiteApp(
            LiteApp(
                key = key,
                name = "Original App",
                startUrl = "https://original.example/",
                sandbox = Sandbox.BLUE.suffix,
                themeColorHex = "#2979FF",
                displayOrder = 7L,
                priority = 3L,
                settings = CoreWebViewSettings(textZoom = 130, blockMalware = true),
            ),
        )
        liteAppRepository.insertEndpoint(
            Endpoint(liteAppKey = key, role = EndpointRole.BOOKMARK, url = "https://original.example/bm", name = "BM"),
        )
        liteAppRepository.insertTag("Pinned")
        val pinnedTag = liteAppRepository.getAllTags().single()
        liteAppRepository.addTagToLiteApp(key, pinnedTag.id)
        liteAppRepository.addUserScriptToLiteApp(key, UserScriptRef("helper.user.js"))
        val iconInfo = LiteAppIconStore.writeIconPng(filesDir, key, SAMPLE_PNG_BYTES, testDispatcher).getOrThrow()

        val vm = createViewModel()
        val effects = mutableListOf<LiteAppSettingsEffect>()
        val collectJob = collectEffects(vm, effects)

        vm.bindLiteApp(key, discoveredPageMetadata = null, activePageUrl = "https://original.example/article")
        advanceUntilIdle()

        // Permissions updates + reset all
        vm.onEvent(LiteAppSettingsEvent.SetPermission(PermissionCategory.LOCATION, PermissionState.GRANTED))
        vm.onEvent(LiteAppSettingsEvent.SetPermission(PermissionCategory.FILES, PermissionState.DENIED))
        vm.onEvent(LiteAppSettingsEvent.SetPermission(PermissionCategory.AUDIO_VIDEO, PermissionState.GRANTED))
        advanceUntilIdle()

        val permsUpdated = liteAppRepository.getByKey(key)!!.permissions
        assertEquals(PermissionState.GRANTED, permsUpdated.location)
        assertEquals(PermissionState.DENIED, permsUpdated.files)
        assertEquals(PermissionState.GRANTED, permsUpdated.cameraMic)
        assertTrue(
            effects.filterIsInstance<LiteAppSettingsEffect.NotifyBrowserChanged>().all { !it.reloadWebView },
        )

        effects.clear()
        vm.onEvent(LiteAppSettingsEvent.ResetAllPermissions)
        advanceUntilIdle()
        assertEquals(Permissions(), liteAppRepository.getByKey(key)!!.permissions)
        assertEquals(listOf(LiteAppSettingsEffect.NotifyBrowserChanged(false)), effects.filterIsInstance<LiteAppSettingsEffect.NotifyBrowserChanged>())

        // Invalid identity keeps modal open
        effects.clear()
        vm.onEvent(LiteAppSettingsEvent.OpenEditIdentityModal)
        vm.onEvent(LiteAppSettingsEvent.SaveIdentity("   ", "javascript:alert(1)"))
        advanceUntilIdle()
        val invalidModal = vm.state.value.activeModal as LiteAppSettingsModal.EditIdentity
        assertEquals(SettingsValidationError.NAME_BLANK, invalidModal.validationError)
        assertTrue(effects.isEmpty())

        // Valid identity edit preserves FK child rows and all unrelated columns
        vm.onEvent(LiteAppSettingsEvent.SaveIdentity("  Renamed App  ", "https://renamed.example/start"))
        advanceUntilIdle()
        assertNull(vm.state.value.activeModal)
        val renamed = liteAppRepository.getByKey(key)!!
        assertEquals("Renamed App", renamed.name)
        assertEquals("https://renamed.example/start", renamed.startUrl)
        assertEquals(Sandbox.BLUE.suffix, renamed.sandbox)
        assertEquals("#2979FF", renamed.themeColorHex)
        assertEquals(7L, renamed.displayOrder)
        assertEquals(3L, renamed.priority)
        assertEquals(130, renamed.settings.textZoom)
        assertEquals(1, liteAppRepository.getAllEndpoints(key).size)
        assertEquals(listOf("Pinned"), liteAppRepository.getTagNamesForLiteApp(key))
        assertEquals(listOf(UserScriptRef("helper.user.js")), liteAppRepository.getUserScriptsForLiteApp(key))
        assertTrue(LiteAppSettingsEffect.NotifyBrowserChanged(false) in effects)

        // Sandbox switch queues PendingUrlAction and emits RelaunchInSandbox
        effects.clear()
        vm.onEvent(LiteAppSettingsEvent.OpenSandboxPicker)
        assertEquals(LiteAppSettingsModal.SandboxPicker, vm.state.value.activeModal)
        vm.onEvent(LiteAppSettingsEvent.SelectSandbox(Sandbox.PURPLE))
        advanceUntilIdle()

        assertNull(vm.state.value.activeModal)
        assertEquals(Sandbox.PURPLE.suffix, liteAppRepository.getByKey(key)!!.sandbox)
        val pending = liteAppRepository.consumePendingUrl(key)
        assertNotNull(pending)
        assertEquals("https://original.example/article", pending!!.url)
        assertFalse(pending.navigateToSettings)
        assertEquals(
            LiteAppSettingsEffect.RelaunchInSandbox(
                LiteAppLaunchRequest(
                    liteAppKey = key,
                    url = "https://original.example/article",
                    destination = BrowserDestination.WEB,
                    forceIncognito = false,
                ),
            ),
            effects.filterIsInstance<LiteAppSettingsEffect.RelaunchInSandbox>().single(),
        )

        // Confirmed Delete deletes DB row + icon PNG + emits LiteAppDeleted
        effects.clear()
        vm.onEvent(LiteAppSettingsEvent.RequestDeleteLiteApp)
        assertTrue(vm.state.value.activeModal is LiteAppSettingsModal.ConfirmDeleteLiteApp)
        vm.onEvent(LiteAppSettingsEvent.ConfirmDeleteLiteApp)
        advanceUntilIdle()

        assertNull(liteAppRepository.getByKey(key))
        assertTrue(liteAppRepository.getAllEndpoints(key).isEmpty())
        assertTrue(liteAppRepository.getTagNamesForLiteApp(key).isEmpty())
        assertFalse(iconInfo.file.exists())
        assertTrue(LiteAppSettingsEffect.LiteAppDeleted in effects)

        collectJob.cancel()
    }

    @Test
    fun iconSaveFetchAndReset_atomicWriteUpdatesIconVersionAndRejectsInvalidPayloads() = runTest(testDispatcher) {
        val key = "icon-app-42"
        liteAppRepository.upsertLiteApp(
            LiteApp(key = key, name = "Icon App", startUrl = "https://icon.example/"),
        )

        val fetchedFaviconUrls = mutableListOf<String>()
        val vm = createViewModel(
            fetchFaviconPngFn = { url ->
                fetchedFaviconUrls += url
                Result.success(SAMPLE_PNG_BYTES_ALT)
            },
        )
        val effects = mutableListOf<LiteAppSettingsEffect>()
        val collectJob = collectEffects(vm, effects)

        vm.bindLiteApp(
            liteAppKey = key,
            discoveredPageMetadata = DiscoveredPageMetadata(
                pageUrl = "https://icon.example/",
                faviconUrl = "http://insecure.example/favicon.png",
                themeColorHex = null,
                feedUrls = emptyList(),
            ),
        )
        advanceUntilIdle()
        assertNull(vm.state.value.iconFile)
        assertEquals(0L, vm.state.value.iconVersion)

        // Valid device PNG bytes
        vm.onIconPngBytesPicked(SAMPLE_PNG_BYTES)
        advanceUntilIdle()
        val v1 = vm.state.value.iconVersion
        assertTrue(v1 > 0L)
        assertNotNull(vm.state.value.iconFile)
        assertTrue(vm.state.value.iconFile!!.exists())
        assertTrue(LiteAppSettingsEffect.NotifyBrowserChanged(false) in effects)

        // Invalid non-PNG payload rejected without bumping version or overwriting disk file
        effects.clear()
        vm.onIconPngBytesPicked(byteArrayOf(0x01, 0x02, 0x03))
        advanceUntilIdle()
        assertEquals(v1, vm.state.value.iconVersion)
        assertTrue(vm.state.value.iconFile!!.readBytes().contentEquals(SAMPLE_PNG_BYTES))
        assertTrue(effects.none { it is LiteAppSettingsEffect.NotifyBrowserChanged })
        assertTrue(LiteAppSettingsEffect.ShowToast(SettingsToastKey.ICON_PICK_FAILED) in effects)

        // Explicit pick failure callback
        effects.clear()
        vm.onIconPickFailed()
        advanceUntilIdle()
        assertTrue(LiteAppSettingsEffect.ShowToast(SettingsToastKey.ICON_PICK_FAILED) in effects)

        // Unsafe cleartext favicon URL rejected without calling fetcher
        effects.clear()
        vm.onEvent(LiteAppSettingsEvent.FetchDiscoveredFavicon)
        advanceUntilIdle()
        assertTrue(fetchedFaviconUrls.isEmpty())
        assertEquals(v1, vm.state.value.iconVersion)
        assertTrue(LiteAppSettingsEffect.ShowToast(SettingsToastKey.INVALID_INPUT) in effects)

        // Valid HTTPS favicon fetch writes atomically and advances iconVersion
        effects.clear()
        vm.bindLiteApp(
            liteAppKey = key,
            discoveredPageMetadata = DiscoveredPageMetadata(
                pageUrl = "https://icon.example/",
                faviconUrl = "https://icon.example/favicon.png",
                themeColorHex = null,
                feedUrls = emptyList(),
            ),
            forceReload = true,
        )
        advanceUntilIdle()
        vm.onEvent(LiteAppSettingsEvent.FetchDiscoveredFavicon)
        advanceUntilIdle()
        val v2 = vm.state.value.iconVersion
        assertEquals(listOf("https://icon.example/favicon.png"), fetchedFaviconUrls)
        assertTrue(v2 > v1)
        assertTrue(vm.state.value.iconFile!!.readBytes().contentEquals(SAMPLE_PNG_BYTES_ALT))
        assertTrue(LiteAppSettingsEffect.NotifyBrowserChanged(false) in effects)

        // Reset to monogram deletes file and monotonically advances iconVersion
        effects.clear()
        vm.onEvent(LiteAppSettingsEvent.ResetIconToMonogram)
        advanceUntilIdle()
        val v3 = vm.state.value.iconVersion
        assertNull(vm.state.value.iconFile)
        assertTrue(v3 > v2)
        assertNull(LiteAppIconStore.existingIconFileOrNull(filesDir, key))
        assertTrue(LiteAppSettingsEffect.NotifyBrowserChanged(false) in effects)
        assertTrue(LiteAppSettingsEffect.ShowToast(SettingsToastKey.ICON_RESET) in effects)

        collectJob.cancel()
    }

    @Test
    fun userAgentPresets_readOnlyBundledAndActiveUserEditOrDeleteSyncsAppSetting() = runTest(testDispatcher) {
        val key = "ua-settings-app"
        liteAppRepository.upsertLiteApp(
            LiteApp(key = key, name = "UA App", startUrl = "https://ua.example/"),
        )
        userAgentPresetRepository.syncBundledPresets(
            listOf(
                BundledUserAgentItem(
                    title = "Bundled iOS",
                    userAgent = "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0) Mobile",
                ),
            ),
        )

        val vm = createViewModel()
        val effects = mutableListOf<LiteAppSettingsEffect>()
        val collectJob = collectEffects(vm, effects)

        vm.bindLiteApp(key, discoveredPageMetadata = null)
        advanceUntilIdle()

        val bundled = vm.state.value.userAgentPresets.single { it.source == UserAgentSource.BUNDLED }
        // Bundled presets are strictly read-only
        vm.onEvent(LiteAppSettingsEvent.OpenEditUserAgentPresetModal(bundled))
        assertNull(vm.state.value.activeModal)
        vm.onEvent(LiteAppSettingsEvent.SaveUserAgentPreset(bundled.id, "Tampered", "Tampered/1.0"))
        vm.onEvent(LiteAppSettingsEvent.DeleteUserAgentPreset(bundled))
        advanceUntilIdle()
        assertEquals(1, userAgentPresetRepository.getAllPresets().size)
        assertEquals("Bundled iOS", userAgentPresetRepository.getAllPresets().single().title)
        assertTrue(effects.none { it is LiteAppSettingsEffect.NotifyBrowserChanged })

        // Add custom USER preset and select it
        vm.onEvent(LiteAppSettingsEvent.OpenAddUserAgentPresetModal)
        vm.onEvent(LiteAppSettingsEvent.SaveUserAgentPreset(null, "  ", "Bad"))
        assertEquals(
            SettingsValidationError.USER_AGENT_TITLE_BLANK,
            (vm.state.value.activeModal as LiteAppSettingsModal.EditUserAgentPreset).validationError,
        )

        val customMacUa = "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_7) Chrome/134.0.0.0 Custom/1.0"
        vm.onEvent(LiteAppSettingsEvent.SaveUserAgentPreset(null, "My Mac", customMacUa))
        advanceUntilIdle()
        assertNull(vm.state.value.activeModal)
        val createdUserPreset = vm.state.value.userAgentPresets.single { it.source == UserAgentSource.USER }
        assertEquals("My Mac", createdUserPreset.title)

        effects.clear()
        vm.onEvent(LiteAppSettingsEvent.SelectUserAgent(createdUserPreset.userAgent))
        advanceUntilIdle()
        assertEquals(customMacUa, liteAppRepository.getByKey(key)!!.settings.userAgent)
        assertEquals("\"macOS\"", vm.state.value.userAgentPreview?.secChUaPlatform)
        assertTrue(LiteAppSettingsEffect.NotifyBrowserChanged(reloadWebView = true) in effects)

        // Edit active USER preset -> syncs LiteApp.settings.userAgent + reloadWebView=true + Rust preview
        effects.clear()
        val updatedWinUa = "Mozilla/5.0 (Windows NT 10.0; Win64) Chrome/134.0.0.0 Custom/2.0"
        vm.onEvent(LiteAppSettingsEvent.OpenEditUserAgentPresetModal(createdUserPreset))
        assertNotNull(vm.state.value.activeModal)
        vm.onEvent(LiteAppSettingsEvent.SaveUserAgentPreset(createdUserPreset.id, "My Windows", updatedWinUa))
        advanceUntilIdle()

        assertNull(vm.state.value.activeModal)
        assertEquals(updatedWinUa, liteAppRepository.getByKey(key)!!.settings.userAgent)
        assertEquals(updatedWinUa, vm.state.value.settings.userAgent)
        assertEquals("\"Windows\"", vm.state.value.userAgentPreview?.secChUaPlatform)
        assertTrue(LiteAppSettingsEffect.NotifyBrowserChanged(reloadWebView = true) in effects)

        // Delete active USER preset -> resets to mobile + reloadWebView=true + Rust preview
        effects.clear()
        val editedPreset = vm.state.value.userAgentPresets.single { it.id == createdUserPreset.id }
        vm.onEvent(LiteAppSettingsEvent.DeleteUserAgentPreset(editedPreset))
        advanceUntilIdle()

        assertTrue(vm.state.value.userAgentPresets.none { it.source == UserAgentSource.USER })
        assertEquals(CoreWebViewSettings.USER_AGENT_MOBILE, liteAppRepository.getByKey(key)!!.settings.userAgent)
        assertEquals(CoreWebViewSettings.USER_AGENT_MOBILE, vm.state.value.settings.userAgent)
        assertEquals("\"Android\"", vm.state.value.userAgentPreview?.secChUaPlatform)
        assertTrue(LiteAppSettingsEffect.NotifyBrowserChanged(reloadWebView = true) in effects)
        assertTrue(LiteAppSettingsEffect.ShowToast(SettingsToastKey.USER_AGENT_PRESET_DELETED) in effects)

        collectJob.cancel()
    }

    @Test
    fun userAgentPreview_reportsClientHintsJsSyncAndDesktopModeOverrideLifecycle() = runTest(testDispatcher) {
        val key = "ua-preview-lifecycle"
        liteAppRepository.upsertLiteApp(
            LiteApp(key = key, name = "Preview App", startUrl = "https://preview.example/"),
        )
        val firefoxLinuxUa = "Mozilla/5.0 (X11; Linux x86_64; rv:136.0) Gecko/20100101 Firefox/136.0"
        val customMobileUa = "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0) Mobile Safari/604.1"
        userAgentPresetRepository.syncBundledPresets(
            listOf(
                BundledUserAgentItem(
                    title = "Firefox on Linux (Desktop)",
                    userAgent = firefoxLinuxUa,
                ),
            ),
        )

        val vm = createViewModel()
        val effects = mutableListOf<LiteAppSettingsEffect>()
        val collectJob = collectEffects(vm, effects)

        vm.bindLiteApp(key, discoveredPageMetadata = null)
        advanceUntilIdle()

        val defaultPreview = vm.state.value.userAgentPreview
        assertNotNull(defaultPreview)
        assertTrue(defaultPreview!!.sendClientHints)
        assertFalse(defaultPreview.needsJsSync)
        assertFalse(defaultPreview.hideUserAgentData)
        assertFalse(defaultPreview.desktopModeOverride)

        // Non-Chromium Firefox preset reports honest Client Hints disabled + JS sync + hidden userAgentData
        vm.onEvent(LiteAppSettingsEvent.SelectUserAgent(firefoxLinuxUa))
        advanceUntilIdle()

        val firefoxPreview = vm.state.value.userAgentPreview
        assertNotNull(firefoxPreview)
        assertFalse(firefoxPreview!!.sendClientHints)
        assertTrue(firefoxPreview.needsJsSync)
        assertTrue(firefoxPreview.hideUserAgentData)
        assertEquals("Linux x86_64", firefoxPreview.jsPlatform)
        assertEquals("", firefoxPreview.secChUa)
        assertEquals("", firefoxPreview.secChUaMobile)
        assertEquals("", firefoxPreview.secChUaPlatform)
        assertFalse(firefoxPreview.desktopModeOverride)

        // Desktop Firefox with desktopMode = true stays intact (not overridden)
        liteAppRepository.updateSettings(
            key,
            CoreWebViewSettings(userAgent = firefoxLinuxUa, desktopMode = true),
        )
        vm.bindLiteApp(key, discoveredPageMetadata = null, forceReload = true)
        advanceUntilIdle()

        val firefoxDesktopFlagPreview = vm.state.value.userAgentPreview
        assertNotNull(firefoxDesktopFlagPreview)
        assertEquals(firefoxLinuxUa, firefoxDesktopFlagPreview!!.userAgent)
        assertFalse(firefoxDesktopFlagPreview.desktopModeOverride)

        // Mobile Default with desktopMode = true reports desktopModeOverride = true and Linux Desktop Chrome UA
        liteAppRepository.updateSettings(
            key,
            CoreWebViewSettings(userAgent = CoreWebViewSettings.USER_AGENT_MOBILE, desktopMode = true),
        )
        vm.bindLiteApp(key, discoveredPageMetadata = null, forceReload = true)
        advanceUntilIdle()

        val mobileOverriddenPreview = vm.state.value.userAgentPreview
        assertNotNull(mobileOverriddenPreview)
        assertTrue(mobileOverriddenPreview!!.desktopModeOverride)
        assertTrue(mobileOverriddenPreview.userAgent.contains("X11; Linux x86_64"))
        assertTrue(mobileOverriddenPreview.sendClientHints)
        assertTrue(mobileOverriddenPreview.needsJsSync)
        assertEquals("Linux x86_64", mobileOverriddenPreview.jsPlatform)

        // Selecting USER_AGENT_MOBILE clears desktopMode = false and desktopModeOverride = false
        effects.clear()
        vm.onEvent(LiteAppSettingsEvent.SelectUserAgent(CoreWebViewSettings.USER_AGENT_MOBILE))
        advanceUntilIdle()

        assertFalse(vm.state.value.settings.desktopMode)
        assertFalse(liteAppRepository.getByKey(key)!!.settings.desktopMode)
        assertFalse(vm.state.value.userAgentPreview!!.desktopModeOverride)
        assertFalse(vm.state.value.userAgentPreview!!.needsJsSync)
        assertTrue(LiteAppSettingsEffect.NotifyBrowserChanged(reloadWebView = true) in effects)

        // Create and select a custom mobile USER preset, then enable desktopMode externally via QuickSettings
        vm.onEvent(LiteAppSettingsEvent.OpenAddUserAgentPresetModal)
        vm.onEvent(LiteAppSettingsEvent.SaveUserAgentPreset(null, "My iPhone", customMobileUa))
        advanceUntilIdle()
        val customPreset = vm.state.value.userAgentPresets.single { it.source == UserAgentSource.USER }

        liteAppRepository.updateSettings(
            key,
            CoreWebViewSettings(userAgent = customPreset.userAgent, desktopMode = true),
        )
        vm.bindLiteApp(key, discoveredPageMetadata = null, forceReload = true)
        advanceUntilIdle()

        assertEquals(customPreset.userAgent, vm.state.value.settings.userAgent)
        assertTrue(vm.state.value.settings.desktopMode)
        assertTrue(vm.state.value.userAgentPreview!!.desktopModeOverride)
        assertTrue(vm.state.value.userAgentPreview!!.userAgent.contains("X11; Linux x86_64"))

        // Deleting active custom preset while desktopMode = true clears desktopMode and falls back to mobile
        effects.clear()
        vm.onEvent(LiteAppSettingsEvent.DeleteUserAgentPreset(customPreset))
        advanceUntilIdle()

        assertFalse(vm.state.value.settings.desktopMode)
        assertEquals(CoreWebViewSettings.USER_AGENT_MOBILE, vm.state.value.settings.userAgent)
        val persistedAfterDelete = liteAppRepository.getByKey(key)!!.settings
        assertFalse(persistedAfterDelete.desktopMode)
        assertEquals(CoreWebViewSettings.USER_AGENT_MOBILE, persistedAfterDelete.userAgent)
        assertFalse(vm.state.value.userAgentPreview!!.desktopModeOverride)
        assertFalse(vm.state.value.userAgentPreview!!.needsJsSync)
        assertTrue(LiteAppSettingsEffect.NotifyBrowserChanged(reloadWebView = true) in effects)

        collectJob.cancel()
    }

    @Test
    fun tagsAndEndpointsAndLiveTester_assignDuplicatesCreateAndSyncBookmarksOrSearch() = runTest(testDispatcher) {
        val key = "tags-endpoints-app"
        liteAppRepository.upsertLiteApp(
            LiteApp(key = key, name = "Feeds App", startUrl = "https://feeds.example/"),
        )
        liteAppRepository.insertTag("Existing")

        val testGate = CompletableDeferred<Result<HttpFetchResult>>()
        var useGate = false
        val rssXml = """
            <?xml version="1.0" encoding="UTF-8"?>
            <rss version="2.0"><channel><title>Feed</title>
              <item><title>RSS One</title><link>https://feeds.example/1</link></item>
              <item><title>RSS Two</title><link>https://feeds.example/2</link></item>
            </channel></rss>
        """.trimIndent().toByteArray(Charsets.UTF_8)
        val monitorHtml = """
            <html><body><div class="post"><a href="/p1">Monitor One</a></div></body></html>
        """.trimIndent().toByteArray(Charsets.UTF_8)

        fakeHttpFetcher = TestHttpFetcher { url, _, _, _ ->
            when {
                useGate -> testGate.await()
                url == "https://feeds.example/rss.xml" -> Result.success(
                    HttpFetchResult(200, url, rssXml, "application/rss+xml"),
                )
                url == "https://feeds.example/page" -> Result.success(
                    HttpFetchResult(200, url, monitorHtml, "text/html; charset=utf-8"),
                )
                else -> Result.failure(IOException("Unexpected $url"))
            }
        }

        val vm = createViewModel()
        val effects = mutableListOf<LiteAppSettingsEffect>()
        val collectJob = collectEffects(vm, effects)

        vm.bindLiteApp(key, discoveredPageMetadata = null)
        advanceUntilIdle()

        // Tags: toggle existing, create new, and create duplicate (exact & case-insensitive) without crash
        val existingTag = vm.state.value.allTags.single { it.name == "Existing" }
        vm.onEvent(LiteAppSettingsEvent.ToggleTag(existingTag, assigned = true))
        advanceUntilIdle()
        assertEquals(setOf("Existing"), vm.state.value.assignedTagNames)
        vm.onEvent(LiteAppSettingsEvent.ToggleTag(existingTag, assigned = false))
        advanceUntilIdle()
        assertTrue(vm.state.value.assignedTagNames.isEmpty())

        vm.onEvent(LiteAppSettingsEvent.CreateAndAssignTag("Tech"))
        advanceUntilIdle()
        assertEquals(setOf("Tech"), vm.state.value.assignedTagNames)
        assertEquals(2, liteAppRepository.getAllTags().size)

        vm.onEvent(LiteAppSettingsEvent.ToggleTag(vm.state.value.allTags.single { it.name == "Tech" }, assigned = false))
        advanceUntilIdle()
        vm.onEvent(LiteAppSettingsEvent.CreateAndAssignTag("  tech  "))
        advanceUntilIdle()
        assertEquals(setOf("Tech"), vm.state.value.assignedTagNames)
        assertEquals(2, liteAppRepository.getAllTags().size)

        // Endpoints: add, edit, toggle, delete BOOKMARK & SEARCH syncs browser with reloadWebView=false
        effects.clear()
        vm.onEvent(
            LiteAppSettingsEvent.SaveEndpoint(
                role = EndpointRole.BOOKMARK,
                editingId = null,
                name = "Docs",
                url = "https://feeds.example/docs",
                selector = null,
            ),
        )
        advanceUntilIdle()
        val bm = vm.state.value.endpointsByRole[EndpointRole.BOOKMARK]!!.single()
        assertTrue(LiteAppSettingsEffect.NotifyBrowserChanged(false) in effects)

        effects.clear()
        vm.onEvent(LiteAppSettingsEvent.SaveEndpoint(EndpointRole.BOOKMARK, bm.id, "Docs v2", bm.url, null))
        advanceUntilIdle()
        assertEquals("Docs v2", vm.state.value.endpointsByRole[EndpointRole.BOOKMARK]!!.single().name)
        assertTrue(LiteAppSettingsEffect.NotifyBrowserChanged(false) in effects)

        effects.clear()
        vm.onEvent(LiteAppSettingsEvent.ToggleEndpointEnabled(bm.id, enabled = false))
        advanceUntilIdle()
        assertFalse(vm.state.value.endpointsByRole[EndpointRole.BOOKMARK]!!.single().enabled)
        assertTrue(LiteAppSettingsEffect.NotifyBrowserChanged(false) in effects)

        effects.clear()
        vm.onEvent(LiteAppSettingsEvent.ConfirmDeleteEndpoint(bm))
        advanceUntilIdle()
        assertTrue(vm.state.value.endpointsByRole[EndpointRole.BOOKMARK].orEmpty().isEmpty())
        assertTrue(LiteAppSettingsEffect.NotifyBrowserChanged(false) in effects)

        effects.clear()
        vm.onEvent(
            LiteAppSettingsEvent.SaveEndpoint(
                role = EndpointRole.SEARCH,
                editingId = null,
                name = "Site Search",
                url = "https://feeds.example/search?q=%s",
                selector = null,
            ),
        )
        advanceUntilIdle()
        assertEquals(1, vm.state.value.endpointsByRole[EndpointRole.SEARCH]?.size)
        assertTrue(LiteAppSettingsEffect.NotifyBrowserChanged(false) in effects)

        // 1-tap discovered feed addition
        vm.onEvent(LiteAppSettingsEvent.AddDiscoveredFeed("https://feeds.example/rss.xml"))
        advanceUntilIdle()
        assertEquals(1, vm.state.value.endpointsByRole[EndpointRole.FEED]?.size)

        // Live EndpointTester for FEED and MONITOR
        vm.onEvent(LiteAppSettingsEvent.TestEndpoint(EndpointRole.FEED, "https://feeds.example/rss.xml"))
        advanceUntilIdle()
        assertEquals(2, vm.state.value.endpointTestState.matchedCount)
        assertEquals("RSS One", vm.state.value.endpointTestState.previewEntries.first().title)

        vm.onEvent(LiteAppSettingsEvent.TestEndpoint(EndpointRole.MONITOR, "https://feeds.example/page", ".post a"))
        advanceUntilIdle()
        assertEquals(1, vm.state.value.endpointTestState.matchedCount)
        assertEquals("Monitor One", vm.state.value.endpointTestState.previewEntries.single().title)

        // Dismissing EditEndpoint modal mid-flight cancels test job cleanly
        useGate = true
        vm.onEvent(LiteAppSettingsEvent.OpenAddEndpointModal(EndpointRole.FEED))
        vm.onEvent(LiteAppSettingsEvent.TestEndpoint(EndpointRole.FEED, "https://feeds.example/slow.xml"))
        runCurrent()
        assertTrue(vm.state.value.endpointTestState.isTesting)

        vm.onEvent(LiteAppSettingsEvent.DismissModal)
        assertNull(vm.state.value.activeModal)
        assertFalse(vm.state.value.endpointTestState.isTesting)

        testGate.complete(Result.success(HttpFetchResult(200, "https://feeds.example/slow.xml", rssXml, "application/rss+xml")))
        advanceUntilIdle()
        assertNull(vm.state.value.endpointTestState.matchedCount)

        collectJob.cancel()
    }

    @Test
    fun blockLists_immediateFetchParseOnAddEnforcesHttpsPostRedirectAndReloadsOnCatalogChanges() =
        runTest(testDispatcher) {
            val key = "blocker-catalog-app"
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = key,
                    name = "Blocker App",
                    startUrl = "https://safe.example/",
                    settings = CoreWebViewSettings(blockMalware = true),
                ),
            )
            blockListRepository.syncBundledConfig(
                listOf(
                    BlockListConfigItem(
                        name = "Bundled Base",
                        url = "https://bundled.example/base.txt",
                        enabled = true,
                    ),
                ),
            )
            val bundledList = blockListRepository.getAllBlockLists().single()
            blockListRepository.updateHosts(bundledList.id, 1L, "base.bad.example", fakeClockMs)

            var reloadCalls = 0
            val midFlightGate = CompletableDeferred<Result<HttpFetchResult>>()
            var syncShouldFail = false
            var syncErrorReason: String? = null

            fakeHttpFetcher = TestHttpFetcher { url, _, _, _ ->
                when (url) {
                    "https://lists.example/ads.txt" -> Result.success(
                        HttpFetchResult(
                            statusCode = 200,
                            finalUrl = "https://cdn.lists.example/ads.txt",
                            bodyBytes = "0.0.0.0 ad1.example\n0.0.0.0 ad2.example\n".toByteArray(Charsets.UTF_8),
                            contentType = "text/plain",
                        ),
                    )
                    "https://lists.example/404.txt" -> Result.success(
                        HttpFetchResult(404, url, "Not found".toByteArray(), "text/plain"),
                    )
                    "https://lists.example/cleartext-redir" -> Result.success(
                        HttpFetchResult(
                            statusCode = 200,
                            finalUrl = "http://insecure.example/hosts.txt",
                            bodyBytes = "0.0.0.0 tracker.example".toByteArray(Charsets.UTF_8),
                            contentType = "text/plain",
                        ),
                    )
                    "https://lists.example/dup-redir" -> Result.success(
                        HttpFetchResult(
                            statusCode = 200,
                            finalUrl = "https://cdn.lists.example/ads.txt",
                            bodyBytes = "0.0.0.0 ad1.example".toByteArray(Charsets.UTF_8),
                            contentType = "text/plain",
                        ),
                    )
                    "https://lists.example/empty.txt" -> Result.success(
                        HttpFetchResult(
                            statusCode = 200,
                            finalUrl = url,
                            bodyBytes = "# comment only\n127.0.0.1 localhost\n".toByteArray(Charsets.UTF_8),
                            contentType = "text/plain",
                        ),
                    )
                    "https://lists.example/slow.txt" -> midFlightGate.await()
                    else -> Result.failure(IOException("Unexpected $url"))
                }
            }

            suspend fun reloadFromDb(): Result<Unit> {
                reloadCalls++
                val merged = blockListRepository.loadMergedEnabledHosts()
                blockerEngine.replaceHosts(merged)
                return Result.success(Unit)
            }

            val vm = createViewModel(
                ensureContentBlockerHydratedFn = { reloadFromDb() },
                reloadContentBlockerEngineFn = { reloadFromDb() },
                blockedHostCountFn = { blockerEngine.hostCount().toLong() },
                syncContentBlockersFn = {
                    if (syncShouldFail) {
                        Result.failure(IOException(syncErrorReason ?: "Sync failed"))
                    } else {
                        fakeClockMs += 60_000L
                        blockListRepository.updateHosts(bundledList.id, 2L, "base.bad.example\nnew.bad.example", fakeClockMs)
                        prefsRepository.setContentBlockerLastFetchedMs(fakeClockMs)
                        reloadFromDb()
                    }
                },
            )
            val effects = mutableListOf<LiteAppSettingsEffect>()
            val collectJob = collectEffects(vm, effects)

            vm.bindLiteApp(key, discoveredPageMetadata = null)
            advanceUntilIdle()
            assertEquals(1L, vm.state.value.blockedHostCount)

            // Valid add with non-duplicate HTTPS redirect
            effects.clear()
            reloadCalls = 0
            vm.onEvent(LiteAppSettingsEvent.OpenAddBlockListModal)
            vm.onEvent(LiteAppSettingsEvent.UpdateAddBlockListFields("Custom Ads", "https://lists.example/ads.txt"))
            vm.onEvent(LiteAppSettingsEvent.SubmitAddBlockList)
            advanceUntilIdle()

            assertNull(vm.state.value.activeModal)
            val customList = blockListRepository.getAllBlockLists().single { it.source == BlockListSource.USER }
            assertEquals("https://cdn.lists.example/ads.txt", customList.sourceUrl)
            assertEquals(2L, customList.hostCount)
            assertEquals(1, reloadCalls)
            assertEquals(3L, vm.state.value.blockedHostCount)
            assertTrue(LiteAppSettingsEffect.NotifyBrowserChanged(reloadWebView = true) in effects)
            assertTrue(effects.any { it is LiteAppSettingsEffect.ShowToast && it.key == SettingsToastKey.BLOCKLIST_ADDED })

            // HTTP 404 keeps modal open with inline error and inserts 0 DB rows
            val rowCountBeforeFailures = blockListRepository.getAllBlockLists().size
            vm.onEvent(LiteAppSettingsEvent.OpenAddBlockListModal)
            vm.onEvent(LiteAppSettingsEvent.UpdateAddBlockListFields("404 List", "https://lists.example/404.txt"))
            vm.onEvent(LiteAppSettingsEvent.SubmitAddBlockList)
            advanceUntilIdle()
            var addModal = vm.state.value.activeModal as LiteAppSettingsModal.AddBlockList
            assertFalse(addModal.isSubmitting)
            assertEquals(SettingsValidationError.BLOCKLIST_FETCH_FAILED, addModal.validationError)
            assertEquals(rowCountBeforeFailures, blockListRepository.getAllBlockLists().size)

            // Cleartext non-loopback post-redirect rejected
            vm.onEvent(LiteAppSettingsEvent.UpdateAddBlockListFields("Bad Redir", "https://lists.example/cleartext-redir"))
            vm.onEvent(LiteAppSettingsEvent.SubmitAddBlockList)
            advanceUntilIdle()
            addModal = vm.state.value.activeModal as LiteAppSettingsModal.AddBlockList
            assertEquals(SettingsValidationError.URL_REQUIRES_HTTPS_OR_LOOPBACK, addModal.validationError)
            assertEquals(rowCountBeforeFailures, blockListRepository.getAllBlockLists().size)

            // Duplicate post-redirect finalUrl rejected
            vm.onEvent(LiteAppSettingsEvent.UpdateAddBlockListFields("Dup Redir", "https://lists.example/dup-redir"))
            vm.onEvent(LiteAppSettingsEvent.SubmitAddBlockList)
            advanceUntilIdle()
            addModal = vm.state.value.activeModal as LiteAppSettingsModal.AddBlockList
            assertEquals(SettingsValidationError.BLOCKLIST_DUPLICATE, addModal.validationError)
            assertEquals(rowCountBeforeFailures, blockListRepository.getAllBlockLists().size)

            // 0-host body rejected
            vm.onEvent(LiteAppSettingsEvent.UpdateAddBlockListFields("Empty Hosts", "https://lists.example/empty.txt"))
            vm.onEvent(LiteAppSettingsEvent.SubmitAddBlockList)
            advanceUntilIdle()
            addModal = vm.state.value.activeModal as LiteAppSettingsModal.AddBlockList
            assertEquals(SettingsValidationError.BLOCKLIST_EMPTY_HOSTS, addModal.validationError)
            assertEquals(rowCountBeforeFailures, blockListRepository.getAllBlockLists().size)

            // Dismissing modal mid-fetch cancels cleanly with 0 DB rows added and 0 reloads
            reloadCalls = 0
            vm.onEvent(LiteAppSettingsEvent.UpdateAddBlockListFields("Slow List", "https://lists.example/slow.txt"))
            vm.onEvent(LiteAppSettingsEvent.SubmitAddBlockList)
            runCurrent()
            assertTrue((vm.state.value.activeModal as LiteAppSettingsModal.AddBlockList).isSubmitting)

            vm.onEvent(LiteAppSettingsEvent.DismissModal)
            assertNull(vm.state.value.activeModal)
            midFlightGate.complete(
                Result.success(
                    HttpFetchResult(200, "https://lists.example/slow.txt", "0.0.0.0 slow.example".toByteArray(), "text/plain"),
                ),
            )
            advanceUntilIdle()
            assertEquals(rowCountBeforeFailures, blockListRepository.getAllBlockLists().size)
            assertEquals(0, reloadCalls)

            // Toggle list disabled reloads engine, updates count, and emits NotifyBrowserChanged(blockMalware)
            effects.clear()
            vm.onEvent(LiteAppSettingsEvent.ToggleBlockListEnabled(customList.id, enabled = false))
            advanceUntilIdle()
            assertEquals(1, reloadCalls)
            assertEquals(1L, vm.state.value.blockedHostCount)
            assertTrue(LiteAppSettingsEffect.NotifyBrowserChanged(reloadWebView = true) in effects)

            // Bundled list cannot be deleted
            vm.onEvent(LiteAppSettingsEvent.RequestDeleteBlockList(bundledList))
            assertNull(vm.state.value.activeModal)
            vm.onEvent(LiteAppSettingsEvent.ConfirmDeleteBlockList(bundledList))
            advanceUntilIdle()
            assertEquals(2, blockListRepository.getAllBlockLists().size)

            // Delete USER list reloads engine and updates count
            effects.clear()
            vm.onEvent(LiteAppSettingsEvent.RequestDeleteBlockList(customList))
            assertTrue(vm.state.value.activeModal is LiteAppSettingsModal.ConfirmDeleteBlockList)
            vm.onEvent(LiteAppSettingsEvent.ConfirmDeleteBlockList(customList))
            advanceUntilIdle()
            assertEquals(1, blockListRepository.getAllBlockLists().size)
            assertEquals(2, reloadCalls)
            assertEquals(1L, vm.state.value.blockedHostCount)
            assertTrue(LiteAppSettingsEffect.NotifyBrowserChanged(reloadWebView = true) in effects)
            assertTrue(effects.any { it is LiteAppSettingsEffect.ShowToast && it.key == SettingsToastKey.BLOCKLIST_DELETED })

            // Refresh updates blockLists, count, and timestamp; when blockMalware == false, reloadWebView == false
            vm.onEvent(LiteAppSettingsEvent.SetBlockMalware(false))
            advanceUntilIdle()
            effects.clear()
            vm.onEvent(LiteAppSettingsEvent.RefreshBlockLists)
            advanceUntilIdle()
            assertEquals(2L, vm.state.value.blockedHostCount)
            assertEquals(fakeClockMs, vm.state.value.contentBlockerLastFetchedMs)
            assertNull(vm.state.value.blockListError)
            assertTrue(LiteAppSettingsEffect.NotifyBrowserChanged(reloadWebView = false) in effects)
            assertTrue(effects.any { it is LiteAppSettingsEffect.ShowToast && it.key == SettingsToastKey.BLOCKLIST_REFRESHED })

            // Refresh failure surfaces blockListError cleanly
            syncShouldFail = true
            syncErrorReason = "Offline sync timeout"
            vm.onEvent(LiteAppSettingsEvent.RefreshBlockLists)
            advanceUntilIdle()
            assertFalse(vm.state.value.isSyncingBlockLists)
            assertEquals("Offline sync timeout", vm.state.value.blockListError)

            vm.onEvent(LiteAppSettingsEvent.DismissBlockListError)
            assertNull(vm.state.value.blockListError)

            collectJob.cancel()
        }

    @Test
    fun readerFontsCopyHexRebindAndOnCleared_enforceValidationAndCancelInFlightJobs() = runTest(testDispatcher) {
        val key = "fonts-hex-app"
        liteAppRepository.upsertLiteApp(
            LiteApp(key = key, name = "Fonts App", startUrl = "https://fonts.example/"),
        )
        val initialFont = File(filesDir, "fonts/literata-book.ttf").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(0, 1, 0, 0))
        }

        var downloadAttempt = 0
        val hangingFetchGate = CompletableDeferred<Result<HttpFetchResult>>()
        fakeHttpFetcher = TestHttpFetcher { _, _, _, _ -> hangingFetchGate.await() }

        val store = ViewModelStore()
        val factory = object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                require(modelClass.isAssignableFrom(LiteAppSettingsViewModel::class.java))
                return requireNotNull(
                    modelClass.cast(
                        createViewModel(
                            downloadBundledFontsFn = {
                                downloadAttempt++
                                if (downloadAttempt == 1) {
                                    Result.failure(IOException("Font CDN unreachable"))
                                } else {
                                    File(filesDir, "fonts/open-sans.otf").writeBytes(byteArrayOf(0, 1, 0, 0))
                                    Result.success(Unit)
                                }
                            },
                        ),
                    ),
                )
            }
        }
        val vm = ViewModelProvider(store, factory)[LiteAppSettingsViewModel::class.java]
        val effects = mutableListOf<LiteAppSettingsEffect>()
        val collectJob = collectEffects(vm, effects)

        // Reserved DEFAULT key refuses binding cleanly
        vm.bindLiteApp(DEFAULT_LITE_APP_KEY, discoveredPageMetadata = null)
        advanceUntilIdle()
        assertFalse(vm.state.value.canPersistSettings)
        assertNull(vm.state.value.liteAppKey)

        // Bind saved key, then soft rebind (!forceReload) refreshes discoveredPageMetadata without resetting
        vm.bindLiteApp(key, discoveredPageMetadata = null, activePageUrl = "https://fonts.example/a")
        advanceUntilIdle()
        assertTrue(vm.state.value.canPersistSettings)

        val updatedMetadata = DiscoveredPageMetadata(
            pageUrl = "https://fonts.example/b",
            faviconUrl = "https://fonts.example/icon.png",
            themeColorHex = "#336699",
            feedUrls = emptyList(),
        )
        vm.bindLiteApp(key, discoveredPageMetadata = updatedMetadata, activePageUrl = "https://fonts.example/b")
        assertEquals(updatedMetadata, vm.state.value.discoveredPageMetadata)

        // Reader font picker, path validation, and bundled download error/recovery
        vm.onEvent(LiteAppSettingsEvent.OpenReaderFontPicker)
        advanceUntilIdle()
        assertEquals(LiteAppSettingsModal.ReaderFontPicker, vm.state.value.activeModal)
        assertEquals(listOf("literata book"), vm.state.value.installedFonts.map { it.displayName })

        vm.onEvent(LiteAppSettingsEvent.SelectReaderFont(initialFont.canonicalPath))
        advanceUntilIdle()
        assertNull(vm.state.value.activeModal)
        assertEquals(initialFont.canonicalPath, vm.state.value.selectedReaderFontPath)
        assertEquals(initialFont.canonicalPath, prefsRepository.getReaderFontFile())

        // Path traversal / non-fonts path rejected cleanly to null
        vm.onEvent(LiteAppSettingsEvent.SelectReaderFont(File(filesDir, "escape.ttf").absolutePath))
        advanceUntilIdle()
        assertNull(vm.state.value.selectedReaderFontPath)
        assertNull(prefsRepository.getReaderFontFile())

        vm.onEvent(LiteAppSettingsEvent.DownloadReaderFonts)
        advanceUntilIdle()
        assertFalse(vm.state.value.isDownloadingFonts)
        assertEquals("Font CDN unreachable", vm.state.value.fontDownloadError)

        vm.onEvent(LiteAppSettingsEvent.DownloadReaderFonts)
        advanceUntilIdle()
        assertNull(vm.state.value.fontDownloadError)
        assertEquals(2, vm.state.value.installedFonts.size)

        // Material You color hex copy
        vm.onEvent(LiteAppSettingsEvent.CopyColorHex("  #007FEF  "))
        assertTrue(LiteAppSettingsEffect.CopyToClipboard("#007FEF") in effects)
        assertTrue(LiteAppSettingsEffect.ShowToast(SettingsToastKey.HEX_COPIED) in effects)

        // ViewModelStore.clear() cancels in-flight test/blocklist coroutines cleanly
        vm.onEvent(LiteAppSettingsEvent.TestEndpoint(EndpointRole.FEED, "https://fonts.example/rss.xml"))
        runCurrent()
        assertTrue(vm.state.value.endpointTestState.isTesting)

        store.clear()
        hangingFetchGate.complete(
            Result.success(
                HttpFetchResult(
                    200,
                    "https://fonts.example/rss.xml",
                    "<rss version=\"2.0\"><channel><item><title>A</title><link>https://fonts.example/1</link></item></channel></rss>"
                        .toByteArray(),
                    "application/rss+xml",
                ),
            ),
        )
        advanceUntilIdle()
        assertNull(vm.state.value.endpointTestState.matchedCount)

        collectJob.cancel()
    }

    @Test
    fun bindLiteApp_whileLoadingMidRebind_blocksMutationsAndDoesNotLeakPreviousKey() = runTest(testDispatcher) {
        val key1 = "rebind-app-1"
        val key2 = "rebind-app-2"
        liteAppRepository.upsertLiteApp(
            LiteApp(
                key = key1,
                name = "App One",
                startUrl = "https://one.example/",
                settings = CoreWebViewSettings(javascript = true, textZoom = 100),
                permissions = Permissions(location = PermissionState.UNKNOWN),
            ),
        )
        liteAppRepository.upsertLiteApp(
            LiteApp(
                key = key2,
                name = "App Two",
                startUrl = "https://two.example/",
                settings = CoreWebViewSettings(javascript = true, textZoom = 140),
                permissions = Permissions(location = PermissionState.DENIED),
            ),
        )

        var bindAttempt = 0
        val secondBindGate = CompletableDeferred<Unit>()
        val vm = createViewModel(
            ensureContentBlockerHydratedFn = {
                bindAttempt++
                if (bindAttempt == 2) {
                    secondBindGate.await()
                }
                Result.success(Unit)
            },
        )
        val effects = mutableListOf<LiteAppSettingsEffect>()
        val collectJob = collectEffects(vm, effects)

        vm.bindLiteApp(key1, discoveredPageMetadata = null)
        advanceUntilIdle()
        assertEquals(key1, vm.state.value.liteAppKey)
        assertEquals("App One", vm.state.value.liteAppName)

        // Start rebind to key2 and hold while isLoading == true
        effects.clear()
        vm.bindLiteApp(key2, discoveredPageMetadata = null)
        runCurrent()
        assertTrue(vm.state.value.isLoading)
        assertEquals(key2, vm.state.value.liteAppKey)
        assertEquals("", vm.state.value.liteAppName)

        // Dispatch mutations during the loading window — every single one must fail closed
        vm.onEvent(LiteAppSettingsEvent.SetJavaScript(false))
        vm.onEvent(LiteAppSettingsEvent.SetTextZoom(200))
        vm.onEvent(LiteAppSettingsEvent.SetPermission(PermissionCategory.LOCATION, PermissionState.GRANTED))
        vm.onEvent(LiteAppSettingsEvent.OpenEditIdentityModal)
        vm.onEvent(LiteAppSettingsEvent.SaveIdentity("Corrupted", "https://corrupt.example/"))
        vm.onIconPngBytesPicked(SAMPLE_PNG_BYTES)
        runCurrent()

        assertNull(vm.state.value.activeModal)
        assertTrue(effects.none { it is LiteAppSettingsEffect.NotifyBrowserChanged })

        // Finish loading key2 and confirm neither key1 nor key2 was mutated
        secondBindGate.complete(Unit)
        advanceUntilIdle()

        assertFalse(vm.state.value.isLoading)
        assertEquals(key2, vm.state.value.liteAppKey)
        assertEquals("App Two", vm.state.value.liteAppName)
        assertEquals(140, vm.state.value.settings.textZoom)
        assertEquals(PermissionState.DENIED, vm.state.value.permissions.location)

        val persisted1 = liteAppRepository.getByKey(key1)!!
        assertEquals("App One", persisted1.name)
        assertTrue(persisted1.settings.javascript)
        assertEquals(100, persisted1.settings.textZoom)
        assertEquals(PermissionState.UNKNOWN, persisted1.permissions.location)

        val persisted2 = liteAppRepository.getByKey(key2)!!
        assertEquals("App Two", persisted2.name)
        assertTrue(persisted2.settings.javascript)
        assertEquals(140, persisted2.settings.textZoom)
        assertEquals(PermissionState.DENIED, persisted2.permissions.location)
        assertNull(LiteAppIconStore.existingIconFileOrNull(filesDir, key2))
        assertTrue(effects.none { it is LiteAppSettingsEffect.NotifyBrowserChanged })

        collectJob.cancel()
    }

    @Test
    fun submitAddBlockList_updateHostsFailureOrCancellation_rollsBackPhantomRowAndSurfacesError() =
        runTest(testDispatcher) {
            val key = "blocklist-atomic-app"
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = key,
                    name = "Atomic Blocker",
                    startUrl = "https://atomic.example/",
                    settings = CoreWebViewSettings(blockMalware = true),
                ),
            )
            fakeHttpFetcher = TestHttpFetcher { url, _, _, _ ->
                Result.success(
                    HttpFetchResult(
                        statusCode = 200,
                        finalUrl = url,
                        bodyBytes = "0.0.0.0 bad1.example\n0.0.0.0 bad2.example\n".toByteArray(Charsets.UTF_8),
                        contentType = "text/plain",
                    ),
                )
            }

            // Part A: SQLite updateHosts failure rolls back inserted row and keeps modal open with inline error
            blockerDriver.execute(
                null,
                """
                CREATE TRIGGER fail_hosts_update
                BEFORE UPDATE ON BlockList
                WHEN NEW.hosts IS NOT NULL
                BEGIN
                    SELECT RAISE(ABORT, 'simulated updateHosts failure');
                END;
                """.trimIndent(),
                0,
            )

            val vmFailure = createViewModel()
            val effects = mutableListOf<LiteAppSettingsEffect>()
            val collectJob = collectEffects(vmFailure, effects)
            vmFailure.bindLiteApp(key, discoveredPageMetadata = null)
            advanceUntilIdle()

            vmFailure.onEvent(LiteAppSettingsEvent.OpenAddBlockListModal)
            vmFailure.onEvent(LiteAppSettingsEvent.UpdateAddBlockListFields("Fail Update", "https://lists.example/a.txt"))
            vmFailure.onEvent(LiteAppSettingsEvent.SubmitAddBlockList)
            advanceUntilIdle()

            assertTrue(blockListRepository.getAllBlockLists().isEmpty())
            val failedModal = vmFailure.state.value.activeModal as LiteAppSettingsModal.AddBlockList
            assertFalse(failedModal.isSubmitting)
            assertEquals(SettingsValidationError.BLOCKLIST_FETCH_FAILED, failedModal.validationError)
            assertTrue(failedModal.errorMessage?.contains("simulated updateHosts failure") == true)
            assertTrue(effects.none { it is LiteAppSettingsEffect.NotifyBrowserChanged })
            collectJob.cancel()

            blockerDriver.execute(null, "DROP TRIGGER fail_hosts_update;", 0)

            // Part B: DismissModal right between addUserBlockList and updateHosts rolls back phantom row cleanly
            val hookIo = HookableIoDispatcher(testDispatcher)
            val blockerDb = DatabaseFactory.createContentBlockerDatabase(blockerDriver)
            val hookedBlockListRepo = BlockListRepository(blockerDb, hookIo)
            var repoDispatchCount = 0
            var sawPreUpdateInsert = false
            var vmForDismiss: LiteAppSettingsViewModel? = null
            hookIo.afterRun = {
                repoDispatchCount++
                // #1 = handleSubmitAddBlockList.getAllBlockLists(), #2 = commitValidatedBlockList.getAllBlockLists(),
                // #3 = addUserBlockList()
                if (repoDispatchCount == 3) {
                    val insertedCount = blockerDb.blockListQueries.getAllBlockLists().executeAsList().size
                    sawPreUpdateInsert = insertedCount == 1
                    vmForDismiss?.onEvent(LiteAppSettingsEvent.DismissModal)
                }
            }
            val vmDismiss = createViewModel(blockListRepoOverride = hookedBlockListRepo)
            vmForDismiss = vmDismiss
            vmDismiss.bindLiteApp(key, discoveredPageMetadata = null)
            advanceUntilIdle()

            repoDispatchCount = 0
            vmDismiss.onEvent(LiteAppSettingsEvent.OpenAddBlockListModal)
            vmDismiss.onEvent(LiteAppSettingsEvent.UpdateAddBlockListFields("Dismiss Mid Commit", "https://lists.example/b.txt"))
            vmDismiss.onEvent(LiteAppSettingsEvent.SubmitAddBlockList)
            advanceUntilIdle()

            assertTrue(sawPreUpdateInsert)
            assertNull(vmDismiss.state.value.activeModal)
            assertTrue(blockListRepository.getAllBlockLists().isEmpty())

            // Part C: CancellationException during updateHosts (via ViewModelStore.clear()) rolls back phantom row
            val cancelHookIo = HookableIoDispatcher(testDispatcher)
            val cancelBlockListRepo = BlockListRepository(blockerDb, cancelHookIo)
            var cancelDispatchCount = 0
            val store = ViewModelStore()
            cancelHookIo.pausePredicate = {
                cancelDispatchCount++
                // #1 = pre-check getAllBlockLists(), #2 = commit getAllBlockLists(),
                // #3 = addUserBlockList(), #4 = updateHosts()
                cancelDispatchCount == 4
            }
            val factory = object : ViewModelProvider.Factory {
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    require(modelClass.isAssignableFrom(LiteAppSettingsViewModel::class.java))
                    return requireNotNull(
                        modelClass.cast(createViewModel(blockListRepoOverride = cancelBlockListRepo)),
                    )
                }
            }
            val vmCancel = ViewModelProvider(store, factory)[LiteAppSettingsViewModel::class.java]
            vmCancel.bindLiteApp(key, discoveredPageMetadata = null)
            advanceUntilIdle()

            cancelDispatchCount = 0
            vmCancel.onEvent(LiteAppSettingsEvent.OpenAddBlockListModal)
            vmCancel.onEvent(LiteAppSettingsEvent.UpdateAddBlockListFields("Cancel Update", "https://lists.example/c.txt"))
            vmCancel.onEvent(LiteAppSettingsEvent.SubmitAddBlockList)
            runCurrent()

            // addUserBlockList has committed; updateHosts is now paused right before execution
            assertEquals(1, blockListRepository.getAllBlockLists().size)
            assertNull(blockListRepository.getAllBlockLists().single().hostCount)

            store.clear()
            cancelHookIo.resumePaused()
            advanceUntilIdle()

            assertTrue(blockListRepository.getAllBlockLists().isEmpty())
        }

    @Test
    fun selectSandbox_followedByConfirmDeleteOrRebind_doesNotRaceOrLeakPendingUrl() = runTest(testDispatcher) {
        val key1 = "sandbox-race-1"
        val key2 = "sandbox-race-2"
        liteAppRepository.upsertLiteApp(
            LiteApp(
                key = key1,
                name = "Race One",
                startUrl = "https://race1.example/",
                sandbox = Sandbox.DEFAULT.suffix,
                settings = CoreWebViewSettings(textZoom = 100),
            ),
        )
        liteAppRepository.upsertLiteApp(
            LiteApp(
                key = key2,
                name = "Race Two",
                startUrl = "https://race2.example/",
                sandbox = Sandbox.BLUE.suffix,
            ),
        )

        val outOfOrderIo = OutOfOrderIoDispatcher(testDispatcher)
        val liteBoxDb = DatabaseFactory.createLiteBoxDatabase(liteBoxDriver)
        val outOfOrderLiteRepo = LiteAppRepository(liteBoxDb, liteBoxDriver, outOfOrderIo)
        val vm = createViewModel(
            liteAppRepoOverride = outOfOrderLiteRepo,
            ioDispatcher = outOfOrderIo,
        )
        val effects = mutableListOf<LiteAppSettingsEffect>()
        val collectJob = collectEffects(vm, effects)

        // Scenario A: ConfirmDeleteLiteApp immediately after SelectSandbox with an earlier write queued
        vm.bindLiteApp(key1, discoveredPageMetadata = null, activePageUrl = "https://race1.example/page")
        advanceUntilIdle()

        outOfOrderIo.reverseQueuedBlocks = true
        vm.onEvent(LiteAppSettingsEvent.SetTextZoom(180))
        vm.onEvent(LiteAppSettingsEvent.OpenSandboxPicker)
        vm.onEvent(LiteAppSettingsEvent.SelectSandbox(Sandbox.PURPLE))
        vm.onEvent(LiteAppSettingsEvent.ConfirmDeleteLiteApp)

        outOfOrderIo.drainLifoUntilIdle { advanceUntilIdle() }

        assertNull(liteAppRepository.getByKey(key1))
        assertNull(liteAppRepository.consumePendingUrl(key1))
        assertTrue(effects.none { it is LiteAppSettingsEffect.RelaunchInSandbox })
        assertTrue(LiteAppSettingsEffect.LiteAppDeleted in effects)

        // Scenario B: Re-bind immediately after SelectSandbox cancels relaunch and avoids stale PendingUrl
        outOfOrderIo.reverseQueuedBlocks = false
        liteAppRepository.upsertLiteApp(
            LiteApp(
                key = key1,
                name = "Race One Restored",
                startUrl = "https://race1.example/",
                sandbox = Sandbox.DEFAULT.suffix,
            ),
        )
        effects.clear()
        vm.bindLiteApp(key1, discoveredPageMetadata = null, activePageUrl = "https://race1.example/page", forceReload = true)
        advanceUntilIdle()

        outOfOrderIo.reverseQueuedBlocks = true
        vm.onEvent(LiteAppSettingsEvent.SetTextZoom(170))
        vm.onEvent(LiteAppSettingsEvent.SelectSandbox(Sandbox.RED))
        vm.bindLiteApp(key2, discoveredPageMetadata = null, activePageUrl = "https://race2.example/home")

        outOfOrderIo.drainLifoUntilIdle { advanceUntilIdle() }

        assertEquals(key2, vm.state.value.liteAppKey)
        assertEquals(Sandbox.BLUE, vm.state.value.sandbox)
        assertEquals(Sandbox.DEFAULT.suffix, liteAppRepository.getByKey(key1)!!.sandbox)
        assertNull(liteAppRepository.consumePendingUrl(key1))
        assertTrue(effects.none { it is LiteAppSettingsEffect.RelaunchInSandbox })

        collectJob.cancel()
    }

    @Test
    fun mutationPaths_doNotEmitNotifyBrowserChangedUntilDbWriteFinishes() = runTest(testDispatcher) {
        val key1 = "io-race-1"
        val key2 = "io-race-2"
        liteAppRepository.upsertLiteApp(
            LiteApp(
                key = key1,
                name = "Race App",
                startUrl = "https://race.example/",
                settings = CoreWebViewSettings(javascript = true),
            ),
        )
        liteAppRepository.upsertLiteApp(
            LiteApp(
                key = key2,
                name = "Other App",
                startUrl = "https://other.example/",
            ),
        )
        val userUa = "Mozilla/5.0 (X11; Linux x86_64) RaceBrowser/1.0"
        userAgentPresetRepository.addUserPreset("Race UA", userUa)
        liteAppRepository.updateSettings(key1, CoreWebViewSettings(javascript = true, userAgent = userUa))

        val outOfOrderIo = OutOfOrderIoDispatcher(testDispatcher)
        val liteBoxDb = DatabaseFactory.createLiteBoxDatabase(liteBoxDriver)
        val outOfOrderLiteRepo = LiteAppRepository(liteBoxDb, liteBoxDriver, outOfOrderIo)
        val outOfOrderUaRepo = UserAgentPresetRepository(liteBoxDb, outOfOrderIo)
        val vm = LiteAppSettingsViewModel(
            liteAppRepository = outOfOrderLiteRepo,
            userAgentPresetRepository = outOfOrderUaRepo,
            blockListRepository = blockListRepository,
            prefsRepository = prefsRepository,
            httpFetcher = fakeHttpFetcher,
            endpointTester = createEndpointTester(outOfOrderIo),
            filesDir = filesDir,
            isIncognitoProcess = false,
            resolveUserAgentFn = { major, value, desktop -> resolveUserAgentWithMode(major, value, desktop) },
            parseHostsTextFn = { raw -> blockerEngine.parseHostsText(raw) },
            ioDispatcher = outOfOrderIo,
            defaultDispatcher = testDispatcher,
            clock = { fakeClockMs },
        )
        val effects = mutableListOf<LiteAppSettingsEffect>()
        val collectJob = collectEffects(vm, effects)

        vm.bindLiteApp(key1, discoveredPageMetadata = null)
        advanceUntilIdle()
        val activePreset = vm.state.value.userAgentPresets.single { it.source == UserAgentSource.USER }

        // Pause IO writes before executing mutations and assert NotifyBrowserChanged waits for DB commit.
        effects.clear()
        outOfOrderIo.reverseQueuedBlocks = true
        vm.onEvent(LiteAppSettingsEvent.SetJavaScript(false))
        runCurrent()
        assertTrue(liteAppRepository.getByKey(key1)!!.settings.javascript)
        assertTrue(effects.none { it is LiteAppSettingsEffect.NotifyBrowserChanged })
        outOfOrderIo.drainLifoUntilIdle { advanceUntilIdle() }
        assertFalse(liteAppRepository.getByKey(key1)!!.settings.javascript)
        assertEquals(
            listOf(LiteAppSettingsEffect.NotifyBrowserChanged(reloadWebView = true)),
            effects.filterIsInstance<LiteAppSettingsEffect.NotifyBrowserChanged>(),
        )

        effects.clear()
        outOfOrderIo.reverseQueuedBlocks = true
        vm.onEvent(LiteAppSettingsEvent.SaveIdentity("Renamed Race", "https://renamed-race.example/"))
        vm.onEvent(LiteAppSettingsEvent.SetPermission(PermissionCategory.LOCATION, PermissionState.GRANTED))
        vm.onEvent(LiteAppSettingsEvent.ApplyCustomThemeColorHex("#112233"))
        vm.onEvent(
            LiteAppSettingsEvent.SaveEndpoint(
                role = EndpointRole.BOOKMARK,
                editingId = null,
                name = "Race BM",
                url = "https://race.example/bm",
                selector = null,
            ),
        )
        vm.onEvent(
            LiteAppSettingsEvent.SaveUserAgentPreset(
                editingId = activePreset.id,
                title = "Race UA v2",
                userAgent = "Mozilla/5.0 (Windows NT 10.0) RaceBrowser/2.0",
            ),
        )
        runCurrent()
        assertEquals("Race App", liteAppRepository.getByKey(key1)!!.name)
        assertEquals(PermissionState.UNKNOWN, liteAppRepository.getByKey(key1)!!.permissions.location)
        assertTrue(liteAppRepository.getEndpoints(key1, EndpointRole.BOOKMARK).isEmpty())
        assertTrue(effects.none { it is LiteAppSettingsEffect.NotifyBrowserChanged })

        outOfOrderIo.drainLifoUntilIdle { advanceUntilIdle() }
        val persisted = liteAppRepository.getByKey(key1)!!
        assertEquals("Renamed Race", persisted.name)
        assertEquals(PermissionState.GRANTED, persisted.permissions.location)
        assertEquals("#112233", persisted.themeColorHex)
        assertEquals("Mozilla/5.0 (Windows NT 10.0) RaceBrowser/2.0", persisted.settings.userAgent)
        assertEquals(1, liteAppRepository.getEndpoints(key1, EndpointRole.BOOKMARK).size)
        assertEquals(5, effects.filterIsInstance<LiteAppSettingsEffect.NotifyBrowserChanged>().size)

        // Toggle + Delete endpoint + Delete active UA also wait for DB commit
        val savedBm = vm.state.value.endpointsByRole[EndpointRole.BOOKMARK]!!.single()
        val updatedPreset = vm.state.value.userAgentPresets.single { it.id == activePreset.id }
        effects.clear()
        outOfOrderIo.reverseQueuedBlocks = true
        vm.onEvent(LiteAppSettingsEvent.ToggleEndpointEnabled(savedBm.id, enabled = false))
        vm.onEvent(LiteAppSettingsEvent.ConfirmDeleteEndpoint(savedBm))
        vm.onEvent(LiteAppSettingsEvent.DeleteUserAgentPreset(updatedPreset))
        runCurrent()
        assertTrue(effects.none { it is LiteAppSettingsEffect.NotifyBrowserChanged })
        assertTrue(liteAppRepository.getEndpoints(key1, EndpointRole.BOOKMARK).single().enabled)

        outOfOrderIo.drainLifoUntilIdle { advanceUntilIdle() }
        assertTrue(liteAppRepository.getEndpoints(key1, EndpointRole.BOOKMARK).isEmpty())
        assertEquals(CoreWebViewSettings.USER_AGENT_MOBILE, liteAppRepository.getByKey(key1)!!.settings.userAgent)
        assertEquals(3, effects.filterIsInstance<LiteAppSettingsEffect.NotifyBrowserChanged>().size)

        // Rebinding before a queued write executes suppresses stale NotifyBrowserChanged for old generation
        effects.clear()
        outOfOrderIo.reverseQueuedBlocks = true
        vm.onEvent(LiteAppSettingsEvent.SetJavaScript(true))
        runCurrent()
        assertTrue(effects.none { it is LiteAppSettingsEffect.NotifyBrowserChanged })
        vm.bindLiteApp(key2, discoveredPageMetadata = null)
        outOfOrderIo.reverseQueuedBlocks = false
        outOfOrderIo.drainLifoUntilIdle { advanceUntilIdle() }
        assertEquals(key2, vm.state.value.liteAppKey)
        assertTrue(effects.none { it is LiteAppSettingsEffect.NotifyBrowserChanged })

        collectJob.cancel()
    }

    @Test
    fun refreshOnHostStart_preservesOpenModalAndInFlightIconPickAndSyncsExternalChanges() = runTest(testDispatcher) {
        val key = "resume-icon-app"
        liteAppRepository.upsertLiteApp(
            LiteApp(
                key = key,
                name = "Resume App",
                startUrl = "https://resume.example/",
                settings = CoreWebViewSettings(textZoom = 100),
            ),
        )

        val hookIo = HookableIoDispatcher(testDispatcher)
        val liteBoxDb = DatabaseFactory.createLiteBoxDatabase(liteBoxDriver)
        val hookedRepo = LiteAppRepository(liteBoxDb, liteBoxDriver, hookIo)
        val fetchedGate = CompletableDeferred<Result<ByteArray>>()

        val vm = createViewModel(
            liteAppRepoOverride = hookedRepo,
            ioDispatcher = hookIo,
            fetchFaviconPngFn = { fetchedGate.await() },
        )
        val effects = mutableListOf<LiteAppSettingsEffect>()
        val collectJob = collectEffects(vm, effects)

        vm.bindLiteApp(key, discoveredPageMetadata = null, activePageUrl = "https://resume.example/")
        advanceUntilIdle()

        // Scenario A: Open IconActions modal, pause hostRefreshJob on IO, concurrently pick PNG bytes
        vm.onEvent(LiteAppSettingsEvent.OpenIconActionsModal)
        assertTrue(vm.state.value.activeModal is LiteAppSettingsModal.IconActions)

        // External DB update while Activity was paused
        liteAppRepository.updateSettings(key, CoreWebViewSettings(textZoom = 175))

        var dispatchCount = 0
        hookIo.pausePredicate = {
            dispatchCount++
            // #1 = loadBoundSnapshot, #2 = getByKey, #3 = existingIconInfoOrNull (reads null), #4 = getSandboxMetadata
            dispatchCount == 4
        }
        val refreshedMetadata = DiscoveredPageMetadata(
            pageUrl = "https://resume.example/new",
            faviconUrl = "https://resume.example/favicon.png",
            themeColorHex = "#00897B",
            feedUrls = listOf("https://resume.example/rss.xml"),
        )
        vm.refreshOnHostStart(key, refreshedMetadata, activePageUrl = "https://resume.example/new")
        runCurrent()

        // Must NOT set isLoading = true or clear activeModal
        assertFalse(vm.state.value.isLoading)
        assertTrue(vm.state.value.activeModal is LiteAppSettingsModal.IconActions)
        assertEquals(refreshedMetadata, vm.state.value.discoveredPageMetadata)

        // Simulate pickIconImageLauncher result completing while refreshOnHostStart is still on IO
        hookIo.pausePredicate = null
        vm.onIconPngBytesPicked(SAMPLE_PNG_BYTES)
        assertTrue(vm.state.value.isUpdatingIcon)
        runCurrent()

        hookIo.resumePaused()
        advanceUntilIdle()

        assertNotNull(vm.state.value.iconFile)
        assertTrue(vm.state.value.iconFile!!.readBytes().contentEquals(SAMPLE_PNG_BYTES))
        assertTrue(vm.state.value.iconVersion > 0L)
        assertEquals(175, vm.state.value.settings.textZoom)
        assertFalse(vm.state.value.isUpdatingIcon)
        assertNull(vm.state.value.activeModal)
        assertTrue(LiteAppSettingsEffect.NotifyBrowserChanged(false) in effects)
        assertTrue(LiteAppSettingsEffect.ShowToast(SettingsToastKey.ICON_UPDATED) in effects)

        // Scenario B: In-flight iconFetchJob + open EditIdentity modal preserved across refreshOnHostStart
        effects.clear()
        vm.onEvent(LiteAppSettingsEvent.OpenEditIdentityModal)
        vm.onEvent(LiteAppSettingsEvent.UpdateEditIdentityFields("Draft Name", "https://draft.example/"))
        vm.refreshOnHostStart(key, refreshedMetadata, activePageUrl = "https://resume.example/new")
        advanceUntilIdle()
        val preservedEditModal = vm.state.value.activeModal as? LiteAppSettingsModal.EditIdentity
        assertNotNull(preservedEditModal)
        assertEquals("Draft Name", preservedEditModal!!.name)
        assertEquals("https://draft.example/", preservedEditModal.startUrl)

        vm.onEvent(LiteAppSettingsEvent.DismissModal)
        vm.onEvent(LiteAppSettingsEvent.FetchDiscoveredFavicon)
        runCurrent()
        assertTrue(vm.state.value.isUpdatingIcon)

        vm.refreshOnHostStart(key, refreshedMetadata, activePageUrl = "https://resume.example/new")
        advanceUntilIdle()
        assertTrue(vm.state.value.isUpdatingIcon)

        fetchedGate.complete(Result.success(SAMPLE_PNG_BYTES_ALT))
        advanceUntilIdle()
        assertTrue(vm.state.value.iconFile!!.readBytes().contentEquals(SAMPLE_PNG_BYTES_ALT))
        assertTrue(LiteAppSettingsEffect.ShowToast(SettingsToastKey.ICON_UPDATED) in effects)

        collectJob.cancel()
    }

    @Test
    fun selectReaderFont_rapidToggleToSystemDefaultAndRebind_cancelsStaleResolution() = runTest(testDispatcher) {
        val key1 = "font-race-1"
        val key2 = "font-race-2"
        liteAppRepository.upsertLiteApp(
            LiteApp(key = key1, name = "Font Race 1", startUrl = "https://font1.example/"),
        )
        liteAppRepository.upsertLiteApp(
            LiteApp(key = key2, name = "Font Race 2", startUrl = "https://font2.example/"),
        )
        val serifFont = File(filesDir, "fonts/serif.ttf").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(0, 1, 0, 0))
        }

        val hookIo = HookableIoDispatcher(testDispatcher)
        val prefsDb = DatabaseFactory.createPrefsDatabase(prefsDriver)
        val hookedPrefs = PrefsRepository(prefsDb, ioDispatcher = hookIo)
        val vm = LiteAppSettingsViewModel(
            liteAppRepository = liteAppRepository,
            userAgentPresetRepository = userAgentPresetRepository,
            blockListRepository = blockListRepository,
            prefsRepository = hookedPrefs,
            httpFetcher = fakeHttpFetcher,
            endpointTester = createEndpointTester(hookIo),
            filesDir = filesDir,
            isIncognitoProcess = false,
            resolveUserAgentFn = { major, value, desktop -> resolveUserAgentWithMode(major, value, desktop) },
            parseHostsTextFn = { raw -> blockerEngine.parseHostsText(raw) },
            ioDispatcher = hookIo,
            defaultDispatcher = testDispatcher,
            clock = { fakeClockMs },
        )
        vm.bindLiteApp(key1, discoveredPageMetadata = null)
        advanceUntilIdle()

        // Pause FontDiskStore.resolveValidFontFileOrNull on ioDispatcher, then toggle back to System Default (null)
        hookIo.pausePredicate = { true }
        vm.onEvent(LiteAppSettingsEvent.SelectReaderFont(serifFont.canonicalPath))
        runCurrent()

        hookIo.pausePredicate = null
        vm.onEvent(LiteAppSettingsEvent.SelectReaderFont(null))
        hookIo.resumePaused()
        advanceUntilIdle()

        assertNull(vm.state.value.selectedReaderFontPath)
        assertNull(prefsRepository.getReaderFontFile())

        // Pause font resolution again, then rebind to key2 before it finishes -> stale job cancelled cleanly
        hookIo.pausePredicate = { true }
        vm.onEvent(LiteAppSettingsEvent.SelectReaderFont(serifFont.canonicalPath))
        runCurrent()

        hookIo.pausePredicate = null
        vm.bindLiteApp(key2, discoveredPageMetadata = null)
        hookIo.resumePaused()
        advanceUntilIdle()

        assertEquals(key2, vm.state.value.liteAppKey)
        assertNull(vm.state.value.selectedReaderFontPath)
        assertNull(prefsRepository.getReaderFontFile())
    }

    @Test
    fun addDiscoveredFeed_andSaveEndpoint_doubleTapWhileWritePending_insertsOnceAndEmitsSingleToast() =
        runTest(testDispatcher) {
            val key = "double-tap-endpoint"
            liteAppRepository.upsertLiteApp(
                LiteApp(key = key, name = "Feed App", startUrl = "https://feeds.example/"),
            )

            val outOfOrderIo = OutOfOrderIoDispatcher(testDispatcher)
            val liteBoxDb = DatabaseFactory.createLiteBoxDatabase(liteBoxDriver)
            val outOfOrderLiteRepo = LiteAppRepository(liteBoxDb, liteBoxDriver, outOfOrderIo)
            val vm = createViewModel(
                liteAppRepoOverride = outOfOrderLiteRepo,
                ioDispatcher = outOfOrderIo,
            )
            val effects = mutableListOf<LiteAppSettingsEffect>()
            val collectJob = collectEffects(vm, effects)

            vm.bindLiteApp(key, discoveredPageMetadata = null)
            advanceUntilIdle()

            // Double-tap AddDiscoveredFeed and double-tap SaveEndpoint(BOOKMARK) before IO drains
            effects.clear()
            outOfOrderIo.reverseQueuedBlocks = true
            vm.onEvent(LiteAppSettingsEvent.AddDiscoveredFeed("https://feeds.example/rss.xml"))
            vm.onEvent(LiteAppSettingsEvent.AddDiscoveredFeed("https://feeds.example/rss.xml"))
            vm.onEvent(
                LiteAppSettingsEvent.SaveEndpoint(
                    role = EndpointRole.BOOKMARK,
                    editingId = null,
                    name = "Docs",
                    url = "https://feeds.example/docs",
                    selector = null,
                ),
            )
            vm.onEvent(
                LiteAppSettingsEvent.SaveEndpoint(
                    role = EndpointRole.BOOKMARK,
                    editingId = null,
                    name = "Docs",
                    url = "https://feeds.example/docs",
                    selector = null,
                ),
            )
            runCurrent()
            assertTrue(effects.none { it is LiteAppSettingsEffect.ShowToast })
            assertTrue(effects.none { it is LiteAppSettingsEffect.NotifyBrowserChanged })

            outOfOrderIo.drainLifoUntilIdle { advanceUntilIdle() }

            assertNull(vm.state.value.activeModal)
            assertEquals(1, liteAppRepository.getEndpoints(key, EndpointRole.FEED).size)
            assertEquals(1, liteAppRepository.getEndpoints(key, EndpointRole.BOOKMARK).size)
            assertEquals(1, vm.state.value.endpointsByRole[EndpointRole.FEED]?.size)
            assertEquals(1, vm.state.value.endpointsByRole[EndpointRole.BOOKMARK]?.size)
            val savedToasts = effects.filterIsInstance<LiteAppSettingsEffect.ShowToast>()
                .filter { it.key == SettingsToastKey.ENDPOINT_SAVED }
            assertEquals(2, savedToasts.size)
            assertEquals(1, effects.filterIsInstance<LiteAppSettingsEffect.NotifyBrowserChanged>().size)

            // Tapping the already-added discovered feed again silently no-ops (no modal, no duplicate toast)
            effects.clear()
            vm.onEvent(LiteAppSettingsEvent.AddDiscoveredFeed("https://feeds.example/rss.xml"))
            advanceUntilIdle()
            assertNull(vm.state.value.activeModal)
            assertEquals(1, liteAppRepository.getEndpoints(key, EndpointRole.FEED).size)
            assertTrue(effects.isEmpty())

            collectJob.cancel()
        }

    @Test
    fun saveEndpoint_cancelledInFlightWrite_clearsDeduplicationTokenOnRecovery() = runTest(testDispatcher) {
        val key = "cancel-endpoint-app"
        liteAppRepository.upsertLiteApp(
            LiteApp(key = key, name = "Cancel App", startUrl = "https://cancel.example/"),
        )
        blockListRepository.syncBundledConfig(
            listOf(
                BlockListConfigItem(
                    name = "Bundled Base",
                    url = "https://bundled.example/base.txt",
                    enabled = true,
                ),
            ),
        )
        val bundledList = blockListRepository.getAllBlockLists().single()

        var reloadAttempt = 0
        val vm = createViewModel(
            reloadContentBlockerEngineFn = {
                reloadAttempt++
                if (reloadAttempt == 1) {
                    throw CancellationException("Simulated cancellation")
                }
                Result.success(Unit)
            },
        )
        val effects = mutableListOf<LiteAppSettingsEffect>()
        val collectJob = collectEffects(vm, effects)

        vm.bindLiteApp(key, discoveredPageMetadata = null)
        advanceUntilIdle()

        // Queue a persistence write that will cancel drainPersistenceQueue() before the queued SaveEndpoint runs.
        effects.clear()
        vm.onEvent(LiteAppSettingsEvent.ToggleBlockListEnabled(bundledList.id, enabled = false))
        vm.onEvent(
            LiteAppSettingsEvent.SaveEndpoint(
                role = EndpointRole.BOOKMARK,
                editingId = null,
                name = "Docs",
                url = "https://cancel.example/docs",
                selector = null,
            ),
        )
        advanceUntilIdle()

        assertTrue(liteAppRepository.getEndpoints(key, EndpointRole.BOOKMARK).isEmpty())

        // Subsequent save for the same (key, role, url) must not remain wedged by a stale dedup token.
        vm.onEvent(
            LiteAppSettingsEvent.SaveEndpoint(
                role = EndpointRole.BOOKMARK,
                editingId = null,
                name = "Docs",
                url = "https://cancel.example/docs",
                selector = null,
            ),
        )
        advanceUntilIdle()

        val saved = liteAppRepository.getEndpoints(key, EndpointRole.BOOKMARK)
        assertEquals(1, saved.size)
        assertEquals("https://cancel.example/docs", saved.single().url)
        assertEquals(1, vm.state.value.endpointsByRole[EndpointRole.BOOKMARK]?.size)
        assertTrue(effects.any { it is LiteAppSettingsEffect.ShowToast && it.key == SettingsToastKey.ENDPOINT_SAVED })

        collectJob.cancel()
    }

    @Test
    fun userAgentPresetEditAndDelete_propagatesAcrossSiblingLiteAppsDefaultAndDomainRules() =
        runTest(testDispatcher) {
            val primaryKey = "ua-prop-primary"
            val siblingKey = "ua-prop-sibling"
            val unrelatedKey = "ua-prop-unrelated"
            val initialCustomUa = "Mozilla/5.0 (X11; Linux x86_64) CustomProp/1.0"
            val updatedCustomUa = "Mozilla/5.0 (Windows NT 10.0; Win64) CustomProp/2.0"
            val unrelatedUa = "Mozilla/5.0 (Macintosh; Intel Mac OS X) OtherBrowser/1.0"

            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = primaryKey,
                    name = "Primary App",
                    startUrl = "https://primary.example/",
                    settings = CoreWebViewSettings(userAgent = initialCustomUa, desktopMode = false),
                ),
            )
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = siblingKey,
                    name = "Sibling App",
                    startUrl = "https://sibling.example/",
                    settings = CoreWebViewSettings(userAgent = initialCustomUa, desktopMode = true),
                ),
            )
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = unrelatedKey,
                    name = "Unrelated App",
                    startUrl = "https://unrelated.example/",
                    settings = CoreWebViewSettings(userAgent = unrelatedUa, desktopMode = true),
                ),
            )
            liteAppRepository.updateSettings(
                DEFAULT_LITE_APP_KEY,
                CoreWebViewSettings(userAgent = initialCustomUa, desktopMode = true),
            )

            domainUserAgentRuleRepository.upsertRule(
                DomainUserAgentRule(hostPattern = "app.example", userAgent = initialCustomUa, enabled = true),
            )
            domainUserAgentRuleRepository.upsertRule(
                DomainUserAgentRule(hostPattern = "other.example", userAgent = unrelatedUa, enabled = true),
            )
            userAgentPresetRepository.addUserPreset("Prop Preset", initialCustomUa)

            val vm = LiteAppSettingsViewModel(
                liteAppRepository = liteAppRepository,
                userAgentPresetRepository = userAgentPresetRepository,
                blockListRepository = blockListRepository,
                prefsRepository = prefsRepository,
                httpFetcher = fakeHttpFetcher,
                endpointTester = createEndpointTester(testDispatcher),
                filesDir = filesDir,
                isIncognitoProcess = false,
                resolveUserAgentFn = { major, value, desktop -> resolveUserAgentWithMode(major, value, desktop) },
                parseHostsTextFn = { raw -> blockerEngine.parseHostsText(raw) },
                ioDispatcher = testDispatcher,
                defaultDispatcher = testDispatcher,
                clock = { fakeClockMs },
                domainUserAgentRuleRepository = domainUserAgentRuleRepository,
            )
            val effects = mutableListOf<LiteAppSettingsEffect>()
            val collectJob = collectEffects(vm, effects)

            vm.bindLiteApp(primaryKey, discoveredPageMetadata = null)
            advanceUntilIdle()

            val targetPreset = vm.state.value.userAgentPresets.single { it.source == UserAgentSource.USER }
            effects.clear()

            vm.onEvent(
                LiteAppSettingsEvent.SaveUserAgentPreset(
                    editingId = targetPreset.id,
                    title = "Prop Preset v2",
                    userAgent = updatedCustomUa,
                ),
            )
            advanceUntilIdle()

            assertEquals(updatedCustomUa, vm.state.value.settings.userAgent)
            assertFalse(vm.state.value.settings.desktopMode)
            assertEquals(updatedCustomUa, liteAppRepository.getByKey(primaryKey)!!.settings.userAgent)
            assertFalse(liteAppRepository.getByKey(primaryKey)!!.settings.desktopMode)

            val siblingAfterEdit = liteAppRepository.getByKey(siblingKey)!!.settings
            assertEquals(updatedCustomUa, siblingAfterEdit.userAgent)
            assertTrue(siblingAfterEdit.desktopMode)

            val defaultAfterEdit = liteAppRepository.getSettings(DEFAULT_LITE_APP_KEY)
            assertEquals(updatedCustomUa, defaultAfterEdit.userAgent)
            assertTrue(defaultAfterEdit.desktopMode)

            val unrelatedAfterEdit = liteAppRepository.getByKey(unrelatedKey)!!.settings
            assertEquals(unrelatedUa, unrelatedAfterEdit.userAgent)
            assertTrue(unrelatedAfterEdit.desktopMode)

            val rulesAfterEdit = domainUserAgentRuleRepository.getAllRules().associateBy { it.hostPattern }
            assertEquals(updatedCustomUa, rulesAfterEdit.getValue("app.example").userAgent)
            assertEquals(unrelatedUa, rulesAfterEdit.getValue("other.example").userAgent)
            assertTrue(LiteAppSettingsEffect.NotifyBrowserChanged(reloadWebView = true) in effects)

            // Deleting the active USER preset resets primary, sibling, and DEFAULT back to Mobile while keeping rules intact.
            effects.clear()
            val updatedPreset = vm.state.value.userAgentPresets.single { it.id == targetPreset.id }
            vm.onEvent(LiteAppSettingsEvent.DeleteUserAgentPreset(updatedPreset))
            advanceUntilIdle()

            assertTrue(vm.state.value.userAgentPresets.none { it.source == UserAgentSource.USER })
            assertEquals(CoreWebViewSettings.USER_AGENT_MOBILE, vm.state.value.settings.userAgent)
            assertFalse(vm.state.value.settings.desktopMode)
            assertEquals(CoreWebViewSettings.USER_AGENT_MOBILE, liteAppRepository.getByKey(primaryKey)!!.settings.userAgent)

            val siblingAfterDelete = liteAppRepository.getByKey(siblingKey)!!.settings
            assertEquals(CoreWebViewSettings.USER_AGENT_MOBILE, siblingAfterDelete.userAgent)
            assertFalse(siblingAfterDelete.desktopMode)

            val defaultAfterDelete = liteAppRepository.getSettings(DEFAULT_LITE_APP_KEY)
            assertEquals(CoreWebViewSettings.USER_AGENT_MOBILE, defaultAfterDelete.userAgent)
            assertFalse(defaultAfterDelete.desktopMode)

            val unrelatedAfterDelete = liteAppRepository.getByKey(unrelatedKey)!!.settings
            assertEquals(unrelatedUa, unrelatedAfterDelete.userAgent)
            assertTrue(unrelatedAfterDelete.desktopMode)

            val rulesAfterDelete = domainUserAgentRuleRepository.getAllRules().associateBy { it.hostPattern }
            assertEquals(updatedCustomUa, rulesAfterDelete.getValue("app.example").userAgent)
            assertEquals(unrelatedUa, rulesAfterDelete.getValue("other.example").userAgent)
            assertTrue(LiteAppSettingsEffect.NotifyBrowserChanged(reloadWebView = true) in effects)

            collectJob.cancel()
        }

    @Test
    fun userAgentCategoryAndSearchEvents_andTestEndpointResolver_updateStateAndForwardResolvedUa() =
        runTest(testDispatcher) {
            val key = "ua-filter-and-tester"
            val baseUa = "Mozilla/5.0 (X11; Linux x86_64) BaseApp/1.0"
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = key,
                    name = "Filter Tester App",
                    startUrl = "https://filter.example/",
                    settings = CoreWebViewSettings(userAgent = baseUa, desktopMode = true),
                ),
            )

            val rssXml = """
                <?xml version="1.0" encoding="UTF-8"?>
                <rss version="2.0"><channel><title>Feed</title>
                  <item><title>RSS Item</title><link>https://filter.example/1</link></item>
                </channel></rss>
            """.trimIndent().toByteArray(Charsets.UTF_8)
            val monitorHtml = """
                <html><body><article><a href="/m/1">Monitor Item</a></article></body></html>
            """.trimIndent().toByteArray(Charsets.UTF_8)
            val capturedUserAgents = mutableListOf<Pair<String, String?>>()
            fakeHttpFetcher = TestHttpFetcher { url, _, userAgent, _ ->
                capturedUserAgents += url to userAgent
                when (url) {
                    "https://filter.example/rss.xml" -> Result.success(
                        HttpFetchResult(200, url, rssXml, "application/rss+xml"),
                    )
                    "https://filter.example/news" -> Result.success(
                        HttpFetchResult(200, url, monitorHtml, "text/html; charset=utf-8"),
                    )
                    else -> Result.failure(IOException("Unexpected $url"))
                }
            }
            val resolverCalls = mutableListOf<Pair<String, CoreWebViewSettings>>()
            val vm = LiteAppSettingsViewModel(
                liteAppRepository = liteAppRepository,
                userAgentPresetRepository = userAgentPresetRepository,
                blockListRepository = blockListRepository,
                prefsRepository = prefsRepository,
                httpFetcher = fakeHttpFetcher,
                endpointTester = createEndpointTester(testDispatcher),
                filesDir = filesDir,
                isIncognitoProcess = false,
                resolveUserAgentFn = { major, value, desktop -> resolveUserAgentWithMode(major, value, desktop) },
                parseHostsTextFn = { raw -> blockerEngine.parseHostsText(raw) },
                ioDispatcher = testDispatcher,
                defaultDispatcher = testDispatcher,
                clock = { fakeClockMs },
                domainUserAgentRuleRepository = domainUserAgentRuleRepository,
                resolveEndpointUserAgentFn = { url, settings ->
                    resolverCalls += url to settings
                    "ResolvedEndpointUA/9.0"
                },
            )

            vm.bindLiteApp(key, discoveredPageMetadata = null)
            advanceUntilIdle()

            assertEquals(UserAgentCategoryFilter.ALL, vm.state.value.userAgentCategory)
            assertEquals("", vm.state.value.userAgentSearchQuery)

            vm.onEvent(LiteAppSettingsEvent.SelectUserAgentCategory(UserAgentCategoryFilter.DESKTOP))
            vm.onEvent(LiteAppSettingsEvent.UpdateUserAgentSearchQuery("Firefox"))
            assertEquals(UserAgentCategoryFilter.DESKTOP, vm.state.value.userAgentCategory)
            assertEquals("Firefox", vm.state.value.userAgentSearchQuery)

            vm.onEvent(LiteAppSettingsEvent.SelectUserAgentCategory(UserAgentCategoryFilter.CUSTOM))
            assertEquals(UserAgentCategoryFilter.CUSTOM, vm.state.value.userAgentCategory)

            vm.onEvent(LiteAppSettingsEvent.SelectUserAgentCategory(UserAgentCategoryFilter.ALL))
            vm.onEvent(LiteAppSettingsEvent.UpdateUserAgentSearchQuery(""))
            assertEquals(UserAgentCategoryFilter.ALL, vm.state.value.userAgentCategory)
            assertEquals("", vm.state.value.userAgentSearchQuery)

            vm.onEvent(LiteAppSettingsEvent.TestEndpoint(EndpointRole.FEED, "https://filter.example/rss.xml"))
            advanceUntilIdle()
            assertEquals(1, vm.state.value.endpointTestState.matchedCount)

            vm.onEvent(
                LiteAppSettingsEvent.TestEndpoint(
                    role = EndpointRole.MONITOR,
                    url = "https://filter.example/news",
                    selector = "article a",
                ),
            )
            advanceUntilIdle()
            assertEquals(1, vm.state.value.endpointTestState.matchedCount)

            assertEquals(2, resolverCalls.size)
            assertEquals("https://filter.example/rss.xml", resolverCalls[0].first)
            assertEquals(baseUa, resolverCalls[0].second.userAgent)
            assertTrue(resolverCalls[0].second.desktopMode)
            assertEquals("https://filter.example/news", resolverCalls[1].first)

            assertEquals(
                listOf(
                    "https://filter.example/rss.xml" to "ResolvedEndpointUA/9.0",
                    "https://filter.example/news" to "ResolvedEndpointUA/9.0",
                ),
                capturedUserAgents,
            )
        }

    @Test
    fun loadBoundSnapshot_populatesDisabledSandboxesOnlyForColoredSandboxes() =
        runTest(testDispatcher) {
            val key = "disabled-sandbox-settings-app"
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = key,
                    name = "Portal",
                    startUrl = "https://portal.example/",
                    sandbox = Sandbox.DEFAULT.suffix,
                ),
            )
            liteAppRepository.upsertSandboxMetadata(
                SandboxMetadata(sandbox = Sandbox.BLUE, label = "Work", enabled = false),
            )
            liteAppRepository.upsertSandboxMetadata(
                SandboxMetadata(sandbox = Sandbox.GREEN, label = "Personal", enabled = true),
            )
            liteAppRepository.upsertSandboxMetadata(
                SandboxMetadata(sandbox = Sandbox.DEFAULT, label = "Default", enabled = false),
            )
            liteAppRepository.upsertSandboxMetadata(
                SandboxMetadata(sandbox = Sandbox.INCOGNITO, label = "Incognito", enabled = false),
            )

            val vm = createViewModel()
            vm.bindLiteApp(key, discoveredPageMetadata = null, activePageUrl = "https://portal.example/")
            advanceUntilIdle()

            val state = vm.state.value
            assertEquals(setOf(Sandbox.BLUE), state.disabledSandboxes)
            assertEquals("Work", state.sandboxLabels[Sandbox.BLUE])
            assertEquals("Personal", state.sandboxLabels[Sandbox.GREEN])
        }

    @Test
    fun domainUserAgentRuleRepository_andCustomSandboxIdSelection_updateRulesAndRelaunchInCustomProfile() =
        runTest(testDispatcher) {
            val key = "custom-profile-settings-app"
            val initialUa = "CustomUA/1.0"
            val updatedUa = "CustomUA/2.0"
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = key,
                    name = "Portal",
                    startUrl = "https://portal.example/",
                    sandbox = Sandbox.DEFAULT.suffix,
                    settings = CoreWebViewSettings(userAgent = initialUa),
                ),
            )
            userAgentPresetRepository.addUserPreset("Portal UA", initialUa)
            domainUserAgentRuleRepository.upsertRule(
                DomainUserAgentRule(
                    hostPattern = "portal.example",
                    userAgent = initialUa,
                    enabled = true,
                ),
            )
            val customProfile = sandboxPolicyRepository.createCustomProfile("Work Profile", "#00897B")
            val customSandboxId = SandboxId.CustomProfile(customProfile.profileId)

            val vm = createViewModel(
                domainUserAgentRuleRepository = domainUserAgentRuleRepository,
                sandboxPolicyRepository = sandboxPolicyRepository,
            )
            val effects = mutableListOf<LiteAppSettingsEffect>()
            val collectJob = collectEffects(vm, effects)

            vm.bindLiteApp(key, discoveredPageMetadata = null, activePageUrl = "https://portal.example/")
            advanceUntilIdle()

            assertEquals(listOf(customProfile), vm.state.value.customProfiles)
            assertEquals(SandboxId.BuiltIn(Sandbox.DEFAULT), vm.state.value.sandboxId)

            val preset = vm.state.value.userAgentPresets.single { it.source == UserAgentSource.USER }
            vm.onEvent(
                LiteAppSettingsEvent.SaveUserAgentPreset(
                    editingId = preset.id,
                    title = "Portal UA v2",
                    userAgent = updatedUa,
                ),
            )
            advanceUntilIdle()
            assertEquals(updatedUa, domainUserAgentRuleRepository.getAllRules().single().userAgent)

            effects.clear()
            vm.onEvent(LiteAppSettingsEvent.SelectSandboxId(customSandboxId))
            advanceUntilIdle()

            assertEquals(customSandboxId, vm.state.value.sandboxId)
            assertEquals(customProfile, vm.state.value.customSandboxProfile)
            assertEquals(customProfile.profileId, liteAppRepository.getByKey(key)!!.sandbox)
            val relaunch = effects.filterIsInstance<LiteAppSettingsEffect.RelaunchInSandbox>().single()
            assertEquals(customProfile.profileId, relaunch.request.sandboxIdOverride)

            collectJob.cancel()
        }

    @Test
    fun userAgentPresetEdit_invokesEnsureMigratedBeforePropagatingToV2DomainRules() =
        runTest(testDispatcher) {
            val key = "migrated-app"
            val oldUa = "OldMigratedPreset/1.0"
            val newUa = "NewMigratedPreset/2.0"
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = key,
                    name = "Migrated App",
                    startUrl = "https://migrated.example/",
                    sandbox = Sandbox.DEFAULT.suffix,
                ),
            )
            userAgentPresetRepository.addUserPreset("Custom Migrated", oldUa)
            val preset = userAgentPresetRepository.getAllPresets().first { it.userAgent == oldUa }
            var migrated = false
            var migrationCalls = 0
            val vm = createViewModel(
                domainUserAgentRuleRepository = domainUserAgentRuleRepository,
                sandboxPolicyRepository = sandboxPolicyRepository,
                ensureMigratedFn = {
                    migrationCalls++
                    if (!migrated) {
                        migrated = true
                        domainUserAgentRuleRepository.upsertRule(
                            DomainUserAgentRule(hostPattern = "migrated.example", userAgent = oldUa, enabled = true),
                        )
                    }
                },
            )
            vm.bindLiteApp(key, discoveredPageMetadata = null)
            advanceUntilIdle()

            val callsBeforeEdit = migrationCalls
            vm.onEvent(LiteAppSettingsEvent.SaveUserAgentPreset(preset.id, "Custom Migrated", newUa))
            advanceUntilIdle()

            assertTrue(migrationCalls > callsBeforeEdit)
            assertEquals(newUa, domainUserAgentRuleRepository.getAllRules().single().userAgent)
        }

    @Test
    fun concurrentPresetCollisionOnSaveAndDelete_rollsBackOptimisticStateAndSuppressesNotifyBrowserChanged() =
        runTest(testDispatcher) {
            val primaryKey = "collision-primary"
            val siblingKey = "collision-sibling"
            val oldUa = "OldCustom/1.0"
            val collidingUa = "CollidingCustom/2.0"

            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = primaryKey,
                    name = "Primary",
                    startUrl = "https://primary.example/",
                    settings = CoreWebViewSettings(userAgent = oldUa, desktopMode = true),
                ),
            )
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = siblingKey,
                    name = "Sibling",
                    startUrl = "https://sibling.example/",
                    settings = CoreWebViewSettings(userAgent = oldUa, desktopMode = false),
                ),
            )
            domainUserAgentRuleRepository.upsertRule(
                DomainUserAgentRule(hostPattern = "app.example", userAgent = oldUa, enabled = true),
            )
            userAgentPresetRepository.addUserPreset("Primary Preset", oldUa)

            val vm = createViewModel(
                domainUserAgentRuleRepository = domainUserAgentRuleRepository,
                sandboxPolicyRepository = sandboxPolicyRepository,
            )
            val effects = mutableListOf<LiteAppSettingsEffect>()
            val collectJob = collectEffects(vm, effects)

            vm.bindLiteApp(primaryKey, discoveredPageMetadata = null)
            advanceUntilIdle()

            val targetPreset = vm.state.value.userAgentPresets.single { it.source == UserAgentSource.USER }

            // 1. Concurrent collision on SaveUserAgentPreset -> rolls back optimistic state & suppresses NotifyBrowserChanged
            liteBoxDb.userAgentPresetQueries.insertUserPreset(userAgent = collidingUa, title = "Other")
            effects.clear()
            vm.onEvent(
                LiteAppSettingsEvent.SaveUserAgentPreset(
                    editingId = targetPreset.id,
                    title = "Primary Renamed",
                    userAgent = collidingUa,
                ),
            )
            advanceUntilIdle()

            assertEquals(oldUa, vm.state.value.settings.userAgent)
            assertTrue(vm.state.value.settings.desktopMode)
            assertEquals(oldUa, liteAppRepository.getByKey(primaryKey)!!.settings.userAgent)
            assertEquals(oldUa, liteAppRepository.getByKey(siblingKey)!!.settings.userAgent)
            assertEquals(oldUa, domainUserAgentRuleRepository.getAllRules().single().userAgent)
            assertTrue(effects.none { it is LiteAppSettingsEffect.NotifyBrowserChanged })
            assertTrue(effects.none { it == LiteAppSettingsEffect.ShowToast(SettingsToastKey.USER_AGENT_PRESET_SAVED) })

            // Subsequent setting update proves internal currentLiteApp was also rolled back to oldUa
            vm.onEvent(LiteAppSettingsEvent.SetJavaScript(false))
            advanceUntilIdle()
            assertEquals(oldUa, liteAppRepository.getByKey(primaryKey)!!.settings.userAgent)
            assertFalse(liteAppRepository.getByKey(primaryKey)!!.settings.javascript)

            // 2. Concurrent external delete before queued DeleteUserAgentPreset -> rolls back optimistic mobile reset & suppresses NotifyBrowserChanged
            liteBoxDb.userAgentPresetQueries.deletePresetById(targetPreset.id)
            effects.clear()
            vm.onEvent(LiteAppSettingsEvent.DeleteUserAgentPreset(targetPreset))
            advanceUntilIdle()

            assertEquals(oldUa, vm.state.value.settings.userAgent)
            assertTrue(vm.state.value.settings.desktopMode)
            assertEquals(oldUa, liteAppRepository.getByKey(primaryKey)!!.settings.userAgent)
            assertEquals(oldUa, liteAppRepository.getByKey(siblingKey)!!.settings.userAgent)
            assertTrue(effects.none { it is LiteAppSettingsEffect.NotifyBrowserChanged })
            assertTrue(effects.none { it == LiteAppSettingsEffect.ShowToast(SettingsToastKey.USER_AGENT_PRESET_DELETED) })

            collectJob.cancel()
        }

    @Test
    fun presetSaveAndDelete_controlCharSanitizationAndRepositoryException_stayConsistentAndRollBack() =
        runTest(testDispatcher) {
            val key = "ua-sanitize-and-error"
            val initialUa = "InitialAgent/1.0"
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = key,
                    name = "Sanitize App",
                    startUrl = "https://sanitize.example/",
                    settings = CoreWebViewSettings(userAgent = initialUa, desktopMode = true),
                ),
            )
            userAgentPresetRepository.addUserPreset("Initial Preset", initialUa)

            val vm = createViewModel(
                domainUserAgentRuleRepository = domainUserAgentRuleRepository,
                sandboxPolicyRepository = sandboxPolicyRepository,
            )
            val effects = mutableListOf<LiteAppSettingsEffect>()
            val collectJob = collectEffects(vm, effects)

            vm.bindLiteApp(key, discoveredPageMetadata = null)
            advanceUntilIdle()

            val preset = vm.state.value.userAgentPresets.single { it.source == UserAgentSource.USER }

            // 1. Control-char-only UA is rejected cleanly by validator without crashing persistence queue
            vm.onEvent(LiteAppSettingsEvent.SaveUserAgentPreset(preset.id, "Bad", "\u0007"))
            advanceUntilIdle()
            assertEquals(
                SettingsValidationError.USER_AGENT_BLANK,
                (vm.state.value.activeModal as? LiteAppSettingsModal.EditUserAgentPreset)?.validationError,
            )
            vm.onEvent(LiteAppSettingsEvent.DismissModal)

            // 2. Non-CRLF control chars ("Agent\t1.0") normalize identically in UI state and SQLite ("Agent 1.0")
            vm.onEvent(LiteAppSettingsEvent.SaveUserAgentPreset(preset.id, "Tab\tPreset", "Agent\t1.0"))
            advanceUntilIdle()
            assertEquals("Agent 1.0", vm.state.value.settings.userAgent)
            assertEquals("Agent 1.0", liteAppRepository.getByKey(key)!!.settings.userAgent)
            assertEquals("Agent 1.0", userAgentPresetRepository.getAllPresets().single { it.id == preset.id }.userAgent)

            // 3. DB exception during preset update rolls back optimistic state and keeps persistence queue alive
            liteBoxDriver.execute(
                null,
                "CREATE TRIGGER fail_preset_update BEFORE UPDATE ON UserAgentPreset BEGIN SELECT RAISE(ABORT, 'boom-update'); END;",
                0,
            )
            effects.clear()
            vm.onEvent(LiteAppSettingsEvent.SaveUserAgentPreset(preset.id, "Fail Update", "ShouldRollback/2.0"))
            advanceUntilIdle()

            assertEquals("Agent 1.0", vm.state.value.settings.userAgent)
            assertTrue(vm.state.value.settings.desktopMode)
            assertEquals("Agent 1.0", liteAppRepository.getByKey(key)!!.settings.userAgent)
            assertTrue(effects.none { it is LiteAppSettingsEffect.NotifyBrowserChanged })
            assertTrue(LiteAppSettingsEffect.ShowToast(SettingsToastKey.INVALID_INPUT) in effects)

            // 4. DB exception during preset delete rolls back optimistic mobile reset and keeps persistence queue alive
            liteBoxDriver.execute(
                null,
                "CREATE TRIGGER fail_preset_delete BEFORE DELETE ON UserAgentPreset BEGIN SELECT RAISE(ABORT, 'boom-delete'); END;",
                0,
            )
            effects.clear()
            val updatedPreset = vm.state.value.userAgentPresets.single { it.id == preset.id }
            vm.onEvent(LiteAppSettingsEvent.DeleteUserAgentPreset(updatedPreset))
            advanceUntilIdle()

            assertEquals("Agent 1.0", vm.state.value.settings.userAgent)
            assertTrue(vm.state.value.settings.desktopMode)
            assertEquals("Agent 1.0", liteAppRepository.getByKey(key)!!.settings.userAgent)
            assertTrue(effects.none { it is LiteAppSettingsEffect.NotifyBrowserChanged })
            assertTrue(LiteAppSettingsEffect.ShowToast(SettingsToastKey.INVALID_INPUT) in effects)

            // Persistence queue remains operational after caught errors
            vm.onEvent(LiteAppSettingsEvent.SetJavaScript(false))
            advanceUntilIdle()
            assertFalse(liteAppRepository.getByKey(key)!!.settings.javascript)
            assertEquals("Agent 1.0", liteAppRepository.getByKey(key)!!.settings.userAgent)

            collectJob.cancel()
        }

    @Test
    fun persistenceWriteFailure_doesNotCrashDrainQueueAndRevertsFailedWrite() = runTest(testDispatcher) {
        val key = "settings-fail-1234"
        liteAppRepository.upsertLiteApp(
            LiteApp(
                key = key,
                name = "Settings Fail App",
                startUrl = "https://settingsfail.example/",
                settings = CoreWebViewSettings(textZoom = 100, blockMalware = true),
            ),
        )

        val vm = createViewModel()
        val effects = mutableListOf<LiteAppSettingsEffect>()
        val collectJob = collectEffects(vm, effects)

        vm.bindLiteApp(key, discoveredPageMetadata = null)
        advanceUntilIdle()
        effects.clear()

        liteBoxDriver.execute(
            null,
            """
            CREATE TEMP TRIGGER fail_zoom_199
            BEFORE UPDATE ON LiteApp
            WHEN NEW.settings LIKE '%199%'
            BEGIN
                SELECT RAISE(ABORT, 'simulated failure');
            END;
            """.trimIndent(),
            0,
        )

        vm.onEvent(LiteAppSettingsEvent.SetTextZoom(199))
        vm.onEvent(LiteAppSettingsEvent.SetBlockMalware(false))
        advanceUntilIdle()

        assertFalse(liteAppRepository.getSettings(key).blockMalware)
        assertEquals(100, liteAppRepository.getSettings(key).textZoom)
        assertEquals(100, vm.state.value.settings.textZoom)
        assertFalse(vm.state.value.settings.blockMalware)
        assertTrue(LiteAppSettingsEffect.ShowToast(SettingsToastKey.OPERATION_FAILED) in effects)

        collectJob.cancel()
    }

    @Test
    fun saveIdentity_persistenceFailure_emitsOperationFailedAndRevertsIdentity() = runTest(testDispatcher) {
        val key = "identity-fail-1234"
        liteAppRepository.upsertLiteApp(
            LiteApp(
                key = key,
                name = "Original Name",
                startUrl = "https://original.example/",
                settings = CoreWebViewSettings(javascript = true),
            ),
        )

        val vm = createViewModel()
        val effects = mutableListOf<LiteAppSettingsEffect>()
        val collectJob = collectEffects(vm, effects)

        vm.bindLiteApp(key, discoveredPageMetadata = null)
        advanceUntilIdle()
        effects.clear()

        liteBoxDriver.execute(
            null,
            """
            CREATE TEMP TRIGGER fail_identity_update
            BEFORE UPDATE ON LiteApp
            BEGIN
                SELECT RAISE(ABORT, 'simulated identity failure');
            END;
            """.trimIndent(),
            0,
        )

        vm.onEvent(LiteAppSettingsEvent.SaveIdentity("Broken Name", "https://broken.example/"))
        advanceUntilIdle()

        assertTrue(LiteAppSettingsEffect.ShowToast(SettingsToastKey.OPERATION_FAILED) in effects)
        assertTrue(
            effects.none { it is LiteAppSettingsEffect.ShowToast && it.key == SettingsToastKey.IDENTITY_SAVED },
        )
        assertTrue(effects.none { it is LiteAppSettingsEffect.NotifyBrowserChanged })
        assertEquals("Original Name", vm.state.value.liteAppName)
        assertEquals("https://original.example/", vm.state.value.startUrl)
        assertEquals("Original Name", liteAppRepository.getByKey(key)!!.name)
        assertEquals("https://original.example/", liteAppRepository.getByKey(key)!!.startUrl)

        // Drop trigger and confirm subsequent mutation uses reverted persisted identity (not broken draft)
        liteBoxDriver.execute(null, "DROP TRIGGER fail_identity_update;", 0)
        vm.onEvent(LiteAppSettingsEvent.SetJavaScript(false))
        advanceUntilIdle()
        assertEquals("Original Name", liteAppRepository.getByKey(key)!!.name)
        assertFalse(liteAppRepository.getByKey(key)!!.settings.javascript)

        collectJob.cancel()
    }

    @Test
    fun confirmDeleteLiteApp_persistenceFailure_emitsOperationFailedAndRestoresState() = runTest(testDispatcher) {
        val key = "delete-fail-1234"
        val metadata = DiscoveredPageMetadata(
            pageUrl = "https://deletefail.example/",
            faviconUrl = "https://deletefail.example/favicon.ico",
            themeColorHex = "#123456",
            feedUrls = listOf("https://deletefail.example/feed.xml"),
        )
        liteAppRepository.upsertLiteApp(
            LiteApp(
                key = key,
                name = "Delete Fail App",
                startUrl = "https://deletefail.example/",
                sandbox = Sandbox.BLUE.suffix,
                themeColorHex = "#123456",
                settings = CoreWebViewSettings(javascript = true),
            ),
        )
        liteAppRepository.upsertSandboxMetadata(
            SandboxMetadata(sandbox = Sandbox.BLUE, label = "Work Blue", enabled = true),
        )
        liteAppRepository.upsertSandboxMetadata(
            SandboxMetadata(sandbox = Sandbox.RED, label = "Disabled Red", enabled = false),
        )
        liteAppRepository.insertEndpoint(
            Endpoint(
                liteAppKey = key,
                role = EndpointRole.BOOKMARK,
                url = "https://deletefail.example/docs",
                enabled = true,
                name = "Docs",
            ),
        )
        liteAppRepository.insertTag("Work")
        val workTag = liteAppRepository.getAllTags().single()
        liteAppRepository.addTagToLiteApp(key, workTag.id)
        userAgentPresetRepository.addUserPreset("Custom Delete UA", "CustomDeleteTest/1.0")
        prefsRepository.setDarkMode(DayNightMode.NIGHT)
        LiteAppIconStore.writeIconPng(filesDir, key, SAMPLE_PNG_BYTES, testDispatcher).getOrThrow().let { }

        val vm = createViewModel()
        val effects = mutableListOf<LiteAppSettingsEffect>()
        val collectJob = collectEffects(vm, effects)

        vm.bindLiteApp(
            liteAppKey = key,
            discoveredPageMetadata = metadata,
            activePageUrl = "https://deletefail.example/active",
        )
        advanceUntilIdle()

        val stateBeforeDelete = vm.state.value
        assertEquals(key, stateBeforeDelete.liteAppKey)
        assertNotNull(stateBeforeDelete.iconFile)
        assertEquals("Work Blue", stateBeforeDelete.sandboxLabels[Sandbox.BLUE])
        assertTrue(Sandbox.RED in stateBeforeDelete.disabledSandboxes)
        assertEquals(DayNightMode.NIGHT, stateBeforeDelete.globalDayNightMode)
        assertEquals(metadata, stateBeforeDelete.discoveredPageMetadata)
        assertTrue(stateBeforeDelete.userAgentPresets.any { it.userAgent == "CustomDeleteTest/1.0" })

        effects.clear()
        liteBoxDriver.execute(
            null,
            """
            CREATE TEMP TRIGGER fail_liteapp_delete
            BEFORE DELETE ON LiteApp
            BEGIN
                SELECT RAISE(ABORT, 'simulated delete failure');
            END;
            """.trimIndent(),
            0,
        )

        vm.onEvent(LiteAppSettingsEvent.RequestDeleteLiteApp)
        assertTrue(vm.state.value.activeModal is LiteAppSettingsModal.ConfirmDeleteLiteApp)
        vm.onEvent(LiteAppSettingsEvent.ConfirmDeleteLiteApp)
        advanceUntilIdle()

        assertTrue(LiteAppSettingsEffect.ShowToast(SettingsToastKey.OPERATION_FAILED) in effects)
        assertFalse(LiteAppSettingsEffect.LiteAppDeleted in effects)
        assertNotNull(liteAppRepository.getByKey(key))
        assertEquals(stateBeforeDelete.copy(activeModal = null), vm.state.value)

        // Drop trigger and confirm Settings remains mutable and deletion can be retried in place
        liteBoxDriver.execute(null, "DROP TRIGGER fail_liteapp_delete;", 0)
        effects.clear()
        vm.onEvent(LiteAppSettingsEvent.SetJavaScript(false))
        advanceUntilIdle()
        assertFalse(liteAppRepository.getSettings(key).javascript)

        vm.onEvent(LiteAppSettingsEvent.RequestDeleteLiteApp)
        vm.onEvent(LiteAppSettingsEvent.ConfirmDeleteLiteApp)
        advanceUntilIdle()
        assertNull(liteAppRepository.getByKey(key))
        assertTrue(LiteAppSettingsEffect.LiteAppDeleted in effects)

        collectJob.cancel()
    }

    @Test
    fun resyncAfterPersistenceFailure_doesNotOverwriteConcurrentOptimisticWrite() = runTest(testDispatcher) {
        val key = "resyncrace-1234"
        liteAppRepository.upsertLiteApp(
            LiteApp(
                key = key,
                name = "Resync Race Settings App",
                startUrl = "https://resyncrace-settings.example/",
                settings = CoreWebViewSettings(textZoom = 100, blockMalware = true),
            ),
        )

        val hookableRepoDispatcher = HookableIoDispatcher(testDispatcher)
        val pausingRepo = LiteAppRepository(liteBoxDb, liteBoxDriver, hookableRepoDispatcher)
        val vm = createViewModel(liteAppRepoOverride = pausingRepo)
        val effects = mutableListOf<LiteAppSettingsEffect>()
        val collectJob = collectEffects(vm, effects)

        vm.bindLiteApp(key, discoveredPageMetadata = null)
        advanceUntilIdle()
        effects.clear()

        liteBoxDriver.execute(
            null,
            """
            CREATE TEMP TRIGGER fail_zoom_199_race
            BEFORE UPDATE ON LiteApp
            WHEN NEW.settings LIKE '%199%'
            BEGIN
                SELECT RAISE(ABORT, 'simulated failure');
            END;
            """.trimIndent(),
            0,
        )

        var armed = true
        hookableRepoDispatcher.pausePredicate = {
            if (armed && Throwable().stackTrace.any { it.methodName == "resyncAfterPersistenceFailure" }) {
                armed = false
                true
            } else {
                false
            }
        }

        vm.onEvent(LiteAppSettingsEvent.SetTextZoom(199))
        advanceUntilIdle()

        assertTrue(
            "Expected resyncAfterPersistenceFailure to pause while reading SQLite",
            hookableRepoDispatcher.hasPaused(),
        )

        vm.onEvent(LiteAppSettingsEvent.SetBlockMalware(false))

        hookableRepoDispatcher.resumePaused()
        advanceUntilIdle()

        assertEquals(100, vm.state.value.settings.textZoom)
        assertFalse(vm.state.value.settings.blockMalware)
        assertEquals(100, liteAppRepository.getSettings(key).textZoom)
        assertFalse(liteAppRepository.getSettings(key).blockMalware)

        collectJob.cancel()
    }

    @Test
    fun confirmDeleteLiteApp_persistenceFailure_clearsCancelledTransientFlagsAndAllowsRetry() = runTest(testDispatcher) {
        val key = "delete-transient-1234"
        liteAppRepository.upsertLiteApp(
            LiteApp(
                key = key,
                name = "Delete Transient Flags App",
                startUrl = "https://deletetransient.example/",
                settings = CoreWebViewSettings(javascript = true),
            ),
        )

        val syncGate = CompletableDeferred<Unit>()
        var syncCalls = 0
        val vm = createViewModel(
            syncContentBlockersFn = {
                syncCalls++
                if (syncCalls == 1) {
                    syncGate.await()
                }
                Result.success(Unit)
            },
        )
        val effects = mutableListOf<LiteAppSettingsEffect>()
        val collectJob = collectEffects(vm, effects)

        vm.bindLiteApp(key, discoveredPageMetadata = null)
        advanceUntilIdle()

        vm.onEvent(LiteAppSettingsEvent.RefreshBlockLists)
        runCurrent()
        assertTrue(vm.state.value.isSyncingBlockLists)

        liteBoxDriver.execute(
            null,
            """
            CREATE TEMP TRIGGER fail_liteapp_delete_transient
            BEFORE DELETE ON LiteApp
            BEGIN
                SELECT RAISE(ABORT, 'simulated delete failure');
            END;
            """.trimIndent(),
            0,
        )

        vm.onEvent(LiteAppSettingsEvent.RequestDeleteLiteApp)
        vm.onEvent(LiteAppSettingsEvent.ConfirmDeleteLiteApp)
        advanceUntilIdle()

        assertEquals(key, vm.state.value.liteAppKey)
        assertFalse(vm.state.value.isSyncingBlockLists)
        assertFalse(vm.state.value.isUpdatingIcon)
        assertFalse(vm.state.value.isDownloadingFonts)
        assertFalse(vm.state.value.endpointTestState.isTesting)

        // Subsequent RefreshBlockLists must not be wedged by stale isSyncingBlockLists=true
        vm.onEvent(LiteAppSettingsEvent.RefreshBlockLists)
        advanceUntilIdle()
        assertEquals(2, syncCalls)
        assertFalse(vm.state.value.isSyncingBlockLists)

        collectJob.cancel()
    }

    private fun createViewModel(
        isIncognitoProcess: Boolean = false,
        chromeMajorVersionProvider: () -> String = { LiteAppSettingsUiState.DEFAULT_CHROME_MAJOR_VERSION },
        seedBundledUserAgentsIfEmptyFn: suspend () -> Unit = {},
        seedBundledBlockListsIfEmptyFn: suspend () -> Unit = {},
        ensureContentBlockerHydratedFn: suspend () -> Result<Unit> = { Result.success(Unit) },
        reloadContentBlockerEngineFn: suspend () -> Result<Unit> = { Result.success(Unit) },
        blockedHostCountFn: suspend () -> Long = { blockerEngine.hostCount().toLong() },
        syncContentBlockersFn: suspend () -> Result<Unit> = { Result.success(Unit) },
        fetchFaviconPngFn: suspend (String) -> Result<ByteArray> = { Result.success(SAMPLE_PNG_BYTES) },
        downloadBundledFontsFn: suspend () -> Result<Unit> = { Result.success(Unit) },
        liteAppRepoOverride: LiteAppRepository = liteAppRepository,
        blockListRepoOverride: BlockListRepository = blockListRepository,
        ioDispatcher: CoroutineDispatcher = testDispatcher,
        domainUserAgentRuleRepository: DomainUserAgentRuleRepository? = null,
        sandboxPolicyRepository: SandboxPolicyRepository? = null,
        ensureMigratedFn: (suspend () -> Unit)? = null,
    ): LiteAppSettingsViewModel = LiteAppSettingsViewModel(
        liteAppRepository = liteAppRepoOverride,
        userAgentPresetRepository = userAgentPresetRepository,
        blockListRepository = blockListRepoOverride,
        prefsRepository = prefsRepository,
        httpFetcher = fakeHttpFetcher,
        endpointTester = createEndpointTester(ioDispatcher),
        filesDir = filesDir,
        isIncognitoProcess = isIncognitoProcess,
        chromeMajorVersionProvider = chromeMajorVersionProvider,
        resolveUserAgentFn = { major, value, desktop -> resolveUserAgentWithMode(major, value, desktop) },
        parseHostsTextFn = { raw -> blockerEngine.parseHostsText(raw) },
        seedBundledUserAgentsIfEmptyFn = seedBundledUserAgentsIfEmptyFn,
        seedBundledBlockListsIfEmptyFn = seedBundledBlockListsIfEmptyFn,
        ensureContentBlockerHydratedFn = ensureContentBlockerHydratedFn,
        reloadContentBlockerEngineFn = reloadContentBlockerEngineFn,
        blockedHostCountFn = blockedHostCountFn,
        syncContentBlockersFn = syncContentBlockersFn,
        fetchFaviconPngFn = fetchFaviconPngFn,
        downloadBundledFontsFn = downloadBundledFontsFn,
        ioDispatcher = ioDispatcher,
        defaultDispatcher = testDispatcher,
        clock = { fakeClockMs },
        domainUserAgentRuleRepository = domainUserAgentRuleRepository,
        sandboxPolicyRepository = sandboxPolicyRepository,
        ensureMigratedFn = ensureMigratedFn,
    )

    private fun createEndpointTester(ioDispatcher: CoroutineDispatcher): EndpointTester = EndpointTester(
        httpFetcher = fakeHttpFetcher,
        parseSyndicationFeedFn = { bytes, sourceUrl, nowMs -> parseSyndicationFeed(bytes, sourceUrl, nowMs) },
        extractMonitorEntriesFn = { html, pageUrl, selector, nowMs ->
            extractMonitorEntries(html, pageUrl, selector, nowMs)
        },
        monitorUserAgentProvider = { "Mozilla/5.0 LiteBoxTest" },
        clock = { fakeClockMs },
        ioDispatcher = ioDispatcher,
        defaultDispatcher = testDispatcher,
    )

    private fun TestScope.collectEffects(
        vm: LiteAppSettingsViewModel,
        target: MutableList<LiteAppSettingsEffect>,
    ): Job = collectFlow(vm.effects, target)

    private class HookableIoDispatcher(
        private val delegate: CoroutineDispatcher,
    ) : CoroutineDispatcher() {
        var afterRun: (() -> Unit)? = null
        var pausePredicate: (() -> Boolean)? = null
        private val paused = ArrayDeque<Pair<CoroutineContext, Runnable>>()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            if (pausePredicate?.invoke() == true) {
                paused.addLast(context to block)
                return
            }
            delegate.dispatch(context) {
                block.run()
                afterRun?.invoke()
            }
        }

        fun hasPaused(): Boolean = paused.isNotEmpty()

        fun resumePaused() {
            pausePredicate = null
            while (paused.isNotEmpty()) {
                val (ctx, block) = paused.removeFirst()
                delegate.dispatch(ctx, block)
            }
        }
    }
}
