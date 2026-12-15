package ai.id.vasperalabs.litebox.core.model

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SandboxIdleReaperPolicyTest {
    @Test
    fun normalizeMaxConcurrentProcesses_clampsAndPreservesExpectedBounds() {
        assertEquals(0, SandboxReaperConfig.UNLIMITED_CONCURRENT_PROCESSES)
        assertEquals(2, SandboxReaperConfig.MIN_CONCURRENT_PROCESSES)
        assertEquals(10, SandboxReaperConfig.MAX_CONCURRENT_PROCESSES_CAP)
        assertEquals(4, SandboxReaperConfig.DEFAULT_MAX_CONCURRENT_PROCESSES)
        assertEquals(listOf(0, 2, 3, 4, 6, 8, 10), SandboxReaperConfig.VALID_MAX_CONCURRENT_PROCESSES)

        assertEquals(0, SandboxReaperConfig.normalizeMaxConcurrentProcesses(-5))
        assertEquals(0, SandboxReaperConfig.normalizeMaxConcurrentProcesses(0))
        assertEquals(2, SandboxReaperConfig.normalizeMaxConcurrentProcesses(1))
        for (value in 2..10) {
            assertEquals(value, SandboxReaperConfig.normalizeMaxConcurrentProcesses(value))
        }
        assertEquals(10, SandboxReaperConfig.normalizeMaxConcurrentProcesses(99))
    }

    @Test
    fun normalizeIdleTimeoutMinutes_clampsAndPreservesExpectedBounds() {
        assertEquals(0, SandboxReaperConfig.IDLE_TIMEOUT_DISABLED)
        assertEquals(5, SandboxReaperConfig.MIN_IDLE_TIMEOUT_MINUTES)
        assertEquals(1_440, SandboxReaperConfig.MAX_IDLE_TIMEOUT_MINUTES)
        assertEquals(30, SandboxReaperConfig.DEFAULT_IDLE_TIMEOUT_MINUTES)
        assertEquals(listOf(0, 15, 30, 60, 120), SandboxReaperConfig.VALID_IDLE_TIMEOUT_MINUTES)

        assertEquals(0, SandboxReaperConfig.normalizeIdleTimeoutMinutes(-10))
        assertEquals(0, SandboxReaperConfig.normalizeIdleTimeoutMinutes(0))
        for (value in 1..4) {
            assertEquals(5, SandboxReaperConfig.normalizeIdleTimeoutMinutes(value))
        }
        assertEquals(5, SandboxReaperConfig.normalizeIdleTimeoutMinutes(5))
        assertEquals(30, SandboxReaperConfig.normalizeIdleTimeoutMinutes(30))
        assertEquals(1_440, SandboxReaperConfig.normalizeIdleTimeoutMinutes(1_440))
        assertEquals(1_440, SandboxReaperConfig.normalizeIdleTimeoutMinutes(9_999))
    }

    @Test
    fun defaultAndIncognito_areNeverSelectedUnderAnyTrigger() {
        val candidates = listOf(
            SandboxReapCandidate(Sandbox.DEFAULT, pid = 100, isForeground = false, lastActiveMs = 1L),
            SandboxReapCandidate(Sandbox.INCOGNITO, pid = 101, isForeground = false, lastActiveMs = 1L),
        )
        val config = SandboxReaperConfig(maxConcurrentProcesses = 2, idleTimeoutMinutes = 5)
        val nowMs = 1_000_000_000L
        val triggers = listOf(
            SandboxReapTrigger.PeriodicOrResume,
            SandboxReapTrigger.BeforeSandboxLaunch(Sandbox.RED),
            SandboxReapTrigger.MemoryPressure(critical = false),
            SandboxReapTrigger.MemoryPressure(critical = true),
            SandboxReapTrigger.ManualReapIdle,
        )

        for (trigger in triggers) {
            assertEquals(
                "Expected no reap targets for DEFAULT/INCOGNITO under $trigger",
                emptyList<SandboxReapTarget>(),
                SandboxIdleReaperPolicy.selectReapTargets(candidates, config, trigger, nowMs),
            )
        }
    }

    @Test
    fun foregroundColoredSandboxes_areNeverSelectedUnderAnyTrigger() {
        val candidates = listOf(
            SandboxReapCandidate(Sandbox.RED, pid = 201, isForeground = true, lastActiveMs = 1L),
            SandboxReapCandidate(Sandbox.GREEN, pid = 202, isForeground = true, lastActiveMs = 2L),
            SandboxReapCandidate(Sandbox.BLUE, pid = 203, isForeground = true, lastActiveMs = 3L),
        )
        val config = SandboxReaperConfig(maxConcurrentProcesses = 2, idleTimeoutMinutes = 5)
        val nowMs = 1_000_000_000L
        val triggers = listOf(
            SandboxReapTrigger.PeriodicOrResume,
            SandboxReapTrigger.BeforeSandboxLaunch(Sandbox.PURPLE),
            SandboxReapTrigger.MemoryPressure(critical = false),
            SandboxReapTrigger.MemoryPressure(critical = true),
            SandboxReapTrigger.ManualReapIdle,
        )

        for (trigger in triggers) {
            assertEquals(
                "Expected no reap targets for foreground sandboxes under $trigger",
                emptyList<SandboxReapTarget>(),
                SandboxIdleReaperPolicy.selectReapTargets(candidates, config, trigger, nowMs),
            )
        }
    }

    @Test
    fun periodicOrResume_appliesIdleTimeoutSkippingNullLastActive_thenEvictsOldestOverCap() {
        val nowMs = 10_000_000L
        val timeoutMs = 30 * 60_000L
        val candidates = listOf(
            // Timed out (exactly at threshold)
            SandboxReapCandidate(Sandbox.YELLOW, pid = 10, isForeground = false, lastActiveMs = nowMs - timeoutMs),
            // Null lastActiveMs: skipped by timeout pass, but oldest (0L) for cap pass
            SandboxReapCandidate(Sandbox.PURPLE, pid = 11, isForeground = false, lastActiveMs = null),
            SandboxReapCandidate(Sandbox.BLUE, pid = 12, isForeground = false, lastActiveMs = null),
            // Fresh background processes (tie on lastActiveMs -> ordinal order: RED < GREEN)
            SandboxReapCandidate(Sandbox.GREEN, pid = 13, isForeground = false, lastActiveMs = nowMs - 1_000L),
            SandboxReapCandidate(Sandbox.RED, pid = 14, isForeground = false, lastActiveMs = nowMs - 1_000L),
            // Non-colored processes should never be counted or reaped
            SandboxReapCandidate(Sandbox.DEFAULT, pid = 15, isForeground = false, lastActiveMs = 1L),
            SandboxReapCandidate(Sandbox.INCOGNITO, pid = 16, isForeground = false, lastActiveMs = 1L),
        )
        val config = SandboxReaperConfig(maxConcurrentProcesses = 2, idleTimeoutMinutes = 30)

        val targets = SandboxIdleReaperPolicy.selectReapTargets(
            candidates = candidates,
            config = config,
            trigger = SandboxReapTrigger.PeriodicOrResume,
            nowMs = nowMs,
        )

        // Total colored = 5 (YELLOW, PURPLE, BLUE, GREEN, RED).
        // Timeout pass reaps YELLOW -> 4 remaining.
        // Cap pass (max = 2) evicts 2 oldest remaining: BLUE (ordinal 4) then PURPLE (ordinal 5)?
        // Wait: in Sandbox enum, RED(2), GREEN(3), BLUE(4), PURPLE(5), YELLOW(6).
        // So between BLUE(null -> 0L) and PURPLE(null -> 0L), BLUE has smaller ordinal (4 < 5).
        assertEquals(
            listOf(
                SandboxReapTarget(Sandbox.YELLOW, pid = 10, reason = SandboxReapReason.IDLE_TIMEOUT),
                SandboxReapTarget(Sandbox.BLUE, pid = 12, reason = SandboxReapReason.MAX_PROCESS_CAP),
                SandboxReapTarget(Sandbox.PURPLE, pid = 11, reason = SandboxReapReason.MAX_PROCESS_CAP),
            ),
            targets,
        )
    }

    @Test
    fun periodicOrResume_respectsDisabledTimeoutAndUnlimitedCapAndClockSkew() {
        val nowMs = 5_000_000L
        val candidates = listOf(
            SandboxReapCandidate(Sandbox.RED, pid = 1, isForeground = false, lastActiveMs = nowMs + 60_000L),
            SandboxReapCandidate(Sandbox.GREEN, pid = 2, isForeground = false, lastActiveMs = 1L),
            SandboxReapCandidate(Sandbox.BLUE, pid = 3, isForeground = false, lastActiveMs = null),
        )

        // Disabled timeout (0) and unlimited cap (0) -> reaps nothing
        val unlimited = SandboxIdleReaperPolicy.selectReapTargets(
            candidates = candidates,
            config = SandboxReaperConfig(maxConcurrentProcesses = 0, idleTimeoutMinutes = 0),
            trigger = SandboxReapTrigger.PeriodicOrResume,
            nowMs = nowMs,
        )
        assertTrue(unlimited.isEmpty())

        // Timeout enabled, unlimited cap -> only GREEN timed out; RED has future timestamp (clock skew) so skipped
        val timeoutOnly = SandboxIdleReaperPolicy.selectReapTargets(
            candidates = candidates,
            config = SandboxReaperConfig(maxConcurrentProcesses = 0, idleTimeoutMinutes = 5),
            trigger = SandboxReapTrigger.PeriodicOrResume,
            nowMs = nowMs,
        )
        assertEquals(
            listOf(SandboxReapTarget(Sandbox.GREEN, pid = 2, reason = SandboxReapReason.IDLE_TIMEOUT)),
            timeoutOnly,
        )
    }

    @Test
    fun beforeSandboxLaunch_coloredNotRunning_excludesTargetAndReservesSlot() {
        val nowMs = 10_000_000L
        val candidates = listOf(
            SandboxReapCandidate(Sandbox.GREEN, pid = 21, isForeground = false, lastActiveMs = nowMs - 10_000L),
            SandboxReapCandidate(Sandbox.BLUE, pid = 22, isForeground = false, lastActiveMs = nowMs - 5_000L),
        )
        val config = SandboxReaperConfig(maxConcurrentProcesses = 2, idleTimeoutMinutes = 30)

        // RED is not yet running: projectedColored = 2 + 1 = 3 > 2 -> evicts oldest (GREEN)
        val targets = SandboxIdleReaperPolicy.selectReapTargets(
            candidates = candidates,
            config = config,
            trigger = SandboxReapTrigger.BeforeSandboxLaunch(Sandbox.RED),
            nowMs = nowMs,
        )
        assertEquals(
            listOf(SandboxReapTarget(Sandbox.GREEN, pid = 21, reason = SandboxReapReason.MAX_PROCESS_CAP)),
            targets,
        )
    }

    @Test
    fun beforeSandboxLaunch_coloredAlreadyRunning_excludesTargetAndDoesNotAddExtraSlot() {
        val nowMs = 10_000_000L
        val candidates = listOf(
            // RED is already running and very old, yet must NEVER be reaped when launching RED
            SandboxReapCandidate(Sandbox.RED, pid = 31, isForeground = false, lastActiveMs = 1L),
            SandboxReapCandidate(Sandbox.GREEN, pid = 32, isForeground = false, lastActiveMs = nowMs - 10_000L),
        )
        val config = SandboxReaperConfig(maxConcurrentProcesses = 2, idleTimeoutMinutes = 30)

        // RED is already running: projectedColored = 2 + 0 = 2 <= 2 -> nothing reaped
        val targets = SandboxIdleReaperPolicy.selectReapTargets(
            candidates = candidates,
            config = config,
            trigger = SandboxReapTrigger.BeforeSandboxLaunch(Sandbox.RED),
            nowMs = nowMs,
        )
        assertEquals(emptyList<SandboxReapTarget>(), targets)
    }

    @Test
    fun beforeSandboxLaunch_defaultOrIncognito_runsPeriodicCleanupWithoutReservingColoredSlot() {
        val nowMs = 10_000_000L
        val candidates = listOf(
            SandboxReapCandidate(Sandbox.RED, pid = 41, isForeground = false, lastActiveMs = nowMs - 10_000L),
            SandboxReapCandidate(Sandbox.GREEN, pid = 42, isForeground = false, lastActiveMs = nowMs - 5_000L),
        )
        val config = SandboxReaperConfig(maxConcurrentProcesses = 2, idleTimeoutMinutes = 30)

        assertEquals(
            emptyList<SandboxReapTarget>(),
            SandboxIdleReaperPolicy.selectReapTargets(
                candidates = candidates,
                config = config,
                trigger = SandboxReapTrigger.BeforeSandboxLaunch(Sandbox.INCOGNITO),
                nowMs = nowMs,
            ),
        )
        assertEquals(
            emptyList<SandboxReapTarget>(),
            SandboxIdleReaperPolicy.selectReapTargets(
                candidates = candidates,
                config = config,
                trigger = SandboxReapTrigger.BeforeSandboxLaunch(Sandbox.DEFAULT),
                nowMs = nowMs,
            ),
        )
    }

    @Test
    fun memoryPressure_nonCriticalAppliesTimeoutAndCap_criticalKeepsAtMostOneBackground() {
        val nowMs = 10_000_000L
        val candidates = listOf(
            SandboxReapCandidate(Sandbox.RED, pid = 51, isForeground = false, lastActiveMs = 1L), // timed out
            SandboxReapCandidate(Sandbox.GREEN, pid = 52, isForeground = false, lastActiveMs = nowMs - 3_000L),
            SandboxReapCandidate(Sandbox.BLUE, pid = 53, isForeground = false, lastActiveMs = nowMs - 2_000L),
            SandboxReapCandidate(Sandbox.PURPLE, pid = 54, isForeground = false, lastActiveMs = nowMs - 1_000L),
        )
        val config = SandboxReaperConfig(maxConcurrentProcesses = 2, idleTimeoutMinutes = 30)

        val nonCritical = SandboxIdleReaperPolicy.selectReapTargets(
            candidates = candidates,
            config = config,
            trigger = SandboxReapTrigger.MemoryPressure(critical = false),
            nowMs = nowMs,
        )
        assertEquals(
            listOf(
                SandboxReapTarget(Sandbox.RED, pid = 51, reason = SandboxReapReason.IDLE_TIMEOUT),
                SandboxReapTarget(Sandbox.GREEN, pid = 52, reason = SandboxReapReason.MEMORY_PRESSURE),
            ),
            nonCritical,
        )

        val critical = SandboxIdleReaperPolicy.selectReapTargets(
            candidates = candidates,
            config = SandboxReaperConfig(maxConcurrentProcesses = 0, idleTimeoutMinutes = 30),
            trigger = SandboxReapTrigger.MemoryPressure(critical = true),
            nowMs = nowMs,
        )
        // RED timed out, GREEN and BLUE evicted under MEMORY_PRESSURE, most recent PURPLE kept
        assertEquals(
            listOf(
                SandboxReapTarget(Sandbox.RED, pid = 51, reason = SandboxReapReason.IDLE_TIMEOUT),
                SandboxReapTarget(Sandbox.GREEN, pid = 52, reason = SandboxReapReason.MEMORY_PRESSURE),
                SandboxReapTarget(Sandbox.BLUE, pid = 53, reason = SandboxReapReason.MEMORY_PRESSURE),
            ),
            critical,
        )

        // Foreground colored processes stay intact during critical memory pressure
        val withForeground = listOf(
            SandboxReapCandidate(Sandbox.YELLOW, pid = 60, isForeground = true, lastActiveMs = 1L),
            SandboxReapCandidate(Sandbox.GREEN, pid = 61, isForeground = false, lastActiveMs = nowMs - 2_000L),
            SandboxReapCandidate(Sandbox.BLUE, pid = 62, isForeground = false, lastActiveMs = nowMs - 1_000L),
        )
        val criticalWithFg = SandboxIdleReaperPolicy.selectReapTargets(
            candidates = withForeground,
            config = SandboxReaperConfig(maxConcurrentProcesses = 10, idleTimeoutMinutes = 0),
            trigger = SandboxReapTrigger.MemoryPressure(critical = true),
            nowMs = nowMs,
        )
        // totalColored = 3, keepCount = 1 -> both background GREEN & BLUE evicted, foreground YELLOW stays intact
        assertEquals(
            listOf(
                SandboxReapTarget(Sandbox.GREEN, pid = 61, reason = SandboxReapReason.MEMORY_PRESSURE),
                SandboxReapTarget(Sandbox.BLUE, pid = 62, reason = SandboxReapReason.MEMORY_PRESSURE),
            ),
            criticalWithFg,
        )
    }

    @Test
    fun manualReapIdle_reapsAllNonForegroundColoredIgnoringDisabledTimeoutAndCap() {
        val nowMs = 10_000_000L
        val candidates = listOf(
            SandboxReapCandidate(Sandbox.DEFAULT, pid = 70, isForeground = false, lastActiveMs = 1L),
            SandboxReapCandidate(Sandbox.INCOGNITO, pid = 71, isForeground = false, lastActiveMs = 1L),
            SandboxReapCandidate(Sandbox.RED, pid = 72, isForeground = true, lastActiveMs = 1L),
            SandboxReapCandidate(Sandbox.GREEN, pid = 73, isForeground = false, lastActiveMs = nowMs - 10L),
            SandboxReapCandidate(Sandbox.BLUE, pid = 74, isForeground = false, lastActiveMs = null),
        )
        val config = SandboxReaperConfig(maxConcurrentProcesses = 0, idleTimeoutMinutes = 0)

        val targets = SandboxIdleReaperPolicy.selectReapTargets(
            candidates = candidates,
            config = config,
            trigger = SandboxReapTrigger.ManualReapIdle,
            nowMs = nowMs,
        )

        assertEquals(
            listOf(
                SandboxReapTarget(Sandbox.BLUE, pid = 74, reason = SandboxReapReason.MANUAL_REAP),
                SandboxReapTarget(Sandbox.GREEN, pid = 73, reason = SandboxReapReason.MANUAL_REAP),
            ),
            targets,
        )
    }

    @Test
    fun activeDownload_exemptsNonCriticalAndSortsLastUnderCriticalMemoryPressure() {
        val nowMs = 10_000_000L
        val candidates = listOf(
            // Oldest & past idle timeout, but hasActiveDownload = true
            SandboxReapCandidate(Sandbox.RED, pid = 81, isForeground = false, lastActiveMs = 1L, hasActiveDownload = true),
            SandboxReapCandidate(Sandbox.GREEN, pid = 82, isForeground = false, lastActiveMs = nowMs - 2_000L, hasActiveDownload = false),
            SandboxReapCandidate(Sandbox.BLUE, pid = 83, isForeground = false, lastActiveMs = nowMs - 1_000L, hasActiveDownload = false),
        )
        val config = SandboxReaperConfig(maxConcurrentProcesses = 2, idleTimeoutMinutes = 30)

        assertEquals(
            listOf(SandboxReapTarget(Sandbox.GREEN, pid = 82, reason = SandboxReapReason.MAX_PROCESS_CAP)),
            SandboxIdleReaperPolicy.selectReapTargets(
                candidates = candidates,
                config = config,
                trigger = SandboxReapTrigger.PeriodicOrResume,
                nowMs = nowMs,
            ),
        )
        assertEquals(
            listOf(
                SandboxReapTarget(Sandbox.GREEN, pid = 82, reason = SandboxReapReason.MAX_PROCESS_CAP),
                SandboxReapTarget(Sandbox.BLUE, pid = 83, reason = SandboxReapReason.MAX_PROCESS_CAP),
            ),
            SandboxIdleReaperPolicy.selectReapTargets(
                candidates = candidates,
                config = config,
                trigger = SandboxReapTrigger.BeforeSandboxLaunch(Sandbox.PURPLE),
                nowMs = nowMs,
            ),
        )
        assertEquals(
            listOf(
                SandboxReapTarget(Sandbox.GREEN, pid = 82, reason = SandboxReapReason.MANUAL_REAP),
                SandboxReapTarget(Sandbox.BLUE, pid = 83, reason = SandboxReapReason.MANUAL_REAP),
            ),
            SandboxIdleReaperPolicy.selectReapTargets(
                candidates = candidates,
                config = config,
                trigger = SandboxReapTrigger.ManualReapIdle,
                nowMs = nowMs,
            ),
        )
        assertEquals(
            listOf(SandboxReapTarget(Sandbox.GREEN, pid = 82, reason = SandboxReapReason.MEMORY_PRESSURE)),
            SandboxIdleReaperPolicy.selectReapTargets(
                candidates = candidates,
                config = config,
                trigger = SandboxReapTrigger.MemoryPressure(critical = false),
                nowMs = nowMs,
            ),
        )

        // Under critical memory pressure (keep at most 1): non-downloading GREEN & BLUE are evicted, RED kept last!
        assertEquals(
            listOf(
                SandboxReapTarget(Sandbox.GREEN, pid = 82, reason = SandboxReapReason.MEMORY_PRESSURE),
                SandboxReapTarget(Sandbox.BLUE, pid = 83, reason = SandboxReapReason.MEMORY_PRESSURE),
            ),
            SandboxIdleReaperPolicy.selectReapTargets(
                candidates = candidates,
                config = config,
                trigger = SandboxReapTrigger.MemoryPressure(critical = true),
                nowMs = nowMs,
            ),
        )

        // When only downloading sandboxes + foreground exist under critical pressure, reaping oldest downloading is unavoidable.
        val unavoidableCandidates = listOf(
            SandboxReapCandidate(Sandbox.YELLOW, pid = 90, isForeground = true, lastActiveMs = 1L, hasActiveDownload = false),
            SandboxReapCandidate(Sandbox.RED, pid = 91, isForeground = false, lastActiveMs = 1L, hasActiveDownload = true),
            SandboxReapCandidate(Sandbox.GREEN, pid = 92, isForeground = false, lastActiveMs = nowMs - 1_000L, hasActiveDownload = true),
        )
        assertEquals(
            listOf(
                SandboxReapTarget(Sandbox.RED, pid = 91, reason = SandboxReapReason.MEMORY_PRESSURE),
                SandboxReapTarget(Sandbox.GREEN, pid = 92, reason = SandboxReapReason.MEMORY_PRESSURE),
            ),
            SandboxIdleReaperPolicy.selectReapTargets(
                candidates = unavoidableCandidates,
                config = SandboxReaperConfig(maxConcurrentProcesses = 10, idleTimeoutMinutes = 30),
                trigger = SandboxReapTrigger.MemoryPressure(critical = true),
                nowMs = nowMs,
            ),
        )
    }
}
