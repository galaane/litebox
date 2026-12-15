package ai.id.vasperalabs.litebox.workers

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import ai.id.vasperalabs.litebox.TestHttpFetcher
import ai.id.vasperalabs.litebox.core.database.BlockListRepository
import ai.id.vasperalabs.litebox.core.model.BlockListSource
import ai.id.vasperalabs.litebox.core.network.HttpFetchResult
import ai.id.vasperalabs.litebox.core.network.HttpFetcher
import ai.id.vasperalabs.litebox.core.prefs.PrefsRepository
import ai.id.vasperalabs.litebox.openInMemoryBlockerDb
import ai.id.vasperalabs.litebox.openInMemoryPrefsDb
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import uniffi.litebox_core.ContentBlockerEngine
import uniffi.litebox_core.ParsedHostsResult
import java.io.File
import java.io.IOException

class ContentBlockerSyncCoordinatorTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var blockerDriver: JdbcSqliteDriver
    private lateinit var prefsDriver: JdbcSqliteDriver
    private lateinit var blockListRepository: BlockListRepository
    private lateinit var prefsRepository: PrefsRepository
    private lateinit var engine: ContentBlockerEngine

    @Before
    fun setUp() {
        val blocker = openInMemoryBlockerDb()
        blockerDriver = blocker.driver
        blockListRepository = BlockListRepository(blocker.db, testDispatcher)

        val prefs = openInMemoryPrefsDb()
        prefsDriver = prefs.driver
        prefsRepository = PrefsRepository(prefs.db, ioDispatcher = testDispatcher)

        val pslBytes = File(requireNotNull(System.getProperty("litebox.pslAssetPath"))).readBytes()
        engine = ContentBlockerEngine(pslBytes)
    }

    @After
    fun tearDown() {
        engine.close()
        blockerDriver.close()
        prefsDriver.close()
    }

    @Test
    fun sync_withinSevenDaysAndNotForced_skipsFreshWithoutNetwork() = runTest(testDispatcher) {
        val lastFetchedMs = 1_700_000_000_000L
        var nowMs = lastFetchedMs + 6L * 24L * 60L * 60L * 1000L
        prefsRepository.setContentBlockerLastFetchedMs(lastFetchedMs)

        val fakeFetcher = TestHttpFetcher { url, _, _, _ ->
            Result.success(
                HttpFetchResult(
                    statusCode = 200,
                    finalUrl = url,
                    bodyBytes = "0.0.0.0 forced.tracker.example\n".toByteArray(Charsets.UTF_8),
                    contentType = "text/plain",
                ),
            )
        }
        val coordinator = createCoordinator(
            httpFetcher = fakeFetcher,
            bundledConfigProvider = {
                """{"lists":[{"name":"Test","url":"https://lists.example/hosts.txt","enabled":true}]}"""
            },
            clock = { nowMs },
        )

        val skipped = coordinator.sync(force = false)
        assertEquals(SyncOutcome.SkippedFresh, skipped)
        assertTrue(fakeFetcher.recordedCalls.isEmpty())

        val forced = coordinator.sync(force = true)
        assertEquals(SyncOutcome.Success, forced)
        assertEquals(1, fakeFetcher.recordedCalls.size)
        assertTrue(engine.isHostBlocked("forced.tracker.example", true))
        assertEquals(nowMs, prefsRepository.getContentBlockerLastFetchedMs())
    }

    @Test
    fun sync_bundledCatalogAndEnabledHosts_parsesInRustStoresInDbAndReloadsEngine() = runTest(testDispatcher) {
        val nowMs = 1_700_000_000_000L
        val fakeFetcher = TestHttpFetcher { url, _, _, _ ->
            val body = when (url) {
                "https://cdn.jsdelivr.net/gh/hagezi/dns-blocklists@latest/wildcard/pro-onlydomains.txt" ->
                    "# Title: HaGeZi's Multi PRO\n# Syntax: Domains (without subdomains)\ntelemetry.example.com\ntracker.org\nlocalhost\n"
                "https://cdn.jsdelivr.net/gh/hagezi/dns-blocklists@latest/wildcard/tif.mini-onlydomains.txt" ->
                    "# Title: HaGeZi's TIF Mini\nmalware.bad.example\n0.0.0.0\n"
                else -> return@TestHttpFetcher Result.failure(IOException("Unexpected URL: $url"))
            }
            Result.success(
                HttpFetchResult(
                    statusCode = 200,
                    finalUrl = url,
                    bodyBytes = body.toByteArray(Charsets.UTF_8),
                    contentType = "text/plain",
                ),
            )
        }
        val coordinator = createCoordinator(
            httpFetcher = fakeFetcher,
            bundledConfigProvider = ::readBundledContentBlockersJson,
            clock = { nowMs },
        )

        val outcome = coordinator.sync()

        assertEquals(SyncOutcome.Success, outcome)
        assertTrue(fakeFetcher.recordedCalls.all { it.forceNetwork })
        val allLists = blockListRepository.getAllBlockLists()
        assertEquals(2, allLists.size)
        assertTrue(allLists.all { it.source == BlockListSource.BUNDLED && it.enabled && (it.hostCount ?: 0L) > 0L })

        val merged = blockListRepository.loadMergedEnabledHosts()
        assertTrue(merged.contains("telemetry.example.com"))
        assertTrue(engine.isHostBlocked("telemetry.example.com", true))
        assertTrue(engine.isHostBlocked("pixel.telemetry.example.com", true))
        assertFalse(engine.isHostBlocked("pixel.telemetry.example.com", false))
        assertTrue(engine.isHostBlocked("sub.tracker.org", true))
        assertTrue(engine.isHostBlocked("sub.malware.bad.example", true))
        assertFalse(engine.isHostBlocked("localhost", false))
        assertEquals(nowMs, prefsRepository.getContentBlockerLastFetchedMs())
    }

    @Test
    fun sync_http404And410_deletesBundledListAndDisablesUserList() = runTest(testDispatcher) {
        val nowMs = 1_700_000_000_000L
        val bundledKeepUrl = "https://bundled.example/keep.txt"
        val bundledGoneUrl = "https://bundled.example/gone-404.txt"
        val userGoneUrl = "https://user.example/gone-410.txt"
        val userNotFoundUrl = "https://user.example/gone-404.txt"

        val userGone = blockListRepository.addUserBlockList("User 410", userGoneUrl)!!
        blockListRepository.updateHosts(userGone.id, 1L, "stale.user410.example", 1_699_000_000_000L)
        engine.replaceHosts(blockListRepository.loadMergedEnabledHosts())
        assertTrue(engine.isHostBlocked("stale.user410.example", true))
        val userNotFound = blockListRepository.addUserBlockList("User 404", userNotFoundUrl)!!

        val fakeFetcher = TestHttpFetcher { url, _, _, _ ->
            when (url) {
                bundledKeepUrl -> Result.success(
                    HttpFetchResult(200, url, "0.0.0.0 keep.blocked.example\n".toByteArray(), "text/plain"),
                )
                bundledGoneUrl -> Result.success(
                    HttpFetchResult(404, url, ByteArray(0), "text/plain"),
                )
                userGoneUrl -> Result.success(
                    HttpFetchResult(410, url, ByteArray(0), "text/plain"),
                )
                userNotFoundUrl -> Result.success(
                    HttpFetchResult(404, url, ByteArray(0), "text/plain"),
                )
                else -> Result.failure(IOException("Unexpected URL: $url"))
            }
        }
        val coordinator = createCoordinator(
            httpFetcher = fakeFetcher,
            bundledConfigProvider = {
                """
                {
                  "lists": [
                    {"name": "Keep", "url": "$bundledKeepUrl", "enabled": true},
                    {"name": "Gone", "url": "$bundledGoneUrl", "enabled": true}
                  ]
                }
                """.trimIndent()
            },
            clock = { nowMs },
        )

        val outcome = coordinator.sync()

        assertEquals(SyncOutcome.Success, outcome)
        val remaining = blockListRepository.getAllBlockLists()
        assertNull(remaining.firstOrNull { it.sourceUrl == bundledGoneUrl })
        assertTrue(remaining.any { it.sourceUrl == bundledKeepUrl && it.enabled })

        val updatedUserGone = remaining.single { it.id == userGone.id }
        assertEquals(BlockListSource.USER, updatedUserGone.source)
        assertFalse(updatedUserGone.enabled)

        val updatedUserNotFound = remaining.single { it.id == userNotFound.id }
        assertEquals(BlockListSource.USER, updatedUserNotFound.source)
        assertFalse(updatedUserNotFound.enabled)

        assertTrue(engine.isHostBlocked("keep.blocked.example", true))
        assertFalse(engine.isHostBlocked("stale.user410.example", true))
    }

    @Test
    fun sync_userListRedirect_updatesUserSourceUrlInDb() = runTest(testDispatcher) {
        val oldUserUrl = "https://user.example/old-hosts.txt"
        val newUserUrl = "https://user.example/new-hosts.txt"
        val userList = blockListRepository.addUserBlockList("User Redirected", oldUserUrl)!!

        val fakeFetcher = TestHttpFetcher { url, _, _, _ ->
            when (url) {
                oldUserUrl -> Result.success(
                    HttpFetchResult(
                        statusCode = 200,
                        finalUrl = newUserUrl,
                        bodyBytes = "0.0.0.0 redirected.ad.example\n".toByteArray(Charsets.UTF_8),
                        contentType = "text/plain",
                    ),
                )
                else -> Result.failure(IOException("Unexpected URL: $url"))
            }
        }
        val coordinator = createCoordinator(
            httpFetcher = fakeFetcher,
            bundledConfigProvider = { """{"lists":[]}""" },
            clock = { 1_700_000_000_000L },
        )

        val outcome = coordinator.sync()

        assertEquals(SyncOutcome.Success, outcome)
        val stored = blockListRepository.getAllBlockLists().single { it.id == userList.id }
        assertEquals(newUserUrl, stored.sourceUrl)
        assertTrue(engine.isHostBlocked("redirected.ad.example", true))
    }

    @Test
    fun sync_customCatalogOverrideAndFallback_preservesUserLists() = runTest(testDispatcher) {
        var nowMs = 1_700_000_000_000L
        val customCatalogUrl = "https://custom.example/blockers.json"
        val customListUrl = "https://custom.example/custom-bundled-hosts.txt"
        val bundledFallbackListUrl = "https://bundled.example/fallback-hosts.txt"
        val userListUrl = "https://user.example/personal-hosts.txt"

        val userList = blockListRepository.addUserBlockList("Personal User List", userListUrl)!!
        prefsRepository.setCustomContentBlockersUrl(customCatalogUrl)

        var catalogMode = CatalogMode.CUSTOM_SUCCESS
        var failHostFetches = false

        val fakeFetcher = TestHttpFetcher { url, _, _, _ ->
            when (url) {
                customCatalogUrl -> when (catalogMode) {
                    CatalogMode.CUSTOM_SUCCESS -> Result.success(
                        HttpFetchResult(
                            200,
                            url,
                            """{"lists":[{"name":"Custom Bundled","url":"$customListUrl","enabled":true}]}""".toByteArray(),
                            "application/json",
                        ),
                    )
                    CatalogMode.CUSTOM_FAIL -> Result.success(
                        HttpFetchResult(500, url, ByteArray(0), "text/plain"),
                    )
                }
                customListUrl -> if (failHostFetches) {
                    Result.failure(IOException("host fetch failed"))
                } else {
                    Result.success(HttpFetchResult(200, url, "0.0.0.0 custom.bundled.example\n".toByteArray(), "text/plain"))
                }
                bundledFallbackListUrl -> if (failHostFetches) {
                    Result.failure(IOException("host fetch failed"))
                } else {
                    Result.success(HttpFetchResult(200, url, "0.0.0.0 fallback.bundled.example\n".toByteArray(), "text/plain"))
                }
                userListUrl -> if (failHostFetches) {
                    Result.failure(IOException("host fetch failed"))
                } else {
                    Result.success(HttpFetchResult(200, url, "0.0.0.0 user.custom.example\n".toByteArray(), "text/plain"))
                }
                else -> Result.failure(IOException("Unexpected URL: $url"))
            }
        }
        val coordinator = createCoordinator(
            httpFetcher = fakeFetcher,
            bundledConfigProvider = {
                """{"lists":[{"name":"Bundled Fallback","url":"$bundledFallbackListUrl","enabled":true}]}"""
            },
            clock = { nowMs },
        )

        // 1. Custom catalog succeeds -> reconciles BUNDLED rows while preserving USER row.
        assertEquals(SyncOutcome.Success, coordinator.sync(force = true))
        val afterCustom = blockListRepository.getAllBlockLists()
        assertTrue(afterCustom.any { it.id == userList.id && it.source == BlockListSource.USER })
        assertTrue(afterCustom.any { it.sourceUrl == customListUrl && it.source == BlockListSource.BUNDLED })
        assertTrue(engine.isHostBlocked("custom.bundled.example", true))
        assertTrue(engine.isHostBlocked("user.custom.example", true))
        assertEquals(nowMs, prefsRepository.getContentBlockerLastFetchedMs())

        // 2. Custom catalog fails AND all host fetches fail -> returns Retry without advancing timestamp, preserves USER list.
        val previousTimestamp = nowMs
        nowMs += 1_000L
        catalogMode = CatalogMode.CUSTOM_FAIL
        failHostFetches = true
        val retryOutcome = coordinator.sync(force = true)
        assertTrue(retryOutcome is SyncOutcome.Retry)
        assertEquals(previousTimestamp, prefsRepository.getContentBlockerLastFetchedMs())
        val afterFail = blockListRepository.getAllBlockLists()
        assertTrue(afterFail.any { it.id == userList.id && it.source == BlockListSource.USER })
        assertTrue(afterFail.any { it.sourceUrl == bundledFallbackListUrl && it.source == BlockListSource.BUNDLED })

        // 3. Custom catalog fails while fallback bundled + user host lists succeed -> falls back cleanly, USER preserved.
        nowMs += 1_000L
        failHostFetches = false
        assertEquals(SyncOutcome.Success, coordinator.sync(force = true))
        assertTrue(engine.isHostBlocked("fallback.bundled.example", true))
        assertTrue(engine.isHostBlocked("user.custom.example", true))
        assertEquals(nowMs, prefsRepository.getContentBlockerLastFetchedMs())
    }

    @Test
    fun sync_parseHostsTextThrowsRuntimeException_returnsFailureWithoutAdvancingTimestamp() = runTest(testDispatcher) {
        val listUrl = "https://bundled.example/hosts.txt"
        val fakeFetcher = TestHttpFetcher { url, _, _, _ ->
            when (url) {
                listUrl -> Result.success(
                    HttpFetchResult(200, url, "0.0.0.0 bad.example\n".toByteArray(), "text/plain"),
                )
                else -> Result.failure(IOException("Unexpected URL: $url"))
            }
        }
        val failingBridge = object : BlockerEngineBridge {
            override suspend fun parseHostsText(rawHostsText: String): ParsedHostsResult =
                throw IllegalStateException("PSL engine unavailable")

            override suspend fun replaceBlockedHosts(mergedHostsNewlineSeparated: String) {
                engine.replaceHosts(mergedHostsNewlineSeparated)
            }
        }
        val coordinator = createCoordinator(
            httpFetcher = fakeFetcher,
            bundledConfigProvider = {
                """{"lists":[{"name":"Broken Parse","url":"$listUrl","enabled":true}]}"""
            },
            clock = { 1_700_000_000_000L },
            blockerBridge = failingBridge,
        )

        val outcome = coordinator.sync(force = true)

        assertTrue("Expected SyncOutcome.Failure, got $outcome", outcome is SyncOutcome.Failure)
        val failure = outcome as SyncOutcome.Failure
        assertTrue(failure.reason.contains("ContentBlockerEngine parseHostsText failed"))
        assertTrue(failure.reason.contains("PSL engine unavailable"))
        assertEquals(0L, prefsRepository.getContentBlockerLastFetchedMs())
    }

    @Test
    fun sync_parseHostsTextThrowsAfterEarlierListUpdate_reloadsEarlierHostsAndReturnsFailure() = runTest(testDispatcher) {
        val goodUrl = "https://bundled.example/good.txt"
        val failingUrl = "https://bundled.example/failing.txt"
        val fakeFetcher = TestHttpFetcher { url, _, _, _ ->
            when (url) {
                goodUrl -> Result.success(
                    HttpFetchResult(200, url, "0.0.0.0 good.blocked.example\n".toByteArray(), "text/plain"),
                )
                failingUrl -> Result.success(
                    HttpFetchResult(200, url, "0.0.0.0 fail.blocked.example\n".toByteArray(), "text/plain"),
                )
                else -> Result.failure(IOException("Unexpected URL: $url"))
            }
        }
        var replaceCalls = 0
        val partiallyFailingBridge = object : BlockerEngineBridge {
            override suspend fun parseHostsText(rawHostsText: String): ParsedHostsResult {
                if ("fail.blocked.example" in rawHostsText) {
                    throw IllegalStateException("Rust parse boom")
                }
                return engine.parseHostsText(rawHostsText)
            }

            override suspend fun replaceBlockedHosts(mergedHostsNewlineSeparated: String) {
                replaceCalls++
                engine.replaceHosts(mergedHostsNewlineSeparated)
            }
        }
        val coordinator = createCoordinator(
            httpFetcher = fakeFetcher,
            bundledConfigProvider = {
                """
                {
                  "lists": [
                    {"name": "Good", "url": "$goodUrl", "enabled": true},
                    {"name": "Failing", "url": "$failingUrl", "enabled": true}
                  ]
                }
                """.trimIndent()
            },
            clock = { 1_700_000_000_000L },
            blockerBridge = partiallyFailingBridge,
        )

        val outcome = coordinator.sync(force = true)

        assertTrue("Expected SyncOutcome.Failure, got $outcome", outcome is SyncOutcome.Failure)
        assertTrue((outcome as SyncOutcome.Failure).reason.contains("Rust parse boom"))
        assertEquals(1, replaceCalls)
        assertTrue(engine.isHostBlocked("good.blocked.example", true))
        assertEquals(0L, prefsRepository.getContentBlockerLastFetchedMs())
    }

    @Test
    fun sync_parseHostsTextThrowsCancellationException_rethrowsCancellation() = runTest(testDispatcher) {
        val listUrl = "https://bundled.example/cancel.txt"
        val fakeFetcher = TestHttpFetcher { url, _, _, _ ->
            Result.success(HttpFetchResult(200, url, "0.0.0.0 cancel.example\n".toByteArray(), "text/plain"))
        }
        val cancellingBridge = object : BlockerEngineBridge {
            override suspend fun parseHostsText(rawHostsText: String): ParsedHostsResult =
                throw CancellationException("cancelled during parse")

            override suspend fun replaceBlockedHosts(mergedHostsNewlineSeparated: String) {
                engine.replaceHosts(mergedHostsNewlineSeparated)
            }
        }
        val coordinator = createCoordinator(
            httpFetcher = fakeFetcher,
            bundledConfigProvider = {
                """{"lists":[{"name":"Cancel","url":"$listUrl","enabled":true}]}"""
            },
            clock = { 1_700_000_000_000L },
            blockerBridge = cancellingBridge,
        )

        var caughtCancellation = false
        try {
            coordinator.sync(force = true)
        } catch (_: CancellationException) {
            caughtCancellation = true
        }
        assertTrue("Expected CancellationException to propagate", caughtCancellation)
    }

    @Test
    fun sync_catalogRemovesEnabledBundledListWhileRemainingListFails_reloadsEngineAndReturnsRetry() = runTest(testDispatcher) {
        var nowMs = 1_700_000_000_000L
        val removedUrl = "https://bundled.example/removed.txt"
        val keptUrl = "https://bundled.example/kept.txt"
        var includeRemovedInCatalog = true
        var failKeptFetch = false
        var replaceCalls = 0

        val fakeFetcher = TestHttpFetcher { url, _, _, _ ->
            when (url) {
                removedUrl -> Result.success(
                    HttpFetchResult(200, url, "0.0.0.0 removed.tracker.example\n".toByteArray(), "text/plain"),
                )
                keptUrl -> if (failKeptFetch) {
                    Result.success(HttpFetchResult(503, url, ByteArray(0), "text/plain"))
                } else {
                    Result.success(HttpFetchResult(200, url, "0.0.0.0 kept.tracker.example\n".toByteArray(), "text/plain"))
                }
                else -> Result.failure(IOException("Unexpected URL: $url"))
            }
        }
        val recordingBridge = object : BlockerEngineBridge {
            override suspend fun parseHostsText(rawHostsText: String): ParsedHostsResult =
                engine.parseHostsText(rawHostsText)

            override suspend fun replaceBlockedHosts(mergedHostsNewlineSeparated: String) {
                replaceCalls++
                engine.replaceHosts(mergedHostsNewlineSeparated)
            }
        }
        val coordinator = createCoordinator(
            httpFetcher = fakeFetcher,
            bundledConfigProvider = {
                if (includeRemovedInCatalog) {
                    """
                    {
                      "lists": [
                        {"name": "Removed", "url": "$removedUrl", "enabled": true},
                        {"name": "Kept", "url": "$keptUrl", "enabled": true}
                      ]
                    }
                    """.trimIndent()
                } else {
                    """
                    {
                      "lists": [
                        {"name": "Kept", "url": "$keptUrl", "enabled": true}
                      ]
                    }
                    """.trimIndent()
                }
            },
            clock = { nowMs },
            blockerBridge = recordingBridge,
        )

        // Initial sync loads both lists into DB and active Rust engine.
        assertEquals(SyncOutcome.Success, coordinator.sync(force = true))
        assertEquals(1, replaceCalls)
        assertTrue(engine.isHostBlocked("removed.tracker.example", true))
        assertTrue(engine.isHostBlocked("kept.tracker.example", true))
        val initialSyncTs = nowMs
        assertEquals(initialSyncTs, prefsRepository.getContentBlockerLastFetchedMs())

        // Subsequent sync removes the enabled BUNDLED list via catalog while remaining list fails with 503.
        nowMs += 1_000L
        includeRemovedInCatalog = false
        failKeptFetch = true
        val outcome = coordinator.sync(force = true)

        assertTrue("Expected SyncOutcome.Retry, got $outcome", outcome is SyncOutcome.Retry)
        assertEquals(2, replaceCalls)
        assertFalse(engine.isHostBlocked("removed.tracker.example", true))
        assertTrue(engine.isHostBlocked("kept.tracker.example", true))
        assertEquals(initialSyncTs, prefsRepository.getContentBlockerLastFetchedMs())
    }

    private fun createCoordinator(
        httpFetcher: HttpFetcher,
        bundledConfigProvider: () -> String,
        clock: () -> Long,
        blockerBridge: BlockerEngineBridge = object : BlockerEngineBridge {
            override suspend fun parseHostsText(rawHostsText: String): ParsedHostsResult =
                engine.parseHostsText(rawHostsText)

            override suspend fun replaceBlockedHosts(mergedHostsNewlineSeparated: String) {
                engine.replaceHosts(mergedHostsNewlineSeparated)
            }
        },
    ): ContentBlockerSyncCoordinator = ContentBlockerSyncCoordinator(
        blockListRepository = blockListRepository,
        prefsRepository = prefsRepository,
        httpFetcher = httpFetcher,
        blockerBridge = blockerBridge,
        bundledConfigProvider = bundledConfigProvider,
        clock = clock,
        ioDispatcher = testDispatcher,
    )

    private fun readBundledContentBlockersJson(): String {
        val assetsDir = File(requireNotNull(System.getProperty("litebox.assetsDir")))
        return File(assetsDir, "content-blockers.json").readText(Charsets.UTF_8)
    }

    private enum class CatalogMode {
        CUSTOM_SUCCESS,
        CUSTOM_FAIL,
    }
}
