package ai.id.vasperalabs.litebox.feature.admin.sandbox

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import ai.id.vasperalabs.litebox.core.database.LiteAppRepository
import ai.id.vasperalabs.litebox.core.database.SandboxPolicyRepository
import ai.id.vasperalabs.litebox.core.database.litebox.LiteBoxDatabase
import ai.id.vasperalabs.litebox.core.model.OutboundContainmentMode
import ai.id.vasperalabs.litebox.core.model.ProxyScheme
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxAuthTimeout
import ai.id.vasperalabs.litebox.core.model.SandboxDomainRule
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.model.SandboxMetadata
import ai.id.vasperalabs.litebox.core.model.SandboxPolicy
import ai.id.vasperalabs.litebox.core.model.SandboxProxyConfig
import ai.id.vasperalabs.litebox.core.network.ProxyTestResult
import ai.id.vasperalabs.litebox.feature.admin.AdminToastKey
import ai.id.vasperalabs.litebox.feature.admin.FakeBiometricCapabilityGateway
import ai.id.vasperalabs.litebox.feature.admin.PauseableIoDispatcher
import ai.id.vasperalabs.litebox.feature.admin.ProxyTestGateway
import ai.id.vasperalabs.litebox.feature.admin.collectFlow
import ai.id.vasperalabs.litebox.feature.admin.openInMemoryLiteBoxDb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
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

@OptIn(ExperimentalCoroutinesApi::class)
class SandboxPolicyViewModelTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var liteBoxDriver: JdbcSqliteDriver
    private lateinit var liteBoxDb: LiteBoxDatabase
    private lateinit var sandboxPolicyRepository: SandboxPolicyRepository
    private lateinit var liteAppRepository: LiteAppRepository
    private lateinit var fakeProxyGateway: FakeProxyTestGateway
    private lateinit var fakeBiometricGateway: FakeBiometricCapabilityGateway
    private val activeStores = mutableListOf<ViewModelStore>()
    private var fakeClockMs: Long = 1_750_000_000_000L

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        val liteBox = openInMemoryLiteBoxDb()
        liteBoxDriver = liteBox.driver
        liteBoxDb = liteBox.db
        sandboxPolicyRepository = SandboxPolicyRepository(
            database = liteBoxDb,
            ioDispatcher = testDispatcher,
            clockMs = { fakeClockMs },
        )
        liteAppRepository = LiteAppRepository(
            database = liteBoxDb,
            driver = liteBoxDriver,
            ioDispatcher = testDispatcher,
        )
        fakeProxyGateway = FakeProxyTestGateway()
        fakeBiometricGateway = FakeBiometricCapabilityGateway()
    }

    @After
    fun tearDown() {
        activeStores.forEach { it.clear() }
        activeStores.clear()
        Dispatchers.resetMain()
        liteBoxDriver.close()
    }

    @Test
    fun rejectsProxyEditsOnDefaultAndCustomProfile() = runTest(testDispatcher) {
        val work = sandboxPolicyRepository.createCustomProfile("Work", "#2979FF")
        val vm = createViewModel()

        for (routeKey in listOf(SandboxId.DEFAULT_ROUTE_KEY, work.profileId)) {
            vm.onEvent(SandboxPolicyEvent.LoadSandbox(routeKey))
            advanceUntilIdle()

            assertFalse(vm.state.value.supportsProxy)
            assertFalse(vm.state.value.proxyEnabled)

            vm.onEvent(SandboxPolicyEvent.SetProxyEnabled(true))
            vm.onEvent(SandboxPolicyEvent.SelectProxyScheme(ProxyScheme.HTTP))
            vm.onEvent(SandboxPolicyEvent.UpdateProxyHost("127.0.0.1"))
            vm.onEvent(SandboxPolicyEvent.UpdateProxyPort("8080"))
            vm.onEvent(SandboxPolicyEvent.UpdateProxyBypassRules("<local>"))
            vm.onEvent(SandboxPolicyEvent.SetProxyReverseBypass(true))
            vm.onEvent(SandboxPolicyEvent.TestProxyConnection)
            advanceUntilIdle()

            assertFalse(vm.state.value.proxyEnabled)
            assertEquals("", vm.state.value.proxyHostDraft)
            assertEquals("", vm.state.value.proxyPortDraft)
            assertEquals(0, fakeProxyGateway.recordedConfigs.size)

            vm.onEvent(SandboxPolicyEvent.SetFlagSecure(true))
            vm.onEvent(SandboxPolicyEvent.SavePolicy)
            advanceUntilIdle()

            val persisted = sandboxPolicyRepository.getPolicy(SandboxId.parseOrDefault(routeKey))
            assertNull(persisted.proxy)
            assertTrue(persisted.flagSecure)
        }
    }

    @Test
    fun validatesProxyDraftAndMapsProxyTestResults() = runTest(testDispatcher) {
        val vm = createViewModel()
        val effects = mutableListOf<SandboxPolicyEffect>()
        val collectJob = collectEffects(vm, effects)

        vm.onEvent(SandboxPolicyEvent.LoadSandbox(Sandbox.BLUE.suffix))
        advanceUntilIdle()
        assertTrue(vm.state.value.supportsProxy)

        // Enable proxy and attempt invalid credentialed host -> rejected locally without invoking gateway
        vm.onEvent(SandboxPolicyEvent.SetProxyEnabled(true))
        vm.onEvent(SandboxPolicyEvent.SelectProxyScheme(ProxyScheme.SOCKS5))
        vm.onEvent(SandboxPolicyEvent.UpdateProxyHost("user:pass@127.0.0.1"))
        vm.onEvent(SandboxPolicyEvent.UpdateProxyPort("9050"))
        vm.onEvent(SandboxPolicyEvent.TestProxyConnection)
        advanceUntilIdle()

        assertEquals(0, fakeProxyGateway.recordedConfigs.size)
        assertTrue(vm.state.value.proxyTestStatus is ProxyTestStatusUi.InvalidConfig)
        assertNotNull(vm.state.value.proxyValidationError)

        // Invalid port -> blocked from SavePolicy
        vm.onEvent(SandboxPolicyEvent.UpdateProxyHost("127.0.0.1"))
        vm.onEvent(SandboxPolicyEvent.UpdateProxyPort("99999"))
        vm.onEvent(SandboxPolicyEvent.SavePolicy)
        advanceUntilIdle()
        assertNotNull(vm.state.value.proxyValidationError)
        assertNull(sandboxPolicyRepository.getPolicy(SandboxId.BuiltIn(Sandbox.BLUE)).proxy)

        // Valid config -> Reachable
        vm.onEvent(SandboxPolicyEvent.UpdateProxyPort("9050"))
        vm.onEvent(SandboxPolicyEvent.UpdateProxyBypassRules("<local>, *.corp.local"))
        vm.onEvent(SandboxPolicyEvent.SetProxyReverseBypass(true))
        fakeProxyGateway.nextResult = ProxyTestResult.Reachable(latencyMs = 19L)
        vm.onEvent(SandboxPolicyEvent.TestProxyConnection)
        advanceUntilIdle()

        assertEquals(1, fakeProxyGateway.recordedConfigs.size)
        assertEquals(ProxyTestStatusUi.Reachable(19L), vm.state.value.proxyTestStatus)
        assertNull(vm.state.value.proxyValidationError)

        // Unreachable mapping
        fakeProxyGateway.nextResult = ProxyTestResult.Unreachable("Connection refused")
        vm.onEvent(SandboxPolicyEvent.TestProxyConnection)
        advanceUntilIdle()
        assertEquals(ProxyTestStatusUi.Unreachable("Connection refused"), vm.state.value.proxyTestStatus)

        // InvalidConfig mapping from gateway
        fakeProxyGateway.nextResult = ProxyTestResult.InvalidConfig("Bad host")
        vm.onEvent(SandboxPolicyEvent.TestProxyConnection)
        advanceUntilIdle()
        assertEquals(ProxyTestStatusUi.InvalidConfig("Bad host"), vm.state.value.proxyTestStatus)

        // Save valid proxy policy
        effects.clear()
        vm.onEvent(SandboxPolicyEvent.SavePolicy)
        advanceUntilIdle()

        val saved = sandboxPolicyRepository.getPolicy(SandboxId.BuiltIn(Sandbox.BLUE))
        assertEquals(
            SandboxProxyConfig(
                scheme = ProxyScheme.SOCKS5,
                host = "127.0.0.1",
                port = 9050,
                bypassRules = listOf("<local>", "*.corp.local"),
                reverseBypass = true,
            ),
            saved.proxy,
        )
        assertTrue(effects.any { it is SandboxPolicyEffect.ShowToast && it.key == AdminToastKey.SANDBOX_POLICY_SAVED })
        assertTrue(SandboxPolicyEffect.NotifySandboxDataChanged in effects)

        collectJob.cancel()
    }

    @Test
    fun enforcesIncognitoEphemeralAndDeviceAuthCapability() = runTest(testDispatcher) {
        fakeBiometricGateway.canAuthenticate = false
        val vm = createViewModel()

        vm.onEvent(SandboxPolicyEvent.LoadSandbox(Sandbox.INCOGNITO.suffix))
        advanceUntilIdle()

        assertTrue(vm.state.value.isIncognito)
        assertTrue(vm.state.value.ephemeral)
        assertFalse(vm.state.value.supportsBiometricOrDeviceCredential)

        // Cannot disable ephemeral on Incognito
        vm.onEvent(SandboxPolicyEvent.SetEphemeral(false))
        assertTrue(vm.state.value.ephemeral)

        // Cannot enable requireAuth when hardware lock unavailable
        vm.onEvent(SandboxPolicyEvent.SetRequireAuth(true))
        assertFalse(vm.state.value.requireAuth)

        vm.onEvent(SandboxPolicyEvent.SetFlagSecure(true))
        vm.onEvent(SandboxPolicyEvent.SelectOutboundMode(OutboundContainmentMode.BLOCK))
        vm.onEvent(SandboxPolicyEvent.SavePolicy)
        advanceUntilIdle()

        val persisted = sandboxPolicyRepository.getPolicy(SandboxId.BuiltIn(Sandbox.INCOGNITO))
        assertTrue(persisted.ephemeral)
        assertTrue(persisted.flagSecure)
        assertFalse(persisted.requireAuth)
        assertEquals(OutboundContainmentMode.BLOCK, persisted.outboundMode)

        // With biometric capability enabled, requireAuth + timeout persist cleanly
        fakeBiometricGateway.canAuthenticate = true
        vm.onEvent(SandboxPolicyEvent.LoadSandbox(Sandbox.RED.suffix))
        advanceUntilIdle()
        assertTrue(vm.state.value.supportsBiometricOrDeviceCredential)
        vm.onEvent(SandboxPolicyEvent.SetRequireAuth(true))
        vm.onEvent(SandboxPolicyEvent.SelectAuthTimeout(SandboxAuthTimeout.IMMEDIATE))
        vm.onEvent(SandboxPolicyEvent.SavePolicy)
        advanceUntilIdle()

        val redPolicy = sandboxPolicyRepository.getPolicy(SandboxId.BuiltIn(Sandbox.RED))
        assertTrue(redPolicy.requireAuth)
        assertEquals(SandboxAuthTimeout.IMMEDIATE, redPolicy.authTimeout)
    }

    @Test
    fun domainRulesCrud_showsReassignmentNoticeAndEnforces500And100Caps() = runTest(testDispatcher) {
        liteAppRepository.upsertSandboxMetadata(SandboxMetadata(Sandbox.RED, label = "Personal", enabled = true))
        sandboxPolicyRepository.upsertDomainRule(
            SandboxDomainRule(hostPattern = "bank.example.com", sandboxId = SandboxId.BuiltIn(Sandbox.RED), enabled = true),
        )

        val vm = createViewModel()
        val effects = mutableListOf<SandboxPolicyEffect>()
        val collectJob = collectEffects(vm, effects)

        vm.onEvent(SandboxPolicyEvent.LoadSandbox(Sandbox.BLUE.suffix))
        advanceUntilIdle()
        assertTrue(vm.state.value.domainRules.isEmpty())

        // Open add modal and type a host already owned by Red -> reassignment warning appears
        vm.onEvent(SandboxPolicyEvent.OpenAddDomainRuleModal)
        vm.onEvent(SandboxPolicyEvent.UpdateDomainRuleFields("Bank.Example.COM", enabled = true))
        val modal = vm.state.value.activeModal as? SandboxPolicyModal.EditDomainRule
        assertNotNull(modal)
        assertTrue(modal!!.isReassigningFromOtherSandbox)
        assertEquals("Personal", modal.existingOwnerLabel)

        // Submit reassigns domain rule to Blue
        vm.onEvent(SandboxPolicyEvent.SubmitDomainRule)
        advanceUntilIdle()
        assertNull(vm.state.value.activeModal)
        assertEquals(listOf("bank.example.com"), vm.state.value.domainRules.map { it.hostPattern })
        assertTrue(effects.any { it is SandboxPolicyEffect.ShowToast && it.key == AdminToastKey.DOMAIN_RULE_SAVED })

        // Toggle disabled & edit pattern
        vm.onEvent(SandboxPolicyEvent.ToggleDomainRuleEnabled("bank.example.com", false))
        advanceUntilIdle()
        assertFalse(vm.state.value.domainRules.single().enabled)

        vm.onEvent(SandboxPolicyEvent.OpenEditDomainRuleModal(vm.state.value.domainRules.single()))
        vm.onEvent(SandboxPolicyEvent.UpdateDomainRuleFields("*.bank.example.com", enabled = true))
        vm.onEvent(SandboxPolicyEvent.SubmitDomainRule)
        advanceUntilIdle()
        assertEquals(listOf("*.bank.example.com"), vm.state.value.domainRules.map { it.hostPattern })
        assertTrue(vm.state.value.domainRules.single().enabled)

        // Delete rule
        val toDelete = vm.state.value.domainRules.single()
        vm.onEvent(SandboxPolicyEvent.RequestDeleteDomainRule(toDelete))
        assertTrue(vm.state.value.activeModal is SandboxPolicyModal.ConfirmDeleteDomainRule)
        vm.onEvent(SandboxPolicyEvent.ConfirmDeleteDomainRule(toDelete))
        advanceUntilIdle()
        assertTrue(vm.state.value.domainRules.isEmpty())
        assertTrue(effects.any { it is SandboxPolicyEffect.ShowToast && it.key == AdminToastKey.DOMAIN_RULE_DELETED })

        // Per-sandbox 100-rule cap surfaces modal error
        for (i in 0 until SandboxDomainRule.MAX_RULES_PER_SANDBOX) {
            sandboxPolicyRepository.upsertDomainRule(
                SandboxDomainRule(hostPattern = "b$i.example.com", sandboxId = SandboxId.BuiltIn(Sandbox.BLUE)),
            )
        }
        vm.onEvent(SandboxPolicyEvent.Refresh)
        advanceUntilIdle()
        assertEquals(SandboxDomainRule.MAX_RULES_PER_SANDBOX, vm.state.value.domainRules.size)

        vm.onEvent(SandboxPolicyEvent.OpenAddDomainRuleModal)
        vm.onEvent(SandboxPolicyEvent.UpdateDomainRuleFields("over-per-sandbox.example.com", enabled = true))
        vm.onEvent(SandboxPolicyEvent.SubmitDomainRule)
        advanceUntilIdle()
        val perSandboxErr = vm.state.value.activeModal as? SandboxPolicyModal.EditDomainRule
        assertNotNull(perSandboxErr?.error)
        assertTrue(perSandboxErr!!.error!!.contains("100"))
        vm.onEvent(SandboxPolicyEvent.DismissModal)

        // Global 500-rule cap surfaces modal error when adding to another sandbox
        val otherSandboxes = listOf(Sandbox.GREEN, Sandbox.PURPLE, Sandbox.YELLOW, Sandbox.ORANGE)
        otherSandboxes.forEachIndexed { sIdx, s ->
            for (i in 0 until SandboxDomainRule.MAX_RULES_PER_SANDBOX) {
                sandboxPolicyRepository.upsertDomainRule(
                    SandboxDomainRule(hostPattern = "s${sIdx}-$i.example.com", sandboxId = SandboxId.BuiltIn(s)),
                )
            }
        }
        assertEquals(SandboxDomainRule.MAX_DOMAIN_RULES, sandboxPolicyRepository.observeAllDomainRules().first().size)

        vm.onEvent(SandboxPolicyEvent.LoadSandbox(Sandbox.TEAL.suffix))
        advanceUntilIdle()
        vm.onEvent(SandboxPolicyEvent.OpenAddDomainRuleModal)
        vm.onEvent(SandboxPolicyEvent.UpdateDomainRuleFields("over-global.example.com", enabled = true))
        vm.onEvent(SandboxPolicyEvent.SubmitDomainRule)
        advanceUntilIdle()
        val globalErr = vm.state.value.activeModal as? SandboxPolicyModal.EditDomainRule
        assertNotNull(globalErr?.error)
        assertTrue(globalErr!!.error!!.contains("500"))

        collectJob.cancel()
    }

    @Test
    fun savePolicyAndSubmitDomainRule_slowWriteFromRed_doesNotOverwriteSwitchedBlueState() =
        runTest(testDispatcher) {
            val pauseIo = PauseableIoDispatcher(testDispatcher)
            val vm = createViewModel(ioDispatcher = pauseIo)

            vm.onEvent(SandboxPolicyEvent.LoadSandbox(Sandbox.RED.suffix))
            advanceUntilIdle()

            // Pause SavePolicy on RED, switch to BLUE, then release RED write.
            vm.onEvent(SandboxPolicyEvent.SetEphemeral(true))
            pauseIo.holdNextDispatches = 1
            vm.onEvent(SandboxPolicyEvent.SavePolicy)
            runCurrent()

            vm.onEvent(SandboxPolicyEvent.LoadSandbox(Sandbox.BLUE.suffix))
            advanceUntilIdle()
            assertEquals(SandboxId.BuiltIn(Sandbox.BLUE), vm.state.value.sandboxId)
            assertFalse(vm.state.value.ephemeral)
            assertFalse(vm.state.value.isSavingPolicy)

            pauseIo.flushAll()
            advanceUntilIdle()

            assertEquals(SandboxId.BuiltIn(Sandbox.BLUE), vm.state.value.sandboxId)
            assertFalse("Slow SavePolicy from RED must not overwrite BLUE ephemeral", vm.state.value.ephemeral)
            assertFalse(vm.state.value.isSavingPolicy)

            // Pause SubmitDomainRule on RED, switch to BLUE, then release RED rule write.
            vm.onEvent(SandboxPolicyEvent.LoadSandbox(Sandbox.RED.suffix))
            advanceUntilIdle()
            vm.onEvent(SandboxPolicyEvent.OpenAddDomainRuleModal)
            vm.onEvent(SandboxPolicyEvent.UpdateDomainRuleFields("red-only.example", enabled = true))

            pauseIo.holdNextDispatches = 1
            vm.onEvent(SandboxPolicyEvent.SubmitDomainRule)
            runCurrent()

            vm.onEvent(SandboxPolicyEvent.LoadSandbox(Sandbox.BLUE.suffix))
            advanceUntilIdle()
            assertTrue(vm.state.value.domainRules.isEmpty())

            pauseIo.flushAll()
            advanceUntilIdle()

            assertEquals(SandboxId.BuiltIn(Sandbox.BLUE), vm.state.value.sandboxId)
            assertTrue(
                "Slow SubmitDomainRule from RED must not overwrite BLUE domainRules",
                vm.state.value.domainRules.isEmpty(),
            )
            assertNull(vm.state.value.activeModal)
        }

    @Test
    fun toggleDomainRuleEnabled_writeFailure_revertsUiStateAndEmitsOperationFailed() =
        runTest(testDispatcher) {
            sandboxPolicyRepository.upsertDomainRule(
                SandboxDomainRule(
                    hostPattern = "rule1.example",
                    sandboxId = SandboxId.BuiltIn(Sandbox.RED),
                    enabled = true,
                ),
            )
            val vm = createViewModel()
            val effects = mutableListOf<SandboxPolicyEffect>()
            val collectJob = collectEffects(vm, effects)

            vm.onEvent(SandboxPolicyEvent.LoadSandbox(Sandbox.RED.suffix))
            advanceUntilIdle()
            assertTrue(vm.state.value.domainRules.single().enabled)

            liteBoxDriver.execute(
                null,
                """
                CREATE TRIGGER fail_sandbox_domain_rule_update BEFORE UPDATE ON SandboxDomainRule
                BEGIN
                    SELECT RAISE(ABORT, 'simulated SandboxDomainRule update failure');
                END;
                """.trimIndent(),
                0,
            )

            vm.onEvent(SandboxPolicyEvent.ToggleDomainRuleEnabled("rule1.example", false))
            advanceUntilIdle()

            assertTrue(effects.any { it == SandboxPolicyEffect.ShowToast(AdminToastKey.OPERATION_FAILED) })
            assertTrue(
                "Failed ToggleDomainRuleEnabled should revert UI state back to enabled=true",
                vm.state.value.domainRules.single().enabled,
            )

            collectJob.cancel()
        }

    @Test
    fun refreshOnHostStart_beforeFirstLoadSandbox_isNoOp() = runTest(testDispatcher) {
        val vm = createViewModel()
        vm.refreshOnHostStart()
        vm.refreshFromPersistence()
        advanceUntilIdle()

        assertTrue(vm.state.value.isLoading)
        assertEquals("", vm.state.value.displayName)
        assertEquals(SandboxId.BuiltIn(Sandbox.DEFAULT), vm.state.value.sandboxId)
    }

    @Test
    fun refreshOnHostStart_preservesDirtyPolicyDraftsWhileUpdatingMetadataAndRules() =
        runTest(testDispatcher) {
            sandboxPolicyRepository.upsertPolicy(
                SandboxPolicy(
                    sandboxId = SandboxId.BuiltIn(Sandbox.RED),
                    proxy = SandboxProxyConfig(
                        scheme = ProxyScheme.SOCKS5,
                        host = "127.0.0.1",
                        port = 9050,
                    ),
                    ephemeral = false,
                    flagSecure = false,
                ),
            )
            sandboxPolicyRepository.upsertDomainRule(
                SandboxDomainRule(
                    hostPattern = "initial.example",
                    sandboxId = SandboxId.BuiltIn(Sandbox.RED),
                    enabled = true,
                ),
            )
            liteAppRepository.upsertSandboxMetadata(SandboxMetadata(Sandbox.RED, label = "Initial Red", enabled = true))

            val vm = createViewModel()
            vm.onEvent(SandboxPolicyEvent.LoadSandbox(Sandbox.RED.suffix))
            advanceUntilIdle()

            assertEquals("Initial Red", vm.state.value.displayName)
            assertEquals("127.0.0.1", vm.state.value.proxyHostDraft)
            assertEquals(listOf("initial.example"), vm.state.value.domainRules.map { it.hostPattern })

            // Dirty local draft without saving.
            vm.onEvent(SandboxPolicyEvent.UpdateProxyHost("10.0.0.99"))
            vm.onEvent(SandboxPolicyEvent.SetEphemeral(true))

            // External DB changes: rename sandbox label and add a domain rule.
            liteAppRepository.upsertSandboxMetadata(SandboxMetadata(Sandbox.RED, label = "External Work", enabled = true))
            sandboxPolicyRepository.upsertDomainRule(
                SandboxDomainRule(
                    hostPattern = "external.example",
                    sandboxId = SandboxId.BuiltIn(Sandbox.RED),
                    enabled = true,
                ),
            )

            vm.refreshOnHostStart()
            advanceUntilIdle()

            assertFalse(vm.state.value.isLoading)
            assertEquals("External Work", vm.state.value.displayName)
            assertEquals("10.0.0.99", vm.state.value.proxyHostDraft)
            assertTrue(vm.state.value.ephemeral)
            assertEquals(
                setOf("initial.example", "external.example"),
                vm.state.value.domainRules.map { it.hostPattern }.toSet(),
            )
        }

    @Test
    fun refreshAfterFailedLoadSandbox_populatesPersistedPolicyFieldsInsteadOfLockingBlankOrStaleDrafts() =
        runTest(testDispatcher) {
            sandboxPolicyRepository.upsertPolicy(
                SandboxPolicy(
                    sandboxId = SandboxId.BuiltIn(Sandbox.RED),
                    proxy = SandboxProxyConfig(
                        scheme = ProxyScheme.SOCKS5,
                        host = "127.0.0.1",
                        port = 9050,
                    ),
                    ephemeral = true,
                    flagSecure = true,
                    outboundMode = OutboundContainmentMode.BLOCK,
                ),
            )
            liteAppRepository.upsertSandboxMetadata(SandboxMetadata(Sandbox.RED, label = "Red Lab", enabled = true))
            sandboxPolicyRepository.upsertPolicy(
                SandboxPolicy(
                    sandboxId = SandboxId.BuiltIn(Sandbox.BLUE),
                    proxy = null,
                    ephemeral = false,
                    flagSecure = false,
                    outboundMode = OutboundContainmentMode.ALLOW_ALL,
                ),
            )
            liteAppRepository.upsertSandboxMetadata(SandboxMetadata(Sandbox.BLUE, label = "Blue Lab", enabled = true))

            val vm = createViewModel()
            val effects = mutableListOf<SandboxPolicyEffect>()
            val collectJob = collectEffects(vm, effects)

            // 1. Fail initial LoadSandbox(RED), then restore DB and call refreshOnHostStart().
            liteBoxDriver.execute(null, "ALTER TABLE CustomSandboxProfile RENAME TO CustomSandboxProfile_bak;", 0)
            vm.onEvent(SandboxPolicyEvent.LoadSandbox(Sandbox.RED.suffix))
            advanceUntilIdle()

            assertFalse(vm.state.value.isLoading)
            assertFalse(vm.state.value.proxyEnabled)
            assertTrue(effects.any { it == SandboxPolicyEffect.ShowToast(AdminToastKey.OPERATION_FAILED) })

            liteBoxDriver.execute(null, "ALTER TABLE CustomSandboxProfile_bak RENAME TO CustomSandboxProfile;", 0)
            vm.refreshOnHostStart()
            advanceUntilIdle()

            assertEquals("Red Lab", vm.state.value.displayName)
            assertTrue("refreshOnHostStart should populate persisted proxyEnabled=true", vm.state.value.proxyEnabled)
            assertEquals("127.0.0.1", vm.state.value.proxyHostDraft)
            assertEquals("9050", vm.state.value.proxyPortDraft)
            assertTrue(vm.state.value.ephemeral)
            assertTrue(vm.state.value.flagSecure)
            assertEquals(OutboundContainmentMode.BLOCK, vm.state.value.outboundMode)

            // 2. Fail LoadSandbox(BLUE) while RED values are in state, then restore DB and call refreshFromPersistence().
            effects.clear()
            liteBoxDriver.execute(null, "ALTER TABLE CustomSandboxProfile RENAME TO CustomSandboxProfile_bak;", 0)
            vm.onEvent(SandboxPolicyEvent.LoadSandbox(Sandbox.BLUE.suffix))
            advanceUntilIdle()

            assertFalse(vm.state.value.isLoading)
            assertEquals(SandboxId.BuiltIn(Sandbox.BLUE), vm.state.value.sandboxId)
            assertTrue(effects.any { it == SandboxPolicyEffect.ShowToast(AdminToastKey.OPERATION_FAILED) })

            liteBoxDriver.execute(null, "ALTER TABLE CustomSandboxProfile_bak RENAME TO CustomSandboxProfile;", 0)
            vm.refreshFromPersistence()
            advanceUntilIdle()

            assertEquals("Blue Lab", vm.state.value.displayName)
            assertFalse("refreshFromPersistence should populate BLUE persisted proxyEnabled=false", vm.state.value.proxyEnabled)
            assertEquals("", vm.state.value.proxyHostDraft)
            assertFalse(vm.state.value.ephemeral)
            assertFalse(vm.state.value.flagSecure)
            assertEquals(OutboundContainmentMode.ALLOW_ALL, vm.state.value.outboundMode)

            collectJob.cancel()
        }

    private fun createViewModel(
        ioDispatcher: kotlinx.coroutines.CoroutineDispatcher = testDispatcher,
    ): SandboxPolicyViewModel {
        val store = ViewModelStore().also { activeStores += it }
        val factory = object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                require(modelClass.isAssignableFrom(SandboxPolicyViewModel::class.java))
                return requireNotNull(
                    modelClass.cast(
                        SandboxPolicyViewModel(
                            sandboxPolicyRepository = sandboxPolicyRepository,
                            liteAppRepository = liteAppRepository,
                            proxyTestGateway = fakeProxyGateway,
                            biometricCapabilityGateway = fakeBiometricGateway,
                            ioDispatcher = ioDispatcher,
                            defaultDispatcher = testDispatcher,
                        ),
                    ),
                )
            }
        }
        return ViewModelProvider(store, factory)[SandboxPolicyViewModel::class.java]
    }

    private fun TestScope.collectEffects(
        vm: SandboxPolicyViewModel,
        target: MutableList<SandboxPolicyEffect>,
    ): Job = collectFlow(vm.effects, target)

    private class FakeProxyTestGateway : ProxyTestGateway {
        val recordedConfigs = mutableListOf<SandboxProxyConfig>()
        var nextResult: ProxyTestResult = ProxyTestResult.Reachable(latencyMs = 10L)

        override suspend fun testProxy(config: SandboxProxyConfig): ProxyTestResult {
            recordedConfigs += config
            return nextResult
        }
    }
}
