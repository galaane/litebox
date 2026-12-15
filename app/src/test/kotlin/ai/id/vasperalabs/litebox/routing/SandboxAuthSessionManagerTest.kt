package ai.id.vasperalabs.litebox.routing

import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxAuthTimeout
import ai.id.vasperalabs.litebox.core.model.SandboxId
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SandboxAuthSessionManagerTest {
    @Test
    fun isUnlocked_skipsLockOnConfigChangeAndSystemPrompt_andEnforcesImmediateTimeout() {
        var clockMs = 1_000L
        val manager = SandboxAuthSessionManager(monotonicClockMs = { clockMs })
        val red = SandboxId.BuiltIn(Sandbox.RED)

        assertFalse(manager.isUnlocked(red, SandboxAuthTimeout.IMMEDIATE))
        assertTrue(manager.shouldRequireAuth(red, requireAuth = true, timeout = SandboxAuthTimeout.IMMEDIATE))

        manager.markUnlocked(red)
        assertTrue(manager.isUnlocked(red, SandboxAuthTimeout.IMMEDIATE))

        // Configuration rotation must NOT lock even for IMMEDIATE.
        manager.recordBackgrounded(
            sandboxId = red,
            timeout = SandboxAuthTimeout.IMMEDIATE,
            isChangingConfigurations = true,
            isSystemPromptActive = false,
        )
        assertTrue(manager.isUnlocked(red, SandboxAuthTimeout.IMMEDIATE))

        // Active system prompt (biometric / file picker / permission dialog) must NOT lock.
        manager.recordBackgrounded(
            sandboxId = red,
            timeout = SandboxAuthTimeout.IMMEDIATE,
            isChangingConfigurations = false,
            isSystemPromptActive = true,
        )
        assertTrue(manager.isUnlocked(red, SandboxAuthTimeout.IMMEDIATE))

        manager.setSystemPromptActive(red, true)
        manager.recordBackgrounded(
            sandboxId = red,
            timeout = SandboxAuthTimeout.IMMEDIATE,
            isChangingConfigurations = false,
            isSystemPromptActive = false,
        )
        assertTrue(manager.isUnlocked(red, SandboxAuthTimeout.IMMEDIATE))
        manager.setSystemPromptActive(red, false)

        // Real background transition with IMMEDIATE locks immediately.
        clockMs += 10L
        manager.recordBackgrounded(
            sandboxId = red,
            timeout = SandboxAuthTimeout.IMMEDIATE,
            isChangingConfigurations = false,
            isSystemPromptActive = false,
        )
        assertFalse(manager.isUnlocked(red, SandboxAuthTimeout.IMMEDIATE))
        assertFalse(manager.recordForegrounded(red, requireAuth = true, timeout = SandboxAuthTimeout.IMMEDIATE))
    }

    @Test
    fun timedTimeouts_60_300_900_unlockWithinGraceWindowAndLockAtBoundary() {
        val cases = listOf(
            SandboxAuthTimeout.ONE_MINUTE to 60_000L,
            SandboxAuthTimeout.FIVE_MINUTES to 300_000L,
            SandboxAuthTimeout.FIFTEEN_MINUTES to 900_000L,
        )

        for ((timeout, limitMs) in cases) {
            var clockMs = 10_000L
            val manager = SandboxAuthSessionManager(monotonicClockMs = { clockMs })
            val work = SandboxId.CustomProfile("profile.work")

            manager.markUnlocked(work)
            manager.recordBackgrounded(work, timeout)

            // Just before boundary -> still unlocked; foregrounding clears timer.
            clockMs += limitMs - 1L
            assertTrue("Expected unlocked before $limitMs ms for $timeout", manager.isUnlocked(work, timeout))
            assertTrue(manager.recordForegrounded(work, requireAuth = true, timeout = timeout))

            // Background again -> full grace window starts fresh from new background timestamp.
            manager.recordBackgrounded(work, timeout)
            clockMs += limitMs - 500L
            assertTrue(manager.isUnlocked(work, timeout))

            // Reaching exact boundary locks the session.
            clockMs += 500L
            assertFalse("Expected locked at $limitMs ms for $timeout", manager.isUnlocked(work, timeout))
            assertFalse(manager.recordForegrounded(work, requireAuth = true, timeout = timeout))
        }
    }

    @Test
    fun sessionTimeout_keepsUnlockedAcrossBackgroundUntilLastHostCloses() {
        var clockMs = 5_000L
        val manager = SandboxAuthSessionManager(monotonicClockMs = { clockMs })
        val work = SandboxId.CustomProfile("profile.work")
        val personal = SandboxId.CustomProfile("profile.personal")

        manager.markUnlocked(work)
        manager.markUnlocked(personal)

        manager.recordBackgrounded(work, SandboxAuthTimeout.SESSION)
        clockMs += 3_600_000L
        assertTrue(manager.isUnlocked(work, SandboxAuthTimeout.SESSION))
        assertTrue(manager.recordForegrounded(work, requireAuth = true, timeout = SandboxAuthTimeout.SESSION))

        // Closing one sibling host keeps SESSION unlocked.
        manager.onHostClosed(work, remainingHostsForSandbox = 1)
        assertTrue(manager.isUnlocked(work, SandboxAuthTimeout.SESSION))
        assertTrue(manager.isUnlocked(personal, SandboxAuthTimeout.SESSION))

        // Closing the last host clears only that sandbox's RAM session.
        manager.onHostClosed(work, remainingHostsForSandbox = 0)
        assertFalse(manager.isUnlocked(work, SandboxAuthTimeout.SESSION))
        assertTrue(manager.isUnlocked(personal, SandboxAuthTimeout.SESSION))
    }

    @Test
    fun peekForegroundUnlock_preservesBackgroundTimestampAndUnlockedStateAcrossTightenedTimeout() {
        var clockMs = 10_000L
        val manager = SandboxAuthSessionManager(monotonicClockMs = { clockMs })
        val red = SandboxId.BuiltIn(Sandbox.RED)

        assertFalse(manager.peekForegroundUnlock(red, requireAuth = true, timeout = SandboxAuthTimeout.FIVE_MINUTES))
        assertTrue(manager.peekForegroundUnlock(red, requireAuth = false, timeout = SandboxAuthTimeout.IMMEDIATE))

        manager.markUnlocked(red)
        manager.recordBackgrounded(red, SandboxAuthTimeout.FIVE_MINUTES)

        // Advance 2 minutes: still within FIVE_MINUTES, expired under ONE_MINUTE / IMMEDIATE.
        clockMs += 120_000L

        // Peeking under stale FIVE_MINUTES returns true WITHOUT clearing lastBackgroundedAtMs.
        assertTrue(manager.peekForegroundUnlock(red, requireAuth = true, timeout = SandboxAuthTimeout.FIVE_MINUTES))
        // Peeking under tightened ONE_MINUTE returns false WITHOUT mutating unlocked = false.
        assertFalse(manager.peekForegroundUnlock(red, requireAuth = true, timeout = SandboxAuthTimeout.ONE_MINUTE))
        // Because peek was non-mutating, FIVE_MINUTES is still unlocked!
        assertTrue(manager.peekForegroundUnlock(red, requireAuth = true, timeout = SandboxAuthTimeout.FIVE_MINUTES))

        // Mutating recordForegrounded under tightened ONE_MINUTE sees preserved lastBackgroundedAtMs and locks.
        assertFalse(manager.recordForegrounded(red, requireAuth = true, timeout = SandboxAuthTimeout.ONE_MINUTE))
        assertFalse(manager.isUnlocked(red, SandboxAuthTimeout.FIVE_MINUTES))
    }
}
