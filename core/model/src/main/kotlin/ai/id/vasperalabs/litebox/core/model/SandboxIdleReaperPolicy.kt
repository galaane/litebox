package ai.id.vasperalabs.litebox.core.model

/** Snapshot of a currently running sandbox process evaluated for idle/LRU reaping. */
data class SandboxReapCandidate(
    val sandbox: Sandbox,
    val pid: Int,
    val isForeground: Boolean,
    val lastActiveMs: Long?,
    val hasActiveDownload: Boolean = false,
)

/** Governance bounds and user-configured limits for colored sandbox process reaping. */
data class SandboxReaperConfig(
    val maxConcurrentProcesses: Int = DEFAULT_MAX_CONCURRENT_PROCESSES,
    val idleTimeoutMinutes: Int = DEFAULT_IDLE_TIMEOUT_MINUTES,
) {
    /** Supported limits and normalization helpers for [SandboxReaperConfig]. */
    companion object {
        const val UNLIMITED_CONCURRENT_PROCESSES: Int = 0
        const val MIN_CONCURRENT_PROCESSES: Int = 2
        const val MAX_CONCURRENT_PROCESSES_CAP: Int = 10
        const val DEFAULT_MAX_CONCURRENT_PROCESSES: Int = 4
        val VALID_MAX_CONCURRENT_PROCESSES: List<Int> = listOf(0, 2, 3, 4, 6, 8, 10)

        const val IDLE_TIMEOUT_DISABLED: Int = 0
        const val MIN_IDLE_TIMEOUT_MINUTES: Int = 5
        const val MAX_IDLE_TIMEOUT_MINUTES: Int = 1_440
        const val DEFAULT_IDLE_TIMEOUT_MINUTES: Int = 30
        val VALID_IDLE_TIMEOUT_MINUTES: List<Int> = listOf(0, 15, 30, 60, 120)

        /** Normalizes a raw concurrent process cap, keeping `<= 0` as unlimited or clamping to `[2, 10]`. */
        fun normalizeMaxConcurrentProcesses(raw: Int): Int = when {
            raw <= 0 -> UNLIMITED_CONCURRENT_PROCESSES
            else -> raw.coerceIn(MIN_CONCURRENT_PROCESSES, MAX_CONCURRENT_PROCESSES_CAP)
        }

        /** Normalizes a raw idle timeout in minutes, keeping `<= 0` as disabled or clamping to `[5, 1440]`. */
        fun normalizeIdleTimeoutMinutes(raw: Int): Int = when {
            raw <= 0 -> IDLE_TIMEOUT_DISABLED
            else -> raw.coerceIn(MIN_IDLE_TIMEOUT_MINUTES, MAX_IDLE_TIMEOUT_MINUTES)
        }
    }
}

/** Reason a background colored sandbox process was selected for termination. */
enum class SandboxReapReason {
    IDLE_TIMEOUT,
    MAX_PROCESS_CAP,
    MEMORY_PRESSURE,
    MANUAL_REAP,
}

/** Target colored sandbox process selected by [SandboxIdleReaperPolicy] for termination. */
data class SandboxReapTarget(
    val sandbox: Sandbox,
    val pid: Int,
    val reason: SandboxReapReason,
)

/** Event context driving a [SandboxIdleReaperPolicy.selectReapTargets] pass. */
sealed interface SandboxReapTrigger {
    data object PeriodicOrResume : SandboxReapTrigger
    data class BeforeSandboxLaunch(val launchingSandbox: Sandbox) : SandboxReapTrigger
    data class MemoryPressure(val critical: Boolean) : SandboxReapTrigger
    data object ManualReapIdle : SandboxReapTrigger
}

/** Pure LRU/timeout selection policy for reaping idle background colored sandbox processes. */
object SandboxIdleReaperPolicy {
    private const val MILLIS_PER_MINUTE: Long = 60_000L

    /**
     * Selects background colored sandbox processes to reap in deterministic oldest-first order.
     *
     * Never selects [Sandbox.DEFAULT], [Sandbox.INCOGNITO], foreground processes, or the
     * launching sandbox during [SandboxReapTrigger.BeforeSandboxLaunch].
     */
    fun selectReapTargets(
        candidates: List<SandboxReapCandidate>,
        config: SandboxReaperConfig,
        trigger: SandboxReapTrigger,
        nowMs: Long,
    ): List<SandboxReapTarget> {
        val maxCap = SandboxReaperConfig.normalizeMaxConcurrentProcesses(config.maxConcurrentProcesses)
        val idleTimeoutMinutes = SandboxReaperConfig.normalizeIdleTimeoutMinutes(config.idleTimeoutMinutes)

        val totalColored = candidates.count { it.sandbox.colorName != null }
        val isCriticalMemoryPressure = trigger is SandboxReapTrigger.MemoryPressure && trigger.critical
        val eligible = candidates
            .filter { candidate ->
                candidate.sandbox.colorName != null &&
                    !candidate.isForeground &&
                    (isCriticalMemoryPressure || !candidate.hasActiveDownload) &&
                    (trigger !is SandboxReapTrigger.BeforeSandboxLaunch || candidate.sandbox != trigger.launchingSandbox)
            }
            .sortedWith(
                compareBy<SandboxReapCandidate>(
                    { if (isCriticalMemoryPressure) it.hasActiveDownload else false },
                    { it.lastActiveMs ?: 0L },
                    { it.sandbox.ordinal },
                ),
            )

        if (eligible.isEmpty()) return emptyList()

        val targets = mutableListOf<SandboxReapTarget>()
        val remaining = mutableListOf<SandboxReapCandidate>()

        if (trigger !is SandboxReapTrigger.ManualReapIdle && idleTimeoutMinutes > 0) {
            val idleThresholdMs = idleTimeoutMinutes * MILLIS_PER_MINUTE
            for (candidate in eligible) {
                val lastActive = candidate.lastActiveMs
                if (
                    !candidate.hasActiveDownload &&
                    lastActive != null &&
                    nowMs >= lastActive &&
                    (nowMs - lastActive) >= idleThresholdMs
                ) {
                    targets += SandboxReapTarget(
                        sandbox = candidate.sandbox,
                        pid = candidate.pid,
                        reason = SandboxReapReason.IDLE_TIMEOUT,
                    )
                } else {
                    remaining += candidate
                }
            }
        } else {
            remaining += eligible
        }

        val iterator = remaining.iterator()
        when (trigger) {
            SandboxReapTrigger.PeriodicOrResume -> {
                evictOverCap(
                    remainingCount = totalColored - targets.size,
                    cap = maxCap,
                    reason = SandboxReapReason.MAX_PROCESS_CAP,
                    iterator = iterator,
                    targets = targets,
                )
            }

            is SandboxReapTrigger.BeforeSandboxLaunch -> {
                val extraSlot = if (
                    trigger.launchingSandbox.colorName != null &&
                    candidates.none { it.sandbox == trigger.launchingSandbox }
                ) {
                    1
                } else {
                    0
                }
                evictOverCap(
                    remainingCount = (totalColored - targets.size) + extraSlot,
                    cap = maxCap,
                    reason = SandboxReapReason.MAX_PROCESS_CAP,
                    iterator = iterator,
                    targets = targets,
                )
            }

            is SandboxReapTrigger.MemoryPressure -> {
                val cap = if (trigger.critical) 1 else maxCap
                evictOverCap(
                    remainingCount = totalColored - targets.size,
                    cap = cap,
                    reason = SandboxReapReason.MEMORY_PRESSURE,
                    iterator = iterator,
                    targets = targets,
                )
            }

            SandboxReapTrigger.ManualReapIdle -> {
                while (iterator.hasNext()) {
                    val candidate = iterator.next()
                    targets += SandboxReapTarget(
                        sandbox = candidate.sandbox,
                        pid = candidate.pid,
                        reason = SandboxReapReason.MANUAL_REAP,
                    )
                }
            }
        }

        return targets
    }

    private fun evictOverCap(
        remainingCount: Int,
        cap: Int,
        reason: SandboxReapReason,
        iterator: Iterator<SandboxReapCandidate>,
        targets: MutableList<SandboxReapTarget>,
    ) {
        if (cap <= 0) return
        var count = remainingCount
        while (count > cap && iterator.hasNext()) {
            val candidate = iterator.next()
            targets += SandboxReapTarget(
                sandbox = candidate.sandbox,
                pid = candidate.pid,
                reason = reason,
            )
            count--
        }
    }
}
