package ai.id.vasperalabs.litebox.core.database

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import ai.id.vasperalabs.litebox.core.database.litebox.LiteBoxDatabase
import ai.id.vasperalabs.litebox.core.model.DomainUserAgentRule
import ai.id.vasperalabs.litebox.core.model.DomainUserAgentRuleValidator
import ai.id.vasperalabs.litebox.core.model.MergeDomainRulesResult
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
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class DomainUserAgentRuleRepositoryTest {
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
    fun upsertEnableRenameAndDelete_normalizesPatternsAndUpdatesInPlace() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repo = DomainUserAgentRuleRepository(database = database, ioDispatcher = dispatcher)

        repo.upsertRule(
            DomainUserAgentRule(
                hostPattern = " *.Reddit.COM. ",
                userAgent = "  Custom\r\nReddit/1.0  ",
                enabled = true,
            ),
        )
        assertEquals(
            listOf(DomainUserAgentRule("*.reddit.com", "Custom Reddit/1.0", enabled = true)),
            repo.getAllRules(),
        )

        repo.upsertRule(
            DomainUserAgentRule("*.REDDIT.com", "CustomReddit/2.0", enabled = false),
        )
        assertEquals(
            listOf(DomainUserAgentRule("*.reddit.com", "CustomReddit/2.0", enabled = false)),
            repo.getAllRules(),
        )

        repo.upsertRule(
            rule = DomainUserAgentRule("old.reddit.com.", "OldReddit/3.0", enabled = true),
            editingHostPattern = " *.REDDIT.COM ",
        )
        assertEquals(
            listOf(DomainUserAgentRule("old.reddit.com", "OldReddit/3.0", enabled = true)),
            repo.getAllRules(),
        )

        assertTrue(repo.setRuleEnabled("OLD.REDDIT.COM.", false))
        assertFalse(repo.getAllRules().single().enabled)
        assertFalse(repo.setRuleEnabled("missing.example.com", true))
        assertFalse(repo.setRuleEnabled("*.com", true))

        assertFalse(repo.deleteRule("missing.example.com"))
        assertTrue(repo.deleteRule(" old.reddit.com. "))
        assertTrue(repo.getAllRules().isEmpty())
    }

    @Test
    fun upsertRule_enforcesMaxRulesCapAndAllowsUpdatesOrRenamesAtCap() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repo = DomainUserAgentRuleRepository(database = database, ioDispatcher = dispatcher)

        for (index in 0 until DomainUserAgentRuleValidator.MAX_RULES) {
            repo.upsertRule(DomainUserAgentRule("host-$index.example.com", "UA/$index"))
        }
        assertEquals(DomainUserAgentRuleValidator.MAX_RULES, repo.getAllRules().size)

        var threwLimitError = false
        try {
            repo.upsertRule(DomainUserAgentRule("overflow.example.com", "UA/Overflow"))
        } catch (_: IllegalStateException) {
            threwLimitError = true
        }
        assertTrue(threwLimitError)

        repo.upsertRule(DomainUserAgentRule("HOST-0.example.com", "UA/Updated0"))
        assertEquals("UA/Updated0", repo.getAllRules().first { it.hostPattern == "host-0.example.com" }.userAgent)

        repo.upsertRule(
            rule = DomainUserAgentRule("renamed-0.example.com", "UA/Renamed0"),
            editingHostPattern = "host-0.example.com",
        )
        val afterRename = repo.getAllRules()
        assertEquals(DomainUserAgentRuleValidator.MAX_RULES, afterRename.size)
        assertFalse(afterRename.any { it.hostPattern == "host-0.example.com" })
        assertTrue(afterRename.any { it.hostPattern == "renamed-0.example.com" && it.userAgent == "UA/Renamed0" })
    }

    @Test
    fun replaceAndMergeImportedRules_updatesMatchingAndReportsResult() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repo = DomainUserAgentRuleRepository(database = database, ioDispatcher = dispatcher)

        for (index in 0 until 198) {
            repo.upsertRule(DomainUserAgentRule("existing-$index.example.com", "OldUA/$index"))
        }

        assertEquals(1, repo.replaceUserAgentInRules("OldUA/0", "ReplacedUA/0"))
        assertEquals(0, repo.replaceUserAgentInRules("Missing/1.0", "ReplacedUA/0"))

        val result = repo.mergeImportedRules(
            listOf(
                DomainUserAgentRule(" EXISTING-0.example.com. ", "UpdatedUA/0", enabled = false),
                DomainUserAgentRule("new-1.example.com", "NewUA/1"),
                DomainUserAgentRule("new-2.example.com", "NewUA/2"),
                DomainUserAgentRule("dropped-3.example.com", "NewUA/3"),
                DomainUserAgentRule("existing-1.example.com", "UpdatedUA/1"),
            ),
        )
        assertEquals(
            MergeDomainRulesResult(addedCount = 2, updatedCount = 2, droppedDueToLimitCount = 1),
            result,
        )
        assertEquals(DomainUserAgentRuleValidator.MAX_RULES, repo.getAllRules().size)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun observeAllRules_emitsOnMutationsAndClearAll() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repo = DomainUserAgentRuleRepository(database = database, ioDispatcher = dispatcher)

        val emissions = mutableListOf<List<DomainUserAgentRule>>()
        val collectJob = launch(dispatcher) {
            repo.observeAllRules().take(4).toList(emissions)
        }
        advanceUntilIdle()

        val rule = DomainUserAgentRule("example.com", "Agent/1.0", enabled = true)
        repo.upsertRule(rule)
        advanceUntilIdle()
        repo.setRuleEnabled("example.com", false)
        advanceUntilIdle()
        repo.clearAll()
        advanceUntilIdle()
        collectJob.join()

        assertEquals(
            listOf(
                emptyList(),
                listOf(rule),
                listOf(rule.copy(enabled = false)),
                emptyList(),
            ),
            emissions,
        )
        assertTrue(repo.observeAllRules().first().isEmpty())
    }

    @Test
    fun initialState_isEmpty_andDeleteOrSetEnabledRejectsInvalidPatterns() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repo = DomainUserAgentRuleRepository(database = database, ioDispatcher = dispatcher)

        assertTrue(repo.getAllRules().isEmpty())
        assertTrue(repo.observeAllRules().first().isEmpty())
        assertFalse(repo.deleteRule("*.com"))
        assertFalse(repo.setRuleEnabled("*.com", true))
    }

    @Test
    fun upsertRule_invalidHostOrUserAgent_throwsIllegalArgument() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repo = DomainUserAgentRuleRepository(database = database, ioDispatcher = dispatcher)

        var threwInvalidHost = false
        try {
            repo.upsertRule(DomainUserAgentRule(hostPattern = "*.com", userAgent = "ValidUA/1.0"))
        } catch (_: IllegalArgumentException) {
            threwInvalidHost = true
        }
        assertTrue(threwInvalidHost)

        var threwBlankUa = false
        try {
            repo.upsertRule(DomainUserAgentRule(hostPattern = "valid.example.com", userAgent = "   "))
        } catch (_: IllegalArgumentException) {
            threwBlankUa = true
        }
        assertTrue(threwBlankUa)
    }

    @Test
    fun replaceUserAgentInRules_multiRowPreservesEnabledAndHandlesNoOpCases() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repo = DomainUserAgentRuleRepository(database = database, ioDispatcher = dispatcher)

        repo.upsertRule(DomainUserAgentRule("a.example.com", "CustomUA/1.0", enabled = true))
        repo.upsertRule(DomainUserAgentRule("*.b.example.com", "CustomUA/1.0", enabled = false))
        repo.upsertRule(DomainUserAgentRule("c.example.com", "OtherUA/2.0", enabled = true))

        assertEquals(2, repo.replaceUserAgentInRules("CustomUA/1.0", "EditedUA/3.0"))
        assertEquals(
            listOf(
                DomainUserAgentRule("a.example.com", "EditedUA/3.0", enabled = true),
                DomainUserAgentRule("*.b.example.com", "EditedUA/3.0", enabled = false),
                DomainUserAgentRule("c.example.com", "OtherUA/2.0", enabled = true),
            ),
            repo.getAllRules(),
        )
        assertEquals(0, repo.replaceUserAgentInRules("NonExistent/1.0", "EditedUA/4.0"))
        assertEquals(0, repo.replaceUserAgentInRules("EditedUA/3.0", "EditedUA/3.0"))
        assertEquals(0, repo.replaceUserAgentInRules("   ", "EditedUA/4.0"))
    }

    @Test
    fun mergeImportedRules_verifiesMergedFieldsSkipsInvalidAndDeduplicates() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repo = DomainUserAgentRuleRepository(database = database, ioDispatcher = dispatcher)

        for (index in 0 until 198) {
            repo.upsertRule(DomainUserAgentRule("existing-$index.example.com", "OldUA/$index", enabled = true))
        }

        val result = repo.mergeImportedRules(
            listOf(
                DomainUserAgentRule("*.com", "Ignored/1.0"),
                DomainUserAgentRule(" EXISTING-0.example.com. ", "UpdatedUA/0", enabled = false),
                DomainUserAgentRule("existing-0.example.com", "DuplicateIgnored/0", enabled = true),
                DomainUserAgentRule("new-1.example.com", "NewUA/1"),
                DomainUserAgentRule("new-2.example.com", "NewUA/2"),
                DomainUserAgentRule("dropped-3.example.com", "NewUA/3"),
                DomainUserAgentRule("existing-1.example.com", "UpdatedUA/1"),
            ),
        )
        assertEquals(MergeDomainRulesResult(addedCount = 2, updatedCount = 2, droppedDueToLimitCount = 1), result)

        val allRules = repo.getAllRules()
        assertEquals(DomainUserAgentRuleValidator.MAX_RULES, allRules.size)
        assertEquals(
            DomainUserAgentRule("existing-0.example.com", "UpdatedUA/0", enabled = false),
            allRules.first { it.hostPattern == "existing-0.example.com" },
        )
        assertEquals("UpdatedUA/1", allRules.first { it.hostPattern == "existing-1.example.com" }.userAgent)
        assertTrue(allRules.any { it.hostPattern == "new-1.example.com" })
        assertTrue(allRules.any { it.hostPattern == "new-2.example.com" })
        assertFalse(allRules.any { it.hostPattern == "dropped-3.example.com" })
    }

    @Test
    fun mergeLegacyRulesIfAbsentLocked_preservesV2AndRespectsMaxRulesCap() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val repo = DomainUserAgentRuleRepository(database = database, ioDispatcher = dispatcher)

        repo.upsertRule(DomainUserAgentRule("keep-v2.example.com", "V2Agent/1.0", enabled = true))
        database.transaction {
            repo.mergeLegacyRulesIfAbsentLocked(
                rules = listOf(
                    DomainUserAgentRule("keep-v2.example.com", "LegacyAgent/0.1", enabled = false),
                    DomainUserAgentRule(" *.Legacy.Example. ", "LegacyAgent/1.0", enabled = false),
                    DomainUserAgentRule("*.com", "InvalidHost/1.0"),
                ),
                nowMs = 1_700_000_000_000L,
            )
        }

        val allRules = repo.getAllRules()
        assertEquals(2, allRules.size)
        assertEquals("V2Agent/1.0", allRules.first { it.hostPattern == "keep-v2.example.com" }.userAgent)
        assertEquals(
            DomainUserAgentRule("*.legacy.example", "LegacyAgent/1.0", enabled = false),
            allRules.first { it.hostPattern == "*.legacy.example" },
        )
    }
}
