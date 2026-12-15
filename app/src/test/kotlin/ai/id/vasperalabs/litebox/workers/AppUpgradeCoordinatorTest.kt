package ai.id.vasperalabs.litebox.workers

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import ai.id.vasperalabs.litebox.TestHttpFetcher
import ai.id.vasperalabs.litebox.core.database.DatabaseFactory
import ai.id.vasperalabs.litebox.core.database.LiteAppRepository
import ai.id.vasperalabs.litebox.core.database.UserAgentPresetRepository
import ai.id.vasperalabs.litebox.core.model.BundledUserAgentItem
import ai.id.vasperalabs.litebox.core.model.CoreWebViewSettings
import ai.id.vasperalabs.litebox.core.model.DEFAULT_LITE_APP_KEY
import ai.id.vasperalabs.litebox.core.model.LiteApp
import ai.id.vasperalabs.litebox.core.model.UserAgentSource
import ai.id.vasperalabs.litebox.core.prefs.PrefsRepository
import ai.id.vasperalabs.litebox.openInMemoryLiteBoxDb
import ai.id.vasperalabs.litebox.openInMemoryPrefsDb
import kotlinx.coroutines.CancellationException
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

class AppUpgradeCoordinatorTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var prefsDriver: JdbcSqliteDriver
    private lateinit var liteBoxDriver: JdbcSqliteDriver
    private lateinit var prefsRepository: PrefsRepository
    private lateinit var liteAppRepository: LiteAppRepository
    private lateinit var userAgentPresetRepository: UserAgentPresetRepository

    @Before
    fun setUp() {
        val prefs = openInMemoryPrefsDb()
        prefsDriver = prefs.driver
        prefsRepository = PrefsRepository(prefs.db, ioDispatcher = testDispatcher)

        val liteBox = openInMemoryLiteBoxDb()
        liteBoxDriver = liteBox.driver
        val liteBoxDb = liteBox.db
        liteAppRepository = LiteAppRepository(liteBoxDb, liteBoxDriver, ioDispatcher = testDispatcher)
        userAgentPresetRepository = UserAgentPresetRepository(liteBoxDb, ioDispatcher = testDispatcher)
    }

    @After
    fun tearDown() {
        liteBoxDriver.close()
        prefsDriver.close()
    }

    @Test
    fun handleAppUpgrade_firstInstallSameVersionAndUpgrade_tracksInstalledVersion() = runTest(testDispatcher) {
        val loggedMessages = mutableListOf<String>()
        val coordinator = AppUpgradeCoordinator(
            prefsRepository = prefsRepository,
            debugLogger = { loggedMessages += it },
        )

        // First install (0 -> 1)
        val firstInstall = coordinator.handleAppUpgrade(1L)
        assertEquals(UpgradeResult(previousVersion = 0L, currentVersion = 1L, upgraded = true), firstInstall)
        assertEquals(1L, prefsRepository.getInstalledVersion())
        assertEquals(listOf("lastVersion: 0; thisVersion: 1"), loggedMessages)

        // Same version (1 -> 1) is a no-op
        val sameVersion = coordinator.handleAppUpgrade(1L)
        assertEquals(UpgradeResult(previousVersion = 1L, currentVersion = 1L, upgraded = false), sameVersion)
        assertFalse(sameVersion.upgraded)
        assertEquals(1L, prefsRepository.getInstalledVersion())
        assertEquals(1, loggedMessages.size)

        // Upgrade (1 -> 2)
        val versionBump = coordinator.handleAppUpgrade(2L)
        assertEquals(UpgradeResult(previousVersion = 1L, currentVersion = 2L, upgraded = true), versionBump)
        assertTrue(versionBump.upgraded)
        assertEquals(2L, prefsRepository.getInstalledVersion())
        assertEquals(listOf("lastVersion: 0; thisVersion: 1", "lastVersion: 1; thisVersion: 2"), loggedMessages)
    }

    @Test
    fun migrateBundledUserAgentsIfNeeded_refreshesBundledMigratesAppsAndDefaultAndIsIdempotent() = runTest(testDispatcher) {
        seedLegacyV1BundledPresets()
        userAgentPresetRepository.addUserPreset(title = "My Custom", userAgent = CUSTOM_UA)

        liteAppRepository.upsertLiteApp(
            LiteApp(
                key = "app-mobile",
                name = "Mobile App",
                startUrl = "https://mobile.example/",
                settings = CoreWebViewSettings(userAgent = V1_ANDROID_CHROME_UA),
            ),
        )
        liteAppRepository.upsertLiteApp(
            LiteApp(
                key = "app-firefox",
                name = "Firefox App",
                startUrl = "https://firefox.example/",
                settings = CoreWebViewSettings(userAgent = V1_LINUX_FIREFOX_UA),
            ),
        )
        liteAppRepository.upsertLiteApp(
            LiteApp(
                key = "app-custom",
                name = "Custom App",
                startUrl = "https://custom.example/",
                settings = CoreWebViewSettings(userAgent = CUSTOM_UA),
            ),
        )
        liteAppRepository.updateSettings(
            key = DEFAULT_LITE_APP_KEY,
            settings = CoreWebViewSettings(userAgent = V1_LINUX_CHROME_UA),
        )

        val coordinator = createCoordinatorWithSync()

        assertTrue(coordinator.migrateBundledUserAgentsIfNeeded())

        val presets = userAgentPresetRepository.getAllPresets()
        val userPresets = presets.filter { it.source == UserAgentSource.USER }
        val bundledPresets = presets.filter { it.source == UserAgentSource.BUNDLED }
        assertEquals(listOf(CUSTOM_UA), userPresets.map { it.userAgent })
        assertEquals(
            setOf(
                NEW_LINUX_CHROME_UA,
                WINDOWS_CHROME_UA,
                WINDOWS_EDGE_UA,
                NEW_LINUX_FIREFOX_UA,
                SAFARI_MACOS_UA,
                NEW_ANDROID_CHROME_UA,
                ANDROID_FIREFOX_UA,
                IOS_SAFARI_UA,
            ),
            bundledPresets.map { it.userAgent }.toSet(),
        )

        assertEquals(NEW_ANDROID_CHROME_UA, liteAppRepository.getByKey("app-mobile")?.settings?.userAgent)
        assertEquals(NEW_LINUX_FIREFOX_UA, liteAppRepository.getByKey("app-firefox")?.settings?.userAgent)
        assertEquals(CUSTOM_UA, liteAppRepository.getByKey("app-custom")?.settings?.userAgent)
        assertEquals(NEW_LINUX_CHROME_UA, liteAppRepository.getByKey(DEFAULT_LITE_APP_KEY)?.settings?.userAgent)
        assertEquals(2L, prefsRepository.getUserAgentBundledMigrationVersion())

        // Revert app-mobile back to literal v1.0.0 Chrome/131 UA; a subsequent migration check must NOT overwrite it.
        liteAppRepository.updateSettings(
            key = "app-mobile",
            settings = CoreWebViewSettings(userAgent = V1_LINUX_CHROME_UA),
        )
        assertFalse(coordinator.migrateBundledUserAgentsIfNeeded())
        assertEquals(V1_LINUX_CHROME_UA, liteAppRepository.getByKey("app-mobile")?.settings?.userAgent)
    }

    @Test
    fun migrateBundledUserAgentsIfNeeded_customCatalogUrlSet_doesNotOverwriteCustomCatalog() = runTest(testDispatcher) {
        prefsRepository.setCustomUserAgentsUrl("https://custom.example/ua.json")
        userAgentPresetRepository.syncBundledPresets(
            listOf(BundledUserAgentItem(title = "Remote Preset", userAgent = "RemotePreset/1.0")),
        )

        var syncInvocations = 0
        val syncCoordinator = createUserAgentSyncCoordinator()
        val coordinator = AppUpgradeCoordinator(
            prefsRepository = prefsRepository,
            liteAppRepository = liteAppRepository,
            refreshBundledUserAgentsFn = {
                syncInvocations++
                syncCoordinator.sync(force = true) == SyncOutcome.Success
            },
        )

        assertTrue(coordinator.migrateBundledUserAgentsIfNeeded())
        assertEquals(0, syncInvocations)
        assertEquals(listOf("RemotePreset/1.0"), userAgentPresetRepository.getAllPresets().map { it.userAgent })
        assertEquals(2L, prefsRepository.getUserAgentBundledMigrationVersion())
    }

    @Test
    fun handleAppUpgrade_invokesBundledUaMigration() = runTest(testDispatcher) {
        seedLegacyV1BundledPresets()
        liteAppRepository.upsertLiteApp(
            LiteApp(
                key = "app-mobile",
                name = "Mobile App",
                startUrl = "https://mobile.example/",
                settings = CoreWebViewSettings(userAgent = V1_ANDROID_CHROME_UA),
            ),
        )

        val coordinator = createCoordinatorWithSync()

        val result = coordinator.handleAppUpgrade(2L)
        assertEquals(UpgradeResult(previousVersion = 0L, currentVersion = 2L, upgraded = true), result)
        assertEquals(2L, prefsRepository.getUserAgentBundledMigrationVersion())
        assertEquals(NEW_ANDROID_CHROME_UA, liteAppRepository.getByKey("app-mobile")?.settings?.userAgent)
        assertTrue(userAgentPresetRepository.getAllPresets().any { it.userAgent == NEW_ANDROID_CHROME_UA })

        // Subsequent upgrade must not re-run the one-time migration.
        liteAppRepository.updateSettings(
            key = "app-mobile",
            settings = CoreWebViewSettings(userAgent = V1_ANDROID_CHROME_UA),
        )
        coordinator.handleAppUpgrade(3L)
        assertEquals(V1_ANDROID_CHROME_UA, liteAppRepository.getByKey("app-mobile")?.settings?.userAgent)
    }

    @Test
    fun migrateBundledUserAgentsIfNeeded_refreshFailureAbortsWithoutAdvancingVersion_andHandleAppUpgradePropagatesCancellation() =
        runTest(testDispatcher) {
            var shouldSucceed = false
            val coordinator = AppUpgradeCoordinator(
                prefsRepository = prefsRepository,
                liteAppRepository = liteAppRepository,
                refreshBundledUserAgentsFn = { shouldSucceed },
            )
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = "app-mobile",
                    name = "Mobile App",
                    startUrl = "https://mobile.example/",
                    settings = CoreWebViewSettings(userAgent = V1_ANDROID_CHROME_UA),
                ),
            )

            assertFalse(coordinator.migrateBundledUserAgentsIfNeeded())
            assertEquals(0L, prefsRepository.getUserAgentBundledMigrationVersion())
            assertEquals(V1_ANDROID_CHROME_UA, liteAppRepository.getByKey("app-mobile")?.settings?.userAgent)

            shouldSucceed = true
            assertTrue(coordinator.migrateBundledUserAgentsIfNeeded())
            assertEquals(2L, prefsRepository.getUserAgentBundledMigrationVersion())
            assertEquals(NEW_ANDROID_CHROME_UA, liteAppRepository.getByKey("app-mobile")?.settings?.userAgent)

            // Non-cancellation error in handleAppUpgrade is caught best-effort after version tracking; CancellationException propagates.
            val freshPrefsHolder = openInMemoryPrefsDb()
            val freshPrefsDriver = freshPrefsHolder.driver
            try {
                val freshPrefs = PrefsRepository(
                    freshPrefsHolder.db,
                    ioDispatcher = testDispatcher,
                )
                val throwingCoordinator = AppUpgradeCoordinator(
                    prefsRepository = freshPrefs,
                    refreshBundledUserAgentsFn = { throw IllegalStateException("boom") },
                )
                val upgradeResult = throwingCoordinator.handleAppUpgrade(2L)
                assertEquals(UpgradeResult(previousVersion = 0L, currentVersion = 2L, upgraded = true), upgradeResult)
                assertEquals(2L, freshPrefs.getInstalledVersion())
                assertEquals(0L, freshPrefs.getUserAgentBundledMigrationVersion())

                val cancellingCoordinator = AppUpgradeCoordinator(
                    prefsRepository = freshPrefs,
                    refreshBundledUserAgentsFn = { throw CancellationException("cancelled") },
                )
                var cancelled = false
                try {
                    cancellingCoordinator.handleAppUpgrade(3L)
                } catch (_: CancellationException) {
                    cancelled = true
                }
                assertTrue(cancelled)
            } finally {
                freshPrefsDriver.close()
            }
        }

    @Test
    fun migrateBundledUserAgentsIfNeeded_v1DeviceUpgradesToV2_refreshesEightPresetsPreservingUserAndCustomLiteApps() =
        runTest(testDispatcher) {
            prefsRepository.setUserAgentBundledMigrationVersion(1L)
            userAgentPresetRepository.syncBundledPresets(
                listOf(
                    BundledUserAgentItem(title = "Chrome on Linux (Desktop)", userAgent = NEW_LINUX_CHROME_UA),
                    BundledUserAgentItem(title = "Firefox on Linux (Desktop)", userAgent = NEW_LINUX_FIREFOX_UA),
                    BundledUserAgentItem(title = "Safari on macOS (Desktop)", userAgent = SAFARI_MACOS_UA),
                    BundledUserAgentItem(title = "Chrome on Android (Mobile)", userAgent = NEW_ANDROID_CHROME_UA),
                ),
            )
            userAgentPresetRepository.addUserPreset(title = "My Custom", userAgent = CUSTOM_UA)
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = "app-custom",
                    name = "Custom App",
                    startUrl = "https://custom.example/",
                    settings = CoreWebViewSettings(userAgent = CUSTOM_UA),
                ),
            )
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = "app-firefox",
                    name = "Firefox App",
                    startUrl = "https://firefox.example/",
                    settings = CoreWebViewSettings(userAgent = NEW_LINUX_FIREFOX_UA),
                ),
            )

            val coordinator = createCoordinatorWithSync()
            assertTrue(coordinator.migrateBundledUserAgentsIfNeeded())
            assertEquals(2L, prefsRepository.getUserAgentBundledMigrationVersion())

            val presets = userAgentPresetRepository.getAllPresets()
            val userPresets = presets.filter { it.source == UserAgentSource.USER }
            val bundledPresets = presets.filter { it.source == UserAgentSource.BUNDLED }
            assertEquals(listOf(CUSTOM_UA), userPresets.map { it.userAgent })
            assertEquals(
                mapOf(
                    "Chrome on Linux (Desktop)" to NEW_LINUX_CHROME_UA,
                    "Chrome on Windows (Desktop)" to WINDOWS_CHROME_UA,
                    "Edge on Windows (Desktop)" to WINDOWS_EDGE_UA,
                    "Firefox on Linux (Desktop)" to NEW_LINUX_FIREFOX_UA,
                    "Safari on macOS (Desktop)" to SAFARI_MACOS_UA,
                    "Chrome on Android (Mobile)" to NEW_ANDROID_CHROME_UA,
                    "Firefox on Android (Mobile)" to ANDROID_FIREFOX_UA,
                    "Safari on iPhone (iOS)" to IOS_SAFARI_UA,
                ),
                bundledPresets.associate { it.title to it.userAgent },
            )
            assertEquals(CUSTOM_UA, liteAppRepository.getByKey("app-custom")?.settings?.userAgent)
            assertEquals(NEW_LINUX_FIREFOX_UA, liteAppRepository.getByKey("app-firefox")?.settings?.userAgent)

            // Idempotent once stamped at v2.
            assertFalse(coordinator.migrateBundledUserAgentsIfNeeded())
        }

    @Test
    fun handleAppUpgrade_runsStorageV2MigrationIdempotently() = runTest(testDispatcher) {
        val prefsDb = DatabaseFactory.createPrefsDatabase(prefsDriver)
        val liteBoxDb = DatabaseFactory.createLiteBoxDatabase(liteBoxDriver)
        val uaRepo = ai.id.vasperalabs.litebox.core.database.DomainUserAgentRuleRepository(liteBoxDb, ioDispatcher = testDispatcher)
        val sslRepo = ai.id.vasperalabs.litebox.core.database.SslOverrideRepositoryStore(liteBoxDb, ioDispatcher = testDispatcher)
        val activityRepo = ai.id.vasperalabs.litebox.core.database.SandboxActivityRepository(liteBoxDb, ioDispatcher = testDispatcher)
        val migrator = ai.id.vasperalabs.litebox.core.prefs.StorageV2Migrator(
            prefsDatabase = prefsDb,
            liteBoxDatabase = liteBoxDb,
            domainUserAgentRuleRepository = uaRepo,
            sslOverrideRepositoryStore = sslRepo,
            sandboxActivityRepository = activityRepo,
            ioDispatcher = testDispatcher,
            clockMs = { 1_700_000_000_000L },
        )

        prefsDb.prefQueries.upsert(
            ai.id.vasperalabs.litebox.core.prefs.PrefsKeys.DOMAIN_UA_RULES_V1,
            """[{"host_pattern":"*.legacy.example","user_agent":"$NEW_LINUX_FIREFOX_UA","enabled":true}]""",
        )

        val coordinator = AppUpgradeCoordinator(
            prefsRepository = prefsRepository,
            liteAppRepository = liteAppRepository,
            storageV2Migrator = migrator,
        )

        val firstUpgrade = coordinator.handleAppUpgrade(2L)
        assertTrue(firstUpgrade.upgraded)
        assertEquals(1, uaRepo.getAllRules().size)
        assertEquals("*.legacy.example", uaRepo.getAllRules().single().hostPattern)
        assertEquals("1", prefsDb.prefQueries.getByKey(ai.id.vasperalabs.litebox.core.prefs.PrefsKeys.STORAGE_V2_MIGRATION_DONE).executeAsOneOrNull()?.value_)

        // Subsequent invocation is idempotent.
        assertFalse(coordinator.migrateStorageV2IfNeeded())
    }

    private suspend fun seedLegacyV1BundledPresets() {
        userAgentPresetRepository.syncBundledPresets(
            listOf(
                BundledUserAgentItem(title = "Chrome on Linux (Desktop)", userAgent = V1_LINUX_CHROME_UA),
                BundledUserAgentItem(title = "Firefox on Linux (Desktop)", userAgent = V1_LINUX_FIREFOX_UA),
                BundledUserAgentItem(title = "Safari on macOS (Desktop)", userAgent = SAFARI_MACOS_UA),
                BundledUserAgentItem(title = "Chrome on Android (Mobile)", userAgent = V1_ANDROID_CHROME_UA),
            ),
        )
    }

    private fun createUserAgentSyncCoordinator(): UserAgentSyncCoordinator =
        UserAgentSyncCoordinator(
            presetRepository = userAgentPresetRepository,
            prefsRepository = prefsRepository,
            httpFetcher = TestHttpFetcher(
                onFetch = { url, _, _, _ -> Result.failure(IOException("Unexpected network call: $url")) },
            ),
            bundledJsonProvider = ::readBundledUserAgentsJson,
            ioDispatcher = testDispatcher,
        )

    private fun createCoordinatorWithSync(): AppUpgradeCoordinator {
        val syncCoordinator = createUserAgentSyncCoordinator()
        return AppUpgradeCoordinator(
            prefsRepository = prefsRepository,
            liteAppRepository = liteAppRepository,
            refreshBundledUserAgentsFn = { syncCoordinator.sync(force = true) == SyncOutcome.Success },
        )
    }

    private fun readBundledUserAgentsJson(): String {
        val assetsDir = File(requireNotNull(System.getProperty("litebox.assetsDir")))
        return File(assetsDir, "user-agents.json").readText(Charsets.UTF_8)
    }

    private companion object {
        const val CUSTOM_UA = "MyCustom/1.0"
        const val V1_LINUX_CHROME_UA =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
        const val V1_LINUX_FIREFOX_UA =
            "Mozilla/5.0 (X11; Linux x86_64; rv:133.0) Gecko/20100101 Firefox/133.0"
        const val SAFARI_MACOS_UA =
            "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_7_1) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.1 Safari/605.1.15"
        const val V1_ANDROID_CHROME_UA =
            "Mozilla/5.0 (Linux; Android 15; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

        const val NEW_LINUX_CHROME_UA =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/{CHROME_MAJOR}.0.0.0 Safari/537.36"
        const val WINDOWS_CHROME_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/{CHROME_MAJOR}.0.0.0 Safari/537.36"
        const val WINDOWS_EDGE_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/{CHROME_MAJOR}.0.0.0 Safari/537.36 Edg/{CHROME_MAJOR}.0.0.0"
        const val NEW_LINUX_FIREFOX_UA =
            "Mozilla/5.0 (X11; Linux x86_64; rv:136.0) Gecko/20100101 Firefox/136.0"
        const val NEW_ANDROID_CHROME_UA =
            "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/{CHROME_MAJOR}.0.0.0 Mobile Safari/537.36"
        const val ANDROID_FIREFOX_UA =
            "Mozilla/5.0 (Android 14; Mobile; rv:136.0) Gecko/136.0 Firefox/136.0"
        const val IOS_SAFARI_UA =
            "Mozilla/5.0 (iPhone; CPU iPhone OS 18_1 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/18.1 Mobile/15E148 Safari/604.1"
    }
}
