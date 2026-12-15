package ai.id.vasperalabs.litebox.routing

import android.app.ActivityManager
import android.content.Context
import android.os.Process
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.feature.admin.SandboxProcessInfo
import kotlinx.coroutines.delay
import java.io.File

/** Outcome of surgically terminating an isolated sandbox process (`:incognito` or `:sandbox.<color>`). */
sealed interface ProcessTerminationResult {
    data object NotRunning : ProcessTerminationResult
    data class Terminated(val pids: List<Int>) : ProcessTerminationResult
    data class TimedOut(val remainingPids: List<Int>) : ProcessTerminationResult
}

/** Inspects live same-UID LiteBox processes and surgically terminates isolated sandbox PIDs. */
class SandboxProcessController internal constructor(
    private val packageName: String,
    private val myUidProvider: () -> Int,
    private val myPidProvider: () -> Int,
    private val runningProcessesProvider: () -> List<RunningProcessRecord>,
    private val readProcStatusFn: (pid: Int) -> String?,
    private val pssKbFallbackFn: (pid: Int) -> Int?,
    private val closeSandboxTasksFn: (Sandbox) -> Int,
    private val killPidFn: (pid: Int) -> Unit,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val delayFn: suspend (Long) -> Unit = { durationMs -> delay(durationMs) },
) {
    constructor(context: Context) : this(
        packageName = (context.applicationContext ?: context).packageName,
        myUidProvider = Process::myUid,
        myPidProvider = Process::myPid,
        runningProcessesProvider = { readRunningProcesses(context.applicationContext ?: context) },
        readProcStatusFn = ::readProcStatusFile,
        pssKbFallbackFn = { pid -> readPssKbFallback(context.applicationContext ?: context, pid) },
        closeSandboxTasksFn = { sandbox -> closeTasksForSandbox(context.applicationContext ?: context, sandbox) },
        killPidFn = Process::killProcess,
    )

    internal data class RunningProcessRecord(
        val pid: Int,
        val uid: Int,
        val processName: String?,
        val importance: Int,
    )

    /** Returns a snapshot of running LiteBox sandbox processes keyed by [Sandbox], strictly filtered to `myUid`. */
    fun snapshotRunningProcesses(): Map<Sandbox, SandboxProcessInfo> {
        val myUid = myUidProvider()
        val result = LinkedHashMap<Sandbox, SandboxProcessInfo>()
        for (entry in runningProcessesProvider()) {
            if (entry.uid != myUid) continue
            val sandbox = sandboxForProcessName(entry.processName, packageName) ?: continue
            val isForeground = entry.importance <= ActivityManager.RunningAppProcessInfo.IMPORTANCE_VISIBLE
            val rssBytes = readProcessRssBytes(entry.pid)
            val existing = result[sandbox]
            if (existing == null || (isForeground && !existing.isForeground)) {
                result[sandbox] = SandboxProcessInfo(
                    sandbox = sandbox,
                    pid = entry.pid,
                    isForeground = isForeground,
                    rssBytes = rssBytes,
                )
            }
        }
        return result
    }

    /**
     * Closes tasks for [sandbox] and surgically signals only its matching same-UID non-self PID(s),
     * polling until they exit or [timeoutMs] elapses. Immediately refuses [Sandbox.DEFAULT].
     */
    suspend fun terminateIsolatedSandboxProcess(
        sandbox: Sandbox,
        timeoutMs: Long = DEFAULT_TERMINATION_TIMEOUT_MS,
        pollIntervalMs: Long = DEFAULT_POLL_INTERVAL_MS,
    ): ProcessTerminationResult {
        if (sandbox == Sandbox.DEFAULT) {
            return ProcessTerminationResult.NotRunning
        }

        try {
            closeSandboxTasksFn(sandbox).let { }
        } catch (_: Throwable) {
        }

        val initialPids = findRunningPidsForSandbox(sandbox)
        if (initialPids.isEmpty()) {
            return ProcessTerminationResult.NotRunning
        }

        for (pid in initialPids) {
            try {
                killPidFn(pid)
            } catch (_: Throwable) {
            }
        }

        val boundedTimeoutMs = timeoutMs.coerceAtLeast(0L)
        val boundedPollMs = pollIntervalMs.coerceAtLeast(1L)
        val halfTimeoutMs = boundedTimeoutMs / 2L
        val startMs = clockMs()
        var reSignaled = false

        while (true) {
            val remaining = findRunningPidsForSandbox(sandbox)
            if (remaining.isEmpty()) {
                return ProcessTerminationResult.Terminated(initialPids)
            }
            val elapsed = (clockMs() - startMs).coerceAtLeast(0L)
            if (elapsed >= boundedTimeoutMs) {
                return ProcessTerminationResult.TimedOut(remaining)
            }
            if (!reSignaled && halfTimeoutMs > 0L && elapsed >= halfTimeoutMs) {
                reSignaled = true
                for (pid in remaining) {
                    try {
                killPidFn(pid)
            } catch (_: Throwable) {
            }
                }
            }
            val stepMs = minOf(boundedPollMs, (boundedTimeoutMs - elapsed).coerceAtLeast(1L))
            delayFn(stepMs)
        }
    }

    private fun findRunningPidsForSandbox(sandbox: Sandbox): List<Int> {
        val myUid = myUidProvider()
        val myPid = myPidProvider()
        return runningProcessesProvider()
            .asSequence()
            .filter { entry ->
                entry.uid == myUid &&
                    entry.pid != myPid &&
                    sandboxForProcessName(entry.processName, packageName) == sandbox
            }
            .map { it.pid }
            .distinct()
            .toList()
    }

    private fun readProcessRssBytes(pid: Int): Long? {
        val procRss = runCatching { readProcStatusFn(pid) }
            .getOrNull()
            ?.let(::parseProcStatusVmRssBytes)
        if (procRss != null) return procRss

        return runCatching { pssKbFallbackFn(pid) }
            .getOrNull()
            ?.takeIf { it >= 0 }
            ?.let { it.toLong() * BYTES_PER_KIB }
    }

    companion object {
        const val DEFAULT_TERMINATION_TIMEOUT_MS: Long = 1_500L
        const val DEFAULT_POLL_INTERVAL_MS: Long = 50L
        private const val BYTES_PER_KIB: Long = 1024L
        private val VM_RSS_REGEX = Regex("""^VmRSS:\s+(\d+)\s+kB\s*$""", setOf(RegexOption.MULTILINE, RegexOption.IGNORE_CASE))
        private val COLORED_SANDBOXES_BY_SUFFIX: Map<String, Sandbox> =
            Sandbox.entries.filter { it.colorName != null }.associateBy { it.suffix }

        /** Maps an OS [processName] belonging to [packageName] to its [Sandbox], ignoring `:phoenix` and foreign processes. */
        fun sandboxForProcessName(processName: String?, packageName: String): Sandbox? {
            if (processName.isNullOrBlank() || packageName.isBlank()) return null
            if (processName == packageName) return Sandbox.DEFAULT
            val prefix = "$packageName:"
            if (!processName.startsWith(prefix)) return null
            val suffix = processName.removePrefix(prefix)
            if (suffix == Sandbox.INCOGNITO.suffix) return Sandbox.INCOGNITO
            return COLORED_SANDBOXES_BY_SUFFIX[suffix]
        }

        /** Extracts `VmRSS` in bytes from `/proc/<pid>/status` contents, or `null` if absent or malformed. */
        fun parseProcStatusVmRssBytes(statusText: String): Long? {
            val match = VM_RSS_REGEX.find(statusText) ?: return null
            val kb = match.groupValues[1].toLongOrNull() ?: return null
            if (kb < 0L || kb > Long.MAX_VALUE / BYTES_PER_KIB) return null
            return kb * BYTES_PER_KIB
        }

        private fun readRunningProcesses(appContext: Context): List<RunningProcessRecord> {
            val activityManager = appContext.getSystemService(ActivityManager::class.java) ?: return emptyList()
            return runCatching {
                activityManager.runningAppProcesses.orEmpty().map { info ->
                    RunningProcessRecord(
                        pid = info.pid,
                        uid = info.uid,
                        processName = info.processName,
                        importance = info.importance,
                    )
                }
            }.getOrDefault(emptyList())
        }

        private fun readProcStatusFile(pid: Int): String? {
            if (pid <= 0) return null
            val file = File("/proc/$pid/status")
            if (!file.isFile || !file.canRead()) return null
            return runCatching { file.readText(Charsets.UTF_8) }.getOrNull()
        }

        private fun readPssKbFallback(appContext: Context, pid: Int): Int? {
            if (pid <= 0) return null
            val activityManager = appContext.getSystemService(ActivityManager::class.java) ?: return null
            return runCatching {
                activityManager.getProcessMemoryInfo(intArrayOf(pid))?.firstOrNull()?.totalPss
            }.getOrNull()
        }

        private fun closeTasksForSandbox(appContext: Context, sandbox: Sandbox): Int {
            val activityManager = appContext.getSystemService(ActivityManager::class.java) ?: return 0
            return SandboxActivityMapper.closeSandboxTasks(activityManager, sandbox)
        }
    }
}
