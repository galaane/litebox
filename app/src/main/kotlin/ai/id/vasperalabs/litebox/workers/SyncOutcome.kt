package ai.id.vasperalabs.litebox.workers

import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.Locale

/** Result of a background synchronization or asset download operation. */
sealed interface SyncOutcome {
    /** Local state is within the freshness window; no network sync was executed. */
    data object SkippedFresh : SyncOutcome

    /** Synchronization completed without fatal or all-list transient errors. */
    data object Success : SyncOutcome

    /** Transient failure encountered; caller should reschedule with backoff. */
    data class Retry(val reason: String) : SyncOutcome

    /** Permanent structural or security validation failure; do not retry unchanged input. */
    data class Failure(val reason: String) : SyncOutcome
}

private val LOOPBACK_HOSTS = setOf("localhost", "127.0.0.1")

/** Returns `true` when this string is an `https://` URL or a `localhost`/`127.0.0.1` cleartext URL. */
internal fun String.isAllowedHttpsOrLoopbackUrl(): Boolean {
    val parsed = trim().toHttpUrlOrNull() ?: return false
    return parsed.isHttps || parsed.host.lowercase(Locale.ROOT) in LOOPBACK_HOSTS
}

/** Returns `true` when [lastSyncedMs] is initialized and within [intervalMs] of [nowMs]. */
internal fun isWithinSyncInterval(lastSyncedMs: Long, nowMs: Long, intervalMs: Long): Boolean {
    if (lastSyncedMs <= 0L) return false
    if (nowMs < lastSyncedMs) return true
    return (nowMs - lastSyncedMs) <= intervalMs
}
