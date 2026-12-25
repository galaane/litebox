package com.galaane.litebox.feature.admin.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.galaane.litebox.core.database.BlockListRepository
import com.galaane.litebox.core.database.DatabaseFactory
import com.galaane.litebox.core.database.FeedRepository
import com.galaane.litebox.core.database.LiteAppRepository
import com.galaane.litebox.core.database.SandboxPolicyRepository
import com.galaane.litebox.core.database.SslOverrideRepositoryStore
import com.galaane.litebox.core.database.UserAgentPresetRepository
import com.galaane.litebox.core.model.BlockListConfigItem
import com.galaane.litebox.core.model.BlockListSource
import com.galaane.litebox.core.model.BundledUserAgentItem
import com.galaane.litebox.core.model.CustomSandboxProfile
import com.galaane.litebox.core.model.DayNightMode
import com.galaane.litebox.core.model.Endpoint
import com.galaane.litebox.core.model.EndpointRole
import com.galaane.litebox.core.model.FeedEntry
import com.galaane.litebox.core.model.LiteApp
import com.galaane.litebox.core.model.LiteAppsSortOrder
import com.galaane.litebox.core.model.OutboundContainmentMode
import com.galaane.litebox.core.model.ProxyScheme
import com.galaane.litebox.core.model.Sandbox
import com.galaane.litebox.core.model.SandboxConfigBackup
import com.galaane.litebox.core.model.SandboxConfigBackupCodec
import com.galaane.litebox.core.model.SandboxDomainRule
import com.galaane.litebox.core.model.SandboxId
import com.galaane.litebox.core.model.SandboxMetadata
import com.galaane.litebox.core.model.SandboxPolicy
import com.galaane.litebox.core.model.SandboxProxyConfig
import com.galaane.litebox.core.model.ToolbarPosition
import com.galaane.litebox.core.network.HttpFetchResult
import com.galaane.litebox.core.network.HttpFetcher
import com.galaane.litebox.core.prefs.PrefsKeys
import com.galaane.litebox.core.prefs.PrefsRepository
import com.galaane.litebox.feature.admin.ActiveSandboxTasksSnapshot
import com.galaane.litebox.feature.admin.AdminToastKey
import com.galaane.litebox.feature.admin.BrowserRoleGateway
import com.galaane.litebox.feature.admin.FakeBiometricCapabilityGateway
import com.galaane.litebox.feature.admin.FakeSandboxRuntimeGateway
import com.galaane.litebox.feature.admin.ManualFeedSyncResult
import com.galaane.litebox.feature.admin.OutOfOrderIoDispatcher
import com.galaane.litebox.feature.admin.PeriodicWorkStatusUi
import com.galaane.litebox.feature.admin.SandboxConfigTransferGateway
import com.galaane.litebox.feature.admin.SandboxProcessInfo
import com.galaane.litebox.feature.admin.SandboxReapReport
import com.galaane.litebox.feature.admin.TestHttpFetcher
import com.galaane.litebox.feature.admin.WebDataCleanerGateway
import com.galaane.litebox.feature.admin.WorkScheduleGateway
import com.galaane.litebox.feature.admin.collectFlow
import com.galaane.litebox.feature.admin.openInMemoryBlockerDb
import com.galaane.litebox.feature.admin.openInMemoryLiteBoxDb
import com.galaane.litebox.feature.admin.openInMemoryPrefsDb
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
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
import uniffi.litebox_core.ParsedHostsResult
import uniffi.litebox_core.liteboxCoreVersion
import java.io.File
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class GlobalSettingsViewModelTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var liteBoxDriver: JdbcSqliteDriver
    private lateinit var prefsDriver: JdbcSqliteDriver
    private lateinit var blockerDriver: JdbcSqliteDriver
    private lateinit var liteAppRepository: LiteAppRepository
    private lateinit var blockListRepository: BlockListRepository
    private lateinit var userAgentPresetRepository: UserAgentPresetRepository
    private lateinit var feedRepository: FeedRepository
    private lateinit var prefsRepository: PrefsRepository
    private lateinit var sslOverrideRepositoryStore: SslOverrideRepositoryStore
    private lateinit var sandboxPolicyRepository: SandboxPolicyRepository
    private lateinit var blockerEngine: ContentBlockerEngine
    private lateinit var fakeHttpFetcher: TestHttpFetcher
    private lateinit var fakeSandboxGateway: FakeSandboxRuntimeGateway
    private lateinit var fakeCleanerGateway: FakeWebDataCleanerGateway
    private lateinit var fakeBrowserRoleGateway: FakeBrowserRoleGateway
    private lateinit var fakeWorkGateway: FakeWorkScheduleGateway
    private lateinit var fakeSandboxConfigTransferGateway: FakeSandboxConfigTransferGateway
    private lateinit var fakeBiometricGateway: FakeBiometricCapabilityGateway
    private val activeStores = mutableListOf<ViewModelStore>()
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

        val liteBoxDb = liteBox.db
        val prefsDb = prefs.db
        val blockerDb = blocker.db

        liteAppRepository = LiteAppRepository(liteBoxDb, liteBoxDriver, testDispatcher)
        blockListRepository = BlockListRepository(blockerDb, testDispatcher)
        userAgentPresetRepository = UserAgentPresetRepository(liteBoxDb, testDispatcher)
        feedRepository = FeedRepository(liteBoxDb, testDispatcher)
        prefsRepository = PrefsRepository(prefsDb, ioDispatcher = testDispatcher)
        sslOverrideRepositoryStore = SslOverrideRepositoryStore(liteBoxDb, ioDispatcher = testDispatcher)
        sandboxPolicyRepository = SandboxPolicyRepository(liteBoxDb, ioDispatcher = testDispatcher, clockMs = { fakeClockMs })

        val pslPath = requireNotNull(System.getProperty("litebox.pslAssetPath")) {
            "litebox.pslAssetPath system property must be set"
        }
        blockerEngine = ContentBlockerEngine(File(pslPath).readBytes())
        fakeHttpFetcher = TestHttpFetcher()
        fakeSandboxGateway = FakeSandboxRuntimeGateway()
        fakeCleanerGateway = FakeWebDataCleanerGateway()
        fakeBrowserRoleGateway = FakeBrowserRoleGateway()
        fakeWorkGateway = FakeWorkScheduleGateway()
        fakeSandboxConfigTransferGateway = FakeSandboxConfigTransferGateway()
        fakeBiometricGateway = FakeBiometricCapabilityGateway()
    }

    @After
    fun tearDown() {
        activeStores.forEach { it.clear() }
        activeStores.clear()
        Dispatchers.resetMain()
        blockerEngine.close()
        liteBoxDriver.close()
        prefsDriver.close()
        blockerDriver.close()
    }

    @Test
    fun globalPrefsAndDarkMode_persistAndEmitReactiveTheme() = runTest(testDispatcher) {
        fakeBrowserRoleGateway.defaultBrowser = false
        fakeBrowserRoleGateway.canRequestDefaultBrowser = true
        fakeBrowserRoleGateway.requestDefaultBrowserResult = true

        val vm = createViewModel()
        val effects = mutableListOf<GlobalSettingsEffect>()
        val collectJob = collectEffects(vm, effects)
        advanceUntilIdle()

        assertEquals(DayNightMode.SYSTEM, vm.dayNightMode.value)
        assertEquals(DayNightMode.SYSTEM, vm.state.value.darkMode)
        assertFalse(vm.state.value.isDefaultBrowser)
        assertTrue(vm.state.value.canRequestDefaultBrowserRole)

        // Default browser request succeeds; unavailable emits toast
        vm.onEvent(GlobalSettingsEvent.RequestDefaultBrowserRole)
        runCurrent()
        assertEquals(1, fakeBrowserRoleGateway.requestDefaultBrowserCalls)
        fakeBrowserRoleGateway.defaultBrowser = true
        vm.refreshOnHostStart()
        advanceUntilIdle()
        assertTrue(vm.state.value.isDefaultBrowser)

        fakeBrowserRoleGateway.requestDefaultBrowserResult = false
        vm.onEvent(GlobalSettingsEvent.RequestDefaultBrowserRole)
        runCurrent()
        assertTrue(
            effects.any {
                it is GlobalSettingsEffect.ShowToast && it.key == AdminToastKey.DEFAULT_BROWSER_UNAVAILABLE
            },
        )

        // Dark mode updates state, prefs.db, and reactive dayNightMode StateFlow
        vm.onEvent(GlobalSettingsEvent.SetDarkMode(DayNightMode.NIGHT))
        advanceUntilIdle()
        assertEquals(DayNightMode.NIGHT, vm.dayNightMode.value)
        assertEquals(DayNightMode.NIGHT, vm.state.value.darkMode)
        assertEquals(DayNightMode.NIGHT, prefsRepository.getDarkMode())

        // External write to prefsRepository also propagates via observeDarkMode()
        prefsRepository.setDarkMode(DayNightMode.DAY)
        advanceUntilIdle()
        assertEquals(DayNightMode.DAY, vm.dayNightMode.value)
        assertEquals(DayNightMode.DAY, vm.state.value.darkMode)

        // Toolbar, SortOrder (emits NotifyHomeChanged), and boolean toggles
        effects.clear()
        vm.onEvent(GlobalSettingsEvent.SetToolbarPosition(ToolbarPosition.BOTTOM))
        vm.onEvent(GlobalSettingsEvent.SetDefaultSortOrder(LiteAppsSortOrder.ALPHABETICAL))
        vm.onEvent(GlobalSettingsEvent.SetCreateHomeScreenIcons(false))
        vm.onEvent(GlobalSettingsEvent.SetGesturesEnabled(true))
        vm.onEvent(GlobalSettingsEvent.SetOpenAfterDownloading(false))
        advanceUntilIdle()

        assertEquals(ToolbarPosition.BOTTOM, prefsRepository.getToolbarPosition())
        assertEquals(LiteAppsSortOrder.ALPHABETICAL, prefsRepository.getLiteAppsSortOrder())
        assertFalse(prefsRepository.isCreateHomeScreenIcons())
        assertTrue(prefsRepository.isGesturesEnabled())
        assertFalse(prefsRepository.isOpenAfterDownloading())
        assertTrue(GlobalSettingsEffect.NotifyHomeChanged in effects)

        // SearchEnginePicker: exact 5 presets + validated custom HTTPS URL + insecure http:// rejection
        assertEquals(5, SEARCH_ENGINE_PRESETS.size)
        vm.onEvent(GlobalSettingsEvent.OpenSearchEnginePicker)
        assertTrue(vm.state.value.activeModal is GlobalSettingsModal.SearchEnginePicker)

        vm.onEvent(GlobalSettingsEvent.SelectSearchEnginePreset("https://duckduckgo.com/?q="))
        advanceUntilIdle()
        assertNull(vm.state.value.activeModal)
        assertEquals("https://duckduckgo.com/?q=", vm.state.value.searchQueryUrl)
        assertEquals("https://duckduckgo.com/?q=", prefsRepository.getSearchQueryUrl())

        // Reject cleartext non-loopback custom search URL
        vm.onEvent(GlobalSettingsEvent.OpenSearchEnginePicker)
        vm.onEvent(GlobalSettingsEvent.UpdateCustomSearchUrlDraft("http://insecure.example/?q="))
        vm.onEvent(GlobalSettingsEvent.SubmitCustomSearchUrl)
        advanceUntilIdle()
        val errorModal = vm.state.value.activeModal as? GlobalSettingsModal.SearchEnginePicker
        assertNotNull(errorModal?.error)
        assertEquals("https://duckduckgo.com/?q=", prefsRepository.getSearchQueryUrl())

        // Accept valid HTTPS custom search URL
        vm.onEvent(GlobalSettingsEvent.UpdateCustomSearchUrlDraft("https://searx.example/search?q=%s"))
        vm.onEvent(GlobalSettingsEvent.SubmitCustomSearchUrl)
        advanceUntilIdle()
        assertNull(vm.state.value.activeModal)
        assertEquals("https://searx.example/search?q=%s", vm.state.value.searchQueryUrl)
        assertEquals("https://searx.example/search?q=%s", prefsRepository.getSearchQueryUrl())

        collectJob.cancel()
    }

    @Test
    fun searchEnginePresets_updatedPresetsPersistAndLegacyUrlFallsBackToCustomDraft() = runTest(testDispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()

        val expectedPrefixes = listOf(
            "https://search.brave.com/search?q=",
            "https://www.bing.com/search?q=",
            "https://yandex.com/search/?text=",
        )
        for (prefix in expectedPrefixes) {
            vm.onEvent(GlobalSettingsEvent.OpenSearchEnginePicker)
            assertTrue(vm.state.value.activeModal is GlobalSettingsModal.SearchEnginePicker)

            vm.onEvent(GlobalSettingsEvent.SelectSearchEnginePreset(prefix))
            advanceUntilIdle()
            assertNull(vm.state.value.activeModal)
            assertEquals(prefix, vm.state.value.searchQueryUrl)
            assertEquals(prefix, prefsRepository.getSearchQueryUrl())
        }

        // Legacy removed preset remains preserved as customDraft in the picker on next launch.
        val legacyStartpageUrl = "https://www.startpage.com/do/search?q="
        prefsRepository.setSearchQueryUrl(legacyStartpageUrl)
        val legacyVm = createViewModel()
        advanceUntilIdle()
        legacyVm.onEvent(GlobalSettingsEvent.OpenSearchEnginePicker)
        val picker = legacyVm.state.value.activeModal as? GlobalSettingsModal.SearchEnginePicker
        assertNotNull(picker)
        assertEquals(legacyStartpageUrl, picker?.selectedOrCustomUrl)
        assertEquals(legacyStartpageUrl, picker?.customDraft)
    }

    @Test
    fun notificationsControls_toggleFrequencyAndManualSync_rescheduleWorkManagerAndReportOutcome() =
        runTest(testDispatcher) {
            prefsRepository.setFeedNotificationsEnabled(false)
            prefsRepository.setNotificationsSyncFrequencySec(10_800L)

            val vm = createViewModel()
            val effects = mutableListOf<GlobalSettingsEffect>()
            val collectJob = collectEffects(vm, effects)
            advanceUntilIdle()

            assertFalse(vm.state.value.feedNotificationsEnabled)
            assertEquals(10_800L, vm.state.value.notificationsSyncFrequencySec)

            // Toggle ON emits RequestNotificationPermission and reschedules WorkManager
            vm.onEvent(GlobalSettingsEvent.SetFeedNotificationsEnabled(true))
            advanceUntilIdle()
            assertTrue(vm.state.value.feedNotificationsEnabled)
            assertTrue(prefsRepository.isFeedNotificationsEnabled())
            assertTrue(GlobalSettingsEffect.RequestNotificationPermission in effects)
            assertEquals(listOf(true to 10_800L), fakeWorkGateway.rescheduleCalls)

            // Denied permission emits informative toast
            effects.clear()
            vm.onEvent(GlobalSettingsEvent.OnNotificationPermissionResult(granted = false))
            runCurrent()
            assertTrue(
                effects.any {
                    it is GlobalSettingsEffect.ShowToast &&
                        it.key == AdminToastKey.NOTIFICATIONS_PERMISSION_DENIED
                },
            )

            // Frequency changes across all 8 valid PrefsKeys.VALID_SYNC_FREQUENCIES_SEC including -1L
            fakeWorkGateway.rescheduleCalls.clear()
            assertEquals(
                listOf(900L, 1_800L, 3_600L, 10_800L, 21_600L, 86_400L, 604_800L, -1L),
                PrefsKeys.VALID_SYNC_FREQUENCIES_SEC,
            )
            vm.onEvent(GlobalSettingsEvent.OpenSyncFrequencyPicker)
            assertEquals(
                GlobalSettingsModal.SyncFrequencyPicker(selectedSec = 10_800L),
                vm.state.value.activeModal,
            )

            for (freq in PrefsKeys.VALID_SYNC_FREQUENCIES_SEC) {
                vm.onEvent(GlobalSettingsEvent.SelectNotificationsSyncFrequency(freq))
                advanceUntilIdle()
                assertNull(vm.state.value.activeModal)
                assertEquals(freq, vm.state.value.notificationsSyncFrequencySec)
                assertEquals(freq, prefsRepository.getNotificationsSyncFrequencySec())
                assertEquals(true to freq, fakeWorkGateway.rescheduleCalls.last())
            }

            // Invalid frequency is ignored safely
            val callsBeforeInvalid = fakeWorkGateway.rescheduleCalls.size
            vm.onEvent(GlobalSettingsEvent.SelectNotificationsSyncFrequency(123L))
            advanceUntilIdle()
            assertEquals(-1L, prefsRepository.getNotificationsSyncFrequencySec())
            assertEquals(callsBeforeInvalid, fakeWorkGateway.rescheduleCalls.size)

            // Manual sync single-flight guard + all 4 ManualFeedSyncResult variants
            val syncGate = CompletableDeferred<ManualFeedSyncResult>()
            fakeWorkGateway.onTriggerManualSync = { syncGate.await() }
            effects.clear()

            vm.onEvent(GlobalSettingsEvent.TriggerManualFeedSync)
            runCurrent()
            assertTrue(vm.state.value.isSyncingFeeds)
            // Concurrent trigger while active must be ignored
            vm.onEvent(GlobalSettingsEvent.TriggerManualFeedSync)
            runCurrent()
            assertEquals(1, fakeWorkGateway.manualSyncCalls)

            syncGate.complete(ManualFeedSyncResult.Completed(insertedCount = 4, notifiedCount = 2))
            advanceUntilIdle()
            assertFalse(vm.state.value.isSyncingFeeds)
            assertEquals(
                ManualFeedSyncResult.Completed(insertedCount = 4, notifiedCount = 2),
                vm.state.value.lastFeedSyncSummary,
            )
            assertTrue(
                effects.any {
                    it is GlobalSettingsEffect.ShowToast &&
                        it.key == AdminToastKey.FEED_SYNC_COMPLETED &&
                        it.arg == "4"
                },
            )

            // AlreadyRunning, Disabled, Failed
            val outcomeExpectations = listOf(
                ManualFeedSyncResult.AlreadyRunning to AdminToastKey.FEED_SYNC_BUSY,
                ManualFeedSyncResult.Disabled to AdminToastKey.FEED_SYNC_DISABLED,
                ManualFeedSyncResult.Failed("Timeout") to AdminToastKey.FEED_SYNC_FAILED,
            )
            for ((outcome, expectedToast) in outcomeExpectations) {
                effects.clear()
                fakeWorkGateway.onTriggerManualSync = { outcome }
                vm.onEvent(GlobalSettingsEvent.TriggerManualFeedSync)
                advanceUntilIdle()
                assertEquals(outcome, vm.state.value.lastFeedSyncSummary)
                assertTrue(
                    effects.any { it is GlobalSettingsEffect.ShowToast && it.key == expectedToast },
                )
            }

            // Toggle OFF reschedules with enabled = false and does NOT request notification permission
            effects.clear()
            fakeWorkGateway.rescheduleCalls.clear()
            vm.onEvent(GlobalSettingsEvent.SetFeedNotificationsEnabled(false))
            advanceUntilIdle()
            assertFalse(vm.state.value.feedNotificationsEnabled)
            assertFalse(prefsRepository.isFeedNotificationsEnabled())
            assertFalse(GlobalSettingsEffect.RequestNotificationPermission in effects)
            assertEquals(listOf(false to -1L), fakeWorkGateway.rescheduleCalls)

            collectJob.cancel()
        }

    @Test
    fun sandboxSettings_listsAll22SandboxesRenamesClosesAndClearsStorage() = runTest(testDispatcher) {
        liteAppRepository.upsertLiteApp(
            LiteApp(key = "blue-1", name = "Blue One", startUrl = "https://b1.example/", sandbox = Sandbox.BLUE.suffix),
        )
        liteAppRepository.upsertLiteApp(
            LiteApp(key = "blue-2", name = "Blue Two", startUrl = "https://b2.example/", sandbox = Sandbox.BLUE.suffix),
        )
        liteAppRepository.upsertLiteApp(
            LiteApp(key = "def-1", name = "Default One", startUrl = "https://d1.example/", sandbox = Sandbox.DEFAULT.suffix),
        )
        fakeSandboxGateway.activeSnapshot = ActiveSandboxTasksSnapshot(
            totalBrowserTasks = 3,
            countsBySandbox = mapOf(Sandbox.BLUE to 2, Sandbox.DEFAULT to 1),
        )
        fakeSandboxGateway.storageBytesBySandbox[Sandbox.BLUE] = 8_192L
        fakeSandboxGateway.storageBytesBySandbox[Sandbox.DEFAULT] = 2_048L

        val vm = createViewModel()
        val effects = mutableListOf<GlobalSettingsEffect>()
        val collectJob = collectEffects(vm, effects)
        advanceUntilIdle()

        vm.onEnterSandboxesScreen()
        advanceUntilIdle()

        assertFalse(vm.state.value.isLoadingSandboxes)
        assertEquals(22, vm.state.value.sandboxes.size)
        assertEquals(Sandbox.entries, vm.state.value.sandboxes.map { it.sandbox })
        assertEquals(3, vm.state.value.totalActiveBrowserTasks)

        val blueItem = vm.state.value.sandboxes.first { it.sandbox == Sandbox.BLUE }
        assertEquals(2, blueItem.assignedLiteAppCount)
        assertEquals(2, blueItem.activeTaskCount)
        assertEquals(8_192L, blueItem.storageBytes)

        val defaultItem = vm.state.value.sandboxes.first { it.sandbox == Sandbox.DEFAULT }
        assertEquals(1, defaultItem.assignedLiteAppCount)
        assertEquals(1, defaultItem.activeTaskCount)
        assertEquals(2_048L, defaultItem.storageBytes)

        // Rename rejected on DEFAULT and INCOGNITO
        vm.onEvent(GlobalSettingsEvent.OpenRenameSandbox(Sandbox.DEFAULT))
        assertNull(vm.state.value.activeModal)
        vm.onEvent(GlobalSettingsEvent.OpenRenameSandbox(Sandbox.INCOGNITO))
        assertNull(vm.state.value.activeModal)

        // Rename Sandbox.BLUE -> persists, rejects >32 chars, and blank resets to null
        vm.onEvent(GlobalSettingsEvent.OpenRenameSandbox(Sandbox.BLUE))
        assertEquals(
            GlobalSettingsModal.RenameSandbox(Sandbox.BLUE, draftLabel = "", error = null),
            vm.state.value.activeModal,
        )

        vm.onEvent(GlobalSettingsEvent.UpdateRenameSandboxDraft("X".repeat(33)))
        vm.onEvent(GlobalSettingsEvent.SubmitRenameSandbox)
        advanceUntilIdle()
        assertNotNull((vm.state.value.activeModal as? GlobalSettingsModal.RenameSandbox)?.error)

        effects.clear()
        vm.onEvent(GlobalSettingsEvent.UpdateRenameSandboxDraft("  Work  "))
        vm.onEvent(GlobalSettingsEvent.SubmitRenameSandbox)
        advanceUntilIdle()
        assertNull(vm.state.value.activeModal)
        assertEquals(
            "Work",
            vm.state.value.sandboxes.first { it.sandbox == Sandbox.BLUE }.customLabel,
        )
        assertEquals(
            "Work",
            liteAppRepository.getSandboxMetadata().first { it.sandbox == Sandbox.BLUE }.label,
        )
        assertTrue(GlobalSettingsEffect.NotifyHomeChanged in effects)
        assertTrue(
            effects.any { it is GlobalSettingsEffect.ShowToast && it.key == AdminToastKey.SANDBOX_UPDATED },
        )

        // Blank resets custom label to null
        vm.onEvent(GlobalSettingsEvent.OpenRenameSandbox(Sandbox.BLUE))
        vm.onEvent(GlobalSettingsEvent.UpdateRenameSandboxDraft("   "))
        vm.onEvent(GlobalSettingsEvent.SubmitRenameSandbox)
        advanceUntilIdle()
        assertNull(vm.state.value.sandboxes.first { it.sandbox == Sandbox.BLUE }.customLabel)
        assertNull(liteAppRepository.getSandboxMetadata().first { it.sandbox == Sandbox.BLUE }.label)

        // Close per-sandbox tasks -> updates active counts & emits NotifyHomeChanged
        effects.clear()
        vm.onEvent(GlobalSettingsEvent.CloseSandboxTasks(Sandbox.BLUE))
        advanceUntilIdle()
        assertEquals(listOf(Sandbox.BLUE), fakeSandboxGateway.closeSandboxTasksCalls)
        assertEquals(0, vm.state.value.sandboxes.first { it.sandbox == Sandbox.BLUE }.activeTaskCount)
        assertEquals(1, vm.state.value.totalActiveBrowserTasks)
        assertTrue(GlobalSettingsEffect.NotifyHomeChanged in effects)
        assertTrue(effects.any { it is GlobalSettingsEffect.ShowToast && it.key == AdminToastKey.TASKS_CLOSED })

        // Close all active tasks
        effects.clear()
        vm.onEvent(GlobalSettingsEvent.CloseAllBrowserTasks)
        advanceUntilIdle()
        assertEquals(1, fakeSandboxGateway.closeAllBrowserTasksCalls)
        assertEquals(0, vm.state.value.totalActiveBrowserTasks)
        assertTrue(GlobalSettingsEffect.NotifyHomeChanged in effects)

        // Clear Storage allowed on INCOGNITO (residual cleanup) and BLUE
        vm.onEvent(GlobalSettingsEvent.RequestClearSandboxStorage(Sandbox.INCOGNITO))
        val incognitoClearModal = vm.state.value.activeModal as? GlobalSettingsModal.ConfirmClearSandbox
        assertNotNull(incognitoClearModal)
        assertEquals(Sandbox.INCOGNITO, incognitoClearModal!!.sandbox)
        assertEquals("Incognito", incognitoClearModal.displayName)
        vm.onEvent(GlobalSettingsEvent.DismissModal)
        assertNull(vm.state.value.activeModal)

        effects.clear()
        fakeSandboxGateway.activeSnapshot = ActiveSandboxTasksSnapshot(
            totalBrowserTasks = 1,
            countsBySandbox = mapOf(Sandbox.BLUE to 1),
        )
        vm.refreshOnHostStart()
        advanceUntilIdle()

        vm.onEvent(GlobalSettingsEvent.RequestClearSandboxStorage(Sandbox.BLUE))
        val clearModal = vm.state.value.activeModal as? GlobalSettingsModal.ConfirmClearSandbox
        assertNotNull(clearModal)
        assertEquals(Sandbox.BLUE, clearModal!!.sandbox)
        assertEquals(1, clearModal.activeTaskCount)

        vm.onEvent(GlobalSettingsEvent.ConfirmClearSandboxStorage(Sandbox.BLUE))
        advanceUntilIdle()
        assertNull(vm.state.value.activeModal)
        assertEquals(listOf(Sandbox.BLUE), fakeSandboxGateway.clearStorageCalls)
        assertEquals(0L, vm.state.value.sandboxes.first { it.sandbox == Sandbox.BLUE }.storageBytes)
        assertEquals(0, vm.state.value.totalActiveBrowserTasks)
        assertTrue(GlobalSettingsEffect.NotifyHomeChanged in effects)
        assertTrue(
            effects.any { it is GlobalSettingsEffect.ShowToast && it.key == AdminToastKey.SANDBOX_CLEARED },
        )

        collectJob.cancel()
    }

    @Test
    fun privacySettings_autofillTrackingClearCacheClearCookiesSslAndResets_invokeGatewaysCorrectly() =
        runTest(testDispatcher) {
            fakeBrowserRoleGateway.autofillSupported = true
            fakeBrowserRoleGateway.openAutofillResult = true
            fakeSandboxGateway.activeSnapshot = ActiveSandboxTasksSnapshot(
                totalBrowserTasks = 4,
                countsBySandbox = mapOf(Sandbox.DEFAULT to 1, Sandbox.BLUE to 2, Sandbox.RED to 1),
            )

            sslOverrideRepositoryStore.grantOverride(
                host = "selfsigned.example",
                spkiSha256 = "a".repeat(64),
                ttlSeconds = 3600L,
                nowMs = fakeClockMs,
            )
            assertTrue(sslOverrideRepositoryStore.isAllowed("selfsigned.example", "a".repeat(64), fakeClockMs))
            prefsRepository.setThrottleDisabled(PrefsKeys.THROTTLE_TOOLTIPS, true)
            prefsRepository.setThrottleDisabled(PrefsKeys.THROTTLE_WEBVIEW_ALERTS, true)

            val vm = createViewModel()
            val effects = mutableListOf<GlobalSettingsEffect>()
            val collectJob = collectEffects(vm, effects)
            advanceUntilIdle()

            assertTrue(vm.state.value.isAutofillSupported)

            // Autofill supported -> opens settings; unsupported -> toast without launch
            vm.onEvent(GlobalSettingsEvent.OpenAutofillSettings)
            runCurrent()
            assertEquals(1, fakeBrowserRoleGateway.openAutofillCalls)
            assertTrue(effects.none { it is GlobalSettingsEffect.ShowToast && it.key == AdminToastKey.AUTOFILL_UNAVAILABLE })

            fakeBrowserRoleGateway.autofillSupported = false
            vm.refreshOnHostStart()
            advanceUntilIdle()
            assertFalse(vm.state.value.isAutofillSupported)
            vm.onEvent(GlobalSettingsEvent.OpenAutofillSettings)
            runCurrent()
            assertEquals(1, fakeBrowserRoleGateway.openAutofillCalls)
            assertTrue(
                effects.any { it is GlobalSettingsEffect.ShowToast && it.key == AdminToastKey.AUTOFILL_UNAVAILABLE },
            )

            // Tracking protection toggle + observed trackingUrlsRemovedCount
            vm.onEvent(GlobalSettingsEvent.SetTrackingProtectionEnabled(true))
            prefsRepository.incrementTrackingUrlsRemovedCount(7L)
            advanceUntilIdle()
            assertTrue(vm.state.value.trackingProtectionEnabled)
            assertTrue(prefsRepository.isTrackingProtectionEnabled())
            assertEquals(7L, vm.state.value.trackingUrlsRemovedCount)

            // Clear Cache -> calls clearGlobalCache without closing tasks
            effects.clear()
            vm.onEvent(GlobalSettingsEvent.RequestClearCache)
            assertEquals(GlobalSettingsModal.ConfirmClearCache, vm.state.value.activeModal)
            vm.onEvent(GlobalSettingsEvent.ConfirmClearCache)
            advanceUntilIdle()
            assertNull(vm.state.value.activeModal)
            assertEquals(1, fakeCleanerGateway.clearCacheCalls)
            assertEquals(0, fakeSandboxGateway.closeAllBrowserTasksCalls)
            assertTrue(effects.any { it is GlobalSettingsEffect.ShowToast && it.key == AdminToastKey.CACHE_CLEARED })

            // Clear Cookies & Site Data -> captures colored tasks in modal, clears data, refreshes snapshot, emits NotifyHomeChanged
            effects.clear()
            vm.onEvent(GlobalSettingsEvent.RequestClearCookiesAndSiteData)
            assertEquals(
                GlobalSettingsModal.ConfirmClearCookiesAndSiteData(activeColoredSandboxTasks = 3),
                vm.state.value.activeModal,
            )
            fakeCleanerGateway.onClearCookies = {
                fakeSandboxGateway.activeSnapshot = ActiveSandboxTasksSnapshot(
                    totalBrowserTasks = 1,
                    countsBySandbox = mapOf(Sandbox.DEFAULT to 1),
                )
                Result.success(Unit)
            }
            vm.onEvent(GlobalSettingsEvent.ConfirmClearCookiesAndSiteData)
            advanceUntilIdle()
            assertNull(vm.state.value.activeModal)
            assertEquals(1, fakeCleanerGateway.clearCookiesCalls)
            assertEquals(1, vm.state.value.totalActiveBrowserTasks)
            assertEquals(0, vm.state.value.sandboxes.first { it.sandbox == Sandbox.BLUE }.activeTaskCount)
            assertTrue(GlobalSettingsEffect.NotifyHomeChanged in effects)
            assertTrue(effects.any { it is GlobalSettingsEffect.ShowToast && it.key == AdminToastKey.COOKIES_CLEARED })

            // Clear SSL Overrides
            effects.clear()
            vm.onEvent(GlobalSettingsEvent.RequestClearSslOverrides)
            assertEquals(GlobalSettingsModal.ConfirmClearSslOverrides, vm.state.value.activeModal)
            vm.onEvent(GlobalSettingsEvent.ConfirmClearSslOverrides)
            advanceUntilIdle()
            assertNull(vm.state.value.activeModal)
            assertFalse(sslOverrideRepositoryStore.isAllowed("selfsigned.example", "a".repeat(64), fakeClockMs))
            assertTrue(
                effects.any { it is GlobalSettingsEffect.ShowToast && it.key == AdminToastKey.SSL_OVERRIDES_CLEARED },
            )

            // Reset Tooltips leaves other warnings intact; Reset Warnings clears all throttle keys
            effects.clear()
            vm.onEvent(GlobalSettingsEvent.ResetTooltips)
            advanceUntilIdle()
            assertFalse(prefsRepository.isThrottleDisabled(PrefsKeys.THROTTLE_TOOLTIPS))
            assertTrue(prefsRepository.isThrottleDisabled(PrefsKeys.THROTTLE_WEBVIEW_ALERTS))
            assertTrue(effects.any { it is GlobalSettingsEffect.ShowToast && it.key == AdminToastKey.TOOLTIPS_RESET })

            effects.clear()
            vm.onEvent(GlobalSettingsEvent.ResetWarnings)
            advanceUntilIdle()
            assertFalse(prefsRepository.isThrottleDisabled(PrefsKeys.THROTTLE_WEBVIEW_ALERTS))
            assertTrue(effects.any { it is GlobalSettingsEffect.ShowToast && it.key == AdminToastKey.WARNINGS_RESET })

            collectJob.cancel()
        }

    @Test
    fun contentBlocker_addListAtomicRollbackToggleDeleteSyncAndCustomCatalogUrl() =
        runTest(testDispatcher) {
            var reloadCalls = 0
            var syncShouldFail = false
            val slowGate = CompletableDeferred<Result<HttpFetchResult>>()

            fakeHttpFetcher.onFetch = { url, _, _, _ ->
                when (url) {
                    "https://lists.example/ads.txt" -> Result.success(
                        HttpFetchResult(
                            statusCode = 200,
                            finalUrl = "https://cdn.lists.example/ads.txt",
                            bodyBytes = "0.0.0.0 ad1.example\n0.0.0.0 ad2.example\n0.0.0.0 localhost\n"
                                .toByteArray(Charsets.UTF_8),
                            contentType = "text/plain",
                        ),
                    )
                    "https://lists.example/cleartext-redir" -> Result.success(
                        HttpFetchResult(
                            statusCode = 200,
                            finalUrl = "http://insecure.example/hosts.txt",
                            bodyBytes = "0.0.0.0 bad.example".toByteArray(Charsets.UTF_8),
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
                    "https://lists.example/parse-error.txt" -> Result.success(
                        HttpFetchResult(
                            statusCode = 200,
                            finalUrl = url,
                            bodyBytes = "CORRUPT_HOSTS_PAYLOAD".toByteArray(Charsets.UTF_8),
                            contentType = "text/plain",
                        ),
                    )
                    "https://lists.example/fail-commit.txt" -> Result.success(
                        HttpFetchResult(
                            statusCode = 200,
                            finalUrl = url,
                            bodyBytes = "0.0.0.0 rollback.example\n".toByteArray(Charsets.UTF_8),
                            contentType = "text/plain",
                        ),
                    )
                    "https://lists.example/slow.txt" -> slowGate.await()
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
                parseHostsTextFn = { raw ->
                    if (raw == "CORRUPT_HOSTS_PAYLOAD") {
                        throw IllegalStateException("Simulated hosts parse failure")
                    }
                    blockerEngine.parseHostsText(raw)
                },
                seedBundledBlockListsIfEmptyFn = {
                    blockListRepository.syncBundledConfig(
                        listOf(
                            BlockListConfigItem(
                                name = "Bundled Base",
                                url = "https://bundled.example/base.txt",
                                enabled = true,
                            ),
                        ),
                    )
                    val bundled = blockListRepository.getAllBlockLists().single()
                    blockListRepository.updateHosts(bundled.id, 1L, "base.bad.example", fakeClockMs)
                },
                ensureContentBlockerHydratedFn = { reloadFromDb() },
                reloadContentBlockerEngineFn = { reloadFromDb() },
                blockedHostCountFn = { blockerEngine.hostCount().toLong() },
                syncContentBlockersFn = {
                    if (syncShouldFail) {
                        Result.failure(IOException("Blocker CDN unreachable"))
                    } else {
                        fakeClockMs += 60_000L
                        val bundled = blockListRepository.getAllBlockLists()
                            .first { it.source == BlockListSource.BUNDLED }
                        blockListRepository.updateHosts(
                            bundled.id,
                            2L,
                            "base.bad.example\nsynced.bad.example",
                            fakeClockMs,
                        )
                        prefsRepository.setContentBlockerLastFetchedMs(fakeClockMs)
                        reloadFromDb()
                    }
                },
            )
            val effects = mutableListOf<GlobalSettingsEffect>()
            val collectJob = collectEffects(vm, effects)
            advanceUntilIdle()

            vm.onEnterContentBlockerScreen()
            advanceUntilIdle()
            assertEquals(1, vm.state.value.blockLists.size)
            assertEquals(1L, vm.state.value.blockedHostCount)
            val bundledList = vm.state.value.blockLists.single()

            // Valid AddBlockList: fetches <= 32 MiB, parses via real Rust ContentBlockerEngine, reloads engine
            effects.clear()
            reloadCalls = 0
            vm.onEvent(GlobalSettingsEvent.OpenAddBlockListModal)
            vm.onEvent(GlobalSettingsEvent.UpdateAddBlockListFields("Custom Ads", "https://lists.example/ads.txt"))
            vm.onEvent(GlobalSettingsEvent.SubmitAddBlockList)
            advanceUntilIdle()

            assertNull(vm.state.value.activeModal)
            assertEquals(HttpFetcher.DEFAULT_MAX_BYTES, fakeHttpFetcher.recordedMaxBytes.last())
            val customList = blockListRepository.getAllBlockLists().single { it.source == BlockListSource.USER }
            assertEquals("https://cdn.lists.example/ads.txt", customList.sourceUrl)
            assertEquals(2L, customList.hostCount)
            assertEquals(3L, vm.state.value.blockedHostCount)
            assertEquals(1, reloadCalls)
            assertTrue(blockerEngine.isHostBlocked("ad1.example", true))
            assertTrue(
                effects.any { it is GlobalSettingsEffect.ShowToast && it.key == AdminToastKey.BLOCKLIST_ADDED },
            )

            // Cleartext post-redirect & empty hosts rejected without DB leak
            val rowCountBeforeErrors = blockListRepository.getAllBlockLists().size
            vm.onEvent(GlobalSettingsEvent.OpenAddBlockListModal)
            vm.onEvent(
                GlobalSettingsEvent.UpdateAddBlockListFields(
                    "Insecure Redir",
                    "https://lists.example/cleartext-redir",
                ),
            )
            vm.onEvent(GlobalSettingsEvent.SubmitAddBlockList)
            advanceUntilIdle()
            assertNotNull((vm.state.value.activeModal as? GlobalSettingsModal.AddBlockList)?.error)
            assertEquals(rowCountBeforeErrors, blockListRepository.getAllBlockLists().size)

            vm.onEvent(GlobalSettingsEvent.UpdateAddBlockListFields("Empty Hosts", "https://lists.example/empty.txt"))
            vm.onEvent(GlobalSettingsEvent.SubmitAddBlockList)
            advanceUntilIdle()
            assertNotNull((vm.state.value.activeModal as? GlobalSettingsModal.AddBlockList)?.error)
            assertEquals(rowCountBeforeErrors, blockListRepository.getAllBlockLists().size)

            vm.onEvent(
                GlobalSettingsEvent.UpdateAddBlockListFields("Parse Error", "https://lists.example/parse-error.txt"),
            )
            vm.onEvent(GlobalSettingsEvent.SubmitAddBlockList)
            advanceUntilIdle()
            assertEquals(
                "Simulated hosts parse failure",
                (vm.state.value.activeModal as? GlobalSettingsModal.AddBlockList)?.error,
            )
            assertEquals(rowCountBeforeErrors, blockListRepository.getAllBlockLists().size)

            // Simulate updateHosts SQL failure after addUserBlockList insert -> NonCancellable deleteById rolls back phantom row
            blockerDriver.execute(
                null,
                """
                CREATE TRIGGER fail_update_hosts BEFORE UPDATE ON BlockList
                WHEN NEW.sourceUrl = 'https://lists.example/fail-commit.txt'
                BEGIN
                    SELECT RAISE(ABORT, 'simulated updateHosts failure');
                END;
                """.trimIndent(),
                0,
            )
            vm.onEvent(
                GlobalSettingsEvent.UpdateAddBlockListFields("Fail Commit", "https://lists.example/fail-commit.txt"),
            )
            vm.onEvent(GlobalSettingsEvent.SubmitAddBlockList)
            advanceUntilIdle()
            assertNotNull((vm.state.value.activeModal as? GlobalSettingsModal.AddBlockList)?.error)
            assertEquals(rowCountBeforeErrors, blockListRepository.getAllBlockLists().size)
            assertTrue(
                blockListRepository.getAllBlockLists()
                    .none { it.sourceUrl == "https://lists.example/fail-commit.txt" },
            )

            // Dismissing modal mid-fetch cancels cleanly with 0 DB rows added
            reloadCalls = 0
            vm.onEvent(GlobalSettingsEvent.UpdateAddBlockListFields("Slow List", "https://lists.example/slow.txt"))
            vm.onEvent(GlobalSettingsEvent.SubmitAddBlockList)
            runCurrent()
            assertTrue((vm.state.value.activeModal as GlobalSettingsModal.AddBlockList).isSubmitting)
            vm.onEvent(GlobalSettingsEvent.DismissModal)
            assertNull(vm.state.value.activeModal)
            slowGate.complete(
                Result.success(
                    HttpFetchResult(200, "https://lists.example/slow.txt", "0.0.0.0 slow.example".toByteArray(), "text/plain"),
                ),
            )
            advanceUntilIdle()
            assertEquals(rowCountBeforeErrors, blockListRepository.getAllBlockLists().size)
            assertEquals(0, reloadCalls)

            // Toggle disabled reloads engine and updates blockedHostCount
            vm.onEvent(GlobalSettingsEvent.ToggleBlockListEnabled(customList.id, enabled = false))
            advanceUntilIdle()
            assertEquals(1L, vm.state.value.blockedHostCount)
            assertFalse(blockerEngine.isHostBlocked("ad1.example", true))

            // Bundled list cannot be deleted; USER list deletion reloads engine
            vm.onEvent(GlobalSettingsEvent.RequestDeleteBlockList(bundledList))
            assertNull(vm.state.value.activeModal)
            vm.onEvent(GlobalSettingsEvent.ConfirmDeleteBlockList(bundledList))
            advanceUntilIdle()
            assertEquals(2, blockListRepository.getAllBlockLists().size)

            effects.clear()
            vm.onEvent(GlobalSettingsEvent.RequestDeleteBlockList(customList))
            assertTrue(vm.state.value.activeModal is GlobalSettingsModal.ConfirmDeleteBlockList)
            vm.onEvent(GlobalSettingsEvent.ConfirmDeleteBlockList(customList))
            advanceUntilIdle()
            assertEquals(1, blockListRepository.getAllBlockLists().size)
            assertTrue(
                effects.any { it is GlobalSettingsEffect.ShowToast && it.key == AdminToastKey.BLOCKLIST_DELETED },
            )

            // RefreshBlockLists syncs & handles failure
            effects.clear()
            vm.onEvent(GlobalSettingsEvent.RefreshBlockLists)
            advanceUntilIdle()
            assertEquals(2L, vm.state.value.blockedHostCount)
            assertEquals(fakeClockMs, vm.state.value.contentBlockerLastFetchedMs)
            assertTrue(
                effects.any { it is GlobalSettingsEffect.ShowToast && it.key == AdminToastKey.BLOCKLIST_SYNCED },
            )

            syncShouldFail = true
            vm.onEvent(GlobalSettingsEvent.RefreshBlockLists)
            advanceUntilIdle()
            assertFalse(vm.state.value.isSyncingBlockLists)
            assertEquals("Blocker CDN unreachable", vm.state.value.blockListErrorMessage)
            vm.onEvent(GlobalSettingsEvent.DismissBlockListError)
            assertNull(vm.state.value.blockListErrorMessage)

            // Custom Content Blockers Catalog URL: rejects cleartext, persists HTTPS, resets to null
            vm.onEvent(GlobalSettingsEvent.OpenCustomBlockerCatalogModal)
            vm.onEvent(GlobalSettingsEvent.UpdateCustomBlockerCatalogDraft("http://evil.example/blockers.json"))
            vm.onEvent(GlobalSettingsEvent.SubmitCustomBlockerCatalogUrl)
            advanceUntilIdle()
            assertNotNull((vm.state.value.activeModal as? GlobalSettingsModal.CustomBlockerCatalogUrl)?.error)
            assertNull(prefsRepository.getCustomContentBlockersUrl())

            effects.clear()
            vm.onEvent(GlobalSettingsEvent.UpdateCustomBlockerCatalogDraft("https://custom.example/blockers.json"))
            vm.onEvent(GlobalSettingsEvent.SubmitCustomBlockerCatalogUrl)
            advanceUntilIdle()
            assertNull(vm.state.value.activeModal)
            assertEquals("https://custom.example/blockers.json", vm.state.value.customContentBlockersUrl)
            assertEquals("https://custom.example/blockers.json", prefsRepository.getCustomContentBlockersUrl())
            assertTrue(
                effects.any { it is GlobalSettingsEffect.ShowToast && it.key == AdminToastKey.CATALOG_UPDATED },
            )

            effects.clear()
            vm.onEvent(GlobalSettingsEvent.ResetCustomBlockerCatalogToBundled)
            advanceUntilIdle()
            assertNull(vm.state.value.customContentBlockersUrl)
            assertNull(prefsRepository.getCustomContentBlockersUrl())
            assertTrue(
                effects.any { it is GlobalSettingsEffect.ShowToast && it.key == AdminToastKey.CATALOG_RESET },
            )

            collectJob.cancel()
        }

    @Test
    fun aboutAndDebug_sevenTapUnlockDiagnosticsAndVacuum() = runTest(testDispatcher) {
        liteAppRepository.upsertLiteApp(
            LiteApp(key = "app-1", name = "One", startUrl = "https://one.example/"),
        )
        liteAppRepository.insertEndpoint(
            Endpoint(
                liteAppKey = "app-1",
                role = EndpointRole.FEED,
                url = "https://one.example/rss.xml",
                name = "Feed",
            ),
        )
        liteAppRepository.insertTag("News")
        feedRepository.insertEntries(
            "https://one.example/rss.xml",
            listOf(FeedEntry(title = "Breaking", url = "https://one.example/1")),
        )
        userAgentPresetRepository.syncBundledPresets(
            listOf(BundledUserAgentItem("Linux", "Mozilla/5.0 (X11; Linux x86_64)")),
        )
        blockListRepository.syncBundledConfig(
            listOf(BlockListConfigItem(name = "Base", url = "https://base.example/hosts.txt", enabled = true)),
        )
        prefsRepository.incrementTimesLaunched()
        prefsRepository.incrementTimesLaunched()
        fakeCleanerGateway.totalCacheBytes = 65_536L
        fakeWorkGateway.periodicWorkSummaries = listOf(
            PeriodicWorkStatusUi("NotificationsWork", "ENQUEUED"),
            PeriodicWorkStatusUi("ContentBlockerFetcher", "SUCCEEDED"),
        )

        val outOfOrderIo = OutOfOrderIoDispatcher(testDispatcher)
        val vm = createViewModel(
            ioDispatcher = outOfOrderIo,
            blockedHostCountFn = { 42L },
            dbFileSizesProvider = { mapOf("litebox.db" to 12_288L, "prefs.db" to 4_096L) },
            iconCountProvider = { 3 },
            appVersionName = "1.4.0",
            appVersionCode = 140,
        )
        val effects = mutableListOf<GlobalSettingsEffect>()
        val collectJob = collectEffects(vm, effects)
        advanceUntilIdle()

        assertEquals("1.4.0", vm.state.value.appVersionName)
        assertEquals(140, vm.state.value.appVersionCode)
        assertEquals("0.1.0", vm.state.value.rustCoreVersion)

        // 7 taps emit NavigateToDebug and reset debugTapCount
        repeat(6) { idx ->
            vm.onEvent(GlobalSettingsEvent.TapAboutVersion)
            assertEquals(idx + 1, vm.state.value.debugTapCount)
        }
        assertTrue(GlobalSettingsEffect.NavigateToDebug !in effects)
        vm.onEvent(GlobalSettingsEvent.TapAboutVersion)
        runCurrent()
        assertEquals(0, vm.state.value.debugTapCount)
        assertEquals(1, effects.count { it == GlobalSettingsEffect.NavigateToDebug })

        // Long-press also unlocks Debug
        vm.onEvent(GlobalSettingsEvent.LongPressAboutVersion)
        runCurrent()
        assertEquals(2, effects.count { it == GlobalSettingsEffect.NavigateToDebug })

        // OpenSourceLicenses modal & CopyColorHex
        vm.onEvent(GlobalSettingsEvent.OpenOpenSourceLicenses)
        assertEquals(GlobalSettingsModal.OpenSourceLicenses, vm.state.value.activeModal)
        vm.onEvent(GlobalSettingsEvent.DismissModal)
        assertNull(vm.state.value.activeModal)

        vm.onEvent(GlobalSettingsEvent.CopyColorHex("  #007FEF  "))
        runCurrent()
        assertTrue(GlobalSettingsEffect.CopyToClipboard("#007FEF") in effects)
        assertTrue(effects.any { it is GlobalSettingsEffect.ShowToast && it.key == AdminToastKey.HEX_COPIED })

        // Enter Debug screen populates all local diagnostics off-Main
        vm.onEnterDebugScreen()
        advanceUntilIdle()

        val diag = vm.state.value.diagnostics
        assertFalse(diag.isLoading)
        assertEquals("1.4.0", diag.appVersionName)
        assertEquals(140, diag.appVersionCode)
        assertEquals("0.1.0", diag.rustCoreVersion)
        assertEquals("example.co.uk", diag.pslSampleResult)
        assertEquals(2L, diag.timesLaunched)
        assertEquals(1, diag.liteAppCount)
        assertEquals(1, diag.endpointCount)
        assertEquals(1, diag.tagCount)
        assertEquals(1, diag.unacknowledgedEntryCount)
        assertEquals(1, diag.blockListCount)
        assertEquals(42L, diag.blockedHostCount)
        assertEquals(1, diag.userAgentPresetCount)
        assertEquals(mapOf("litebox.db" to 12_288L, "prefs.db" to 4_096L), diag.dbFileSizesBytes)
        assertEquals(65_536L, diag.totalCacheBytes)
        assertEquals(3, diag.iconFileCount)
        assertEquals(2, diag.periodicWorkStatuses.size)
        assertFalse(diag.isVacuuming)

        // CompactDatabase runs VACUUM cleanly
        effects.clear()
        vm.onEvent(GlobalSettingsEvent.CompactDatabase)
        advanceUntilIdle()
        assertFalse(vm.state.value.diagnostics.isVacuuming)
        assertTrue(
            effects.any { it is GlobalSettingsEffect.ShowToast && it.key == AdminToastKey.DATABASE_COMPACTED },
        )

        // FIFO write queue orders writes cleanly even under LIFO IO dispatcher, and clears safely on ViewModelStore.clear()
        outOfOrderIo.reverseQueuedBlocks = true
        vm.onEvent(GlobalSettingsEvent.SetToolbarPosition(ToolbarPosition.BOTTOM))
        vm.onEvent(GlobalSettingsEvent.SetToolbarPosition(ToolbarPosition.TOP))
        outOfOrderIo.drainLifoUntilIdle { advanceUntilIdle() }
        assertEquals(ToolbarPosition.TOP, prefsRepository.getToolbarPosition())

        outOfOrderIo.reverseQueuedBlocks = true
        vm.onEvent(GlobalSettingsEvent.SetGesturesEnabled(true))
        runCurrent()
        activeStores.last().clear()
        outOfOrderIo.drainLifoUntilIdle { advanceUntilIdle() }
        assertFalse(prefsRepository.isGesturesEnabled())

        collectJob.cancel()
    }

    @Test
    fun blockListMutations_concurrentRefresh_retriesInsteadOfOverwritingWithStaleSnapshot() =
        runTest(testDispatcher) {
            fakeHttpFetcher.onFetch = { url, _, _, _ ->
                if (url == "https://lists.example/added.txt") {
                    Result.success(
                        HttpFetchResult(
                            statusCode = 200,
                            finalUrl = url,
                            bodyBytes = "0.0.0.0 added.example\n".toByteArray(Charsets.UTF_8),
                            contentType = "text/plain",
                        ),
                    )
                } else {
                    Result.failure(IOException("Unexpected URL: $url"))
                }
            }

            var refreshGate: CompletableDeferred<Unit>? = null
            var refreshEnteredGate: CompletableDeferred<Unit>? = null

            val vm = createViewModel(
                seedBundledBlockListsIfEmptyFn = {
                    blockListRepository.syncBundledConfig(
                        listOf(
                            BlockListConfigItem(
                                name = "Bundled Base",
                                url = "https://bundled.example/base.txt",
                                enabled = true,
                            ),
                        ),
                    )
                    blockListRepository.addUserBlockList(
                        name = "User List",
                        sourceUrl = "https://user.example/list.txt",
                    )
                },
                blockedHostCountFn = {
                    val activeGate = refreshGate
                    if (activeGate != null) {
                        refreshGate = null
                        refreshEnteredGate?.complete(Unit)
                        activeGate.await()
                    }
                    blockerEngine.hostCount().toLong()
                },
            )
            advanceUntilIdle()

            vm.onEnterContentBlockerScreen()
            advanceUntilIdle()
            val userList = vm.state.value.blockLists.first { it.source == BlockListSource.USER }
            assertTrue(userList.enabled)

            // 1. ToggleBlockListEnabled during in-flight refresh forces refresh retry
            val toggleEntered = CompletableDeferred<Unit>()
            val toggleRelease = CompletableDeferred<Unit>()
            refreshEnteredGate = toggleEntered
            refreshGate = toggleRelease

            vm.refreshOnHostStart()
            runCurrent()
            toggleEntered.await()

            vm.onEvent(GlobalSettingsEvent.ToggleBlockListEnabled(userList.id, enabled = false))
            runCurrent()
            assertFalse(vm.state.value.blockLists.first { it.id == userList.id }.enabled)

            toggleRelease.complete(Unit)
            advanceUntilIdle()
            assertFalse(vm.state.value.blockLists.first { it.id == userList.id }.enabled)
            assertFalse(blockListRepository.getAllBlockLists().first { it.id == userList.id }.enabled)

            // 2. ConfirmDeleteBlockList during in-flight refresh forces refresh retry
            val deleteEntered = CompletableDeferred<Unit>()
            val deleteRelease = CompletableDeferred<Unit>()
            refreshEnteredGate = deleteEntered
            refreshGate = deleteRelease

            vm.refreshOnHostStart()
            runCurrent()
            deleteEntered.await()

            vm.onEvent(GlobalSettingsEvent.ConfirmDeleteBlockList(userList))
            runCurrent()
            assertEquals(1, blockListRepository.getAllBlockLists().size)

            deleteRelease.complete(Unit)
            advanceUntilIdle()
            assertEquals(1, vm.state.value.blockLists.size)
            assertTrue(vm.state.value.blockLists.none { it.id == userList.id })

            // 3. AddBlockList (commitValidatedBlockList) during in-flight refresh forces refresh retry
            val addEntered = CompletableDeferred<Unit>()
            val addRelease = CompletableDeferred<Unit>()
            refreshEnteredGate = addEntered
            refreshGate = addRelease

            vm.refreshOnHostStart()
            runCurrent()
            addEntered.await()

            vm.onEvent(GlobalSettingsEvent.OpenAddBlockListModal)
            vm.onEvent(GlobalSettingsEvent.UpdateAddBlockListFields("Added", "https://lists.example/added.txt"))
            vm.onEvent(GlobalSettingsEvent.SubmitAddBlockList)
            runCurrent()
            assertEquals(2, blockListRepository.getAllBlockLists().size)

            addRelease.complete(Unit)
            advanceUntilIdle()
            assertEquals(2, vm.state.value.blockLists.size)
            assertTrue(vm.state.value.blockLists.any { it.sourceUrl == "https://lists.example/added.txt" })
        }

    @Test
    fun loadDebugDiagnostics_concurrentVacuumStartAndCompletion_preservesLiveIsVacuuming() =
        runTest(testDispatcher) {
            var iconGate: CompletableDeferred<Int>? = null
            var iconStarted: CompletableDeferred<Unit>? = null
            var dbSizesGate: CompletableDeferred<Map<String, Long>>? = null
            var dbSizesStarted: CompletableDeferred<Unit>? = null

            val vm = createViewModel(
                iconCountProvider = {
                    val activeGate = iconGate
                    if (activeGate != null) {
                        iconGate = null
                        iconStarted?.complete(Unit)
                        activeGate.await()
                    } else {
                        0
                    }
                },
                dbFileSizesProvider = {
                    val activeGate = dbSizesGate
                    if (activeGate != null) {
                        dbSizesGate = null
                        dbSizesStarted?.complete(Unit)
                        activeGate.await()
                    } else {
                        emptyMap()
                    }
                },
            )
            advanceUntilIdle()

            // Case A: CompactDatabase starts while loadDebugDiagnostics is suspended -> isVacuuming stays true
            val firstDiagStarted = CompletableDeferred<Unit>()
            val firstDiagRelease = CompletableDeferred<Int>()
            iconStarted = firstDiagStarted
            iconGate = firstDiagRelease

            vm.onEnterDebugScreen()
            runCurrent()
            firstDiagStarted.await()
            assertFalse(vm.state.value.diagnostics.isVacuuming)

            val vacuumSizeStarted = CompletableDeferred<Unit>()
            val vacuumSizeRelease = CompletableDeferred<Map<String, Long>>()
            dbSizesStarted = vacuumSizeStarted
            dbSizesGate = vacuumSizeRelease

            vm.onEvent(GlobalSettingsEvent.CompactDatabase)
            runCurrent()
            vacuumSizeStarted.await()
            assertTrue(vm.state.value.diagnostics.isVacuuming)

            firstDiagRelease.complete(7)
            runCurrent()
            assertFalse(vm.state.value.diagnostics.isLoading)
            assertEquals(7, vm.state.value.diagnostics.iconFileCount)
            assertTrue(vm.state.value.diagnostics.isVacuuming)

            // Case B: RefreshDebugDiagnostics starts while vacuuming, then vacuum finishes before refresh applies
            val secondDiagStarted = CompletableDeferred<Unit>()
            val secondDiagRelease = CompletableDeferred<Int>()
            iconStarted = secondDiagStarted
            iconGate = secondDiagRelease

            vm.onEvent(GlobalSettingsEvent.RefreshDebugDiagnostics)
            runCurrent()
            secondDiagStarted.await()
            assertTrue(vm.state.value.diagnostics.isVacuuming)

            vacuumSizeRelease.complete(mapOf("litebox.db" to 8_192L))
            runCurrent()
            assertFalse(vm.state.value.diagnostics.isVacuuming)

            secondDiagRelease.complete(9)
            advanceUntilIdle()
            assertFalse(vm.state.value.diagnostics.isLoading)
            assertEquals(9, vm.state.value.diagnostics.iconFileCount)
            assertFalse(vm.state.value.diagnostics.isVacuuming)
        }

    @Test
    fun sandboxGovernance_enabledToggleProcessRamMonitorReaperConfigAndIncognitoResidualCleanup() =
        runTest(testDispatcher) {
            liteAppRepository.upsertSandboxMetadata(
                SandboxMetadata(sandbox = Sandbox.BLUE, label = "Work", enabled = true),
            )
            liteAppRepository.upsertSandboxMetadata(
                SandboxMetadata(sandbox = Sandbox.RED, label = "Social", enabled = false),
            )
            sslOverrideRepositoryStore.grantOverride(
                host = "blue.selfsigned.example",
                spkiSha256 = "a".repeat(64),
                ttlSeconds = 3600L,
                nowMs = fakeClockMs,
                sandbox = Sandbox.BLUE,
            )
            sslOverrideRepositoryStore.grantOverride(
                host = "red.selfsigned.example",
                spkiSha256 = "b".repeat(64),
                ttlSeconds = 3600L,
                nowMs = fakeClockMs,
                sandbox = Sandbox.RED,
            )
            fakeSandboxGateway.storageBytesBySandbox[Sandbox.INCOGNITO] = 4_096L
            fakeSandboxGateway.storageBytesBySandbox[Sandbox.BLUE] = 16_384L
            fakeSandboxGateway.activeSnapshot = ActiveSandboxTasksSnapshot(
                totalBrowserTasks = 2,
                countsBySandbox = mapOf(Sandbox.BLUE to 1, Sandbox.INCOGNITO to 1),
            )
            fakeSandboxGateway.runningProcesses = mapOf(
                Sandbox.BLUE to SandboxProcessInfo(
                    sandbox = Sandbox.BLUE,
                    pid = 1001,
                    isForeground = false,
                    rssBytes = 50_000_000L,
                    lastActiveMs = fakeClockMs - 10_000L,
                ),
                Sandbox.DEFAULT to SandboxProcessInfo(
                    sandbox = Sandbox.DEFAULT,
                    pid = 1000,
                    isForeground = true,
                    rssBytes = 30_000_000L,
                    lastActiveMs = fakeClockMs,
                ),
            )

            val vm = createViewModel()
            val effects = mutableListOf<GlobalSettingsEffect>()
            val collectJob = collectEffects(vm, effects)
            advanceUntilIdle()

            vm.onEnterSandboxesScreen()
            advanceUntilIdle()

            assertEquals(2, vm.state.value.totalRunningSandboxProcesses)
            assertEquals(80_000_000L, vm.state.value.totalRunningRssBytes)
            assertEquals(4, vm.state.value.sandboxMaxConcurrentProcesses)
            assertEquals(30, vm.state.value.sandboxIdleTimeoutMinutes)

            val blueUi = vm.state.value.sandboxes.first { it.sandbox == Sandbox.BLUE }
            assertTrue(blueUi.enabled)
            assertTrue(blueUi.isProcessRunning)
            assertFalse(blueUi.isProcessForeground)
            assertEquals(50_000_000L, blueUi.processRssBytes)

            val redUi = vm.state.value.sandboxes.first { it.sandbox == Sandbox.RED }
            assertFalse(redUi.enabled)

            val incognitoUi = vm.state.value.sandboxes.first { it.sandbox == Sandbox.INCOGNITO }
            assertEquals(4_096L, incognitoUi.storageBytes)

            // ConfirmClearSandboxStorage(INCOGNITO) clears Incognito storage & emits SANDBOX_CLEARED
            effects.clear()
            vm.onEvent(GlobalSettingsEvent.RequestClearSandboxStorage(Sandbox.INCOGNITO))
            assertEquals(Sandbox.INCOGNITO, (vm.state.value.activeModal as? GlobalSettingsModal.ConfirmClearSandbox)?.sandbox)
            vm.onEvent(GlobalSettingsEvent.ConfirmClearSandboxStorage(Sandbox.INCOGNITO))
            advanceUntilIdle()
            assertTrue(Sandbox.INCOGNITO in fakeSandboxGateway.clearStorageCalls)
            assertEquals(0L, vm.state.value.sandboxes.first { it.sandbox == Sandbox.INCOGNITO }.storageBytes)
            assertTrue(
                effects.any {
                    it is GlobalSettingsEffect.ShowToast &&
                        it.key == AdminToastKey.SANDBOX_CLEARED &&
                        it.arg == "Incognito"
                },
            )

            // ConfirmClearSandboxStorage(BLUE) revokes BLUE SSL overrides ONLY, keeping RED intact
            effects.clear()
            vm.onEvent(GlobalSettingsEvent.ConfirmClearSandboxStorage(Sandbox.BLUE))
            advanceUntilIdle()
            assertFalse(sslOverrideRepositoryStore.isAllowed("blue.selfsigned.example", "a".repeat(64), fakeClockMs, Sandbox.BLUE))
            assertTrue(sslOverrideRepositoryStore.isAllowed("red.selfsigned.example", "b".repeat(64), fakeClockMs, Sandbox.RED))

            // SetSandboxEnabled ignores DEFAULT/INCOGNITO, updates BLUE optimistically + persists
            effects.clear()
            vm.onEvent(GlobalSettingsEvent.SetSandboxEnabled(Sandbox.DEFAULT, false))
            vm.onEvent(GlobalSettingsEvent.SetSandboxEnabled(Sandbox.INCOGNITO, false))
            advanceUntilIdle()
            assertTrue(vm.state.value.sandboxes.first { it.sandbox == Sandbox.DEFAULT }.enabled)
            assertTrue(vm.state.value.sandboxes.first { it.sandbox == Sandbox.INCOGNITO }.enabled)
            assertTrue(effects.none { it is GlobalSettingsEffect.ShowToast && it.key == AdminToastKey.SANDBOX_UPDATED })

            vm.onEvent(GlobalSettingsEvent.SetSandboxEnabled(Sandbox.BLUE, false))
            assertFalse(vm.state.value.sandboxes.first { it.sandbox == Sandbox.BLUE }.enabled)
            advanceUntilIdle()
            val persistedBlue = liteAppRepository.getSandboxMetadata().first { it.sandbox == Sandbox.BLUE }
            assertFalse(persistedBlue.enabled)
            assertEquals("Work", persistedBlue.label)
            assertTrue(GlobalSettingsEffect.NotifyHomeChanged in effects)
            assertTrue(effects.any { it is GlobalSettingsEffect.ShowToast && it.key == AdminToastKey.SANDBOX_UPDATED })

            // StopSandboxProcess ignores DEFAULT, stops BLUE and refreshes snapshot
            effects.clear()
            vm.onEvent(GlobalSettingsEvent.StopSandboxProcess(Sandbox.DEFAULT))
            advanceUntilIdle()
            assertTrue(fakeSandboxGateway.stopProcessCalls.isEmpty())

            vm.onEvent(GlobalSettingsEvent.StopSandboxProcess(Sandbox.BLUE))
            advanceUntilIdle()
            assertEquals(listOf(Sandbox.BLUE), fakeSandboxGateway.stopProcessCalls)
            assertFalse(vm.state.value.sandboxes.first { it.sandbox == Sandbox.BLUE }.isProcessRunning)
            assertEquals(1, vm.state.value.totalRunningSandboxProcesses)
            assertEquals(30_000_000L, vm.state.value.totalRunningRssBytes)
            assertTrue(GlobalSettingsEffect.NotifyHomeChanged in effects)
            assertTrue(effects.any { it is GlobalSettingsEffect.ShowToast && it.key == AdminToastKey.SANDBOX_PROCESS_STOPPED })

            // ReapIdleSandboxProcesses -> SANDBOX_NO_IDLE_PROCESSES when empty, SANDBOX_IDLE_REAPED(count) when > 0
            effects.clear()
            fakeSandboxGateway.nextReapReport = SandboxReapReport(emptyList())
            vm.onEvent(GlobalSettingsEvent.ReapIdleSandboxProcesses)
            advanceUntilIdle()
            assertFalse(vm.state.value.isReapingIdleSandboxes)
            assertTrue(effects.any { it is GlobalSettingsEffect.ShowToast && it.key == AdminToastKey.SANDBOX_NO_IDLE_PROCESSES })

            effects.clear()
            fakeSandboxGateway.runningProcesses = mapOf(
                Sandbox.GREEN to SandboxProcessInfo(Sandbox.GREEN, 2001, isForeground = false, rssBytes = 40_000_000L),
            )
            fakeSandboxGateway.nextReapReport = SandboxReapReport(reapedSandboxes = listOf(Sandbox.GREEN))
            vm.onEvent(GlobalSettingsEvent.ReapIdleSandboxProcesses)
            advanceUntilIdle()
            assertTrue(GlobalSettingsEffect.NotifyHomeChanged in effects)
            assertTrue(
                effects.any {
                    it is GlobalSettingsEffect.ShowToast &&
                        it.key == AdminToastKey.SANDBOX_IDLE_REAPED &&
                        it.arg == "1"
                },
            )

            // MaxSandboxProcessesPicker & SandboxIdleTimeoutPicker normalize + persist to PrefsRepository
            effects.clear()
            vm.onEvent(GlobalSettingsEvent.OpenMaxSandboxProcessesPicker)
            assertEquals(
                GlobalSettingsModal.MaxSandboxProcessesPicker(selectedLimit = 4),
                vm.state.value.activeModal,
            )
            vm.onEvent(GlobalSettingsEvent.SelectMaxSandboxProcesses(99))
            advanceUntilIdle()
            assertNull(vm.state.value.activeModal)
            assertEquals(10, vm.state.value.sandboxMaxConcurrentProcesses)
            assertEquals(10, prefsRepository.getSandboxMaxConcurrentProcesses())
            assertTrue(effects.any { it is GlobalSettingsEffect.ShowToast && it.key == AdminToastKey.PREF_UPDATED })

            effects.clear()
            vm.onEvent(GlobalSettingsEvent.OpenSandboxIdleTimeoutPicker)
            assertEquals(
                GlobalSettingsModal.SandboxIdleTimeoutPicker(selectedMinutes = 30),
                vm.state.value.activeModal,
            )
            vm.onEvent(GlobalSettingsEvent.SelectSandboxIdleTimeout(3))
            advanceUntilIdle()
            assertNull(vm.state.value.activeModal)
            assertEquals(5, vm.state.value.sandboxIdleTimeoutMinutes)
            assertEquals(5, prefsRepository.getSandboxIdleTimeoutMinutes())
            assertTrue(effects.any { it is GlobalSettingsEffect.ShowToast && it.key == AdminToastKey.PREF_UPDATED })

            collectJob.cancel()
        }

    private fun createViewModel(
        parseHostsTextFn: suspend (String) -> ParsedHostsResult = { raw -> blockerEngine.parseHostsText(raw) },
        seedBundledBlockListsIfEmptyFn: suspend () -> Unit = {},
        ensureContentBlockerHydratedFn: suspend () -> Result<Unit> = { Result.success(Unit) },
        reloadContentBlockerEngineFn: suspend () -> Result<Unit> = { Result.success(Unit) },
        blockedHostCountFn: suspend () -> Long = { blockerEngine.hostCount().toLong() },
        syncContentBlockersFn: suspend () -> Result<Unit> = { Result.success(Unit) },
        coreVersionFn: () -> String = ::liteboxCoreVersion,
        effectiveTldPlusOneFn: (String) -> String? = { host -> blockerEngine.effectiveTldPlusOne(host) },
        dbFileSizesProvider: suspend () -> Map<String, Long> = { emptyMap() },
        iconCountProvider: suspend () -> Int = { 0 },
        appVersionName: String = "1.0.0",
        appVersionCode: Int = 1,
        ioDispatcher: CoroutineDispatcher = testDispatcher,
    ): GlobalSettingsViewModel {
        val liteBoxDb = DatabaseFactory.createLiteBoxDatabase(liteBoxDriver)
        val prefsDb = DatabaseFactory.createPrefsDatabase(prefsDriver)
        val blockerDb = DatabaseFactory.createContentBlockerDatabase(blockerDriver)
        val liteRepo = LiteAppRepository(liteBoxDb, liteBoxDriver, ioDispatcher)
        val blockerRepo = BlockListRepository(blockerDb, ioDispatcher)
        val uaRepo = UserAgentPresetRepository(liteBoxDb, ioDispatcher)
        val feedRepo = FeedRepository(liteBoxDb, ioDispatcher)
        val prefsRepo = PrefsRepository(prefsDb, ioDispatcher = ioDispatcher)

        val store = ViewModelStore().also { activeStores += it }
        val factory = object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                require(modelClass.isAssignableFrom(GlobalSettingsViewModel::class.java))
                return requireNotNull(
                    modelClass.cast(
                        GlobalSettingsViewModel(
                            liteAppRepository = liteRepo,
                            blockListRepository = blockerRepo,
                            userAgentPresetRepository = uaRepo,
                            feedRepository = feedRepo,
                            prefsRepository = prefsRepo,
                            httpFetcher = fakeHttpFetcher,
                            sandboxRuntimeGateway = fakeSandboxGateway,
                            webDataCleanerGateway = fakeCleanerGateway,
                            browserRoleGateway = fakeBrowserRoleGateway,
                            workScheduleGateway = fakeWorkGateway,
                            parseHostsTextFn = parseHostsTextFn,
                            seedBundledBlockListsIfEmptyFn = seedBundledBlockListsIfEmptyFn,
                            ensureContentBlockerHydratedFn = ensureContentBlockerHydratedFn,
                            reloadContentBlockerEngineFn = reloadContentBlockerEngineFn,
                            blockedHostCountFn = blockedHostCountFn,
                            syncContentBlockersFn = syncContentBlockersFn,
                            coreVersionFn = coreVersionFn,
                            effectiveTldPlusOneFn = effectiveTldPlusOneFn,
                            dbFileSizesProvider = dbFileSizesProvider,
                            iconCountProvider = iconCountProvider,
                            appVersionName = appVersionName,
                            appVersionCode = appVersionCode,
                            ioDispatcher = ioDispatcher,
                            defaultDispatcher = testDispatcher,
                            clock = { fakeClockMs },
                            sandboxPolicyRepository = SandboxPolicyRepository(
                                liteBoxDb,
                                ioDispatcher,
                                clockMs = { fakeClockMs },
                            ),
                            sslOverrideRepositoryStore = SslOverrideRepositoryStore(liteBoxDb, ioDispatcher),
                            sandboxConfigTransferGateway = fakeSandboxConfigTransferGateway,
                            biometricCapabilityGateway = fakeBiometricGateway,
                        ),
                    ),
                )
            }
        }
        return ViewModelProvider(store, factory)[GlobalSettingsViewModel::class.java]
    }

    @Test
    fun customContainersCrudAndJsonTransferAndClearCookiesCombinedTaskCount() = runTest(testDispatcher) {
        val vm = createViewModel()
        val effects = mutableListOf<GlobalSettingsEffect>()
        val collectJob = collectEffects(vm, effects)
        vm.onEnterSandboxesScreen()
        advanceUntilIdle()

        // Create Custom Container
        vm.onEvent(GlobalSettingsEvent.OpenCreateCustomProfileModal)
        vm.onEvent(GlobalSettingsEvent.UpdateCustomProfileFields("Work Mail", "#2979ff"))
        vm.onEvent(GlobalSettingsEvent.SubmitCustomProfile)
        advanceUntilIdle()

        assertNull(vm.state.value.activeModal)
        val created = vm.state.value.customProfiles.single()
        assertEquals("profile.work-mail", created.profile.profileId)
        assertEquals("Work Mail", created.profile.displayName)
        assertEquals("#2979FF", created.profile.colorHex)
        assertTrue(effects.any { it is GlobalSettingsEffect.ShowToast && it.key == AdminToastKey.CUSTOM_PROFILE_CREATED })
        assertTrue(GlobalSettingsEffect.NotifyHomeChanged in effects)

        // Assign a Lite-App and active tasks to both colored OS sandbox and custom container
        liteAppRepository.upsertLiteApp(
            LiteApp(key = "work-app", name = "Work App", startUrl = "https://work.example/", sandbox = created.profile.profileId),
        )
        fakeSandboxGateway.activeSnapshot = ActiveSandboxTasksSnapshot(
            totalBrowserTasks = 2,
            countsBySandbox = mapOf(Sandbox.BLUE to 2),
        )
        fakeSandboxGateway.customTasksByProfile[created.profile.profileId] = 3
        vm.onEnterSandboxesScreen()
        advanceUntilIdle()

        // ConfirmClearCookiesAndSiteData reports combined colored + custom task count (2 + 3 = 5)
        vm.onEvent(GlobalSettingsEvent.RequestClearCookiesAndSiteData)
        val confirmClear = vm.state.value.activeModal as? GlobalSettingsModal.ConfirmClearCookiesAndSiteData
        assertNotNull(confirmClear)
        assertEquals(5, confirmClear!!.activeColoredSandboxTasks)
        vm.onEvent(GlobalSettingsEvent.DismissModal)

        // Rename & toggle Custom Container
        effects.clear()
        vm.onEvent(GlobalSettingsEvent.OpenEditCustomProfileModal(created.profile))
        vm.onEvent(GlobalSettingsEvent.UpdateCustomProfileFields("Corp Mail", "#388E3C"))
        vm.onEvent(GlobalSettingsEvent.SubmitCustomProfile)
        advanceUntilIdle()
        assertEquals("Corp Mail", vm.state.value.customProfiles.single().profile.displayName)
        assertEquals("#388E3C", vm.state.value.customProfiles.single().profile.colorHex)
        assertTrue(effects.any { it is GlobalSettingsEffect.ShowToast && it.key == AdminToastKey.CUSTOM_PROFILE_UPDATED })

        vm.onEvent(GlobalSettingsEvent.SetCustomProfileEnabled(created.profile.profileId, false))
        advanceUntilIdle()
        assertFalse(vm.state.value.customProfiles.single().profile.enabled)

        // Export Sandbox Config JSON
        effects.clear()
        sandboxPolicyRepository.upsertPolicy(
            SandboxPolicy(
                sandboxId = SandboxId.BuiltIn(Sandbox.BLUE),
                proxy = SandboxProxyConfig(ProxyScheme.SOCKS5, "127.0.0.1", 9050),
                flagSecure = true,
            ),
        )
        sandboxPolicyRepository.upsertDomainRule(
            SandboxDomainRule(hostPattern = "*.work.example", sandboxId = SandboxId.CustomProfile(created.profile.profileId)),
        )
        vm.onEvent(GlobalSettingsEvent.RequestExportSandboxConfig)
        runCurrent()
        assertEquals(
            GlobalSettingsEffect.LaunchExportSandboxConfigJson(GlobalSettingsViewModel.DEFAULT_SANDBOX_BACKUP_FILE_NAME),
            effects.last(),
        )
        vm.onEvent(GlobalSettingsEvent.OnExportSandboxConfigUriSelected("content://backup/sandboxes.json"))
        advanceUntilIdle()
        assertEquals("content://backup/sandboxes.json", fakeSandboxConfigTransferGateway.lastWrittenUri)
        val exportedJson = fakeSandboxConfigTransferGateway.lastWrittenPayload
        assertNotNull(exportedJson)
        val decodedExport = SandboxConfigBackupCodec.decodeAndNormalize(exportedJson!!).getOrThrow().backup
        assertEquals(1, decodedExport.customProfiles.size)
        assertEquals(1, decodedExport.domainRules.size)
        assertTrue(effects.any { it is GlobalSettingsEffect.ShowToast && it.key == AdminToastKey.SANDBOX_BACKUP_EXPORTED })

        // Import Sandbox Config JSON (additive merge via SandboxPolicyRepository.importConfigBackup)
        effects.clear()
        val importBackup = SandboxConfigBackup(
            customProfiles = listOf(
                CustomSandboxProfile(profileId = "profile.banking", displayName = "Banking", colorHex = "#B71C1C"),
            ),
            policies = listOf(
                SandboxPolicy(
                    sandboxId = SandboxId.CustomProfile("profile.banking"),
                    ephemeral = true,
                    requireAuth = true,
                    outboundMode = OutboundContainmentMode.ROUTE_TO_INCOGNITO,
                ),
            ),
            domainRules = listOf(
                SandboxDomainRule(hostPattern = "bank.example", sandboxId = SandboxId.CustomProfile("profile.banking")),
            ),
        )
        fakeSandboxConfigTransferGateway.nextReadResult = Result.success(SandboxConfigBackupCodec.encode(importBackup))
        vm.onEvent(GlobalSettingsEvent.OnImportSandboxConfigUriSelected("content://backup/import.json"))
        advanceUntilIdle()

        assertEquals(2, vm.state.value.customProfiles.size)
        assertTrue(sandboxPolicyRepository.getPolicy(SandboxId.CustomProfile("profile.banking")).requireAuth)
        assertEquals(2, sandboxPolicyRepository.observeAllDomainRules().first().size)
        assertTrue(effects.any { it is GlobalSettingsEffect.ShowToast && it.key == AdminToastKey.SANDBOX_BACKUP_RESTORED })

        // Delete Custom Container clears LiteApp.sandbox and storage
        effects.clear()
        vm.onEvent(GlobalSettingsEvent.RequestDeleteCustomProfile(created.profile))
        assertTrue(vm.state.value.activeModal is GlobalSettingsModal.ConfirmDeleteCustomProfile)
        vm.onEvent(GlobalSettingsEvent.ConfirmDeleteCustomProfile(created.profile.profileId))
        advanceUntilIdle()

        assertEquals(1, vm.state.value.customProfiles.size)
        assertNull(liteAppRepository.getByKey("work-app")?.sandbox)
        assertTrue(SandboxId.CustomProfile(created.profile.profileId) in fakeSandboxGateway.clearStorageIds)
        assertTrue(effects.any { it is GlobalSettingsEffect.ShowToast && it.key == AdminToastKey.CUSTOM_PROFILE_DELETED })

        // 64-profile limit emits CUSTOM_PROFILE_LIMIT_REACHED
        while (sandboxPolicyRepository.getCustomProfiles().size < SandboxId.MAX_CUSTOM_PROFILES) {
            val idx = sandboxPolicyRepository.getCustomProfiles().size + 1
            sandboxPolicyRepository.createCustomProfile("Container $idx", "#2979FF")
        }
        vm.onEnterSandboxesScreen()
        advanceUntilIdle()
        effects.clear()
        vm.onEvent(GlobalSettingsEvent.OpenCreateCustomProfileModal)
        vm.onEvent(GlobalSettingsEvent.UpdateCustomProfileFields("Overflow", "#2979FF"))
        vm.onEvent(GlobalSettingsEvent.SubmitCustomProfile)
        advanceUntilIdle()
        assertTrue(
            effects.any { it is GlobalSettingsEffect.ShowToast && it.key == AdminToastKey.CUSTOM_PROFILE_LIMIT_REACHED },
        )

        collectJob.cancel()
    }

    @Test
    fun confirmDeleteCustomProfile_clearStorageFailure_abortsDbDeleteAndEmitsOperationFailed() = runTest(testDispatcher) {
        val vm = createViewModel()
        val effects = mutableListOf<GlobalSettingsEffect>()
        val collectJob = collectEffects(vm, effects)

        val created = sandboxPolicyRepository.createCustomProfile("Work Vault", "#1976D2")
        liteAppRepository.upsertLiteApp(
            LiteApp(
                key = "work-app",
                name = "Work App",
                startUrl = "https://work.example/",
                sandbox = created.profileId,
            ),
        )
        vm.onEnterSandboxesScreen()
        advanceUntilIdle()

        fakeSandboxGateway.nextClearStorageForIdResult =
            Result.failure(IllegalStateException("BrowserActivity teardown timed out"))
        effects.clear()

        vm.onEvent(GlobalSettingsEvent.RequestDeleteCustomProfile(created))
        assertTrue(vm.state.value.activeModal is GlobalSettingsModal.ConfirmDeleteCustomProfile)
        vm.onEvent(GlobalSettingsEvent.ConfirmDeleteCustomProfile(created.profileId))
        advanceUntilIdle()

        // DB row & Lite-App assignment must stay intact when storage wipe fails.
        assertEquals(listOf(created.profileId), sandboxPolicyRepository.getCustomProfiles().map { it.profileId })
        assertEquals(created.profileId, liteAppRepository.getByKey("work-app")?.sandbox)
        assertEquals(listOf(created.profileId), vm.state.value.customProfiles.map { it.profile.profileId })
        assertNull(vm.state.value.activeModal)
        assertTrue(effects.any { it is GlobalSettingsEffect.ShowToast && it.key == AdminToastKey.OPERATION_FAILED })
        assertFalse(effects.any { it is GlobalSettingsEffect.ShowToast && it.key == AdminToastKey.CUSTOM_PROFILE_DELETED })
        assertFalse(GlobalSettingsEffect.NotifyHomeChanged in effects)

        collectJob.cancel()
    }

    private fun TestScope.collectEffects(
        vm: GlobalSettingsViewModel,
        target: MutableList<GlobalSettingsEffect>,
    ): Job = collectFlow(vm.effects, target)

    private class FakeSandboxConfigTransferGateway : SandboxConfigTransferGateway {
        var lastWrittenUri: String? = null
        var lastWrittenPayload: String? = null
        var nextWriteResult: Result<Unit> = Result.success(Unit)
        var nextReadResult: Result<String> = Result.failure(IllegalStateException("No payload configured"))

        override suspend fun writeJsonToUri(uriString: String, jsonPayload: String): Result<Unit> {
            lastWrittenUri = uriString
            lastWrittenPayload = jsonPayload
            return nextWriteResult
        }

        override suspend fun readJsonFromUri(uriString: String): Result<String> = nextReadResult
    }

    private class FakeWebDataCleanerGateway : WebDataCleanerGateway {
        var clearCacheCalls = 0
        var clearCookiesCalls = 0
        var totalCacheBytes = 0L
        var onClearCookies: suspend () -> Result<Unit> = { Result.success(Unit) }

        override suspend fun clearGlobalCache(): Result<Unit> {
            clearCacheCalls++
            totalCacheBytes = 0L
            return Result.success(Unit)
        }

        override suspend fun clearGlobalCookiesAndSiteData(): Result<Unit> {
            clearCookiesCalls++
            return onClearCookies()
        }

        override suspend fun computeTotalCacheBytes(): Long = totalCacheBytes
    }

    private class FakeBrowserRoleGateway : BrowserRoleGateway {
        var defaultBrowser = false
        var canRequestDefaultBrowser = true
        var requestDefaultBrowserResult = true
        var autofillSupported = true
        var openAutofillResult = true
        var requestDefaultBrowserCalls = 0
        var openAutofillCalls = 0

        override fun isDefaultBrowser(): Boolean = defaultBrowser
        override fun canRequestDefaultBrowserRole(): Boolean = canRequestDefaultBrowser
        override fun requestDefaultBrowserRole(): Boolean {
            requestDefaultBrowserCalls++
            return requestDefaultBrowserResult
        }

        override fun isAutofillSupported(): Boolean = autofillSupported
        override fun openAutofillSettings(): Boolean {
            openAutofillCalls++
            return openAutofillResult
        }
    }

    private class FakeWorkScheduleGateway : WorkScheduleGateway {
        val rescheduleCalls = mutableListOf<Pair<Boolean, Long>>()
        var manualSyncCalls = 0
        var onTriggerManualSync: suspend () -> ManualFeedSyncResult = {
            ManualFeedSyncResult.Completed(insertedCount = 0, notifiedCount = 0)
        }
        var periodicWorkSummaries = emptyList<PeriodicWorkStatusUi>()

        override suspend fun rescheduleNotifications(enabled: Boolean, frequencySec: Long) {
            rescheduleCalls += enabled to frequencySec
        }

        override suspend fun triggerManualFeedSync(): ManualFeedSyncResult {
            manualSyncCalls++
            return onTriggerManualSync()
        }

        override suspend fun getPeriodicWorkSummaries(): List<PeriodicWorkStatusUi> = periodicWorkSummaries
    }
}
