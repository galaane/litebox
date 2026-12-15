package ai.id.vasperalabs.litebox.core.domain.useragent

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import ai.id.vasperalabs.litebox.core.database.DatabaseFactory
import ai.id.vasperalabs.litebox.core.database.LiteAppRepository
import ai.id.vasperalabs.litebox.core.database.UserAgentPresetRepository
import ai.id.vasperalabs.litebox.core.database.litebox.LiteBoxDatabase
import ai.id.vasperalabs.litebox.core.model.CoreWebViewSettings
import ai.id.vasperalabs.litebox.core.model.DEFAULT_LITE_APP_KEY
import ai.id.vasperalabs.litebox.core.model.LiteApp
import ai.id.vasperalabs.litebox.core.model.UserAgentPreset
import ai.id.vasperalabs.litebox.core.model.UserAgentSource
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class UserAgentPresetCoordinatorTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var driver: JdbcSqliteDriver
    private lateinit var database: LiteBoxDatabase
    private lateinit var presetRepository: UserAgentPresetRepository
    private lateinit var liteAppRepository: LiteAppRepository

    @Before
    fun setUp() {
        driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        LiteBoxDatabase.Schema.create(driver)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        database = DatabaseFactory.createLiteBoxDatabase(driver)
        presetRepository = UserAgentPresetRepository(database, testDispatcher, clockMs = { 1_000L })
        liteAppRepository = LiteAppRepository(database, driver, testDispatcher)
    }

    @After
    fun tearDown() {
        driver.close()
    }

    @Test
    fun validatePreset_enforcesCallerSpecificTitleControlCharAndLengthPolicies() {
        val existing = listOf(UserAgentPreset(id = 1L, title = "Old", userAgent = "Existing/1.0", source = UserAgentSource.USER))
        val coordinator = UserAgentPresetCoordinator(presetRepository, liteAppRepository)

        // Admin policy: 64-char limit + reject ISO control chars in title
        val adminControlReject = coordinator.validatePreset(
            rawTitle = "Bad\u0007Title",
            rawUserAgent = "Custom/1.0",
            existingPresets = existing,
            maxTitleLength = 64,
            rejectTitleControlChars = true,
        )
        assertTrue(adminControlReject is PresetValidationResult.Invalid)
        assertEquals(PresetValidationFailure.TITLE_CONTROL_CHARS, (adminControlReject as PresetValidationResult.Invalid).failure)

        val adminTooLong = coordinator.validatePreset(
            rawTitle = "T".repeat(65),
            rawUserAgent = "Custom/1.0",
            existingPresets = existing,
            maxTitleLength = 64,
            rejectTitleControlChars = true,
        )
        assertEquals(PresetValidationFailure.TITLE_TOO_LONG, (adminTooLong as PresetValidationResult.Invalid).failure)

        // LiteApp Settings policy: 128-char limit + sanitize control char runs in title + 512-char UA limit
        val sanitizedTitleResult = coordinator.validatePreset(
            rawTitle = "  My\r\nBrowser  ",
            rawUserAgent = "Custom/2.0",
            existingPresets = existing,
            maxTitleLength = 128,
            rejectTitleControlChars = false,
            maxUserAgentLength = 512,
        )
        assertEquals(
            PresetValidationResult.Valid(title = "My Browser", userAgent = "Custom/2.0"),
            sanitizedTitleResult,
        )

        val uaOver512 = coordinator.validatePreset(
            rawTitle = "Valid Title",
            rawUserAgent = "A".repeat(513),
            existingPresets = existing,
            maxTitleLength = 128,
            rejectTitleControlChars = false,
            maxUserAgentLength = 512,
        )
        assertEquals(PresetValidationFailure.USER_AGENT_TOO_LONG, (uaOver512 as PresetValidationResult.Invalid).failure)
    }

    @Test
    fun updateAndDeleteAtomically_runsEnsureMigratedAndPropagatesChanges() = runTest(testDispatcher) {
        var migrationCalls = 0
        val coordinator = UserAgentPresetCoordinator(
            userAgentPresetRepository = presetRepository,
            liteAppRepository = liteAppRepository,
            ensureMigratedFn = { migrationCalls++ },
            propagateToV2DomainRules = true,
        )

        val added = coordinator.addUserPreset("Work", "WorkUA/1.0")
        val preset = added.single()
        liteAppRepository.upsertLiteApp(
            LiteApp(
                id = 0L,
                key = "app-1",
                name = "App 1",
                startUrl = "https://app1.example/",
                settings = CoreWebViewSettings(userAgent = "WorkUA/1.0"),
            ),
        )
        assertEquals(1, coordinator.countAffectedLiteApps("WorkUA/1.0"))

        val updated = coordinator.updateUserPresetAtomically(
            id = preset.id,
            title = "Work v2",
            newUserAgent = "WorkUA/2.0",
        )
        assertTrue(updated.applied)
        assertEquals(1, migrationCalls)
        assertEquals(1, updated.detail.updatedLiteAppsCount)
        assertEquals("WorkUA/2.0", liteAppRepository.getByKey("app-1")?.settings?.userAgent)

        val deleted = coordinator.deleteUserPresetAtomically(id = preset.id, resetLiteApps = true)
        assertTrue(deleted.applied)
        assertEquals(2, migrationCalls)
        assertEquals(CoreWebViewSettings.USER_AGENT_MOBILE, liteAppRepository.getByKey("app-1")?.settings?.userAgent)
        assertFalse(deleted.presets.any { it.id == preset.id })
        assertEquals(CoreWebViewSettings.USER_AGENT_MOBILE, liteAppRepository.getSettings(DEFAULT_LITE_APP_KEY).userAgent)
    }
}
