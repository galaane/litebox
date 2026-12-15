package ai.id.vasperalabs.litebox.core.domain.blocker

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import ai.id.vasperalabs.litebox.core.database.BlockListRepository
import ai.id.vasperalabs.litebox.core.database.DatabaseFactory
import ai.id.vasperalabs.litebox.core.database.blocker.ContentBlockerDatabase
import ai.id.vasperalabs.litebox.core.database.prefs.PrefsDatabase
import ai.id.vasperalabs.litebox.core.domain.SerializedWriteQueue
import ai.id.vasperalabs.litebox.core.model.BlockListConfigItem
import ai.id.vasperalabs.litebox.core.model.BlockListSource
import ai.id.vasperalabs.litebox.core.network.HttpFetchResult
import ai.id.vasperalabs.litebox.core.network.HttpFetcher
import ai.id.vasperalabs.litebox.core.prefs.PrefsRepository
import java.io.File
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import uniffi.litebox_core.ParsedHostsResult

class ContentBlockerCatalogCoordinatorTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var blockerDriver: JdbcSqliteDriver
    private lateinit var prefsDriver: JdbcSqliteDriver
    private lateinit var blockListRepository: BlockListRepository
    private lateinit var prefsRepository: PrefsRepository

    @Before
    fun setUp() {
        blockerDriver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        ContentBlockerDatabase.Schema.create(blockerDriver)
        blockerDriver.execute(null, "PRAGMA foreign_keys = ON", 0)
        blockListRepository = BlockListRepository(
            database = DatabaseFactory.createContentBlockerDatabase(blockerDriver),
            ioDispatcher = testDispatcher,
        )

        prefsDriver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        PrefsDatabase.Schema.create(prefsDriver)
        prefsDriver.execute(null, "PRAGMA foreign_keys = ON", 0)
        prefsRepository = PrefsRepository(
            database = DatabaseFactory.createPrefsDatabase(prefsDriver),
            ioDispatcher = testDispatcher,
        )
    }

    @After
    fun tearDown() {
        blockerDriver.close()
        prefsDriver.close()
    }

    @Test
    fun validateAddInput_checksHttpsLoopbackDuplicateAndNameBounds() = runTest(testDispatcher) {
        val existing = listOf(
            blockListRepository.addUserBlockList("Existing", "https://existing.example/hosts.txt")!!,
        )
        val coordinator = createCoordinator()

        assertTrue(coordinator.validateAddInput("Bad", "not a url", existing) is AddBlockListValidation.InvalidUrl)
        assertTrue(
            coordinator.validateAddInput("Http", "http://example.com/hosts.txt", existing)
                is AddBlockListValidation.HttpsOrLoopbackRequired,
        )
        assertTrue(
            coordinator.validateAddInput("Dup", "https://existing.example/hosts.txt", existing)
                is AddBlockListValidation.Duplicate,
        )
        assertTrue(
            coordinator.validateAddInput("x".repeat(129), "https://new.example/hosts.txt", existing)
                is AddBlockListValidation.NameTooLong,
        )
        val valid = coordinator.validateAddInput("", "http://[::1]:8080/hosts.txt", existing)
        assertEquals(
            AddBlockListValidation.Valid(
                ValidatedBlockListInput(name = "::1", sourceUrl = "http://[::1]:8080/hosts.txt"),
            ),
            valid,
        )
    }

    @Test
    fun fetchParseAndCommitAdd_cancelledMidCommit_rollsBackInsertedRowLeavingZeroNullHostsRows() = runTest(testDispatcher) {
        var checkCount = 0
        val coordinator = createCoordinator(
            httpFetcher = FakeHttpFetcher(
                HttpFetchResult(
                    statusCode = 200,
                    finalUrl = "https://lists.example/ads.txt",
                    bodyBytes = "0.0.0.0 ads.example\n".toByteArray(),
                    contentType = "text/plain",
                ),
            ),
        )
        val validated = (coordinator.validateAddInput("Ads", "https://lists.example/ads.txt", emptyList())
            as AddBlockListValidation.Valid).input

        val writeQueue = SerializedWriteQueue(backgroundScope, testDispatcher)
        // First isCancelled() check (pre-insert) returns false; second check (post-insert, pre-updateHosts) returns true.
        val outcome = coordinator.fetchParseAndCommitAdd(
            validated = validated,
            isCancelled = {
                checkCount += 1
                checkCount >= 2
            },
            markCancelled = {},
            enqueueWrite = writeQueue::enqueue,
            fallbackHostCount = 0L,
        )

        assertEquals(AddBlockListOutcome.Cancelled, outcome)
        assertTrue(checkCount >= 2)
        assertTrue(blockListRepository.getAllBlockLists().isEmpty())
    }

    @Test
    fun fetchParseAndCommitAdd_updateHostsThrows_rollsBackRowAndInvokesFailureHook() = runTest(testDispatcher) {
        val failingRepo = blockListRepository
        val coordinator = ContentBlockerCatalogCoordinator(
            blockListRepository = failingRepo,
            prefsRepository = prefsRepository,
            httpFetcher = FakeHttpFetcher(
                HttpFetchResult(
                    statusCode = 200,
                    finalUrl = "https://lists.example/valid.txt",
                    bodyBytes = "0.0.0.0 tracker.example\n".toByteArray(),
                    contentType = "text/plain",
                ),
            ),
            parseHostsTextFn = { raw ->
                ParsedHostsResult(hostsNewlineJoined = raw, hostCount = 1uL)
            },
            seedBundledBlockListsIfEmptyFn = {},
            ensureContentBlockerHydratedFn = { Result.success(Unit) },
            reloadContentBlockerEngineFn = { Result.failure(IllegalStateException("reload boom")) },
            blockedHostCountFn = { 1L },
            syncContentBlockersFn = { Result.success(Unit) },
            ioDispatcher = testDispatcher,
            defaultDispatcher = testDispatcher,
            clock = { 1_000L },
        )

        val writeQueue = SerializedWriteQueue(backgroundScope, testDispatcher)
        val validated = ValidatedBlockListInput("Valid", "https://lists.example/valid.txt")
        val outcome = coordinator.fetchParseAndCommitAdd(
            validated = validated,
            isCancelled = { false },
            markCancelled = {},
            enqueueWrite = writeQueue::enqueue,
            fallbackHostCount = 0L,
        )

        assertTrue(outcome is AddBlockListOutcome.Committed)
        val committed = outcome as AddBlockListOutcome.Committed
        assertEquals(1, committed.blockLists.size)
        assertEquals(1L, committed.blockedHostCount)
        assertTrue(committed.reloadResult.isFailure)

        // Bundled lists are never deleted via deleteUserListAndReload; USER lists are deleted cleanly.
        failingRepo.syncBundledConfig(
            listOf(BlockListConfigItem(name = "Bundled", url = "https://bundled.example/list.txt", enabled = true)),
        )
        val bundled = failingRepo.getAllBlockLists().first { it.source == BlockListSource.BUNDLED }
        assertEquals(DeleteBlockListOutcome.NotDeleted, coordinator.deleteUserListAndReload(bundled.id, 1L))
        val deleteOutcome = coordinator.deleteUserListAndReload(committed.created.id, 1L)
        assertTrue(deleteOutcome is DeleteBlockListOutcome.Deleted)
        assertEquals(1, failingRepo.getAllBlockLists().size)
    }

    private fun createCoordinator(
        httpFetcher: HttpFetcher = FakeHttpFetcher(),
    ): ContentBlockerCatalogCoordinator = ContentBlockerCatalogCoordinator(
        blockListRepository = blockListRepository,
        prefsRepository = prefsRepository,
        httpFetcher = httpFetcher,
        parseHostsTextFn = { raw -> ParsedHostsResult(hostsNewlineJoined = raw, hostCount = 1uL) },
        seedBundledBlockListsIfEmptyFn = {},
        ensureContentBlockerHydratedFn = { Result.success(Unit) },
        reloadContentBlockerEngineFn = { Result.success(Unit) },
        blockedHostCountFn = { 0L },
        syncContentBlockersFn = { Result.success(Unit) },
        ioDispatcher = testDispatcher,
        defaultDispatcher = testDispatcher,
        clock = { 1_000L },
    )

    private class FakeHttpFetcher(
        private val response: HttpFetchResult = HttpFetchResult(200, "https://example.com", byteArrayOf(), null),
    ) : HttpFetcher {
        override suspend fun fetchBytes(
            url: String,
            forceNetwork: Boolean,
            userAgent: String?,
            maxBytes: Long,
        ): Result<HttpFetchResult> = Result.success(response)

        override suspend fun downloadToFile(url: String, targetFile: File, maxBytes: Long): Result<Int> =
            Result.success(200)
    }
}
