package ai.id.vasperalabs.litebox.core.webview

import ai.id.vasperalabs.litebox.core.model.SslOverride
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.Locale

/** Thread-safe ephemeral `(host, spkiSha256Hex)` TLS override store for Incognito sessions with zero disk persistence. */
class InMemorySslOverrideRepository : SslOverrideRepository {
    private val mutex = Mutex()
    private val entries = mutableListOf<SslOverride>()

    /** Returns `true` when an unexpired override matches normalized ([host], [spkiSha256Hex]) at [nowMs]. */
    override suspend fun isAllowed(host: String, spkiSha256Hex: String, nowMs: Long): Boolean {
        val normalizedHost = host.trim().lowercase(Locale.US)
        val normalizedSpki = spkiSha256Hex.trim().lowercase(Locale.US)
        if (normalizedHost.isEmpty() || !SslErrorPolicy.isValidSpkiSha256Hex(normalizedSpki)) {
            return false
        }
        return mutex.withLock {
            entries.removeAll { it.expiresAtMs <= nowMs }
            entries.any { it.host == normalizedHost && it.spkiSha256 == normalizedSpki }
        }
    }

    /** Stores a bounded override for ([host], [spkiSha256Hex]) valid for [ttlSeconds] (`1..604_800L`) from [nowMs]. */
    override suspend fun grantOverride(
        host: String,
        spkiSha256Hex: String,
        ttlSeconds: Long,
        nowMs: Long,
    ) {
        val normalizedHost = host.trim().lowercase(Locale.US)
        require(normalizedHost.isNotEmpty()) { "SSL override host must not be blank" }
        val normalizedSpki = spkiSha256Hex.trim().lowercase(Locale.US)
        require(SslErrorPolicy.isValidSpkiSha256Hex(normalizedSpki)) {
            "SSL override SPKI SHA-256 must be 64 hexadecimal characters"
        }
        require(SslErrorPolicy.validateTtlSeconds(ttlSeconds) != null) {
            "SSL override TTL must be in ${SslErrorPolicy.MIN_TTL_SECONDS}..${SslErrorPolicy.MAX_TTL_SECONDS} seconds, was $ttlSeconds"
        }

        val ttlMs = ttlSeconds * 1_000L
        val expiresAtMs = if (nowMs > Long.MAX_VALUE - ttlMs) Long.MAX_VALUE else nowMs + ttlMs
        val newEntry = SslOverride(
            host = normalizedHost,
            spkiSha256 = normalizedSpki,
            expiresAtMs = expiresAtMs,
        )

        mutex.withLock {
            entries.removeAll { it.expiresAtMs <= nowMs || (it.host == normalizedHost && it.spkiSha256 == normalizedSpki) }
            // Evict excess existing entries to MAX_STORED_OVERRIDES - 1 before adding newEntry so shorter-TTL grants are never dropped.
            val retained = entries
                .sortedByDescending { it.expiresAtMs }
                .take(MAX_STORED_OVERRIDES - 1)
            entries.clear()
            entries.add(newEntry)
            entries.addAll(retained)
        }
    }

    /** Removes all stored ephemeral overrides on Incognito teardown. */
    override suspend fun clearSessionOverrides() {
        mutex.withLock {
            entries.clear()
        }
    }

    companion object {
        /** Maximum number of ephemeral overrides retained concurrently in memory. */
        const val MAX_STORED_OVERRIDES: Int = 64
    }
}
