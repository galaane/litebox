package ai.id.vasperalabs.litebox.core.database

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import ai.id.vasperalabs.litebox.core.database.prefs.Pref
import ai.id.vasperalabs.litebox.core.database.prefs.PrefsDatabase
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test

class PrefQueriesTest {
    private lateinit var driver: JdbcSqliteDriver
    private lateinit var database: PrefsDatabase

    @Before
    fun setUp() {
        driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        PrefsDatabase.Schema.create(driver)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        database = DatabaseFactory.createPrefsDatabase(driver)
    }

    @After
    fun tearDown() {
        driver.close()
    }

    @Test
    fun upsertGetAndDeleteByKey_newAndExistingKeys_insertsUpdatesAndDeletesCleanly() {
        val queries = database.prefQueries
        assertNull(queries.getByKey("missing_key").executeAsOneOrNull())

        queries.upsert(key = "theme", value = "dark")
        assertEquals("dark", queries.getByKey("theme").executeAsOneOrNull()?.value_)

        queries.upsert(key = "theme", value = "light")
        assertEquals("light", queries.getByKey("theme").executeAsOneOrNull()?.value_)
        assertEquals(listOf(Pref(key = "theme", value_ = "light")), queries.getAll().executeAsList())

        queries.upsert(key = "nullable_pref", value = null)
        val nullableRow = queries.getByKey("nullable_pref").executeAsOneOrNull()
        assertNotNull(nullableRow)
        assertNull(nullableRow?.value_)

        queries.deleteByKey("theme")
        assertNull(queries.getByKey("theme").executeAsOneOrNull())
        assertEquals(listOf(Pref(key = "nullable_pref", value_ = null)), queries.getAll().executeAsList())
    }

    @Test
    fun deleteByPrefix_escapedUnderscorePercentAndBackslash_deletesOnlyLiteralMatches() {
        val queries = database.prefQueries
        queries.upsert("throttle.my_id.count", "1")
        queries.upsert("throttle.myXid.count", "2")
        queries.upsert("throttle.100%real.count", "3")
        queries.upsert("throttle.1000real.count", "4")
        queries.upsert("throttle.a\\b.count", "5")
        queries.upsert("throttle.ab.count", "6")

        queries.deleteByPrefix("throttle.my\\_id.%")
        assertNull(queries.getByKey("throttle.my_id.count").executeAsOneOrNull())
        assertEquals("2", queries.getByKey("throttle.myXid.count").executeAsOneOrNull()?.value_)

        queries.deleteByPrefix("throttle.100\\%real.%")
        assertNull(queries.getByKey("throttle.100%real.count").executeAsOneOrNull())
        assertEquals("4", queries.getByKey("throttle.1000real.count").executeAsOneOrNull()?.value_)

        queries.deleteByPrefix("throttle.a\\\\b.%")
        assertNull(queries.getByKey("throttle.a\\b.count").executeAsOneOrNull())
        assertEquals("6", queries.getByKey("throttle.ab.count").executeAsOneOrNull()?.value_)
    }
}
