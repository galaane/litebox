package ai.id.vasperalabs.litebox.core.domain.sandbox

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import ai.id.vasperalabs.litebox.core.database.DatabaseFactory
import ai.id.vasperalabs.litebox.core.database.LiteAppRepository
import ai.id.vasperalabs.litebox.core.database.SandboxPolicyRepository
import ai.id.vasperalabs.litebox.core.database.litebox.LiteBoxDatabase
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxDomainRule
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.model.SandboxPolicy
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SandboxUiSnapshotLoaderTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var driver: JdbcSqliteDriver
    private lateinit var database: LiteBoxDatabase
    private lateinit var liteAppRepository: LiteAppRepository
    private lateinit var sandboxPolicyRepository: SandboxPolicyRepository

    @Before
    fun setUp() {
        driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        LiteBoxDatabase.Schema.create(driver)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        database = DatabaseFactory.createLiteBoxDatabase(driver)
        liteAppRepository = LiteAppRepository(database, driver, testDispatcher)
        sandboxPolicyRepository = SandboxPolicyRepository(database, testDispatcher, clockMs = { 1_000L })
    }

    @After
    fun tearDown() {
        driver.close()
    }

    @Test
    fun loadUiSnapshotAndGovernanceSnapshot_resolvesLabelsDisabledProfilesAndDirectQueries() = runTest(testDispatcher) {
        liteAppRepository.updateSandboxLabel(Sandbox.BLUE, "Work")
        liteAppRepository.setSandboxEnabled(Sandbox.RED, enabled = false)
        val profile = sandboxPolicyRepository.createCustomProfile("Bank", "#123456")
        sandboxPolicyRepository.upsertPolicy(SandboxPolicy(sandboxId = SandboxId.BuiltIn(Sandbox.BLUE), flagSecure = true))
        sandboxPolicyRepository.upsertDomainRule(
            SandboxDomainRule(
                hostPattern = "bank.example",
                sandboxId = SandboxId.CustomProfile(profile.profileId),
                enabled = true,
            ),
        )

        val loader = SandboxUiSnapshotLoader(
            liteAppRepository = liteAppRepository,
            sandboxPolicyRepository = sandboxPolicyRepository,
            ioDispatcher = testDispatcher,
        )

        val uiSnapshot = loader.loadUiSnapshot(supportsMultiProfileProvider = { true })
        assertEquals("Work", uiSnapshot.labelsBySandbox[Sandbox.BLUE])
        assertTrue(Sandbox.RED in uiSnapshot.disabledSandboxes)
        assertFalse(Sandbox.DEFAULT in uiSnapshot.disabledSandboxes)
        assertEquals(profile.profileId, uiSnapshot.customProfilesById[profile.profileId]?.profileId)

        val resolvedBuiltIn = uiSnapshot.resolveSelection(Sandbox.BLUE.suffix)
        assertEquals(Sandbox.BLUE, resolvedBuiltIn.sandbox)
        assertEquals("Work", resolvedBuiltIn.displayLabel)

        val resolvedCustom = uiSnapshot.resolveSelection(profile.profileId)
        assertEquals(SandboxId.CustomProfile(profile.profileId), resolvedCustom.sandboxId)
        assertEquals("Bank", resolvedCustom.displayLabel)

        val displayNames = uiSnapshot.buildDisplayNamesByStorageKey()
        assertEquals("Default", displayNames[Sandbox.DEFAULT.suffix])
        assertEquals("Incognito", displayNames[Sandbox.INCOGNITO.suffix])
        assertEquals("Work", displayNames[Sandbox.BLUE.suffix])
        assertEquals("Bank", displayNames[profile.profileId])

        val governance = loader.loadGovernanceSnapshot()
        assertTrue(governance.policies.any { it.sandboxId == SandboxId.BuiltIn(Sandbox.BLUE) && it.flagSecure })
        assertEquals(listOf("bank.example"), governance.domainRules.map { it.hostPattern })
    }
}
