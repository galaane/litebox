package ai.id.vasperalabs.litebox.core.database

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import ai.id.vasperalabs.litebox.core.database.litebox.LiteBoxDatabase
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxId
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SandboxActivityRepositoryTest {
    private lateinit var driver: JdbcSqliteDriver
    private lateinit var database: LiteBoxDatabase

    @Before
    fun setUp() {
        driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        LiteBoxDatabase.Schema.create(driver)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        database = DatabaseFactory.createLiteBoxDatabase(driver)
    }

    @After
    fun tearDown() {
        driver.close()
    }

    @Test
    fun recordActive_excludesDefaultIncognitoAndNonPositive_andIsMonotonicForColoredAndCustom() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repo = SandboxActivityRepository(database = database, ioDispatcher = dispatcher)
        val workId = SandboxId.CustomProfile("profile.work")

        repo.recordActive(Sandbox.DEFAULT, 1_700_000_000_000L)
        repo.recordActive(Sandbox.INCOGNITO, 1_700_000_000_000L)
        repo.recordActive(SandboxId.BuiltIn(Sandbox.DEFAULT), 1_700_000_000_000L)
        repo.recordActive(SandboxId.BuiltIn(Sandbox.INCOGNITO), 1_700_000_000_000L)
        repo.recordActive(Sandbox.RED, 0L)
        repo.recordActive(workId, -100L)

        assertTrue(repo.getAllLastActiveMs().isEmpty())
        assertTrue(repo.getAllLastActiveMsBySandboxId().isEmpty())

        repo.recordActive(Sandbox.RED, 2_000L)
        repo.recordActive(Sandbox.RED, 1_500L)
        repo.recordActive(Sandbox.RED, 2_500L)
        repo.recordActive(workId, 3_000L)
        repo.recordActive(workId, 2_000L)

        assertEquals(mapOf(Sandbox.RED to 2_500L), repo.getAllLastActiveMs())
        assertEquals(
            mapOf(
                SandboxId.BuiltIn(Sandbox.RED) to 2_500L,
                workId to 3_000L,
            ),
            repo.getAllLastActiveMsBySandboxId(),
        )

        repo.clearSandbox(Sandbox.RED)
        repo.clearSandbox(Sandbox.DEFAULT)
        repo.clearSandbox(Sandbox.INCOGNITO)
        assertEquals(mapOf(workId to 3_000L), repo.getAllLastActiveMsBySandboxId())

        repo.clearSandbox(workId)
        assertTrue(repo.getAllLastActiveMsBySandboxId().isEmpty())
    }

    @Test
    fun recordActive_ignoresDefaultIncognitoAndNonPositive_leavingRawTableEmpty() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repo = SandboxActivityRepository(database = database, ioDispatcher = dispatcher)

        repo.recordActive(Sandbox.DEFAULT, 1_700_000_000_000L)
        repo.recordActive(Sandbox.INCOGNITO, 1_700_000_000_000L)
        repo.recordActive(Sandbox.RED, 0L)
        repo.recordActive(Sandbox.RED, -500L)

        assertTrue(database.sandboxPoliciesQueries.getAllSandboxActivities().executeAsList().isEmpty())
        assertTrue(repo.getAllLastActiveMs().isEmpty())
    }

    @Test
    fun recordActive_coloredSandboxesAndMonotonicLocked_storesTimestampsMonotonically() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repo = SandboxActivityRepository(database = database, ioDispatcher = dispatcher)

        repo.recordActive(Sandbox.RED, 2_000L)
        repo.recordActive(Sandbox.RED, 1_500L)
        repo.recordActive(Sandbox.BLUE, 3_000L)
        database.transaction {
            repo.recordActiveMonotonicLocked(SandboxId.BuiltIn(Sandbox.RED), 2_500L)
            repo.recordActiveMonotonicLocked(SandboxId.BuiltIn(Sandbox.RED), 1_000L)
        }

        assertEquals(
            mapOf(
                Sandbox.RED to 2_500L,
                Sandbox.BLUE to 3_000L,
            ),
            repo.getAllLastActiveMs(),
        )
    }

    @Test
    fun clearSandbox_andGetAllLastActiveMs_stripsCorruptedUnknownIncognitoAndNonPositiveRows() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repo = SandboxActivityRepository(database = database, ioDispatcher = dispatcher)
        val queries = database.sandboxPoliciesQueries

        queries.upsertSandboxActivityMonotonic(sandboxId = "sandbox.red", lastActiveMs = 1_234L)
        queries.upsertSandboxActivityMonotonic(sandboxId = "incognito", lastActiveMs = 5_678L)
        queries.upsertSandboxActivityMonotonic(sandboxId = "", lastActiveMs = 9_999L)
        queries.upsertSandboxActivityMonotonic(sandboxId = "sandbox.unknown", lastActiveMs = 42L)
        queries.upsertSandboxActivityMonotonic(sandboxId = "sandbox.blue", lastActiveMs = 0L)
        queries.upsertSandboxActivityMonotonic(sandboxId = "sandbox.green", lastActiveMs = -1L)

        assertEquals(mapOf(Sandbox.RED to 1_234L), repo.getAllLastActiveMs())
        assertEquals(mapOf(SandboxId.BuiltIn(Sandbox.RED) to 1_234L), repo.getAllLastActiveMsBySandboxId())

        repo.recordActive(Sandbox.BLUE, 2_000L)
        repo.clearSandbox(Sandbox.DEFAULT)
        repo.clearSandbox(Sandbox.INCOGNITO)
        repo.clearSandbox(Sandbox.RED)
        assertEquals(mapOf(Sandbox.BLUE to 2_000L), repo.getAllLastActiveMs())

        repo.clearSandbox(Sandbox.BLUE)
        assertTrue(repo.getAllLastActiveMs().isEmpty())
    }
}
