package ai.id.vasperalabs.litebox.core.database

import android.database.Cursor
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy

class DatabaseFactoryTest {
    @Test
    fun configureDatabaseConnection_callsFkBusyTimeoutBeforeWalWithoutExecSql() {
        var foreignKeysEnabled: Boolean? = null
        var walEnabledCalled = false
        val queriedSql = mutableListOf<String>()
        val execSqlStatements = mutableListOf<String>()
        val callOrder = mutableListOf<String>()
        var cursorMoveToFirstCalled = false
        var cursorClosed = false

        val cursorProxy = Proxy.newProxyInstance(
            Cursor::class.java.classLoader,
            arrayOf(Cursor::class.java),
        ) { proxy, method, args ->
            when (method.name) {
                "moveToFirst" -> {
                    cursorMoveToFirstCalled = true
                    true
                }
                "close" -> {
                    cursorClosed = true
                    null
                }
                "toString" -> "FakeCursor"
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> args?.firstOrNull() === proxy
                else -> error("Unexpected Cursor call: ${method.name}")
            }
        } as Cursor

        val dbProxy = Proxy.newProxyInstance(
            SupportSQLiteDatabase::class.java.classLoader,
            arrayOf(SupportSQLiteDatabase::class.java),
        ) { proxy, method, args ->
            when (method.name) {
                "setForeignKeyConstraintsEnabled" -> {
                    val enabled = args?.firstOrNull() as? Boolean
                    foreignKeysEnabled = enabled
                    callOrder += "fk:$enabled"
                    null
                }
                "enableWriteAheadLogging" -> {
                    walEnabledCalled = true
                    callOrder += "wal"
                    true
                }
                "query" -> {
                    val sql = args?.firstOrNull() as? String
                        ?: error("Expected String SQL query, got ${args?.firstOrNull()}")
                    queriedSql += sql
                    callOrder += "query:$sql"
                    cursorProxy
                }
                "execSQL" -> {
                    execSqlStatements += args?.firstOrNull()?.toString().orEmpty()
                    null
                }
                "toString" -> "FakeSupportSQLiteDatabase"
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> args?.firstOrNull() === proxy
                else -> error("Unexpected SupportSQLiteDatabase call: ${method.name}")
            }
        } as SupportSQLiteDatabase

        DatabaseFactory.configureDatabaseConnection(dbProxy)

        assertEquals(true, foreignKeysEnabled)
        assertTrue(walEnabledCalled)
        assertEquals(listOf("PRAGMA busy_timeout = 5000"), queriedSql)
        assertEquals(
            listOf("fk:true", "query:PRAGMA busy_timeout = 5000", "wal"),
            callOrder,
        )
        assertTrue(cursorMoveToFirstCalled)
        assertTrue(cursorClosed)
        assertTrue("execSQL must not be used for PRAGMA busy_timeout", execSqlStatements.isEmpty())
    }

    @Test
    fun configureOpenHelper_enablesWriteAheadLoggingWithoutOpeningDatabase() {
        val walEnabledValues = mutableListOf<Boolean>()
        val helperProxy = Proxy.newProxyInstance(
            SupportSQLiteOpenHelper::class.java.classLoader,
            arrayOf(SupportSQLiteOpenHelper::class.java),
        ) { proxy, method, args ->
            when (method.name) {
                "setWriteAheadLoggingEnabled" -> {
                    walEnabledValues += (args?.firstOrNull() as Boolean)
                    null
                }
                "getWritableDatabase", "getReadableDatabase" -> {
                    error("configureOpenHelper must not open the database: ${method.name}")
                }
                "toString" -> "FakeSupportSQLiteOpenHelper"
                "hashCode" -> System.identityHashCode(proxy)
                "equals" -> args?.firstOrNull() === proxy
                else -> error("Unexpected SupportSQLiteOpenHelper call: ${method.name}")
            }
        } as SupportSQLiteOpenHelper

        val configured = DatabaseFactory.configureOpenHelper(helperProxy)

        assertSame(helperProxy, configured)
        assertEquals(listOf(true), walEnabledValues)
    }

    @Test
    fun createAndroidDriver_wiresWalEnabledOpenHelperFactory() {
        val location = requireNotNull(DatabaseFactory::class.java.protectionDomain?.codeSource?.location)
        val codeSourceFile = File(location.toURI())
        val javapBin = File(System.getProperty("java.home"), "bin/javap").absolutePath
        val process = ProcessBuilder(
            javapBin,
            "-c",
            "-p",
            "-cp",
            codeSourceFile.absolutePath,
            DatabaseFactory::class.java.name,
        )
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.bufferedReader().readText()
        val exitCode = process.waitFor()
        assertEquals("javap failed: $output", 0, exitCode)

        val methodStart = output.indexOf("createAndroidDriver(")
        assertTrue("createAndroidDriver method not found in javap output:\n$output", methodStart >= 0)
        val afterStart = output.substring(methodStart)
        val methodEnd = afterStart.indexOf("\n\n")
        val methodBody = if (methodEnd >= 0) afterStart.substring(0, methodEnd) else afterStart
        assertTrue(
            "Expected createAndroidDriver to reference WalEnabledOpenHelperFactory:\n$methodBody",
            methodBody.contains("WalEnabledOpenHelperFactory"),
        )
    }
}
