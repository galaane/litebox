package ai.id.vasperalabs.litebox.routing

import android.os.SystemClock
import ai.id.vasperalabs.litebox.core.model.SandboxAuthTimeout
import ai.id.vasperalabs.litebox.core.model.SandboxId

/**
 * In-memory, process-RAM-only authentication session tracker keyed by [SandboxId.routeKey].
 *
 * Uses monotonic [monotonicClockMs] (`SystemClock.elapsedRealtime()`) and never persists auth
 * state to disk. Handles configuration changes, active system prompts (biometrics, file pickers),
 * and multi-host window closure cleanly.
 */
class SandboxAuthSessionManager(
    private val monotonicClockMs: () -> Long = SystemClock::elapsedRealtime,
) {
    private data class SessionState(
        var unlocked: Boolean = false,
        var lastBackgroundedAtMs: Long? = null,
        var systemPromptActive: Boolean = false,
    )

    private val lock = Any()
    private val sessions = HashMap<String, SessionState>()

    /** Returns `true` when [sandboxId] is currently unlocked and within [timeout] grace window. */
    fun isUnlocked(sandboxId: SandboxId, timeout: SandboxAuthTimeout): Boolean = synchronized(lock) {
        val state = sessions[sandboxId.routeKey] ?: return@synchronized false
        if (!state.unlocked) return@synchronized false

        val bgAt = state.lastBackgroundedAtMs ?: return@synchronized true
        val elapsedMs = (monotonicClockMs() - bgAt).coerceAtLeast(0L)
        if (shouldRequireAuth(timeout = timeout, elapsedSinceBackgroundMs = elapsedMs, isUnlockedInSession = true)) {
            state.unlocked = false
            state.lastBackgroundedAtMs = null
            false
        } else {
            true
        }
    }

    /** Returns `true` when [requireAuth] is enabled and [sandboxId] currently requires authentication. */
    fun shouldRequireAuth(
        sandboxId: SandboxId,
        requireAuth: Boolean,
        timeout: SandboxAuthTimeout,
    ): Boolean {
        if (!requireAuth) return false
        return !isUnlocked(sandboxId, timeout)
    }

    /** Marks [sandboxId] unlocked in RAM and clears any pending background timeout timestamp. */
    fun markUnlocked(sandboxId: SandboxId) {
        synchronized(lock) {
            val state = sessions.getOrPut(sandboxId.routeKey) { SessionState() }
            state.unlocked = true
            state.lastBackgroundedAtMs = null
        }
    }

    /** Immediately locks [sandboxId] in RAM. */
    fun markLocked(sandboxId: SandboxId) {
        synchronized(lock) {
            val state = sessions[sandboxId.routeKey] ?: return
            state.unlocked = false
            state.lastBackgroundedAtMs = null
        }
    }

    /** Tracks whether a system prompt (biometric, permission, or file chooser) is active for [sandboxId]. */
    fun setSystemPromptActive(sandboxId: SandboxId, active: Boolean) {
        synchronized(lock) {
            val state = sessions.getOrPut(sandboxId.routeKey) { SessionState() }
            state.systemPromptActive = active
        }
    }

    /**
     * Records an `onStop()` background transition for [sandboxId] unless [isChangingConfigurations]
     * or [isSystemPromptActive] (or a stored active system prompt) suppresses background locking.
     */
    fun recordBackgrounded(
        sandboxId: SandboxId,
        timeout: SandboxAuthTimeout,
        isChangingConfigurations: Boolean = false,
        isSystemPromptActive: Boolean = false,
    ) {
        synchronized(lock) {
            val state = sessions[sandboxId.routeKey] ?: return
            if (!state.unlocked) return
            if (isChangingConfigurations || isSystemPromptActive || state.systemPromptActive) {
                return
            }
            when (timeout) {
                SandboxAuthTimeout.SESSION -> {
                    state.lastBackgroundedAtMs = null
                }

                SandboxAuthTimeout.IMMEDIATE -> {
                    state.unlocked = false
                    state.lastBackgroundedAtMs = monotonicClockMs()
                }

                SandboxAuthTimeout.ONE_MINUTE,
                SandboxAuthTimeout.FIVE_MINUTES,
                SandboxAuthTimeout.FIFTEEN_MINUTES,
                -> {
                    state.lastBackgroundedAtMs = monotonicClockMs()
                }
            }
        }
    }

    /**
     * Non-mutating foreground unlock check for immediate `onStart()` UI shielding before
     * persisted policy refresh commits via [recordForegrounded]. Preserves `unlocked` and
     * `lastBackgroundedAtMs` so tightening [timeout] during refresh is evaluated accurately.
     */
    fun peekForegroundUnlock(
        sandboxId: SandboxId,
        requireAuth: Boolean,
        timeout: SandboxAuthTimeout,
    ): Boolean = synchronized(lock) {
        evaluateUnlockState(sessions[sandboxId.routeKey], requireAuth, timeout)
    }

    /**
     * Evaluates lock state on `onStart()` for [sandboxId], returning `true` if the session may
     * proceed unlocked (and resetting the background grace timer) or `false` if auth is required.
     */
    fun recordForegrounded(
        sandboxId: SandboxId,
        requireAuth: Boolean,
        timeout: SandboxAuthTimeout,
    ): Boolean = synchronized(lock) {
        if (!requireAuth) return@synchronized true
        val state = sessions[sandboxId.routeKey] ?: return@synchronized false
        if (!evaluateUnlockState(state, requireAuth = true, timeout = timeout)) {
            state.unlocked = false
            state.lastBackgroundedAtMs = null
            return@synchronized false
        }
        state.lastBackgroundedAtMs = null
        true
    }

    private fun evaluateUnlockState(
        state: SessionState?,
        requireAuth: Boolean,
        timeout: SandboxAuthTimeout,
    ): Boolean {
        if (!requireAuth) return true
        if (state == null || !state.unlocked) return false
        val bgAt = state.lastBackgroundedAtMs ?: return true
        val elapsedMs = (monotonicClockMs() - bgAt).coerceAtLeast(0L)
        return !shouldRequireAuth(timeout = timeout, elapsedSinceBackgroundMs = elapsedMs, isUnlockedInSession = true)
    }

    /** Clears the in-RAM session for [sandboxId] when [remainingHostsForSandbox] drops to `<= 0`. */
    fun onHostClosed(sandboxId: SandboxId, remainingHostsForSandbox: Int) {
        if (remainingHostsForSandbox > 0) return
        synchronized(lock) {
            sessions.remove(sandboxId.routeKey)
        }
    }

    /** Clears all in-RAM authentication sessions. */
    fun clearAll() {
        synchronized(lock) {
            sessions.clear()
        }
    }

    companion object {
        /** Pure grace-window decision matching [SandboxAuthTimeout] semantics. */
        fun shouldRequireAuth(
            timeout: SandboxAuthTimeout,
            elapsedSinceBackgroundMs: Long?,
            isUnlockedInSession: Boolean,
        ): Boolean {
            if (!isUnlockedInSession) return true
            if (timeout == SandboxAuthTimeout.SESSION) return false
            if (elapsedSinceBackgroundMs == null) return false
            if (timeout == SandboxAuthTimeout.IMMEDIATE) return true
            val timeoutMs = timeout.seconds.toLong() * 1_000L
            return elapsedSinceBackgroundMs >= timeoutMs
        }
    }
}
