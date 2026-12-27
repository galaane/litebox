package com.galaane.litebox.core.database

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.galaane.litebox.core.database.blocker.ContentBlockerDatabase
import com.galaane.litebox.core.database.litebox.LiteBoxDatabase
import com.galaane.litebox.core.database.prefs.PrefsDatabase
import com.galaane.litebox.core.model.OutboundContainmentMode
import com.galaane.litebox.core.model.ProxyScheme
import com.galaane.litebox.core.model.Sandbox
import com.galaane.litebox.core.model.SandboxAuthTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.Properties

class LiteBoxDatabaseMigrationTest {
    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    @Test
    fun migrateV1ToV4_preservesAllV1DataAndCreatesIndexedV2ToV4Schemas() {
        assertEquals(4L, LiteBoxDatabase.Schema.version)

        val dbFile = tempFolder.newFile("litebox-v1.db")
        val jdbcUrl = "jdbc:sqlite:${dbFile.absolutePath}"

        // Populate a real v1 SQLite database file with exact v1 DDL and sample rows.
        JdbcSqliteDriver(jdbcUrl).use { v1Driver ->
            v1Driver.execute(null, "PRAGMA foreign_keys = ON", 0)
            executeV1SchemaAndSeed(v1Driver)
            v1Driver.execute(null, "PRAGMA user_version = 1", 0)
            assertEquals(1L, queryLong(v1Driver, "PRAGMA user_version"))
        }

        // Reopen with LiteBoxDatabase.Schema to trigger real v1 -> v2 -> v3 -> v4 migration.
        JdbcSqliteDriver(
            url = jdbcUrl,
            properties = Properties(),
            schema = LiteBoxDatabase.Schema,
        ).use { v4Driver ->
            v4Driver.execute(null, "PRAGMA foreign_keys = ON", 0)

            assertEquals(4L, queryLong(v4Driver, "PRAGMA user_version"))
            assertEquals("ok", queryString(v4Driver, "PRAGMA integrity_check"))
            assertTrue(
                "Expected zero foreign key violations after migration",
                queryFirstColumnStrings(v4Driver, "PRAGMA foreign_key_check").isEmpty(),
            )

            val db = DatabaseFactory.createLiteBoxDatabase(v4Driver)

            // Verify v1 rows remained intact.
            val app = db.liteAppQueries.findLiteAppByKey("sample-app").executeAsOne()
            assertEquals("Sample App", app.name)
            assertEquals("https://sample.example/", app.startUrl)
            assertEquals(Sandbox.BLUE.suffix, app.sandbox)
            val homeSubset = db.liteAppQueries.liteAppsForHome().executeAsOne()
            assertEquals("#112233", homeSubset.themeColorHex)
            assertEquals(1, db.liteAppQueries.getAllEndpointsForLiteApp("sample-app").executeAsList().size)
            assertEquals(listOf("Work"), db.liteAppQueries.getTagNamesForLiteApp("sample-app").executeAsList())
            assertEquals(1, db.liteAppQueries.getUserScriptsForLiteApp("sample-app").executeAsList().size)
            assertEquals(1, db.entryQueries.getEntriesForFeed("https://sample.example/feed.xml").executeAsList().size)
            assertEquals("https://sample.example/next", db.pendingUrlQueries.getByKey("sample-app").executeAsOne().url)
            assertEquals("Work", db.sandboxMetadataQueries.getByName(Sandbox.BLUE.suffix).executeAsOne().label)
            assertEquals(1, db.userAgentPresetQueries.selectAll().executeAsList().size)

            // Verify all v2 and v4 tables and v2+v3+v4 indexes exist in sqlite_master.
            val tables = queryFirstColumnStrings(
                v4Driver,
                "SELECT name FROM sqlite_master WHERE type = 'table'",
            ).toSet()
            val indexes = queryFirstColumnStrings(
                v4Driver,
                "SELECT name FROM sqlite_master WHERE type = 'index'",
            ).toSet()

            for (expectedTable in listOf(
                "CustomSandboxProfile",
                "SandboxPolicy",
                "SandboxDomainRule",
                "DomainUserAgentRule",
                "SslOverride",
                "SandboxActivity",
                "Folder",
                "LiteAppFolder",
            )) {
                assertTrue("Missing table $expectedTable", expectedTable in tables)
            }
            assertTrue("SandboxDomainRule_sandboxId" in indexes)
            assertTrue("SslOverride_expiresAtMs" in indexes)
            assertTrue("Entry_feedSourceUrl" in indexes)
            assertTrue("Entry_acknowledgedAtMs" in indexes)
            assertTrue("LiteAppTag_tagId" in indexes)
            assertTrue("LiteAppFolder_folderId" in indexes)
            assertFalse("LiteApp_key" in indexes)
            assertFalse("Tag_name" in indexes)

            // Verify every v2 table accepts writes and reads through typed queries.
            db.sandboxPoliciesQueries.upsertCustomProfile(
                profileId = "profile.work",
                displayName = "Work",
                colorHex = "#3366FF",
                enabled = 1L,
                createdAtMs = 100L,
                updatedAtMs = 100L,
            )
            assertEquals(1, db.sandboxPoliciesQueries.getAllCustomProfiles().executeAsList().size)

            db.sandboxPoliciesQueries.upsertPolicy(
                sandboxId = Sandbox.BLUE.suffix,
                proxyScheme = ProxyScheme.SOCKS5,
                proxyHost = "127.0.0.1",
                proxyPort = 1080L,
                proxyBypassRules = listOf("localhost", "*.internal"),
                proxyReverseBypass = 0L,
                ephemeral = 0L,
                flagSecure = 1L,
                requireAuth = 1L,
                authTimeoutSec = SandboxAuthTimeout.FIVE_MINUTES.seconds.toLong(),
                outboundMode = OutboundContainmentMode.ROUTE_TO_INCOGNITO,
                updatedAtMs = 200L,
            )
            val storedPolicy = db.sandboxPoliciesQueries.getPolicyBySandboxId(Sandbox.BLUE.suffix).executeAsOne()
            assertEquals(ProxyScheme.SOCKS5, storedPolicy.proxyScheme)
            assertEquals(listOf("localhost", "*.internal"), storedPolicy.proxyBypassRules)
            assertEquals(OutboundContainmentMode.ROUTE_TO_INCOGNITO, storedPolicy.outboundMode)

            db.sandboxPoliciesQueries.upsertDomainRule(
                hostPattern = "*.work.example",
                sandboxId = "profile.work",
                enabled = 1L,
                createdAtMs = 300L,
                updatedAtMs = 300L,
            )
            assertEquals(1, db.sandboxPoliciesQueries.getAllDomainRules().executeAsList().size)

            db.sandboxPoliciesQueries.upsertDomainUserAgentRule(
                hostPattern = "m.example.com",
                userAgent = "CustomUA/1.0",
                enabled = 1L,
                updatedAtMs = 400L,
            )
            assertEquals(1, db.sandboxPoliciesQueries.getAllDomainUserAgentRules().executeAsList().size)

            db.sandboxPoliciesQueries.upsertSslOverride(
                sandboxId = "profile.work",
                host = "selfsigned.example",
                spkiSha256 = "a".repeat(64),
                expiresAtMs = 999_999L,
            )
            assertEquals(1, db.sandboxPoliciesQueries.getAllSslOverrides().executeAsList().size)

            db.sandboxPoliciesQueries.upsertSandboxActivityMonotonic(
                sandboxId = Sandbox.BLUE.suffix,
                lastActiveMs = 500L,
            )
            assertEquals(1, db.sandboxPoliciesQueries.getAllSandboxActivities().executeAsList().size)
        }
    }

    @Test
    fun migrateV2ToV4_addsIndexesDropsRedundantIndexesAndUpdatesLiteAppSubsetView() {
        val dbFile = tempFolder.newFile("litebox-v2.db")
        val jdbcUrl = "jdbc:sqlite:${dbFile.absolutePath}"

        // Build an authentic v2 database (v1 schema + 1.sqm tables/indexes + sample v1/v2 data).
        JdbcSqliteDriver(jdbcUrl).use { v2Driver ->
            v2Driver.execute(null, "PRAGMA foreign_keys = ON", 0)
            executeV1SchemaAndSeed(v2Driver)
            executeV2AdditionsAndSeed(v2Driver)
            v2Driver.execute(null, "PRAGMA user_version = 2", 0)
            assertEquals(2L, queryLong(v2Driver, "PRAGMA user_version"))
        }

        JdbcSqliteDriver(
            url = jdbcUrl,
            properties = Properties(),
            schema = LiteBoxDatabase.Schema,
        ).use { v4Driver ->
            v4Driver.execute(null, "PRAGMA foreign_keys = ON", 0)
            assertEquals(4L, queryLong(v4Driver, "PRAGMA user_version"))
            assertEquals("ok", queryString(v4Driver, "PRAGMA integrity_check"))
            assertTrue(queryFirstColumnStrings(v4Driver, "PRAGMA foreign_key_check").isEmpty())

            val indexes = queryFirstColumnStrings(
                v4Driver,
                "SELECT name FROM sqlite_master WHERE type = 'index'",
            ).toSet()
            assertTrue("Entry_feedSourceUrl" in indexes)
            assertTrue("Entry_acknowledgedAtMs" in indexes)
            assertTrue("LiteAppTag_tagId" in indexes)
            assertTrue("LiteAppFolder_folderId" in indexes)
            assertFalse("LiteApp_key" in indexes)
            assertFalse("Tag_name" in indexes)

            val partialIndexSql = queryString(
                v4Driver,
                "SELECT sql FROM sqlite_master WHERE type = 'index' AND name = 'Entry_acknowledgedAtMs'",
            )
            assertTrue(
                "Expected partial WHERE clause on Entry_acknowledgedAtMs, got: $partialIndexSql",
                partialIndexSql.contains("acknowledgedAtMs IS NULL", ignoreCase = true),
            )

            val db = DatabaseFactory.createLiteBoxDatabase(v4Driver)
            val homeSubset = db.liteAppQueries.liteAppsForHome().executeAsOne()
            assertEquals("sample-app", homeSubset.key)
            assertEquals("#112233", homeSubset.themeColorHex)
            assertEquals(1L, db.entryQueries.countUnacknowledgedEntries().executeAsOne())
            assertEquals(1L, db.liteAppQueries.countLiteApps().executeAsOne())
            assertEquals(1, db.sandboxPoliciesQueries.getAllCustomProfiles().executeAsList().size)

            // Confirm SQLite planner uses the new secondary indexes.
            val entryPlan = queryExplainDetail(
                v4Driver,
                "EXPLAIN QUERY PLAN SELECT * FROM Entry WHERE feedSourceUrl = 'https://sample.example/feed.xml'",
            )
            assertTrue("Expected Entry_feedSourceUrl in query plan: $entryPlan", entryPlan.contains("Entry_feedSourceUrl"))

            val tagPlan = queryExplainDetail(
                v4Driver,
                "EXPLAIN QUERY PLAN SELECT liteAppKey FROM LiteAppTag WHERE tagId = 1",
            )
            assertTrue("Expected LiteAppTag_tagId in query plan: $tagPlan", tagPlan.contains("LiteAppTag_tagId"))
        }
    }

    @Test
    fun migrateV3ToV4_addsFolderTablesIndexAndEnforcesForeignKeyCascade() {
        val dbFile = tempFolder.newFile("litebox-v3.db")
        val jdbcUrl = "jdbc:sqlite:${dbFile.absolutePath}"

        // Build an authentic v3 database (v1 schema + v2 tables + v3 indexes/view + second app).
        JdbcSqliteDriver(jdbcUrl).use { v3Driver ->
            v3Driver.execute(null, "PRAGMA foreign_keys = ON", 0)
            executeV1SchemaAndSeed(v3Driver)
            executeV2AdditionsAndSeed(v3Driver)
            executeV3Additions(v3Driver)
            v3Driver.execute(
                null,
                """
                INSERT INTO LiteApp(key, name, startUrl, sandbox, themeColorHex, displayOrder, priority, settings, permissions)
                VALUES ('second-app', 'Second App', 'https://second.example/', 'sandbox.red', '#223344', 1, 1, '{}', '{}')
                """.trimIndent(),
                0,
            )
            v3Driver.execute(null, "PRAGMA user_version = 3", 0)
            assertEquals(3L, queryLong(v3Driver, "PRAGMA user_version"))
        }

        JdbcSqliteDriver(
            url = jdbcUrl,
            properties = Properties().apply { setProperty("foreign_keys", "true") },
            schema = LiteBoxDatabase.Schema,
        ).use { v4Driver ->
            assertEquals(1L, queryLong(v4Driver, "PRAGMA foreign_keys"))
            assertEquals(4L, queryLong(v4Driver, "PRAGMA user_version"))
            assertEquals("ok", queryString(v4Driver, "PRAGMA integrity_check"))
            assertTrue(queryFirstColumnStrings(v4Driver, "PRAGMA foreign_key_check").isEmpty())

            val tables = queryFirstColumnStrings(v4Driver, "SELECT name FROM sqlite_master WHERE type = 'table'").toSet()
            val indexes = queryFirstColumnStrings(v4Driver, "SELECT name FROM sqlite_master WHERE type = 'index'").toSet()
            assertTrue("Folder" in tables)
            assertTrue("LiteAppFolder" in tables)
            assertTrue("LiteAppFolder_folderId" in indexes)

            val db = DatabaseFactory.createLiteBoxDatabase(v4Driver)
            val folderId = db.transactionWithResult {
                db.liteAppQueries.insertFolder(name = "Social", displayOrder = 0L)
                db.liteAppQueries.lastInsertRowId().executeAsOne()
            }
            db.liteAppQueries.upsertLiteAppFolder(liteAppKey = "sample-app", folderId = folderId, displayOrder = 0L)
            db.liteAppQueries.upsertLiteAppFolder(liteAppKey = "second-app", folderId = folderId, displayOrder = 1L)

            // Deleting a Lite-App cascades only its membership row, keeping the Folder.
            db.liteAppQueries.deleteLiteAppByKey("second-app")
            assertEquals(1, db.liteAppQueries.getAllLiteAppFolders().executeAsList().size)
            assertEquals(1, db.liteAppQueries.getAllFolders().executeAsList().size)

            // Deleting a Folder cascades only LiteAppFolder rows, keeping member Lite-Apps.
            db.liteAppQueries.deleteFolderById(folderId)
            assertTrue(db.liteAppQueries.getAllLiteAppFolders().executeAsList().isEmpty())
            assertTrue(db.liteAppQueries.getAllFolders().executeAsList().isEmpty())
            assertEquals("Sample App", db.liteAppQueries.findLiteAppByKey("sample-app").executeAsOne().name)
        }
    }

    private fun executeV3Additions(driver: JdbcSqliteDriver) {
        listOf(
            "CREATE INDEX IF NOT EXISTS Entry_feedSourceUrl ON Entry(feedSourceUrl)",
            "CREATE INDEX IF NOT EXISTS Entry_acknowledgedAtMs ON Entry(acknowledgedAtMs) WHERE acknowledgedAtMs IS NULL",
            "CREATE INDEX IF NOT EXISTS LiteAppTag_tagId ON LiteAppTag(tagId)",
            "DROP INDEX IF EXISTS LiteApp_key",
            "DROP INDEX IF EXISTS Tag_name",
            "DROP VIEW IF EXISTS LiteAppSubset",
            """
            CREATE VIEW LiteAppSubset AS
              SELECT name, displayOrder, startUrl, key, sandbox, themeColorHex
              FROM LiteApp
            """.trimIndent(),
        ).forEach { sql -> driver.execute(null, sql, 0) }
    }

    @Test
    fun contentBlockerAndPrefsDatabases_migrateV1ToV2AndFreshCreate_dropRedundantIndexes() {
        assertEquals(2L, ContentBlockerDatabase.Schema.version)
        assertEquals(2L, PrefsDatabase.Schema.version)

        val blockerFile = tempFolder.newFile("blocker-v1.db")
        val blockerUrl = "jdbc:sqlite:${blockerFile.absolutePath}"
        JdbcSqliteDriver(blockerUrl).use { v1Driver ->
            v1Driver.execute(
                null,
                """
                CREATE TABLE BlockList (
                  _id INTEGER PRIMARY KEY AUTOINCREMENT,
                  name TEXT NOT NULL,
                  sourceUrl TEXT UNIQUE NOT NULL,
                  enabled INTEGER,
                  updatedAtMs INTEGER,
                  hostCount INTEGER,
                  hosts TEXT,
                  source TEXT
                )
                """.trimIndent(),
                0,
            )
            v1Driver.execute(null, "CREATE INDEX IF NOT EXISTS BlockList_sourceUrl ON BlockList(sourceUrl)", 0)
            v1Driver.execute(
                null,
                "INSERT INTO BlockList(name, sourceUrl, enabled, hostCount, source) VALUES ('Ads', 'https://ads.example/list.txt', 1, 10, 'USER')",
                0,
            )
            v1Driver.execute(null, "PRAGMA user_version = 1", 0)
        }

        JdbcSqliteDriver(blockerUrl, Properties(), ContentBlockerDatabase.Schema).use { v2Driver ->
            assertEquals(2L, queryLong(v2Driver, "PRAGMA user_version"))
            val indexes = queryFirstColumnStrings(v2Driver, "SELECT name FROM sqlite_master WHERE type = 'index'").toSet()
            assertFalse("BlockList_sourceUrl" in indexes)
            val db = DatabaseFactory.createContentBlockerDatabase(v2Driver)
            assertEquals("Ads", db.blockListQueries.getBySourceUrl("https://ads.example/list.txt").executeAsOne().name)
        }

        val prefsFile = tempFolder.newFile("prefs-v1.db")
        val prefsUrl = "jdbc:sqlite:${prefsFile.absolutePath}"
        JdbcSqliteDriver(prefsUrl).use { v1Driver ->
            v1Driver.execute(null, "CREATE TABLE Pref (key TEXT PRIMARY KEY, value TEXT)", 0)
            v1Driver.execute(null, "CREATE INDEX IF NOT EXISTS Pref_key ON Pref(key)", 0)
            v1Driver.execute(null, "INSERT INTO Pref(key, value) VALUES ('sample_pref', '42')", 0)
            v1Driver.execute(null, "PRAGMA user_version = 1", 0)
        }

        JdbcSqliteDriver(prefsUrl, Properties(), PrefsDatabase.Schema).use { v2Driver ->
            assertEquals(2L, queryLong(v2Driver, "PRAGMA user_version"))
            val indexes = queryFirstColumnStrings(v2Driver, "SELECT name FROM sqlite_master WHERE type = 'index'").toSet()
            assertFalse("Pref_key" in indexes)
            val db = DatabaseFactory.createPrefsDatabase(v2Driver)
            assertEquals("42", db.prefQueries.getByKey("sample_pref").executeAsOne().value_)
        }
    }

    private fun executeV2AdditionsAndSeed(driver: JdbcSqliteDriver) {
        val v2Ddl = listOf(
            """
            CREATE TABLE IF NOT EXISTS CustomSandboxProfile (
              profileId TEXT PRIMARY KEY NOT NULL,
              displayName TEXT NOT NULL,
              colorHex TEXT NOT NULL,
              enabled INTEGER NOT NULL DEFAULT 1,
              createdAtMs INTEGER NOT NULL,
              updatedAtMs INTEGER NOT NULL
            )
            """.trimIndent(),
            """
            CREATE TABLE IF NOT EXISTS SandboxPolicy (
              sandboxId TEXT PRIMARY KEY NOT NULL,
              proxyScheme TEXT,
              proxyHost TEXT,
              proxyPort INTEGER,
              proxyBypassRules TEXT NOT NULL DEFAULT '[]',
              proxyReverseBypass INTEGER NOT NULL DEFAULT 0,
              ephemeral INTEGER NOT NULL DEFAULT 0,
              flagSecure INTEGER NOT NULL DEFAULT 0,
              requireAuth INTEGER NOT NULL DEFAULT 0,
              authTimeoutSec INTEGER NOT NULL DEFAULT 300,
              outboundMode TEXT NOT NULL DEFAULT 'ALLOW_ALL',
              updatedAtMs INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent(),
            """
            CREATE TABLE IF NOT EXISTS SandboxDomainRule (
              hostPattern TEXT PRIMARY KEY NOT NULL,
              sandboxId TEXT NOT NULL,
              enabled INTEGER NOT NULL DEFAULT 1,
              createdAtMs INTEGER NOT NULL,
              updatedAtMs INTEGER NOT NULL
            )
            """.trimIndent(),
            "CREATE INDEX IF NOT EXISTS SandboxDomainRule_sandboxId ON SandboxDomainRule(sandboxId)",
            """
            CREATE TABLE IF NOT EXISTS DomainUserAgentRule (
              hostPattern TEXT PRIMARY KEY NOT NULL,
              userAgent TEXT NOT NULL,
              enabled INTEGER NOT NULL DEFAULT 1,
              updatedAtMs INTEGER NOT NULL DEFAULT 0
            )
            """.trimIndent(),
            """
            CREATE TABLE IF NOT EXISTS SslOverride (
              sandboxId TEXT NOT NULL,
              host TEXT NOT NULL,
              spkiSha256 TEXT NOT NULL,
              expiresAtMs INTEGER NOT NULL,
              PRIMARY KEY (sandboxId, host, spkiSha256)
            )
            """.trimIndent(),
            "CREATE INDEX IF NOT EXISTS SslOverride_expiresAtMs ON SslOverride(expiresAtMs)",
            """
            CREATE TABLE IF NOT EXISTS SandboxActivity (
              sandboxId TEXT PRIMARY KEY NOT NULL,
              lastActiveMs INTEGER NOT NULL
            )
            """.trimIndent(),
        )
        v2Ddl.forEach { sql -> driver.execute(null, sql, 0) }
        driver.execute(
            null,
            "INSERT INTO CustomSandboxProfile(profileId, displayName, colorHex, enabled, createdAtMs, updatedAtMs) VALUES ('profile.v2', 'V2', '#1144AA', 1, 10, 10)",
            0,
        )
    }

    private fun queryExplainDetail(driver: JdbcSqliteDriver, sql: String): String =
        driver.executeQuery(
            identifier = null,
            sql = sql,
            mapper = { cursor ->
                val parts = mutableListOf<String>()
                while (cursor.next().value) {
                    parts.add(cursor.getString(3).orEmpty())
                }
                QueryResult.Value(parts.joinToString(" | "))
            },
            parameters = 0,
        ).value

    private fun executeV1SchemaAndSeed(driver: JdbcSqliteDriver) {
        val v1Ddl = listOf(
            """
            CREATE TABLE Entry (
              _id INTEGER PRIMARY KEY AUTOINCREMENT,
              title TEXT,
              description TEXT,
              url TEXT,
              imageUrl TEXT,
              notificationId INTEGER,
              publishedAtMs INTEGER,
              notifiedAtMs INTEGER,
              acknowledgedAtMs INTEGER,
              feedSourceUrl TEXT
            )
            """.trimIndent(),
            """
            CREATE TABLE LiteApp (
              _id INTEGER PRIMARY KEY AUTOINCREMENT,
              key TEXT UNIQUE NOT NULL,
              name TEXT NOT NULL,
              startUrl TEXT NOT NULL,
              sandbox TEXT,
              themeColorHex TEXT,
              displayOrder INTEGER,
              priority INTEGER,
              settings TEXT,
              permissions TEXT
            )
            """.trimIndent(),
            """
            CREATE TABLE Endpoint (
              _id INTEGER PRIMARY KEY AUTOINCREMENT,
              liteAppKey TEXT NOT NULL,
              role TEXT NOT NULL,
              url TEXT NOT NULL,
              enabled INTEGER,
              name TEXT NOT NULL,
              selector TEXT,
              displayOrder INTEGER,
              UNIQUE (liteAppKey, role, url) ON CONFLICT IGNORE,
              FOREIGN KEY(liteAppKey) REFERENCES LiteApp(key) ON DELETE CASCADE
            )
            """.trimIndent(),
            """
            CREATE TABLE Tag (
              _id INTEGER PRIMARY KEY AUTOINCREMENT,
              name TEXT NOT NULL,
              displayOrder INTEGER,
              UNIQUE (name) ON CONFLICT IGNORE
            )
            """.trimIndent(),
            """
            CREATE TABLE LiteAppTag (
              liteAppKey TEXT NOT NULL,
              tagId INTEGER NOT NULL,
              PRIMARY KEY (liteAppKey, tagId),
              FOREIGN KEY(liteAppKey) REFERENCES LiteApp(key) ON DELETE CASCADE,
              FOREIGN KEY(tagId) REFERENCES Tag(_id) ON DELETE CASCADE
            )
            """.trimIndent(),
            """
            CREATE TABLE LiteAppUserScript (
              liteAppKey TEXT NOT NULL,
              userScriptFile TEXT NOT NULL,
              PRIMARY KEY (liteAppKey, userScriptFile),
              FOREIGN KEY(liteAppKey) REFERENCES LiteApp(key) ON DELETE CASCADE
            )
            """.trimIndent(),
            """
            CREATE TABLE PendingUrl (
              liteAppKey TEXT PRIMARY KEY,
              url TEXT,
              navigateToSettings INTEGER
            )
            """.trimIndent(),
            """
            CREATE TABLE SandboxMetadata (
              sandboxName TEXT PRIMARY KEY,
              label TEXT,
              enabled INTEGER
            )
            """.trimIndent(),
            """
            CREATE TABLE UserAgentPreset (
              _id INTEGER PRIMARY KEY AUTOINCREMENT,
              userAgent TEXT UNIQUE NOT NULL,
              title TEXT NOT NULL,
              source TEXT NOT NULL
            )
            """.trimIndent(),
            """
            CREATE VIEW LiteAppSubset AS
              SELECT name, displayOrder, startUrl, key, sandbox
              FROM LiteApp
            """.trimIndent(),
            "CREATE INDEX IF NOT EXISTS LiteApp_key ON LiteApp(key)",
            "CREATE INDEX IF NOT EXISTS LiteApp_startUrl ON LiteApp(startUrl)",
            "CREATE INDEX IF NOT EXISTS LiteApp_sandbox ON LiteApp(sandbox)",
            "CREATE INDEX IF NOT EXISTS Endpoint_role ON Endpoint(role)",
            "CREATE INDEX IF NOT EXISTS Tag_name ON Tag(name)",
        )
        v1Ddl.forEach { sql -> driver.execute(null, sql, 0) }

        driver.execute(
            null,
            """
            INSERT INTO LiteApp(key, name, startUrl, sandbox, themeColorHex, displayOrder, priority, settings, permissions)
            VALUES ('sample-app', 'Sample App', 'https://sample.example/', 'sandbox.blue', '#112233', 0, 1, '{}', '{}')
            """.trimIndent(),
            0,
        )
        driver.execute(
            null,
            """
            INSERT INTO Endpoint(liteAppKey, role, url, enabled, name, selector, displayOrder)
            VALUES ('sample-app', 'FEED', 'https://sample.example/feed.xml', 1, 'Feed', NULL, 0)
            """.trimIndent(),
            0,
        )
        driver.execute(null, "INSERT INTO Tag(name, displayOrder) VALUES ('Work', 0)", 0)
        driver.execute(null, "INSERT INTO LiteAppTag(liteAppKey, tagId) VALUES ('sample-app', 1)", 0)
        driver.execute(
            null,
            """INSERT INTO LiteAppUserScript(liteAppKey, userScriptFile) VALUES ('sample-app', '{"file_name":"fix.user.js"}')""",
            0,
        )
        driver.execute(
            null,
            """
            INSERT INTO Entry(title, description, url, imageUrl, notificationId, publishedAtMs, notifiedAtMs, acknowledgedAtMs, feedSourceUrl)
            VALUES ('Item 1', 'Desc', 'https://sample.example/1', NULL, 1, 1000, NULL, NULL, 'https://sample.example/feed.xml')
            """.trimIndent(),
            0,
        )
        driver.execute(
            null,
            "INSERT INTO PendingUrl(liteAppKey, url, navigateToSettings) VALUES ('sample-app', 'https://sample.example/next', 0)",
            0,
        )
        driver.execute(
            null,
            "INSERT INTO SandboxMetadata(sandboxName, label, enabled) VALUES ('sandbox.blue', 'Work', 1)",
            0,
        )
        driver.execute(
            null,
            "INSERT INTO UserAgentPreset(userAgent, title, source) VALUES ('TestUA/1.0', 'Test UA', 'USER')",
            0,
        )
    }

    private fun queryLong(driver: JdbcSqliteDriver, sql: String): Long =
        driver.executeQuery(
            identifier = null,
            sql = sql,
            mapper = { cursor ->
                val result = if (cursor.next().value) cursor.getLong(0) else null
                QueryResult.Value(result)
            },
            parameters = 0,
        ).value ?: error("Expected Long result for $sql")

    private fun queryString(driver: JdbcSqliteDriver, sql: String): String =
        driver.executeQuery(
            identifier = null,
            sql = sql,
            mapper = { cursor ->
                val result = if (cursor.next().value) cursor.getString(0) else null
                QueryResult.Value(result)
            },
            parameters = 0,
        ).value ?: error("Expected String result for $sql")

    private fun queryFirstColumnStrings(driver: JdbcSqliteDriver, sql: String): List<String> =
        driver.executeQuery(
            identifier = null,
            sql = sql,
            mapper = { cursor ->
                val items = mutableListOf<String>()
                while (cursor.next().value) {
                    items.add(cursor.getString(0).orEmpty())
                }
                QueryResult.Value(items)
            },
            parameters = 0,
        ).value
}
