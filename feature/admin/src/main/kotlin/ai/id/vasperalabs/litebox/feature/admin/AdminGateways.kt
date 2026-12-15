package ai.id.vasperalabs.litebox.feature.admin

import ai.id.vasperalabs.litebox.core.model.LiteApp
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.model.SandboxProxyConfig
import ai.id.vasperalabs.litebox.core.network.ProxyTestResult
import java.io.IOException

/** Snapshot of currently running Android tasks grouped by LiteBox [Sandbox]. */
data class ActiveSandboxTasksSnapshot(
    val totalBrowserTasks: Int = 0,
    val countsBySandbox: Map<Sandbox, Int> = emptyMap(),
)

/** Live process & memory telemetry snapshot for one active [Sandbox] process. */
data class SandboxProcessInfo(
    val sandbox: Sandbox,
    val pid: Int,
    val isForeground: Boolean,
    val rssBytes: Long?,
    val lastActiveMs: Long? = null,
)

/** Combined snapshot of active Android browser tasks and live sandbox processes/RAM. */
data class SandboxRuntimeSnapshot(
    val tasks: ActiveSandboxTasksSnapshot = ActiveSandboxTasksSnapshot(),
    val runningProcesses: Map<Sandbox, SandboxProcessInfo> = emptyMap(),
) {
    val totalRunningSandboxProcesses: Int get() = runningProcesses.size
    val totalRssBytes: Long get() = runningProcesses.values.mapNotNull { it.rssBytes }.sum()
}

/** Result summary returned after reaping idle background colored sandbox processes. */
data class SandboxReapReport(
    val reapedSandboxes: List<Sandbox>,
    val timedOutSandboxes: List<Sandbox> = emptyList(),
)

/** Platform boundary for inspecting/closing sandboxed `BrowserActivity` tasks and managing per-sandbox WebView storage. */
interface SandboxRuntimeGateway {
    /** Returns counts of currently active `BrowserActivity` tasks per [Sandbox]. */
    suspend fun snapshotActiveTasks(): ActiveSandboxTasksSnapshot

    /** Returns a combined snapshot of active `BrowserActivity` tasks and running sandbox processes. */
    suspend fun snapshotRuntimeState(): SandboxRuntimeSnapshot =
        SandboxRuntimeSnapshot(tasks = snapshotActiveTasks())

    /** Closes all running `BrowserActivity` tasks across sandboxes and returns the count closed. */
    suspend fun closeAllBrowserTasks(): Int

    /** Closes running `BrowserActivity` tasks belonging to [sandbox] and returns the count closed. */
    suspend fun closeSandboxTasks(sandbox: Sandbox): Int

    /** Computes WebView data/cache storage bytes used by [sandbox] off the Main thread. */
    suspend fun computeStorageBytes(sandbox: Sandbox): Long

    /** Closes active tasks if needed and clears WebView storage for [sandbox]. */
    suspend fun clearSandboxStorage(sandbox: Sandbox): Result<Unit>

    /** Terminates the isolated process for [sandbox] if running, returning `true` when stopped. */
    suspend fun stopSandboxProcess(sandbox: Sandbox): Result<Boolean> = Result.success(false)

    /** Reaps idle background colored sandbox processes according to configured governance policy. */
    suspend fun reapIdleSandboxProcesses(): Result<SandboxReapReport> =
        Result.success(SandboxReapReport(emptyList()))

    /** Returns the count of currently active `BrowserActivity` tasks for custom container [profileId]. */
    suspend fun snapshotCustomProfileTasks(profileId: String): Int = 0

    /** Computes WebView data/cache storage bytes used by [sandboxId] off the Main thread. */
    suspend fun computeStorageBytesForId(sandboxId: SandboxId): Long = when (sandboxId) {
        is SandboxId.BuiltIn -> computeStorageBytes(sandboxId.sandbox)
        is SandboxId.CustomProfile -> 0L
    }

    /** Closes active tasks if needed and clears WebView storage for [sandboxId]. */
    suspend fun clearSandboxStorageForId(sandboxId: SandboxId): Result<Unit> = when (sandboxId) {
        is SandboxId.BuiltIn -> clearSandboxStorage(sandboxId.sandbox)
        is SandboxId.CustomProfile -> Result.success(Unit)
    }
}

/** Platform boundary for global cache and cookies/site-data cleanup across all 21 persistent sandboxes. */
interface WebDataCleanerGateway {
    /** Clears WebView HTTP caches across `:main` and all colored sandbox cache partitions without closing tabs. */
    suspend fun clearGlobalCache(): Result<Unit>

    /** Clears cookies, site storage, and colored sandbox `app_webview_sandbox.*` partitions across all 21 persistent sandboxes. */
    suspend fun clearGlobalCookiesAndSiteData(): Result<Unit>

    /** Computes combined cache bytes across `:main` and all `cache/sandboxes/` directories. */
    suspend fun computeTotalCacheBytes(): Long
}

/** Platform boundary for inspecting/requesting the Android default-browser role and opening Autofill settings. */
interface BrowserRoleGateway {
    fun isDefaultBrowser(): Boolean
    fun canRequestDefaultBrowserRole(): Boolean
    fun requestDefaultBrowserRole(): Boolean
    fun isAutofillSupported(): Boolean
    fun openAutofillSettings(): Boolean
}

/** Result of requesting a pinned launcher shortcut for a Lite-App. */
enum class PinShortcutOutcome {
    REQUESTED,
    UNSUPPORTED,
    FAILED,
}

/** Platform boundary for requesting a launcher pinned shortcut for a [LiteApp]. */
fun interface ShortcutPinGateway {
    suspend fun requestPinShortcut(liteApp: LiteApp): PinShortcutOutcome
}

/** Typed result of triggering an immediate feed and CSS-monitor background sync. */
sealed interface ManualFeedSyncResult {
    data object Disabled : ManualFeedSyncResult
    data object AlreadyRunning : ManualFeedSyncResult
    data class Completed(val insertedCount: Int, val notifiedCount: Int) : ManualFeedSyncResult
    data class Failed(val reason: String) : ManualFeedSyncResult
}

/** Diagnostics summary row describing one periodic WorkManager job. */
data class PeriodicWorkStatusUi(
    val workName: String,
    val stateLabel: String,
)

/** Platform boundary for scheduling/triggering WorkManager jobs and reading periodic job status summaries. */
interface WorkScheduleGateway {
    suspend fun rescheduleNotifications(enabled: Boolean, frequencySec: Long)
    suspend fun triggerManualFeedSync(): ManualFeedSyncResult
    suspend fun getPeriodicWorkSummaries(): List<PeriodicWorkStatusUi>
}

/** Platform boundary for fetching remote icons and decoding/bounding raw icon payloads into validated PNG bytes. */
interface IconDecodeGateway {
    suspend fun fetchRemoteIconPng(url: String): Result<ByteArray>
    suspend fun decodeIconBytesToPng(rawBytes: ByteArray): Result<ByteArray>
}

/** UTF-8 script payload and optional display filename read from an external `content://` or SAF URI. */
data class ReadExternalScriptResult(
    val suggestedFileName: String?,
    val rawSource: String,
)

/** Platform boundary for reading a bounded UTF-8 UserScript payload from a SAF or `ACTION_VIEW` URI. */
fun interface UserScriptTransferGateway {
    suspend fun readExternalScriptUri(uriString: String): Result<ReadExternalScriptResult>
}

/** Single `.litebox` archive payload and target filename passed to [BackupArchiveGateway.writeBatchArchivesToTree]. */
data class NamedArchivePayload(
    val suggestedFileName: String,
    val bytes: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is NamedArchivePayload) return false
        return suggestedFileName == other.suggestedFileName && bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int {
        var result = suggestedFileName.hashCode()
        result = 31 * result + bytes.contentHashCode()
        return result
    }
}

/** Display filename and bounded raw bytes read from a picked `.litebox` archive URI. */
data class ReadArchiveEntry(
    val displayName: String,
    val bytes: ByteArray,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ReadArchiveEntry) return false
        return displayName == other.displayName && bytes.contentEquals(other.bytes)
    }

    override fun hashCode(): Int {
        var result = displayName.hashCode()
        result = 31 * result + bytes.contentHashCode()
        return result
    }
}

/** Result summary returned by [BackupArchiveGateway.writeBatchArchivesToTree]. */
data class BatchWriteReport(
    val writtenCount: Int,
    val failedNames: List<String>,
)

/** Platform boundary for SAF `.litebox` archive export and multi-file restore I/O. */
interface BackupArchiveGateway {
    suspend fun writeSingleArchiveToUri(uriString: String, payloadBytes: ByteArray): Result<Unit>

    /** Validates that [treeUriString] is a writable SAF document tree before starting batch export. */
    suspend fun validateBackupTreeUri(treeUriString: String): Result<Unit> =
        writeBatchArchivesToTree(treeUriString, emptyList()).map { }

    /** Creates and writes a single `.litebox` archive into SAF tree [treeUriString]. */
    suspend fun writeSingleArchiveToTree(
        treeUriString: String,
        archive: NamedArchivePayload,
    ): Result<Unit> = writeBatchArchivesToTree(treeUriString, listOf(archive)).mapCatching { report ->
        if (report.writtenCount != 1 || report.failedNames.isNotEmpty()) {
            throw IOException("Failed to write archive ${archive.suggestedFileName}")
        }
    }

    suspend fun writeBatchArchivesToTree(
        treeUriString: String,
        archives: List<NamedArchivePayload>,
    ): Result<BatchWriteReport>

    /** Reads a single bounded `.litebox` archive from SAF document [uriString]. */
    suspend fun readSingleArchiveFromUri(uriString: String): Result<ReadArchiveEntry> =
        readArchivesFromUris(listOf(uriString)).mapCatching { entries ->
            entries.singleOrNull()?.takeIf { it.bytes.isNotEmpty() }
                ?: throw IOException("Unable to read backup archive $uriString")
        }

    suspend fun readArchivesFromUris(uriStrings: List<String>): Result<List<ReadArchiveEntry>>
}

/** Platform boundary for SAF JSON export and import of User-Agent defaults, custom presets, and domain rules. */
interface UserAgentConfigTransferGateway {
    suspend fun writeJsonToUri(uriString: String, jsonPayload: String): Result<Unit>
    suspend fun readJsonFromUri(uriString: String): Result<String>
}

/** Platform boundary for SAF JSON export and import of custom profiles, sandbox policies, and domain rules. */
interface SandboxConfigTransferGateway {
    suspend fun writeJsonToUri(uriString: String, jsonPayload: String): Result<Unit>
    suspend fun readJsonFromUri(uriString: String): Result<String>
}

/** Platform boundary for running live reachability checks against a [SandboxProxyConfig]. */
fun interface ProxyTestGateway {
    suspend fun testProxy(config: SandboxProxyConfig): ProxyTestResult
}

/** Platform boundary for checking device biometric/lock-screen auth and `MULTI_PROFILE` support. */
interface BiometricCapabilityGateway {
    fun canAuthenticateWithBiometricOrDeviceCredential(): Boolean
    fun isMultiProfileSupported(): Boolean
}
