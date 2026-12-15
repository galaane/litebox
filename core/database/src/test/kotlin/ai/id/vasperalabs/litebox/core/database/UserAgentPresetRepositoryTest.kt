package ai.id.vasperalabs.litebox.core.database

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import ai.id.vasperalabs.litebox.core.database.litebox.LiteBoxDatabase
import ai.id.vasperalabs.litebox.core.model.BundledUserAgentItem
import ai.id.vasperalabs.litebox.core.model.CoreWebViewSettings
import ai.id.vasperalabs.litebox.core.model.DEFAULT_LITE_APP_KEY
import ai.id.vasperalabs.litebox.core.model.DomainUserAgentRule
import ai.id.vasperalabs.litebox.core.model.LiteApp
import ai.id.vasperalabs.litebox.core.model.UserAgentSource
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test

class UserAgentPresetRepositoryTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var driver: JdbcSqliteDriver
    private lateinit var database: LiteBoxDatabase
    private lateinit var repository: UserAgentPresetRepository
    private lateinit var liteAppRepository: LiteAppRepository
    private lateinit var domainUserAgentRuleRepository: DomainUserAgentRuleRepository

    @Before
    fun setUp() {
        driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        LiteBoxDatabase.Schema.create(driver)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        database = DatabaseFactory.createLiteBoxDatabase(driver)
        repository = UserAgentPresetRepository(database, testDispatcher)
        liteAppRepository = LiteAppRepository(database, driver, testDispatcher)
        domainUserAgentRuleRepository = DomainUserAgentRuleRepository(database, testDispatcher, clockMs = { 1_000L })
    }

    @After
    fun tearDown() {
        driver.close()
    }

    @Test
    fun selectAll_mixedUserAndBundled_sortsUserBeforeBundled() = runTest(testDispatcher) {
        repository.syncBundledPresets(
            listOf(
                BundledUserAgentItem(title = "Bundled Chrome", userAgent = "Mozilla/5.0 Chrome/131"),
                BundledUserAgentItem(title = "Bundled Firefox", userAgent = "Mozilla/5.0 Firefox/133"),
            )
        )
        repository.addUserPreset(title = "My Custom UA", userAgent = "CustomAgent/1.0")

        val all = repository.observeAllPresets().first()
        assertEquals(3, all.size)
        assertEquals(UserAgentSource.USER, all[0].source)
        assertEquals("My Custom UA", all[0].title)
        assertEquals(UserAgentSource.BUNDLED, all[1].source)
        assertEquals(UserAgentSource.BUNDLED, all[2].source)
        assertEquals(2, repository.getBundledPresetCount())

        repository.updatePreset(all[0].id, title = "My Updated UA", userAgent = "CustomAgent/2.0")
        val afterUpdate = repository.getAllPresets()
        assertEquals("My Updated UA", afterUpdate[0].title)
        assertEquals("CustomAgent/2.0", afterUpdate[0].userAgent)

        repository.deletePreset(all[0].id)
        assertEquals(2, repository.getAllPresets().size)
    }

    @Test
    fun syncBundledPresets_replacesStaleBundled_preservesAllUserPresets() = runTest(testDispatcher) {
        repository.syncBundledPresets(
            listOf(
                BundledUserAgentItem(title = "Keep v1", userAgent = "KeepUA/1.0"),
                BundledUserAgentItem(title = "Old Bundled", userAgent = "StaleUA/1.0"),
            )
        )
        repository.addUserPreset(title = "User Only", userAgent = "UserOnly/1.0")
        repository.addUserPreset(title = "User Shared", userAgent = "SharedUA/1.0")

        repository.syncBundledPresets(
            listOf(
                BundledUserAgentItem(title = "Keep v2", userAgent = "KeepUA/1.0"),
                BundledUserAgentItem(title = "New Bundled", userAgent = "FreshUA/1.0"),
                BundledUserAgentItem(title = "Bundled Shared", userAgent = "SharedUA/1.0"),
            )
        )

        val all = repository.getAllPresets()
        assertEquals(4, all.size)
        assertEquals(2, repository.getBundledPresetCount())

        val userRows = all.filter { it.source == UserAgentSource.USER }
        assertEquals(listOf("User Only", "User Shared"), userRows.map { it.title })

        val bundledRows = all.filter { it.source == UserAgentSource.BUNDLED }
        assertEquals(listOf("Keep v2", "New Bundled"), bundledRows.map { it.title })
    }

    @Test
    fun addUserPreset_blankOrUntrimmedInput_trimsValidAndRejectsBlank() = runTest(testDispatcher) {
        repository.addUserPreset(title = "  Trimmed Title  ", userAgent = "  TrimmedAgent/1.0  ")
        val stored = repository.getAllPresets().single()
        assertEquals("Trimmed Title", stored.title)
        assertEquals("TrimmedAgent/1.0", stored.userAgent)

        assertFailsWithIllegalArgument { repository.addUserPreset(title = "   ", userAgent = "ValidAgent/1.0") }
        assertFailsWithIllegalArgument { repository.addUserPreset(title = "Valid Title", userAgent = "\t\n ") }
    }

    @Test
    fun updatePreset_collidingUserAgentOrBlankInput_guardsCollisionAndRejectsBlank() = runTest(testDispatcher) {
        repository.addUserPreset(title = "First", userAgent = "FirstAgent/1.0")
        repository.addUserPreset(title = "Second", userAgent = "SecondAgent/1.0")
        val first = repository.getAllPresets().single { it.title == "First" }
        val second = repository.getAllPresets().single { it.title == "Second" }

        // Updating own title while preserving own userAgent succeeds.
        repository.updatePreset(first.id, title = "  First Renamed  ", userAgent = "  FirstAgent/1.0  ")
        assertEquals("First Renamed", repository.getAllPresets().single { it.id == first.id }.title)

        // Colliding userAgent with another row does not throw SQLiteConstraintException and leaves row unchanged.
        repository.updatePreset(first.id, title = "Attempt Collision", userAgent = second.userAgent)
        val firstAfterCollision = repository.getAllPresets().single { it.id == first.id }
        assertEquals("First Renamed", firstAfterCollision.title)
        assertEquals("FirstAgent/1.0", firstAfterCollision.userAgent)

        // Blank title/userAgent throws IllegalArgumentException.
        assertFailsWithIllegalArgument {
            repository.updatePreset(first.id, title = "   ", userAgent = "UniqueAgent/2.0")
        }
        assertFailsWithIllegalArgument {
            repository.updatePreset(first.id, title = "Valid", userAgent = "   ")
        }
    }

    @Test
    fun updatePresetAtomically_collisionBundledMissingAndSuccess_propagatesTransactionally() = runTest(testDispatcher) {
        repository.syncBundledPresets(
            listOf(BundledUserAgentItem(title = "Bundled Chrome", userAgent = "BundledAgent/1.0")),
        )
        repository.addUserPreset(title = "First", userAgent = "OldAgent/1.0")
        repository.addUserPreset(title = "Second", userAgent = "OtherAgent/2.0")

        val all = repository.getAllPresets()
        val p1 = all.single { it.title == "First" }
        val p2 = all.single { it.title == "Second" }
        val bundled = all.single { it.source == UserAgentSource.BUNDLED }

        liteAppRepository.upsertLiteApp(
            LiteApp(
                key = "app_1",
                name = "App One",
                startUrl = "https://one.example",
                settings = CoreWebViewSettings(userAgent = p1.userAgent, desktopMode = true),
            ),
        )
        liteAppRepository.updateSettings(
            DEFAULT_LITE_APP_KEY,
            CoreWebViewSettings(userAgent = p1.userAgent, desktopMode = false),
        )
        liteAppRepository.upsertLiteApp(
            LiteApp(
                key = "app_bundled",
                name = "Bundled App",
                startUrl = "https://bundled.example",
                settings = CoreWebViewSettings(userAgent = bundled.userAgent, desktopMode = false),
            ),
        )
        domainUserAgentRuleRepository.upsertRule(
            DomainUserAgentRule(hostPattern = "rule.example", userAgent = p1.userAgent, enabled = true),
        )
        domainUserAgentRuleRepository.upsertRule(
            DomainUserAgentRule(hostPattern = "bundled.example", userAgent = bundled.userAgent, enabled = true),
        )

        // Collision leaves preset, LiteApps, and v2 DomainUserAgentRules untouched
        val collisionResult = repository.updatePresetAtomically(p1.id, "Dup", p2.userAgent)
        assertFalse(collisionResult.updatedPreset)
        assertNull(collisionResult.previousUserAgent)
        assertEquals(0, collisionResult.updatedLiteAppsCount)
        assertEquals(0, collisionResult.updatedDomainRulesCount)
        assertEquals("OldAgent/1.0", repository.getAllPresets().single { it.id == p1.id }.userAgent)
        assertEquals("OldAgent/1.0", liteAppRepository.getSettings("app_1").userAgent)
        assertEquals("OldAgent/1.0", liteAppRepository.getSettings(DEFAULT_LITE_APP_KEY).userAgent)
        assertEquals(
            "OldAgent/1.0",
            domainUserAgentRuleRepository.getAllRules().single { it.hostPattern == "rule.example" }.userAgent,
        )

        // Bundled preset cannot be mutated via updatePresetAtomically
        val bundledResult = repository.updatePresetAtomically(bundled.id, "Tampered", "Tampered/1.0")
        assertFalse(bundledResult.updatedPreset)
        assertEquals("BundledAgent/1.0", repository.getAllPresets().single { it.id == bundled.id }.userAgent)
        assertEquals("BundledAgent/1.0", liteAppRepository.getSettings("app_bundled").userAgent)

        // Missing ID returns 0-change result
        val missingResult = repository.updatePresetAtomically(999_999L, "Missing", "Missing/1.0")
        assertFalse(missingResult.updatedPreset)

        // Non-colliding update propagates to LiteApps + DEFAULT + v2 DomainUserAgentRules in one transaction
        val successResult = repository.updatePresetAtomically(p1.id, "First v2", "NewAgent/3.0")
        assertTrue(successResult.updatedPreset)
        assertEquals("OldAgent/1.0", successResult.previousUserAgent)
        assertEquals(2, successResult.updatedLiteAppsCount)
        assertEquals(1, successResult.updatedDomainRulesCount)

        val updatedP1 = repository.getAllPresets().single { it.id == p1.id }
        assertEquals("First v2", updatedP1.title)
        assertEquals("NewAgent/3.0", updatedP1.userAgent)
        assertEquals("NewAgent/3.0", liteAppRepository.getSettings("app_1").userAgent)
        assertTrue(liteAppRepository.getSettings("app_1").desktopMode)
        assertEquals("NewAgent/3.0", liteAppRepository.getSettings(DEFAULT_LITE_APP_KEY).userAgent)
        assertEquals(
            "NewAgent/3.0",
            domainUserAgentRuleRepository.getAllRules().single { it.hostPattern == "rule.example" }.userAgent,
        )
    }

    @Test
    fun deletePresetAtomically_userResetsLiteAppsAndPreservesDomainRules_bundledReturnsFalse() =
        runTest(testDispatcher) {
            repository.syncBundledPresets(
                listOf(BundledUserAgentItem(title = "Bundled", userAgent = "BundledAgent/1.0")),
            )
            repository.addUserPreset(title = "Custom", userAgent = "CustomAgent/1.0")
            val custom = repository.getAllPresets().single { it.source == UserAgentSource.USER }
            val bundled = repository.getAllPresets().single { it.source == UserAgentSource.BUNDLED }

            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = "app_custom",
                    name = "Custom App",
                    startUrl = "https://custom.example",
                    settings = CoreWebViewSettings(userAgent = custom.userAgent, desktopMode = true),
                ),
            )
            liteAppRepository.updateSettings(
                DEFAULT_LITE_APP_KEY,
                CoreWebViewSettings(userAgent = custom.userAgent, desktopMode = true),
            )
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = "app_bundled",
                    name = "Bundled App",
                    startUrl = "https://bundled.example",
                    settings = CoreWebViewSettings(userAgent = bundled.userAgent, desktopMode = false),
                ),
            )
            domainUserAgentRuleRepository.upsertRule(
                DomainUserAgentRule(hostPattern = "custom.example", userAgent = custom.userAgent, enabled = true),
            )

            // Bundled preset cannot be deleted
            val bundledDelete = repository.deletePresetAtomically(bundled.id)
            assertFalse(bundledDelete.deletedPreset)
            assertNull(bundledDelete.deletedUserAgent)
            assertEquals(0, bundledDelete.resetLiteAppsCount)
            assertTrue(repository.getAllPresets().any { it.id == bundled.id })
            assertEquals("BundledAgent/1.0", liteAppRepository.getSettings("app_bundled").userAgent)

            // Deleting USER preset resets LiteApps + DEFAULT to USER_AGENT_MOBILE while preserving DomainUserAgentRules
            val userDelete = repository.deletePresetAtomically(custom.id)
            assertTrue(userDelete.deletedPreset)
            assertEquals("CustomAgent/1.0", userDelete.deletedUserAgent)
            assertEquals(2, userDelete.resetLiteAppsCount)
            assertTrue(repository.getAllPresets().none { it.id == custom.id })
            assertEquals(CoreWebViewSettings.USER_AGENT_MOBILE, liteAppRepository.getSettings("app_custom").userAgent)
            assertFalse(liteAppRepository.getSettings("app_custom").desktopMode)
            assertEquals(
                CoreWebViewSettings.USER_AGENT_MOBILE,
                liteAppRepository.getSettings(DEFAULT_LITE_APP_KEY).userAgent,
            )
            assertFalse(liteAppRepository.getSettings(DEFAULT_LITE_APP_KEY).desktopMode)
            assertEquals(
                "CustomAgent/1.0",
                domainUserAgentRuleRepository.getAllRules().single { it.hostPattern == "custom.example" }.userAgent,
            )
        }

    private suspend fun assertFailsWithIllegalArgument(block: suspend () -> Unit) {
        try {
            block()
            fail("Expected IllegalArgumentException")
        } catch (_: IllegalArgumentException) {
            // Expected validation failure
        }
    }
}
