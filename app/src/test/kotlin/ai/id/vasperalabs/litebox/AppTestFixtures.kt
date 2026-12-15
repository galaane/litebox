package ai.id.vasperalabs.litebox

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import ai.id.vasperalabs.litebox.core.database.DatabaseFactory
import ai.id.vasperalabs.litebox.core.database.blocker.ContentBlockerDatabase
import ai.id.vasperalabs.litebox.core.database.litebox.LiteBoxDatabase
import ai.id.vasperalabs.litebox.core.database.prefs.PrefsDatabase
import ai.id.vasperalabs.litebox.core.network.HttpFetchResult
import ai.id.vasperalabs.litebox.core.network.HttpFetcher
import java.io.File
import java.io.IOException

/** Pairs an in-memory [JdbcSqliteDriver] with its typed SQLDelight database wrapper. */
internal class InMemoryTestDb<T>(
    val driver: JdbcSqliteDriver,
    val db: T,
) : AutoCloseable {
    override fun close() {
        driver.close()
    }
}

internal fun openInMemoryLiteBoxDb(): InMemoryTestDb<LiteBoxDatabase> {
    val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { d ->
        LiteBoxDatabase.Schema.create(d)
        d.execute(null, "PRAGMA foreign_keys = ON", 0)
    }
    return InMemoryTestDb(driver, DatabaseFactory.createLiteBoxDatabase(driver))
}

internal fun openInMemoryPrefsDb(): InMemoryTestDb<PrefsDatabase> {
    val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { d ->
        PrefsDatabase.Schema.create(d)
        d.execute(null, "PRAGMA foreign_keys = ON", 0)
    }
    return InMemoryTestDb(driver, DatabaseFactory.createPrefsDatabase(driver))
}

internal fun openInMemoryBlockerDb(): InMemoryTestDb<ContentBlockerDatabase> {
    val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY).also { d ->
        ContentBlockerDatabase.Schema.create(d)
        d.execute(null, "PRAGMA foreign_keys = ON", 0)
    }
    return InMemoryTestDb(driver, DatabaseFactory.createContentBlockerDatabase(driver))
}

internal data class RecordedFetchCall(
    val url: String,
    val forceNetwork: Boolean,
    val userAgent: String?,
    val maxBytes: Long,
)

internal class TestHttpFetcher(
    private val onDownloadToFile: suspend (String, File, Long) -> Result<Int> = { _, _, _ ->
        Result.failure(UnsupportedOperationException("Unused"))
    },
    private val onFetch: suspend (String, Boolean, String?, Long) -> Result<HttpFetchResult> = { url, _, _, _ ->
        Result.failure(UnsupportedOperationException("offline test: $url"))
    },
) : HttpFetcher {
    val recordedCalls = mutableListOf<RecordedFetchCall>()
    val downloadedUrls = mutableListOf<String>()

    override suspend fun fetchBytes(
        url: String,
        forceNetwork: Boolean,
        userAgent: String?,
        maxBytes: Long,
    ): Result<HttpFetchResult> {
        recordedCalls += RecordedFetchCall(url, forceNetwork, userAgent, maxBytes)
        return onFetch(url, forceNetwork, userAgent, maxBytes)
    }

    override suspend fun downloadToFile(
        url: String,
        targetFile: File,
        maxBytes: Long,
    ): Result<Int> {
        downloadedUrls += url
        return onDownloadToFile(url, targetFile, maxBytes)
    }
}

internal fun assetTestHttpFetcher(
    jsonPayloads: Map<String, String>,
    filePayloads: Map<String, ByteArray>,
): TestHttpFetcher = TestHttpFetcher(
    onFetch = { url, _, _, _ ->
        val payload = jsonPayloads[url]
            ?: return@TestHttpFetcher Result.failure(IOException("Missing mock JSON for $url"))
        Result.success(
            HttpFetchResult(
                statusCode = 200,
                finalUrl = url,
                bodyBytes = payload.toByteArray(Charsets.UTF_8),
                contentType = "application/json",
            ),
        )
    },
    onDownloadToFile = { url, targetFile, _ ->
        val bytes = filePayloads[url]
            ?: return@TestHttpFetcher Result.failure(IOException("Missing mock asset bytes for $url"))
        targetFile.parentFile?.mkdirs()
        targetFile.writeBytes(bytes)
        Result.success(200)
    },
)
