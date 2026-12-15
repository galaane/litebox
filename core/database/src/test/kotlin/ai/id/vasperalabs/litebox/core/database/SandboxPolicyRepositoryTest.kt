package ai.id.vasperalabs.litebox.core.database

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import ai.id.vasperalabs.litebox.core.database.litebox.LiteBoxDatabase
import ai.id.vasperalabs.litebox.core.model.CustomSandboxProfile
import ai.id.vasperalabs.litebox.core.model.LiteApp
import ai.id.vasperalabs.litebox.core.model.ManifestScopedSandboxMetadata
import ai.id.vasperalabs.litebox.core.model.OutboundContainmentMode
import ai.id.vasperalabs.litebox.core.model.ProxyScheme
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxAuthTimeout
import ai.id.vasperalabs.litebox.core.model.SandboxConfigBackup
import ai.id.vasperalabs.litebox.core.model.SandboxConfigImportReport
import ai.id.vasperalabs.litebox.core.model.SandboxDomainRule
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.model.SandboxMetadata
import ai.id.vasperalabs.litebox.core.model.SandboxPolicy
import ai.id.vasperalabs.litebox.core.model.SandboxProxyConfig
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SandboxPolicyRepositoryTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var driver: JdbcSqliteDriver
    private lateinit var database: LiteBoxDatabase
    private lateinit var repository: SandboxPolicyRepository
    private lateinit var liteAppRepository: LiteAppRepository
    private lateinit var sslStore: SslOverrideRepositoryStore
    private lateinit var activityRepository: SandboxActivityRepository
    private var nowMs: Long = 1_700_000_000_000L

    @Before
    fun setUp() {
        driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        LiteBoxDatabase.Schema.create(driver)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        database = DatabaseFactory.createLiteBoxDatabase(driver)
        repository = SandboxPolicyRepository(database, testDispatcher) { nowMs }
        liteAppRepository = LiteAppRepository(database, driver, testDispatcher)
        sslStore = SslOverrideRepositoryStore(database, testDispatcher)
        activityRepository = SandboxActivityRepository(database, testDispatcher)
    }

    @After
    fun tearDown() {
        driver.close()
    }

    @Test
    fun customProfileLifecycle_enforces64CapAndAtomicCascadeDeletion() = runTest(testDispatcher) {
        val created = mutableListOf<CustomSandboxProfile>()
        for (index in 0 until SandboxId.MAX_CUSTOM_PROFILES) {
            nowMs += 1L
            created += repository.createCustomProfile("Container $index", "#336699")
        }
        assertEquals(SandboxId.MAX_CUSTOM_PROFILES, repository.getCustomProfiles().size)
        assertEquals(SandboxId.MAX_CUSTOM_PROFILES, repository.observeCustomProfiles().first().size)

        var threwCap = false
        try {
            repository.createCustomProfile("Overflow", "#FF0000")
        } catch (_: IllegalStateException) {
            threwCap = true
        }
        assertTrue("Expected IllegalStateException at 65th custom profile", threwCap)

        val target = created.first()
        val targetId = SandboxId.CustomProfile(target.profileId)
        val keep = created[1]
        val keepId = SandboxId.CustomProfile(keep.profileId)

        nowMs += 10L
        val updated = repository.updateCustomProfile(target.profileId, "Work Renamed", "#123456")
        assertEquals("Work Renamed", updated?.displayName)
        assertEquals("#123456", updated?.colorHex)
        assertTrue(repository.setCustomProfileEnabled(target.profileId, false))
        assertFalse(repository.getCustomProfiles().first { it.profileId == target.profileId }.enabled)

        liteAppRepository.upsertLiteApp(
            LiteApp(key = "app-target", name = "Target App", startUrl = "https://t.example/", sandbox = target.profileId),
        )
        liteAppRepository.upsertLiteApp(
            LiteApp(key = "app-keep", name = "Keep App", startUrl = "https://k.example/", sandbox = keep.profileId),
        )
        repository.upsertPolicy(
            SandboxPolicy(sandboxId = targetId, flagSecure = true, outboundMode = OutboundContainmentMode.BLOCK),
        )
        repository.upsertPolicy(
            SandboxPolicy(sandboxId = keepId, flagSecure = true),
        )
        repository.upsertDomainRule(SandboxDomainRule("target.example", targetId))
        repository.upsertDomainRule(SandboxDomainRule("keep.example", keepId))
        sslStore.grantOverride("target.example", "a".repeat(64), 600L, nowMs, targetId)
        sslStore.grantOverride("keep.example", "a".repeat(64), 600L, nowMs, keepId)
        activityRepository.recordActive(targetId, nowMs)
        activityRepository.recordActive(keepId, nowMs)

        assertTrue(repository.deleteCustomProfile(target.profileId))
        assertFalse(repository.deleteCustomProfile(target.profileId))

        assertNull(liteAppRepository.getByKey("app-target")?.sandbox)
        assertEquals(keep.profileId, liteAppRepository.getByKey("app-keep")?.sandbox)
        assertFalse(repository.getPolicy(targetId).flagSecure)
        assertTrue(repository.getPolicy(keepId).flagSecure)
        assertEquals(listOf("keep.example"), repository.observeAllDomainRules().first().map { it.hostPattern })
        assertFalse(sslStore.isAllowed("target.example", "a".repeat(64), nowMs + 100L, targetId))
        assertTrue(sslStore.isAllowed("keep.example", "a".repeat(64), nowMs + 100L, keepId))
        assertFalse(activityRepository.getAllLastActiveMsBySandboxId().containsKey(targetId))
        assertTrue(activityRepository.getAllLastActiveMsBySandboxId().containsKey(keepId))
    }

    @Test
    fun policyUpsert_normalizesCapabilitiesAndIsEphemeralSync() = runTest(testDispatcher) {
        val work = repository.createCustomProfile("Work", "#00AA88")
        val workId = SandboxId.CustomProfile(work.profileId)

        // Proxy on DEFAULT or CustomProfile is stripped; Incognito forces ephemeral = true.
        val proxy = SandboxProxyConfig(ProxyScheme.HTTP, "proxy.example", 8080, listOf("localhost"))
        repository.upsertPolicy(SandboxPolicy(sandboxId = SandboxId.BuiltIn(Sandbox.DEFAULT), proxy = proxy, flagSecure = true))
        repository.upsertPolicy(SandboxPolicy(sandboxId = workId, proxy = proxy, ephemeral = true))
        repository.upsertPolicy(SandboxPolicy(sandboxId = SandboxId.BuiltIn(Sandbox.INCOGNITO), proxy = proxy, ephemeral = false))
        repository.upsertPolicy(
            SandboxPolicy(
                sandboxId = SandboxId.BuiltIn(Sandbox.RED),
                proxy = proxy,
                ephemeral = true,
                flagSecure = true,
                requireAuth = true,
                authTimeout = SandboxAuthTimeout.FIFTEEN_MINUTES,
                outboundMode = OutboundContainmentMode.ROUTE_EXTERNAL_BROWSER,
            ),
        )

        assertNull(repository.getPolicy(SandboxId.BuiltIn(Sandbox.DEFAULT)).proxy)
        assertTrue(repository.getPolicy(SandboxId.BuiltIn(Sandbox.DEFAULT)).flagSecure)
        assertNull(repository.getPolicy(workId).proxy)
        assertTrue(repository.getPolicy(workId).ephemeral)
        assertTrue(repository.getPolicy(SandboxId.BuiltIn(Sandbox.INCOGNITO)).ephemeral)
        assertEquals(proxy, repository.getPolicy(SandboxId.BuiltIn(Sandbox.INCOGNITO)).proxy)

        val redPolicy = repository.getPolicy(SandboxId.BuiltIn(Sandbox.RED))
        assertEquals(proxy, redPolicy.proxy)
        assertTrue(redPolicy.ephemeral)
        assertTrue(redPolicy.flagSecure)
        assertTrue(redPolicy.requireAuth)
        assertEquals(SandboxAuthTimeout.FIFTEEN_MINUTES, redPolicy.authTimeout)
        assertEquals(OutboundContainmentMode.ROUTE_EXTERNAL_BROWSER, redPolicy.outboundMode)

        assertTrue(repository.isEphemeralSync(SandboxId.BuiltIn(Sandbox.INCOGNITO)))
        assertTrue(repository.isEphemeralSync(SandboxId.BuiltIn(Sandbox.RED)))
        assertTrue(repository.isEphemeralSync(workId))
        assertFalse(repository.isEphemeralSync(SandboxId.BuiltIn(Sandbox.BLUE)))
        assertEquals(4, repository.observeAllPolicies().first().size)
    }

    @Test
    fun domainRules_enforcesPerSandbox100AndGlobal500CapsAndReassignment() = runTest(testDispatcher) {
        val sandboxes = listOf(
            SandboxId.BuiltIn(Sandbox.RED),
            SandboxId.BuiltIn(Sandbox.BLUE),
            SandboxId.BuiltIn(Sandbox.GREEN),
            SandboxId.BuiltIn(Sandbox.PURPLE),
            SandboxId.BuiltIn(Sandbox.YELLOW),
        )

        // Fill 100 rules on RED; 101st on RED throws.
        for (i in 0 until SandboxDomainRule.MAX_RULES_PER_SANDBOX) {
            repository.upsertDomainRule(SandboxDomainRule("red-$i.example", sandboxes[0]))
        }
        var threwPerSandboxCap = false
        try {
            repository.upsertDomainRule(SandboxDomainRule("red-overflow.example", sandboxes[0]))
        } catch (_: IllegalStateException) {
            threwPerSandboxCap = true
        }
        assertTrue(threwPerSandboxCap)

        // Fill remaining 4 sandboxes to reach 500 global rules.
        for (sIdx in 1 until sandboxes.size) {
            for (i in 0 until SandboxDomainRule.MAX_RULES_PER_SANDBOX) {
                repository.upsertDomainRule(SandboxDomainRule("s$sIdx-$i.example", sandboxes[sIdx]))
            }
        }
        assertEquals(SandboxDomainRule.MAX_DOMAIN_RULES, repository.observeAllDomainRules().first().size)

        // 501st distinct rule on a 6th sandbox fails global 500 cap.
        var threwGlobalCap = false
        try {
            repository.upsertDomainRule(SandboxDomainRule("global-overflow.example", SandboxId.BuiltIn(Sandbox.CYAN)))
        } catch (_: IllegalStateException) {
            threwGlobalCap = true
        }
        assertTrue(threwGlobalCap)

        // Reassigning an existing rule to CYAN (which has < 100) succeeds at 500 global cap.
        repository.upsertDomainRule(SandboxDomainRule("red-0.example", SandboxId.BuiltIn(Sandbox.CYAN)))
        assertEquals(
            SandboxId.BuiltIn(Sandbox.CYAN),
            repository.observeAllDomainRules().first().first { it.hostPattern == "red-0.example" }.sandboxId,
        )

        // Renaming via editingHostPattern works cleanly.
        repository.upsertDomainRule(
            rule = SandboxDomainRule("RED-RENAMED.example.", SandboxId.BuiltIn(Sandbox.CYAN), enabled = false),
            editingHostPattern = "red-0.example",
        )
        val rulesAfterRename = repository.observeAllDomainRules().first()
        assertFalse(rulesAfterRename.any { it.hostPattern == "red-0.example" })
        val renamed = rulesAfterRename.first { it.hostPattern == "red-renamed.example" }
        assertFalse(renamed.enabled)
        assertTrue(repository.setDomainRuleEnabled("red-renamed.example", true))
        assertTrue(repository.deleteDomainRule("red-renamed.example"))
    }

    @Test
    fun importConfigBackup_upsertsListedWithoutWipingUnlistedAndRespectsCaps() = runTest(testDispatcher) {
        val localUnlisted = repository.createCustomProfile("Local Only", "#111111")
        val localUnlistedId = SandboxId.CustomProfile(localUnlisted.profileId)
        repository.upsertPolicy(SandboxPolicy(sandboxId = localUnlistedId, flagSecure = true))
        repository.upsertDomainRule(SandboxDomainRule("local-only.example", localUnlistedId))

        // Add 62 more custom profiles -> total 63 local custom profiles.
        for (i in 0 until 62) {
            repository.createCustomProfile("Existing $i", "#222222")
        }

        val backup = SandboxConfigBackup(
            customProfiles = listOf(
                CustomSandboxProfile("profile.imported-one", "Imported One", "#AABBCC", enabled = true),
                CustomSandboxProfile("profile.imported-two", "Imported Two", "#DDEEFF", enabled = true),
            ),
            sandboxMetadata = listOf(
                ManifestScopedSandboxMetadata(Sandbox.BLUE, label = "Corp", enabled = false),
            ),
            policies = listOf(
                SandboxPolicy(
                    sandboxId = SandboxId.CustomProfile("profile.imported-one"),
                    requireAuth = true,
                    outboundMode = OutboundContainmentMode.BLOCK,
                ),
                SandboxPolicy(
                    sandboxId = SandboxId.CustomProfile("profile.imported-two"),
                    flagSecure = true,
                ),
                SandboxPolicy(
                    sandboxId = SandboxId.BuiltIn(Sandbox.BLUE),
                    proxy = SandboxProxyConfig(ProxyScheme.HTTPS, "proxy.corp.example", 8443),
                ),
            ),
            domainRules = listOf(
                SandboxDomainRule("corp.example", SandboxId.BuiltIn(Sandbox.BLUE)),
                SandboxDomainRule("one.example", SandboxId.CustomProfile("profile.imported-one")),
                SandboxDomainRule("two.example", SandboxId.CustomProfile("profile.imported-two")),
            ),
        )

        val report = repository.importConfigBackup(backup)
        assertEquals(
            SandboxConfigImportReport(
                importedProfiles = 1,
                updatedPolicies = 2,
                importedRules = 2,
                skippedDueToLimitCount = 3,
            ),
            report,
        )

        val profilesById = repository.getCustomProfiles().associateBy { it.profileId }
        assertTrue(localUnlisted.profileId in profilesById)
        assertTrue("profile.imported-one" in profilesById)
        assertFalse("profile.imported-two" in profilesById)

        // Unlisted local policy & rule untouched.
        assertTrue(repository.getPolicy(localUnlistedId).flagSecure)
        val rulesByHost = repository.observeAllDomainRules().first().associateBy { it.hostPattern }
        assertEquals(localUnlistedId, rulesByHost["local-only.example"]?.sandboxId)
        assertEquals(SandboxId.BuiltIn(Sandbox.BLUE), rulesByHost["corp.example"]?.sandboxId)
        assertEquals(SandboxId.CustomProfile("profile.imported-one"), rulesByHost["one.example"]?.sandboxId)
        assertNull(rulesByHost["two.example"])

        val blueMeta = liteAppRepository.getSandboxMetadata().single { it.sandbox == Sandbox.BLUE }
        assertEquals(SandboxMetadata(Sandbox.BLUE, label = "Corp", enabled = false), blueMeta)
    }

    @Test
    fun importConfigBackup_sandboxMetadataLabel_capsAt32CharsAndSanitizesControlChars() = runTest(testDispatcher) {
        repository.importConfigBackup(
            SandboxConfigBackup(
                sandboxMetadata = listOf(
                    ManifestScopedSandboxMetadata(Sandbox.RED, label = "A".repeat(36)),
                    ManifestScopedSandboxMetadata(Sandbox.GREEN, label = "\u0007\n  "),
                    ManifestScopedSandboxMetadata(Sandbox.BLUE, label = "Work\u0007\nTeam"),
                ),
            ),
        )

        val metaBySandbox = liteAppRepository.getSandboxMetadata().associateBy { it.sandbox }
        assertEquals("A".repeat(32), metaBySandbox[Sandbox.RED]?.label)
        assertEquals(32, metaBySandbox[Sandbox.RED]?.label?.length)
        assertNull(metaBySandbox[Sandbox.GREEN]?.label)
        assertEquals("Work Team", metaBySandbox[Sandbox.BLUE]?.label)
    }

    @Test
    fun getAllPolicies_getAllDomainRules_and_onPolicyMutated_notifyOnRelevantWrites() = runTest(testDispatcher) {
        var mutationCallbacks = 0
        val notifyingRepo = SandboxPolicyRepository(
            database = database,
            ioDispatcher = testDispatcher,
            clockMs = { nowMs },
            onPolicyMutated = { mutationCallbacks++ },
        )

        val profile = notifyingRepo.createCustomProfile("Research", "#224466")
        assertEquals(1, mutationCallbacks)

        notifyingRepo.upsertPolicy(SandboxPolicy(sandboxId = SandboxId.CustomProfile(profile.profileId), flagSecure = true))
        assertEquals(2, mutationCallbacks)

        notifyingRepo.upsertDomainRule(SandboxDomainRule("docs.example", SandboxId.CustomProfile(profile.profileId)))
        assertEquals(2, mutationCallbacks) // Domain rule changes are not startup snapshot mutations.

        val allPolicies = notifyingRepo.getAllPolicies()
        assertEquals(1, allPolicies.size)
        assertTrue(allPolicies.single().flagSecure)

        val allRules = notifyingRepo.getAllDomainRules()
        assertEquals(1, allRules.size)
        assertEquals("docs.example", allRules.single().hostPattern)

        assertTrue(notifyingRepo.deleteCustomProfile(profile.profileId))
        assertEquals(3, mutationCallbacks)
    }
}
