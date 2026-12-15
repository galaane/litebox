package ai.id.vasperalabs.litebox.core.prefs

import android.content.SharedPreferences
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import ai.id.vasperalabs.litebox.core.database.DatabaseFactory
import ai.id.vasperalabs.litebox.core.database.prefs.PrefsDatabase
import ai.id.vasperalabs.litebox.core.model.DayNightMode
import ai.id.vasperalabs.litebox.core.model.LiteAppsSortOrder
import ai.id.vasperalabs.litebox.core.model.LiteAppsViewMode
import ai.id.vasperalabs.litebox.core.model.ReaderColorTheme
import ai.id.vasperalabs.litebox.core.model.ToolbarPosition
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class PrefsRepositoryTest {
    private lateinit var driver: JdbcSqliteDriver
    private lateinit var database: PrefsDatabase

    @Before
    fun setUp() {
        driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        PrefsDatabase.Schema.create(driver)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        database = DatabaseFactory.createPrefsDatabase(driver)
    }

    @After
    fun tearDown() {
        driver.close()
    }

    @Test
    fun typedPrefs_defaultsAndRoundtrips_matchExpectedSpec() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repository = PrefsRepository(database = database, ioDispatcher = dispatcher)

        // Default typed preferences
        assertTrue(repository.isFeedNotificationsEnabled())
        assertEquals(10_800L, repository.getNotificationsSyncFrequencySec())
        assertTrue(repository.isOpenAfterDownloading())
        assertTrue(repository.isCreateHomeScreenIcons())
        assertFalse(repository.isGesturesEnabled())
        assertEquals(ToolbarPosition.TOP, repository.getToolbarPosition())
        assertFalse(repository.isTrackingProtectionEnabled())
        assertEquals("https://google.com/search?q=", repository.getSearchQueryUrl())
        assertEquals(0L, repository.getTrackingUrlsRemovedCount())
        assertEquals(DayNightMode.SYSTEM, repository.getDarkMode())
        assertEquals(100L, repository.getReaderTextZoomPercent())
        assertEquals(ReaderColorTheme.DARK, repository.getReaderColor())
        assertNull(repository.getReaderFontFile())
        assertEquals(LiteAppsViewMode.LIST, repository.getLiteAppsViewMode())
        assertTrue(repository.isUserscriptsVisible())
        assertEquals(0L, repository.getContentBlockerLastFetchedMs())
        assertEquals(0L, repository.getUserAgentPresetsLastSyncedMs())
        assertEquals(0L, repository.getInstalledVersion())
        assertEquals(0L, repository.getTermsOfUseAgreedMs())
        assertEquals(0L, repository.getTimesLaunched())
        assertNull(repository.getCustomContentBlockersUrl())
        assertNull(repository.getCustomUserAgentsUrl())
        assertNull(repository.getCustomOAuthHostsUrl())

        // Boolean "1"/"0" encoding in raw Pref table
        repository.setTrackingProtectionEnabled(true)
        assertEquals("1", rawPrefValue(PrefsKeys.TRACKING_PROTECTION_ENABLED))
        assertTrue(repository.isTrackingProtectionEnabled())

        repository.setTrackingProtectionEnabled(false)
        assertEquals("0", rawPrefValue(PrefsKeys.TRACKING_PROTECTION_ENABLED))
        assertFalse(repository.isTrackingProtectionEnabled())

        repository.setFeedNotificationsEnabled(false)
        assertFalse(repository.isFeedNotificationsEnabled())
        repository.setOpenAfterDownloading(false)
        assertFalse(repository.isOpenAfterDownloading())
        repository.setCreateHomeScreenIcons(false)
        assertFalse(repository.isCreateHomeScreenIcons())
        repository.setGesturesEnabled(true)
        assertTrue(repository.isGesturesEnabled())
        repository.setUserscriptsVisible(false)
        assertFalse(repository.isUserscriptsVisible())

        // Long string encoding in raw Pref table
        repository.setNotificationsSyncFrequencySec(3_600L)
        assertEquals("3600", rawPrefValue(PrefsKeys.NOTIFICATIONS_SYNC_FREQUENCY_SEC))
        assertEquals(3_600L, repository.getNotificationsSyncFrequencySec())

        repository.setReaderTextZoomPercent(135L)
        assertEquals("135", rawPrefValue(PrefsKeys.READER_TEXT_ZOOM_PERCENT))
        assertEquals(135L, repository.getReaderTextZoomPercent())

        repository.setContentBlockerLastFetchedMs(1_700_000_000_000L)
        assertEquals(1_700_000_000_000L, repository.getContentBlockerLastFetchedMs())
        repository.setUserAgentPresetsLastSyncedMs(1_700_000_001_000L)
        assertEquals(1_700_000_001_000L, repository.getUserAgentPresetsLastSyncedMs())
        repository.setInstalledVersion(42L)
        assertEquals(42L, repository.getInstalledVersion())
        repository.setTermsOfUseAgreedMs(1_700_000_002_000L)
        assertEquals(1_700_000_002_000L, repository.getTermsOfUseAgreedMs())

        // Enum & string roundtrips
        repository.setToolbarPosition(ToolbarPosition.BOTTOM)
        assertEquals("bottom", rawPrefValue(PrefsKeys.TOOLBAR_POSITION))
        assertEquals(ToolbarPosition.BOTTOM, repository.getToolbarPosition())

        repository.setSearchQueryUrl("https://duckduckgo.com/?q=")
        assertEquals("https://duckduckgo.com/?q=", repository.getSearchQueryUrl())

        repository.setDarkMode(DayNightMode.NIGHT)
        assertEquals("night", rawPrefValue(PrefsKeys.DARK_MODE))
        assertEquals(DayNightMode.NIGHT, repository.getDarkMode())

        repository.setReaderColor(ReaderColorTheme.SEPIA)
        assertEquals("sepia", rawPrefValue(PrefsKeys.READER_COLOR))
        assertEquals(ReaderColorTheme.SEPIA, repository.getReaderColor())

        repository.setReaderFontFile("/data/user/0/ai.id.vasperalabs.litebox/files/fonts/Inter.ttf")
        assertEquals("/data/user/0/ai.id.vasperalabs.litebox/files/fonts/Inter.ttf", repository.getReaderFontFile())
        repository.setReaderFontFile(null)
        assertNull(repository.getReaderFontFile())

        repository.setLiteAppsViewMode(LiteAppsViewMode.GRID)
        assertEquals("grid", rawPrefValue(PrefsKeys.LITE_APPS_VIEW))
        assertEquals(LiteAppsViewMode.GRID, repository.getLiteAppsViewMode())

        // Nullable custom config URLs: null -> set -> clear to null
        repository.setCustomContentBlockersUrl("https://example.org/blockers.json")
        assertEquals("https://example.org/blockers.json", repository.getCustomContentBlockersUrl())
        repository.setCustomContentBlockersUrl(null)
        assertNull(repository.getCustomContentBlockersUrl())

        repository.setCustomUserAgentsUrl("https://example.org/ua.json")
        assertEquals("https://example.org/ua.json", repository.getCustomUserAgentsUrl())
        repository.setCustomUserAgentsUrl(null)
        assertNull(repository.getCustomUserAgentsUrl())

        repository.setCustomOAuthHostsUrl("https://example.org/oauth.json")
        assertEquals("https://example.org/oauth.json", repository.getCustomOAuthHostsUrl())
        repository.setCustomOAuthHostsUrl(null)
        assertNull(repository.getCustomOAuthHostsUrl())
    }

    @Test
    fun incrementTrackingUrlsRemovedCount_multipleCalls_incrementsAtomically() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repository = PrefsRepository(database = database, ioDispatcher = dispatcher)

        assertEquals(3L, repository.incrementTrackingUrlsRemovedCount(3L))
        assertEquals(8L, repository.incrementTrackingUrlsRemovedCount(5L))
        assertEquals(8L, repository.incrementTrackingUrlsRemovedCount(0L))
        assertEquals(8L, repository.getTrackingUrlsRemovedCount())
        assertEquals("8", rawPrefValue(PrefsKeys.TRACKING_URLS_REMOVED_COUNT))

        var rejectedNegativeDelta = false
        try {
            repository.incrementTrackingUrlsRemovedCount(-1L)
        } catch (_: IllegalArgumentException) {
            rejectedNegativeDelta = true
        }
        assertTrue(rejectedNegativeDelta)

        assertEquals(1L, repository.incrementTimesLaunched())
        assertEquals(2L, repository.incrementTimesLaunched())
        assertEquals(2L, repository.getTimesLaunched())
    }

    @Test
    fun legacyFallback_missingDbKey_migratesOnceIntoPrefsDatabase() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fakeFallback = MutableFakeLegacyFallback(
            booleans = mutableMapOf("pref_tracking_protection" to true),
            longs = mutableMapOf(
                "NOTIFICATIONS_SYNC_FREQUENCY_SEC" to 21_600L,
                "reader_text_zoom_percent" to 150L,
            ),
            strings = mutableMapOf("dark_mode" to "night"),
        )
        val repository = PrefsRepository(
            database = database,
            legacyFallback = fakeFallback,
            ioDispatcher = dispatcher,
        )

        assertTrue(repository.isTrackingProtectionEnabled())
        assertEquals("1", rawPrefValue(PrefsKeys.TRACKING_PROTECTION_ENABLED))

        assertEquals(21_600L, repository.getNotificationsSyncFrequencySec())
        assertEquals("21600", rawPrefValue(PrefsKeys.NOTIFICATIONS_SYNC_FREQUENCY_SEC))

        assertEquals(150L, repository.getReaderTextZoomPercent())
        assertEquals("150", rawPrefValue(PrefsKeys.READER_TEXT_ZOOM_PERCENT))

        assertEquals(DayNightMode.NIGHT, repository.getDarkMode())
        assertEquals("night", rawPrefValue(PrefsKeys.DARK_MODE))

        // Mutating legacy fallback must NOT affect subsequent reads because PrefsDatabase now owns the key.
        fakeFallback.booleans["pref_tracking_protection"] = false
        fakeFallback.longs["NOTIFICATIONS_SYNC_FREQUENCY_SEC"] = 900L
        fakeFallback.strings["dark_mode"] = "day"

        assertTrue(repository.isTrackingProtectionEnabled())
        assertEquals(21_600L, repository.getNotificationsSyncFrequencySec())
        assertEquals(DayNightMode.NIGHT, repository.getDarkMode())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun observePreferences_updatesOnWrite_emitsUpdatedValues() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repository = PrefsRepository(database = database, ioDispatcher = dispatcher)

        assertFalse(repository.observeTrackingProtectionEnabled().first())
        assertEquals(0L, repository.observeTrackingUrlsRemovedCount().first())
        assertEquals(10_800L, repository.observeNotificationsSyncFrequencySec().first())
        assertTrue(repository.observeFeedNotificationsEnabled().first())

        val trackingEmissions = mutableListOf<Boolean>()
        val collectJob = launch(dispatcher) {
            repository.observeTrackingProtectionEnabled()
                .take(2)
                .toList(trackingEmissions)
        }
        advanceUntilIdle()
        repository.setTrackingProtectionEnabled(true)
        advanceUntilIdle()
        collectJob.join()

        assertEquals(listOf(false, true), trackingEmissions)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun observeDarkMode_emitsInitialAndUpdatedModes() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repository = PrefsRepository(database = database, ioDispatcher = dispatcher)

        val emissions = mutableListOf<DayNightMode>()
        val collectJob = launch(dispatcher) {
            repository.observeDarkMode()
                .take(3)
                .toList(emissions)
        }
        advanceUntilIdle()

        repository.setDarkMode(DayNightMode.NIGHT)
        advanceUntilIdle()
        repository.setDarkMode(DayNightMode.DAY)
        advanceUntilIdle()
        collectJob.join()

        assertEquals(listOf(DayNightMode.SYSTEM, DayNightMode.NIGHT, DayNightMode.DAY), emissions)
    }

    @Test
    fun sortOrderAndCustomLibraryUrl_persistAndClearCleanly() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repository = PrefsRepository(database = database, ioDispatcher = dispatcher)

        assertEquals(LiteAppsSortOrder.MANUAL, repository.getLiteAppsSortOrder())
        repository.setLiteAppsSortOrder(LiteAppsSortOrder.ALPHABETICAL)
        assertEquals("alphabetical", rawPrefValue(PrefsKeys.LITE_APPS_SORT_ORDER))
        assertEquals(LiteAppsSortOrder.ALPHABETICAL, repository.getLiteAppsSortOrder())

        repository.setLiteAppsSortOrder(LiteAppsSortOrder.SANDBOX)
        assertEquals("sandbox", rawPrefValue(PrefsKeys.LITE_APPS_SORT_ORDER))
        assertEquals(LiteAppsSortOrder.SANDBOX, repository.getLiteAppsSortOrder())

        assertNull(repository.getCustomLiteAppsLibraryUrl())
        repository.setCustomLiteAppsLibraryUrl("https://catalog.example/apps.json")
        assertEquals("https://catalog.example/apps.json", rawPrefValue(PrefsKeys.CUSTOM_LITEAPPS_LIBRARY_URL))
        assertEquals("https://catalog.example/apps.json", repository.getCustomLiteAppsLibraryUrl())

        repository.setCustomLiteAppsLibraryUrl(null)
        assertNull(rawPrefValue(PrefsKeys.CUSTOM_LITEAPPS_LIBRARY_URL))
        assertNull(repository.getCustomLiteAppsLibraryUrl())
    }

    @Test
    fun customUserScriptsLibraryUrl_defaultsNullAndRoundtripsUrlOrClear() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repository = PrefsRepository(database = database, ioDispatcher = dispatcher)

        assertNull(repository.getCustomUserScriptsLibraryUrl())

        repository.setCustomUserScriptsLibraryUrl("https://catalog.example/userscripts.json")
        assertEquals(
            "https://catalog.example/userscripts.json",
            rawPrefValue(PrefsKeys.CUSTOM_USERSCRIPTS_LIBRARY_URL),
        )
        assertEquals(
            "https://catalog.example/userscripts.json",
            repository.getCustomUserScriptsLibraryUrl(),
        )

        repository.setCustomUserScriptsLibraryUrl(null)
        assertNull(rawPrefValue(PrefsKeys.CUSTOM_USERSCRIPTS_LIBRARY_URL))
        assertNull(repository.getCustomUserScriptsLibraryUrl())
    }

    @Test
    fun resetTooltipsAndWarnings_likeWildcardEscaping_deletesOnlyMatchingPrefix() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repository = PrefsRepository(database = database, ioDispatcher = dispatcher)

        database.prefQueries.upsert("throttle.tooltips.disabled_by_user", "1")
        database.prefQueries.upsert("throttle.my_id.count", "3")
        database.prefQueries.upsert("throttle.myXid.count", "4")
        database.prefQueries.upsert("throttle.100%real.count", "5")
        database.prefQueries.upsert("throttle.1000real.count", "6")
        repository.setThrottleDisabled("webview_alerts", true)
        repository.setTrackingProtectionEnabled(true)

        assertTrue(repository.isThrottleDisabled("tooltips"))
        assertTrue(repository.isThrottleDisabled("webview_alerts"))

        repository.resetTooltips()
        assertNull(rawPrefValue("throttle.tooltips.disabled_by_user"))
        assertEquals("3", rawPrefValue("throttle.my_id.count"))
        assertEquals("4", rawPrefValue("throttle.myXid.count"))
        assertEquals("1", rawPrefValue("throttle.webview_alerts.disabled_by_user"))

        // Prefix deletion must escape '_' and '%' literals so wildcards do not match unrelated keys.
        repository.deleteByPrefix("throttle.my_id.")
        assertNull(rawPrefValue("throttle.my_id.count"))
        assertEquals("4", rawPrefValue("throttle.myXid.count"))

        repository.deleteByPrefix("throttle.100%real.")
        assertNull(rawPrefValue("throttle.100%real.count"))
        assertEquals("6", rawPrefValue("throttle.1000real.count"))

        database.prefQueries.upsert("throttle.a\\b.count", "7")
        database.prefQueries.upsert("throttle.ab.count", "8")
        repository.deleteByPrefix("throttle.a\\b.")
        assertNull(rawPrefValue("throttle.a\\b.count"))
        assertEquals("8", rawPrefValue("throttle.ab.count"))

        repository.resetWarnings()
        assertNull(rawPrefValue("throttle.myXid.count"))
        assertNull(rawPrefValue("throttle.1000real.count"))
        assertNull(rawPrefValue("throttle.ab.count"))
        assertNull(rawPrefValue("throttle.webview_alerts.disabled_by_user"))
        assertEquals("1", rawPrefValue(PrefsKeys.TRACKING_PROTECTION_ENABLED))
    }

    @Test
    fun sharedPreferencesLegacyFallback_mixedIntLongStringBoolean_parsesSafely() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val fakeSp = InMemorySharedPreferences(
            mapOf(
                "NOTIFICATIONS_FROM_FEEDS" to false,
                "NOTIFICATIONS_SYNC_FREQUENCY_SEC" to "86400",
                "tracking_urls_removed_count" to 19, // legacy Int
                "reader_text_zoom_percent" to 125, // legacy Int
                "search_query_url" to "https://kagi.com/search?q=",
            ),
        )
        val repository = PrefsRepository(
            database = database,
            legacyFallback = SharedPreferencesLegacyFallback(fakeSp),
            ioDispatcher = dispatcher,
        )

        assertFalse(repository.isFeedNotificationsEnabled())
        assertEquals(86_400L, repository.getNotificationsSyncFrequencySec())
        assertEquals(19L, repository.getTrackingUrlsRemovedCount())
        assertEquals(125L, repository.getReaderTextZoomPercent())
        assertEquals("https://kagi.com/search?q=", repository.getSearchQueryUrl())
        assertTrue(repository.isOpenAfterDownloading()) // absent in SP -> default true
    }

    @Test
    fun userAgentBundledMigrationVersion_defaultsToZeroAndPersists() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repository = PrefsRepository(database = database, ioDispatcher = dispatcher)

        assertEquals(0L, repository.getUserAgentBundledMigrationVersion())
        repository.setUserAgentBundledMigrationVersion(1L)
        assertEquals("1", rawPrefValue(PrefsKeys.UA_BUNDLED_MIGRATION_VERSION))
        assertEquals(1L, repository.getUserAgentBundledMigrationVersion())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun oauthUaCompatEnabled_defaultsTruePersistsAndObservesUpdates() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repository = PrefsRepository(database = database, ioDispatcher = dispatcher)

        assertTrue(repository.isOAuthUaCompatEnabled())
        assertTrue(repository.observeOAuthUaCompatEnabled().first())

        val emissions = mutableListOf<Boolean>()
        val collectJob = launch(dispatcher) {
            repository.observeOAuthUaCompatEnabled()
                .take(3)
                .toList(emissions)
        }
        advanceUntilIdle()

        repository.setOAuthUaCompatEnabled(false)
        advanceUntilIdle()
        assertFalse(repository.isOAuthUaCompatEnabled())
        assertEquals("0", rawPrefValue(PrefsKeys.OAUTH_UA_COMPAT_ENABLED))

        repository.setOAuthUaCompatEnabled(true)
        advanceUntilIdle()
        assertTrue(repository.isOAuthUaCompatEnabled())
        assertEquals("1", rawPrefValue(PrefsKeys.OAUTH_UA_COMPAT_ENABLED))

        collectJob.join()
        assertEquals(listOf(true, false, true), emissions)
    }

    @Test
    fun sandboxGovernancePrefs_defaultsAndNormalizationOnSaveAndRead() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repository = PrefsRepository(database = database, ioDispatcher = dispatcher)

        assertEquals(4, repository.getSandboxMaxConcurrentProcesses())
        assertEquals(30, repository.getSandboxIdleTimeoutMinutes())

        repository.setSandboxMaxConcurrentProcesses(-5)
        assertEquals("0", rawPrefValue(PrefsKeys.SANDBOX_MAX_CONCURRENT_PROCESSES))
        assertEquals(0, repository.getSandboxMaxConcurrentProcesses())

        repository.setSandboxMaxConcurrentProcesses(1)
        assertEquals("2", rawPrefValue(PrefsKeys.SANDBOX_MAX_CONCURRENT_PROCESSES))
        assertEquals(2, repository.getSandboxMaxConcurrentProcesses())

        repository.setSandboxMaxConcurrentProcesses(15)
        assertEquals("10", rawPrefValue(PrefsKeys.SANDBOX_MAX_CONCURRENT_PROCESSES))
        assertEquals(10, repository.getSandboxMaxConcurrentProcesses())

        database.prefQueries.upsert(PrefsKeys.SANDBOX_MAX_CONCURRENT_PROCESSES, "1")
        assertEquals(2, repository.getSandboxMaxConcurrentProcesses())

        repository.setSandboxIdleTimeoutMinutes(-3)
        assertEquals("0", rawPrefValue(PrefsKeys.SANDBOX_IDLE_TIMEOUT_MINUTES))
        assertEquals(0, repository.getSandboxIdleTimeoutMinutes())

        repository.setSandboxIdleTimeoutMinutes(1)
        assertEquals("5", rawPrefValue(PrefsKeys.SANDBOX_IDLE_TIMEOUT_MINUTES))
        assertEquals(5, repository.getSandboxIdleTimeoutMinutes())

        repository.setSandboxIdleTimeoutMinutes(9999)
        assertEquals("1440", rawPrefValue(PrefsKeys.SANDBOX_IDLE_TIMEOUT_MINUTES))
        assertEquals(1440, repository.getSandboxIdleTimeoutMinutes())

        database.prefQueries.upsert(PrefsKeys.SANDBOX_IDLE_TIMEOUT_MINUTES, "9999")
        assertEquals(1440, repository.getSandboxIdleTimeoutMinutes())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun observeSearchQueryUrl_emitsDefaultAndImmediateUpdates() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repository = PrefsRepository(database = database, ioDispatcher = dispatcher)

        assertEquals(PrefsKeys.DEFAULT_SEARCH_QUERY_URL, repository.observeSearchQueryUrl().first())

        val emissions = mutableListOf<String>()
        val collectJob = launch(dispatcher) {
            repository.observeSearchQueryUrl()
                .take(2)
                .toList(emissions)
        }
        advanceUntilIdle()

        repository.setSearchQueryUrl("https://duckduckgo.com/?q=")
        advanceUntilIdle()
        collectJob.join()

        assertEquals(listOf(PrefsKeys.DEFAULT_SEARCH_QUERY_URL, "https://duckduckgo.com/?q="), emissions)
    }

    private fun rawPrefValue(key: String): String? =
        database.prefQueries.getByKey(key).executeAsOneOrNull()?.value_

    private class MutableFakeLegacyFallback(
        val booleans: MutableMap<String, Boolean> = mutableMapOf(),
        val longs: MutableMap<String, Long> = mutableMapOf(),
        val strings: MutableMap<String, String> = mutableMapOf(),
    ) : LegacyPrefsFallback {
        override fun getBoolean(legacyKey: String): Boolean? = booleans[legacyKey]
        override fun getLong(legacyKey: String): Long? = longs[legacyKey]
        override fun getString(legacyKey: String): String? = strings[legacyKey]
    }

    private class InMemorySharedPreferences(
        private val values: Map<String, Any?>,
    ) : SharedPreferences {
        override fun getAll(): MutableMap<String, *> = values.toMutableMap()
        override fun getString(key: String?, defValue: String?): String? =
            (values[key] as? String) ?: defValue
        override fun getStringSet(key: String?, defValues: MutableSet<String>?): MutableSet<String>? = defValues
        override fun getInt(key: String?, defValue: Int): Int = (values[key] as? Int) ?: defValue
        override fun getLong(key: String?, defValue: Long): Long = (values[key] as? Long) ?: defValue
        override fun getFloat(key: String?, defValue: Float): Float = (values[key] as? Float) ?: defValue
        override fun getBoolean(key: String?, defValue: Boolean): Boolean = (values[key] as? Boolean) ?: defValue
        override fun contains(key: String?): Boolean = values.containsKey(key)
        override fun edit(): SharedPreferences.Editor = throw UnsupportedOperationException()
        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit
    }
}
