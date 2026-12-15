package ai.id.vasperalabs.litebox.feature.admin.useragent

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import ai.id.vasperalabs.litebox.core.database.DomainUserAgentRuleRepository
import ai.id.vasperalabs.litebox.core.database.LiteAppRepository
import ai.id.vasperalabs.litebox.core.database.UserAgentPresetRepository
import ai.id.vasperalabs.litebox.core.database.litebox.LiteBoxDatabase
import ai.id.vasperalabs.litebox.core.model.BundledUserAgentItem
import ai.id.vasperalabs.litebox.core.model.CoreWebViewSettings
import ai.id.vasperalabs.litebox.core.model.DEFAULT_LITE_APP_KEY
import ai.id.vasperalabs.litebox.core.model.DomainUserAgentRule
import ai.id.vasperalabs.litebox.core.model.DomainUserAgentRuleValidator
import ai.id.vasperalabs.litebox.core.model.LiteApp
import ai.id.vasperalabs.litebox.core.model.UserAgentCategoryFilter
import ai.id.vasperalabs.litebox.core.model.UserAgentConfigBackup
import ai.id.vasperalabs.litebox.core.model.UserAgentConfigBackupCodec
import ai.id.vasperalabs.litebox.core.model.UserAgentSource
import ai.id.vasperalabs.litebox.core.prefs.PrefsRepository
import ai.id.vasperalabs.litebox.feature.admin.AdminToastKey
import ai.id.vasperalabs.litebox.feature.admin.PauseableIoDispatcher
import ai.id.vasperalabs.litebox.feature.admin.collectFlow
import ai.id.vasperalabs.litebox.feature.admin.openInMemoryLiteBoxDb
import ai.id.vasperalabs.litebox.feature.admin.openInMemoryPrefsDb
import uniffi.litebox_core.resolveUserAgentWithMode
import ai.id.vasperalabs.litebox.feature.admin.UserAgentConfigTransferGateway
import kotlinx.coroutines.CompletableDeferred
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
import org.junit.Test
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class UserAgentAdminViewModelTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var liteBoxDriver: JdbcSqliteDriver
    private lateinit var prefsDriver: JdbcSqliteDriver
    private lateinit var liteBoxDb: LiteBoxDatabase
    private lateinit var liteAppRepository: LiteAppRepository
    private lateinit var userAgentPresetRepository: UserAgentPresetRepository
    private lateinit var domainUserAgentRuleRepository: DomainUserAgentRuleRepository
    private lateinit var prefsRepository: PrefsRepository
    private lateinit var fakeTransferGateway: FakeUserAgentConfigTransferGateway
    private val activeStores = mutableListOf<ViewModelStore>()
    private var fakeClockMs: Long = 1_750_000_000_000L

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        val liteBox = openInMemoryLiteBoxDb()
        val prefs = openInMemoryPrefsDb()
        liteBoxDriver = liteBox.driver
        prefsDriver = prefs.driver
        liteBoxDb = liteBox.db
        val prefsDb = prefs.db

        liteAppRepository = LiteAppRepository(liteBoxDb, liteBoxDriver, testDispatcher)
        userAgentPresetRepository = UserAgentPresetRepository(liteBoxDb, testDispatcher)
        domainUserAgentRuleRepository = DomainUserAgentRuleRepository(liteBoxDb, testDispatcher, clockMs = { fakeClockMs })
        prefsRepository = PrefsRepository(prefsDb, ioDispatcher = testDispatcher)
        fakeTransferGateway = FakeUserAgentConfigTransferGateway()
    }

    @After
    fun tearDown() {
        activeStores.forEach { it.clear() }
        activeStores.clear()
        Dispatchers.resetMain()
        liteBoxDriver.close()
        prefsDriver.close()
    }

    @Test
    fun onEnterScreen_seedsBundledPresetsWhenEmptyAndLoadsInitialSnapshot() = runTest(testDispatcher) {
        val chromeDesktopUa =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        liteAppRepository.updateSettings(
            DEFAULT_LITE_APP_KEY,
            CoreWebViewSettings(userAgent = chromeDesktopUa, desktopMode = false, textZoom = 120),
        )
        domainUserAgentRuleRepository.upsertRule(
            DomainUserAgentRule(hostPattern = "*.reddit.com", userAgent = chromeDesktopUa, enabled = true),
        )
        prefsRepository.setCustomUserAgentsUrl("https://cdn.example.com/user-agents.json")
        prefsRepository.setUserAgentPresetsLastSyncedMs(1_740_000_000_000L)

        var seedCalls = 0
        val vm = createViewModel(
            seedBundledUserAgentsIfEmptyFn = {
                seedCalls++
                userAgentPresetRepository.syncBundledPresets(
                    listOf(
                        BundledUserAgentItem("Chrome on Linux (Desktop)", chromeDesktopUa),
                        BundledUserAgentItem(
                            "Firefox on Android (Mobile)",
                            "Mozilla/5.0 (Android 14; Mobile; rv:136.0) Gecko/136.0 Firefox/136.0",
                        ),
                    ),
                )
            },
        )

        vm.onEnterScreen()
        advanceUntilIdle()

        assertEquals(1, seedCalls)
        val state = vm.state.value
        assertFalse(state.isLoading)
        assertEquals(chromeDesktopUa, state.defaultUserAgent)
        assertFalse(state.defaultDesktopMode)
        assertTrue(state.oauthUaCompatEnabled)
        assertEquals(1, state.domainRules.size)
        assertEquals("*.reddit.com", state.domainRules.single().hostPattern)
        assertEquals("https://cdn.example.com/user-agents.json", state.customCatalogUrl)
        assertEquals(1_740_000_000_000L, state.lastSyncedMs)
        assertEquals(2, state.presets.size)
        assertEquals(chromeDesktopUa, state.preview?.userAgent)
        assertTrue(state.preview?.sendClientHints == true)

        // Second entry when bundled presets already exist should not re-seed
        vm.onEnterScreen()
        advanceUntilIdle()
        assertEquals(1, seedCalls)
    }

    @Test
    fun selectDefaultUserAgentAndToggleDesktopMode_persistsToDefaultLiteAppAndUpdatesPreview() =
        runTest(testDispatcher) {
            val firefoxMobileUa = "Mozilla/5.0 (Android 14; Mobile; rv:136.0) Gecko/136.0 Firefox/136.0"
            liteAppRepository.updateSettings(
                DEFAULT_LITE_APP_KEY,
                CoreWebViewSettings(
                    userAgent = CoreWebViewSettings.USER_AGENT_MOBILE,
                    desktopMode = false,
                    textZoom = 135,
                    saveData = true,
                ),
            )

            val vm = createViewModel()
            vm.onEnterScreen()
            advanceUntilIdle()

            // Select custom/Firefox mobile default UA
            vm.onEvent(UserAgentAdminEvent.SelectDefaultUserAgent(firefoxMobileUa))
            advanceUntilIdle()

            assertEquals(firefoxMobileUa, vm.state.value.defaultUserAgent)
            assertFalse(vm.state.value.defaultDesktopMode)
            assertEquals(firefoxMobileUa, vm.state.value.preview?.userAgent)
            assertFalse(vm.state.value.preview?.sendClientHints ?: true)
            assertTrue(vm.state.value.preview?.hideUserAgentData == true)

            val persistedAfterUa = liteAppRepository.getSettings(DEFAULT_LITE_APP_KEY)
            assertEquals(firefoxMobileUa, persistedAfterUa.userAgent)
            assertFalse(persistedAfterUa.desktopMode)
            assertEquals(135, persistedAfterUa.textZoom)
            assertTrue(persistedAfterUa.saveData)

            // Toggle Desktop Mode ON -> overrides mobile preview & persists non-destructively
            vm.onEvent(UserAgentAdminEvent.SetDefaultDesktopMode(true))
            advanceUntilIdle()

            assertTrue(vm.state.value.defaultDesktopMode)
            assertEquals(firefoxMobileUa, vm.state.value.defaultUserAgent)
            assertTrue(vm.state.value.preview?.desktopModeOverride == true)
            assertTrue(vm.state.value.preview?.sendClientHints == true)
            val persistedAfterDesktop = liteAppRepository.getSettings(DEFAULT_LITE_APP_KEY)
            assertEquals(firefoxMobileUa, persistedAfterDesktop.userAgent)
            assertTrue(persistedAfterDesktop.desktopMode)

            // Toggle Desktop Mode OFF -> restores Firefox Mobile UA preview
            vm.onEvent(UserAgentAdminEvent.SetDefaultDesktopMode(false))
            advanceUntilIdle()

            assertFalse(vm.state.value.defaultDesktopMode)
            assertEquals(firefoxMobileUa, vm.state.value.preview?.userAgent)
            assertFalse(vm.state.value.preview?.desktopModeOverride ?: true)
            assertFalse(liteAppRepository.getSettings(DEFAULT_LITE_APP_KEY).desktopMode)
        }

    @Test
    fun toggleOAuthCompat_updatesStateAndPersistsToPrefsRepository() = runTest(testDispatcher) {
        val vm = createViewModel()
        vm.onEnterScreen()
        advanceUntilIdle()

        assertTrue(vm.state.value.oauthUaCompatEnabled)
        assertTrue(prefsRepository.isOAuthUaCompatEnabled())

        vm.onEvent(UserAgentAdminEvent.SetOAuthUaCompatEnabled(false))
        advanceUntilIdle()
        assertFalse(vm.state.value.oauthUaCompatEnabled)
        assertFalse(prefsRepository.isOAuthUaCompatEnabled())

        vm.onEvent(UserAgentAdminEvent.SetOAuthUaCompatEnabled(true))
        advanceUntilIdle()
        assertTrue(vm.state.value.oauthUaCompatEnabled)
        assertTrue(prefsRepository.isOAuthUaCompatEnabled())
    }

    @Test
    fun domainRulesCrud_validatesNormalizesUpdatesTogglesDeletesAndEnforcesMax200() =
        runTest(testDispatcher) {
            val vm = createViewModel()
            val effects = mutableListOf<UserAgentAdminEffect>()
            val collectJob = collectEffects(vm, effects)

            vm.onEnterScreen()
            advanceUntilIdle()

            // Invalid host pattern "*.com" surfaces inline error without dismissing modal
            vm.onEvent(UserAgentAdminEvent.OpenAddDomainRuleModal)
            vm.onEvent(UserAgentAdminEvent.UpdateDomainRuleFields("*.com", "CustomUA/1.0"))
            vm.onEvent(UserAgentAdminEvent.SubmitDomainRule)
            advanceUntilIdle()

            val invalidModal = vm.state.value.activeModal as? UserAgentAdminModal.EditDomainRule
            assertNotNull(invalidModal)
            assertNotNull(invalidModal?.error)
            assertTrue(domainUserAgentRuleRepository.getAllRules().isEmpty())

            // Valid "*.Reddit.COM." + CRLF UA saves normalized rule and emits toast
            vm.onEvent(UserAgentAdminEvent.UpdateDomainRuleFields(" *.Reddit.COM. ", "CustomReddit/1.0\r\nApp"))
            vm.onEvent(UserAgentAdminEvent.SubmitDomainRule)
            advanceUntilIdle()

            assertNull(vm.state.value.activeModal)
            assertEquals(1, vm.state.value.domainRules.size)
            val savedRule = vm.state.value.domainRules.single()
            assertEquals("*.reddit.com", savedRule.hostPattern)
            assertEquals("CustomReddit/1.0 App", savedRule.userAgent)
            assertTrue(savedRule.enabled)
            assertTrue(
                effects.any {
                    it is UserAgentAdminEffect.ShowToast &&
                        it.key == AdminToastKey.UA_RULE_SAVED &&
                        it.arg == "*.reddit.com"
                },
            )

            // Duplicate host pattern via Add modal updates existing rule without creating duplicate
            vm.onEvent(UserAgentAdminEvent.OpenAddDomainRuleModal)
            vm.onEvent(UserAgentAdminEvent.UpdateDomainRuleFields("*.reddit.com", "CustomReddit/2.0"))
            vm.onEvent(UserAgentAdminEvent.SubmitDomainRule)
            advanceUntilIdle()

            assertNull(vm.state.value.activeModal)
            assertEquals(1, vm.state.value.domainRules.size)
            assertEquals("CustomReddit/2.0", vm.state.value.domainRules.single().userAgent)

            // Toggle enable/disable persists
            vm.onEvent(UserAgentAdminEvent.ToggleDomainRuleEnabled("*.reddit.com", false))
            advanceUntilIdle()
            assertFalse(vm.state.value.domainRules.single().enabled)
            assertFalse(domainUserAgentRuleRepository.getAllRules().single().enabled)

            // Delete removes rule
            vm.onEvent(UserAgentAdminEvent.RequestDeleteDomainRule(vm.state.value.domainRules.single()))
            assertTrue(vm.state.value.activeModal is UserAgentAdminModal.ConfirmDeleteDomainRule)
            vm.onEvent(UserAgentAdminEvent.ConfirmDeleteDomainRule(vm.state.value.domainRules.single()))
            advanceUntilIdle()

            assertNull(vm.state.value.activeModal)
            assertTrue(vm.state.value.domainRules.isEmpty())
            assertTrue(domainUserAgentRuleRepository.getAllRules().isEmpty())
            assertTrue(
                effects.any {
                    it is UserAgentAdminEffect.ShowToast && it.key == AdminToastKey.UA_RULE_DELETED
                },
            )

            // Exceeding 200 rules surfaces inline error without dismissing modal
            val maxRules = (1..DomainUserAgentRuleValidator.MAX_RULES).map { idx ->
                DomainUserAgentRule(
                    hostPattern = "site$idx.example.com",
                    userAgent = "RuleUA/$idx",
                    enabled = true,
                )
            }
            domainUserAgentRuleRepository.mergeImportedRules(maxRules)
            vm.onEnterScreen()
            advanceUntilIdle()
            assertEquals(DomainUserAgentRuleValidator.MAX_RULES, vm.state.value.domainRules.size)

            vm.onEvent(UserAgentAdminEvent.OpenAddDomainRuleModal)
            vm.onEvent(UserAgentAdminEvent.UpdateDomainRuleFields("overflow.example.com", "OverflowUA/1.0"))
            vm.onEvent(UserAgentAdminEvent.SubmitDomainRule)
            advanceUntilIdle()

            val overflowModal = vm.state.value.activeModal as? UserAgentAdminModal.EditDomainRule
            assertNotNull(overflowModal)
            assertNotNull(overflowModal?.error)
            assertEquals(DomainUserAgentRuleValidator.MAX_RULES, domainUserAgentRuleRepository.getAllRules().size)

            collectJob.cancel()
        }

    @Test
    fun customCatalogUrl_rejectsCleartextHttpAcceptsHttpsSyncsNowAndResets() = runTest(testDispatcher) {
        var syncCalls = 0
        var shouldFailSync = false
        val syncedCatalogItems = mutableListOf(
            BundledUserAgentItem("Bundled Desktop", "Mozilla/5.0 (X11; Linux x86_64) Chrome/131.0.0.0"),
        )
        val vm = createViewModel(
            syncUserAgentsNowFn = {
                syncCalls++
                if (shouldFailSync) {
                    Result.failure(IOException("Network offline"))
                } else {
                    userAgentPresetRepository.syncBundledPresets(syncedCatalogItems)
                    prefsRepository.setUserAgentPresetsLastSyncedMs(fakeClockMs)
                    Result.success(Unit)
                }
            },
        )
        val effects = mutableListOf<UserAgentAdminEffect>()
        val collectJob = collectEffects(vm, effects)

        vm.onEnterScreen()
        advanceUntilIdle()

        // Reject cleartext http://evil.example/ua.json
        vm.onEvent(UserAgentAdminEvent.OpenCustomCatalogUrlModal)
        vm.onEvent(UserAgentAdminEvent.UpdateCustomCatalogUrlDraft("http://evil.example/ua.json"))
        vm.onEvent(UserAgentAdminEvent.SubmitCustomCatalogUrl)
        advanceUntilIdle()

        val errorModal = vm.state.value.activeModal as? UserAgentAdminModal.CustomCatalogUrl
        assertNotNull(errorModal)
        assertNotNull(errorModal?.error)
        assertNull(prefsRepository.getCustomUserAgentsUrl())
        assertEquals(0, syncCalls)

        // Accept valid https:// URL -> saves, triggers syncUserAgentsNowFn, updates lastSyncedMs
        fakeClockMs = 1_750_000_123_000L
        vm.onEvent(UserAgentAdminEvent.UpdateCustomCatalogUrlDraft("https://custom.example.com/ua.json"))
        vm.onEvent(UserAgentAdminEvent.SubmitCustomCatalogUrl)
        advanceUntilIdle()

        assertNull(vm.state.value.activeModal)
        assertEquals("https://custom.example.com/ua.json", vm.state.value.customCatalogUrl)
        assertEquals("https://custom.example.com/ua.json", prefsRepository.getCustomUserAgentsUrl())
        assertEquals(1, syncCalls)
        assertEquals(1_750_000_123_000L, vm.state.value.lastSyncedMs)
        assertEquals(1, vm.state.value.presets.size)
        assertTrue(effects.any { it == UserAgentAdminEffect.ShowToast(AdminToastKey.UA_CATALOG_UPDATED) })

        // Sync Now updates lastSyncedMs and refreshes presets
        effects.clear()
        fakeClockMs = 1_750_000_456_000L
        syncedCatalogItems.add(
            BundledUserAgentItem("Remote Mobile", "Mozilla/5.0 (Linux; Android 10; K) Mobile Safari/537.36"),
        )
        vm.onEvent(UserAgentAdminEvent.SyncCatalogNow)
        advanceUntilIdle()

        assertEquals(2, syncCalls)
        assertEquals(1_750_000_456_000L, vm.state.value.lastSyncedMs)
        assertEquals(2, vm.state.value.presets.size)
        assertTrue(effects.any { it == UserAgentAdminEffect.ShowToast(AdminToastKey.UA_CATALOG_UPDATED) })

        // Failed sync surfaces catalogError and OPERATION_FAILED
        effects.clear()
        shouldFailSync = true
        vm.onEvent(UserAgentAdminEvent.SyncCatalogNow)
        advanceUntilIdle()
        assertFalse(vm.state.value.isSyncingCatalog)
        assertNotNull(vm.state.value.catalogError)
        assertTrue(effects.any { it == UserAgentAdminEffect.ShowToast(AdminToastKey.OPERATION_FAILED) })

        // Reset clears URL and re-syncs
        effects.clear()
        shouldFailSync = false
        fakeClockMs = 1_750_000_789_000L
        vm.onEvent(UserAgentAdminEvent.ResetCustomCatalogToBundled)
        advanceUntilIdle()

        assertNull(vm.state.value.customCatalogUrl)
        assertNull(prefsRepository.getCustomUserAgentsUrl())
        assertEquals(4, syncCalls)
        assertEquals(1_750_000_789_000L, vm.state.value.lastSyncedMs)
        assertNull(vm.state.value.catalogError)
        assertTrue(effects.any { it == UserAgentAdminEffect.ShowToast(AdminToastKey.UA_CATALOG_RESET) })

        collectJob.cancel()
    }

    @Test
    fun syncCatalogNow_cancelledByResetOrCustomUrl_doesNotClobberReplacementSyncOrSetSpuriousError() =
        runTest(testDispatcher) {
            val gates = ArrayDeque<CompletableDeferred<Unit>>()
            var syncCalls = 0
            val vm = createViewModel(
                syncUserAgentsNowFn = {
                    syncCalls++
                    val gate = gates.removeFirstOrNull()
                    gate?.await()
                    userAgentPresetRepository.syncBundledPresets(
                        listOf(
                            BundledUserAgentItem(
                                "Synced #$syncCalls",
                                "Mozilla/5.0 (Linux; Android 10; K) Chrome/131.0.0.$syncCalls Mobile Safari/537.36",
                            ),
                        ),
                    )
                    prefsRepository.setUserAgentPresetsLastSyncedMs(fakeClockMs)
                    Result.success(Unit)
                },
            )
            val effects = mutableListOf<UserAgentAdminEffect>()
            val collectJob = collectEffects(vm, effects)

            vm.onEnterScreen()
            advanceUntilIdle()

            // 1. In-flight SyncCatalogNow cancelled by ResetCustomCatalogToBundled
            val firstSyncGate = CompletableDeferred<Unit>()
            val resetSyncGate = CompletableDeferred<Unit>()
            gates.addLast(firstSyncGate)
            gates.addLast(resetSyncGate)

            vm.onEvent(UserAgentAdminEvent.SyncCatalogNow)
            runCurrent()
            assertEquals(1, syncCalls)
            assertTrue(vm.state.value.isSyncingCatalog)
            assertNull(vm.state.value.catalogError)

            fakeClockMs = 1_750_000_800_000L
            vm.onEvent(UserAgentAdminEvent.ResetCustomCatalogToBundled)
            runCurrent()

            // Cancelled firstSyncJob has unwound through finally; replacement reset sync is still active.
            assertTrue(vm.state.value.isSyncingCatalog)
            assertNull(vm.state.value.catalogError)
            assertFalse(effects.any { it == UserAgentAdminEffect.ShowToast(AdminToastKey.OPERATION_FAILED) })

            resetSyncGate.complete(Unit)
            advanceUntilIdle()

            assertEquals(2, syncCalls)
            assertFalse(vm.state.value.isSyncingCatalog)
            assertNull(vm.state.value.catalogError)
            assertNull(vm.state.value.customCatalogUrl)
            assertEquals(1_750_000_800_000L, vm.state.value.lastSyncedMs)
            assertEquals(listOf("Synced #2"), vm.state.value.presets.map { it.title })
            assertTrue(effects.any { it == UserAgentAdminEffect.ShowToast(AdminToastKey.UA_CATALOG_RESET) })
            assertFalse(effects.any { it == UserAgentAdminEffect.ShowToast(AdminToastKey.OPERATION_FAILED) })

            // 2. In-flight SyncCatalogNow cancelled by SubmitCustomCatalogUrl
            effects.clear()
            val thirdSyncGate = CompletableDeferred<Unit>()
            val customUrlSyncGate = CompletableDeferred<Unit>()
            gates.addLast(thirdSyncGate)
            gates.addLast(customUrlSyncGate)

            vm.onEvent(UserAgentAdminEvent.SyncCatalogNow)
            runCurrent()
            assertEquals(3, syncCalls)
            assertTrue(vm.state.value.isSyncingCatalog)

            fakeClockMs = 1_750_000_900_000L
            vm.onEvent(UserAgentAdminEvent.OpenCustomCatalogUrlModal)
            vm.onEvent(UserAgentAdminEvent.UpdateCustomCatalogUrlDraft("https://override.example.com/ua.json"))
            vm.onEvent(UserAgentAdminEvent.SubmitCustomCatalogUrl)
            runCurrent()

            assertNull(vm.state.value.activeModal)
            assertTrue(vm.state.value.isSyncingCatalog)
            assertNull(vm.state.value.catalogError)
            assertFalse(effects.any { it == UserAgentAdminEffect.ShowToast(AdminToastKey.OPERATION_FAILED) })

            customUrlSyncGate.complete(Unit)
            advanceUntilIdle()

            assertEquals(4, syncCalls)
            assertFalse(vm.state.value.isSyncingCatalog)
            assertNull(vm.state.value.catalogError)
            assertEquals("https://override.example.com/ua.json", vm.state.value.customCatalogUrl)
            assertEquals(1_750_000_900_000L, vm.state.value.lastSyncedMs)
            assertEquals(listOf("Synced #4"), vm.state.value.presets.map { it.title })
            assertTrue(effects.any { it == UserAgentAdminEffect.ShowToast(AdminToastKey.UA_CATALOG_UPDATED) })
            assertFalse(effects.any { it == UserAgentAdminEffect.ShowToast(AdminToastKey.OPERATION_FAILED) })

            collectJob.cancel()
        }

    @Test
    fun presetCrudAndFiltering_propagatesEditToLiteAppsDefaultAndRules_andResetsOnDelete() =
        runTest(testDispatcher) {
            val bundledDesktopUa = "Mozilla/5.0 (X11; Linux x86_64) Chrome/131.0.0.0 Safari/537.36"
            val bundledMobileUa = "Mozilla/5.0 (Android 14; Mobile; rv:136.0) Gecko/136.0 Firefox/136.0"
            val initialCustomUa = "MyWorkBrowser/1.0 (Linux; x86_64)"
            val updatedCustomUa = "MyWorkBrowser/2.0 (Linux; x86_64)"
            val unrelatedUa = "UnrelatedBrowser/1.0"

            userAgentPresetRepository.syncBundledPresets(
                listOf(
                    BundledUserAgentItem("Chrome Linux", bundledDesktopUa),
                    BundledUserAgentItem("Firefox Android", bundledMobileUa),
                ),
            )
            userAgentPresetRepository.addUserPreset("Work Chrome", initialCustomUa)

            liteAppRepository.updateSettings(
                DEFAULT_LITE_APP_KEY,
                CoreWebViewSettings(userAgent = initialCustomUa, desktopMode = false),
            )
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = "app_1",
                    name = "App One",
                    startUrl = "https://one.example.com",
                    settings = CoreWebViewSettings(userAgent = initialCustomUa, desktopMode = true),
                ),
            )
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = "app_2",
                    name = "App Two",
                    startUrl = "https://two.example.com",
                    settings = CoreWebViewSettings(userAgent = initialCustomUa, desktopMode = false),
                ),
            )
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = "app_3",
                    name = "App Three",
                    startUrl = "https://three.example.com",
                    settings = CoreWebViewSettings(userAgent = unrelatedUa, desktopMode = false),
                ),
            )
            domainUserAgentRuleRepository.upsertRule(
                DomainUserAgentRule(hostPattern = "work.example.com", userAgent = initialCustomUa, enabled = true),
            )

            val vm = createViewModel()
            val effects = mutableListOf<UserAgentAdminEffect>()
            val collectJob = collectEffects(vm, effects)
            vm.onEnterScreen()
            advanceUntilIdle()

            // Category filter + search query updates filteredPresets cleanly
            assertEquals(3, vm.state.value.filteredPresets.size)
            vm.onEvent(UserAgentAdminEvent.SelectCategory(UserAgentCategoryFilter.MOBILE))
            assertEquals(listOf("Firefox Android"), vm.state.value.filteredPresets.map { it.title })
            vm.onEvent(UserAgentAdminEvent.SelectCategory(UserAgentCategoryFilter.CUSTOM))
            assertEquals(listOf("Work Chrome"), vm.state.value.filteredPresets.map { it.title })
            vm.onEvent(UserAgentAdminEvent.SelectCategory(UserAgentCategoryFilter.ALL))
            vm.onEvent(UserAgentAdminEvent.UpdateSearchQuery("firefox"))
            assertEquals(listOf("Firefox Android"), vm.state.value.filteredPresets.map { it.title })
            vm.onEvent(UserAgentAdminEvent.UpdateSearchQuery(""))

            // Validation rejects blank title, >64 char title, control chars, and duplicate UA
            vm.onEvent(UserAgentAdminEvent.OpenAddUserAgentPresetModal)
            vm.onEvent(UserAgentAdminEvent.UpdateUserAgentPresetFields("x".repeat(65), "NewUA/1.0"))
            vm.onEvent(UserAgentAdminEvent.SubmitUserAgentPreset)
            assertNotNull((vm.state.value.activeModal as? UserAgentAdminModal.EditUserAgentPreset)?.error)

            vm.onEvent(UserAgentAdminEvent.UpdateUserAgentPresetFields("Bad\u0007Title", "NewUA/1.0"))
            vm.onEvent(UserAgentAdminEvent.SubmitUserAgentPreset)
            assertNotNull((vm.state.value.activeModal as? UserAgentAdminModal.EditUserAgentPreset)?.error)

            vm.onEvent(UserAgentAdminEvent.UpdateUserAgentPresetFields("Dup", initialCustomUa))
            vm.onEvent(UserAgentAdminEvent.SubmitUserAgentPreset)
            assertNotNull((vm.state.value.activeModal as? UserAgentAdminModal.EditUserAgentPreset)?.error)
            vm.onEvent(UserAgentAdminEvent.DismissModal)

            // Edit USER preset -> propagates to sibling Lite-Apps, DEFAULT, and DomainUserAgentRules
            val userPreset = vm.state.value.presets.first { it.source == UserAgentSource.USER }
            vm.onEvent(UserAgentAdminEvent.OpenEditUserAgentPresetModal(userPreset))
            vm.onEvent(UserAgentAdminEvent.UpdateUserAgentPresetFields("Work Chrome v2", updatedCustomUa))
            vm.onEvent(UserAgentAdminEvent.SubmitUserAgentPreset)
            advanceUntilIdle()

            assertNull(vm.state.value.activeModal)
            assertEquals(updatedCustomUa, liteAppRepository.getSettings(DEFAULT_LITE_APP_KEY).userAgent)
            assertEquals(updatedCustomUa, liteAppRepository.getSettings("app_1").userAgent)
            assertTrue(liteAppRepository.getSettings("app_1").desktopMode)
            assertEquals(updatedCustomUa, liteAppRepository.getSettings("app_2").userAgent)
            assertEquals(unrelatedUa, liteAppRepository.getSettings("app_3").userAgent)
            assertEquals(updatedCustomUa, domainUserAgentRuleRepository.getAllRules().single().userAgent)
            assertEquals(updatedCustomUa, vm.state.value.defaultUserAgent)
            assertEquals(updatedCustomUa, vm.state.value.preview?.userAgent)
            assertTrue(
                effects.any {
                    it == UserAgentAdminEffect.ShowToast(AdminToastKey.UA_PRESET_SAVED, "Work Chrome v2")
                },
            )

            // Delete USER preset -> resets affected Lite-Apps & DEFAULT to Mobile while keeping domain rule & app_3
            val editedPreset = vm.state.value.presets.first { it.id == userPreset.id }
            vm.onEvent(UserAgentAdminEvent.RequestDeleteUserAgentPreset(editedPreset))
            advanceUntilIdle()

            val confirmModal = vm.state.value.activeModal as? UserAgentAdminModal.ConfirmDeleteUserAgentPreset
            assertNotNull(confirmModal)
            assertEquals(3, confirmModal?.affectedLiteAppCount)

            vm.onEvent(UserAgentAdminEvent.ConfirmDeleteUserAgentPreset(editedPreset))
            advanceUntilIdle()

            assertNull(vm.state.value.activeModal)
            assertEquals(
                CoreWebViewSettings.USER_AGENT_MOBILE,
                liteAppRepository.getSettings(DEFAULT_LITE_APP_KEY).userAgent,
            )
            assertEquals(CoreWebViewSettings.USER_AGENT_MOBILE, liteAppRepository.getSettings("app_1").userAgent)
            assertFalse(liteAppRepository.getSettings("app_1").desktopMode)
            assertEquals(CoreWebViewSettings.USER_AGENT_MOBILE, liteAppRepository.getSettings("app_2").userAgent)
            assertEquals(unrelatedUa, liteAppRepository.getSettings("app_3").userAgent)
            assertEquals(updatedCustomUa, domainUserAgentRuleRepository.getAllRules().single().userAgent)
            assertTrue(
                effects.any {
                    it == UserAgentAdminEffect.ShowToast(AdminToastKey.UA_PRESET_DELETED, "Work Chrome v2")
                },
            )

            collectJob.cancel()
        }

    @Test
    fun jsonBackupExportAndImport_roundTripsMergesCountsSkippedAndRejectsInvalidOrOversized() =
        runTest(testDispatcher) {
            val defaultUa = "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_7_1) Safari/605.1.15"
            liteAppRepository.updateSettings(
                DEFAULT_LITE_APP_KEY,
                CoreWebViewSettings(userAgent = defaultUa, desktopMode = true),
            )
            prefsRepository.setOAuthUaCompatEnabled(false)
            userAgentPresetRepository.addUserPreset("Keep Existing", "ExistingCustom/1.0")
            domainUserAgentRuleRepository.upsertRule(
                DomainUserAgentRule(hostPattern = "keep.example.com", userAgent = "KeepRule/1.0", enabled = true),
            )

            val vm = createViewModel()
            val effects = mutableListOf<UserAgentAdminEffect>()
            val collectJob = collectEffects(vm, effects)
            vm.onEnterScreen()
            advanceUntilIdle()

            // Export
            vm.onEvent(UserAgentAdminEvent.RequestExportConfig)
            advanceUntilIdle()
            assertTrue(
                effects.any {
                    it == UserAgentAdminEffect.LaunchExportJson("litebox-user-agents-backup.json")
                },
            )

            fakeClockMs = 1_750_000_999_000L
            vm.onEvent(UserAgentAdminEvent.OnExportUriSelected("content://backup/export.json"))
            advanceUntilIdle()

            assertEquals("content://backup/export.json", fakeTransferGateway.lastWrittenUri)
            val exportedJson = fakeTransferGateway.lastWrittenPayload
            assertNotNull(exportedJson)
            val decodedExport = UserAgentConfigBackupCodec.decodeAndNormalize(exportedJson!!).getOrThrow().backup
            assertEquals(1_750_000_999_000L, decodedExport.exportedAtMs)
            assertEquals(defaultUa, decodedExport.defaultUserAgent)
            assertTrue(decodedExport.defaultDesktopMode)
            assertFalse(decodedExport.oauthUaCompatEnabled)
            assertEquals(1, decodedExport.customPresets.size)
            assertEquals("ExistingCustom/1.0", decodedExport.customPresets.single().userAgent)
            assertEquals(1, decodedExport.domainRules.size)
            assertEquals("keep.example.com", decodedExport.domainRules.single().hostPattern)
            assertTrue(effects.any { it == UserAgentAdminEffect.ShowToast(AdminToastKey.UA_BACKUP_EXPORTED) })

            // Import mixed valid/invalid payload
            effects.clear()
            vm.onEvent(UserAgentAdminEvent.RequestImportConfig)
            advanceUntilIdle()
            assertTrue(effects.any { it == UserAgentAdminEffect.LaunchImportJson })

            val mixedImportJson = """
                {
                  "schema_version": 1,
                  "exported_at_ms": 1750001111000,
                  "default_user_agent": "RestoredDefault/3.0",
                  "default_desktop_mode": false,
                  "oauth_ua_compat_enabled": true,
                  "custom_presets": [
                    { "title": "Imported Preset", "user_agent": "ImportedUA/1.0" },
                    { "title": "   ", "user_agent": "BlankTitleUA/1.0" }
                  ],
                  "domain_rules": [
                    { "host_pattern": "*.NEWS.example.com.", "user_agent": "NewsUA/1.0", "enabled": true },
                    { "host_pattern": "*.com", "user_agent": "InvalidWildcard/1.0", "enabled": true }
                  ]
                }
            """.trimIndent()
            fakeTransferGateway.nextReadResult = Result.success(mixedImportJson)

            vm.onEvent(UserAgentAdminEvent.OnImportUriSelected("content://backup/import.json"))
            advanceUntilIdle()

            assertEquals("RestoredDefault/3.0", vm.state.value.defaultUserAgent)
            assertFalse(vm.state.value.defaultDesktopMode)
            assertTrue(vm.state.value.oauthUaCompatEnabled)
            assertEquals("RestoredDefault/3.0", liteAppRepository.getSettings(DEFAULT_LITE_APP_KEY).userAgent)
            assertTrue(prefsRepository.isOAuthUaCompatEnabled())

            // Existing unrelated preset & rule preserved alongside newly merged ones
            val allPresets = userAgentPresetRepository.getAllPresets()
            assertTrue(allPresets.any { it.userAgent == "ExistingCustom/1.0" })
            assertTrue(allPresets.any { it.userAgent == "ImportedUA/1.0" })

            val allRules = domainUserAgentRuleRepository.getAllRules()
            assertEquals(2, allRules.size)
            assertTrue(allRules.any { it.hostPattern == "keep.example.com" })
            assertTrue(allRules.any { it.hostPattern == "*.news.example.com" && it.userAgent == "NewsUA/1.0" })

            val summary = vm.state.value.lastImportSummary
            assertNotNull(summary)
            assertEquals(1, summary?.importedPresetCount)
            assertEquals(1, summary?.importedRuleCount)
            assertEquals(1, summary?.skippedPresetCount)
            assertEquals(1, summary?.skippedRuleCount)
            assertTrue(
                effects.any {
                    it is UserAgentAdminEffect.ShowToast && it.key == AdminToastKey.UA_BACKUP_RESTORED
                },
            )

            // Invalid JSON emits UA_BACKUP_FAILED without altering existing config
            effects.clear()
            fakeTransferGateway.nextReadResult = Result.success("{not valid json")
            vm.onEvent(UserAgentAdminEvent.OnImportUriSelected("content://backup/corrupt.json"))
            advanceUntilIdle()
            assertTrue(effects.any { it == UserAgentAdminEffect.ShowToast(AdminToastKey.UA_BACKUP_FAILED) })
            assertEquals("RestoredDefault/3.0", vm.state.value.defaultUserAgent)

            // Oversized payload (> 1 MiB) emits UA_BACKUP_FAILED
            effects.clear()
            val oversizedPayload = """{"schema_version":1,"pad":"${"a".repeat(UserAgentConfigBackup.MAX_BACKUP_BYTES + 64)}"}"""
            fakeTransferGateway.nextReadResult = Result.success(oversizedPayload)
            vm.onEvent(UserAgentAdminEvent.OnImportUriSelected("content://backup/oversized.json"))
            advanceUntilIdle()
            assertTrue(effects.any { it == UserAgentAdminEffect.ShowToast(AdminToastKey.UA_BACKUP_FAILED) })

            collectJob.cancel()
        }

    @Test
    fun v2DomainUserAgentRuleRepository_crudAndJsonTransfer_roundTripsCleanly() = runTest(testDispatcher) {
        val chromeDesktopUa =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        domainUserAgentRuleRepository.upsertRule(
            DomainUserAgentRule(hostPattern = "v2.example.com", userAgent = chromeDesktopUa, enabled = true),
        )
        val vm = createViewModel()
        vm.onEnterScreen()
        advanceUntilIdle()

        assertEquals(listOf("v2.example.com"), vm.state.value.domainRules.map { it.hostPattern })

        vm.onEvent(UserAgentAdminEvent.OpenAddDomainRuleModal)
        vm.onEvent(UserAgentAdminEvent.UpdateDomainRuleFields("*.v2.example.org", chromeDesktopUa, true))
        vm.onEvent(UserAgentAdminEvent.SubmitDomainRule)
        advanceUntilIdle()

        assertEquals(2, domainUserAgentRuleRepository.getAllRules().size)

        vm.onEvent(UserAgentAdminEvent.ToggleDomainRuleEnabled("v2.example.com", false))
        advanceUntilIdle()
        assertFalse(domainUserAgentRuleRepository.getAllRules().first { it.hostPattern == "v2.example.com" }.enabled)

        vm.onEvent(UserAgentAdminEvent.RequestExportConfig)
        vm.onEvent(UserAgentAdminEvent.OnExportUriSelected("content://ua/export.json"))
        advanceUntilIdle()
        assertTrue(fakeTransferGateway.lastWrittenPayload?.contains("*.v2.example.org") == true)

        vm.onEvent(UserAgentAdminEvent.ConfirmDeleteDomainRule(DomainUserAgentRule("v2.example.com", chromeDesktopUa)))
        advanceUntilIdle()
        assertEquals(listOf("*.v2.example.org"), domainUserAgentRuleRepository.getAllRules().map { it.hostPattern })
    }

    @Test
    fun v2RuleMutationsAndPresetPropagation_invokeEnsureMigratedBeforeMutating() = runTest(testDispatcher) {
        val oldUa = "CustomLegacy/1.0"
        val newUa = "CustomMigrated/2.0"
        userAgentPresetRepository.addUserPreset("Custom", oldUa)
        val preset = userAgentPresetRepository.getAllPresets().first { it.userAgent == oldUa }
        var migrated = false
        var migrationCalls = 0
        val vm = createViewModel(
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

        vm.onEnterScreen()
        advanceUntilIdle()
        assertTrue(migrationCalls >= 1)

        // Reset migration flag and test preset edit propagation invokes ensureMigratedFn before replacing UA in rules.
        val callsBeforePresetEdit = migrationCalls
        vm.onEvent(UserAgentAdminEvent.OpenEditUserAgentPresetModal(preset))
        vm.onEvent(UserAgentAdminEvent.UpdateUserAgentPresetFields("Custom Updated", newUa))
        vm.onEvent(UserAgentAdminEvent.SubmitUserAgentPreset)
        advanceUntilIdle()

        assertTrue(migrationCalls > callsBeforePresetEdit)
        assertEquals(newUa, domainUserAgentRuleRepository.getAllRules().single().userAgent)

        // Domain rule mutation also invokes ensureMigratedFn before writing.
        val callsBeforeRuleAdd = migrationCalls
        vm.onEvent(UserAgentAdminEvent.OpenAddDomainRuleModal)
        vm.onEvent(UserAgentAdminEvent.UpdateDomainRuleFields("added.example", newUa, true))
        vm.onEvent(UserAgentAdminEvent.SubmitDomainRule)
        advanceUntilIdle()

        assertTrue(migrationCalls > callsBeforeRuleAdd)
        assertEquals(2, domainUserAgentRuleRepository.getAllRules().size)
    }

    @Test
    fun concurrentPresetCollision_beforeQueuedSubmit_leavesLiteAppsAndRulesUntouchedAndEmitsError() =
        runTest(testDispatcher) {
            val oldUa = "OldAgent/1.0"
            val collidingUa = "CollidingAgent/2.0"
            userAgentPresetRepository.addUserPreset("Work", oldUa)
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = "app_1",
                    name = "App One",
                    startUrl = "https://one.example",
                    settings = CoreWebViewSettings(userAgent = oldUa, desktopMode = true),
                ),
            )
            domainUserAgentRuleRepository.upsertRule(
                DomainUserAgentRule(hostPattern = "work.example.com", userAgent = oldUa, enabled = true),
            )

            val vm = createViewModel()
            val effects = mutableListOf<UserAgentAdminEffect>()
            val collectJob = collectEffects(vm, effects)
            vm.onEnterScreen()
            advanceUntilIdle()

            val targetPreset = vm.state.value.presets.single { it.source == UserAgentSource.USER }
            vm.onEvent(UserAgentAdminEvent.OpenEditUserAgentPresetModal(targetPreset))
            vm.onEvent(UserAgentAdminEvent.UpdateUserAgentPresetFields("Work Renamed", collidingUa))

            liteBoxDb.userAgentPresetQueries.insertUserPreset(userAgent = collidingUa, title = "Other")
            effects.clear()
            vm.onEvent(UserAgentAdminEvent.SubmitUserAgentPreset)
            advanceUntilIdle()

            assertEquals(oldUa, liteAppRepository.getSettings("app_1").userAgent)
            assertEquals(oldUa, domainUserAgentRuleRepository.getAllRules().single().userAgent)
            assertEquals(oldUa, userAgentPresetRepository.getAllPresets().single { it.id == targetPreset.id }.userAgent)
            assertTrue(effects.any { it == UserAgentAdminEffect.ShowToast(AdminToastKey.OPERATION_FAILED) })
            assertTrue(effects.none { it is UserAgentAdminEffect.ShowToast && it.key == AdminToastKey.UA_PRESET_SAVED })

            collectJob.cancel()
        }

    @Test
    fun oauthCompatAndDefaultSettingsWriteFailures_revertUiEmitToastAndKeepQueueAlive() =
        runTest(testDispatcher) {
            val vm = createViewModel()
            val effects = mutableListOf<UserAgentAdminEffect>()
            val collectJob = collectEffects(vm, effects)

            vm.onEnterScreen()
            advanceUntilIdle()
            assertTrue(vm.state.value.oauthUaCompatEnabled)
            assertEquals(CoreWebViewSettings.USER_AGENT_MOBILE, vm.state.value.defaultUserAgent)

            // Break prefs.db while keeping litebox.db operational.
            prefsDriver.close()
            vm.onEvent(UserAgentAdminEvent.SetOAuthUaCompatEnabled(false))
            vm.onEvent(UserAgentAdminEvent.SelectDefaultUserAgent("AfterFailure/1.0"))
            advanceUntilIdle()

            assertTrue(effects.any { it == UserAgentAdminEffect.ShowToast(AdminToastKey.OPERATION_FAILED) })
            assertTrue("oauthUaCompatEnabled should revert to persisted true", vm.state.value.oauthUaCompatEnabled)
            assertEquals("AfterFailure/1.0", vm.state.value.defaultUserAgent)
            assertEquals("AfterFailure/1.0", liteAppRepository.getSettings(DEFAULT_LITE_APP_KEY).userAgent)

            // Now break LiteApp updates in litebox.db and verify default UA reverts cleanly.
            effects.clear()
            liteBoxDriver.execute(
                null,
                """
                CREATE TRIGGER fail_default_liteapp_update BEFORE UPDATE ON LiteApp
                WHEN NEW.key = '$DEFAULT_LITE_APP_KEY'
                BEGIN
                    SELECT RAISE(ABORT, 'simulated LiteApp update failure');
                END;
                """.trimIndent(),
                0,
            )
            vm.onEvent(UserAgentAdminEvent.SelectDefaultUserAgent("ShouldRevert/2.0"))
            advanceUntilIdle()

            assertTrue(effects.any { it == UserAgentAdminEffect.ShowToast(AdminToastKey.OPERATION_FAILED) })
            assertEquals("AfterFailure/1.0", vm.state.value.defaultUserAgent)
            assertEquals("AfterFailure/1.0", liteAppRepository.getSettings(DEFAULT_LITE_APP_KEY).userAgent)

            collectJob.cancel()
        }

    @Test
    fun toggleDomainRuleEnabled_writeFailure_revertsOptimisticRuleEnabledState() =
        runTest(testDispatcher) {
            domainUserAgentRuleRepository.upsertRule(
                DomainUserAgentRule(hostPattern = "example.com", userAgent = "CustomUA/1.0", enabled = true),
            )
            val vm = createViewModel()
            val effects = mutableListOf<UserAgentAdminEffect>()
            val collectJob = collectEffects(vm, effects)

            vm.onEnterScreen()
            advanceUntilIdle()
            assertTrue(vm.state.value.domainRules.single().enabled)

            liteBoxDriver.execute(
                null,
                """
                CREATE TRIGGER fail_domain_ua_rule_update BEFORE UPDATE ON DomainUserAgentRule
                BEGIN
                    SELECT RAISE(ABORT, 'simulated DomainUserAgentRule update failure');
                END;
                """.trimIndent(),
                0,
            )

            vm.onEvent(UserAgentAdminEvent.ToggleDomainRuleEnabled("example.com", false))
            advanceUntilIdle()

            assertTrue(effects.any { it == UserAgentAdminEffect.ShowToast(AdminToastKey.OPERATION_FAILED) })
            assertTrue(
                "Failed ToggleDomainRuleEnabled should revert UI state back to enabled=true",
                vm.state.value.domainRules.single().enabled,
            )

            collectJob.cancel()
        }

    @Test
    fun submitDomainRule_dismissModalWhileQueuedWriteInFlight_resyncsPersistedRuleAfterQueueDrains() =
        runTest(testDispatcher) {
            val pauseIo = PauseableIoDispatcher(testDispatcher)
            val vm = createViewModel(ioDispatcher = pauseIo)
            vm.onEnterScreen()
            advanceUntilIdle()

            vm.onEvent(UserAgentAdminEvent.OpenAddDomainRuleModal)
            vm.onEvent(UserAgentAdminEvent.UpdateDomainRuleFields("queued.example", "QueuedUA/1.0", enabled = true))

            pauseIo.paused = true
            vm.onEvent(UserAgentAdminEvent.SubmitDomainRule)
            runCurrent()

            // Dismiss modal while the queued write is still in-flight (cancels domainRuleSaveJob).
            vm.onEvent(UserAgentAdminEvent.DismissModal)
            assertNull(vm.state.value.activeModal)

            pauseIo.paused = false
            pauseIo.flushAll()
            advanceUntilIdle()

            assertEquals(1, domainUserAgentRuleRepository.getAllRules().size)
            assertTrue(
                "Dropped Flow emission during drain must resync domainRules after DismissModal",
                vm.state.value.domainRules.any {
                    it.hostPattern == "queued.example" && it.userAgent == "QueuedUA/1.0"
                },
            )
        }

    private fun createViewModel(
        syncUserAgentsNowFn: suspend () -> Result<Unit> = { Result.success(Unit) },
        seedBundledUserAgentsIfEmptyFn: suspend () -> Unit = {},
        ensureMigratedFn: (suspend () -> Unit)? = null,
        ioDispatcher: kotlinx.coroutines.CoroutineDispatcher = testDispatcher,
    ): UserAgentAdminViewModel {
        val store = ViewModelStore()
        activeStores.add(store)
        val factory = object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                require(modelClass.isAssignableFrom(UserAgentAdminViewModel::class.java))
                return requireNotNull(
                    modelClass.cast(
                        UserAgentAdminViewModel(
                            liteAppRepository = liteAppRepository,
                            userAgentPresetRepository = userAgentPresetRepository,
                            prefsRepository = prefsRepository,
                            backupTransferGateway = fakeTransferGateway,
                            syncUserAgentsNowFn = syncUserAgentsNowFn,
                            seedBundledUserAgentsIfEmptyFn = seedBundledUserAgentsIfEmptyFn,
                            chromeMajorVersionProvider = { "131" },
                            resolveUserAgentFn = { major, value, desktop ->
                                resolveUserAgentWithMode(major, value, desktop)
                            },
                            ioDispatcher = ioDispatcher,
                            defaultDispatcher = testDispatcher,
                            clock = { fakeClockMs },
                            domainUserAgentRuleRepository = domainUserAgentRuleRepository,
                            ensureMigratedFn = ensureMigratedFn,
                        ),
                    ),
                )
            }
        }
        return ViewModelProvider(store, factory)[UserAgentAdminViewModel::class.java]
    }

    private fun TestScope.collectEffects(
        vm: UserAgentAdminViewModel,
        target: MutableList<UserAgentAdminEffect>,
    ): Job = collectFlow(vm.effects, target)

    private class FakeUserAgentConfigTransferGateway : UserAgentConfigTransferGateway {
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
}
