package ai.id.vasperalabs.litebox

import android.annotation.SuppressLint
import android.app.Application
import android.content.ComponentCallbacks2
import android.content.Context
import android.util.Log
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewFeature
import androidx.work.Configuration
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.request.CachePolicy
import ai.id.vasperalabs.litebox.core.database.DatabaseFactory
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.model.SandboxPolicy
import ai.id.vasperalabs.litebox.core.model.SandboxReapTrigger
import ai.id.vasperalabs.litebox.core.rustbridge.ProcessGuard
import ai.id.vasperalabs.litebox.core.webview.IncognitoDataCleaner
import ai.id.vasperalabs.litebox.core.webview.WebViewProfileRegistry
import ai.id.vasperalabs.litebox.di.LiteBoxAppContainer
import ai.id.vasperalabs.litebox.routing.SandboxActivityMapper
import ai.id.vasperalabs.litebox.routing.StartupPolicySnapshot
import ai.id.vasperalabs.litebox.routing.StartupPolicySnapshotStore
import ai.id.vasperalabs.litebox.workers.LiteBoxWorkerFactory
import ai.id.vasperalabs.litebox.workers.WorkScheduler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Multi-process LiteBox [Application] guarding `:phoenix`, WebView suffixes, and `:main`-only WorkManager startup. */
class LiteBoxApplication : Application(), Configuration.Provider, SingletonImageLoader.Factory {
    internal val applicationScope: CoroutineScope by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        CoroutineScope(SupervisorJob() + Dispatchers.Default)
    }

    private val appContainerLazy = lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
        ProcessGuard.requireNonPhoenix("LiteBoxAppContainer")
        LiteBoxAppContainer(this)
    }

    /** Lazily instantiated dependency container for non-`:phoenix` processes. */
    val appContainer: LiteBoxAppContainer by appContainerLazy

    override val workManagerConfiguration: Configuration
        get() {
            ProcessGuard.requireNonPhoenix("WorkManagerConfiguration")
            return Configuration.Builder()
                .setDefaultProcessName(packageName)
                .setWorkerFactory(LiteBoxWorkerFactory { appContainer })
                .build()
        }

    override fun newImageLoader(context: Context): ImageLoader =
        resolveImageLoaderSafely(
            isPhoenix = ProcessGuard.isCurrentProcessPhoenix(),
            fallbackProvider = {
                ImageLoader.Builder(context)
                    .diskCache(null)
                    .diskCachePolicy(CachePolicy.DISABLED)
                    .build()
            },
            containerProvider = { appContainer.imageLoader },
        )

    override fun onCreate() {
        super.onCreate()
        val processName = getProcessName()
        if (ProcessGuard.isPhoenixProcess(processName)) {
            return
        }

        val suffix = processName.removePrefix(packageName).removePrefix(":")
        val sandbox = Sandbox.fromProcessSuffix(suffix)
        if (sandbox == Sandbox.INCOGNITO) {
            IncognitoDataCleaner.sweepStaleIncognitoStorageSync(dataDir = dataDir, cacheDir = cacheDir)
        } else if (sandbox.colorName != null) {
            val hasDb = getDatabasePath(DatabaseFactory.LITEBOX_DB_NAME).exists()
            val snapshot = if (hasDb) StartupPolicySnapshotStore.readOrNull(filesDir) else null
            when (
                resolveColoredSandboxStartupAction(
                    sandbox = sandbox,
                    hasLiteBoxDb = hasDb,
                    snapshot = snapshot,
                    hasStaleDiskStorage = {
                        IncognitoDataCleaner.hasStaleColoredSandboxStorage(
                            dataDir = dataDir,
                            cacheDir = cacheDir,
                            sandbox = sandbox,
                        )
                    },
                    isEphemeralDbSync = { target ->
                        appContainer.sandboxPolicyRepository.isEphemeralSync(SandboxId.BuiltIn(target))
                    },
                )
            ) {
                ColoredSandboxStartupAction.SKIP_ALL -> Unit
                ColoredSandboxStartupAction.SWEEP_SYNC_AND_CLEAR_SSL -> {
                    IncognitoDataCleaner.sweepStaleEphemeralColoredSandboxSync(
                        dataDir = dataDir,
                        cacheDir = cacheDir,
                        sandbox = sandbox,
                    )
                    launchStartupEphemeralSslCleanup(
                        sandbox = sandbox,
                        scope = applicationScope,
                        registerJob = appContainer::registerStartupEphemeralSslCleanup,
                        migrateIfNeeded = { appContainer.storageV2Migrator.migrateIfNeeded() },
                        clearSslOverrides = { sandboxId ->
                            appContainer.sslOverrideRepositoryStore.clearForSandbox(sandboxId)
                        },
                    )
                }
                ColoredSandboxStartupAction.CHECK_SSL_ONLY_ASYNC -> {
                    launchConditionalStartupEphemeralSslCleanup(
                        sandbox = sandbox,
                        scope = applicationScope,
                        registerJob = appContainer::registerStartupEphemeralSslCleanup,
                        isEphemeralAsync = { target ->
                            appContainer.sandboxPolicyRepository.isEphemeralSync(SandboxId.BuiltIn(target))
                        },
                        migrateIfNeeded = { appContainer.storageV2Migrator.migrateIfNeeded() },
                        clearSslOverrides = { sandboxId ->
                            appContainer.sslOverrideRepositoryStore.clearForSandbox(sandboxId)
                        },
                    )
                }
            }
        }
        if (sandbox.suffix.isNotEmpty()) {
            WebView.setDataDirectorySuffix(sandbox.suffix)
        }

        // Eagerly resolve container outside :phoenix; internal DB/network/WorkManager handles stay lazy.
        appContainer

        if (WorkScheduler.shouldSchedulePeriodicWork(processName, packageName) &&
            WorkScheduler.shouldSchedulePeriodicWork(sandbox)
        ) {
            applicationScope.launch(Dispatchers.IO) {
                runStartupStepSafely(
                    failureMessage = "Storage v2 migration failed",
                    action = { appContainer.storageV2Migrator.migrateIfNeeded() },
                )
                runStartupStepSafely(
                    failureMessage = "Startup policy snapshot backfill failed",
                    action = { appContainer.backfillStartupPolicySnapshotIfMissing() },
                )
                runStartupStepSafely(
                    failureMessage = "Content blocker hydration warmup failed",
                    action = { appContainer.contentBlockerHydrator.ensureHydrated() },
                )
                runStartupStepSafely(
                    failureMessage = "Bundled User-Agent migration failed",
                    action = { appContainer.appUpgradeCoordinator.migrateBundledUserAgentsIfNeeded() },
                )
                scheduleStartupWorkSafely(
                    schedule = { appContainer.workScheduler.scheduleStartupPeriodicWork() },
                )
                runStartupStepSafely(
                    failureMessage = "Stale ephemeral custom profile sweep failed",
                    action = {
                        sweepStaleEphemeralCustomProfiles(
                            isMultiProfileSupported = {
                                runCatching {
                                    WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
                                }.getOrDefault(false)
                            },
                            loadPolicies = { appContainer.sandboxPolicyRepository.observeAllPolicies().first() },
                            activeTaskCountFn = { profileId ->
                                SandboxActivityMapper.countCustomProfileTasks(this@LiteBoxApplication, profileId)
                            },
                            activeHostCountFn = BrowserActivity.Companion::activeHostCountFor,
                            deleteProfileOnMain = ::deleteWebViewProfileIfUnusedOnMain,
                            clearDownloads = { profileId ->
                                IncognitoDataCleaner.clearEphemeralDownloadsDir(cacheDir, profileId)
                            },
                            clearSslOverrides = { sandboxId ->
                                appContainer.sslOverrideRepositoryStore.clearForSandbox(sandboxId)
                            },
                        )
                    },
                )
                runStartupStepSafely(
                    failureMessage = "Stale ephemeral default sandbox sweep failed",
                    action = {
                        sweepStaleEphemeralDefaultSandbox(
                            isDefaultEphemeral = {
                                appContainer.sandboxPolicyRepository.isEphemeralSync(
                                    SandboxId.BuiltIn(Sandbox.DEFAULT),
                                )
                            },
                            activeTaskCountFn = {
                                SandboxActivityMapper.countSandboxTasks(this@LiteBoxApplication, Sandbox.DEFAULT)
                            },
                            activeHostCountFn = {
                                BrowserActivity.activeHostCountFor(SandboxId.BuiltIn(Sandbox.DEFAULT))
                            },
                            clearDefaultWebKitStateOnMain = ::clearDefaultWebKitStateOnMain,
                            clearDownloads = {
                                IncognitoDataCleaner.clearEphemeralDownloadsDir(
                                    cacheDir = cacheDir,
                                    storageKey = Sandbox.DEFAULT.suffix,
                                )
                            },
                            clearSslOverrides = {
                                appContainer.sslOverrideRepositoryStore.clearForSandbox(
                                    SandboxId.BuiltIn(Sandbox.DEFAULT),
                                )
                            },
                        )
                    },
                )
            }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (ProcessGuard.isCurrentProcessPhoenix() || !appContainerLazy.isInitialized()) {
            return
        }
        if (appContainer.processSandbox != Sandbox.DEFAULT) {
            return
        }
        val trigger = classifyTrimMemoryTrigger(level) ?: return
        applicationScope.launch(Dispatchers.IO) {
            runStartupStepSafely(
                failureMessage = "Trim-memory sandbox reaping failed",
                action = { appContainer.sandboxIdleReaper.reap(trigger) },
            )
        }
    }

    /** Decision for cold-start colored sandbox initialization without unnecessary Main-thread SQLite opens. */
    internal enum class ColoredSandboxStartupAction {
        SKIP_ALL,
        SWEEP_SYNC_AND_CLEAR_SSL,
        CHECK_SSL_ONLY_ASYNC,
    }

    internal companion object {
        private const val TAG = "LiteBoxApplication"

        /** Classifies `ComponentCallbacks2` trim levels into [SandboxReapTrigger]s, ignoring UI-hidden signals. */
        @Suppress("DEPRECATION")
        internal fun classifyTrimMemoryTrigger(level: Int): SandboxReapTrigger? = when (level) {
            ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW,
            ComponentCallbacks2.TRIM_MEMORY_BACKGROUND,
            ComponentCallbacks2.TRIM_MEMORY_MODERATE,
            -> SandboxReapTrigger.MemoryPressure(critical = false)

            ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL,
            ComponentCallbacks2.TRIM_MEMORY_COMPLETE,
            -> SandboxReapTrigger.MemoryPressure(critical = true)

            else -> null
        }

        /** Resolves cold-start sweep vs async SSL check vs complete bypass for colored sandbox processes. */
        internal fun resolveColoredSandboxStartupAction(
            sandbox: Sandbox,
            hasLiteBoxDb: Boolean,
            snapshot: StartupPolicySnapshot?,
            hasStaleDiskStorage: () -> Boolean,
            isEphemeralDbSync: (Sandbox) -> Boolean,
        ): ColoredSandboxStartupAction {
            if (sandbox == Sandbox.DEFAULT || sandbox == Sandbox.INCOGNITO || sandbox.colorName == null) {
                return ColoredSandboxStartupAction.SKIP_ALL
            }
            if (!hasLiteBoxDb) {
                return ColoredSandboxStartupAction.SKIP_ALL
            }
            if (snapshot != null) {
                return if (snapshot.isEphemeral(sandbox)) {
                    ColoredSandboxStartupAction.SWEEP_SYNC_AND_CLEAR_SSL
                } else {
                    ColoredSandboxStartupAction.SKIP_ALL
                }
            }
            if (!hasStaleDiskStorage()) {
                return ColoredSandboxStartupAction.CHECK_SSL_ONLY_ASYNC
            }
            return if (shouldSweepEphemeralColoredSandboxOnStartup(sandbox, isEphemeralDbSync)) {
                ColoredSandboxStartupAction.SWEEP_SYNC_AND_CLEAR_SSL
            } else {
                ColoredSandboxStartupAction.SKIP_ALL
            }
        }

        /** Returns `true` when [sandbox] is a colored OS-isolated sandbox marked ephemeral by policy. */
        internal fun shouldSweepEphemeralColoredSandboxOnStartup(
            sandbox: Sandbox,
            isEphemeralFn: (Sandbox) -> Boolean,
        ): Boolean {
            if (sandbox == Sandbox.DEFAULT || sandbox == Sandbox.INCOGNITO || sandbox.colorName == null) {
                return false
            }
            return try {
                isEphemeralFn(sandbox)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                false
            }
        }

        /** Filters [policies] to ephemeral `CustomProfile` IDs with zero active tasks and zero live hosts. */
        internal fun selectStaleEphemeralCustomProfileIds(
            policies: List<SandboxPolicy>,
            activeTaskCountFn: (String) -> Int,
            activeHostCountFn: (String) -> Int,
        ): List<String> = policies
            .asSequence()
            .filter { it.ephemeral }
            .mapNotNull { it.sandboxId as? SandboxId.CustomProfile }
            .map { it.profileId }
            .distinct()
            .filter { profileId ->
                activeTaskCountFn(profileId) <= 0 && activeHostCountFn(profileId) <= 0
            }
            .toList()

        /**
         * Sweeps crash-residue state for ephemeral `CustomProfile`s with zero live tasks/hosts:
         * deletes WebView profile on [mainDispatcher] (when `MULTI_PROFILE` supported), then wipes
         * `ephemeral_downloads` and `SslOverride` rows on [ioDispatcher].
         */
        internal suspend fun sweepStaleEphemeralCustomProfiles(
            isMultiProfileSupported: () -> Boolean,
            loadPolicies: suspend () -> List<SandboxPolicy>,
            activeTaskCountFn: (String) -> Int,
            activeHostCountFn: (String) -> Int,
            deleteProfileOnMain: (String) -> Boolean,
            clearDownloads: (String) -> Unit,
            clearSslOverrides: suspend (SandboxId.CustomProfile) -> Unit,
            ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
            mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
        ) {
            val policies = withContext(ioDispatcher) { loadPolicies() }
            val staleIds = selectStaleEphemeralCustomProfileIds(
                policies = policies,
                activeTaskCountFn = activeTaskCountFn,
                activeHostCountFn = activeHostCountFn,
            )
            if (staleIds.isEmpty()) return

            val multiProfileSupported = isMultiProfileSupported()
            if (multiProfileSupported) {
                withContext(mainDispatcher) {
                    for (profileId in staleIds) {
                        if (activeTaskCountFn(profileId) <= 0 && activeHostCountFn(profileId) <= 0) {
                            try {
                                deleteProfileOnMain(profileId).let { }
                            } catch (_: Throwable) {
                            }
                        }
                    }
                }
            }

            withContext(ioDispatcher) {
                for (profileId in staleIds) {
                    try {
                        clearDownloads(profileId)
                    } catch (_: Throwable) {
                    }
                    clearSslOverrides(SandboxId.CustomProfile(profileId))
                }
            }
        }

        /**
         * Sweeps crash-residue state for ephemeral `Sandbox.DEFAULT` when zero `DEFAULT` tasks and
         * hosts are active: clears default `WebStorage`/`CookieManager` on [mainDispatcher] (never
         * touching `ProfileStore` custom profiles), then wipes `ephemeral_downloads` and `SslOverride`
         * rows on [ioDispatcher].
         */
        internal suspend fun sweepStaleEphemeralDefaultSandbox(
            isDefaultEphemeral: suspend () -> Boolean,
            activeTaskCountFn: () -> Int,
            activeHostCountFn: () -> Int,
            clearDefaultWebKitStateOnMain: () -> Unit,
            clearDownloads: () -> Unit,
            clearSslOverrides: suspend () -> Unit,
            ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
            mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
        ) {
            val shouldSweep = withContext(ioDispatcher) {
                isDefaultEphemeral() && activeTaskCountFn() <= 0 && activeHostCountFn() <= 0
            }
            if (!shouldSweep) return

            val clearedOnMain = withContext(mainDispatcher) {
                if (activeTaskCountFn() <= 0 && activeHostCountFn() <= 0) {
                    try {
                        clearDefaultWebKitStateOnMain()
                    } catch (_: Throwable) {
                    }
                    true
                } else {
                    false
                }
            }
            if (!clearedOnMain) return

            withContext(ioDispatcher) {
                try {
                    clearDownloads()
                } catch (_: Throwable) {
                }
                clearSslOverrides()
            }
        }

        private fun clearDefaultWebKitStateOnMain() {
            try {
                WebStorage.getInstance().deleteAllData()
            } catch (_: Throwable) {
            }
            try {
                CookieManager.getInstance().apply {
                    removeAllCookies(null)
                    flush()
                }
            } catch (_: Throwable) {
            }
        }

        @SuppressLint("RequiresFeature")
        private fun deleteWebViewProfileIfUnusedOnMain(profileId: String): Boolean {
            if (WebViewProfileRegistry.activeUseCount(profileId) > 0) return false
            return runCatching { ProfileStore.getInstance().deleteProfile(profileId) }.getOrDefault(false)
        }

        /** Bypasses [LiteBoxAppContainer] in `:phoenix` so Coil 3 never triggers DB/WorkManager startup. */
        internal fun resolveImageLoaderSafely(
            isPhoenix: Boolean,
            fallbackProvider: () -> ImageLoader,
            containerProvider: () -> ImageLoader,
        ): ImageLoader = if (isPhoenix) fallbackProvider() else containerProvider()

        /** Runs startup periodic scheduling inside a cancellation-safe guard, logging non-fatal failures in debug builds. */
        internal suspend fun scheduleStartupWorkSafely(
            schedule: suspend () -> Unit,
            isDebug: Boolean = BuildConfig.DEBUG,
            logWarning: (String, String, Throwable) -> Unit = { tag, message, throwable ->
                Log.w(tag, message, throwable)
            },
        ) {
            runStartupStepSafely(
                failureMessage = "Startup periodic scheduling failed",
                action = schedule,
                isDebug = isDebug,
                logWarning = logWarning,
            )
        }

        /** Executes a startup background step inside a cancellation-safe guard, logging non-fatal failures in debug builds. */
        internal suspend fun runStartupStepSafely(
            failureMessage: String,
            action: suspend () -> Unit,
            isDebug: Boolean = BuildConfig.DEBUG,
            logWarning: (String, String, Throwable) -> Unit = { tag, message, throwable ->
                Log.w(tag, message, throwable)
            },
        ) {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                if (isDebug) {
                    logWarning(TAG, failureMessage, t)
                }
            }
        }

        /**
         * Launches and synchronously registers the cold-start ephemeral colored-sandbox SSL cleanup
         * job (running v2 migration prior to clearing [sandbox]'s SSL overrides).
         */
        internal fun launchStartupEphemeralSslCleanup(
            sandbox: Sandbox,
            scope: CoroutineScope,
            registerJob: (Job) -> Unit,
            migrateIfNeeded: suspend () -> Unit,
            clearSslOverrides: suspend (SandboxId) -> Unit,
            ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
            isDebug: Boolean = BuildConfig.DEBUG,
            logWarning: (String, String, Throwable) -> Unit = { tag, message, throwable ->
                Log.w(tag, message, throwable)
            },
        ): Job {
            val job = scope.launch(ioDispatcher, start = CoroutineStart.LAZY) {
                runStartupStepSafely(
                    failureMessage = "Storage v2 migration failed",
                    action = migrateIfNeeded,
                    isDebug = isDebug,
                    logWarning = logWarning,
                )
                runStartupStepSafely(
                    failureMessage = "Ephemeral colored sandbox SSL cleanup failed",
                    action = { clearSslOverrides(SandboxId.BuiltIn(sandbox)) },
                    isDebug = isDebug,
                    logWarning = logWarning,
                )
            }
            registerJob(job)
            job.start()
            return job
        }
        /**
         * Launches and synchronously registers the cold-start ephemeral colored-sandbox SSL cleanup
         * job when snapshot was absent and disk had no stale directories (checking `ephemeral` off-Main).
         */
        internal fun launchConditionalStartupEphemeralSslCleanup(
            sandbox: Sandbox,
            scope: CoroutineScope,
            registerJob: (Job) -> Unit,
            isEphemeralAsync: suspend (Sandbox) -> Boolean,
            migrateIfNeeded: suspend () -> Unit,
            clearSslOverrides: suspend (SandboxId) -> Unit,
            ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
            isDebug: Boolean = BuildConfig.DEBUG,
            logWarning: (String, String, Throwable) -> Unit = { tag, message, throwable ->
                Log.w(tag, message, throwable)
            },
        ): Job {
            val job = scope.launch(ioDispatcher, start = CoroutineStart.LAZY) {
                var ephemeral = false
                runStartupStepSafely(
                    failureMessage = "Ephemeral colored sandbox check failed",
                    action = { ephemeral = isEphemeralAsync(sandbox) },
                    isDebug = isDebug,
                    logWarning = logWarning,
                )
                if (!ephemeral) return@launch
                runStartupStepSafely(
                    failureMessage = "Storage v2 migration failed",
                    action = migrateIfNeeded,
                    isDebug = isDebug,
                    logWarning = logWarning,
                )
                runStartupStepSafely(
                    failureMessage = "Ephemeral colored sandbox SSL cleanup failed",
                    action = { clearSslOverrides(SandboxId.BuiltIn(sandbox)) },
                    isDebug = isDebug,
                    logWarning = logWarning,
                )
            }
            registerJob(job)
            job.start()
            return job
        }
    }
}
