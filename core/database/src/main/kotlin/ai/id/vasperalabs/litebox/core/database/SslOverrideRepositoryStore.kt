package ai.id.vasperalabs.litebox.core.database

import ai.id.vasperalabs.litebox.core.database.litebox.LiteBoxDatabase
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.model.SslOverride
import java.util.Locale
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Indexed per-`(sandboxId, host, spkiSha256)` TLS override store backed by `litebox.db` v2. */
class SslOverrideRepositoryStore(
    private val database: LiteBoxDatabase,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val queries get() = database.sandboxPoliciesQueries

    /**
     * Returns `true` only when an unexpired override matches normalized `(host, spkiSha256)` in
     * [sandboxId] at [nowMs]. Always returns `false` for [Sandbox.INCOGNITO].
     */
    suspend fun isAllowed(
        host: String,
        spkiSha256: String,
        nowMs: Long,
        sandboxId: SandboxId,
    ): Boolean {
        if (sandboxId == SandboxId.BuiltIn(Sandbox.INCOGNITO)) return false
        val normalizedHost = host.trim().lowercase(Locale.ROOT)
        val normalizedSpki = spkiSha256.trim().lowercase(Locale.ROOT)
        if (normalizedHost.isEmpty() || !SPKI_HEX_REGEX.matches(normalizedSpki)) {
            return false
        }

        return withContext(ioDispatcher) {
            database.transactionWithResult {
                queries.deleteExpiredSslOverrides(nowMs)
                queries.findActiveSslOverride(
                    sandboxId = sandboxId.storageKey,
                    host = normalizedHost,
                    spkiSha256 = normalizedSpki,
                    nowMs = nowMs,
                ).executeAsOneOrNull() != null
            }
        }
    }

    /** Built-in [Sandbox] delegate for [isAllowed]. */
    suspend fun isAllowed(
        host: String,
        spkiSha256: String,
        nowMs: Long,
        sandbox: Sandbox = Sandbox.DEFAULT,
    ): Boolean = isAllowed(host, spkiSha256, nowMs, SandboxId.BuiltIn(sandbox))

    /**
     * Grants a time-bounded TLS override for `(host, spkiSha256)` in [sandboxId] with [ttlSeconds]
     * in `1..MAX_TTL_SECONDS`, evicting oldest entries beyond [MAX_STORED_OVERRIDES] per sandbox.
     *
     * Rejects [Sandbox.INCOGNITO].
     */
    suspend fun grantOverride(
        host: String,
        spkiSha256: String,
        ttlSeconds: Long,
        nowMs: Long,
        sandboxId: SandboxId,
    ) {
        require(sandboxId != SandboxId.BuiltIn(Sandbox.INCOGNITO)) {
            "Incognito TLS overrides must never be persisted"
        }
        val normalizedHost = host.trim().lowercase(Locale.ROOT)
        require(normalizedHost.isNotEmpty()) { "SSL override host must not be blank" }
        val normalizedSpki = spkiSha256.trim().lowercase(Locale.ROOT)
        require(SPKI_HEX_REGEX.matches(normalizedSpki)) {
            "SSL override SPKI SHA-256 must be 64 hexadecimal characters"
        }
        require(ttlSeconds in 1L..MAX_TTL_SECONDS) {
            "SSL override TTL must be in 1..$MAX_TTL_SECONDS seconds, was $ttlSeconds"
        }
        val ttlMs = ttlSeconds * 1_000L
        val expiresAtMs = if (nowMs > Long.MAX_VALUE - ttlMs) Long.MAX_VALUE else nowMs + ttlMs

        withContext(ioDispatcher) {
            database.transaction {
                queries.deleteExpiredSslOverrides(nowMs)
                queries.upsertSslOverride(
                    sandboxId = sandboxId.storageKey,
                    host = normalizedHost,
                    spkiSha256 = normalizedSpki,
                    expiresAtMs = expiresAtMs,
                )
                queries.trimSslOverridesForSandbox(
                    sandboxId = sandboxId.storageKey,
                    maxEntries = MAX_STORED_OVERRIDES.toLong(),
                )
            }
        }
    }

    /** Built-in [Sandbox] delegate for [grantOverride]. */
    suspend fun grantOverride(
        host: String,
        spkiSha256: String,
        ttlSeconds: Long,
        nowMs: Long,
        sandbox: Sandbox = Sandbox.DEFAULT,
    ) = grantOverride(host, spkiSha256, ttlSeconds, nowMs, SandboxId.BuiltIn(sandbox))

    /** Revokes stored TLS overrides matching [host] (case-insensitive) within [sandboxId]. */
    suspend fun revokeForHost(host: String, sandboxId: SandboxId) {
        if (sandboxId == SandboxId.BuiltIn(Sandbox.INCOGNITO)) return
        val normalizedHost = host.trim().lowercase(Locale.ROOT)
        if (normalizedHost.isEmpty()) return
        withContext(ioDispatcher) {
            queries.deleteSslOverridesForHostInSandbox(
                sandboxId = sandboxId.storageKey,
                host = normalizedHost,
            )
        }
    }

    /**
     * Revokes stored TLS overrides matching [host] (case-insensitive) within [sandbox],
     * or across all sandboxes when [sandbox] is `null`.
     */
    suspend fun revokeForHost(host: String, sandbox: Sandbox? = null) {
        if (sandbox != null) {
            revokeForHost(host, SandboxId.BuiltIn(sandbox))
            return
        }
        val normalizedHost = host.trim().lowercase(Locale.ROOT)
        if (normalizedHost.isEmpty()) return
        withContext(ioDispatcher) {
            queries.deleteSslOverridesForHostAllSandboxes(normalizedHost)
        }
    }

    /** Removes all stored TLS overrides scoped to [sandboxId] (no-op for [Sandbox.INCOGNITO]). */
    suspend fun clearForSandbox(sandboxId: SandboxId) {
        if (sandboxId == SandboxId.BuiltIn(Sandbox.INCOGNITO)) return
        withContext(ioDispatcher) {
            queries.deleteSslOverridesForSandbox(sandboxId.storageKey)
        }
    }

    /** Built-in [Sandbox] delegate for [clearForSandbox]. */
    suspend fun clearForSandbox(sandbox: Sandbox) = clearForSandbox(SandboxId.BuiltIn(sandbox))

    /** Removes all stored TLS overrides belonging to any custom container in [profileIds]. */
    suspend fun clearAllForCustomProfiles(profileIds: Collection<String>) {
        val validIds = profileIds.filter { SandboxId.isValidCustomProfileId(it) }.distinct()
        if (validIds.isEmpty()) return
        withContext(ioDispatcher) {
            database.transaction {
                validIds.chunked(SQLITE_IN_CLAUSE_BATCH).forEach { batch ->
                    queries.deleteSslOverridesForSandboxes(batch)
                }
            }
        }
    }

    /** Clears every stored TLS override from `litebox.db`. */
    suspend fun clearAll() {
        withContext(ioDispatcher) {
            queries.deleteAllSslOverrides()
        }
    }

    /**
     * Merges legacy [entries] using `INSERT OR IGNORE` inside an active [LiteBoxDatabase] transaction
     * so newer v2 overrides are never overwritten on retry, skipping expired or `INCOGNITO` entries.
     */
    fun mergeLegacyOverridesIfAbsentLocked(entries: List<SslOverride>, nowMs: Long) {
        if (entries.isEmpty()) return
        queries.deleteExpiredSslOverrides(nowMs)
        val touchedSandboxes = LinkedHashSet<String>()

        for (entry in entries) {
            val parsedId = SandboxId.parse(entry.sandbox.trim()) ?: continue
            if (parsedId == SandboxId.BuiltIn(Sandbox.INCOGNITO)) continue
            val host = entry.host.trim().lowercase(Locale.ROOT)
            val spki = entry.spkiSha256.trim().lowercase(Locale.ROOT)
            if (host.isEmpty() || !SPKI_HEX_REGEX.matches(spki) || entry.expiresAtMs <= nowMs) {
                continue
            }
            queries.insertIgnoreSslOverride(
                sandboxId = parsedId.storageKey,
                host = host,
                spkiSha256 = spki,
                expiresAtMs = entry.expiresAtMs,
            )
            touchedSandboxes.add(parsedId.storageKey)
        }

        for (sandboxKey in touchedSandboxes) {
            queries.trimSslOverridesForSandbox(
                sandboxId = sandboxKey,
                maxEntries = MAX_STORED_OVERRIDES.toLong(),
            )
        }
    }

    companion object {
        /** Maximum allowed override lifetime: 7 days in seconds. */
        const val MAX_TTL_SECONDS: Long = 604_800L

        /** Maximum number of overrides retained concurrently per sandbox in `litebox.db`. */
        const val MAX_STORED_OVERRIDES: Int = 64

        private const val SQLITE_IN_CLAUSE_BATCH: Int = 500
        private val SPKI_HEX_REGEX: Regex = Regex("^[0-9a-f]{64}$")
    }
}
