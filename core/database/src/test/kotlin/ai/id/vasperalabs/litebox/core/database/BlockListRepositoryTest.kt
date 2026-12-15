package ai.id.vasperalabs.litebox.core.database

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import ai.id.vasperalabs.litebox.core.database.blocker.ContentBlockerDatabase
import ai.id.vasperalabs.litebox.core.model.BlockListConfigItem
import ai.id.vasperalabs.litebox.core.model.BlockListSource
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class BlockListRepositoryTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var driver: JdbcSqliteDriver
    private lateinit var database: ContentBlockerDatabase
    private lateinit var repository: BlockListRepository

    @Before
    fun setUp() {
        driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        ContentBlockerDatabase.Schema.create(driver)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        database = DatabaseFactory.createContentBlockerDatabase(driver)
        repository = BlockListRepository(database, testDispatcher)
    }

    @After
    fun tearDown() {
        driver.close()
    }

    @Test
    fun loadMergedEnabledHosts_blobOverTwoAndHalfMillionChars_reassemblesExactContent() = runTest(testDispatcher) {
        val largeBuilder = StringBuilder(2_600_000)
        var index = 0
        while (largeBuilder.length < 2_550_000) {
            if (largeBuilder.isNotEmpty()) largeBuilder.append('\n')
            largeBuilder.append("ad").append(index++).append(".tracker.example")
        }
        val expectedLargeBlob = largeBuilder.toString()
        assertTrue(expectedLargeBlob.length > 2_500_000)

        val largeList = repository.addUserBlockList("Large List", "https://example.com/large.txt")
        assertNotNull(largeList)
        repository.updateHosts(
            id = largeList!!.id,
            hostCount = index.toLong(),
            hostsNewlineJoined = expectedLargeBlob,
            updatedAtMs = 1_000L,
        )

        // Second enabled list has NULL hosts; third list is disabled with hosts.
        val nullHostsList = repository.addUserBlockList("Empty List", "https://example.com/null.txt")
        assertNotNull(nullHostsList)

        val disabledList = repository.addUserBlockList("Disabled List", "https://example.com/disabled.txt")
        assertNotNull(disabledList)
        repository.updateHosts(
            id = disabledList!!.id,
            hostCount = 1L,
            hostsNewlineJoined = "should.not.appear.example",
            updatedAtMs = 2_000L,
        )
        repository.setEnabled(disabledList.id, enabled = false)

        val merged = repository.loadMergedEnabledHosts()

        assertEquals(expectedLargeBlob.length, merged.length)
        assertEquals(expectedLargeBlob, merged)
    }

    @Test
    fun loadMergedEnabledHosts_multipleEnabledLists_joinsCleanlyAcrossBoundaries() = runTest(testDispatcher) {
        val listOne = repository.addUserBlockList("List 1", "https://example.com/1.txt")!!
        val listTwo = repository.addUserBlockList("List 2", "https://example.com/2.txt")!!
        val blankList = repository.addUserBlockList("Blank List", "https://example.com/blank.txt")!!

        repository.updateHosts(listOne.id, 1L, "ads.one.example", 100L)
        repository.updateHosts(blankList.id, 0L, "   \n  ", 100L)
        repository.updateHosts(listTwo.id, 1L, "ads.two.example", 100L)

        assertEquals("ads.one.example\nads.two.example", repository.loadMergedEnabledHosts())
    }

    @Test
    fun syncBundledConfig_updatesBundledAndRemovesStale_preservesUserLists() = runTest(testDispatcher) {
        repository.syncBundledConfig(
            listOf(
                BlockListConfigItem(name = "Bundled Keep", url = "https://bundled.example/keep.txt", enabled = true),
                BlockListConfigItem(name = "Bundled Stale", url = "https://bundled.example/stale.txt", enabled = true),
            )
        )
        val userList = repository.addUserBlockList("User Custom", "https://user.example/custom.txt")
        assertNotNull(userList)
        assertNull(repository.addUserBlockList("Duplicate User", "https://user.example/custom.txt"))

        val keepList = repository.getAllBlockLists().single { it.sourceUrl == "https://bundled.example/keep.txt" }
        repository.setEnabled(keepList.id, enabled = false)

        repository.syncBundledConfig(
            listOf(
                BlockListConfigItem(name = "Bundled Keep Renamed", url = "https://bundled.example/keep.txt", enabled = true),
                BlockListConfigItem(name = "Bundled Fresh", url = "https://bundled.example/fresh.txt", enabled = true),
            )
        )

        val all = repository.observeAllBlockLists().first()
        assertEquals(3, all.size)

        val kept = all.single { it.sourceUrl == "https://bundled.example/keep.txt" }
        assertEquals("Bundled Keep Renamed", kept.name)
        assertEquals(false, kept.enabled)
        assertEquals(BlockListSource.BUNDLED, kept.source)

        val fresh = all.single { it.sourceUrl == "https://bundled.example/fresh.txt" }
        assertEquals(BlockListSource.BUNDLED, fresh.source)
        assertEquals(true, fresh.enabled)

        val user = all.single { it.sourceUrl == "https://user.example/custom.txt" }
        assertEquals(BlockListSource.USER, user.source)

        // deleteBundledById must not delete a USER list.
        repository.deleteBundledById(user.id)
        assertTrue(repository.getAllBlockLists().any { it.id == user.id })
    }

    @Test
    fun updateUserRedirectUrl_uniqueAndConflictingUrls_updatesSafelyWithoutCrash() = runTest(testDispatcher) {
        repository.syncBundledConfig(
            listOf(BlockListConfigItem(name = "Bundled", url = "https://bundled.example/hosts.txt", enabled = true))
        )
        val bundled = repository.getAllBlockLists().single()
        val userA = repository.addUserBlockList("User A", "https://user.example/a.txt")!!
        val userB = repository.addUserBlockList("User B", "https://user.example/b.txt")!!

        // Redirecting USER list to a unique URL succeeds.
        repository.updateUserRedirectUrl(userA.id, "https://user.example/a-redirected.txt")
        assertEquals(
            "https://user.example/a-redirected.txt",
            repository.getAllBlockLists().single { it.id == userA.id }.sourceUrl,
        )

        // Redirecting USER list to an already-existing URL does not throw or overwrite.
        repository.updateUserRedirectUrl(userA.id, userB.sourceUrl)
        assertEquals(
            "https://user.example/a-redirected.txt",
            repository.getAllBlockLists().single { it.id == userA.id }.sourceUrl,
        )

        // Redirecting a BUNDLED row is ignored.
        repository.updateUserRedirectUrl(bundled.id, "https://bundled.example/other.txt")
        assertEquals(
            "https://bundled.example/hosts.txt",
            repository.getAllBlockLists().single { it.id == bundled.id }.sourceUrl,
        )
    }

    @Test
    fun syncBundledConfig_nullSourceBackfillAndDeleteById_updatesAndDeletesCleanly() = runTest(testDispatcher) {
        driver.execute(
            null,
            "INSERT INTO BlockList(name, sourceUrl, enabled, source) VALUES ('Legacy', 'https://legacy.example/hosts', 1, NULL)",
            0,
        )
        repository.syncBundledConfig(
            listOf(BlockListConfigItem(name = "Legacy Renamed", url = "https://legacy.example/hosts", enabled = true))
        )
        val backfilled = repository.getEnabledBlockLists().single()
        assertEquals("Legacy Renamed", backfilled.name)
        assertEquals(BlockListSource.BUNDLED, backfilled.source)

        val userList = repository.addUserBlockList("User", "https://user.example/list.txt")!!
        repository.deleteById(userList.id)
        assertEquals(listOf(backfilled.id), repository.getAllBlockLists().map { it.id })
    }

    @Test
    fun loadMergedEnabledHosts_secondListLeadingNewlineOverOneMillionChars_doesNotCorruptChunkBoundary() = runTest(testDispatcher) {
        val listOne = repository.addUserBlockList("One", "https://example.com/one.txt")!!
        val listTwo = repository.addUserBlockList("Two", "https://example.com/two.txt")!!
        repository.updateHosts(listOne.id, 1L, "first.example", 100L)

        val secondBody = "\n" + "a".repeat(1_200_000)
        repository.updateHosts(listTwo.id, 1L, secondBody, 100L)

        val merged = repository.loadMergedEnabledHosts()
        assertEquals("first.example" + secondBody, merged)
    }

    @Test
    fun loadMergedEnabledHosts_multiChunkRead_executesAllQueriesInsideSingleTransaction() = runTest(testDispatcher) {
        val recordingDriver = TransactionRecordingDriver(driver)
        val recordedRepo = BlockListRepository(
            database = DatabaseFactory.createContentBlockerDatabase(recordingDriver),
            ioDispatcher = testDispatcher,
        )
        val list = recordedRepo.addUserBlockList("Chunked", "https://example.com/chunked.txt")!!
        val payload = "a".repeat(1_200_000)
        recordedRepo.updateHosts(list.id, 1L, payload, 100L)

        recordingDriver.startRecording()
        val merged = recordedRepo.loadMergedEnabledHosts()
        recordingDriver.stopRecording()

        assertEquals(payload, merged)
        assertTrue(recordingDriver.transactionObservedPerQuery.size >= 4)
        assertTrue(
            "Expected all BlockList read queries to run inside one transaction",
            recordingDriver.transactionObservedPerQuery.all { it },
        )
        assertEquals(1, recordingDriver.transactionsStarted)
    }

    private class TransactionRecordingDriver(
        private val delegate: SqlDriver,
    ) : SqlDriver by delegate {
        private var recording = false
        var transactionsStarted = 0
            private set
        val transactionObservedPerQuery = mutableListOf<Boolean>()

        fun startRecording() {
            transactionsStarted = 0
            transactionObservedPerQuery.clear()
            recording = true
        }

        fun stopRecording() {
            recording = false
        }

        override fun newTransaction(): QueryResult<app.cash.sqldelight.Transacter.Transaction> {
            if (recording) transactionsStarted++
            return delegate.newTransaction()
        }

        override fun <R> executeQuery(
            identifier: Int?,
            sql: String,
            mapper: (SqlCursor) -> QueryResult<R>,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<R> {
            if (recording) {
                transactionObservedPerQuery.add(delegate.currentTransaction() != null)
            }
            return delegate.executeQuery(identifier, sql, mapper, parameters, binders)
        }
    }
}
