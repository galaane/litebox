package com.galaane.litebox.feature.browser

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.galaane.litebox.core.database.LiteAppRepository
import com.galaane.litebox.core.database.SandboxPolicyRepository
import com.galaane.litebox.core.database.litebox.LiteBoxDatabase
import com.galaane.litebox.core.model.BrowserDestination
import com.galaane.litebox.core.model.CoreWebViewSettings
import com.galaane.litebox.core.model.DayNightMode
import com.galaane.litebox.core.model.Endpoint
import com.galaane.litebox.core.model.EndpointRole
import com.galaane.litebox.core.model.LiteApp
import com.galaane.litebox.core.model.PendingUrlAction
import com.galaane.litebox.core.model.PermissionCategory
import com.galaane.litebox.core.model.PermissionState
import com.galaane.litebox.core.model.Permissions
import com.galaane.litebox.core.model.Sandbox
import com.galaane.litebox.core.model.SandboxAuthTimeout
import com.galaane.litebox.core.model.SandboxId
import com.galaane.litebox.core.model.SandboxMetadata
import com.galaane.litebox.core.model.SandboxPolicy
import com.galaane.litebox.core.model.ToolbarPosition
import com.galaane.litebox.core.model.UserScriptRef
import com.galaane.litebox.core.network.HttpFetchResult
import com.galaane.litebox.core.network.HttpFetcher
import com.galaane.litebox.core.prefs.PrefsRepository
import com.galaane.litebox.core.ui.icons.LiteAppIconStore
import com.galaane.litebox.core.webview.DownloadCompletionEvent
import com.galaane.litebox.core.webview.DownloadScheme
import com.galaane.litebox.core.webview.HttpAuthChallenge
import com.galaane.litebox.core.webview.PageBlockReason
import com.galaane.litebox.core.webview.SslCertificateInfo
import com.galaane.litebox.core.webview.SslErrorAction
import com.galaane.litebox.core.webview.WebNavigationError
import com.galaane.litebox.core.webview.WebViewPageMetadataEvent
import com.galaane.litebox.core.domain.userscripts.UserScriptDiskStore
import com.galaane.litebox.feature.browser.navigation.BrowserRoute
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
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
import uniffi.litebox_core.PageMetadata
import uniffi.litebox_core.WebManifestResult
import uniffi.litebox_core.parseUserscript
import uniffi.litebox_core.sanitizeFilename
import uniffi.litebox_core.selectMatchingScriptIndices
import java.io.File
import java.io.IOException
import kotlin.coroutines.CoroutineContext

@OptIn(ExperimentalCoroutinesApi::class)
class BrowserViewModelTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var liteBoxDriver: JdbcSqliteDriver
    private lateinit var prefsDriver: JdbcSqliteDriver
    private lateinit var liteBoxDb: LiteBoxDatabase
    private lateinit var liteAppRepository: LiteAppRepository
    private lateinit var sandboxPolicyRepository: SandboxPolicyRepository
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
        liteBoxDb = liteBox.db
        liteAppRepository = LiteAppRepository(
            database = liteBoxDb,
            driver = liteBoxDriver,
            ioDispatcher = testDispatcher,
        )
        sandboxPolicyRepository = SandboxPolicyRepository(
            database = liteBoxDb,
            ioDispatcher = testDispatcher,
        )
        prefsRepository = PrefsRepository(
            database = prefs.db,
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
    fun initialize_coldStartWithPendingUrl_consumesOnceWithoutDoubleLoadingAndAppliesGlobalThemeFallback() =
        runTest(testDispatcher) {
            val key = "news-12345678"
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = key,
                    name = "News",
                    startUrl = "https://news.example/",
                    settings = CoreWebViewSettings(dayNightMode = DayNightMode.SYSTEM),
                ),
            )
            liteAppRepository.putPendingUrl(
                PendingUrlAction(
                    liteAppKey = key,
                    url = "https://news.example/article/42",
                    navigateToSettings = false,
                ),
            )
            prefsRepository.setDarkMode(DayNightMode.NIGHT)

            val vm = createViewModel()
            val effects = mutableListOf<BrowserEffect>()
            val collectJob = collectEffects(vm, effects)

            vm.initialize(
                BrowserLaunchParams(
                    liteAppKey = key,
                    initialUrl = "https://news.example/article/42",
                    destination = BrowserDestination.WEB,
                ),
            )
            advanceUntilIdle()

            val loadEffects = effects.filterIsInstance<BrowserEffect.LoadWebUrl>()
            assertEquals(1, loadEffects.size)
            assertEquals(BrowserEffect.LoadWebUrl(WebViewTarget.MAIN, "https://news.example/article/42"), loadEffects.single())
            assertNull(liteAppRepository.consumePendingUrl(key))

            val state = vm.state.value
            assertTrue(state.isInitialized)
            assertEquals(DayNightMode.SYSTEM, state.settings.dayNightMode)
            assertEquals(DayNightMode.NIGHT, state.globalDayNightMode)
            assertEquals(DayNightMode.NIGHT, state.effectiveDayNightMode)

            val appliedSettings = effects.filterIsInstance<BrowserEffect.ApplyWebSettings>().last()
            assertEquals(DayNightMode.NIGHT, appliedSettings.settings.dayNightMode)
            assertFalse(appliedSettings.reload)

            collectJob.cancel()
        }

    @Test
    fun initialize_savedLiteAppInIncognito_loadsBookmarksAndSandboxSwitcherButNeverPersistsTogglesOrHidesRemember() =
        runTest(testDispatcher) {
            val key = "private-12345678"
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = key,
                    name = "Private App",
                    startUrl = "https://private.example/",
                    sandbox = Sandbox.INCOGNITO.suffix,
                    settings = CoreWebViewSettings(frameless = false, blockMalware = true),
                    permissions = Permissions(),
                ),
            )
            liteAppRepository.insertEndpoint(
                Endpoint(
                    liteAppKey = key,
                    role = EndpointRole.BOOKMARK,
                    url = "https://private.example/saved",
                    enabled = true,
                    name = "Saved Bookmark",
                ),
            )

            val vm = createViewModel(
                isIncognitoProcess = true,
                processSandbox = Sandbox.INCOGNITO,
            )
            val effects = mutableListOf<BrowserEffect>()
            val collectJob = collectEffects(vm, effects)

            vm.initialize(
                BrowserLaunchParams(
                    liteAppKey = key,
                    initialUrl = "https://private.example/",
                    destination = BrowserDestination.WEB,
                ),
            )
            advanceUntilIdle()

            val initState = vm.state.value
            assertTrue(initState.hasSavedLiteApp)
            assertTrue(initState.isIncognito)
            assertFalse(initState.canPersistSettings)
            assertTrue(initState.canSwitchSandbox)
            assertEquals(1, initState.bookmarks.size)
            assertEquals("Saved Bookmark", initState.bookmarks.single().name)

            // Quick settings update in-memory UI/WebView but NEVER persist to litebox.db.
            vm.onEvent(BrowserEvent.SetFrameless(true))
            vm.onEvent(BrowserEvent.SetBlockMalware(false))
            advanceUntilIdle()

            assertTrue(vm.state.value.settings.frameless)
            assertFalse(vm.state.value.settings.blockMalware)
            val persisted = liteAppRepository.getByKey(key)!!
            assertFalse(persisted.settings.frameless)
            assertTrue(persisted.settings.blockMalware)

            // Bookmarks cannot be added in Incognito.
            vm.onEvent(BrowserEvent.ConfirmAddBookmark("New", "https://private.example/new"))
            advanceUntilIdle()
            assertEquals(1, liteAppRepository.getEndpoints(key, EndpointRole.BOOKMARK).size)

            // SSL warning hides Remember option in Incognito.
            val sslActions = mutableListOf<SslErrorAction>()
            vm.onSslError(
                target = WebViewTarget.MAIN,
                info = sampleSslInfo(),
                respond = { sslActions += it },
            )
            val sslDialog = vm.state.value.activeDialog as BrowserDialogState.SslWarning
            assertFalse(sslDialog.canRememberOverride)

            // Attempting to submit remember = true in Incognito fails closed to Cancel.
            vm.onEvent(
                BrowserEvent.SubmitSslDecision(
                    requestId = sslDialog.requestId,
                    remember = true,
                    ttlSeconds = BrowserDialogState.SslWarning.DEFAULT_TTL_SECONDS,
                ),
            )
            assertEquals(listOf(SslErrorAction.Cancel), sslActions)

            // .user.js install is blocked in Incognito with toast.
            vm.onSpecialUserScriptUrl("https://scripts.example/hack.user.js")
            vm.onEvent(BrowserEvent.ConfirmInstallUserScript("https://scripts.example/hack.user.js"))
            advanceUntilIdle()

            assertTrue(userScriptDiskStore.listScripts().isEmpty())
            assertTrue(liteAppRepository.getUserScriptsForLiteApp(key).isEmpty())
            assertTrue(
                effects.any {
                    it is BrowserEffect.ShowToastMessageRes &&
                        it.key == BrowserToastKey.USERSCRIPT_INCOGNITO_DISABLED
                },
            )

            collectJob.cancel()
        }

    @Test
    fun popupCallbacks_isolatedFromMain_closingPopupRestoresMainStateWithoutLoss() =
        runTest(testDispatcher) {
            val vm = createViewModel()
            val effects = mutableListOf<BrowserEffect>()
            val collectJob = collectEffects(vm, effects)

            vm.initialize(
                BrowserLaunchParams(
                    liteAppKey = null,
                    initialUrl = "https://app.example/",
                    destination = BrowserDestination.WEB,
                ),
            )
            advanceUntilIdle()

            vm.onPageStarted(WebViewTarget.MAIN, "https://app.example/", canGoBack = true, canGoForward = false)
            vm.onTitleChanged(WebViewTarget.MAIN, "Main App")
            vm.onPageFinished(WebViewTarget.MAIN, "https://app.example/", "Main App", canGoBack = true, canGoForward = false)

            vm.onCreatePopupWindow()
            assertTrue(vm.state.value.popupVisible)

            vm.onPageStarted(WebViewTarget.POPUP, "https://oauth.example/login", canGoBack = true, canGoForward = false)
            vm.onTitleChanged(WebViewTarget.POPUP, "OAuth Sign In")
            vm.onNavigationError(
                WebViewTarget.POPUP,
                WebNavigationError(
                    url = "https://oauth.example/login",
                    errorCode = -2,
                    description = "ERR_NAME_NOT_RESOLVED",
                    unsupportedScheme = false,
                ),
            )

            val duringPopup = vm.state.value
            assertEquals("https://oauth.example/login", duringPopup.displayedUrl)
            assertEquals("OAuth Sign In", duringPopup.displayedTitle)
            assertNotNull(duringPopup.activeErrorOverlay)
            assertEquals("https://app.example/", duringPopup.main.url)
            assertEquals("Main App", duringPopup.main.title)
            assertTrue(duringPopup.main.canGoBack)
            assertNull(duringPopup.main.errorOverlay)

            vm.onClosePopupWindow()
            val afterClose = vm.state.value
            assertNull(afterClose.popup)
            assertFalse(afterClose.popupVisible)
            assertEquals("https://app.example/", afterClose.displayedUrl)
            assertEquals("Main App", afterClose.displayedTitle)
            assertTrue(afterClose.displayedCanGoBack)
            assertNull(afterClose.activeErrorOverlay)

            collectJob.cancel()
        }

    @Test
    fun onRenderProcessGone_didCrashTrue_retainsReloadActionAndClearsOnClose() =
        runTest(testDispatcher) {
            val vm = createViewModel()
            val effects = mutableListOf<BrowserEffect>()
            val collectJob = collectEffects(vm, effects)

            vm.initialize(
                BrowserLaunchParams(
                    liteAppKey = null,
                    initialUrl = "https://app.example/feed",
                    destination = BrowserDestination.WEB,
                ),
            )
            advanceUntilIdle()

            var reloadInvocations = 0
            vm.onRenderProcessGone(
                target = WebViewTarget.MAIN,
                didCrash = true,
                failingUrl = "https://app.example/feed",
                reloadAction = { reloadInvocations++ },
            )

            assertEquals(
                RendererCrashUiState("https://app.example/feed", WebViewTarget.MAIN),
                vm.state.value.main.rendererCrash,
            )

            vm.onEvent(BrowserEvent.ReloadCrashedRenderer)
            assertEquals(1, reloadInvocations)
            assertNull(vm.state.value.main.rendererCrash)
            assertTrue(effects.none { it is BrowserEffect.RetryFailedNavigation })

            // Retained closure was cleared on invocation, so repeating the event does nothing.
            vm.onEvent(BrowserEvent.ReloadCrashedRenderer)
            assertEquals(1, reloadInvocations)

            // Verify fail-closed cancellation for pending SSL, HTTP Auth, and Permission handlers on close/clear.
            val sslActions = mutableListOf<SslErrorAction>()
            var authCancelled = 0
            val permissionDecisions = mutableListOf<Boolean>()

            // Verify invalid TTL (-1L) fails closed while valid TTL (10_800L) succeeds when non-Incognito.
            vm.onSslError(WebViewTarget.MAIN, sampleSslInfo()) { sslActions += it }
            val invalidTtlRequestId = (vm.state.value.activeDialog as BrowserDialogState.SslWarning).requestId
            vm.onEvent(BrowserEvent.SubmitSslDecision(invalidTtlRequestId, remember = true, ttlSeconds = -1L))
            assertEquals(listOf(SslErrorAction.Cancel), sslActions)

            vm.onSslError(WebViewTarget.MAIN, sampleSslInfo()) { sslActions += it }
            val validTtlRequestId = (vm.state.value.activeDialog as BrowserDialogState.SslWarning).requestId
            vm.onEvent(
                BrowserEvent.SubmitSslDecision(
                    requestId = validTtlRequestId,
                    remember = true,
                    ttlSeconds = BrowserDialogState.SslWarning.DEFAULT_TTL_SECONDS,
                ),
            )
            assertTrue(sslActions.last() is SslErrorAction.ProceedAndRemember)

            // Open pending handlers and leave them unresponded, then clearPendingHandlers() (simulating onCleared / onDestroy).
            vm.onSslError(WebViewTarget.MAIN, sampleSslInfo()) { sslActions += it }
            vm.onHttpAuthRequest(
                target = WebViewTarget.MAIN,
                challenge = HttpAuthChallenge("app.example", "Members"),
                proceed = { _, _ -> },
                cancel = { authCancelled++ },
            )
            vm.onRequestPermission(
                target = WebViewTarget.MAIN,
                category = PermissionCategory.LOCATION,
                resources = arrayOf("https://app.example"),
                onDecision = { permissionDecisions += it },
            )

            vm.clearPendingHandlers()

            assertEquals(SslErrorAction.Cancel, sslActions.last())
            assertEquals(1, authCancelled)
            assertEquals(listOf(false), permissionDecisions)

            // Verify DismissDialog cancels pending handler fail-closed.
            vm.onHttpAuthRequest(
                target = WebViewTarget.MAIN,
                challenge = HttpAuthChallenge("app.example", "Dismiss"),
                proceed = { _, _ -> },
                cancel = { authCancelled++ },
            )
            vm.onEvent(BrowserEvent.DismissDialog)
            assertEquals(2, authCancelled)
            assertNull(vm.state.value.activeDialog)

            // Verify real ViewModel.onCleared() via ViewModelStore.clear() cancels pending handlers fail-closed.
            val store = ViewModelStore()
            val storedVm = ViewModelProvider(
                store,
                object : ViewModelProvider.Factory {
                    override fun <T : ViewModel> create(modelClass: Class<T>): T {
                        require(modelClass.isAssignableFrom(BrowserViewModel::class.java))
                        return requireNotNull(modelClass.cast(createViewModel()))
                    }
                },
            )[BrowserViewModel::class.java]
            val clearedSslActions = mutableListOf<SslErrorAction>()
            storedVm.onSslError(WebViewTarget.MAIN, sampleSslInfo()) { clearedSslActions += it }
            store.clear()
            assertEquals(listOf(SslErrorAction.Cancel), clearedSslActions)

            collectJob.cancel()
        }

    @Test
    fun quickSettings_desktopModeReloadsWhileLiveTogglesDoNot_andSandboxSwitchQueuesPendingUrl() =
        runTest(testDispatcher) {
            val key = "social-12345678"
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = key,
                    name = "Social",
                    startUrl = "https://social.example/",
                    sandbox = Sandbox.DEFAULT.suffix,
                ),
            )

            val vm = createViewModel()
            val effects = mutableListOf<BrowserEffect>()
            val collectJob = collectEffects(vm, effects)

            vm.initialize(
                BrowserLaunchParams(
                    liteAppKey = key,
                    initialUrl = "https://social.example/home",
                    destination = BrowserDestination.WEB,
                ),
            )
            advanceUntilIdle()
            vm.onPageFinished(WebViewTarget.MAIN, "https://social.example/home", "Home", canGoBack = false, canGoForward = false)
            effects.clear()

            vm.onEvent(BrowserEvent.SetFrameless(true))
            vm.onEvent(BrowserEvent.SetBlockMalware(false))
            vm.onEvent(BrowserEvent.SetTextZoom(140))
            advanceUntilIdle()

            val liveApplies = effects.filterIsInstance<BrowserEffect.ApplyWebSettings>()
            assertEquals(3, liveApplies.size)
            assertTrue(liveApplies.all { !it.reload })
            assertEquals(140, liveApplies.last().settings.textZoom)

            effects.clear()
            vm.onEvent(BrowserEvent.SetDesktopMode(true))
            advanceUntilIdle()

            val desktopApply = effects.filterIsInstance<BrowserEffect.ApplyWebSettings>().single()
            assertTrue(desktopApply.reload)
            assertTrue(desktopApply.settings.desktopMode)
            assertTrue(desktopApply.settings.isDesktopModeActive)
            assertEquals(CoreWebViewSettings.USER_AGENT_MOBILE, desktopApply.settings.userAgent)
            assertTrue(liteAppRepository.getByKey(key)!!.settings.desktopMode)
            assertEquals(CoreWebViewSettings.USER_AGENT_MOBILE, liteAppRepository.getByKey(key)!!.settings.userAgent)

            effects.clear()
            vm.onEvent(BrowserEvent.SelectSandbox(Sandbox.RED))
            advanceUntilIdle()

            val updatedApp = liteAppRepository.getByKey(key)!!
            assertEquals(Sandbox.RED.suffix, updatedApp.sandbox)
            val pending = liteAppRepository.consumePendingUrl(key)
            assertNotNull(pending)
            assertEquals("https://social.example/home", pending!!.url)
            assertFalse(pending.navigateToSettings)

            val relaunch = effects.filterIsInstance<BrowserEffect.RelaunchInSandbox>().single()
            assertEquals(key, relaunch.launchRequest.liteAppKey)
            assertEquals("https://social.example/home", relaunch.launchRequest.url)
            assertTrue(effects.any { it is BrowserEffect.FinishTask })

            collectJob.cancel()
        }

    @Test
    fun userScriptInstall_nonIncognitoHttpsCompatible_savesAttachesAndMatchesAllThreePhases() =
        runTest(testDispatcher) {
            val key = "app-12345678"
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = key,
                    name = "App",
                    startUrl = "https://app.example/",
                ),
            )

            // Pre-save DOCUMENT_START, DOCUMENT_END, and non-matching scripts on disk.
            userScriptDiskStore.saveScript(
                """
                // ==UserScript==
                // @name Early Hook
                // @match https://app.example/*
                // @run-at document-start
                // @grant none
                // ==/UserScript==
                console.log("start");
                """.trimIndent(),
            ).getOrThrow().let { }
            userScriptDiskStore.saveScript(
                """
                // ==UserScript==
                // @name Dom Hook
                // @match https://app.example/*
                // @run-at document-end
                // @grant none
                // ==/UserScript==
                console.log("end");
                """.trimIndent(),
            ).getOrThrow().let { }
            userScriptDiskStore.saveScript(
                """
                // ==UserScript==
                // @name Other Site Only
                // @match https://other.example/*
                // @run-at document-idle
                // @grant none
                // ==/UserScript==
                console.log("other");
                """.trimIndent(),
            ).getOrThrow().let { }

            val idleScriptUrl = "https://cdn.example/idle-helper.user.js"
            fakeHttpFetcher.bytesResponses[idleScriptUrl] = HttpFetchResult(
                statusCode = 200,
                finalUrl = idleScriptUrl,
                bodyBytes = """
                    // ==UserScript==
                    // @name Idle Helper
                    // @match https://app.example/*
                    // @run-at document-idle
                    // @grant none
                    // ==/UserScript==
                    console.log("idle");
                """.trimIndent().toByteArray(Charsets.UTF_8),
                contentType = "application/javascript",
            )

            val vm = createViewModel()
            val effects = mutableListOf<BrowserEffect>()
            val collectJob = collectEffects(vm, effects)

            vm.initialize(
                BrowserLaunchParams(
                    liteAppKey = key,
                    initialUrl = "https://app.example/dashboard",
                    destination = BrowserDestination.WEB,
                ),
            )
            advanceUntilIdle()

            vm.onSpecialUserScriptUrl(idleScriptUrl)
            assertEquals(BrowserDialogState.InstallUserScript(idleScriptUrl), vm.state.value.activeDialog)

            vm.onEvent(BrowserEvent.ConfirmInstallUserScript(idleScriptUrl))
            advanceUntilIdle()

            val attached = liteAppRepository.getUserScriptsForLiteApp(key)
            assertEquals(listOf(UserScriptRef("Idle Helper.user.js")), attached)

            val updatedScriptsEffect = effects.filterIsInstance<BrowserEffect.UpdateWebUserScripts>().last()
            assertEquals(listOf("Idle Helper.user.js"), updatedScriptsEffect.records.map { it.fileName })

            val matchingNames = vm.state.value.matchingPageScripts.map { it.fileName }.toSet()
            assertEquals(
                setOf("Early Hook.user.js", "Dom Hook.user.js", "Idle Helper.user.js"),
                matchingNames,
            )

            collectJob.cancel()
        }

    @Test
    fun onStart_afterCrossProcessPrefsAndLiteAppMutation_refreshesAndConsumesPendingUrl() =
        runTest(testDispatcher) {
            val key = "work-12345678"
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = key,
                    name = "Work",
                    startUrl = "https://work.example/",
                    themeColorHex = "#112233",
                    settings = CoreWebViewSettings(dayNightMode = DayNightMode.SYSTEM),
                ),
            )
            prefsRepository.setDarkMode(DayNightMode.NIGHT)

            val vm = createViewModel()
            val effects = mutableListOf<BrowserEffect>()
            val collectJob = collectEffects(vm, effects)

            vm.initialize(
                BrowserLaunchParams(
                    liteAppKey = key,
                    initialUrl = "https://work.example/",
                    destination = BrowserDestination.WEB,
                ),
            )
            advanceUntilIdle()
            effects.clear()

            // Simulate cross-process edits made in :main AdminActivity while browser process was backgrounded.
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = key,
                    name = "Work Updated",
                    startUrl = "https://work.example/",
                    themeColorHex = "#445566",
                    settings = CoreWebViewSettings(dayNightMode = DayNightMode.SYSTEM, blockPopups = true),
                ),
            )
            liteAppRepository.insertEndpoint(
                Endpoint(
                    liteAppKey = key,
                    role = EndpointRole.BOOKMARK,
                    url = "https://work.example/inbox",
                    enabled = true,
                    name = "Inbox",
                ),
            )
            prefsRepository.setDarkMode(DayNightMode.DAY)
            prefsRepository.setToolbarPosition(ToolbarPosition.BOTTOM)
            liteAppRepository.putPendingUrl(
                PendingUrlAction(
                    liteAppKey = key,
                    url = "https://work.example/fresh",
                    navigateToSettings = false,
                ),
            )

            vm.onHostStart()
            advanceUntilIdle()

            val refreshed = vm.state.value
            assertEquals("Work Updated", refreshed.liteAppName)
            assertEquals("#445566", refreshed.themeColorHex)
            assertTrue(refreshed.settings.blockPopups)
            assertEquals(ToolbarPosition.BOTTOM, refreshed.toolbarPosition)
            assertEquals(DayNightMode.DAY, refreshed.effectiveDayNightMode)
            assertEquals(listOf("Inbox"), refreshed.bookmarks.map { it.name })
            assertNull(liteAppRepository.consumePendingUrl(key))

            assertTrue(effects.any { it == BrowserEffect.LoadWebUrl(WebViewTarget.MAIN, "https://work.example/fresh") })
            assertTrue(
                effects.any {
                    it is BrowserEffect.ApplyWebSettings &&
                        it.settings.dayNightMode == DayNightMode.DAY &&
                        it.settings.blockPopups
                },
            )

            collectJob.cancel()
        }

    @Test
    fun initialize_coldStartReaderDestination_skipsEagerWebLoadAndSetsReaderRoute() =
        runTest(testDispatcher) {
            val vm = createViewModel()
            val effects = mutableListOf<BrowserEffect>()
            val collectJob = collectEffects(vm, effects)

            vm.initialize(
                BrowserLaunchParams(
                    liteAppKey = null,
                    initialUrl = "https://blog.example/post",
                    destination = BrowserDestination.READER,
                ),
            )
            advanceUntilIdle()

            assertTrue(effects.none { it is BrowserEffect.LoadWebUrl })
            assertEquals(BrowserRoute.Reader("https://blog.example/post"), vm.state.value.currentRoute)
            assertFalse(vm.state.value.main.hasLoadedAnyPage)
            assertTrue(effects.contains(BrowserEffect.NavigateTo(BrowserRoute.Reader("https://blog.example/post"))))

            // Cold Reader root Back -> FinishTask without popping to an unloaded WebView.
            assertTrue(vm.handleBackPressed(isDrawerOpen = false))
            assertTrue(effects.contains(BrowserEffect.FinishTask))

            collectJob.cancel()
        }

    @Test
    fun searchEndpoint_submitQuery_percentEncodesAndLoadsUrl() =
        runTest(testDispatcher) {
            val key = "docs-12345678"
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = key,
                    name = "Docs",
                    startUrl = "https://docs.example/",
                ),
            )
            liteAppRepository.insertEndpoint(
                Endpoint(
                    liteAppKey = key,
                    role = EndpointRole.SEARCH,
                    url = "https://docs.example/search?q=%s",
                    enabled = true,
                    name = "Search Docs",
                ),
            )

            val vm = createViewModel()
            val effects = mutableListOf<BrowserEffect>()
            val collectJob = collectEffects(vm, effects)

            vm.initialize(
                BrowserLaunchParams(
                    liteAppKey = key,
                    initialUrl = "https://docs.example/",
                    destination = BrowserDestination.WEB,
                ),
            )
            advanceUntilIdle()
            effects.clear()

            vm.onEvent(BrowserEvent.OpenSearchPrompt)
            assertTrue(vm.state.value.activeDialog is BrowserDialogState.SearchEndpoint)

            vm.onEvent(BrowserEvent.SubmitSearchQuery("hello world & c++"))
            advanceUntilIdle()
            assertNull(vm.state.value.activeDialog)
            assertEquals(
                listOf(
                    BrowserEffect.LoadWebUrl(
                        WebViewTarget.MAIN,
                        "https://docs.example/search?q=hello%20world%20%26%20c%2B%2B",
                    ),
                ),
                effects.filterIsInstance<BrowserEffect.LoadWebUrl>(),
            )

            collectJob.cancel()
        }

    @Test
    fun quickSettingsAndPermissions_outOfOrderDispatch_convergesMonotonicallyInDb() =
        runTest(testDispatcher) {
            val key = "slider-12345678"
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = key,
                    name = "Slider App",
                    startUrl = "https://slider.example/",
                    settings = CoreWebViewSettings(textZoom = 100, frameless = false, blockPopups = true),
                    permissions = Permissions(location = PermissionState.UNKNOWN),
                ),
            )

            val outOfOrderIo = OutOfOrderIoDispatcher(testDispatcher)
            val vm = createViewModel(ioDispatcher = outOfOrderIo)
            val effects = mutableListOf<BrowserEffect>()
            val collectJob = collectEffects(vm, effects)

            vm.initialize(
                BrowserLaunchParams(
                    liteAppKey = key,
                    initialUrl = "https://slider.example/",
                    destination = BrowserDestination.WEB,
                ),
            )
            advanceUntilIdle()

            // Hold IO dispatches and flush them in reverse (LIFO) order so unserialized
            // per-event launches would finish oldest-last and clobber the final state.
            outOfOrderIo.reverseQueuedBlocks = true

            for (zoom in listOf(100, 110, 120, 130, 140, 150, 160, 170, 180, 190)) {
                vm.onEvent(BrowserEvent.SetTextZoom(zoom))
            }
            vm.onEvent(BrowserEvent.SetFrameless(true))
            vm.onEvent(BrowserEvent.SetBlockPopups(false))

            outOfOrderIo.drainLifoUntilIdle { advanceUntilIdle() }

            val persistedAfterSlider = liteAppRepository.getByKey(key)!!
            assertEquals(190, persistedAfterSlider.settings.textZoom)
            assertTrue(persistedAfterSlider.settings.frameless)
            assertFalse(persistedAfterSlider.settings.blockPopups)

            // Rapid toggle immediately followed by onHostStart() must not reload stale DB state.
            vm.onEvent(BrowserEvent.SetTextZoom(195))
            vm.onHostStart()
            outOfOrderIo.drainLifoUntilIdle { advanceUntilIdle() }
            assertEquals(195, vm.state.value.settings.textZoom)
            assertEquals(195, liteAppRepository.getByKey(key)!!.settings.textZoom)

            // Same monotonic convergence for rapid site permission updates.
            val permissionDecisions = mutableListOf<Boolean>()
            vm.onRequestPermission(
                target = WebViewTarget.MAIN,
                category = PermissionCategory.LOCATION,
                resources = arrayOf("https://slider.example"),
                onDecision = { permissionDecisions += it },
            )
            val firstReqId = (vm.state.value.activeDialog as BrowserDialogState.SitePermission).requestId
            vm.onEvent(BrowserEvent.RespondSitePermission(firstReqId, granted = true, remember = true))

            vm.onRequestPermission(
                target = WebViewTarget.MAIN,
                category = PermissionCategory.LOCATION,
                resources = arrayOf("https://slider.example"),
                onDecision = { permissionDecisions += it },
            )
            val secondReqId = (vm.state.value.activeDialog as BrowserDialogState.SitePermission).requestId
            vm.onEvent(BrowserEvent.RespondSitePermission(secondReqId, granted = false, remember = true))

            outOfOrderIo.drainLifoUntilIdle { advanceUntilIdle() }

            assertEquals(listOf(true, false), permissionDecisions)
            assertEquals(PermissionState.DENIED, liteAppRepository.getByKey(key)!!.permissions.location)

            collectJob.cancel()
        }

    @Test
    fun onNewLaunchParams_switchingLiteAppKey_cancelsPendingHandlersClearsCrashAndResetsIncognitoOverride() =
        runTest(testDispatcher) {
            val appA = "incog-app-a1111"
            val appB = "incog-app-b2222"
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = appA,
                    name = "Incognito A",
                    startUrl = "https://a.example/",
                    sandbox = Sandbox.INCOGNITO.suffix,
                    settings = CoreWebViewSettings(textZoom = 100),
                ),
            )
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = appB,
                    name = "Incognito B",
                    startUrl = "https://b.example/",
                    sandbox = Sandbox.INCOGNITO.suffix,
                    settings = CoreWebViewSettings(textZoom = 130),
                ),
            )

            var nowMs = 1_000L
            val incogVm = createViewModel(
                isIncognitoProcess = true,
                processSandbox = Sandbox.INCOGNITO,
                elapsedClock = { nowMs },
            )
            val incogEffects = mutableListOf<BrowserEffect>()
            val incogJob = collectEffects(incogVm, incogEffects)

            incogVm.initialize(
                BrowserLaunchParams(
                    liteAppKey = appA,
                    initialUrl = "https://a.example/",
                    destination = BrowserDestination.WEB,
                ),
            )
            advanceUntilIdle()

            // Set Incognito session override, open popup + renderer crash + exit prompt + pending SSL prompt.
            incogVm.onEvent(BrowserEvent.SetTextZoom(175))
            assertEquals(175, incogVm.state.value.settings.textZoom)

            incogVm.onCreatePopupWindow()
            var staleCrashReloads = 0
            incogVm.onRenderProcessGone(
                target = WebViewTarget.MAIN,
                didCrash = true,
                failingUrl = "https://a.example/",
                reloadAction = { staleCrashReloads++ },
            )

            val sslActions = mutableListOf<SslErrorAction>()
            incogVm.onSslError(WebViewTarget.MAIN, sampleSslInfo()) { sslActions += it }
            assertTrue(incogVm.state.value.activeDialog is BrowserDialogState.SslWarning)

            incogEffects.clear()
            incogVm.onNewLaunchParams(
                BrowserLaunchParams(
                    liteAppKey = appB,
                    initialUrl = "https://b.example/",
                    destination = BrowserDestination.WEB,
                ),
            )
            advanceUntilIdle()

            assertEquals(listOf(SslErrorAction.Cancel), sslActions)
            assertTrue(incogEffects.contains(BrowserEffect.ClosePopupWindow))
            assertNull(incogVm.state.value.activeDialog)
            assertNull(incogVm.state.value.popup)
            assertNull(incogVm.state.value.main.rendererCrash)
            assertEquals(appB, incogVm.state.value.liteAppKey)
            assertEquals(130, incogVm.state.value.settings.textZoom)

            // Old crash reload closure was dropped on switch.
            incogVm.onEvent(BrowserEvent.ReloadCrashedRenderer)
            assertEquals(0, staleCrashReloads)

            // Verify Incognito session override flag was reset: external DB edit on appB refreshes on onHostStart().
            liteAppRepository.updateSettings(appB, CoreWebViewSettings(textZoom = 155))
            incogVm.onHostStart()
            advanceUntilIdle()
            assertEquals(155, incogVm.state.value.settings.textZoom)
            incogJob.cancel()

            // Verify pending HTTP Auth, Site Permission, and ExitConfirm timer reset on Lite-App switch.
            val appC = "std-app-c3333"
            val appD = "std-app-d4444"
            liteAppRepository.upsertLiteApp(
                LiteApp(key = appC, name = "Std C", startUrl = "https://c.example/"),
            )
            liteAppRepository.upsertLiteApp(
                LiteApp(key = appD, name = "Std D", startUrl = "https://d.example/"),
            )
            val stdVm = createViewModel(elapsedClock = { nowMs })
            val stdEffects = mutableListOf<BrowserEffect>()
            val stdJob = collectEffects(stdVm, stdEffects)
            stdVm.initialize(
                BrowserLaunchParams(
                    liteAppKey = appC,
                    initialUrl = "https://c.example/",
                    destination = BrowserDestination.WEB,
                ),
            )
            advanceUntilIdle()

            var authCancelled = 0
            stdVm.onHttpAuthRequest(
                target = WebViewTarget.MAIN,
                challenge = HttpAuthChallenge("c.example", "Realm"),
                proceed = { _, _ -> },
                cancel = { authCancelled++ },
            )
            stdVm.onNewLaunchParams(
                BrowserLaunchParams(
                    liteAppKey = appD,
                    initialUrl = "https://d.example/",
                    destination = BrowserDestination.WEB,
                ),
            )
            advanceUntilIdle()
            assertEquals(1, authCancelled)

            val permDecisions = mutableListOf<Boolean>()
            stdVm.onRequestPermission(
                target = WebViewTarget.MAIN,
                category = PermissionCategory.FILES,
                resources = arrayOf("https://d.example"),
                onDecision = { permDecisions += it },
            )
            stdVm.onNewLaunchParams(
                BrowserLaunchParams(
                    liteAppKey = appC,
                    initialUrl = "https://c.example/",
                    destination = BrowserDestination.WEB,
                ),
            )
            advanceUntilIdle()
            assertEquals(listOf(false), permDecisions)

            // Trigger ExitConfirm on appC at nowMs = 1_000L, switch to appD, and back-press within 3s.
            nowMs = 1_000L
            assertTrue(stdVm.handleBackPressed(isDrawerOpen = false))
            assertTrue(stdVm.state.value.activeDialog is BrowserDialogState.ExitConfirm)
            stdEffects.clear()
            stdVm.onNewLaunchParams(
                BrowserLaunchParams(
                    liteAppKey = appD,
                    initialUrl = "https://d.example/",
                    destination = BrowserDestination.WEB,
                ),
            )
            advanceUntilIdle()
            assertNull(stdVm.state.value.activeDialog)
            nowMs = 1_500L
            assertTrue(stdVm.handleBackPressed(isDrawerOpen = false))
            assertTrue(stdVm.state.value.activeDialog is BrowserDialogState.ExitConfirm)
            assertTrue(stdEffects.none { it is BrowserEffect.FinishTask })
            stdJob.cancel()
        }

    @Test
    fun onRenderProcessGone_didCrashTrue_resetsHistorySoBackRecoversAndPageStartedClearsPopupReload() =
        runTest(testDispatcher) {
            val vm = createViewModel()
            val effects = mutableListOf<BrowserEffect>()
            val collectJob = collectEffects(vm, effects)

            vm.initialize(
                BrowserLaunchParams(
                    liteAppKey = null,
                    initialUrl = "https://app.example/page1",
                    destination = BrowserDestination.WEB,
                ),
            )
            advanceUntilIdle()

            // Navigate to page 2 in main with back/forward history, then crash main renderer.
            vm.onPageFinished(
                target = WebViewTarget.MAIN,
                url = "https://app.example/page2",
                title = "Page 2",
                canGoBack = true,
                canGoForward = true,
            )
            effects.clear()

            vm.onRenderProcessGone(
                target = WebViewTarget.MAIN,
                didCrash = true,
                failingUrl = "https://app.example/page2",
                reloadAction = {},
            )

            assertFalse(vm.state.value.main.canGoBack)
            assertFalse(vm.state.value.main.canGoForward)
            assertFalse(vm.state.value.displayedCanGoBack)
            assertFalse(vm.state.value.displayedCanGoForward)

            // Back must reach Tier #8 ExitConfirm rather than trapping in Tier #7 WebGoBack no-op.
            assertTrue(vm.handleBackPressed(isDrawerOpen = false))
            assertTrue(vm.state.value.activeDialog is BrowserDialogState.ExitConfirm)
            assertTrue(effects.none { it is BrowserEffect.WebGoBack })
            vm.onEvent(BrowserEvent.DismissDialog)

            // Open popup with history, crash popup renderer, verify Tier #6 ClosePopupWindow & onPageStarted cleanup.
            vm.onCreatePopupWindow()
            vm.onPageFinished(
                target = WebViewTarget.POPUP,
                url = "https://popup.example/step2",
                title = "Popup Step 2",
                canGoBack = true,
                canGoForward = true,
            )
            var stalePopupReloads = 0
            vm.onRenderProcessGone(
                target = WebViewTarget.POPUP,
                didCrash = true,
                failingUrl = "https://popup.example/step2",
                reloadAction = { stalePopupReloads++ },
            )

            assertFalse(vm.state.value.popup!!.canGoBack)
            assertFalse(vm.state.value.popup!!.canGoForward)

            // Fresh popup navigation clears retained popup crash reload closure.
            vm.onPageStarted(WebViewTarget.POPUP, "https://popup.example/recovered", canGoBack = false, canGoForward = false)
            vm.onEvent(BrowserEvent.ReloadCrashedRenderer)
            assertEquals(0, stalePopupReloads)

            // Crash popup again and press hardware Back -> must close popup (Tier #6) instead of WebGoBack(POPUP).
            vm.onPageFinished(
                target = WebViewTarget.POPUP,
                url = "https://popup.example/step3",
                title = "Popup Step 3",
                canGoBack = true,
                canGoForward = false,
            )
            vm.onRenderProcessGone(
                target = WebViewTarget.POPUP,
                didCrash = true,
                failingUrl = "https://popup.example/step3",
                reloadAction = {},
            )
            effects.clear()
            assertTrue(vm.handleBackPressed(isDrawerOpen = false))
            assertNull(vm.state.value.popup)
            assertTrue(effects.contains(BrowserEffect.ClosePopupWindow))
            assertTrue(effects.none { it is BrowserEffect.WebGoBack })

            collectJob.cancel()
        }

    @Test
    fun onNewLaunchParams_switchingLiteAppKeyFromReaderToSavedAndUnsaved_clearsNavBackStackAndUserScripts() =
        runTest(testDispatcher) {
            val appA = "reader-app-a1111"
            val appB = "web-app-b2222"
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = appA,
                    name = "Reader App A",
                    startUrl = "https://a.example/",
                ),
            )
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = appB,
                    name = "Web App B",
                    startUrl = "https://b.example/",
                ),
            )
            val savedScript = userScriptDiskStore.saveScript(
                """
                // ==UserScript==
                // @name App A Helper
                // @match https://a.example/*
                // @run-at document-end
                // @grant none
                // ==/UserScript==
                console.log("a");
                """.trimIndent(),
            ).getOrThrow()
            liteAppRepository.addUserScriptToLiteApp(appA, UserScriptRef(savedScript.fileName))

            val vm = createViewModel()
            val effects = mutableListOf<BrowserEffect>()
            val collectJob = collectEffects(vm, effects)

            vm.initialize(
                BrowserLaunchParams(
                    liteAppKey = appA,
                    initialUrl = "https://a.example/post",
                    destination = BrowserDestination.WEB,
                ),
            )
            advanceUntilIdle()
            assertEquals(
                listOf(savedScript.fileName),
                effects.filterIsInstance<BrowserEffect.UpdateWebUserScripts>().last().records.map { it.fileName },
            )

            // Navigate to Reader while on appA.
            vm.onEvent(BrowserEvent.OpenReaderMode)
            assertTrue(vm.state.value.currentRoute is BrowserRoute.Reader)

            // Switch to appB (Web) -> must pop NavHost back to Web route before loading appB.
            effects.clear()
            vm.onNewLaunchParams(
                BrowserLaunchParams(
                    liteAppKey = appB,
                    initialUrl = "https://b.example/",
                    destination = BrowserDestination.WEB,
                ),
            )
            advanceUntilIdle()

            assertEquals(BrowserRoute.Web, vm.state.value.currentRoute)
            assertTrue(effects.contains(BrowserEffect.PopToWebRoute))
            assertEquals(
                emptyList<String>(),
                effects.filterIsInstance<BrowserEffect.UpdateWebUserScripts>().last().records.map { it.fileName },
            )

            // Switch from appB while on MainSettings -> appA in Reader: must emit PopToWebRoute BEFORE NavigateTo(Reader).
            vm.onEvent(BrowserEvent.OpenLiteAppSettings)
            advanceUntilIdle()
            assertEquals(BrowserRoute.MainSettings, vm.state.value.currentRoute)
            effects.clear()
            vm.onNewLaunchParams(
                BrowserLaunchParams(
                    liteAppKey = appA,
                    initialUrl = "https://a.example/post-2",
                    destination = BrowserDestination.READER,
                ),
            )
            advanceUntilIdle()
            assertTrue(vm.state.value.currentRoute is BrowserRoute.Reader)
            val popIdx = effects.indexOf(BrowserEffect.PopToWebRoute)
            val navIdx = effects.indexOfFirst { it is BrowserEffect.NavigateTo }
            assertTrue(popIdx >= 0)
            assertTrue(navIdx > popIdx)

            effects.clear()
            vm.onNewLaunchParams(
                BrowserLaunchParams(
                    liteAppKey = "unsaved-key-9999",
                    initialUrl = "https://unsaved.example/",
                    destination = BrowserDestination.WEB,
                ),
            )
            advanceUntilIdle()

            assertFalse(vm.state.value.hasSavedLiteApp)
            assertEquals(BrowserRoute.Web, vm.state.value.currentRoute)
            assertTrue(effects.contains(BrowserEffect.PopToWebRoute))
            val lastScriptUpdate = effects.filterIsInstance<BrowserEffect.UpdateWebUserScripts>().lastOrNull()
            assertNotNull(lastScriptUpdate)
            assertTrue(lastScriptUpdate!!.records.isEmpty())

            collectJob.cancel()
        }

    @Test
    fun openReaderLinkInWeb_whenPopupVisible_closesPopupBeforeLoadingMainUrl() =
        runTest(testDispatcher) {
            val vm = createViewModel()
            val effects = mutableListOf<BrowserEffect>()
            val collectJob = collectEffects(vm, effects)

            vm.initialize(
                BrowserLaunchParams(
                    liteAppKey = null,
                    initialUrl = "https://main.example/",
                    destination = BrowserDestination.WEB,
                ),
            )
            advanceUntilIdle()

            vm.onCreatePopupWindow()
            vm.onPageStarted(WebViewTarget.POPUP, "https://popup.example/article", canGoBack = false, canGoForward = false)
            vm.onEvent(BrowserEvent.OpenReaderMode)
            assertTrue(vm.state.value.popupVisible)
            assertTrue(vm.state.value.currentRoute is BrowserRoute.Reader)

            effects.clear()
            vm.onEvent(BrowserEvent.OpenReaderLinkInWeb("https://main.example/next"))

            assertFalse(vm.state.value.popupVisible)
            assertNull(vm.state.value.popup)
            val closeIdx = effects.indexOf(BrowserEffect.ClosePopupWindow)
            val loadIdx = effects.indexOf(BrowserEffect.LoadWebUrl(WebViewTarget.MAIN, "https://main.example/next"))
            assertTrue(closeIdx >= 0)
            assertTrue(loadIdx > closeIdx)
            assertTrue(effects.contains(BrowserEffect.PopNavBackStack))

            collectJob.cancel()
        }

    @Test
    fun onClosePopupWindow_duringPopupHtml5Fullscreen_clearsFullscreenAndEmitsExitEffect() =
        runTest(testDispatcher) {
            val vm = createViewModel()
            val effects = mutableListOf<BrowserEffect>()
            val collectJob = collectEffects(vm, effects)

            vm.initialize(
                BrowserLaunchParams(
                    liteAppKey = null,
                    initialUrl = "https://main.example/",
                    destination = BrowserDestination.WEB,
                ),
            )
            advanceUntilIdle()

            vm.onCreatePopupWindow()
            vm.onShowFullScreen()
            assertTrue(vm.state.value.html5Fullscreen)

            effects.clear()
            vm.onClosePopupWindow()

            assertFalse(vm.state.value.popupVisible)
            assertFalse(vm.state.value.html5Fullscreen)
            assertTrue(effects.contains(BrowserEffect.ExitHtml5FullScreen))
            assertTrue(effects.contains(BrowserEffect.ClosePopupWindow))

            // Main fullscreen must not be cleared by a stray popup hide callback.
            vm.onShowFullScreen(WebViewTarget.MAIN)
            assertTrue(vm.state.value.html5Fullscreen)
            vm.onHideFullScreen(WebViewTarget.POPUP)
            assertTrue(vm.state.value.html5Fullscreen)

            collectJob.cancel()
        }

    @Test
    fun incognitoSavedLiteApp_locksOutLiteAppSettingsAcrossColdLaunchPendingUrlAndQuickSettings() =
        runTest(testDispatcher) {
            val key = "private-settings-1234"
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = key,
                    name = "Private Settings App",
                    startUrl = "https://private.example/",
                    sandbox = Sandbox.INCOGNITO.suffix,
                ),
            )

            val incogVm = createViewModel(
                isIncognitoProcess = true,
                processSandbox = Sandbox.INCOGNITO,
            )
            val incogEffects = mutableListOf<BrowserEffect>()
            val incogJob = collectEffects(incogVm, incogEffects)

            // 1. Cold launch into LITE_APP_SETTINGS stays on Web in :incognito.
            incogVm.initialize(
                BrowserLaunchParams(
                    liteAppKey = key,
                    initialUrl = "https://private.example/",
                    destination = BrowserDestination.LITE_APP_SETTINGS,
                ),
            )
            advanceUntilIdle()

            assertFalse(incogVm.state.value.canPersistSettings)
            assertEquals(BrowserRoute.Web, incogVm.state.value.currentRoute)
            assertTrue(incogEffects.none { it is BrowserEffect.NavigateTo })

            // 2. PendingUrlAction(navigateToSettings = true) stays on Web in :incognito.
            incogEffects.clear()
            liteAppRepository.putPendingUrl(
                PendingUrlAction(
                    liteAppKey = key,
                    url = "https://private.example/next",
                    navigateToSettings = true,
                ),
            )
            incogVm.onHostStart()
            advanceUntilIdle()

            assertEquals(BrowserRoute.Web, incogVm.state.value.currentRoute)
            assertTrue(incogEffects.none { it is BrowserEffect.NavigateTo })
            assertTrue(
                incogEffects.any {
                    it == BrowserEffect.LoadWebUrl(WebViewTarget.MAIN, "https://private.example/next")
                },
            )

            // 3. QuickSettings OpenLiteAppSettings is a no-op in :incognito.
            incogEffects.clear()
            incogVm.onEvent(BrowserEvent.OpenLiteAppSettings)
            advanceUntilIdle()

            assertEquals(BrowserRoute.Web, incogVm.state.value.currentRoute)
            assertTrue(incogEffects.none { it is BrowserEffect.NavigateTo })
            incogJob.cancel()

            // 4. Non-Incognito saved Lite-App awaits pending persistence writes then opens MainSettings.
            val stdKey = "std-settings-5678"
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = stdKey,
                    name = "Std Settings App",
                    startUrl = "https://std.example/",
                    settings = CoreWebViewSettings(textZoom = 100),
                ),
            )
            val outOfOrderIo = OutOfOrderIoDispatcher(testDispatcher)
            val stdVm = createViewModel(ioDispatcher = outOfOrderIo)
            val stdEffects = mutableListOf<BrowserEffect>()
            val stdJob = collectEffects(stdVm, stdEffects)

            stdVm.initialize(
                BrowserLaunchParams(
                    liteAppKey = stdKey,
                    initialUrl = "https://std.example/",
                    destination = BrowserDestination.WEB,
                ),
            )
            advanceUntilIdle()
            stdEffects.clear()

            outOfOrderIo.reverseQueuedBlocks = true
            stdVm.onEvent(BrowserEvent.SetTextZoom(150))
            stdVm.onEvent(BrowserEvent.OpenLiteAppSettings)
            advanceUntilIdle()

            // Still waiting on queued DB write before navigating to MainSettings.
            assertEquals(BrowserRoute.Web, stdVm.state.value.currentRoute)
            assertTrue(stdEffects.none { it is BrowserEffect.NavigateTo })

            outOfOrderIo.drainLifoUntilIdle { advanceUntilIdle() }

            assertEquals(150, liteAppRepository.getByKey(stdKey)!!.settings.textZoom)
            assertEquals(BrowserRoute.MainSettings, stdVm.state.value.currentRoute)
            assertTrue(stdEffects.contains(BrowserEffect.NavigateTo(BrowserRoute.MainSettings)))
            stdJob.cancel()
        }

    @Test
    fun onPageMetadataExtracted_withoutReaderArticle_capturesDiscoveredMetadataAndClearsOnNewPage() =
        runTest(testDispatcher) {
            val vm = createViewModel()
            val effects = mutableListOf<BrowserEffect>()
            val collectJob = collectEffects(vm, effects)

            vm.initialize(
                BrowserLaunchParams(
                    liteAppKey = null,
                    initialUrl = "https://news.example/post",
                    destination = BrowserDestination.WEB,
                ),
            )
            advanceUntilIdle()

            vm.onPageStarted(WebViewTarget.MAIN, "https://news.example/post")
            vm.onPageMetadataExtracted(
                target = WebViewTarget.MAIN,
                event = WebViewPageMetadataEvent(
                    pageUrl = "https://news.example/post",
                    metadata = PageMetadata(
                        title = "Post",
                        description = "Desc",
                        siteName = "News",
                        themeColorHex = "#123456",
                        publishedAt = null,
                        canonicalUrl = "https://news.example/post",
                        faviconUrl = null,
                        rssFeedUrls = listOf("https://news.example/rss.xml", "https://news.example/shared.xml"),
                        atomFeedUrls = listOf("https://news.example/shared.xml", "https://news.example/atom.xml"),
                        manifestUrl = "https://news.example/manifest.webmanifest",
                    ),
                    manifest = WebManifestResult(
                        name = "News",
                        themeColorHex = "#ABCDEF",
                        backgroundColorHex = null,
                        lang = null,
                        display = null,
                        orientation = null,
                        bestIconUrl = "https://news.example/manifest-icon.png",
                    ),
                    article = null,
                ),
            )

            assertFalse(vm.state.value.isReaderArticleReady)
            assertNull(vm.currentReaderReadyArticle())
            assertEquals(
                DiscoveredPageMetadata(
                    pageUrl = "https://news.example/post",
                    faviconUrl = "https://news.example/manifest-icon.png",
                    themeColorHex = "#123456",
                    feedUrls = listOf(
                        "https://news.example/rss.xml",
                        "https://news.example/shared.xml",
                        "https://news.example/atom.xml",
                    ),
                ),
                vm.state.value.discoveredPageMetadata,
            )

            vm.onPageStarted(WebViewTarget.MAIN, "https://other.example")
            assertNull(vm.state.value.discoveredPageMetadata)

            collectJob.cancel()
        }

    @Test
    fun refreshFromPersistence_coalescesReloadToSingleWebReloadUponReturnFromSettings() =
        runTest(testDispatcher) {
            val key = "coalesce-1234"
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = key,
                    name = "Coalesce App",
                    startUrl = "https://coalesce.example/",
                    settings = CoreWebViewSettings(javascript = true, saveData = false),
                ),
            )

            val vm = createViewModel()
            val effects = mutableListOf<BrowserEffect>()
            val collectJob = collectEffects(vm, effects)

            vm.initialize(
                BrowserLaunchParams(
                    liteAppKey = key,
                    initialUrl = "https://coalesce.example/",
                    destination = BrowserDestination.WEB,
                ),
            )
            advanceUntilIdle()

            vm.onEvent(BrowserEvent.OpenLiteAppSettings)
            advanceUntilIdle()
            assertEquals(BrowserRoute.MainSettings, vm.state.value.currentRoute)
            vm.onRouteChanged(BrowserRoute.BehaviorSettings)
            assertEquals(BrowserRoute.BehaviorSettings, vm.state.value.currentRoute)

            // Queue a PendingUrl that must NOT be consumed by refreshFromPersistence.
            liteAppRepository.putPendingUrl(
                PendingUrlAction(
                    liteAppKey = key,
                    url = "https://coalesce.example/queued",
                    navigateToSettings = false,
                ),
            )

            effects.clear()
            val updatedIconBytes = byteArrayOf(
                0x89.toByte(),
                0x50,
                0x4E,
                0x47,
                0x0D,
                0x0A,
                0x1A,
                0x0A,
                0x00,
                0x00,
                0x00,
                0x0D,
            )
            val iconInfo = LiteAppIconStore.writeIconPng(filesDir, key, updatedIconBytes, testDispatcher).getOrThrow()
            liteAppRepository.updateSettings(
                key,
                CoreWebViewSettings(javascript = false, saveData = false),
            )
            vm.refreshFromPersistence(reloadWebView = true)
            advanceUntilIdle()

            assertEquals(iconInfo.file.canonicalPath, vm.state.value.iconFile?.canonicalPath)
            assertEquals(iconInfo.lastModifiedMs, vm.state.value.iconVersion)
            assertTrue(vm.state.value.iconVersion > 0L)

            liteAppRepository.updateSettings(
                key,
                CoreWebViewSettings(javascript = false, saveData = true),
            )
            vm.refreshFromPersistence(reloadWebView = true)
            advanceUntilIdle()

            assertFalse(vm.state.value.settings.javascript)
            assertTrue(vm.state.value.settings.saveData)
            assertTrue(effects.none { it is BrowserEffect.WebReload })

            vm.onRouteChanged(BrowserRoute.MainSettings)
            assertTrue(effects.none { it is BrowserEffect.WebReload })

            vm.onRouteChanged(BrowserRoute.Web)
            val reloadEffects = effects.filterIsInstance<BrowserEffect.WebReload>()
            assertEquals(listOf(BrowserEffect.WebReload(WebViewTarget.MAIN)), reloadEffects)

            val queued = liteAppRepository.consumePendingUrl(key)
            assertNotNull(queued)
            assertEquals("https://coalesce.example/queued", queued!!.url)

            collectJob.cancel()
        }

    @Test
    fun onNewLaunchParams_withNewUrlWhileInNestedSettings_emitsPopToWebRoute() =
        runTest(testDispatcher) {
            val key = "nested-1234"
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = key,
                    name = "Nested App",
                    startUrl = "https://nested.example/",
                ),
            )

            val vm = createViewModel()
            val effects = mutableListOf<BrowserEffect>()
            val collectJob = collectEffects(vm, effects)

            vm.initialize(
                BrowserLaunchParams(
                    liteAppKey = key,
                    initialUrl = "https://nested.example/",
                    destination = BrowserDestination.WEB,
                ),
            )
            advanceUntilIdle()

            vm.onEvent(BrowserEvent.OpenLiteAppSettings)
            advanceUntilIdle()
            vm.onRouteChanged(BrowserRoute.ThemeSettings)
            assertEquals(BrowserRoute.ThemeSettings, vm.state.value.currentRoute)

            effects.clear()
            vm.onNewLaunchParams(
                BrowserLaunchParams(
                    liteAppKey = key,
                    initialUrl = "https://next.example",
                    destination = BrowserDestination.WEB,
                ),
            )
            advanceUntilIdle()

            assertEquals(BrowserRoute.Web, vm.state.value.currentRoute)
            val popIdx = effects.indexOf(BrowserEffect.PopToWebRoute)
            val loadIdx = effects.indexOf(BrowserEffect.LoadWebUrl(WebViewTarget.MAIN, "https://next.example"))
            assertTrue(popIdx >= 0)
            assertTrue(loadIdx > popIdx)

            collectJob.cancel()
        }

    @Test
    fun openLiteAppSettings_doubleTap_emitsSingleNavigateToMainSettings() = runTest(testDispatcher) {
        val key = "settings-double-tap"
        liteAppRepository.upsertLiteApp(
            LiteApp(key = key, name = "Settings Tap", startUrl = "https://tap.example/"),
        )
        val vm = createViewModel()
        val effects = mutableListOf<BrowserEffect>()
        val collectJob = collectEffects(vm, effects)

        vm.initialize(
            BrowserLaunchParams(
                liteAppKey = key,
                initialUrl = "https://tap.example/",
                destination = BrowserDestination.WEB,
            ),
        )
        advanceUntilIdle()
        effects.clear()

        vm.onEvent(BrowserEvent.OpenLiteAppSettings)
        vm.onEvent(BrowserEvent.OpenLiteAppSettings)
        advanceUntilIdle()

        assertEquals(BrowserRoute.MainSettings, vm.state.value.currentRoute)
        assertEquals(
            listOf(BrowserEffect.NavigateTo(BrowserRoute.MainSettings)),
            effects.filterIsInstance<BrowserEffect.NavigateTo>(),
        )

        collectJob.cancel()
    }

    @Test
    fun setDesktopMode_preservesCustomMobileUaOnToggleAndMigratesLegacyDesktopOnDisable() =
        runTest(testDispatcher) {
            val customKey = "custom-ua-app"
            val customMobileUa = "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0) Mobile Safari/604.1"
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = customKey,
                    name = "Custom UA App",
                    startUrl = "https://custom.example/",
                    settings = CoreWebViewSettings(userAgent = customMobileUa, desktopMode = false),
                ),
            )

            val vm = createViewModel()
            val effects = mutableListOf<BrowserEffect>()
            val collectJob = collectEffects(vm, effects)

            vm.initialize(
                BrowserLaunchParams(
                    liteAppKey = customKey,
                    initialUrl = "https://custom.example/",
                    destination = BrowserDestination.WEB,
                ),
            )
            advanceUntilIdle()
            assertFalse(vm.state.value.settings.desktopMode)
            assertFalse(vm.state.value.settings.isDesktopModeActive)
            assertEquals(customMobileUa, vm.state.value.settings.userAgent)
            effects.clear()

            vm.onEvent(BrowserEvent.SetDesktopMode(true))
            advanceUntilIdle()

            val enableApply = effects.filterIsInstance<BrowserEffect.ApplyWebSettings>().single()
            assertTrue(enableApply.reload)
            assertTrue(enableApply.settings.desktopMode)
            assertTrue(enableApply.settings.isDesktopModeActive)
            assertEquals(customMobileUa, enableApply.settings.userAgent)
            val persistedEnabled = liteAppRepository.getByKey(customKey)!!.settings
            assertTrue(persistedEnabled.desktopMode)
            assertEquals(customMobileUa, persistedEnabled.userAgent)

            effects.clear()
            vm.onEvent(BrowserEvent.SetDesktopMode(false))
            advanceUntilIdle()

            val disableApply = effects.filterIsInstance<BrowserEffect.ApplyWebSettings>().single()
            assertTrue(disableApply.reload)
            assertFalse(disableApply.settings.desktopMode)
            assertFalse(disableApply.settings.isDesktopModeActive)
            assertEquals(customMobileUa, disableApply.settings.userAgent)
            val persistedDisabled = liteAppRepository.getByKey(customKey)!!.settings
            assertFalse(persistedDisabled.desktopMode)
            assertEquals(customMobileUa, persistedDisabled.userAgent)

            val legacyKey = "legacy-desktop-app"
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = legacyKey,
                    name = "Legacy Desktop App",
                    startUrl = "https://legacy.example/",
                    settings = CoreWebViewSettings(
                        userAgent = CoreWebViewSettings.USER_AGENT_DESKTOP,
                        desktopMode = false,
                    ),
                ),
            )

            val legacyVm = createViewModel()
            val legacyEffects = mutableListOf<BrowserEffect>()
            val legacyCollectJob = collectEffects(legacyVm, legacyEffects)

            legacyVm.initialize(
                BrowserLaunchParams(
                    liteAppKey = legacyKey,
                    initialUrl = "https://legacy.example/",
                    destination = BrowserDestination.WEB,
                ),
            )
            advanceUntilIdle()
            assertFalse(legacyVm.state.value.settings.desktopMode)
            assertTrue(legacyVm.state.value.settings.isDesktopModeActive)
            assertEquals(CoreWebViewSettings.USER_AGENT_DESKTOP, legacyVm.state.value.settings.userAgent)
            legacyEffects.clear()

            legacyVm.onEvent(BrowserEvent.SetDesktopMode(false))
            advanceUntilIdle()

            val legacyDisableApply = legacyEffects.filterIsInstance<BrowserEffect.ApplyWebSettings>().single()
            assertTrue(legacyDisableApply.reload)
            assertFalse(legacyDisableApply.settings.desktopMode)
            assertFalse(legacyDisableApply.settings.isDesktopModeActive)
            assertEquals(CoreWebViewSettings.USER_AGENT_MOBILE, legacyDisableApply.settings.userAgent)
            val persistedLegacy = liteAppRepository.getByKey(legacyKey)!!.settings
            assertFalse(persistedLegacy.desktopMode)
            assertEquals(CoreWebViewSettings.USER_AGENT_MOBILE, persistedLegacy.userAgent)

            legacyCollectJob.cancel()
            collectJob.cancel()
        }

    @Test
    fun openSandboxPicker_propagatesDisabledColoredSandboxesToUiStateAndDialog() =
        runTest(testDispatcher) {
            val key = "sandbox-disabled-app"
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = key,
                    name = "Work Portal",
                    startUrl = "https://work.example/",
                    sandbox = Sandbox.DEFAULT.suffix,
                ),
            )
            liteAppRepository.upsertSandboxMetadata(
                SandboxMetadata(sandbox = Sandbox.BLUE, label = "Work", enabled = false),
            )
            liteAppRepository.upsertSandboxMetadata(
                SandboxMetadata(sandbox = Sandbox.DEFAULT, label = "Default", enabled = false),
            )
            liteAppRepository.upsertSandboxMetadata(
                SandboxMetadata(sandbox = Sandbox.INCOGNITO, label = "Incognito", enabled = false),
            )

            val vm = createViewModel()
            val effects = mutableListOf<BrowserEffect>()
            val collectJob = collectEffects(vm, effects)

            vm.initialize(
                BrowserLaunchParams(
                    liteAppKey = key,
                    initialUrl = "https://work.example/",
                    destination = BrowserDestination.WEB,
                ),
            )
            advanceUntilIdle()

            assertEquals(setOf(Sandbox.BLUE), vm.state.value.disabledSandboxes)
            assertEquals("Work", vm.state.value.sandboxLabels[Sandbox.BLUE])

            vm.onEvent(BrowserEvent.OpenSandboxPicker)
            val picker = vm.state.value.activeDialog as? BrowserDialogState.SandboxPicker
            assertNotNull(picker)
            assertEquals(setOf(Sandbox.BLUE), picker!!.disabledSandboxes)
            assertEquals("Work", picker.customLabels[Sandbox.BLUE])

            collectJob.cancel()
        }

    @Test
    fun onDownloadCompleted_ephemeralIncognitoSuccess_opensReadyModalAndEmitsContentEffects() =
        runTest(testDispatcher) {
            val vm = createViewModel(isIncognitoProcess = true, processSandbox = Sandbox.INCOGNITO)
            val effects = mutableListOf<BrowserEffect>()
            val collectJob = collectEffects(vm, effects)

            vm.initialize(
                BrowserLaunchParams(
                    liteAppKey = null,
                    initialUrl = "https://private.example/",
                    destination = BrowserDestination.WEB,
                ),
            )
            advanceUntilIdle()
            effects.clear()

            val contentUri = "content://com.galaane.litebox.provider/incognito_downloads/doc.pdf"
            vm.onDownloadCompleted(
                event = DownloadCompletionEvent(
                    scheme = DownloadScheme.HTTPS,
                    filename = "doc.pdf",
                    mimeType = "application/pdf",
                    contentUriString = contentUri,
                    success = true,
                    isEphemeralIncognito = true,
                ),
            )

            assertEquals(
                BrowserDialogState.IncognitoDownloadReady(
                    filename = "doc.pdf",
                    mimeType = "application/pdf",
                    contentUriString = contentUri,
                ),
                vm.state.value.activeDialog,
            )
            assertTrue(effects.none { it is BrowserEffect.ShowToastMessageRes })

            vm.onEvent(BrowserEvent.OpenIncognitoDownload(contentUri, "application/pdf"))
            vm.onEvent(BrowserEvent.ShareIncognitoDownload(contentUri, "application/pdf", "doc.pdf"))
            assertEquals(
                BrowserEffect.OpenContentUri(contentUri, "application/pdf"),
                effects.filterIsInstance<BrowserEffect.OpenContentUri>().single(),
            )
            assertEquals(
                BrowserEffect.ShareContentUri(contentUri, "application/pdf", "doc.pdf"),
                effects.filterIsInstance<BrowserEffect.ShareContentUri>().single(),
            )

            vm.onEvent(BrowserEvent.DismissDialog)
            assertNull(vm.state.value.activeDialog)
            effects.clear()

            // Failed ephemeral download falls back to toast and does not open modal.
            vm.onDownloadCompleted(
                event = DownloadCompletionEvent(
                    scheme = DownloadScheme.HTTPS,
                    filename = "broken.pdf",
                    mimeType = "application/pdf",
                    contentUriString = null,
                    success = false,
                    errorMessage = "Too large",
                    isEphemeralIncognito = true,
                ),
            )
            assertNull(vm.state.value.activeDialog)
            assertEquals(
                BrowserEffect.ShowToastMessageRes(BrowserToastKey.DOWNLOAD_FAILED, "broken.pdf"),
                effects.filterIsInstance<BrowserEffect.ShowToastMessageRes>().single(),
            )

            effects.clear()
            // Non-ephemeral download continues emitting DOWNLOAD_COMPLETED toast without modal.
            vm.onDownloadCompleted(
                event = DownloadCompletionEvent(
                    scheme = DownloadScheme.HTTPS,
                    filename = "regular.pdf",
                    mimeType = "application/pdf",
                    contentUriString = "content://downloads/public_downloads/1",
                    success = true,
                    isEphemeralIncognito = false,
                ),
            )
            assertNull(vm.state.value.activeDialog)
            assertEquals(
                BrowserEffect.ShowToastMessageRes(BrowserToastKey.DOWNLOAD_COMPLETED, "regular.pdf"),
                effects.filterIsInstance<BrowserEffect.ShowToastMessageRes>().single(),
            )

            collectJob.cancel()
        }

    @Test
    fun containCurrentSite_matchingLiteAppUpdatesRuleAndLiteAppSandboxAndRelaunches() =
        runTest(testDispatcher) {
            val key = "bank-app"
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = key,
                    name = "Bank",
                    startUrl = "https://bank.example/home",
                    sandbox = Sandbox.DEFAULT.suffix,
                ),
            )
            val customProfile = sandboxPolicyRepository.createCustomProfile("Banking", "#1E88E5")
            val targetSandboxId = SandboxId.CustomProfile(customProfile.profileId)

            val vm = createViewModel(sandboxPolicyRepository = sandboxPolicyRepository)
            val effects = mutableListOf<BrowserEffect>()
            val collectJob = collectEffects(vm, effects)

            vm.initialize(
                BrowserLaunchParams(
                    liteAppKey = key,
                    initialUrl = "https://portal.bank.example/login",
                    destination = BrowserDestination.WEB,
                    launchedExplicitlyByKey = true,
                ),
            )
            advanceUntilIdle()
            effects.clear()

            vm.onEvent(BrowserEvent.RequestContainCurrentSite)
            val prompt = vm.state.value.activeDialog as BrowserDialogState.ContainSitePrompt
            assertEquals("portal.bank.example", prompt.hostPattern)
            assertEquals(SandboxId.BuiltIn(Sandbox.DEFAULT), prompt.currentSandboxId)
            assertTrue(prompt.canContainLiteAppTogether)

            vm.onEvent(
                BrowserEvent.ConfirmContainCurrentSite(
                    hostPattern = "bank.example",
                    targetSandboxId = targetSandboxId,
                ),
            )
            advanceUntilIdle()

            assertNull(vm.state.value.activeDialog)
            val persistedApp = liteAppRepository.getByKey(key)!!
            assertEquals(customProfile.profileId, persistedApp.sandbox)
            val relaunch = effects.filterIsInstance<BrowserEffect.RelaunchInSandbox>().single()
            assertEquals(key, relaunch.launchRequest.liteAppKey)
            assertEquals(customProfile.profileId, relaunch.launchRequest.sandboxIdOverride)
            assertTrue(BrowserEffect.FinishTask in effects)
            assertTrue(
                effects.any {
                    it == BrowserEffect.ShowToastMessageRes(BrowserToastKey.SITE_CONTAINED, "bank.example")
                },
            )

            collectJob.cancel()
        }

    @Test
    fun containCurrentSite_unrelatedSiteCreatesRuleWithoutMutatingLiteAppSandbox() =
        runTest(testDispatcher) {
            val key = "news-app"
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = key,
                    name = "News",
                    startUrl = "https://news.example/",
                    sandbox = Sandbox.BLUE.suffix,
                ),
            )
            val vm = createViewModel(
                processSandbox = Sandbox.BLUE,
                sandboxPolicyRepository = sandboxPolicyRepository,
            )
            val effects = mutableListOf<BrowserEffect>()
            val collectJob = collectEffects(vm, effects)

            vm.initialize(
                BrowserLaunchParams(
                    liteAppKey = key,
                    initialUrl = "https://accounts.other.example/oauth",
                    destination = BrowserDestination.WEB,
                ),
            )
            advanceUntilIdle()
            effects.clear()

            vm.onEvent(BrowserEvent.RequestContainCurrentSite)
            val prompt = vm.state.value.activeDialog as BrowserDialogState.ContainSitePrompt
            assertEquals("accounts.other.example", prompt.hostPattern)
            assertFalse(prompt.canContainLiteAppTogether)

            vm.onEvent(
                BrowserEvent.ConfirmContainCurrentSite(
                    hostPattern = "accounts.other.example",
                    targetSandboxId = SandboxId.BuiltIn(Sandbox.RED),
                ),
            )
            advanceUntilIdle()

            assertEquals(Sandbox.BLUE.suffix, liteAppRepository.getByKey(key)!!.sandbox)
            assertTrue(effects.none { it is BrowserEffect.RelaunchInSandbox })
            assertTrue(effects.none { it is BrowserEffect.FinishTask })
            assertTrue(
                effects.any {
                    it == BrowserEffect.ShowToastMessageRes(
                        BrowserToastKey.SITE_CONTAINED,
                        "accounts.other.example",
                    )
                },
            )

            collectJob.cancel()
        }

    @Test
    fun wipeLockBlockedAndPolicyActions_emitExpectedEffectsAndStateTransitions() =
        runTest(testDispatcher) {
            sandboxPolicyRepository.upsertPolicy(
                SandboxPolicy(
                    sandboxId = SandboxId.BuiltIn(Sandbox.RED),
                    ephemeral = true,
                    requireAuth = true,
                ),
            )
            val vm = createViewModel(
                processSandbox = Sandbox.RED,
                sandboxPolicyRepository = sandboxPolicyRepository,
            )
            val effects = mutableListOf<BrowserEffect>()
            val collectJob = collectEffects(vm, effects)

            vm.initialize(
                BrowserLaunchParams(
                    liteAppKey = null,
                    initialUrl = "https://red.example/",
                    destination = BrowserDestination.WEB,
                    multiProfileFallbackNotice = true,
                ),
            )
            advanceUntilIdle()

            assertTrue(vm.state.value.isSandboxLocked)
            assertTrue(
                effects.any {
                    it == BrowserEffect.ShowToastMessageRes(BrowserToastKey.MULTI_PROFILE_UNSUPPORTED_INCOGNITO)
                },
            )
            effects.clear()

            vm.onEvent(BrowserEvent.RequestUnlockSandbox)
            assertTrue(BrowserEffect.TriggerBiometricUnlock in effects)
            vm.onBiometricUnlockSucceeded()
            assertFalse(vm.state.value.isSandboxLocked)

            vm.onBiometricHardwareUnavailable()
            assertTrue(vm.state.value.isBiometricHardwareUnavailable)
            effects.clear()
            vm.onEvent(BrowserEvent.RequestUnlockSandbox)
            assertFalse(BrowserEffect.TriggerBiometricUnlock in effects)

            vm.onBiometricHardwareAvailable()
            assertFalse(vm.state.value.isBiometricHardwareUnavailable)
            effects.clear()
            vm.onEvent(BrowserEvent.RequestUnlockSandbox)
            assertTrue(BrowserEffect.TriggerBiometricUnlock in effects)
            effects.clear()

            vm.onEvent(BrowserEvent.LockSandboxNow)
            assertTrue(vm.state.value.isSandboxLocked)
            assertTrue(BrowserEffect.CloseDrawers in effects)

            effects.clear()
            vm.onEvent(BrowserEvent.WipeEphemeralSessionNow)
            assertTrue(BrowserEffect.WipeActiveEphemeralSession in effects)
            assertTrue(
                effects.any { it == BrowserEffect.ShowToastMessageRes(BrowserToastKey.SESSION_WIPED) },
            )

            effects.clear()
            vm.onPageBlocked(
                target = WebViewTarget.MAIN,
                url = "https://blocked.example/out",
                reason = PageBlockReason.DOMAIN_CONTAINMENT,
            )
            vm.onEvent(BrowserEvent.OpenBlockedUrlInIncognito)
            assertTrue(
                BrowserEffect.RelaunchUrlInIncognito("https://blocked.example/out") in effects,
            )

            effects.clear()
            vm.onEvent(BrowserEvent.OpenSandboxPolicySettings)
            assertTrue(
                BrowserEffect.OpenAdminSandboxPolicy(SandboxId.BuiltIn(Sandbox.RED).routeKey) in effects,
            )

            collectJob.cancel()
        }

    @Test
    fun customProfileDeletedFallsBackToDefaultAndUnsupportedMultiProfileFailsClosedToIncognito() =
        runTest(testDispatcher) {
            val deletedKey = "deleted-profile-app"
            val deletedProfileId = SandboxId.CustomProfile("profile.deleted")
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = deletedKey,
                    name = "Deleted Profile App",
                    startUrl = "https://deleted.example/",
                    sandbox = deletedProfileId.storageKey,
                ),
            )

            val deletedVm = createViewModel(sandboxPolicyRepository = sandboxPolicyRepository)
            val deletedEffects = mutableListOf<BrowserEffect>()
            val deletedJob = collectEffects(deletedVm, deletedEffects)

            deletedVm.initialize(
                BrowserLaunchParams(
                    liteAppKey = deletedKey,
                    initialUrl = "https://deleted.example/",
                    destination = BrowserDestination.WEB,
                ),
            )
            advanceUntilIdle()

            assertEquals(SandboxId.BuiltIn(Sandbox.DEFAULT), deletedVm.state.value.sandboxId)
            assertEquals(Sandbox.DEFAULT, deletedVm.state.value.sandbox)
            assertNull(deletedVm.state.value.customSandboxProfile)
            assertTrue(deletedEffects.none { it is BrowserEffect.RerouteToIncognitoAndFinish })
            deletedJob.cancel()

            // Valid CustomProfile when supportsMultiProfileFn = { false } -> reroutes to Incognito & finishes without WebView init.
            val workProfile = sandboxPolicyRepository.createCustomProfile("Work", "#1E88E5")
            val validProfileId = SandboxId.CustomProfile(workProfile.profileId)
            val workKey = "work-profile-app"
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = workKey,
                    name = "Work Profile App",
                    startUrl = "https://work.example/",
                    sandbox = validProfileId.storageKey,
                ),
            )

            val rerouteVm = createViewModel(
                sandboxPolicyRepository = sandboxPolicyRepository,
                supportsMultiProfileFn = { false },
            )
            val rerouteEffects = mutableListOf<BrowserEffect>()
            val rerouteJob = collectEffects(rerouteVm, rerouteEffects)

            rerouteVm.initialize(
                BrowserLaunchParams(
                    liteAppKey = workKey,
                    initialUrl = "https://work.example/dashboard",
                    destination = BrowserDestination.WEB,
                ),
            )
            advanceUntilIdle()

            assertEquals(SandboxId.BuiltIn(Sandbox.INCOGNITO), rerouteVm.state.value.sandboxId)
            assertNull(rerouteVm.state.value.customSandboxProfile)
            assertEquals(
                listOf(BrowserEffect.RerouteToIncognitoAndFinish("https://work.example/dashboard")),
                rerouteEffects.filterIsInstance<BrowserEffect.RerouteToIncognitoAndFinish>(),
            )
            assertTrue(rerouteEffects.none { it is BrowserEffect.ApplyWebSettings })
            assertTrue(rerouteEffects.none { it is BrowserEffect.LoadWebUrl })
            rerouteJob.cancel()
        }

    @Test
    fun hostStartWithNeedsWebRestoreReloadsActiveUrlAndClearsStalePopup() =
        runTest(testDispatcher) {
            val vm = createViewModel(sandboxPolicyRepository = sandboxPolicyRepository)
            val effects = mutableListOf<BrowserEffect>()
            val collectJob = collectEffects(vm, effects)

            val launchParams = BrowserLaunchParams(
                liteAppKey = null,
                initialUrl = "https://a.example/",
                destination = BrowserDestination.WEB,
            )
            vm.initialize(launchParams)
            advanceUntilIdle()

            vm.onPageStarted(WebViewTarget.MAIN, "https://b.example/", canGoBack = true, canGoForward = false)
            vm.onPageFinished(WebViewTarget.MAIN, "https://b.example/", "Page B", canGoBack = true, canGoForward = false)
            vm.onCreatePopupWindow()
            assertTrue(vm.state.value.popupVisible)
            effects.clear()

            // Simulate Activity recreation: initialize(...) is a no-op, onHostStart(needsWebRestore = true) reloads active URL and clears popup.
            vm.initialize(launchParams)
            vm.onHostStart(needsWebRestore = true)
            advanceUntilIdle()

            assertFalse(vm.state.value.popupVisible)
            assertNull(vm.state.value.popup)
            assertEquals(
                listOf(BrowserEffect.LoadWebUrl(WebViewTarget.MAIN, "https://b.example/")),
                effects.filterIsInstance<BrowserEffect.LoadWebUrl>(),
            )

            collectJob.cancel()
        }

    @Test
    fun onHostStartLocksWindowWhenRequireAuthEnabledOrTightenedExternally() =
        runTest(testDispatcher) {
            val redId = SandboxId.BuiltIn(Sandbox.RED)
            sandboxPolicyRepository.upsertPolicy(
                SandboxPolicy(
                    sandboxId = redId,
                    requireAuth = false,
                    authTimeout = SandboxAuthTimeout.FIVE_MINUTES,
                ),
            )
            var isSessionUnlocked = false
            val vm = createViewModel(
                processSandbox = Sandbox.RED,
                sandboxPolicyRepository = sandboxPolicyRepository,
                evaluateForegroundUnlockFn = { _, requireAuth, _ ->
                    !requireAuth || isSessionUnlocked
                },
            )
            val effects = mutableListOf<BrowserEffect>()
            val collectJob = collectEffects(vm, effects)

            vm.initialize(
                BrowserLaunchParams(
                    liteAppKey = null,
                    initialUrl = "https://red.example/",
                    destination = BrowserDestination.WEB,
                ),
            )
            advanceUntilIdle()
            assertFalse(vm.state.value.isSandboxLocked)

            // Admin enables requireAuth = true externally while browser process was backgrounded.
            sandboxPolicyRepository.upsertPolicy(
                SandboxPolicy(
                    sandboxId = redId,
                    requireAuth = true,
                    authTimeout = SandboxAuthTimeout.IMMEDIATE,
                ),
            )

            vm.onHostStart()
            advanceUntilIdle()

            assertTrue(vm.state.value.sandboxPolicy.requireAuth)
            assertTrue(vm.state.value.isSandboxLocked)

            // Also verify tightening authTimeout when already unlocked re-evaluates against foreground unlock check.
            isSessionUnlocked = true
            vm.onBiometricUnlockSucceeded()
            assertFalse(vm.state.value.isSandboxLocked)
            isSessionUnlocked = false
            sandboxPolicyRepository.upsertPolicy(
                SandboxPolicy(
                    sandboxId = redId,
                    requireAuth = true,
                    authTimeout = SandboxAuthTimeout.ONE_MINUTE,
                ),
            )
            vm.refreshFromPersistence(reloadWebView = false)
            advanceUntilIdle()
            assertTrue(vm.state.value.isSandboxLocked)

            collectJob.cancel()
        }

    @Test
    fun initialize_ipv6StartUrl_setsUnbracketedPrimaryHostEtldPlusOne() = runTest(testDispatcher) {
        val key = "ipv6-local-1234"
        liteAppRepository.upsertLiteApp(
            LiteApp(
                key = key,
                name = "IPv6 Local",
                startUrl = "http://[::1]:8080/",
            ),
        )
        val vm = BrowserViewModel(
            liteAppRepository = liteAppRepository,
            prefsRepository = prefsRepository,
            userScriptDiskStore = userScriptDiskStore,
            httpFetcher = fakeHttpFetcher,
            filesDir = filesDir,
            isIncognitoProcess = false,
            processSandbox = Sandbox.DEFAULT,
            effectiveTldPlusOneFn = { null },
            selectMatchingScriptIndicesFn = { descriptors, pageUrl, runAt ->
                selectMatchingScriptIndices(descriptors, pageUrl, runAt).map { it.toInt() }
            },
            ioDispatcher = testDispatcher,
            defaultDispatcher = testDispatcher,
        )

        vm.initialize(
            BrowserLaunchParams(
                liteAppKey = key,
                initialUrl = null,
                destination = BrowserDestination.WEB,
            ),
        )
        advanceUntilIdle()

        assertEquals("::1", vm.state.value.primaryHostEtldPlusOne)
    }

    @Test
    fun onHostResumeWithoutStart_consumesPendingUrlAndSettingsWithoutEvaluatingLock() = runTest(testDispatcher) {
        val key = "app-resume-1"
        val redId = SandboxId.BuiltIn(Sandbox.RED)
        liteAppRepository.upsertLiteApp(
            LiteApp(
                key = key,
                name = "Resume App",
                startUrl = "https://example.com/",
                sandbox = Sandbox.RED.suffix,
            ),
        )
        sandboxPolicyRepository.upsertPolicy(
            SandboxPolicy(
                sandboxId = redId,
                requireAuth = true,
                authTimeout = SandboxAuthTimeout.IMMEDIATE,
            ),
        )
        var lockEvalCalls = 0
        val vm = createViewModel(
            processSandbox = Sandbox.RED,
            sandboxPolicyRepository = sandboxPolicyRepository,
            evaluateForegroundUnlockFn = { _, requireAuth, _ ->
                lockEvalCalls++
                !requireAuth
            },
        )
        val effects = mutableListOf<BrowserEffect>()
        val collectJob = collectEffects(vm, effects)

        vm.initialize(
            BrowserLaunchParams(
                liteAppKey = key,
                initialUrl = "https://example.com/",
                destination = BrowserDestination.WEB,
            ),
        )
        advanceUntilIdle()
        assertTrue(vm.state.value.isSandboxLocked)

        vm.onBiometricUnlockSucceeded()
        assertFalse(vm.state.value.isSandboxLocked)
        val evalCallsAfterInit = lockEvalCalls
        effects.clear()

        // 1. Translucent overlay dismissed (onResume without onStart): consumes URL PendingUrlAction without lock eval.
        liteAppRepository.putPendingUrl(
            PendingUrlAction(
                liteAppKey = key,
                url = "https://example.com/from-overlay",
                navigateToSettings = false,
            ),
        )
        vm.onHostResumeWithoutStart()
        advanceUntilIdle()

        assertEquals(evalCallsAfterInit, lockEvalCalls)
        assertFalse(vm.state.value.isSandboxLocked)
        assertNull(liteAppRepository.consumePendingUrl(key))
        assertTrue(effects.any { it == BrowserEffect.LoadWebUrl(WebViewTarget.MAIN, "https://example.com/from-overlay") })

        effects.clear()

        // 2. Translucent overlay dismissed with navigateToSettings = true: navigates to MainSettings without lock eval.
        liteAppRepository.putPendingUrl(
            PendingUrlAction(
                liteAppKey = key,
                url = "",
                navigateToSettings = true,
            ),
        )
        vm.onHostResumeWithoutStart()
        advanceUntilIdle()

        assertEquals(evalCallsAfterInit, lockEvalCalls)
        assertFalse(vm.state.value.isSandboxLocked)
        assertNull(liteAppRepository.consumePendingUrl(key))
        assertTrue(effects.any { it == BrowserEffect.NavigateTo(BrowserRoute.MainSettings) })

        collectJob.cancel()
    }

    @Test
    fun bookmarksAndUserScriptToggle_pausedOutOfOrderIo_serializeBeforeOnHostStartRefresh() =
        runTest(testDispatcher) {
            val key = "app-serialize-1"
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = key,
                    name = "Serialize App",
                    startUrl = "https://serialize.example/",
                ),
            )
            liteAppRepository.insertEndpoint(
                Endpoint(
                    liteAppKey = key,
                    role = EndpointRole.BOOKMARK,
                    url = "https://serialize.example/1",
                    enabled = true,
                    name = "One",
                ),
            )
            liteAppRepository.insertEndpoint(
                Endpoint(
                    liteAppKey = key,
                    role = EndpointRole.BOOKMARK,
                    url = "https://serialize.example/2",
                    enabled = true,
                    name = "Two",
                ),
            )
            userScriptDiskStore.saveScript(
                """
                // ==UserScript==
                // @name Helper
                // @match https://serialize.example/*
                // @run-at document-idle
                // @grant none
                // ==/UserScript==
                console.log("helper");
                """.trimIndent(),
            ).getOrThrow().let { }

            val outOfOrderIo = OutOfOrderIoDispatcher(testDispatcher)
            val vm = createViewModel(ioDispatcher = outOfOrderIo)
            val effects = mutableListOf<BrowserEffect>()
            val collectJob = collectEffects(vm, effects)

            vm.initialize(
                BrowserLaunchParams(
                    liteAppKey = key,
                    initialUrl = "https://serialize.example/",
                    destination = BrowserDestination.WEB,
                ),
            )
            advanceUntilIdle()
            val bmOne = vm.state.value.bookmarks.first { it.name == "One" }
            effects.clear()

            // Hold mutation IO dispatches, then resume normal IO dispatch before calling onHostStart().
            // onHostStart() must await all in-flight writes before refreshing the snapshot.
            outOfOrderIo.reverseQueuedBlocks = true
            vm.onEvent(BrowserEvent.ConfirmAddBookmark("Three", "https://serialize.example/3"))
            vm.onEvent(BrowserEvent.DeleteBookmark(bmOne.id))
            vm.onEvent(BrowserEvent.ToggleUserScriptAttached("Helper.user.js", true))
            testScheduler.runCurrent()

            outOfOrderIo.reverseQueuedBlocks = false
            vm.onHostStart()
            advanceUntilIdle()

            assertTrue(
                "onHostStart() must await in-flight bookmark/userscript writes before refreshing",
                effects.none { it is BrowserEffect.ApplyWebSettings },
            )

            outOfOrderIo.drainLifoUntilIdle { advanceUntilIdle() }

            assertTrue(effects.any { it is BrowserEffect.ApplyWebSettings })
            val finalNames = vm.state.value.bookmarks.map { it.name }.toSet()
            assertEquals(setOf("Two", "Three"), finalNames)
            assertEquals(2, vm.state.value.bookmarks.size)
            assertEquals(setOf("Helper.user.js"), vm.state.value.attachedScriptFiles)

            collectJob.cancel()
        }

    @Test
    fun confirmInstallUserScript_switchLiteAppMidFetch_doesNotAttachToNewOrOldApp() =
        runTest(testDispatcher) {
            val appOne = "app-install-one"
            val appTwo = "app-install-two"
            liteAppRepository.upsertLiteApp(
                LiteApp(key = appOne, name = "App One", startUrl = "https://one.example/"),
            )
            liteAppRepository.upsertLiteApp(
                LiteApp(key = appTwo, name = "App Two", startUrl = "https://two.example/"),
            )
            userScriptDiskStore.saveScript(
                """
                // ==UserScript==
                // @name App Two Existing
                // @match https://two.example/*
                // @run-at document-idle
                // @grant none
                // ==/UserScript==
                console.log("app2");
                """.trimIndent(),
            ).getOrThrow().let { }
            liteAppRepository.addUserScriptToLiteApp(appTwo, UserScriptRef("App Two Existing.user.js"))

            val scriptUrl = "https://cdn.example/mid-fetch.user.js"
            val fetchGate = kotlinx.coroutines.CompletableDeferred<Unit>()
            val gatedFetcher = object : HttpFetcher {
                override suspend fun fetchBytes(
                    url: String,
                    forceNetwork: Boolean,
                    userAgent: String?,
                    maxBytes: Long,
                ): Result<HttpFetchResult> {
                    fetchGate.await()
                    return Result.success(
                        HttpFetchResult(
                            statusCode = 200,
                            finalUrl = url,
                            bodyBytes = """
                                // ==UserScript==
                                // @name Mid Fetch Script
                                // @match https://*/*
                                // @run-at document-idle
                                // @grant none
                                // ==/UserScript==
                                console.log("mid");
                            """.trimIndent().toByteArray(Charsets.UTF_8),
                            contentType = "application/javascript",
                        ),
                    )
                }

                override suspend fun downloadToFile(
                    url: String,
                    targetFile: File,
                    maxBytes: Long,
                ): Result<Int> = Result.failure(UnsupportedOperationException("Not used"))
            }

            val vm = BrowserViewModel(
                liteAppRepository = liteAppRepository,
                prefsRepository = prefsRepository,
                userScriptDiskStore = userScriptDiskStore,
                httpFetcher = gatedFetcher,
                filesDir = filesDir,
                isIncognitoProcess = false,
                processSandbox = Sandbox.DEFAULT,
                effectiveTldPlusOneFn = { host -> host.split('.').takeLast(2).joinToString(".") },
                selectMatchingScriptIndicesFn = { descriptors, pageUrl, runAt ->
                    selectMatchingScriptIndices(descriptors, pageUrl, runAt).map { it.toInt() }
                },
                ioDispatcher = testDispatcher,
                defaultDispatcher = testDispatcher,
            )
            val effects = mutableListOf<BrowserEffect>()
            val collectJob = collectEffects(vm, effects)

            vm.initialize(
                BrowserLaunchParams(
                    liteAppKey = appOne,
                    initialUrl = "https://one.example/",
                    destination = BrowserDestination.WEB,
                ),
            )
            advanceUntilIdle()

            vm.onEvent(BrowserEvent.ConfirmInstallUserScript(scriptUrl))
            testScheduler.runCurrent()

            // Switch active Lite-App while fetchBytes is suspended mid-flight.
            vm.onNewLaunchParams(
                BrowserLaunchParams(
                    liteAppKey = appTwo,
                    initialUrl = "https://two.example/",
                    destination = BrowserDestination.WEB,
                ),
            )
            advanceUntilIdle()
            assertEquals(appTwo, vm.state.value.liteAppKey)
            assertEquals(setOf("App Two Existing.user.js"), vm.state.value.attachedScriptFiles)

            effects.clear()
            fetchGate.complete(Unit)
            advanceUntilIdle()

            assertTrue(liteAppRepository.getUserScriptsForLiteApp(appOne).isEmpty())
            assertEquals(
                listOf(UserScriptRef("App Two Existing.user.js")),
                liteAppRepository.getUserScriptsForLiteApp(appTwo),
            )
            assertEquals(setOf("App Two Existing.user.js"), vm.state.value.attachedScriptFiles)
            assertTrue(effects.none { it is BrowserEffect.UpdateWebUserScripts })

            collectJob.cancel()
        }

    @Test
    fun queuedPersistenceWriteFailures_emitOperationFailedAndKeepQueueOperational() =
        runTest(testDispatcher) {
            val key = "app-fail-queue"
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = key,
                    name = "Fail Queue App",
                    startUrl = "https://failqueue.example/",
                    settings = CoreWebViewSettings(frameless = false),
                ),
            )
            liteAppRepository.insertEndpoint(
                Endpoint(
                    liteAppKey = key,
                    role = EndpointRole.BOOKMARK,
                    url = "https://failqueue.example/existing",
                    enabled = true,
                    name = "Existing",
                ),
            )
            userScriptDiskStore.saveScript(
                """
                // ==UserScript==
                // @name Fail Test Script
                // @match https://failqueue.example/*
                // @run-at document-idle
                // @grant none
                // ==/UserScript==
                console.log("fail");
                """.trimIndent(),
            ).getOrThrow().let { }

            val vm = createViewModel()
            val effects = mutableListOf<BrowserEffect>()
            val collectJob = collectEffects(vm, effects)

            vm.initialize(
                BrowserLaunchParams(
                    liteAppKey = key,
                    initialUrl = "https://failqueue.example/",
                    destination = BrowserDestination.WEB,
                ),
            )
            advanceUntilIdle()
            val existingBookmark = vm.state.value.bookmarks.single()
            effects.clear()

            // Install temporary triggers to fail bookmark insert/delete, script attach, and LiteApp update.
            liteBoxDriver.execute(
                null,
                """
                CREATE TRIGGER fail_endpoint_insert BEFORE INSERT ON Endpoint
                BEGIN
                    SELECT RAISE(ABORT, 'simulated endpoint insert failure');
                END;
                """.trimIndent(),
                0,
            )
            liteBoxDriver.execute(
                null,
                """
                CREATE TRIGGER fail_endpoint_delete BEFORE DELETE ON Endpoint
                BEGIN
                    SELECT RAISE(ABORT, 'simulated endpoint delete failure');
                END;
                """.trimIndent(),
                0,
            )
            liteBoxDriver.execute(
                null,
                """
                CREATE TRIGGER fail_script_insert BEFORE INSERT ON LiteAppUserScript
                BEGIN
                    SELECT RAISE(ABORT, 'simulated script attach failure');
                END;
                """.trimIndent(),
                0,
            )
            liteBoxDriver.execute(
                null,
                """
                CREATE TRIGGER fail_liteapp_update BEFORE UPDATE ON LiteApp
                BEGIN
                    SELECT RAISE(ABORT, 'simulated liteapp update failure');
                END;
                """.trimIndent(),
                0,
            )

            vm.onEvent(BrowserEvent.ConfirmAddBookmark("Fail BM", "https://failqueue.example/2"))
            vm.onEvent(BrowserEvent.DeleteBookmark(existingBookmark.id))
            vm.onEvent(BrowserEvent.ToggleUserScriptAttached("Fail Test Script.user.js", true))
            vm.onEvent(BrowserEvent.SetFrameless(true))
            advanceUntilIdle()

            val opFailedCount = effects.count {
                it is BrowserEffect.ShowToastMessageRes && it.key == BrowserToastKey.OPERATION_FAILED
            }
            assertEquals(4, opFailedCount)

            // Drop triggers and verify the queue continues draining subsequent writes cleanly.
            liteBoxDriver.execute(null, "DROP TRIGGER fail_endpoint_insert;", 0)
            liteBoxDriver.execute(null, "DROP TRIGGER fail_endpoint_delete;", 0)
            liteBoxDriver.execute(null, "DROP TRIGGER fail_script_insert;", 0)
            liteBoxDriver.execute(null, "DROP TRIGGER fail_liteapp_update;", 0)

            vm.onEvent(BrowserEvent.ConfirmAddBookmark("Recovered BM", "https://failqueue.example/ok"))
            advanceUntilIdle()
            assertTrue(vm.state.value.bookmarks.any { it.name == "Recovered BM" })

            collectJob.cancel()
        }

    @Test
    fun restartWindow_incognitoAndCrashedRenderer_preservesActiveOrFailingUrlInRestartEffect() =
        runTest(testDispatcher) {
            val vm = createViewModel(
                isIncognitoProcess = true,
                processSandbox = Sandbox.INCOGNITO,
            )
            val effects = mutableListOf<BrowserEffect>()
            val collectJob = collectEffects(vm, effects)

            vm.initialize(
                BrowserLaunchParams(
                    liteAppKey = null,
                    initialUrl = "https://a.example/",
                    destination = BrowserDestination.WEB,
                ),
            )
            advanceUntilIdle()

            vm.onPageFinished(
                target = WebViewTarget.MAIN,
                url = "https://b.example/",
                title = "Page B",
                canGoBack = true,
                canGoForward = false,
            )
            effects.clear()
            vm.onEvent(BrowserEvent.RestartWindow)
            advanceUntilIdle()

            assertEquals(
                BrowserEffect.RestartWindow(url = "https://b.example/"),
                effects.filterIsInstance<BrowserEffect.RestartWindow>().single(),
            )

            vm.onRenderProcessGone(
                target = WebViewTarget.MAIN,
                didCrash = true,
                failingUrl = "https://c.example/",
                reloadAction = {},
            )
            effects.clear()
            vm.onEvent(BrowserEvent.RestartWindow)
            advanceUntilIdle()

            assertEquals(
                BrowserEffect.RestartWindow(url = "https://c.example/"),
                effects.filterIsInstance<BrowserEffect.RestartWindow>().single(),
            )

            collectJob.cancel()
        }

    @Test
    fun restartWindow_savedLiteApp_writesPendingUrlAndEmitsUrl() =
        runTest(testDispatcher) {
            val key = "saved-12345678"
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = key,
                    name = "Saved App",
                    startUrl = "https://saved.example/",
                ),
            )

            val vm = createViewModel()
            val effects = mutableListOf<BrowserEffect>()
            val collectJob = collectEffects(vm, effects)

            vm.initialize(
                BrowserLaunchParams(
                    liteAppKey = key,
                    initialUrl = "https://saved.example/",
                    destination = BrowserDestination.WEB,
                ),
            )
            advanceUntilIdle()

            vm.onPageFinished(
                target = WebViewTarget.MAIN,
                url = "https://saved.example/subpage",
                title = "Subpage",
                canGoBack = true,
                canGoForward = false,
            )
            effects.clear()
            vm.onEvent(BrowserEvent.RestartWindow)
            advanceUntilIdle()

            assertEquals(
                BrowserEffect.RestartWindow(url = "https://saved.example/subpage"),
                effects.filterIsInstance<BrowserEffect.RestartWindow>().single(),
            )
            assertEquals(
                "https://saved.example/subpage",
                liteAppRepository.consumePendingUrl(key)?.url,
            )

            collectJob.cancel()
        }

    @Test
    fun persistenceWriteFailure_doesNotDropSubsequentWriteAndRevertsFailedSetting() =
        runTest(testDispatcher) {
            val key = "failzoom-12345678"
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = key,
                    name = "Fail Zoom App",
                    startUrl = "https://failzoom.example/",
                    settings = CoreWebViewSettings(textZoom = 100, blockMalware = true),
                ),
            )

            val vm = createViewModel()
            val effects = mutableListOf<BrowserEffect>()
            val collectJob = collectEffects(vm, effects)

            vm.initialize(
                BrowserLaunchParams(
                    liteAppKey = key,
                    initialUrl = "https://failzoom.example/",
                    destination = BrowserDestination.WEB,
                ),
            )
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

            vm.onEvent(BrowserEvent.SetTextZoom(199))
            vm.onEvent(BrowserEvent.SetBlockMalware(false))
            advanceUntilIdle()

            assertFalse(liteAppRepository.getSettings(key).blockMalware)
            assertEquals(100, liteAppRepository.getSettings(key).textZoom)
            assertEquals(100, vm.state.value.settings.textZoom)
            assertFalse(vm.state.value.settings.blockMalware)
            assertTrue(
                BrowserEffect.ShowToastMessageRes(BrowserToastKey.OPERATION_FAILED) in effects,
            )

            collectJob.cancel()
        }

    @Test
    fun resyncAfterPersistenceFailure_doesNotOverwriteConcurrentOptimisticWrite() =
        runTest(testDispatcher) {
            val key = "resyncrace-123456"
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = key,
                    name = "Resync Race App",
                    startUrl = "https://resyncrace.example/",
                    settings = CoreWebViewSettings(textZoom = 100, blockMalware = true),
                ),
            )

            val pausingRepoDispatcher = PausingResyncDispatcher(testDispatcher)
            val pausingRepo = LiteAppRepository(
                database = liteBoxDb,
                driver = liteBoxDriver,
                ioDispatcher = pausingRepoDispatcher,
            )
            val vm = createViewModel(liteAppRepoOverride = pausingRepo)
            val effects = mutableListOf<BrowserEffect>()
            val collectJob = collectEffects(vm, effects)

            vm.initialize(
                BrowserLaunchParams(
                    liteAppKey = key,
                    initialUrl = "https://resyncrace.example/",
                    destination = BrowserDestination.WEB,
                ),
            )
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

            pausingRepoDispatcher.armPauseOnResyncRead()
            vm.onEvent(BrowserEvent.SetTextZoom(199))
            advanceUntilIdle()

            assertTrue(
                "Expected resyncAfterPersistenceFailure to pause while reading SQLite",
                pausingRepoDispatcher.hasPausedBlock(),
            )

            // Concurrent valid mutation while resync is paused reading stale DB state.
            vm.onEvent(BrowserEvent.SetBlockMalware(false))

            pausingRepoDispatcher.releaseAll()
            advanceUntilIdle()

            assertEquals(100, vm.state.value.settings.textZoom)
            assertFalse(vm.state.value.settings.blockMalware)
            assertEquals(100, liteAppRepository.getSettings(key).textZoom)
            assertFalse(liteAppRepository.getSettings(key).blockMalware)

            collectJob.cancel()
        }

    @Test
    fun minimizeToHome_emitsCloseDrawersThenMinimizeToHomeWithoutFinishingAcrossSessionModes() =
        runTest(testDispatcher) {
            val savedKey = "news-min"
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = savedKey,
                    name = "News Min",
                    startUrl = "https://news-min.example/",
                    sandbox = Sandbox.DEFAULT.suffix,
                ),
            )

            val modes = listOf(
                Triple(savedKey, false, Sandbox.DEFAULT) to "https://news-min.example/article",
                Triple(null, false, Sandbox.DEFAULT) to "https://transient.example/page",
                Triple(null, true, Sandbox.INCOGNITO) to "https://private.example/page",
            )

            for ((config, url) in modes) {
                val (key, incognito, sandbox) = config
                val vm = createViewModel(isIncognitoProcess = incognito, processSandbox = sandbox)
                val effects = mutableListOf<BrowserEffect>()
                val collectJob = collectEffects(vm, effects)

                vm.initialize(
                    BrowserLaunchParams(
                        liteAppKey = key,
                        initialUrl = url,
                        destination = BrowserDestination.WEB,
                    ),
                )
                advanceUntilIdle()
                vm.onPageFinished(
                    WebViewTarget.MAIN,
                    url,
                    "Title",
                    canGoBack = true,
                    canGoForward = false,
                )
                effects.clear()

                val sslActions = mutableListOf<SslErrorAction>()
                if (key == savedKey) {
                    vm.onSslError(
                        target = WebViewTarget.MAIN,
                        info = sampleSslInfo(),
                        respond = { sslActions += it },
                    )
                }

                vm.onEvent(BrowserEvent.MinimizeToHome)
                advanceUntilIdle()

                assertEquals(
                    listOf(BrowserEffect.CloseDrawers, BrowserEffect.MinimizeToHome),
                    effects,
                )
                assertTrue(effects.none { it is BrowserEffect.FinishTask })
                assertTrue(vm.state.value.isInitialized)
                assertEquals(url, vm.state.value.main.url)
                if (key == savedKey) {
                    assertTrue(vm.state.value.activeDialog is BrowserDialogState.SslWarning)
                    assertTrue(sslActions.isEmpty())
                }

                collectJob.cancel()
            }
        }

    @Test
    fun closeLiteApp_emitsCloseDrawersDismissesPendingPromptsFailClosedAndEmitsFinishTask() =
        runTest(testDispatcher) {
            val savedKey = "news-close"
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = savedKey,
                    name = "News Close",
                    startUrl = "https://news-close.example/",
                    sandbox = Sandbox.DEFAULT.suffix,
                ),
            )

            // (a1) Saved LiteApp with pending HTTP auth
            val authVm = createViewModel()
            val authEffects = mutableListOf<BrowserEffect>()
            val authJob = collectEffects(authVm, authEffects)
            authVm.initialize(
                BrowserLaunchParams(
                    liteAppKey = savedKey,
                    initialUrl = "https://news-close.example/",
                    destination = BrowserDestination.WEB,
                ),
            )
            advanceUntilIdle()
            authVm.onPageFinished(
                WebViewTarget.MAIN,
                "https://news-close.example/",
                "News Close",
                canGoBack = false,
                canGoForward = false,
            )
            var authCancelled = 0
            authVm.onHttpAuthRequest(
                target = WebViewTarget.MAIN,
                challenge = HttpAuthChallenge(host = "news-close.example", realm = "App"),
                proceed = { _, _ -> },
                cancel = { authCancelled++ },
            )
            authEffects.clear()
            authVm.onEvent(BrowserEvent.CloseLiteApp)
            advanceUntilIdle()
            assertEquals(listOf(BrowserEffect.CloseDrawers, BrowserEffect.FinishTask), authEffects)
            assertTrue(authEffects.none { it is BrowserEffect.MinimizeToHome })
            assertNull(authVm.state.value.activeDialog)
            assertEquals(1, authCancelled)
            authJob.cancel()

            // (a2) Fresh saved LiteApp with pending SSL warning and ExitConfirm timer
            var nowMs = 1_000L
            val sslVm = createViewModel(elapsedClock = { nowMs })
            val sslEffects = mutableListOf<BrowserEffect>()
            val sslJob = collectEffects(sslVm, sslEffects)
            sslVm.initialize(
                BrowserLaunchParams(
                    liteAppKey = savedKey,
                    initialUrl = "https://news-close.example/",
                    destination = BrowserDestination.WEB,
                ),
            )
            advanceUntilIdle()
            sslVm.onPageFinished(
                WebViewTarget.MAIN,
                "https://news-close.example/",
                "News Close",
                canGoBack = false,
                canGoForward = false,
            )
            val sslActions = mutableListOf<SslErrorAction>()
            sslVm.onSslError(
                target = WebViewTarget.MAIN,
                info = sampleSslInfo(),
                respond = { sslActions += it },
            )
            sslEffects.clear()
            sslVm.onEvent(BrowserEvent.CloseLiteApp)
            advanceUntilIdle()
            assertEquals(listOf(BrowserEffect.CloseDrawers, BrowserEffect.FinishTask), sslEffects)
            assertTrue(sslEffects.none { it is BrowserEffect.MinimizeToHome })
            assertNull(sslVm.state.value.activeDialog)
            assertEquals(listOf(SslErrorAction.Cancel), sslActions)

            // Also verify ExitConfirm timer is reset by CloseLiteApp
            assertTrue(sslVm.handleBackPressed(isDrawerOpen = false))
            assertTrue(sslVm.state.value.activeDialog is BrowserDialogState.ExitConfirm)
            sslEffects.clear()
            sslVm.onEvent(BrowserEvent.CloseLiteApp)
            advanceUntilIdle()
            assertEquals(listOf(BrowserEffect.CloseDrawers, BrowserEffect.FinishTask), sslEffects)
            assertNull(sslVm.state.value.activeDialog)

            nowMs = 1_500L
            sslEffects.clear()
            assertTrue(sslVm.handleBackPressed(isDrawerOpen = false))
            assertTrue(sslVm.state.value.activeDialog is BrowserDialogState.ExitConfirm)
            assertTrue(sslEffects.none { it is BrowserEffect.FinishTask })
            sslJob.cancel()

            // (b) Transient URL and (c) Incognito
            val otherModes = listOf(
                Triple(null, false, Sandbox.DEFAULT) to "https://transient-close.example/",
                Triple(null, true, Sandbox.INCOGNITO) to "https://private-close.example/",
            )
            for ((config, url) in otherModes) {
                val (key, incognito, sandbox) = config
                val vm = createViewModel(isIncognitoProcess = incognito, processSandbox = sandbox)
                val effects = mutableListOf<BrowserEffect>()
                val collectJob = collectEffects(vm, effects)
                vm.initialize(
                    BrowserLaunchParams(
                        liteAppKey = key,
                        initialUrl = url,
                        destination = BrowserDestination.WEB,
                    ),
                )
                advanceUntilIdle()
                vm.onPageFinished(WebViewTarget.MAIN, url, "Title", canGoBack = true, canGoForward = false)
                effects.clear()

                vm.onEvent(BrowserEvent.CloseLiteApp)
                advanceUntilIdle()
                assertEquals(listOf(BrowserEffect.CloseDrawers, BrowserEffect.FinishTask), effects)
                assertTrue(effects.none { it is BrowserEffect.MinimizeToHome })
                collectJob.cancel()
            }
        }

    @Test
    fun urlBarEdit_toggleSubmitBackAndStartUrlPreservation() = runTest(testDispatcher) {
        val key = "wiki-urlbar-01"
        val startUrl = "https://wiki.example/"
        liteAppRepository.upsertLiteApp(
            LiteApp(
                key = key,
                name = "Wiki",
                startUrl = startUrl,
                settings = CoreWebViewSettings(),
            ),
        )
        val vm = createViewModel()
        val effects = mutableListOf<BrowserEffect>()
        val collectJob = collectEffects(vm, effects)
        vm.initialize(BrowserLaunchParams(liteAppKey = key, initialUrl = null, destination = BrowserDestination.WEB))
        advanceUntilIdle()
        vm.onPageFinished(WebViewTarget.MAIN, startUrl, "Wiki", canGoBack = true, canGoForward = false)

        // Opening URL bar closes drawers and active Find-in-Page.
        vm.onEvent(BrowserEvent.OpenFindInPage)
        assertTrue(vm.state.value.findInPageVisible)
        effects.clear()
        vm.onEvent(BrowserEvent.OpenUrlBarEdit)
        advanceUntilIdle()
        assertTrue(vm.state.value.isUrlBarEditing)
        assertFalse(vm.state.value.findInPageVisible)
        assertTrue(effects.contains(BrowserEffect.CloseDrawers))
        assertTrue(effects.any { it is BrowserEffect.ClearFindMatches })

        // Opening Find-in-Page closes active URL bar edit mode.
        vm.onEvent(BrowserEvent.OpenFindInPage)
        assertTrue(vm.state.value.findInPageVisible)
        assertFalse(vm.state.value.isUrlBarEditing)

        // Back button closes URL bar edit mode before navigating back or showing ExitConfirm.
        vm.onEvent(BrowserEvent.OpenUrlBarEdit)
        assertTrue(vm.state.value.isUrlBarEditing)
        effects.clear()
        assertTrue(vm.handleBackPressed(isDrawerOpen = false))
        assertFalse(vm.state.value.isUrlBarEditing)
        assertNull(vm.state.value.activeDialog)
        assertTrue(effects.none { it is BrowserEffect.WebGoBack })

        // CloseUrlBarEdit clears editing state explicitly.
        vm.onEvent(BrowserEvent.OpenUrlBarEdit)
        assertTrue(vm.state.value.isUrlBarEditing)
        vm.onEvent(BrowserEvent.CloseUrlBarEdit)
        assertFalse(vm.state.value.isUrlBarEditing)

        // Blank submit closes editing without emitting LoadOmniboxInput.
        vm.onEvent(BrowserEvent.OpenUrlBarEdit)
        effects.clear()
        vm.onEvent(BrowserEvent.SubmitUrlBarInput("   "))
        advanceUntilIdle()
        assertFalse(vm.state.value.isUrlBarEditing)
        assertTrue(effects.none { it is BrowserEffect.LoadOmniboxInput })

        // Non-blank submit trims input, emits LoadOmniboxInput, preserves startUrl,
        // and defers popup close until navigation is confirmed accepted (so rejected schemes keep popup open).
        vm.onCreatePopupWindow()
        assertTrue(vm.state.value.popupVisible)
        vm.onEvent(BrowserEvent.OpenUrlBarEdit)
        effects.clear()
        vm.onEvent(BrowserEvent.SubmitUrlBarInput("  example.org/docs  "))
        advanceUntilIdle()
        assertFalse(vm.state.value.isUrlBarEditing)
        assertTrue(vm.state.value.popupVisible)
        assertTrue(effects.contains(BrowserEffect.LoadOmniboxInput("example.org/docs")))
        assertEquals(startUrl, vm.state.value.startUrl)
        assertEquals(startUrl, liteAppRepository.getByKey(key)?.startUrl)

        effects.clear()
        vm.onOmniboxNavigationAccepted()
        advanceUntilIdle()
        assertFalse(vm.state.value.popupVisible)
        assertTrue(effects.contains(BrowserEffect.ClosePopupWindow))
        collectJob.cancel()
    }

    @Test
    fun onPageBlocked_clearsStaleErrorOverlayAndRendererCrash() = runTest(testDispatcher) {
        val key = "block-clear-01"
        liteAppRepository.upsertLiteApp(
            LiteApp(
                key = key,
                name = "BlockClear",
                startUrl = "https://offline.example/",
                settings = CoreWebViewSettings(),
            ),
        )
        val vm = createViewModel()
        vm.initialize(BrowserLaunchParams(liteAppKey = key, initialUrl = null, destination = BrowserDestination.WEB))
        advanceUntilIdle()

        vm.onNavigationError(
            WebViewTarget.MAIN,
            WebNavigationError(
                url = "https://offline.example/",
                errorCode = -2,
                description = "ERR_INTERNET_DISCONNECTED",
                unsupportedScheme = false,
            ),
        )
        assertNotNull(vm.state.value.main.errorOverlay)

        vm.onPageBlocked(WebViewTarget.MAIN, "https://blockedsite.example/", PageBlockReason.CONTENT_BLOCKER)
        assertNull(vm.state.value.main.errorOverlay)
        assertEquals(PageBlockReason.CONTENT_BLOCKER, vm.state.value.main.blockedReason)
        assertEquals("https://blockedsite.example/", vm.state.value.main.lastFailedUrl)

        vm.onRenderProcessGone(WebViewTarget.MAIN, didCrash = true, failingUrl = "https://crash.example/", reloadAction = {})
        assertNotNull(vm.state.value.main.rendererCrash)
        vm.onOmniboxNavigationAccepted()
        assertNull(vm.state.value.main.rendererCrash)
    }

    @Test
    fun urlBarEdit_guardsAndAutoCloseTransitions() = runTest(testDispatcher) {
        val key = "guards-urlbar-01"
        liteAppRepository.upsertLiteApp(
            LiteApp(
                key = key,
                name = "Guards",
                startUrl = "https://guards.example/",
                settings = CoreWebViewSettings(),
            ),
        )
        val vm = createViewModel()
        vm.initialize(BrowserLaunchParams(liteAppKey = key, initialUrl = null, destination = BrowserDestination.WEB))
        advanceUntilIdle()

        // Auto-close on OpenBookmarksDrawer.
        vm.onEvent(BrowserEvent.OpenUrlBarEdit)
        assertTrue(vm.state.value.isUrlBarEditing)
        vm.onEvent(BrowserEvent.OpenBookmarksDrawer)
        assertFalse(vm.state.value.isUrlBarEditing)

        // Auto-close on dialog open (PromptAddBookmark).
        vm.onEvent(BrowserEvent.OpenUrlBarEdit)
        assertTrue(vm.state.value.isUrlBarEditing)
        vm.onEvent(BrowserEvent.PromptAddBookmark)
        assertFalse(vm.state.value.isUrlBarEditing)
        vm.onEvent(BrowserEvent.DismissDialog)

        // Auto-close & guard on non-Web route.
        vm.onEvent(BrowserEvent.OpenUrlBarEdit)
        assertTrue(vm.state.value.isUrlBarEditing)
        vm.onRouteChanged(BrowserRoute.MainSettings)
        assertFalse(vm.state.value.isUrlBarEditing)
        vm.onEvent(BrowserEvent.OpenUrlBarEdit)
        assertFalse(vm.state.value.isUrlBarEditing)
        vm.onRouteChanged(BrowserRoute.Web)

        // Auto-close & guard on HTML5 fullscreen.
        vm.onEvent(BrowserEvent.OpenUrlBarEdit)
        assertTrue(vm.state.value.isUrlBarEditing)
        vm.onShowFullScreen(WebViewTarget.MAIN)
        assertFalse(vm.state.value.isUrlBarEditing)
        vm.onEvent(BrowserEvent.OpenUrlBarEdit)
        assertFalse(vm.state.value.isUrlBarEditing)
        vm.onHideFullScreen(WebViewTarget.MAIN)

        // Auto-close & guard on sandbox lock.
        vm.onEvent(BrowserEvent.OpenUrlBarEdit)
        assertTrue(vm.state.value.isUrlBarEditing)
        vm.setSandboxLocked(true)
        assertFalse(vm.state.value.isUrlBarEditing)
        vm.onEvent(BrowserEvent.OpenUrlBarEdit)
        assertFalse(vm.state.value.isUrlBarEditing)
        vm.setSandboxLocked(false)

        // Auto-close & guard on frameless mode.
        vm.onEvent(BrowserEvent.OpenUrlBarEdit)
        assertTrue(vm.state.value.isUrlBarEditing)
        vm.onEvent(BrowserEvent.SetFrameless(true))
        advanceUntilIdle()
        assertFalse(vm.state.value.isUrlBarEditing)
        vm.onEvent(BrowserEvent.OpenUrlBarEdit)
        assertFalse(vm.state.value.isUrlBarEditing)
    }

    private fun createViewModel(
        isIncognitoProcess: Boolean = false,
        processSandbox: Sandbox = if (isIncognitoProcess) Sandbox.INCOGNITO else Sandbox.DEFAULT,
        liteAppRepoOverride: LiteAppRepository = liteAppRepository,
        ioDispatcher: CoroutineDispatcher = testDispatcher,
        elapsedClock: () -> Long = { 0L },
        sandboxPolicyRepository: SandboxPolicyRepository? = null,
        supportsMultiProfileFn: () -> Boolean = { true },
        evaluateForegroundUnlockFn: (SandboxId, Boolean, SandboxAuthTimeout) -> Boolean = { _, requireAuth, _ -> !requireAuth },
    ): BrowserViewModel = BrowserViewModel(
        liteAppRepository = liteAppRepoOverride,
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
        ioDispatcher = ioDispatcher,
        defaultDispatcher = testDispatcher,
        elapsedClock = elapsedClock,
        sandboxPolicyRepository = sandboxPolicyRepository,
        supportsMultiProfileFn = supportsMultiProfileFn,
        evaluateForegroundUnlockFn = evaluateForegroundUnlockFn,
    )

    private class PausingResyncDispatcher(
        private val delegate: CoroutineDispatcher,
    ) : CoroutineDispatcher() {
        private var armed: Boolean = false
        private val paused = ArrayDeque<Pair<CoroutineContext, Runnable>>()

        fun armPauseOnResyncRead() {
            armed = true
        }

        fun hasPausedBlock(): Boolean = paused.isNotEmpty()

        override fun dispatch(context: CoroutineContext, block: Runnable) {
            if (armed && Throwable().stackTrace.any { it.methodName == "resyncAfterPersistenceFailure" }) {
                armed = false
                paused.addLast(context to block)
                return
            }
            delegate.dispatch(context, block)
        }

        fun releaseAll() {
            while (paused.isNotEmpty()) {
                val (ctx, block) = paused.removeFirst()
                delegate.dispatch(ctx, block)
            }
        }
    }

    private fun TestScope.collectEffects(
        vm: BrowserViewModel,
        target: MutableList<BrowserEffect>,
    ): Job = collectFlow(vm.effects, target)

    private fun sampleSslInfo(): SslCertificateInfo = SslCertificateInfo(
        primaryError = 3,
        failingUrl = "https://self-signed.example/",
        host = "self-signed.example",
        spkiSha256Hex = "a".repeat(64),
        issuedToCn = "self-signed.example",
        issuedByCn = "Self CA",
        validNotBeforeMs = 1_000L,
        validNotAfterMs = 9_999_999_999_000L,
    )
}
