package ai.id.vasperalabs.litebox.feature.browser

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import ai.id.vasperalabs.litebox.core.database.DatabaseFactory
import ai.id.vasperalabs.litebox.core.database.blocker.ContentBlockerDatabase
import ai.id.vasperalabs.litebox.core.database.litebox.LiteBoxDatabase
import ai.id.vasperalabs.litebox.core.database.prefs.PrefsDatabase
import ai.id.vasperalabs.litebox.core.network.HttpFetchResult
import ai.id.vasperalabs.litebox.core.network.HttpFetcher
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import java.io.File
import java.io.IOException
import kotlin.coroutines.CoroutineContext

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

@OptIn(ExperimentalCoroutinesApi::class)
internal fun <E> TestScope.collectFlow(
    flow: Flow<E>,
    target: MutableList<E>,
): Job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
    flow.collect { target += it }
}

internal data class RecordedFetchCall(
    val url: String,
    val forceNetwork: Boolean,
    val userAgent: String?,
    val maxBytes: Long,
)

internal class TestHttpFetcher(
    private val onFetch: (suspend (String, Boolean, String?, Long) -> Result<HttpFetchResult>)? = null,
) : HttpFetcher {
    val recordedCalls = mutableListOf<RecordedFetchCall>()
    val bytesResponses = mutableMapOf<String, HttpFetchResult>()
    val responses = mutableMapOf<String, Result<HttpFetchResult>>()
    val gates = mutableMapOf<String, CompletableDeferred<Unit>>()
    var fetchCallCount: Int = 0

    override suspend fun fetchBytes(
        url: String,
        forceNetwork: Boolean,
        userAgent: String?,
        maxBytes: Long,
    ): Result<HttpFetchResult> {
        fetchCallCount++
        recordedCalls += RecordedFetchCall(url, forceNetwork, userAgent, maxBytes)
        gates[url]?.await()
        onFetch?.let { return it(url, forceNetwork, userAgent, maxBytes) }
        responses[url]?.let { return it }
        bytesResponses[url]?.let { return Result.success(it) }
        return Result.failure(IOException("Missing fake response for $url"))
    }

    override suspend fun downloadToFile(
        url: String,
        targetFile: File,
        maxBytes: Long,
    ): Result<Int> = Result.failure(UnsupportedOperationException("Not used"))
}

internal class OutOfOrderIoDispatcher(
    private val delegate: CoroutineDispatcher,
) : CoroutineDispatcher() {
    var reverseQueuedBlocks: Boolean = false
    private val held = ArrayDeque<Pair<CoroutineContext, Runnable>>()

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        if (!reverseQueuedBlocks) {
            delegate.dispatch(context, block)
            return
        }
        held.addLast(context to block)
    }

    fun flushLifo() {
        while (held.isNotEmpty()) {
            val (ctx, block) = held.removeLast()
            delegate.dispatch(ctx, block)
        }
    }

    fun drainLifoUntilIdle(advance: () -> Unit) {
        do {
            flushLifo()
            advance()
        } while (held.isNotEmpty())
    }
}

internal val SAMPLE_PNG_BYTES: ByteArray = byteArrayOf(
    0x89.toByte(),
    0x50,
    0x4E,
    0x47,
    0x0D,
    0x0A,
    0x1A,
    0x0A,
    0x00,
    0x00,
    0x00,
    0x0D,
)

internal val SAMPLE_PNG_BYTES_ALT: ByteArray = byteArrayOf(
    0x89.toByte(),
    0x50,
    0x4E,
    0x47,
    0x0D,
    0x0A,
    0x1A,
    0x0A,
    0x00,
    0x00,
    0x00,
    0x0E,
)
