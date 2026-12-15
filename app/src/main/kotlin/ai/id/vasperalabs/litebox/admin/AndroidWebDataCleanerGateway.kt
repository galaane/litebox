package ai.id.vasperalabs.litebox.admin

import android.annotation.SuppressLint
import android.content.Context
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewFeature
import ai.id.vasperalabs.litebox.core.database.SandboxActivityRepository
import ai.id.vasperalabs.litebox.core.database.SandboxPolicyRepository
import ai.id.vasperalabs.litebox.core.database.SslOverrideRepositoryStore
import ai.id.vasperalabs.litebox.core.domain.runCancellableCatching
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.webview.IncognitoDataCleaner
import ai.id.vasperalabs.litebox.core.webview.WebViewProfileRegistry
import ai.id.vasperalabs.litebox.feature.admin.WebDataCleanerGateway
import ai.id.vasperalabs.litebox.routing.ProcessTerminationResult
import ai.id.vasperalabs.litebox.routing.SandboxActivityMapper
import ai.id.vasperalabs.litebox.routing.SandboxProcessController
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Android implementation of [WebDataCleanerGateway] enforcing User Decision #2 across `:main`,
 * all 20 colored OS sandboxes, and all `CustomProfile` containers while strictly preserving
 * container definitions, policies, domain rules, and SQLite `databases/`.
 */
class AndroidWebDataCleanerGateway internal constructor(
    private val ioDispatcher: CoroutineDispatcher,
    private val mainDispatcher: CoroutineDispatcher,
    private val dataDirProvider: () -> File,
    private val cacheDirProvider: () -> File,
    private val codeCacheDirProvider: () -> File?,
    private val clearDefaultWebKitStateFn: () -> Unit,
    private val terminateIsolatedSandboxFn: suspend (Sandbox) -> ProcessTerminationResult,
    private val clearSandboxActivityFn: suspend (Sandbox) -> Unit,
    private val getCustomProfileIdsFn: suspend () -> List<String> = { emptyList() },
    private val closeCustomProfileTasksFn: (profileId: String) -> Int = { 0 },
    private val activeCustomProfileHostCountFn: (profileId: String) -> Int = { 0 },
    private val deleteWebViewProfileFn: (profileId: String) -> Boolean = { false },
    private val isMultiProfileSupportedFn: () -> Boolean = { false },
    private val clearSslOverridesForSandboxFn: suspend (SandboxId) -> Unit = {},
    private val clearSandboxActivityByIdFn: suspend (SandboxId) -> Unit = { id ->
        if (id is SandboxId.BuiltIn) clearSandboxActivityFn(id.sandbox)
    },
    private val ensureMigratedFn: (suspend () -> Unit)? = null,
    private val hostExitTimeoutMs: Long = DEFAULT_HOST_EXIT_TIMEOUT_MS,
    private val hostExitPollIntervalMs: Long = DEFAULT_HOST_EXIT_POLL_INTERVAL_MS,
    private val monotonicClockMs: () -> Long = DEFAULT_MONOTONIC_CLOCK_MS,
    private val delayFn: (suspend (Long) -> Unit)? = null,
    private val activeWebViewProfileUseCountFn: (profileId: String) -> Int = WebViewProfileRegistry::activeUseCount,
) : WebDataCleanerGateway {
    constructor(
        context: Context,
        processController: SandboxProcessController = SandboxProcessController(context),
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
        sandboxPolicyRepository: SandboxPolicyRepository? = null,
        sslOverrideRepositoryStore: SslOverrideRepositoryStore? = null,
        sandboxActivityRepository: SandboxActivityRepository? = null,
        activeCustomProfileHostCountFn: (profileId: String) -> Int = { 0 },
        closeCustomProfileTasksFn: (profileId: String) -> Int = { profileId ->
            SandboxActivityMapper.closeCustomProfileTasks(context, profileId)
        },
        deleteWebViewProfileFn: (profileId: String) -> Boolean = ::deleteWebViewProfileSafely,
        isMultiProfileSupportedFn: () -> Boolean = ::isMultiProfileSupportedSafely,
        ensureMigratedFn: (suspend () -> Unit)? = null,
    ) : this(
        ioDispatcher = ioDispatcher,
        mainDispatcher = mainDispatcher,
        dataDirProvider = { (context.applicationContext ?: context).dataDir },
        cacheDirProvider = { (context.applicationContext ?: context).cacheDir },
        codeCacheDirProvider = { (context.applicationContext ?: context).codeCacheDir },
        clearDefaultWebKitStateFn = SandboxFilesystemCleaner::clearDefaultWebKitState,
        terminateIsolatedSandboxFn = { sandbox ->
            processController.terminateIsolatedSandboxProcess(sandbox)
        },
        clearSandboxActivityFn = { sandbox ->
            sandboxActivityRepository?.clearSandbox(sandbox)
        },
        getCustomProfileIdsFn = {
            sandboxPolicyRepository?.getCustomProfiles()?.map { it.profileId }.orEmpty()
        },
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

    override suspend fun clearGlobalCache(): Result<Unit> = withContext(ioDispatcher) {
        runCancellableCatching {
            clearGlobalCacheDirectories(
                cacheDir = cacheDirProvider(),
                codeCacheDir = codeCacheDirProvider(),
            )
        }
    }

    override suspend fun clearGlobalCookiesAndSiteData(): Result<Unit> = runCancellableCatching {
        withContext(mainDispatcher) {
            clearDefaultWebKitStateFn()
        }
        val failures = withContext(ioDispatcher) {
            // Best-effort migration before clearing v2 rows.
            runCancellableCatching { ensureMigratedFn?.invoke() }

            val dataDir = dataDirProvider()
            val cacheDir = cacheDirProvider()
            val timedOut = mutableListOf<Sandbox>()
            val failedProfiles = mutableListOf<String>()

            IncognitoDataCleaner.clearEphemeralDownloadsDir(cacheDir, Sandbox.DEFAULT.suffix)
            IncognitoDataCleaner.clearEphemeralDownloadsDir(cacheDir, SandboxId.DEFAULT_ROUTE_KEY)
            clearSslOverridesForSandboxFn(SandboxId.BuiltIn(Sandbox.DEFAULT))

            for (sandbox in Sandbox.entries) {
                if (sandbox.colorName == null) continue
                when (terminateIsolatedSandboxFn(sandbox)) {
                    is ProcessTerminationResult.TimedOut -> {
                        timedOut += sandbox
                    }
                    is ProcessTerminationResult.NotRunning,
                    is ProcessTerminationResult.Terminated -> {
                        resolveColoredSandboxWebViewTarget(dataDir, sandbox)?.let { target ->
                            deleteRecursivelySafely(target, dataDir)
                        }
                        IncognitoDataCleaner.clearEphemeralDownloadsDir(cacheDir, sandbox.suffix)
                        val sandboxId = SandboxId.BuiltIn(sandbox)
                        clearSandboxActivityByIdFn(sandboxId)
                        clearSslOverridesForSandboxFn(sandboxId)
                    }
                }
            }

            val customProfileIds = getCustomProfileIdsFn()
            for (profileId in customProfileIds) {
                if (!SandboxId.isValidCustomProfileId(profileId)) continue
                closeCustomProfileTasksFn(profileId).let { }
                val remainingHosts = awaitCustomProfileHostZero(
                    profileId = profileId,
                    activeHostCountFn = activeCustomProfileHostCountFn,
                    timeoutMs = hostExitTimeoutMs,
                    pollIntervalMs = hostExitPollIntervalMs,
                    monotonicClockMs = monotonicClockMs,
                    delayFn = delayFn,
                )
                if (remainingHosts > 0) {
                    failedProfiles += "$profileId (activeHostCount=$remainingHosts)"
                    continue
                }
                if (isMultiProfileSupportedFn()) {
                    val deleteError = runCancellableCatching {
                        withContext(mainDispatcher) {
                            deleteWebViewProfileIfInactiveOnMain(
                                profileId = profileId,
                                activeHostCountFn = activeCustomProfileHostCountFn,
                                activeProfileUseCountFn = activeWebViewProfileUseCountFn,
                                deleteWebViewProfileFn = deleteWebViewProfileFn,
                            )
                        }
                    }.exceptionOrNull()
                    if (deleteError != null) {
                        failedProfiles += "$profileId (${deleteError.message ?: deleteError::class.simpleName})"
                        continue
                    }
                }
                val profileSandboxId = SandboxId.CustomProfile(profileId)
                IncognitoDataCleaner.clearEphemeralDownloadsDir(cacheDir, profileId)
                clearSslOverridesForSandboxFn(profileSandboxId)
                clearSandboxActivityByIdFn(profileSandboxId)
            }

            timedOut to failedProfiles
        }
        val (timedOutSandboxes, failedCustomProfiles) = failures
        if (timedOutSandboxes.isNotEmpty() || failedCustomProfiles.isNotEmpty()) {
            val parts = buildList {
                if (timedOutSandboxes.isNotEmpty()) {
                    add("Timed out stopping colored sandbox(es): ${timedOutSandboxes.joinToString { it.suffix }}")
                }
                if (failedCustomProfiles.isNotEmpty()) {
                    add("Failed clearing custom profile(s): ${failedCustomProfiles.joinToString()}")
                }
            }
            throw IllegalStateException(parts.joinToString("; "))
        }
    }

    override suspend fun computeTotalCacheBytes(): Long = withContext(ioDispatcher) {
        computeTotalCacheBytes(
            cacheDir = cacheDirProvider(),
            codeCacheDir = codeCacheDirProvider(),
        )
    }

    internal companion object {
        internal const val SANDBOXES_DIR_NAME: String = SandboxFilesystemCleaner.SANDBOXES_DIR_NAME
        internal const val PROXIED_DOWNLOADS_DIR_NAME: String = SandboxFilesystemCleaner.PROXIED_DOWNLOADS_DIR_NAME
        internal const val MAIN_APP_WEBVIEW_DIR_NAME: String = SandboxFilesystemCleaner.MAIN_APP_WEBVIEW_DIR_NAME
        internal const val APP_WEBVIEW_PREFIX: String = SandboxFilesystemCleaner.APP_WEBVIEW_PREFIX
        internal const val CUSTOM_PROFILE_WEBVIEW_DIR_PREFIX: String =
            SandboxFilesystemCleaner.CUSTOM_PROFILE_WEBVIEW_DIR_PREFIX
        internal const val DEFAULT_HOST_EXIT_TIMEOUT_MS: Long = 1_500L
        internal const val DEFAULT_HOST_EXIT_POLL_INTERVAL_MS: Long = 50L
        internal val DEFAULT_MONOTONIC_CLOCK_MS: () -> Long = { System.nanoTime() / 1_000_000L }

        /**
         * Polls [activeHostCountFn] for [profileId] until `<= 0` or [timeoutMs] elapses after
         * asynchronous `finishAndRemoveTask()` teardown, returning the final observed host count.
         */
        internal suspend fun awaitCustomProfileHostZero(
            profileId: String,
            activeHostCountFn: (profileId: String) -> Int,
            timeoutMs: Long = DEFAULT_HOST_EXIT_TIMEOUT_MS,
            pollIntervalMs: Long = DEFAULT_HOST_EXIT_POLL_INTERVAL_MS,
            monotonicClockMs: () -> Long = DEFAULT_MONOTONIC_CLOCK_MS,
            delayFn: (suspend (Long) -> Unit)? = null,
        ): Int {
            val initialRemaining = activeHostCountFn(profileId)
            if (initialRemaining <= 0) return 0

            val boundedTimeoutMs = timeoutMs.coerceAtLeast(0L)
            val boundedPollMs = pollIntervalMs.coerceAtLeast(1L)
            val startMs = monotonicClockMs()
            var waitedMs = 0L

            while (true) {
                val remaining = activeHostCountFn(profileId)
                if (remaining <= 0) return 0
                val clockElapsed = (monotonicClockMs() - startMs).coerceAtLeast(0L)
                val elapsed = maxOf(clockElapsed, waitedMs)
                if (elapsed >= boundedTimeoutMs) return remaining
                val stepMs = minOf(boundedPollMs, (boundedTimeoutMs - elapsed).coerceAtLeast(1L))
                if (delayFn != null) delayFn(stepMs) else delay(stepMs)
                waitedMs += stepMs
            }
        }

        internal fun isMultiProfileSupportedSafely(): Boolean = runCatching {
            WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
        }.getOrDefault(false)

        @SuppressLint("RequiresFeature")
        internal fun deleteWebViewProfileSafely(profileId: String): Boolean =
            ProfileStore.getInstance().deleteProfile(profileId)

        /** Re-checks host and WebView use counts on the Main thread before deleting [profileId]. */
        internal fun deleteWebViewProfileIfInactiveOnMain(
            profileId: String,
            activeHostCountFn: (profileId: String) -> Int,
            activeProfileUseCountFn: (profileId: String) -> Int,
            deleteWebViewProfileFn: (profileId: String) -> Boolean,
        ): Boolean {
            val liveHosts = activeHostCountFn(profileId)
            val liveWebViews = activeProfileUseCountFn(profileId)
            check(liveHosts <= 0 && liveWebViews <= 0) {
                "Cannot delete WebView profile $profileId while active hosts ($liveHosts) or WebViews ($liveWebViews) remain"
            }
            return deleteWebViewProfileFn(profileId)
        }

        internal fun resolveCustomProfileWebViewTarget(dataDir: File, profileId: String): File? =
            SandboxFilesystemCleaner.resolveCustomProfileWebViewTarget(dataDir, profileId)

        internal fun resolveEphemeralDownloadsTarget(cacheDir: File, storageKey: String): File? =
            SandboxFilesystemCleaner.resolveEphemeralDownloadsTarget(cacheDir, storageKey)

        internal fun isStrictlyInside(candidate: File, parent: File): Boolean =
            SandboxFilesystemCleaner.isStrictlyInside(candidate, parent)

        internal fun isIsolatedSandbox(sandbox: Sandbox): Boolean =
            SandboxFilesystemCleaner.isIsolatedSandbox(sandbox)

        internal fun resolveIsolatedSandboxCacheTarget(cacheDir: File, sandbox: Sandbox): File? =
            SandboxFilesystemCleaner.resolveIsolatedSandboxCacheTarget(cacheDir, sandbox)

        internal fun resolveColoredSandboxCacheTarget(cacheDir: File, sandbox: Sandbox): File? =
            SandboxFilesystemCleaner.resolveColoredSandboxCacheTarget(cacheDir, sandbox)

        internal fun resolveColoredSandboxCacheTargets(cacheDir: File): List<File> =
            SandboxFilesystemCleaner.resolveColoredSandboxCacheTargets(cacheDir)

        internal fun resolveIsolatedSandboxWebViewTarget(dataDir: File, sandbox: Sandbox): File? =
            SandboxFilesystemCleaner.resolveIsolatedSandboxWebViewTarget(dataDir, sandbox)

        internal fun resolveColoredSandboxWebViewTarget(dataDir: File, sandbox: Sandbox): File? =
            SandboxFilesystemCleaner.resolveColoredSandboxWebViewTarget(dataDir, sandbox)

        internal fun resolveColoredSandboxWebViewTargets(dataDir: File): List<File> =
            SandboxFilesystemCleaner.resolveColoredSandboxWebViewTargets(dataDir)

        internal fun clearIsolatedSandboxDirectories(
            dataDir: File,
            cacheDir: File,
            sandbox: Sandbox,
            expectedCacheDirOverride: File? = null,
        ) = SandboxFilesystemCleaner.clearIsolatedSandboxDirectories(
            dataDir = dataDir,
            cacheDir = cacheDir,
            sandbox = sandbox,
            expectedCacheDirOverride = expectedCacheDirOverride,
        )

        internal fun deleteRecursivelySafely(target: File, allowedParent: File): Boolean =
            SandboxFilesystemCleaner.deleteRecursivelySafely(target, allowedParent)

        internal fun clearMainCacheEntries(cacheDir: File) =
            SandboxFilesystemCleaner.clearMainCacheEntries(cacheDir)

        internal fun clearGlobalCacheDirectories(cacheDir: File, codeCacheDir: File? = null) =
            SandboxFilesystemCleaner.clearGlobalCacheDirectories(cacheDir, codeCacheDir)

        internal fun clearColoredSandboxWebViewDirs(dataDir: File) =
            SandboxFilesystemCleaner.clearColoredSandboxWebViewDirs(dataDir)

        internal fun computeTotalCacheBytes(cacheDir: File, codeCacheDir: File? = null): Long =
            SandboxFilesystemCleaner.computeTotalCacheBytes(cacheDir, codeCacheDir)

        internal fun computeDirectoryBytes(root: File): Long =
            SandboxFilesystemCleaner.computeDirectoryBytes(root)
    }
}
