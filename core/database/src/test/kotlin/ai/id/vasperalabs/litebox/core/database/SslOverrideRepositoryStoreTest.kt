package ai.id.vasperalabs.litebox.core.database

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import ai.id.vasperalabs.litebox.core.database.litebox.LiteBoxDatabase
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.model.SslOverride
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class SslOverrideRepositoryStoreTest {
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
    fun customProfileAndBuiltInSandboxes_isolateOverridesAndRejectIncognito() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = SslOverrideRepositoryStore(database = database, ioDispatcher = dispatcher)
        val spki = "a".repeat(64)
        val nowMs = 1_700_000_000_000L
        val profileWork = SandboxId.CustomProfile("profile.work")
        val profilePlay = SandboxId.CustomProfile("profile.play")

        store.grantOverride("  Example.COM ", spki, 3_600L, nowMs, Sandbox.RED)
        store.grantOverride("example.com", spki, 3_600L, nowMs, profileWork)

        assertTrue(store.isAllowed("example.com", spki.uppercase(), nowMs + 1_000L, Sandbox.RED))
        assertTrue(store.isAllowed("example.com", spki, nowMs + 1_000L, profileWork))
        assertFalse(store.isAllowed("example.com", spki, nowMs + 1_000L, profilePlay))
        assertFalse(store.isAllowed("example.com", spki, nowMs + 1_000L, Sandbox.DEFAULT))
        assertFalse(store.isAllowed("example.com", spki, nowMs + 3_600_000L, Sandbox.RED))

        var threwIncognitoBuiltIn = false
        try {
            store.grantOverride("incognito.example", spki, 600L, nowMs, Sandbox.INCOGNITO)
        } catch (_: IllegalArgumentException) {
            threwIncognitoBuiltIn = true
        }
        assertTrue(threwIncognitoBuiltIn)

        var threwIncognitoId = false
        try {
            store.grantOverride("incognito.example", spki, 600L, nowMs, SandboxId.BuiltIn(Sandbox.INCOGNITO))
        } catch (_: IllegalArgumentException) {
            threwIncognitoId = true
        }
        assertTrue(threwIncognitoId)
        assertFalse(store.isAllowed("incognito.example", spki, nowMs + 1L, SandboxId.BuiltIn(Sandbox.INCOGNITO)))
    }

    @Test
    fun perSandbox64LruEviction_andClearAllForCustomProfiles() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = SslOverrideRepositoryStore(database = database, ioDispatcher = dispatcher)
        val spki = "b".repeat(64)
        val baseNowMs = 1_700_000_000_000L
        val workId = SandboxId.CustomProfile("profile.work")
        val playId = SandboxId.CustomProfile("profile.play")

        store.grantOverride("keep-blue.example", spki, 600L, baseNowMs, Sandbox.BLUE)
        store.grantOverride("keep-play.example", spki, 600L, baseNowMs, playId)

        for (index in 0 until 70) {
            store.grantOverride(
                host = "work-$index.example.com",
                spkiSha256 = spki,
                ttlSeconds = 600L + index,
                nowMs = baseNowMs,
                sandboxId = workId,
            )
        }

        assertEquals(64, database.sandboxPoliciesQueries.getAllSslOverrides().executeAsList().count { it.sandboxId == workId.storageKey })
        for (index in 0 until 6) {
            assertFalse(store.isAllowed("work-$index.example.com", spki, baseNowMs + 1_000L, workId))
        }
        for (index in 6 until 70) {
            assertTrue(store.isAllowed("work-$index.example.com", spki, baseNowMs + 1_000L, workId))
        }
        assertTrue(store.isAllowed("keep-blue.example", spki, baseNowMs + 1_000L, Sandbox.BLUE))
        assertTrue(store.isAllowed("keep-play.example", spki, baseNowMs + 1_000L, playId))

        store.revokeForHost("WORK-69.example.com", workId)
        assertFalse(store.isAllowed("work-69.example.com", spki, baseNowMs + 1_000L, workId))

        store.clearAllForCustomProfiles(listOf("profile.work"))
        assertFalse(store.isAllowed("work-68.example.com", spki, baseNowMs + 1_000L, workId))
        assertTrue(store.isAllowed("keep-play.example", spki, baseNowMs + 1_000L, playId))
        assertTrue(store.isAllowed("keep-blue.example", spki, baseNowMs + 1_000L, Sandbox.BLUE))

        store.clearForSandbox(playId)
        assertFalse(store.isAllowed("keep-play.example", spki, baseNowMs + 1_000L, playId))
        assertTrue(store.isAllowed("keep-blue.example", spki, baseNowMs + 1_000L, Sandbox.BLUE))

        store.clearAll()
        assertFalse(store.isAllowed("keep-blue.example", spki, baseNowMs + 1_000L, Sandbox.BLUE))
    }

    @Test
    fun grantAndCheck_matchingHostAndSpkiBeforeExpiry_rejectsMismatchAndPrunesExpired() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = SslOverrideRepositoryStore(database = database, ioDispatcher = dispatcher)
        val validHex64 = "a".repeat(64)
        val otherHex64 = "b".repeat(64)
        val nowMs = 1_700_000_000_000L

        store.grantOverride(
            host = "  Example.COM ",
            spkiSha256 = validHex64,
            ttlSeconds = 3_600L,
            nowMs = nowMs,
        )

        assertTrue(store.isAllowed("example.com", validHex64.uppercase(), nowMs + 1_000L))
        assertFalse(store.isAllowed("other.example.com", validHex64, nowMs + 1_000L))
        assertFalse(store.isAllowed("example.com", otherHex64, nowMs + 1_000L))
        assertFalse(store.isAllowed("", validHex64, nowMs + 1_000L))
        assertFalse(store.isAllowed("example.com", "invalid", nowMs + 1_000L))
        assertFalse(store.isAllowed("example.com", validHex64, nowMs + 3_600_000L))
        assertFalse(store.isAllowed("example.com", validHex64, nowMs + 3_600_001L))
        assertTrue(database.sandboxPoliciesQueries.getAllSslOverrides().executeAsList().isEmpty())
    }

    @Test
    fun grantOverride_invalidTtlHostOrSpki_throwsIllegalArgument() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = SslOverrideRepositoryStore(database = database, ioDispatcher = dispatcher)
        val validHex64 = "0123456789abcdef".repeat(4)
        val nowMs = 1_700_000_000_000L

        suspend fun assertGrantRejected(host: String, spki: String, ttlSeconds: Long) {
            var threw = false
            try {
                store.grantOverride(host = host, spkiSha256 = spki, ttlSeconds = ttlSeconds, nowMs = nowMs)
            } catch (_: IllegalArgumentException) {
                threw = true
            }
            assertTrue("Expected IllegalArgumentException for host='$host', spki='$spki', ttl=$ttlSeconds", threw)
        }

        assertGrantRejected("example.com", validHex64, -1L)
        assertGrantRejected("example.com", validHex64, 0L)
        assertGrantRejected("example.com", validHex64, SslOverrideRepositoryStore.MAX_TTL_SECONDS + 1L)
        assertGrantRejected("", validHex64, 60L)
        assertGrantRejected("   ", validHex64, 60L)
        assertGrantRejected("example.com", "", 60L)
        assertGrantRejected("example.com", "a".repeat(63), 60L)
        assertGrantRejected("example.com", "a".repeat(65), 60L)
        assertGrantRejected("example.com", "g".repeat(64), 60L)
    }

    @Test
    fun grantOverride_defaultSandbox64LruEviction_boundsStorageAndClearAllEmptiesTable() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = SslOverrideRepositoryStore(database = database, ioDispatcher = dispatcher)
        val spki = "c".repeat(64)
        val baseNowMs = 1_700_000_000_000L

        for (index in 0 until 70) {
            store.grantOverride(
                host = "host-$index.example.com",
                spkiSha256 = spki,
                ttlSeconds = 600L + index,
                nowMs = baseNowMs,
            )
        }

        assertEquals(
            SslOverrideRepositoryStore.MAX_STORED_OVERRIDES,
            database.sandboxPoliciesQueries.getAllSslOverrides().executeAsList().size,
        )
        for (index in 0 until 6) {
            assertFalse(store.isAllowed("host-$index.example.com", spki, baseNowMs + 1_000L))
        }
        for (index in 6 until 70) {
            assertTrue(store.isAllowed("host-$index.example.com", spki, baseNowMs + 1_000L))
        }

        store.revokeForHost("HOST-69.example.com")
        assertFalse(store.isAllowed("host-69.example.com", spki, baseNowMs + 1_000L))
        assertTrue(store.isAllowed("host-68.example.com", spki, baseNowMs + 1_000L))

        store.clearAll()
        assertTrue(database.sandboxPoliciesQueries.getAllSslOverrides().executeAsList().isEmpty())
        assertFalse(store.isAllowed("host-68.example.com", spki, baseNowMs + 1_000L))
    }

    @Test
    fun grantAndCheck_scopedPerBuiltInSandbox_isolatesRedBlueDefaultAndIncognito() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = SslOverrideRepositoryStore(database = database, ioDispatcher = dispatcher)
        val spki = "d".repeat(64)
        val nowMs = 1_700_000_000_000L

        store.grantOverride(
            host = "scoped.example.com",
            spkiSha256 = spki,
            ttlSeconds = 3_600L,
            nowMs = nowMs,
            sandbox = Sandbox.RED,
        )

        assertTrue(store.isAllowed("scoped.example.com", spki, nowMs + 1_000L, sandbox = Sandbox.RED))
        assertFalse(store.isAllowed("scoped.example.com", spki, nowMs + 1_000L, sandbox = Sandbox.BLUE))
        assertFalse(store.isAllowed("scoped.example.com", spki, nowMs + 1_000L, sandbox = Sandbox.DEFAULT))
        assertFalse(store.isAllowed("scoped.example.com", spki, nowMs + 1_000L, sandbox = Sandbox.INCOGNITO))
    }

    @Test
    fun clearForSandboxAndRevokeForHost_respectsOptionalSandboxScopeAndIgnoresIncognitoBlank() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = SslOverrideRepositoryStore(database = database, ioDispatcher = dispatcher)
        val spki = "2".repeat(64)
        val nowMs = 1_700_000_000_000L

        store.grantOverride("shared.example.com", spki, 600L, nowMs, sandbox = Sandbox.RED)
        store.grantOverride("other-red.example.com", spki, 600L, nowMs, sandbox = Sandbox.RED)
        store.grantOverride("shared.example.com", spki, 600L, nowMs, sandbox = Sandbox.BLUE)
        store.grantOverride("shared.example.com", spki, 600L, nowMs, sandbox = Sandbox.DEFAULT)

        store.revokeForHost("shared.example.com", Sandbox.INCOGNITO)
        store.revokeForHost("   ", sandbox = null)
        store.clearForSandbox(Sandbox.INCOGNITO)

        store.revokeForHost("SHARED.example.com", sandbox = Sandbox.RED)
        assertFalse(store.isAllowed("shared.example.com", spki, nowMs + 1_000L, sandbox = Sandbox.RED))
        assertTrue(store.isAllowed("other-red.example.com", spki, nowMs + 1_000L, sandbox = Sandbox.RED))
        assertTrue(store.isAllowed("shared.example.com", spki, nowMs + 1_000L, sandbox = Sandbox.BLUE))
        assertTrue(store.isAllowed("shared.example.com", spki, nowMs + 1_000L, sandbox = Sandbox.DEFAULT))

        store.clearForSandbox(Sandbox.RED)
        assertFalse(store.isAllowed("other-red.example.com", spki, nowMs + 1_000L, sandbox = Sandbox.RED))
        assertTrue(store.isAllowed("shared.example.com", spki, nowMs + 1_000L, sandbox = Sandbox.BLUE))
        assertTrue(store.isAllowed("shared.example.com", spki, nowMs + 1_000L, sandbox = Sandbox.DEFAULT))

        store.revokeForHost("shared.example.com", sandbox = null)
        assertFalse(store.isAllowed("shared.example.com", spki, nowMs + 1_000L, sandbox = Sandbox.BLUE))
        assertFalse(store.isAllowed("shared.example.com", spki, nowMs + 1_000L, sandbox = Sandbox.DEFAULT))
    }

    @Test
    fun mergeLegacyOverridesIfAbsentLocked_skipsInvalidOrExpiredAndPreservesNewerV2Rows() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val store = SslOverrideRepositoryStore(database = database, ioDispatcher = dispatcher)
        val spki = "e".repeat(64)
        val nowMs = 1_700_000_000_000L

        store.grantOverride("v2.example.com", spki, ttlSeconds = 3_600L, nowMs = nowMs, sandbox = Sandbox.DEFAULT)

        database.transaction {
            store.mergeLegacyOverridesIfAbsentLocked(
                entries = listOf(
                    SslOverride(host = "v2.example.com", spkiSha256 = spki, expiresAtMs = nowMs + 60_000L, sandbox = "default"),
                    SslOverride(host = " LEGACY.example.com ", spkiSha256 = spki.uppercase(), expiresAtMs = nowMs + 600_000L, sandbox = "sandbox.red"),
                    SslOverride(host = "expired.example.com", spkiSha256 = spki, expiresAtMs = nowMs, sandbox = "default"),
                    SslOverride(host = "incog.example.com", spkiSha256 = spki, expiresAtMs = nowMs + 600_000L, sandbox = "incognito"),
                    SslOverride(host = "bogus.example.com", spkiSha256 = spki, expiresAtMs = nowMs + 600_000L, sandbox = "sandbox.unknown"),
                    SslOverride(host = "   ", spkiSha256 = spki, expiresAtMs = nowMs + 600_000L, sandbox = "default"),
                    SslOverride(host = "badspki.example.com", spkiSha256 = "nothex", expiresAtMs = nowMs + 600_000L, sandbox = "default"),
                ),
                nowMs = nowMs,
            )
        }

        assertTrue(store.isAllowed("v2.example.com", spki, nowMs + 120_000L, sandbox = Sandbox.DEFAULT))
        assertTrue(store.isAllowed("legacy.example.com", spki, nowMs + 120_000L, sandbox = Sandbox.RED))
        assertFalse(store.isAllowed("expired.example.com", spki, nowMs + 120_000L, sandbox = Sandbox.DEFAULT))
        assertFalse(store.isAllowed("incog.example.com", spki, nowMs + 120_000L, sandbox = Sandbox.INCOGNITO))
        assertEquals(2, database.sandboxPoliciesQueries.getAllSslOverrides().executeAsList().size)
    }
}
