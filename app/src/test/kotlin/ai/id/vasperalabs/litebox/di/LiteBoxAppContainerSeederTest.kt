package ai.id.vasperalabs.litebox.di

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import ai.id.vasperalabs.litebox.core.database.BlockListRepository
import ai.id.vasperalabs.litebox.core.database.UserAgentPresetRepository
import ai.id.vasperalabs.litebox.core.model.BlockListSource
import ai.id.vasperalabs.litebox.core.model.UserAgentSource
import ai.id.vasperalabs.litebox.openInMemoryBlockerDb
import ai.id.vasperalabs.litebox.openInMemoryLiteBoxDb
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File

class LiteBoxAppContainerSeederTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var liteBoxDriver: JdbcSqliteDriver
    private lateinit var blockerDriver: JdbcSqliteDriver
    private lateinit var userAgentPresetRepository: UserAgentPresetRepository
    private lateinit var blockListRepository: BlockListRepository

    @Before
    fun setUp() {
        val liteBox = openInMemoryLiteBoxDb()
        liteBoxDriver = liteBox.driver
        userAgentPresetRepository = UserAgentPresetRepository(liteBox.db, testDispatcher)

        val blocker = openInMemoryBlockerDb()
        blockerDriver = blocker.driver
        blockListRepository = BlockListRepository(blocker.db, testDispatcher)
    }

    @After
    fun tearDown() {
        liteBoxDriver.close()
        blockerDriver.close()
    }

    @Test
    fun seedBundledUserAgentsIfEmpty_checksBundledCountNotTotal_andSanitizesCrlf() = runTest(testDispatcher) {
        userAgentPresetRepository.addUserPreset(
            title = "My Custom UA",
            userAgent = "CustomAgent/1.0",
        )
        assertEquals(0, userAgentPresetRepository.getBundledPresetCount())

        var readInvocations = 0
        val rawJsonWithCrlf = """
            {
              "user_agents": [
                {"title": "Injected\r\nDesktop", "user_agent": "Mozilla/5.0\r\nX-Injected: 1\nTest"},
                {"title": "Blank UA", "user_agent": "   \r\n  "},
                {"title": "Clean Mobile", "user_agent": "  MobileBrowser/2.0  "}
              ]
            }
        """.trimIndent()

        LiteBoxAppContainer.seedBundledUserAgentsIfEmpty(
            presetRepository = userAgentPresetRepository,
            rawJsonProvider = {
                readInvocations++
                rawJsonWithCrlf
            },
            ioDispatcher = testDispatcher,
        )

        assertEquals(1, readInvocations)
        assertEquals(2, userAgentPresetRepository.getBundledPresetCount())
        val allAfterSeed = userAgentPresetRepository.getAllPresets()
        assertEquals(3, allAfterSeed.size)

        val userRow = allAfterSeed.first { it.source == UserAgentSource.USER }
        assertEquals("My Custom UA", userRow.title)
        assertEquals("CustomAgent/1.0", userRow.userAgent)

        val bundledRows = allAfterSeed.filter { it.source == UserAgentSource.BUNDLED }
        assertEquals(2, bundledRows.size)
        assertTrue(bundledRows.none { it.title.contains('\r') || it.title.contains('\n') })
        assertTrue(bundledRows.none { it.userAgent.contains('\r') || it.userAgent.contains('\n') })
        assertTrue(bundledRows.any { it.title == "Injected Desktop" && it.userAgent == "Mozilla/5.0 X-Injected: 1 Test" })
        assertTrue(bundledRows.any { it.title == "Clean Mobile" && it.userAgent == "MobileBrowser/2.0" })

        // Re-running when bundled count > 0 must no-op without re-reading JSON.
        LiteBoxAppContainer.seedBundledUserAgentsIfEmpty(
            presetRepository = userAgentPresetRepository,
            rawJsonProvider = {
                readInvocations++
                rawJsonWithCrlf
            },
            ioDispatcher = testDispatcher,
        )
        assertEquals(1, readInvocations)
        assertEquals(3, userAgentPresetRepository.getAllPresets().size)
    }

    @Test
    fun seedBundledBlockListsIfEmpty_populatesBundledCatalogOfflineWithoutOverwritingExisting() = runTest(testDispatcher) {
        val assetsDir = File(requireNotNull(System.getProperty("litebox.assetsDir")))
        val bundledJson = File(assetsDir, "content-blockers.json").readText(Charsets.UTF_8)

        var readInvocations = 0
        LiteBoxAppContainer.seedBundledBlockListsIfEmpty(
            blockListRepository = blockListRepository,
            rawJsonProvider = {
                readInvocations++
                bundledJson
            },
            ioDispatcher = testDispatcher,
        )

        assertEquals(1, readInvocations)
        val seededLists = blockListRepository.getAllBlockLists()
        assertEquals(2, seededLists.size)
        assertTrue(seededLists.all { it.source == BlockListSource.BUNDLED })
        assertTrue(seededLists.all { it.enabled })

        // Mutating an existing row or adding a USER list must not be overwritten on subsequent calls.
        val firstId = seededLists.first().id
        blockListRepository.setEnabled(firstId, enabled = false)
        blockListRepository.addUserBlockList(
            name = "Custom User List",
            sourceUrl = "https://example.org/custom-hosts.txt",
        )

        LiteBoxAppContainer.seedBundledBlockListsIfEmpty(
            blockListRepository = blockListRepository,
            rawJsonProvider = {
                readInvocations++
                bundledJson
            },
            ioDispatcher = testDispatcher,
        )

        assertEquals(1, readInvocations)
        val afterSecondRun = blockListRepository.getAllBlockLists()
        assertEquals(3, afterSecondRun.size)
        assertFalse(afterSecondRun.first { it.id == firstId }.enabled)
        assertTrue(afterSecondRun.any { it.source == BlockListSource.USER && it.name == "Custom User List" })
    }
}
