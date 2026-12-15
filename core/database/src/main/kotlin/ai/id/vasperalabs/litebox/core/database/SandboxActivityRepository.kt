package ai.id.vasperalabs.litebox.core.database

import ai.id.vasperalabs.litebox.core.database.litebox.LiteBoxDatabase
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxId
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * Cross-process store recording monotonic last-active epoch timestamps for colored [Sandbox]
 * processes and persistent [SandboxId.CustomProfile] containers in `litebox.db` v2.
 *
 * [Sandbox.DEFAULT] and [Sandbox.INCOGNITO] are strictly excluded so zero `:incognito` timestamps
 * are ever persisted.
 */
class SandboxActivityRepository(
    private val database: LiteBoxDatabase,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val queries get() = database.sandboxPoliciesQueries

    /** Records [timestampMs] monotonically (`max(existing, timestampMs)`) for a trackable [sandboxId]. */
    suspend fun recordActive(sandboxId: SandboxId, timestampMs: Long) {
        if (!isTrackable(sandboxId) || timestampMs <= 0L) return
        withContext(ioDispatcher) {
            recordActiveMonotonicLocked(sandboxId, timestampMs)
        }
    }

    /** Built-in [Sandbox] delegate for [recordActive]. */
    suspend fun recordActive(sandbox: Sandbox, timestampMs: Long) =
        recordActive(SandboxId.BuiltIn(sandbox), timestampMs)

    /** Returns persisted last-active timestamps keyed by trackable [SandboxId]. */
    suspend fun getAllLastActiveMsBySandboxId(): Map<SandboxId, Long> = withContext(ioDispatcher) {
        val result = linkedMapOf<SandboxId, Long>()
        for (row in queries.getAllSandboxActivities().executeAsList()) {
            val parsedId = SandboxId.parse(row.sandboxId) ?: continue
            if (!isTrackable(parsedId) || row.lastActiveMs <= 0L) continue
            val existing = result[parsedId] ?: 0L
            result[parsedId] = maxOf(existing, row.lastActiveMs)
        }
        result
    }

    /** Returns persisted last-active timestamps strictly for built-in colored sandboxes. */
    suspend fun getAllLastActiveMs(): Map<Sandbox, Long> {
        val result = linkedMapOf<Sandbox, Long>()
        for ((sandboxId, timestampMs) in getAllLastActiveMsBySandboxId()) {
            if (sandboxId is SandboxId.BuiltIn) {
                result[sandboxId.sandbox] = timestampMs
            }
        }
        return result
    }

    /** Clears the persisted last-active timestamp for [sandboxId] (no-op for `DEFAULT`/`INCOGNITO`). */
    suspend fun clearSandbox(sandboxId: SandboxId) {
        if (!isTrackable(sandboxId)) return
        withContext(ioDispatcher) {
            queries.deleteSandboxActivity(sandboxId.storageKey)
        }
    }

    /** Built-in [Sandbox] delegate for [clearSandbox]. */
    suspend fun clearSandbox(sandbox: Sandbox) = clearSandbox(SandboxId.BuiltIn(sandbox))

    /**
     * Merges [timestampMs] monotonically inside an active [LiteBoxDatabase] transaction so any
     * newer v2 timestamp is preserved on migration retry.
     */
    fun recordActiveMonotonicLocked(sandboxId: SandboxId, timestampMs: Long) {
        if (!isTrackable(sandboxId) || timestampMs <= 0L) return
        queries.upsertSandboxActivityMonotonic(
            sandboxId = sandboxId.storageKey,
            lastActiveMs = timestampMs,
        )
    }

    private fun isTrackable(sandboxId: SandboxId): Boolean = when (sandboxId) {
        is SandboxId.BuiltIn -> sandboxId.sandbox.colorName != null
        is SandboxId.CustomProfile -> true
    }
}
