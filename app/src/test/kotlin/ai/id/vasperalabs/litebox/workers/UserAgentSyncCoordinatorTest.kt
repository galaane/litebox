package ai.id.vasperalabs.litebox.workers

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import ai.id.vasperalabs.litebox.TestHttpFetcher
import ai.id.vasperalabs.litebox.core.database.UserAgentPresetRepository
import ai.id.vasperalabs.litebox.core.model.UserAgentSource
import ai.id.vasperalabs.litebox.core.network.HttpFetchResult
import ai.id.vasperalabs.litebox.core.prefs.PrefsRepository
import ai.id.vasperalabs.litebox.openInMemoryLiteBoxDb
import ai.id.vasperalabs.litebox.openInMemoryPrefsDb
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.io.IOException

class UserAgentSyncCoordinatorTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var liteBoxDriver: JdbcSqliteDriver
    private lateinit var prefsDriver: JdbcSqliteDriver
    private lateinit var presetRepository: UserAgentPresetRepository
    private lateinit var prefsRepository: PrefsRepository

    @Before
    fun setUp() {
        val liteBox = openInMemoryLiteBoxDb()
        liteBoxDriver = liteBox.driver
        presetRepository = UserAgentPresetRepository(liteBox.db, testDispatcher)

        val prefs = openInMemoryPrefsDb()
        prefsDriver = prefs.driver
        prefsRepository = PrefsRepository(prefs.db, ioDispatcher = testDispatcher)
    }

    @After
    fun tearDown() {
        liteBoxDriver.close()
        prefsDriver.close()
    }

    @Test
    fun sync_withinSevenDays_skipsFresh() = runTest(testDispatcher) {
        val lastSyncedMs = 1_700_000_000_000L
        val nowMs = lastSyncedMs + 6L * 24L * 60L * 60L * 1000L
        prefsRepository.setUserAgentPresetsLastSyncedMs(lastSyncedMs)

        var fetchCount = 0
        val fakeFetcher = TestHttpFetcher { _, _, _, _ ->
            fetchCount++
            Result.failure(IOException("Should not fetch"))
        }
        val coordinator = UserAgentSyncCoordinator(
            presetRepository = presetRepository,
            prefsRepository = prefsRepository,
            httpFetcher = fakeFetcher,
            bundledJsonProvider = ::readBundledUserAgentsJson,
            clock = { nowMs },
            ioDispatcher = testDispatcher,
        )

        assertEquals(SyncOutcome.SkippedFresh, coordinator.sync(force = false))
        assertEquals(0, fetchCount)

        assertEquals(SyncOutcome.Success, coordinator.sync(force = true))
        assertEquals(8, presetRepository.getBundledPresetCount())
        assertEquals(nowMs, prefsRepository.getUserAgentPresetsLastSyncedMs())
    }

    @Test
    fun sync_bundledAndCustomJson_sanitizesCrlfAndPreservesUserPresets() = runTest(testDispatcher) {
        var nowMs = 1_700_000_000_000L
        presetRepository.addUserPreset(title = "My Custom UA", userAgent = "CustomAgent/1.0")

        val coordinator = UserAgentSyncCoordinator(
            presetRepository = presetRepository,
            prefsRepository = prefsRepository,
            httpFetcher = TestHttpFetcher { url, _, _, _ ->
                Result.success(
                    HttpFetchResult(
                        statusCode = 200,
                        finalUrl = url,
                        bodyBytes = """
                        {
                          "user_agents": [
                            {"title": "Injected\r\nTitle", "user_agent": "Mozilla/5.0\r\nX-Injected: 1\nTest"},
                            {"title": "Blank UA", "user_agent": "  \r\n  "},
                            {"title": "Clean Preset", "user_agent": "  ValidBrowser/2.0  "}
                          ]
                        }
                        """.trimIndent().toByteArray(Charsets.UTF_8),
                        contentType = "application/json",
                    ),
                )
            },
            bundledJsonProvider = ::readBundledUserAgentsJson,
            clock = { nowMs },
            ioDispatcher = testDispatcher,
        )

        // 1. Bundled sync seeds 8 presets and preserves USER preset.
        assertEquals(SyncOutcome.Success, coordinator.sync())
        val afterBundled = presetRepository.getAllPresets()
        assertEquals(9, afterBundled.size)
        assertEquals(UserAgentSource.USER, afterBundled.first().source)
        assertEquals("CustomAgent/1.0", afterBundled.first().userAgent)

        // 2. Custom URL sync replaces BUNDLED rows, strips CRLF, drops blanks, and preserves USER rows.
        nowMs += 8L * 24L * 60L * 60L * 1000L
        prefsRepository.setCustomUserAgentsUrl("https://config.example.org/user-agents.json")
        assertEquals(SyncOutcome.Success, coordinator.sync())

        val afterCustom = presetRepository.getAllPresets()
        assertEquals(3, afterCustom.size)
        assertEquals(UserAgentSource.USER, afterCustom[0].source)
        assertEquals("CustomAgent/1.0", afterCustom[0].userAgent)

        val bundled = afterCustom.filter { it.source == UserAgentSource.BUNDLED }
        assertEquals(2, bundled.size)
        assertEquals("Injected Title", bundled[0].title)
        assertEquals("Mozilla/5.0 X-Injected: 1 Test", bundled[0].userAgent)
        assertFalse(bundled.any { '\r' in it.userAgent || '\n' in it.userAgent })
        assertEquals("ValidBrowser/2.0", bundled[1].userAgent)
        assertEquals(nowMs, prefsRepository.getUserAgentPresetsLastSyncedMs())
    }

    @Test
    fun sync_customUrlFails_seedsBundledOnColdStartDoesNotAdvanceTimestampAndReturnsRetry() = runTest(testDispatcher) {
        var nowMs = 1_700_000_000_000L
        val customUrl = "https://config.example.org/user-agents.json"
        prefsRepository.setCustomUserAgentsUrl(customUrl)

        var customMode = CustomMode.NETWORK_FAILURE
        val coordinator = UserAgentSyncCoordinator(
            presetRepository = presetRepository,
            prefsRepository = prefsRepository,
            httpFetcher = TestHttpFetcher { url, _, _, _ ->
                when (customMode) {
                    CustomMode.NETWORK_FAILURE -> Result.failure(IOException("offline"))
                    CustomMode.SUCCESS -> Result.success(
                        HttpFetchResult(
                            statusCode = 200,
                            finalUrl = url,
                            bodyBytes = """{"user_agents":[{"title":"Custom Only","user_agent":"CustomBundled/1.0"}]}"""
                                .toByteArray(Charsets.UTF_8),
                            contentType = "application/json",
                        ),
                    )
                    CustomMode.MALFORMED_JSON -> Result.success(
                        HttpFetchResult(
                            statusCode = 200,
                            finalUrl = url,
                            bodyBytes = """{"user_agents": [broken""".toByteArray(Charsets.UTF_8),
                            contentType = "application/json",
                        ),
                    )
                }
            },
            bundledJsonProvider = ::readBundledUserAgentsJson,
            clock = { nowMs },
            ioDispatcher = testDispatcher,
        )

        // Cold start custom failure: seeds bundled fallback, returns Retry, does NOT advance timestamp.
        val coldRetry = coordinator.sync()
        assertTrue(coldRetry is SyncOutcome.Retry)
        assertEquals(8, presetRepository.getBundledPresetCount())
        assertEquals(0L, prefsRepository.getUserAgentPresetsLastSyncedMs())

        // Subsequent custom success replaces bundled presets and sets timestamp.
        customMode = CustomMode.SUCCESS
        assertEquals(SyncOutcome.Success, coordinator.sync())
        assertEquals(listOf("CustomBundled/1.0"), presetRepository.getAllPresets().map { it.userAgent })
        assertEquals(nowMs, prefsRepository.getUserAgentPresetsLastSyncedMs())

        // Warm-start custom failure preserves existing BUNDLED rows without overwriting and does NOT advance timestamp.
        val syncedAt = nowMs
        nowMs += 8L * 24L * 60L * 60L * 1000L
        customMode = CustomMode.MALFORMED_JSON
        val warmRetry = coordinator.sync()
        assertTrue(warmRetry is SyncOutcome.Retry)
        assertEquals(listOf("CustomBundled/1.0"), presetRepository.getAllPresets().map { it.userAgent })
        assertEquals(syncedAt, prefsRepository.getUserAgentPresetsLastSyncedMs())

        // Cleartext non-loopback custom URL is rejected without network and returns Retry.
        nowMs += 8L * 24L * 60L * 60L * 1000L
        prefsRepository.setCustomUserAgentsUrl("http://insecure.example.org/user-agents.json")
        val insecureRetry = coordinator.sync()
        assertTrue(insecureRetry is SyncOutcome.Retry)
        assertEquals(syncedAt, prefsRepository.getUserAgentPresetsLastSyncedMs())
    }

    private fun readBundledUserAgentsJson(): String {
        val assetsDir = File(requireNotNull(System.getProperty("litebox.assetsDir")))
        return File(assetsDir, "user-agents.json").readText(Charsets.UTF_8)
    }

    private enum class CustomMode {
        NETWORK_FAILURE,
        SUCCESS,
        MALFORMED_JSON,
    }
}
