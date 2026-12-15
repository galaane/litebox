package ai.id.vasperalabs.litebox.feature.browser

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import ai.id.vasperalabs.litebox.core.database.LiteAppRepository
import ai.id.vasperalabs.litebox.core.database.UserAgentPresetRepository
import ai.id.vasperalabs.litebox.core.model.BrowserDestination
import ai.id.vasperalabs.litebox.core.model.BundledUserAgentItem
import ai.id.vasperalabs.litebox.core.model.CoreWebViewSettings
import ai.id.vasperalabs.litebox.core.model.DEFAULT_LITE_APP_KEY
import ai.id.vasperalabs.litebox.core.model.DomainUserAgentRule
import ai.id.vasperalabs.litebox.core.model.EffectiveUserAgentSource
import ai.id.vasperalabs.litebox.core.model.LiteApp
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.UserAgentCategoryFilter
import ai.id.vasperalabs.litebox.core.model.UserAgentSource
import ai.id.vasperalabs.litebox.core.prefs.PrefsRepository
import ai.id.vasperalabs.litebox.core.domain.userscripts.UserScriptDiskStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import uniffi.litebox_core.parseUserscript
import uniffi.litebox_core.sanitizeFilename
import uniffi.litebox_core.selectMatchingScriptIndices
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class BrowserViewModelUserAgentTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var liteBoxDriver: JdbcSqliteDriver
    private lateinit var prefsDriver: JdbcSqliteDriver
    private lateinit var liteAppRepository: LiteAppRepository
    private lateinit var userAgentPresetRepository: UserAgentPresetRepository
    private lateinit var prefsRepository: PrefsRepository
    private lateinit var filesDir: File
    private lateinit var userScriptDiskStore: UserScriptDiskStore
    private lateinit var fakeHttpFetcher: TestHttpFetcher

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        val liteBox = openInMemoryLiteBoxDb()
        val prefs = openInMemoryPrefsDb()
        liteBoxDriver = liteBox.driver
        prefsDriver = prefs.driver
        val liteBoxDb = liteBox.db
        val prefsDb = prefs.db
        liteAppRepository = LiteAppRepository(
            database = liteBoxDb,
            driver = liteBoxDriver,
            ioDispatcher = testDispatcher,
        )
        userAgentPresetRepository = UserAgentPresetRepository(
            database = liteBoxDb,
            ioDispatcher = testDispatcher,
        )
        prefsRepository = PrefsRepository(
            database = prefsDb,
            ioDispatcher = testDispatcher,
        )
        filesDir = tempFolder.newFolder("litebox-files")
        userScriptDiskStore = UserScriptDiskStore(
            filesDir = filesDir,
            parseUserscriptFn = { raw, name -> parseUserscript(raw, name) },
            sanitizeFilenameFn = ::sanitizeFilename,
            ioDispatcher = testDispatcher,
        )
        fakeHttpFetcher = TestHttpFetcher()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        liteBoxDriver.close()
        prefsDriver.close()
    }

    @Test
    fun openUserAgentPicker_seedsAndLoadsPresetsClosesDrawersAndOpensDialog() = runTest(testDispatcher) {
        val key = "ua-picker-app"
        val customUa = "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_7_1) Safari/605.1.15"
        liteAppRepository.upsertLiteApp(
            LiteApp(
                key = key,
                name = "Picker App",
                startUrl = "https://picker.example/",
                settings = CoreWebViewSettings(userAgent = customUa, desktopMode = true),
            ),
        )
        userAgentPresetRepository.addUserPreset("Saved Safari", customUa)

        var seedCalls = 0
        val vm = createViewModel(
            userAgentPresetRepository = userAgentPresetRepository,
            seedBundledUserAgentsIfEmptyFn = {
                seedCalls++
                userAgentPresetRepository.syncBundledPresets(
                    listOf(
                        BundledUserAgentItem(
                            title = "Firefox on Linux (Desktop)",
                            userAgent = "Mozilla/5.0 (X11; Linux x86_64; rv:136.0) Gecko/20100101 Firefox/136.0",
                        ),
                        BundledUserAgentItem(
                            title = "Chrome on Android (Mobile)",
                            userAgent = "Mozilla/5.0 (Linux; Android 10; K) Chrome/131.0.0.0 Mobile Safari/537.36",
                        ),
                    ),
                )
            },
        )
        val effects = mutableListOf<BrowserEffect>()
        val collectJob = collectEffects(vm, effects)

        vm.initialize(
            BrowserLaunchParams(
                liteAppKey = key,
                initialUrl = "https://picker.example/",
                destination = BrowserDestination.WEB,
            ),
        )
        advanceUntilIdle()
        assertEquals(0, seedCalls)
        effects.clear()

        vm.onEvent(BrowserEvent.OpenUserAgentPicker)
        advanceUntilIdle()

        assertTrue(BrowserEffect.CloseDrawers in effects)
        assertEquals(1, seedCalls)
        assertEquals(3, vm.state.value.userAgentPresets.size)

        val dialog = vm.state.value.activeDialog as? BrowserDialogState.UserAgentPicker
        assertEquals(customUa, dialog?.selectedUserAgent)
        assertEquals(true, dialog?.desktopMode)
        assertEquals(3, dialog?.presets?.size)
        assertEquals("", dialog?.searchQuery)
        assertEquals(UserAgentCategoryFilter.ALL, dialog?.selectedCategory)

        // Opening again when bundled presets already exist does not re-seed.
        vm.onEvent(BrowserEvent.DismissDialog)
        vm.onEvent(BrowserEvent.OpenUserAgentPicker)
        advanceUntilIdle()
        assertEquals(1, seedCalls)

        collectJob.cancel()
    }

    @Test
    fun selectQuickUserAgent_savedNonIncognitoApp_persistsClearsDesktopModeAndReloads() = runTest(testDispatcher) {
        val key = "ua-persist-app"
        val firefoxUa = "Mozilla/5.0 (X11; Linux x86_64; rv:136.0) Gecko/20100101 Firefox/136.0"
        liteAppRepository.upsertLiteApp(
            LiteApp(
                key = key,
                name = "Saved Browser App",
                startUrl = "https://saved-ua.example/",
                settings = CoreWebViewSettings(
                    userAgent = CoreWebViewSettings.USER_AGENT_MOBILE,
                    desktopMode = true,
                ),
            ),
        )

        val vm = createViewModel(userAgentPresetRepository = userAgentPresetRepository)
        val effects = mutableListOf<BrowserEffect>()
        val collectJob = collectEffects(vm, effects)

        vm.initialize(
            BrowserLaunchParams(
                liteAppKey = key,
                initialUrl = "https://saved-ua.example/",
                destination = BrowserDestination.WEB,
            ),
        )
        advanceUntilIdle()
        vm.onEvent(BrowserEvent.OpenUserAgentPicker)
        advanceUntilIdle()
        effects.clear()

        vm.onEvent(BrowserEvent.SelectQuickUserAgent(firefoxUa))
        advanceUntilIdle()

        assertNull(vm.state.value.activeDialog)
        assertEquals(firefoxUa, vm.state.value.settings.userAgent)
        assertFalse(vm.state.value.settings.desktopMode)

        val applyEffect = effects.filterIsInstance<BrowserEffect.ApplyWebSettings>().single()
        assertTrue(applyEffect.reload)
        assertEquals(firefoxUa, applyEffect.settings.userAgent)
        assertFalse(applyEffect.settings.desktopMode)

        val persisted = liteAppRepository.getByKey(key)!!.settings
        assertEquals(firefoxUa, persisted.userAgent)
        assertFalse(persisted.desktopMode)

        collectJob.cancel()
    }

    @Test
    fun selectQuickUserAgent_incognitoAndUnsavedSessions_stayInMemoryWithZeroSqliteWrites() = runTest(testDispatcher) {
        val savedKey = "incognito-saved-ua"
        val defaultUa = "Mozilla/5.0 (Linux; Android 10; K) DefaultProfile/1.0"
        val customIncognitoUa = "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_7_1) Safari/605.1.15"
        val unsavedCustomUa = "Mozilla/5.0 (X11; Linux x86_64; rv:136.0) Firefox/136.0"

        liteAppRepository.upsertLiteApp(
            LiteApp(
                key = savedKey,
                name = "Private Lite App",
                startUrl = "https://private-ua.example/",
                sandbox = Sandbox.INCOGNITO.suffix,
                settings = CoreWebViewSettings(
                    userAgent = CoreWebViewSettings.USER_AGENT_MOBILE,
                    desktopMode = true,
                ),
            ),
        )

        // 1. Saved Lite-App running inside :incognito (DEFAULT_LITE_APP_KEY initially absent).
        val savedIncognitoVm = createViewModel(
            isIncognitoProcess = true,
            processSandbox = Sandbox.INCOGNITO,
            userAgentPresetRepository = userAgentPresetRepository,
        )
        val savedIncognitoEffects = mutableListOf<BrowserEffect>()
        val savedIncognitoJob = collectEffects(savedIncognitoVm, savedIncognitoEffects)

        savedIncognitoVm.initialize(
            BrowserLaunchParams(
                liteAppKey = savedKey,
                initialUrl = "https://private-ua.example/",
                destination = BrowserDestination.WEB,
            ),
        )
        advanceUntilIdle()
        savedIncognitoVm.onEvent(BrowserEvent.OpenUserAgentPicker)
        advanceUntilIdle()
        savedIncognitoEffects.clear()

        savedIncognitoVm.onEvent(BrowserEvent.SelectQuickUserAgent(customIncognitoUa))
        advanceUntilIdle()

        assertNull(savedIncognitoVm.state.value.activeDialog)
        assertEquals(customIncognitoUa, savedIncognitoVm.state.value.settings.userAgent)
        assertFalse(savedIncognitoVm.state.value.settings.desktopMode)
        val incognitoApply = savedIncognitoEffects.filterIsInstance<BrowserEffect.ApplyWebSettings>().single()
        assertTrue(incognitoApply.reload)
        assertEquals(customIncognitoUa, incognitoApply.settings.userAgent)
        assertFalse(incognitoApply.settings.desktopMode)

        val savedDbAfter = liteAppRepository.getByKey(savedKey)!!.settings
        assertEquals(CoreWebViewSettings.USER_AGENT_MOBILE, savedDbAfter.userAgent)
        assertTrue(savedDbAfter.desktopMode)
        assertNull(liteAppRepository.getByKey(DEFAULT_LITE_APP_KEY))

        // Host resume preserves Incognito in-memory UA override.
        savedIncognitoVm.onHostStart()
        advanceUntilIdle()
        assertEquals(customIncognitoUa, savedIncognitoVm.state.value.settings.userAgent)
        savedIncognitoJob.cancel()

        // 2. Transient :incognito tab inheriting DEFAULT_LITE_APP_KEY writes nothing to DEFAULT row.
        liteAppRepository.updateSettings(
            DEFAULT_LITE_APP_KEY,
            CoreWebViewSettings(userAgent = defaultUa, desktopMode = true),
        )
        val transientIncognitoVm = createViewModel(
            isIncognitoProcess = true,
            processSandbox = Sandbox.INCOGNITO,
            userAgentPresetRepository = userAgentPresetRepository,
        )
        val transientEffects = mutableListOf<BrowserEffect>()
        val transientJob = collectEffects(transientIncognitoVm, transientEffects)

        transientIncognitoVm.initialize(
            BrowserLaunchParams(
                liteAppKey = null,
                initialUrl = "https://ephemeral.example/",
                destination = BrowserDestination.WEB,
            ),
        )
        advanceUntilIdle()
        assertEquals(defaultUa, transientIncognitoVm.state.value.settings.userAgent)
        transientEffects.clear()

        transientIncognitoVm.onEvent(BrowserEvent.SelectQuickUserAgent(customIncognitoUa))
        advanceUntilIdle()

        assertEquals(customIncognitoUa, transientIncognitoVm.state.value.settings.userAgent)
        assertFalse(transientIncognitoVm.state.value.settings.desktopMode)
        assertTrue(transientEffects.filterIsInstance<BrowserEffect.ApplyWebSettings>().single().reload)
        assertEquals(defaultUa, liteAppRepository.getSettings(DEFAULT_LITE_APP_KEY).userAgent)
        assertTrue(liteAppRepository.getSettings(DEFAULT_LITE_APP_KEY).desktopMode)
        transientJob.cancel()

        // 3. Unsaved non-Incognito tab (!canPersistSettings) also stays strictly in-memory.
        val unsavedNormalVm = createViewModel(
            isIncognitoProcess = false,
            userAgentPresetRepository = userAgentPresetRepository,
        )
        val unsavedEffects = mutableListOf<BrowserEffect>()
        val unsavedJob = collectEffects(unsavedNormalVm, unsavedEffects)

        unsavedNormalVm.initialize(
            BrowserLaunchParams(
                liteAppKey = null,
                initialUrl = "https://unsaved.example/",
                destination = BrowserDestination.WEB,
            ),
        )
        advanceUntilIdle()
        unsavedEffects.clear()

        unsavedNormalVm.onEvent(BrowserEvent.SelectQuickUserAgent(unsavedCustomUa))
        advanceUntilIdle()

        assertEquals(unsavedCustomUa, unsavedNormalVm.state.value.settings.userAgent)
        assertFalse(unsavedNormalVm.state.value.settings.desktopMode)
        assertTrue(unsavedEffects.filterIsInstance<BrowserEffect.ApplyWebSettings>().single().reload)
        assertEquals(defaultUa, liteAppRepository.getSettings(DEFAULT_LITE_APP_KEY).userAgent)
        assertTrue(liteAppRepository.getSettings(DEFAULT_LITE_APP_KEY).desktopMode)
        assertEquals(
            CoreWebViewSettings.USER_AGENT_MOBILE,
            liteAppRepository.getByKey(savedKey)!!.settings.userAgent,
        )
        unsavedJob.cancel()
    }

    @Test
    fun searchCategoryFilterEvents_andEffectiveUserAgentTracking_respectActiveTargetAndPopupLifecycle() =
        runTest(testDispatcher) {
            val vm = createViewModel(userAgentPresetRepository = userAgentPresetRepository)
            vm.initialize(
                BrowserLaunchParams(
                    liteAppKey = null,
                    initialUrl = "https://main.example/",
                    destination = BrowserDestination.WEB,
                ),
            )
            advanceUntilIdle()

            // Search and category updates no-op when UserAgentPicker is closed.
            vm.onEvent(BrowserEvent.UpdateQuickUserAgentSearch("ignored"))
            vm.onEvent(BrowserEvent.SelectQuickUserAgentCategory(UserAgentCategoryFilter.DESKTOP))
            assertNull(vm.state.value.activeDialog)

            vm.onEvent(BrowserEvent.OpenUserAgentPicker)
            advanceUntilIdle()
            val opened = vm.state.value.activeDialog as BrowserDialogState.UserAgentPicker
            assertEquals(BrowserBackAction.DismissDialog, evaluateBack(opened))

            vm.onEvent(BrowserEvent.UpdateQuickUserAgentSearch("Safari"))
            vm.onEvent(BrowserEvent.SelectQuickUserAgentCategory(UserAgentCategoryFilter.MOBILE))
            val updated = vm.state.value.activeDialog as BrowserDialogState.UserAgentPicker
            assertEquals("Safari", updated.searchQuery)
            assertEquals(UserAgentCategoryFilter.MOBILE, updated.selectedCategory)
            vm.onEvent(BrowserEvent.DismissDialog)
            assertNull(vm.state.value.activeDialog)

            // Main vs Popup effective UA source isolation and restore on popup close.
            assertEquals(
                EffectiveUserAgentSource.BaseProfile,
                vm.state.value.activeEffectiveUserAgentSource,
            )

            vm.onEffectiveUserAgentChanged(
                target = WebViewTarget.MAIN,
                source = EffectiveUserAgentSource.OAuthAutoFallback,
            )
            assertEquals(
                EffectiveUserAgentSource.OAuthAutoFallback,
                vm.state.value.activeEffectiveUserAgentSource,
            )

            // Pre-popup initialization callback for POPUP must not clobber active MAIN source before popup opens.
            vm.onEffectiveUserAgentChanged(
                target = WebViewTarget.POPUP,
                source = EffectiveUserAgentSource.BaseProfile,
            )
            assertEquals(
                EffectiveUserAgentSource.OAuthAutoFallback,
                vm.state.value.activeEffectiveUserAgentSource,
            )

            vm.onCreatePopupWindow()
            assertEquals(
                EffectiveUserAgentSource.BaseProfile,
                vm.state.value.activeEffectiveUserAgentSource,
            )

            val domainRuleSource = EffectiveUserAgentSource.DomainRule(
                DomainUserAgentRule(
                    hostPattern = "*.reddit.com",
                    userAgent = "Mozilla/5.0 (X11; Linux x86_64) Chrome/131.0.0.0 Safari/537.36",
                ),
            )
            vm.onEffectiveUserAgentChanged(
                target = WebViewTarget.POPUP,
                source = domainRuleSource,
            )
            assertEquals(domainRuleSource, vm.state.value.activeEffectiveUserAgentSource)

            // Background MAIN update while POPUP is active updates MAIN's saved source without touching active POPUP display.
            val mainDomainSource = EffectiveUserAgentSource.DomainRule(
                DomainUserAgentRule(hostPattern = "docs.example", userAgent = "DocsUA/1.0"),
            )
            vm.onEffectiveUserAgentChanged(
                target = WebViewTarget.MAIN,
                source = mainDomainSource,
            )
            assertEquals(domainRuleSource, vm.state.value.activeEffectiveUserAgentSource)

            // Closing POPUP restores MAIN's latest effective UA source.
            vm.onClosePopupWindow()
            assertFalse(vm.state.value.popupVisible)
            assertEquals(mainDomainSource, vm.state.value.activeEffectiveUserAgentSource)
        }

    private fun evaluateBack(activeDialog: BrowserDialogState?): BrowserBackAction =
        BrowserBackEvaluator.evaluate(
            activeDialog = activeDialog,
            isDrawerOpen = false,
            html5Fullscreen = false,
            findInPageVisible = false,
            isOnWebRoute = true,
            isReaderRoute = false,
            hasMainWebLoaded = true,
            popupVisible = false,
            popupCanGoBack = false,
            mainCanGoBack = false,
            elapsedSinceFirstBackMs = null,
        )

    private fun createViewModel(
        isIncognitoProcess: Boolean = false,
        processSandbox: Sandbox = if (isIncognitoProcess) Sandbox.INCOGNITO else Sandbox.DEFAULT,
        userAgentPresetRepository: UserAgentPresetRepository? = null,
        seedBundledUserAgentsIfEmptyFn: suspend () -> Unit = {},
    ): BrowserViewModel = BrowserViewModel(
        liteAppRepository = liteAppRepository,
        prefsRepository = prefsRepository,
        userScriptDiskStore = userScriptDiskStore,
        httpFetcher = fakeHttpFetcher,
        filesDir = filesDir,
        isIncognitoProcess = isIncognitoProcess,
        processSandbox = processSandbox,
        effectiveTldPlusOneFn = { host -> host.split('.').takeLast(2).joinToString(".") },
        selectMatchingScriptIndicesFn = { descriptors, pageUrl, runAt ->
            selectMatchingScriptIndices(descriptors, pageUrl, runAt).map { it.toInt() }
        },
        ioDispatcher = testDispatcher,
        defaultDispatcher = testDispatcher,
        userAgentPresetRepository = userAgentPresetRepository,
        seedBundledUserAgentsIfEmptyFn = seedBundledUserAgentsIfEmptyFn,
    )

    private fun TestScope.collectEffects(
        vm: BrowserViewModel,
        target: MutableList<BrowserEffect>,
    ): Job = collectFlow(vm.effects, target)
}
