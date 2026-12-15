package ai.id.vasperalabs.litebox.core.prefs

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import ai.id.vasperalabs.litebox.core.database.DatabaseFactory
import ai.id.vasperalabs.litebox.core.database.DomainUserAgentRuleRepository
import ai.id.vasperalabs.litebox.core.database.SandboxActivityRepository
import ai.id.vasperalabs.litebox.core.database.SslOverrideRepositoryStore
import ai.id.vasperalabs.litebox.core.database.litebox.LiteBoxDatabase
import ai.id.vasperalabs.litebox.core.database.prefs.PrefsDatabase
import ai.id.vasperalabs.litebox.core.model.DomainUserAgentRule
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class StorageV2MigratorTest {
    private lateinit var prefsDriver: JdbcSqliteDriver
    private lateinit var liteBoxDriver: JdbcSqliteDriver
    private lateinit var prefsDatabase: PrefsDatabase
    private lateinit var liteBoxDatabase: LiteBoxDatabase
    private var nowMs: Long = 1_700_000_000_000L

    @Before
    fun setUp() {
        prefsDriver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        PrefsDatabase.Schema.create(prefsDriver)
        prefsDriver.execute(null, "PRAGMA foreign_keys = ON", 0)
        prefsDatabase = DatabaseFactory.createPrefsDatabase(prefsDriver)

        liteBoxDriver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        LiteBoxDatabase.Schema.create(liteBoxDriver)
        liteBoxDriver.execute(null, "PRAGMA foreign_keys = ON", 0)
        liteBoxDatabase = DatabaseFactory.createLiteBoxDatabase(liteBoxDriver)
    }

    @After
    fun tearDown() {
        prefsDriver.close()
        liteBoxDriver.close()
    }

    @Test
    fun migrateIfNeeded_movesLegacyPrefsBlobsToV2AndClearsKeysAfterCommit() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val uaRepo = DomainUserAgentRuleRepository(liteBoxDatabase, dispatcher)
        val sslStore = SslOverrideRepositoryStore(liteBoxDatabase, dispatcher)
        val activityRepo = SandboxActivityRepository(liteBoxDatabase, dispatcher)
        val migrator = StorageV2Migrator(
            prefsDatabase = prefsDatabase,
            liteBoxDatabase = liteBoxDatabase,
            domainUserAgentRuleRepository = uaRepo,
            sslOverrideRepositoryStore = sslStore,
            sandboxActivityRepository = activityRepo,
            ioDispatcher = dispatcher,
            clockMs = { nowMs },
        )

        val validSpki = "a".repeat(64)
        val futureMs = nowMs + 600_000L
        val pastMs = nowMs - 1_000L

        prefsDatabase.prefQueries.upsert(
            PrefsKeys.DOMAIN_UA_RULES_V1,
            """[{"host_pattern":"*.Example.COM.","user_agent":"CustomUA/1.0","enabled":true},{"host_pattern":"invalid","user_agent":"UA"}]""",
        )
        prefsDatabase.prefQueries.upsert(
            PrefsKeys.SSL_OVERRIDES_V1,
            """[
                {"host":"legacy.example","spki_sha256":"$validSpki","expires_at_ms":$futureMs},
                {"host":"red.example","spki_sha256":"$validSpki","expires_at_ms":$futureMs,"sandbox":"sandbox.red"},
                {"host":"expired.example","spki_sha256":"$validSpki","expires_at_ms":$pastMs,"sandbox":"sandbox.red"},
                {"host":"incog.example","spki_sha256":"$validSpki","expires_at_ms":$futureMs,"sandbox":"incognito"}
            ]""".trimIndent(),
        )
        prefsDatabase.prefQueries.upsert(
            PrefsKeys.SANDBOX_LAST_ACTIVE_MS_V1,
            """{"sandbox.red":1234,"sandbox.blue":5678,"incognito":9999,"":8888,"sandbox.unknown":42}""",
        )

        assertTrue(migrator.migrateIfNeeded())

        // Legacy keys cleared and flag set in prefs.db.
        assertNull(prefsDatabase.prefQueries.getByKey(PrefsKeys.DOMAIN_UA_RULES_V1).executeAsOneOrNull())
        assertNull(prefsDatabase.prefQueries.getByKey(PrefsKeys.SSL_OVERRIDES_V1).executeAsOneOrNull())
        assertNull(prefsDatabase.prefQueries.getByKey(PrefsKeys.SANDBOX_LAST_ACTIVE_MS_V1).executeAsOneOrNull())
        assertEquals(
            "1",
            prefsDatabase.prefQueries.getByKey(PrefsKeys.STORAGE_V2_MIGRATION_DONE).executeAsOneOrNull()?.value_,
        )

        // v2 tables contain normalized entries.
        assertEquals(listOf(DomainUserAgentRule("*.example.com", "CustomUA/1.0", enabled = true)), uaRepo.getAllRules())
        assertTrue(sslStore.isAllowed("legacy.example", validSpki, nowMs + 1L, Sandbox.DEFAULT))
        assertTrue(sslStore.isAllowed("red.example", validSpki, nowMs + 1L, Sandbox.RED))
        assertFalse(sslStore.isAllowed("expired.example", validSpki, nowMs + 1L, Sandbox.RED))
        assertFalse(sslStore.isAllowed("incog.example", validSpki, nowMs + 1L, Sandbox.INCOGNITO))
        assertEquals(mapOf(Sandbox.RED to 1234L, Sandbox.BLUE to 5678L), activityRepo.getAllLastActiveMs())

        // Second run is a no-op returning false.
        assertFalse(migrator.migrateIfNeeded())
    }

    @Test
    fun retryAfterPartialCrashBeforeMarkingDone_preservesNewerV2Edits() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val uaRepo = DomainUserAgentRuleRepository(liteBoxDatabase, dispatcher)
        val sslStore = SslOverrideRepositoryStore(liteBoxDatabase, dispatcher)
        val activityRepo = SandboxActivityRepository(liteBoxDatabase, dispatcher)
        val migrator = StorageV2Migrator(
            prefsDatabase = prefsDatabase,
            liteBoxDatabase = liteBoxDatabase,
            domainUserAgentRuleRepository = uaRepo,
            sslOverrideRepositoryStore = sslStore,
            sandboxActivityRepository = activityRepo,
            ioDispatcher = dispatcher,
            clockMs = { nowMs },
        )

        val spki = "b".repeat(64)
        val legacyFutureMs = nowMs + 60_000L
        val newerV2FutureMs = nowMs + 900_000L

        // Legacy blobs still present (simulating crash after litebox.db commit before prefs.db done flag).
        prefsDatabase.prefQueries.upsert(
            PrefsKeys.DOMAIN_UA_RULES_V1,
            """[{"host_pattern":"example.com","user_agent":"OldLegacyUA/1.0","enabled":false},{"host_pattern":"legacy-only.com","user_agent":"LegacyOnly/1.0","enabled":true}]""",
        )
        prefsDatabase.prefQueries.upsert(
            PrefsKeys.SSL_OVERRIDES_V1,
            """[{"host":"example.com","spki_sha256":"$spki","expires_at_ms":$legacyFutureMs,"sandbox":"sandbox.red"}]""",
        )
        prefsDatabase.prefQueries.upsert(
            PrefsKeys.SANDBOX_LAST_ACTIVE_MS_V1,
            """{"sandbox.red":1000,"sandbox.green":2000}""",
        )

        // Newer v2 edits already committed in litebox.db.
        uaRepo.upsertRule(DomainUserAgentRule("example.com", "NewerV2UA/2.0", enabled = true))
        sslStore.grantOverride("example.com", spki, 900L, nowMs, Sandbox.RED)
        activityRepo.recordActive(Sandbox.RED, 5_000L)

        // Blocking entrypoint runs migration cleanly without overwriting newer v2 state.
        migrator.ensureMigratedBlocking()

        val rulesByHost = uaRepo.getAllRules().associateBy { it.hostPattern }
        assertEquals(DomainUserAgentRule("example.com", "NewerV2UA/2.0", enabled = true), rulesByHost["example.com"])
        assertEquals(DomainUserAgentRule("legacy-only.com", "LegacyOnly/1.0", enabled = true), rulesByHost["legacy-only.com"])

        // Newer SSL override expiry (nowMs + 900_000L) is still valid after legacyFutureMs has passed.
        assertTrue(sslStore.isAllowed("example.com", spki, legacyFutureMs + 1_000L, Sandbox.RED))
        assertTrue(newerV2FutureMs > legacyFutureMs)

        // Monotonic activity preserves 5_000L on RED while importing 2_000L on GREEN.
        assertEquals(
            mapOf(
                SandboxId.BuiltIn(Sandbox.RED) to 5_000L,
                SandboxId.BuiltIn(Sandbox.GREEN) to 2_000L,
            ),
            activityRepo.getAllLastActiveMsBySandboxId(),
        )
        assertEquals(
            "1",
            prefsDatabase.prefQueries.getByKey(PrefsKeys.STORAGE_V2_MIGRATION_DONE).executeAsOneOrNull()?.value_,
        )
    }

    @Test
    fun malformedLegacyJson_degradesSafelyAndMarksDone() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val migrator = StorageV2Migrator(
            prefsDatabase = prefsDatabase,
            liteBoxDatabase = liteBoxDatabase,
            domainUserAgentRuleRepository = DomainUserAgentRuleRepository(liteBoxDatabase, dispatcher),
            sslOverrideRepositoryStore = SslOverrideRepositoryStore(liteBoxDatabase, dispatcher),
            sandboxActivityRepository = SandboxActivityRepository(liteBoxDatabase, dispatcher),
            ioDispatcher = dispatcher,
            clockMs = { nowMs },
        )

        prefsDatabase.prefQueries.upsert(PrefsKeys.DOMAIN_UA_RULES_V1, "{broken")
        prefsDatabase.prefQueries.upsert(PrefsKeys.SSL_OVERRIDES_V1, "not-json")
        prefsDatabase.prefQueries.upsert(PrefsKeys.SANDBOX_LAST_ACTIVE_MS_V1, "[1,2,3]")

        assertTrue(migrator.migrateIfNeeded())
        assertNull(prefsDatabase.prefQueries.getByKey(PrefsKeys.DOMAIN_UA_RULES_V1).executeAsOneOrNull())
        assertNull(prefsDatabase.prefQueries.getByKey(PrefsKeys.SSL_OVERRIDES_V1).executeAsOneOrNull())
        assertNull(prefsDatabase.prefQueries.getByKey(PrefsKeys.SANDBOX_LAST_ACTIVE_MS_V1).executeAsOneOrNull())
        assertEquals(
            "1",
            prefsDatabase.prefQueries.getByKey(PrefsKeys.STORAGE_V2_MIGRATION_DONE).executeAsOneOrNull()?.value_,
        )
        assertFalse(migrator.migrateIfNeeded())
    }

    @Test
    fun concurrentSecondProcessMigrationDoesNotResurrectRevokedSslOverride() = runBlocking {
        val lockDir = Files.createTempDirectory("storage-v2-migrator-lock-test").toFile()
        val lockFile = File(lockDir, "nested/dir/.storage_v2_migration.lock")
        try {
            val uaRepo = DomainUserAgentRuleRepository(liteBoxDatabase, Dispatchers.IO)
            val sslStore = SslOverrideRepositoryStore(liteBoxDatabase, Dispatchers.IO)
            val activityRepo = SandboxActivityRepository(liteBoxDatabase, Dispatchers.IO)

            val spki = "c".repeat(64)
            val futureMs = nowMs + 600_000L
            prefsDatabase.prefQueries.upsert(
                PrefsKeys.SSL_OVERRIDES_V1,
                """[{"host":"red.example","spki_sha256":"$spki","expires_at_ms":$futureMs,"sandbox":"sandbox.red"}]""",
            )

            val processAStarted = CountDownLatch(1)
            val allowProcessAFinish = CountDownLatch(1)
            val processBEnteredClock = CountDownLatch(1)
            val revokedLatch = CountDownLatch(1)

            val migratorA = StorageV2Migrator(
                prefsDatabase = prefsDatabase,
                liteBoxDatabase = liteBoxDatabase,
                domainUserAgentRuleRepository = uaRepo,
                sslOverrideRepositoryStore = sslStore,
                sandboxActivityRepository = activityRepo,
                ioDispatcher = Dispatchers.IO,
                clockMs = {
                    processAStarted.countDown()
                    assertTrue(allowProcessAFinish.await(5, TimeUnit.SECONDS))
                    nowMs
                },
                lockFile = lockFile,
            )
            val migratorB = StorageV2Migrator(
                prefsDatabase = prefsDatabase,
                liteBoxDatabase = liteBoxDatabase,
                domainUserAgentRuleRepository = uaRepo,
                sslOverrideRepositoryStore = sslStore,
                sandboxActivityRepository = activityRepo,
                ioDispatcher = Dispatchers.IO,
                clockMs = {
                    processBEnteredClock.countDown()
                    assertTrue(revokedLatch.await(5, TimeUnit.SECONDS))
                    nowMs
                },
                lockFile = lockFile,
            )

            val jobA = async(Dispatchers.IO) { migratorA.migrateIfNeeded() }
            assertTrue(processAStarted.await(5, TimeUnit.SECONDS))

            val jobB = async(Dispatchers.IO) { migratorB.migrateIfNeeded() }
            processBEnteredClock.await(100, TimeUnit.MILLISECONDS)

            allowProcessAFinish.countDown()
            assertTrue(jobA.await())

            sslStore.clearForSandbox(Sandbox.RED)
            assertFalse(sslStore.isAllowed("red.example", spki, nowMs + 1L, Sandbox.RED))

            revokedLatch.countDown()
            val bMigrated = jobB.await()

            assertFalse(bMigrated)
            assertFalse(sslStore.isAllowed("red.example", spki, nowMs + 1L, Sandbox.RED))
            assertTrue(lockFile.exists())
        } finally {
            lockDir.deleteRecursively()
        }
    }
}
