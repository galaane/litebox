package ai.id.vasperalabs.litebox.routing

import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.webview.ActiveDownloadLeaseRegistry
import ai.id.vasperalabs.litebox.core.webview.NoOpActiveDownloadLeaseRegistry
import java.io.File
import java.io.IOException
import java.nio.channels.FileChannel
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.nio.file.Files
import java.nio.file.StandardOpenOption
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * Cross-process active-download lease tracker backed by fixed `filesDir/download_locks/<sandbox>.lock`
 * `FileChannel` advisory locks and per-sandbox in-process reference counting.
 *
 * Lock files are never unlinked on release to avoid POSIX open-vs-unlink inode races, and an
 * in-process `ReentrantLock` + refcount prevents same-JVM `OverlappingFileLockException`.
 */
class SandboxActiveDownloadTracker internal constructor(
    private val locksDir: File,
    private val tryLockOp: (FileChannel) -> FileLock?,
) {
    constructor(locksDir: File) : this(
        locksDir = locksDir,
        tryLockOp = { channel -> channel.tryLock() },
    )

    private class SandboxLockState {
        val mutex = ReentrantLock()
        var refCount: Int = 0
        var channel: FileChannel? = null
        var fileLock: FileLock? = null
    }

    private val states = ConcurrentHashMap<Sandbox, SandboxLockState>()

    /** Returns an [ActiveDownloadLeaseRegistry] scoped to [sandbox] (`NoOp` for non-colored sandboxes). */
    fun registryFor(sandbox: Sandbox): ActiveDownloadLeaseRegistry {
        if (sandbox.colorName == null) return NoOpActiveDownloadLeaseRegistry
        return object : ActiveDownloadLeaseRegistry {
            override fun acquireLease(): AutoCloseable = acquireLease(sandbox)
        }
    }

    /** Acquires an active-download lease for [sandbox]; the returned handle must be closed in `finally`. */
    fun acquireLease(sandbox: Sandbox): AutoCloseable {
        val state = stateFor(sandbox)
        state.mutex.withLock {
            state.refCount++
            if (state.refCount == 1) {
                openAndAcquireOsLockLocked(sandbox, state)
            }
        }
        val released = AtomicBoolean(false)
        return AutoCloseable {
            if (!released.compareAndSet(false, true)) return@AutoCloseable
            state.mutex.withLock {
                if (state.refCount > 0) {
                    state.refCount--
                }
                if (state.refCount == 0) {
                    try {
                        state.fileLock?.release()
                    } catch (_: Throwable) {
                    }
                    state.fileLock = null
                    try {
                        state.channel?.close()
                    } catch (_: Throwable) {
                    }
                    state.channel = null
                }
            }
        }
    }

    /**
     * Returns `true` when [sandbox] holds an active in-process download lease or another process
     * holds an OS file lock on its fixed lock file; fails safe to `false` on I/O errors.
     */
    fun hasActiveDownload(sandbox: Sandbox): Boolean {
        val state = stateFor(sandbox)
        state.mutex.withLock {
            if (state.refCount > 0) return true
            val lockFile = lockFileFor(sandbox)
            if (
                Files.isSymbolicLink(locksDir.toPath()) ||
                Files.isSymbolicLink(lockFile.toPath()) ||
                !lockFile.isFile
            ) {
                return false
            }
            return try {
                FileChannel.open(
                    lockFile.toPath(),
                    StandardOpenOption.READ,
                    StandardOpenOption.WRITE,
                ).use { channel ->
                    val lock = tryLockOp(channel) ?: return true
                    try {
                        lock.release()
                    } catch (_: Throwable) {
                    }
                    false
                }
            } catch (_: OverlappingFileLockException) {
                true
            } catch (_: IOException) {
                false
            } catch (_: SecurityException) {
                false
            }
        }
    }

    private fun openAndAcquireOsLockLocked(sandbox: Sandbox, state: SandboxLockState) {
        try {
            if (Files.isSymbolicLink(locksDir.toPath())) return
            if (!locksDir.exists() && !locksDir.mkdirs()) return
            if (!locksDir.isDirectory || Files.isSymbolicLink(locksDir.toPath())) return
            val lockFile = lockFileFor(sandbox)
            if (Files.isSymbolicLink(lockFile.toPath())) return
            val channel = FileChannel.open(
                lockFile.toPath(),
                StandardOpenOption.CREATE,
                StandardOpenOption.READ,
                StandardOpenOption.WRITE,
            )
            var acquired = false
            try {
                val lock = tryLockOp(channel)
                if (lock != null) {
                    state.channel = channel
                    state.fileLock = lock
                    acquired = true
                }
            } finally {
                if (!acquired) {
                    try {
                        channel.close()
                    } catch (_: Throwable) {
                    }
                }
            }
        } catch (_: OverlappingFileLockException) {
            // In-process refCount > 0 still tracks active downloads cleanly.
        } catch (_: IOException) {
            // Fail safe while keeping in-process refCount active.
        } catch (_: SecurityException) {
            // Fail safe while keeping in-process refCount active.
        }
    }

    private fun stateFor(sandbox: Sandbox): SandboxLockState =
        states.computeIfAbsent(sandbox) { SandboxLockState() }

    private fun lockFileFor(sandbox: Sandbox): File {
        val key = sandbox.suffix.ifEmpty { DEFAULT_LOCK_KEY }
        return File(locksDir, "$key.lock")
    }

    companion object {
        internal const val DOWNLOAD_LOCKS_DIR_NAME: String = "download_locks"
        private const val DEFAULT_LOCK_KEY: String = "default"
    }
}
