package ai.id.vasperalabs.litebox.core.database

import android.content.Context
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory
import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlSchema
import app.cash.sqldelight.driver.android.AndroidSqliteDriver
import ai.id.vasperalabs.litebox.core.database.blocker.ContentBlockerDatabase
import ai.id.vasperalabs.litebox.core.database.litebox.LiteBoxDatabase
import ai.id.vasperalabs.litebox.core.database.prefs.PrefsDatabase

/** Factory constructing FK-enforced, WAL-enabled SQLDelight drivers and configured database instances. */
object DatabaseFactory {
    const val LITEBOX_DB_NAME = "litebox.db"
    private const val PREFS_DB_NAME = "prefs.db"
    private const val CONTENT_BLOCKER_DB_NAME = "content-blocker.db"
    private const val BUSY_TIMEOUT_MS = 5_000

    /** Creates an [AndroidSqliteDriver] for `litebox.db` with `PRAGMA foreign_keys = ON`. */
    fun createLiteBoxDriver(context: Context): SqlDriver =
        createAndroidDriver(context, LiteBoxDatabase.Schema, LITEBOX_DB_NAME)

    /** Creates an [AndroidSqliteDriver] for `prefs.db` with `PRAGMA foreign_keys = ON`. */
    fun createPrefsDriver(context: Context): SqlDriver =
        createAndroidDriver(context, PrefsDatabase.Schema, PREFS_DB_NAME)

    /** Creates an [AndroidSqliteDriver] for `content-blocker.db` with `PRAGMA foreign_keys = ON`. */
    fun createContentBlockerDriver(context: Context): SqlDriver =
        createAndroidDriver(context, ContentBlockerDatabase.Schema, CONTENT_BLOCKER_DB_NAME)

    /** Wraps [driver] in a [LiteBoxDatabase] configured with LiteBox JSON and enum adapters. */
    fun createLiteBoxDatabase(driver: SqlDriver): LiteBoxDatabase =
        LiteBoxDatabase(
            driver = driver,
            EndpointAdapter = DatabaseAdapters.endpointAdapter,
            LiteAppAdapter = DatabaseAdapters.liteAppAdapter,
            LiteAppUserScriptAdapter = DatabaseAdapters.liteAppUserScriptAdapter,
            SandboxPolicyAdapter = DatabaseAdapters.sandboxPolicyAdapter,
            UserAgentPresetAdapter = DatabaseAdapters.userAgentPresetAdapter,
        )

    /** Wraps [driver] in a [PrefsDatabase]. */
    fun createPrefsDatabase(driver: SqlDriver): PrefsDatabase =
        PrefsDatabase(driver = driver)

    /** Wraps [driver] in a [ContentBlockerDatabase] configured with source enum adapters. */
    fun createContentBlockerDatabase(driver: SqlDriver): ContentBlockerDatabase =
        ContentBlockerDatabase(
            driver = driver,
            BlockListAdapter = DatabaseAdapters.blockListAdapter,
        )

    /** Enables FK constraints, WAL mode, and a bounded multi-process busy timeout on [db]. */
    internal fun configureDatabaseConnection(db: SupportSQLiteDatabase) {
        db.setForeignKeyConstraintsEnabled(true)
        // Query instead of execSQL: Android throws SQLiteException on result-returning PRAGMAs via execSQL.
        // Set busy_timeout before WAL transition so initial multi-process journal setup honors the 5 s wait.
        db.query("PRAGMA busy_timeout = $BUSY_TIMEOUT_MS").use { cursor ->
            cursor.moveToFirst()
        }
        db.enableWriteAheadLogging()
    }

    /** Enables WAL mode on [openHelper] prior to first database open so Android never falls back to `PERSIST`. */
    internal fun configureOpenHelper(openHelper: SupportSQLiteOpenHelper): SupportSQLiteOpenHelper =
        openHelper.apply {
            setWriteAheadLoggingEnabled(true)
        }

    internal class WalEnabledOpenHelperFactory(
        private val delegate: SupportSQLiteOpenHelper.Factory = FrameworkSQLiteOpenHelperFactory(),
    ) : SupportSQLiteOpenHelper.Factory {
        override fun create(configuration: SupportSQLiteOpenHelper.Configuration): SupportSQLiteOpenHelper =
            configureOpenHelper(delegate.create(configuration))
    }

    private fun createAndroidDriver(
        context: Context,
        schema: SqlSchema<QueryResult.Value<Unit>>,
        name: String,
    ): SqlDriver = AndroidSqliteDriver(
        schema = schema,
        context = context.applicationContext ?: context,
        name = name,
        factory = WalEnabledOpenHelperFactory(),
        callback = ForeignKeyCallback(schema),
    )

    private class ForeignKeyCallback(
        schema: SqlSchema<QueryResult.Value<Unit>>,
    ) : AndroidSqliteDriver.Callback(schema) {
        override fun onConfigure(db: SupportSQLiteDatabase) {
            super.onConfigure(db)
            configureDatabaseConnection(db)
        }
    }
}
