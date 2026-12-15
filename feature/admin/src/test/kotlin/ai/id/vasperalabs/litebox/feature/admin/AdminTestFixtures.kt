package ai.id.vasperalabs.litebox.feature.admin

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import ai.id.vasperalabs.litebox.core.database.DatabaseFactory
import ai.id.vasperalabs.litebox.core.database.blocker.ContentBlockerDatabase
import ai.id.vasperalabs.litebox.core.database.litebox.LiteBoxDatabase
import ai.id.vasperalabs.litebox.core.database.prefs.PrefsDatabase
import ai.id.vasperalabs.litebox.core.model.LiteApp
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.network.HttpFetchResult
import ai.id.vasperalabs.litebox.core.network.HttpFetcher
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
    var onFetch: suspend (String, Boolean, String?, Long) -> Result<HttpFetchResult> = { url, _, _, _ ->
        Result.failure(IOException("Unexpected URL: $url"))
    },
) : HttpFetcher {
    val recordedCalls = mutableListOf<RecordedFetchCall>()
    val recordedMaxBytes = mutableListOf<Long>()

    override suspend fun fetchBytes(
        url: String,
        forceNetwork: Boolean,
        userAgent: String?,
        maxBytes: Long,
    ): Result<HttpFetchResult> {
        recordedCalls += RecordedFetchCall(url, forceNetwork, userAgent, maxBytes)
        recordedMaxBytes += maxBytes
        return onFetch(url, forceNetwork, userAgent, maxBytes)
    }

    override suspend fun downloadToFile(
        url: String,
        targetFile: File,
        maxBytes: Long,
    ): Result<Int> = Result.failure(UnsupportedOperationException("Not used"))
}

internal class FakeSandboxRuntimeGateway : SandboxRuntimeGateway {
    var activeSnapshot = ActiveSandboxTasksSnapshot()
    var runningProcesses: Map<Sandbox, SandboxProcessInfo> = emptyMap()
    var closeAllBrowserTasksCalls = 0
    val closeSandboxTasksCalls = mutableListOf<Sandbox>()
    val clearStorageCalls = mutableListOf<Sandbox>()
    val stopProcessCalls = mutableListOf<Sandbox>()
    var nextReapReport = SandboxReapReport(emptyList())
    val storageBytesBySandbox = mutableMapOf<Sandbox, Long>()
    val customTasksByProfile = mutableMapOf<String, Int>()
    val clearStorageIds = mutableListOf<SandboxId>()
    var nextClearStorageForIdResult: Result<Unit>? = null

    override suspend fun snapshotActiveTasks(): ActiveSandboxTasksSnapshot = activeSnapshot

    override suspend fun snapshotRuntimeState(): SandboxRuntimeSnapshot = SandboxRuntimeSnapshot(
        tasks = activeSnapshot,
        runningProcesses = runningProcesses,
    )

    override suspend fun closeAllBrowserTasks(): Int {
        closeAllBrowserTasksCalls++
        val closed = activeSnapshot.totalBrowserTasks
        activeSnapshot = ActiveSandboxTasksSnapshot()
        return closed
    }

    override suspend fun closeSandboxTasks(sandbox: Sandbox): Int {
        closeSandboxTasksCalls += sandbox
        val closed = activeSnapshot.countsBySandbox[sandbox] ?: 0
        val updatedCounts = activeSnapshot.countsBySandbox.toMutableMap().apply { remove(sandbox) }
        activeSnapshot = ActiveSandboxTasksSnapshot(
            totalBrowserTasks = updatedCounts.values.sum(),
            countsBySandbox = updatedCounts,
        )
        return closed
    }

    override suspend fun computeStorageBytes(sandbox: Sandbox): Long =
        storageBytesBySandbox[sandbox] ?: 0L

    override suspend fun clearSandboxStorage(sandbox: Sandbox): Result<Unit> {
        clearStorageCalls += sandbox
        storageBytesBySandbox[sandbox] = 0L
        runningProcesses = runningProcesses.toMutableMap().apply { remove(sandbox) }
        closeSandboxTasks(sandbox)
        return Result.success(Unit)
    }

    override suspend fun stopSandboxProcess(sandbox: Sandbox): Result<Boolean> {
        stopProcessCalls += sandbox
        val removed = runningProcesses.containsKey(sandbox)
        runningProcesses = runningProcesses.toMutableMap().apply { remove(sandbox) }
        return Result.success(removed)
    }

    override suspend fun reapIdleSandboxProcesses(): Result<SandboxReapReport> {
        val report = nextReapReport
        if (report.reapedSandboxes.isNotEmpty()) {
            val mutable = runningProcesses.toMutableMap()
            report.reapedSandboxes.forEach { mutable.remove(it) }
            runningProcesses = mutable
        }
        return Result.success(report)
    }

    override suspend fun snapshotCustomProfileTasks(profileId: String): Int =
        customTasksByProfile[profileId] ?: 0

    override suspend fun clearSandboxStorageForId(sandboxId: SandboxId): Result<Unit> {
        clearStorageIds += sandboxId
        nextClearStorageForIdResult?.let { forced ->
            nextClearStorageForIdResult = null
            return forced
        }
        return when (sandboxId) {
            is SandboxId.BuiltIn -> clearSandboxStorage(sandboxId.sandbox)
            is SandboxId.CustomProfile -> {
                customTasksByProfile.remove(sandboxId.profileId)
                Result.success(Unit)
            }
        }
    }
}

internal class FakeShortcutPinGateway(
    var nextOutcome: PinShortcutOutcome = PinShortcutOutcome.REQUESTED,
    var onRequest: (suspend (LiteApp) -> PinShortcutOutcome)? = null,
) : ShortcutPinGateway {
    val requestedApps = mutableListOf<LiteApp>()

    override suspend fun requestPinShortcut(liteApp: LiteApp): PinShortcutOutcome {
        requestedApps += liteApp
        return onRequest?.invoke(liteApp) ?: nextOutcome
    }
}

internal class FakeBiometricCapabilityGateway : BiometricCapabilityGateway {
    var canAuthenticate: Boolean = true
    var multiProfileSupported: Boolean = true

    override fun canAuthenticateWithBiometricOrDeviceCredential(): Boolean = canAuthenticate
    override fun isMultiProfileSupported(): Boolean = multiProfileSupported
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

    fun drainLifoUntilIdle(advance: () -> Unit) {
        do {
            while (held.isNotEmpty()) {
                val (ctx, block) = held.removeLast()
                delegate.dispatch(ctx, block)
            }
            advance()
        } while (held.isNotEmpty())
    }
}

internal class PauseableIoDispatcher(
    private val delegate: CoroutineDispatcher,
) : CoroutineDispatcher() {
    var paused: Boolean = false
    var holdNextDispatches: Int = 0
    private val held = ArrayDeque<Pair<CoroutineContext, Runnable>>()

    override fun dispatch(context: CoroutineContext, block: Runnable) {
        if (paused) {
            held.addLast(context to block)
        } else if (holdNextDispatches > 0) {
            holdNextDispatches--
            held.addLast(context to block)
        } else {
            delegate.dispatch(context, block)
        }
    }

    fun flushAll() {
        while (held.isNotEmpty()) {
            val (ctx, block) = held.removeFirst()
            delegate.dispatch(ctx, block)
        }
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
