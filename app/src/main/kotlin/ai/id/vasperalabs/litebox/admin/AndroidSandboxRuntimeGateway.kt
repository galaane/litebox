package ai.id.vasperalabs.litebox.admin

import android.content.Context
import ai.id.vasperalabs.litebox.core.database.SandboxActivityRepository
import ai.id.vasperalabs.litebox.core.database.SslOverrideRepositoryStore
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.model.SandboxReapTrigger
import ai.id.vasperalabs.litebox.core.webview.IncognitoDataCleaner
import ai.id.vasperalabs.litebox.core.webview.WebViewProfileRegistry
import ai.id.vasperalabs.litebox.feature.admin.ActiveSandboxTasksSnapshot
import ai.id.vasperalabs.litebox.feature.admin.SandboxProcessInfo
import ai.id.vasperalabs.litebox.feature.admin.SandboxReapReport
import ai.id.vasperalabs.litebox.feature.admin.SandboxRuntimeGateway
import ai.id.vasperalabs.litebox.feature.admin.SandboxRuntimeSnapshot
import ai.id.vasperalabs.litebox.routing.ProcessTerminationResult
import ai.id.vasperalabs.litebox.routing.SandboxActivityMapper
import ai.id.vasperalabs.litebox.routing.SandboxIdleReaper
import ai.id.vasperalabs.litebox.routing.SandboxProcessController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Android implementation of [SandboxRuntimeGateway] inspecting/closing per-sandbox and per-custom-profile
 * `BrowserActivity` tasks and computing/clearing WebView storage across `:main`, `:incognito`,
 * 20 colored sandboxes, and up to 64 `CustomProfile` containers.
 */
class AndroidSandboxRuntimeGateway internal constructor(
    private val ioDispatcher: CoroutineDispatcher,
    private val mainDispatcher: CoroutineDispatcher,
    private val dataDirProvider: () -> File,
    private val cacheDirProvider: () -> File,
    private val snapshotTasksFn: () -> Map<Sandbox, Int>,
    private val closeAllTasksFn: () -> Int,
    private val closeSandboxTasksFn: (Sandbox) -> Int,
    private val snapshotRunningProcessesFn: () -> Map<Sandbox, SandboxProcessInfo>,
    private val terminateIsolatedSandboxFn: suspend (Sandbox) -> ProcessTerminationResult,
    private val reapIdleSandboxesFn: suspend () -> SandboxReapReport,
    private val readLastActiveMsFn: suspend () -> Map<Sandbox, Long>,
    private val clearSandboxActivityFn: suspend (Sandbox) -> Unit,
    private val clearDefaultWebKitStateFn: () -> Unit,
    private val snapshotCustomProfileTasksFn: (profileId: String) -> Int = { 0 },
    private val closeCustomProfileTasksFn: (profileId: String) -> Int = { 0 },
    private val activeCustomProfileHostCountFn: (profileId: String) -> Int = { 0 },
    private val deleteWebViewProfileFn: (profileId: String) -> Boolean = { false },
    private val isMultiProfileSupportedFn: () -> Boolean = { false },
    private val clearSslOverridesForSandboxFn: suspend (SandboxId) -> Unit = {},
    private val clearSandboxActivityByIdFn: suspend (SandboxId) -> Unit = { id ->
        if (id is SandboxId.BuiltIn) clearSandboxActivityFn(id.sandbox)
    },
    private val ensureMigratedFn: (suspend () -> Unit)? = null,
    private val hostExitTimeoutMs: Long = AndroidWebDataCleanerGateway.DEFAULT_HOST_EXIT_TIMEOUT_MS,
    private val hostExitPollIntervalMs: Long = AndroidWebDataCleanerGateway.DEFAULT_HOST_EXIT_POLL_INTERVAL_MS,
    private val monotonicClockMs: () -> Long = AndroidWebDataCleanerGateway.DEFAULT_MONOTONIC_CLOCK_MS,
    private val delayFn: (suspend (Long) -> Unit)? = null,
    private val activeWebViewProfileUseCountFn: (profileId: String) -> Int = WebViewProfileRegistry::activeUseCount,
) : SandboxRuntimeGateway {
    constructor(
        context: Context,
        processController: SandboxProcessController = SandboxProcessController(context),
        idleReaper: SandboxIdleReaper? = null,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
        sslOverrideRepositoryStore: SslOverrideRepositoryStore? = null,
        sandboxActivityRepository: SandboxActivityRepository? = null,
        activeCustomProfileHostCountFn: (profileId: String) -> Int = { 0 },
        closeCustomProfileTasksFn: (profileId: String) -> Int = { profileId ->
            SandboxActivityMapper.closeCustomProfileTasks(context, profileId)
        },
        snapshotCustomProfileTasksFn: (profileId: String) -> Int = { profileId ->
            SandboxActivityMapper.countCustomProfileTasks(context, profileId)
        },
        deleteWebViewProfileFn: (profileId: String) -> Boolean = AndroidWebDataCleanerGateway::deleteWebViewProfileSafely,
        isMultiProfileSupportedFn: () -> Boolean = AndroidWebDataCleanerGateway::isMultiProfileSupportedSafely,
        ensureMigratedFn: (suspend () -> Unit)? = null,
    ) : this(
        ioDispatcher = ioDispatcher,
        mainDispatcher = mainDispatcher,
        dataDirProvider = { (context.applicationContext ?: context).dataDir },
        cacheDirProvider = { (context.applicationContext ?: context).cacheDir },
        snapshotTasksFn = {
            SandboxActivityMapper.snapshotActiveTasks(context)
        },
        closeAllTasksFn = {
            SandboxActivityMapper.closeActiveBrowserTasks(context)
        },
        closeSandboxTasksFn = { sandbox ->
            SandboxActivityMapper.closeSandboxTasks(context, sandbox)
        },
        snapshotRunningProcessesFn = processController::snapshotRunningProcesses,
        terminateIsolatedSandboxFn = { sandbox ->
            processController.terminateIsolatedSandboxProcess(sandbox)
        },
        reapIdleSandboxesFn = {
            idleReaper?.reap(SandboxReapTrigger.ManualReapIdle) ?: SandboxReapReport(emptyList())
        },
        readLastActiveMsFn = {
            if (sandboxActivityRepository != null) {
                try {
                    ensureMigratedFn?.invoke()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    // Best-effort migration before reading v2 timestamps.
                }
                sandboxActivityRepository.getAllLastActiveMs()
            } else {
                emptyMap()
            }
        },
        clearSandboxActivityFn = { sandbox ->
            sandboxActivityRepository?.clearSandbox(sandbox)
        },
        clearDefaultWebKitStateFn = SandboxFilesystemCleaner::clearDefaultWebKitState,
        snapshotCustomProfileTasksFn = snapshotCustomProfileTasksFn,
        closeCustomProfileTasksFn = closeCustomProfileTasksFn,
        activeCustomProfileHostCountFn = activeCustomProfileHostCountFn,
        deleteWebViewProfileFn = deleteWebViewProfileFn,
        isMultiProfileSupportedFn = isMultiProfileSupportedFn,
        clearSslOverridesForSandboxFn = { sandboxId ->
            sslOverrideRepositoryStore?.clearForSandbox(sandboxId)
        },
        clearSandboxActivityByIdFn = { sandboxId ->
            sandboxActivityRepository?.clearSandbox(sandboxId)
        },
        ensureMigratedFn = ensureMigratedFn,
    )

    override suspend fun snapshotActiveTasks(): ActiveSandboxTasksSnapshot = withContext(ioDispatcher) {
        val countsBySandbox = snapshotTasksFn()
        ActiveSandboxTasksSnapshot(
            totalBrowserTasks = countsBySandbox.values.sum(),
            countsBySandbox = countsBySandbox,
        )
    }

    override suspend fun snapshotRuntimeState(): SandboxRuntimeSnapshot = withContext(ioDispatcher) {
        val countsBySandbox = snapshotTasksFn()
        val runningProcesses = snapshotRunningProcessesFn()
        val lastActiveBySandbox = readLastActiveMsFn()
        val mergedProcesses = runningProcesses.mapValues { (sandbox, info) ->
            info.copy(lastActiveMs = lastActiveBySandbox[sandbox] ?: info.lastActiveMs)
        }
        SandboxRuntimeSnapshot(
            tasks = ActiveSandboxTasksSnapshot(
                totalBrowserTasks = countsBySandbox.values.sum(),
                countsBySandbox = countsBySandbox,
            ),
            runningProcesses = mergedProcesses,
        )
    }

    override suspend fun closeAllBrowserTasks(): Int = withContext(ioDispatcher) {
        closeAllTasksFn()
    }

    override suspend fun closeSandboxTasks(sandbox: Sandbox): Int = withContext(ioDispatcher) {
        closeSandboxTasksFn(sandbox)
    }

    override suspend fun snapshotCustomProfileTasks(profileId: String): Int = withContext(ioDispatcher) {
        if (!SandboxId.isValidCustomProfileId(profileId)) return@withContext 0
        snapshotCustomProfileTasksFn(profileId)
    }

    override suspend fun computeStorageBytes(sandbox: Sandbox): Long = withContext(ioDispatcher) {
        computeSandboxStorageBytes(
            dataDir = dataDirProvider(),
            cacheDir = cacheDirProvider(),
            sandbox = sandbox,
        )
    }

    override suspend fun computeStorageBytesForId(sandboxId: SandboxId): Long = withContext(ioDispatcher) {
        when (sandboxId) {
            is SandboxId.BuiltIn -> computeSandboxStorageBytes(
                dataDir = dataDirProvider(),
                cacheDir = cacheDirProvider(),
                sandbox = sandboxId.sandbox,
            )
            is SandboxId.CustomProfile -> computeCustomProfileStorageBytes(
                dataDir = dataDirProvider(),
                cacheDir = cacheDirProvider(),
                profileId = sandboxId.profileId,
            )
        }
    }

    override suspend fun clearSandboxStorage(sandbox: Sandbox): Result<Unit> = try {
        when {
            sandbox == Sandbox.DEFAULT -> {
                withContext(ioDispatcher) {
                    closeSandboxTasksFn(Sandbox.DEFAULT)
                }
                withContext(mainDispatcher) {
                    clearDefaultWebKitStateFn()
                }
                withContext(ioDispatcher) {
                    clearDefaultMainCaches(cacheDirProvider())
                    IncognitoDataCleaner.clearEphemeralDownloadsDir(cacheDirProvider(), Sandbox.DEFAULT.suffix)
                    IncognitoDataCleaner.clearEphemeralDownloadsDir(cacheDirProvider(), SandboxId.DEFAULT_ROUTE_KEY)
                    runMigrationSafely()
                    clearSslOverridesForSandboxFn(SandboxId.BuiltIn(Sandbox.DEFAULT))
                }
            }

            SandboxFilesystemCleaner.isIsolatedSandbox(sandbox) -> {
                // AdminActivity runs in :main; never invoke CookieManager/WebStorage/WebViewDatabase here
                // for :incognito or :sandbox.<color> because those singletons belong to :main's app_webview.
                withContext(ioDispatcher) {
                    when (val termination = terminateIsolatedSandboxFn(sandbox)) {
                        is ProcessTerminationResult.TimedOut -> {
                            throw IllegalStateException(
                                "Timed out waiting for ${sandbox.name} process (${termination.remainingPids.joinToString()}) to exit",
                            )
                        }
                        is ProcessTerminationResult.NotRunning,
                        is ProcessTerminationResult.Terminated -> {
                            clearIsolatedSandboxFiles(
                                dataDir = dataDirProvider(),
                                cacheDir = cacheDirProvider(),
                                sandbox = sandbox,
                            )
                            if (sandbox.colorName != null) {
                                IncognitoDataCleaner.clearEphemeralDownloadsDir(cacheDirProvider(), sandbox.suffix)
                            }
                            val sandboxId = SandboxId.BuiltIn(sandbox)
                            runMigrationSafely()
                            clearSslOverridesForSandboxFn(sandboxId)
                            clearSandboxActivityByIdFn(sandboxId)
                        }
                    }
                }
            }
        }
        Result.success(Unit)
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        Result.failure(t)
    }

    override suspend fun clearSandboxStorageForId(sandboxId: SandboxId): Result<Unit> = when (sandboxId) {
        is SandboxId.BuiltIn -> clearSandboxStorage(sandboxId.sandbox)
        is SandboxId.CustomProfile -> try {
            val profileId = sandboxId.profileId
            withContext(ioDispatcher) {
                closeCustomProfileTasksFn(profileId).let { }
                val remainingHosts = AndroidWebDataCleanerGateway.awaitCustomProfileHostZero(
                    profileId = profileId,
                    activeHostCountFn = activeCustomProfileHostCountFn,
                    timeoutMs = hostExitTimeoutMs,
                    pollIntervalMs = hostExitPollIntervalMs,
                    monotonicClockMs = monotonicClockMs,
                    delayFn = delayFn,
                )
                check(remainingHosts <= 0) {
                    "Cannot clear $profileId while $remainingHosts BrowserActivity host(s) remain active"
                }
            }
            if (isMultiProfileSupportedFn()) {
                withContext(mainDispatcher) {
                    AndroidWebDataCleanerGateway.deleteWebViewProfileIfInactiveOnMain(
                        profileId = profileId,
                        activeHostCountFn = activeCustomProfileHostCountFn,
                        activeProfileUseCountFn = activeWebViewProfileUseCountFn,
                        deleteWebViewProfileFn = deleteWebViewProfileFn,
                    )
                }
            }
            withContext(ioDispatcher) {
                IncognitoDataCleaner.clearEphemeralDownloadsDir(cacheDirProvider(), profileId)
                runMigrationSafely()
                clearSslOverridesForSandboxFn(sandboxId)
                clearSandboxActivityByIdFn(sandboxId)
            }
            Result.success(Unit)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    private suspend fun runMigrationSafely() {
        try {
            ensureMigratedFn?.invoke()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Best-effort migration before clearing v2 rows.
        }
    }

    override suspend fun stopSandboxProcess(sandbox: Sandbox): Result<Boolean> {
        if (sandbox == Sandbox.DEFAULT) {
            return Result.failure(IllegalArgumentException("Cannot stop default sandbox process"))
        }
        return try {
            withContext(ioDispatcher) {
                when (val termination = terminateIsolatedSandboxFn(sandbox)) {
                    is ProcessTerminationResult.Terminated -> {
                        runMigrationSafely()
                        clearSandboxActivityFn(sandbox)
                        Result.success(true)
                    }
                    ProcessTerminationResult.NotRunning -> {
                        runMigrationSafely()
                        clearSandboxActivityFn(sandbox)
                        Result.success(false)
                    }
                    is ProcessTerminationResult.TimedOut -> {
                        Result.failure(
                            IllegalStateException(
                                "Timed out waiting for ${sandbox.name} process (${termination.remainingPids.joinToString()}) to stop",
                            ),
                        )
                    }
                }
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    override suspend fun reapIdleSandboxProcesses(): Result<SandboxReapReport> = try {
        withContext(ioDispatcher) {
            Result.success(reapIdleSandboxesFn())
        }
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        Result.failure(t)
    }

    internal companion object {
        /** Computes storage bytes for [sandbox] across its `app_webview*` directory and isolated cache partition. */
        internal fun computeSandboxStorageBytes(
            dataDir: File,
            cacheDir: File,
            sandbox: Sandbox,
        ): Long = SandboxFilesystemCleaner.computeSandboxStorageBytes(dataDir, cacheDir, sandbox)

        /** Computes storage bytes for custom container [profileId] across `WebViewProfile_<profileId>` and `ephemeral_downloads/<safe_key>`. */
        internal fun computeCustomProfileStorageBytes(
            dataDir: File,
            cacheDir: File,
            profileId: String,
        ): Long = SandboxFilesystemCleaner.computeCustomProfileStorageBytes(dataDir, cacheDir, profileId)

        /** Clears `:main` caches only, leaving `cache/sandboxes/`, `data/app_webview`, and `databases/` untouched. */
        internal fun clearDefaultMainCaches(cacheDir: File) =
            SandboxFilesystemCleaner.clearMainCacheEntries(cacheDir)

        /**
         * Canonically validates and symlink-safely deletes `dataDir/app_webview_<suffix>` and the
         * isolated sandbox's `cacheDir/sandboxes/<suffix>` directory (`:incognito` or `:sandbox.<color>`).
         */
        internal fun clearIsolatedSandboxFiles(
            dataDir: File,
            cacheDir: File,
            sandbox: Sandbox,
        ) = SandboxFilesystemCleaner.clearIsolatedSandboxFiles(dataDir, cacheDir, sandbox)
    }
}
