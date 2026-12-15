package ai.id.vasperalabs.litebox.di

import android.os.Looper
import ai.id.vasperalabs.litebox.core.database.BlockListRepository
import ai.id.vasperalabs.litebox.workers.BlockerEngineBridge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.ConcurrentHashMap

/**
 * Coordinates single-flight hydration of the process-local Rust `ContentBlockerEngine` via a shared
 * read-only `mmap` snapshot (`content-blocker.bin`) with automatic `content-blocker.db` fallback.
 *
 * Failed DB or FFI loads leave `hydrated = false` for retry while always completing waiting handles in `finally`.
 */
class ContentBlockerHydrator(
    private val blockListRepository: BlockListRepository,
    private val blockerBridge: BlockerEngineBridge,
    private val scope: CoroutineScope,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val snapshotFile: File? = null,
    private val isMainProcess: Boolean = true,
    private val compileAndWriteSnapshotFn: (suspend (snapshotFile: File, mergedHostsNewlineSeparated: String) -> ULong)? = null,
    private val loadSnapshotFn: (suspend (snapshotFile: File) -> Unit)? = null,
    private val snapshotWriteLock: (suspend (suspend () -> Unit) -> Unit)? = null,
) {
    @Volatile
    private var hydrated: Boolean = false

    @Volatile
    private var loadedSnapshotLastModifiedMs: Long = -1L

    @Volatile
    private var loadedSnapshotLength: Long = -1L

    private val mutex = Mutex()
    private val waiterLock = Any()
    private var currentWaiter: CompletableDeferred<Unit>? = null
    private var activeWaiterUsers: Int = 0

    /** Returns `true` once the process-local Rust blocker engine has completed hydration. */
    fun isHydrated(): Boolean = hydrated

    /** Hydrates the active Rust engine once from `mmap` snapshot or enabled blocklists; retries after failure. */
    suspend fun ensureHydrated(): Result<Unit> = runHydration(forceReload = false)

    /** Atomically pushes pre-merged [mergedHostsNewlineSeparated] into the Rust engine and compiles snapshot if configured. */
    suspend fun markHydratedWithHosts(mergedHostsNewlineSeparated: String) {
        val waiter = acquireWaiter()
        var acquiredMutex = false
        try {
            mutex.withLock {
                acquiredMutex = true
                withContext(ioDispatcher) {
                    writeSnapshotOrReplaceHosts(mergedHostsNewlineSeparated)
                }
                hydrated = true
            }
        } finally {
            releaseWaiter(waiter, finishedAttempt = acquiredMutex)
        }
    }

    /** Forces a fresh `SUBSTR` reload from `content-blocker.db` into the process-local Rust engine and recompiles snapshot if configured. */
    suspend fun reloadFromDatabase(): Result<Unit> = runHydration(forceReload = true)

    /**
     * Checks whether [snapshotFile]'s `(lastModified, length)` changed since last load and re-`mmap`s
     * atomically on [ioDispatcher] if stale, returning `true` only when a fresh snapshot was loaded.
     */
    suspend fun refreshSnapshotIfStale(): Boolean {
        val file = snapshotFile ?: return false
        val loader = loadSnapshotFn ?: return false
        return withContext(ioDispatcher) {
            if (!file.exists() || !file.isFile) return@withContext false
            val currentLastModified = file.lastModified()
            val currentLength = file.length()
            if (hydrated &&
                currentLastModified == loadedSnapshotLastModifiedMs &&
                currentLength == loadedSnapshotLength
            ) {
                return@withContext false
            }
            mutex.withLock {
                if (!file.exists() || !file.isFile) return@withLock false
                val targetLastModified = file.lastModified()
                val targetLength = file.length()
                if (hydrated &&
                    targetLastModified == loadedSnapshotLastModifiedMs &&
                    targetLength == loadedSnapshotLength
                ) {
                    return@withLock false
                }
                try {
                    loader(file)
                    loadedSnapshotLastModifiedMs = targetLastModified
                    loadedSnapshotLength = targetLength
                    hydrated = true
                    true
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    false
                }
            }
        }
    }

    /** Starts an asynchronous single-flight hydration on [scope] when not yet hydrated. */
    fun triggerBackgroundHydration() {
        if (hydrated) return
        val waiter = synchronized(waiterLock) {
            if (hydrated || currentWaiter != null) return
            activeWaiterUsers++
            CompletableDeferred<Unit>().also { currentWaiter = it }
        }
        var launched = false
        try {
            val job = scope.launch(ioDispatcher) {
                try {
                    ensureHydrated()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    // Failure keeps hydrated = false for future retries.
                }
            }
            launched = true
            job.invokeOnCompletion {
                releaseWaiter(waiter, finishedAttempt = true)
            }
        } finally {
            if (!launched) {
                releaseWaiter(waiter, finishedAttempt = true)
            }
        }
    }

    /** Suspends up to [timeoutMs] waiting for an active or newly triggered hydration without cancelling it. */
    internal suspend fun awaitHydrated(timeoutMs: Long = DEFAULT_AWAIT_TIMEOUT_MS) {
        if (hydrated) return
        if (timeoutMs <= 0L) {
            triggerBackgroundHydration()
            return
        }
        val waiter = synchronized(waiterLock) { currentWaiter } ?: run {
            triggerBackgroundHydration()
            synchronized(waiterLock) { currentWaiter }
        }
        if (waiter != null && !hydrated) {
            withTimeoutOrNull(timeoutMs) {
                waiter.await()
            }
        }
    }

    /**
     * Blocks a background caller (such as `shouldInterceptRequest`) up to [timeoutMs] for hydration.
     *
     * Throws [IllegalStateException] immediately if called from Android's Main thread.
     */
    fun awaitHydratedBlocking(
        timeoutMs: Long = DEFAULT_AWAIT_TIMEOUT_MS,
        isMainThread: () -> Boolean = { Looper.getMainLooper()?.let { Looper.myLooper() == it } ?: false },
    ) {
        check(!isMainThread()) { "ContentBlockerHydrator.awaitHydratedBlocking must not be called on Main thread" }
        if (hydrated) return
        if (timeoutMs <= 0L) {
            triggerBackgroundHydration()
            return
        }
        runBlocking {
            awaitHydrated(timeoutMs)
        }
    }

    private suspend fun runHydration(forceReload: Boolean): Result<Unit> {
        if (!forceReload && hydrated) return Result.success(Unit)
        val waiter = acquireWaiter()
        var acquiredMutex = false
        return try {
            mutex.withLock {
                acquiredMutex = true
                if (!forceReload && hydrated) {
                    return@withLock Result.success(Unit)
                }
                if (forceReload) {
                    hydrated = false
                }
                try {
                    withContext(ioDispatcher) {
                        if (!forceReload && tryLoadExistingSnapshotLocked()) {
                            return@withContext
                        }
                        val mergedHosts = blockListRepository.loadMergedEnabledHosts()
                        writeSnapshotOrReplaceHosts(mergedHosts)
                    }
                    hydrated = true
                    Result.success(Unit)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (t: Throwable) {
                    hydrated = false
                    Result.failure(t)
                }
            }
        } finally {
            releaseWaiter(waiter, finishedAttempt = acquiredMutex)
        }
    }

    private suspend fun tryLoadExistingSnapshotLocked(): Boolean {
        val file = snapshotFile ?: return false
        val loader = loadSnapshotFn ?: return false
        if (!file.exists() || !file.isFile) return false
        val targetLastModified = file.lastModified()
        val targetLength = file.length()
        return try {
            loader(file)
            loadedSnapshotLastModifiedMs = targetLastModified
            loadedSnapshotLength = targetLength
            true
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Corrupt or unreadable snapshot falls back to content-blocker.db.
            false
        }
    }

    private suspend fun writeSnapshotOrReplaceHosts(mergedHostsNewlineSeparated: String) {
        val file = snapshotFile
        val compiler = compileAndWriteSnapshotFn
        if (file != null && compiler != null) {
            val compiled = try {
                withSnapshotWriteLock(file) {
                    compiler(file, mergedHostsNewlineSeparated).let { }
                    loadedSnapshotLastModifiedMs = file.lastModified()
                    loadedSnapshotLength = file.length()
                }
                true
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                false
            }
            if (compiled) return
        }
        blockerBridge.replaceBlockedHosts(mergedHostsNewlineSeparated)
        loadedSnapshotLastModifiedMs = -1L
        loadedSnapshotLength = -1L
    }

    private suspend fun withSnapshotWriteLock(
        snapshotFile: File,
        block: suspend () -> Unit,
    ) {
        val customLock = snapshotWriteLock
        if (customLock != null) {
            customLock(block)
            return
        }
        val lockFile = File(snapshotFile.parentFile, "${snapshotFile.name}.lock")
        val lockKey = try {
            lockFile.canonicalPath
        } catch (_: IOException) {
            lockFile.absolutePath
        }
        val inProcessMutex = processSnapshotLocks.computeIfAbsent(lockKey) { Mutex() }
        inProcessMutex.withLock {
            lockFile.parentFile?.mkdirs()
            RandomAccessFile(lockFile, "rw").use { raf ->
                raf.channel.use { channel ->
                    channel.lock().use {
                        block()
                    }
                }
            }
        }
    }

    private fun acquireWaiter(): CompletableDeferred<Unit> = synchronized(waiterLock) {
        activeWaiterUsers++
        currentWaiter ?: CompletableDeferred<Unit>().also { currentWaiter = it }
    }

    private fun releaseWaiter(waiter: CompletableDeferred<Unit>, finishedAttempt: Boolean) {
        val shouldComplete = synchronized(waiterLock) {
            activeWaiterUsers = (activeWaiterUsers - 1).coerceAtLeast(0)
            val isCurrent = currentWaiter === waiter
            if (isCurrent && (finishedAttempt || activeWaiterUsers == 0)) {
                currentWaiter = null
                true
            } else {
                false
            }
        }
        if (shouldComplete) {
            waiter.complete(Unit)
        }
    }

    companion object {
        /** Default bounded subresource wait timeout (`2_000L` ms). */
        const val DEFAULT_AWAIT_TIMEOUT_MS: Long = 2_000L

        private val processSnapshotLocks = ConcurrentHashMap<String, Mutex>()
    }
}
