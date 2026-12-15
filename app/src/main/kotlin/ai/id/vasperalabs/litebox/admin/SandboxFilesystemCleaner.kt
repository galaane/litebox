package ai.id.vasperalabs.litebox.admin

import android.webkit.CookieManager
import android.webkit.WebStorage
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.webview.IncognitoDataCleaner
import ai.id.vasperalabs.litebox.di.ProcessCachePaths
import java.io.File
import java.io.IOException
import java.nio.file.Files

/**
 * Symlink-safe filesystem containment, storage-size accounting, isolated cache/WebView cleanup,
 * and default `:main` WebKit cleanup shared by Admin cleaner and runtime gateways.
 */
internal object SandboxFilesystemCleaner {
    const val SANDBOXES_DIR_NAME: String = "sandboxes"
    const val PROXIED_DOWNLOADS_DIR_NAME: String = "proxied_downloads"
    const val MAIN_APP_WEBVIEW_DIR_NAME: String = "app_webview"
    const val APP_WEBVIEW_PREFIX: String = "app_webview_"
    const val CUSTOM_PROFILE_WEBVIEW_DIR_PREFIX: String = "WebViewProfile_"

    /** Clears `:main` process `WebStorage` and `CookieManager` state on Main dispatcher. */
    fun clearDefaultWebKitState() {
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

    /**
     * Resolves the canonically contained `data/app_webview/WebViewProfile_<profileId>` directory
     * for a [SandboxId.CustomProfile], rejecting symlinks and path traversals.
     */
    fun resolveCustomProfileWebViewTarget(dataDir: File, profileId: String): File? {
        if (!SandboxId.isValidCustomProfileId(profileId)) return null
        val canonicalDataDir = runCatching { dataDir.canonicalFile }.getOrNull() ?: return null
        val appWebViewDir = File(canonicalDataDir, MAIN_APP_WEBVIEW_DIR_NAME)
        if (Files.isSymbolicLink(appWebViewDir.toPath()) || !isStrictlyInside(appWebViewDir, canonicalDataDir)) {
            return null
        }
        val canonicalAppWebView = runCatching { appWebViewDir.canonicalFile }.getOrNull() ?: return null
        val expectedName = "$CUSTOM_PROFILE_WEBVIEW_DIR_PREFIX$profileId"
        val rawTarget = File(canonicalAppWebView, expectedName)
        if (!isStrictlyInside(rawTarget, canonicalAppWebView)) return null
        val canonicalTarget = runCatching { rawTarget.canonicalFile }.getOrNull() ?: return null
        return if (
            canonicalTarget.parentFile == canonicalAppWebView &&
            canonicalTarget.name == expectedName
        ) {
            canonicalTarget
        } else {
            null
        }
    }

    /** Resolves the canonically contained `cache/ephemeral_downloads/<safeKey>` directory if non-symlink. */
    fun resolveEphemeralDownloadsTarget(cacheDir: File, storageKey: String): File? =
        runCatching {
            val target = IncognitoDataCleaner.resolveSafeEphemeralDownloadsDir(cacheDir, storageKey)
            val canonicalCache = cacheDir.canonicalFile
            val canonicalTarget = target.canonicalFile
            if (isStrictlyInside(target, canonicalCache) && !Files.isSymbolicLink(target.toPath())) {
                canonicalTarget
            } else {
                null
            }
        }.getOrNull()

    /**
     * Returns `true` only when [candidate] is not a symlink and its canonical path sits strictly
     * inside [parent]'s canonical directory (preventing traversal and symlink escapes).
     */
    fun isStrictlyInside(candidate: File, parent: File): Boolean = try {
        if (Files.isSymbolicLink(candidate.toPath())) {
            false
        } else {
            val canonicalParent = parent.canonicalFile.toPath()
            val canonicalCandidate = candidate.canonicalFile.toPath()
            canonicalCandidate != canonicalParent && canonicalCandidate.startsWith(canonicalParent)
        }
    } catch (_: IOException) {
        false
    } catch (_: SecurityException) {
        false
    }

    /** Returns `true` for every non-`:main` sandbox (`:incognito` or `:sandbox.<color>`) with a safe suffix. */
    fun isIsolatedSandbox(sandbox: Sandbox): Boolean =
        sandbox != Sandbox.DEFAULT &&
            sandbox.suffix.isNotEmpty() &&
            !sandbox.suffix.startsWith('.') &&
            '/' !in sandbox.suffix &&
            '\\' !in sandbox.suffix &&
            ".." !in sandbox.suffix

    /** Resolves the canonically contained `cache/sandboxes/<suffix>` directory for an isolated [sandbox]. */
    fun resolveIsolatedSandboxCacheTarget(cacheDir: File, sandbox: Sandbox): File? {
        if (!isIsolatedSandbox(sandbox)) return null
        val canonicalCacheDir = runCatching { cacheDir.canonicalFile }.getOrNull() ?: return null
        val sandboxesDir = File(canonicalCacheDir, SANDBOXES_DIR_NAME)
        if (Files.isSymbolicLink(sandboxesDir.toPath()) || !isStrictlyInside(sandboxesDir, canonicalCacheDir)) {
            return null
        }
        val canonicalSandboxesDir = runCatching { sandboxesDir.canonicalFile }.getOrNull() ?: return null
        val rawTarget = File(canonicalSandboxesDir, sandbox.suffix)
        if (!isStrictlyInside(rawTarget, canonicalCacheDir)) return null
        val canonicalTarget = runCatching { rawTarget.canonicalFile }.getOrNull() ?: return null
        return if (
            canonicalTarget.parentFile == canonicalSandboxesDir &&
            canonicalTarget.name == sandbox.suffix
        ) {
            canonicalTarget
        } else {
            null
        }
    }

    /** Resolves the canonically contained `cache/sandboxes/<suffix>` directory for a colored [sandbox]. */
    fun resolveColoredSandboxCacheTarget(cacheDir: File, sandbox: Sandbox): File? {
        if (sandbox.colorName == null || !sandbox.suffix.startsWith("sandbox.")) return null
        return resolveIsolatedSandboxCacheTarget(cacheDir, sandbox)
    }

    /** Resolves all 20 canonically validated colored `cache/sandboxes/sandbox.<color>/` directories. */
    fun resolveColoredSandboxCacheTargets(cacheDir: File): List<File> =
        Sandbox.entries
            .asSequence()
            .filter { it.colorName != null }
            .mapNotNull { resolveColoredSandboxCacheTarget(cacheDir, it) }
            .toList()

    /** Resolves the canonically contained `data/app_webview_<suffix>` directory for an isolated [sandbox], never `:main`. */
    fun resolveIsolatedSandboxWebViewTarget(dataDir: File, sandbox: Sandbox): File? {
        if (!isIsolatedSandbox(sandbox)) return null
        val expectedName = "$APP_WEBVIEW_PREFIX${sandbox.suffix}"
        if (expectedName == MAIN_APP_WEBVIEW_DIR_NAME) return null
        val canonicalDataDir = runCatching { dataDir.canonicalFile }.getOrNull() ?: return null
        val rawTarget = File(canonicalDataDir, expectedName)
        if (!isStrictlyInside(rawTarget, canonicalDataDir)) return null
        val canonicalTarget = runCatching { rawTarget.canonicalFile }.getOrNull() ?: return null
        return if (
            canonicalTarget.parentFile == canonicalDataDir &&
            canonicalTarget.name == expectedName &&
            canonicalTarget.name != MAIN_APP_WEBVIEW_DIR_NAME
        ) {
            canonicalTarget
        } else {
            null
        }
    }

    /** Resolves the canonically contained `data/app_webview_sandbox.<color>` directory for a colored [sandbox]. */
    fun resolveColoredSandboxWebViewTarget(dataDir: File, sandbox: Sandbox): File? {
        if (sandbox.colorName == null || !sandbox.suffix.startsWith("sandbox.")) return null
        return resolveIsolatedSandboxWebViewTarget(dataDir, sandbox)
    }

    /** Resolves all 20 canonically validated `data/app_webview_sandbox.<color>/` directories, never `:main`. */
    fun resolveColoredSandboxWebViewTargets(dataDir: File): List<File> =
        Sandbox.entries
            .asSequence()
            .filter { it.colorName != null }
            .mapNotNull { resolveColoredSandboxWebViewTarget(dataDir, it) }
            .toList()

    /**
     * Canonically validates and symlink-safely deletes `dataDir/app_webview_<suffix>` and
     * `cacheDir/sandboxes/<suffix>` for an isolated [sandbox] (`:incognito` or `:sandbox.<color>`).
     */
    fun clearIsolatedSandboxDirectories(
        dataDir: File,
        cacheDir: File,
        sandbox: Sandbox,
        expectedCacheDirOverride: File? = null,
    ) {
        if (!isIsolatedSandbox(sandbox)) return
        resolveIsolatedSandboxWebViewTarget(dataDir, sandbox)?.let { webViewDir ->
            deleteRecursivelySafely(webViewDir, dataDir)
        }
        val expectedCacheTarget = resolveIsolatedSandboxCacheTarget(cacheDir, sandbox) ?: return
        val overrideMatches = expectedCacheDirOverride == null || (
            isStrictlyInside(expectedCacheDirOverride, cacheDir) &&
                runCatching { expectedCacheDirOverride.canonicalFile == expectedCacheTarget }.getOrDefault(false)
            )
        if (overrideMatches) {
            deleteRecursivelySafely(expectedCacheTarget, cacheDir)
        }
    }

    /** Deletes [target] recursively only if canonically contained inside [allowedParent], never following symlinks. */
    fun deleteRecursivelySafely(target: File, allowedParent: File): Boolean {
        // Keep exact missing-file & top-level-symlink checks distinct from IncognitoDataCleaner.
        if (!isStrictlyInside(target, allowedParent)) return false
        if (!target.exists() && !Files.isSymbolicLink(target.toPath())) return true
        return deleteTreeWithoutFollowingSymlinks(target)
    }

    /**
     * Clears `:main` non-DB cache entries inside [cacheDir], preserving `sandboxes/`,
     * `ephemeral_downloads/`, and `proxied_downloads/` for explicit per-container cleanup.
     */
    fun clearMainCacheEntries(cacheDir: File) {
        if (!cacheDir.isDirectory || Files.isSymbolicLink(cacheDir.toPath())) return
        val children = cacheDir.listFiles() ?: return
        for (child in children) {
            if (
                child.name == SANDBOXES_DIR_NAME ||
                child.name == IncognitoDataCleaner.EPHEMERAL_DOWNLOADS_DIR_NAME ||
                child.name == PROXIED_DOWNLOADS_DIR_NAME
            ) {
                continue
            }
            deleteRecursivelySafely(child, cacheDir)
        }
    }

    /** Clears `:main` caches, `codeCacheDir` contents, and all 20 colored sandbox cache partitions without closing tasks. */
    fun clearGlobalCacheDirectories(cacheDir: File, codeCacheDir: File? = null) {
        clearMainCacheEntries(cacheDir)
        for (target in resolveColoredSandboxCacheTargets(cacheDir)) {
            deleteRecursivelySafely(target, cacheDir)
        }
        if (codeCacheDir != null &&
            codeCacheDir.isDirectory &&
            !Files.isSymbolicLink(codeCacheDir.toPath()) &&
            isDistinctNonNestedDirectory(candidate = codeCacheDir, container = cacheDir)
        ) {
            for (child in codeCacheDir.listFiles().orEmpty()) {
                deleteRecursivelySafely(child, codeCacheDir)
            }
        }
    }

    /** Deletes all 20 canonically validated `app_webview_sandbox.<color>/` directories without touching `:main` or DBs. */
    fun clearColoredSandboxWebViewDirs(dataDir: File) {
        for (target in resolveColoredSandboxWebViewTargets(dataDir)) {
            deleteRecursivelySafely(target, dataDir)
        }
    }

    /** Sums regular file bytes across [cacheDir] and distinct non-symlink [codeCacheDir] without double-counting. */
    fun computeTotalCacheBytes(cacheDir: File, codeCacheDir: File? = null): Long {
        val cacheBytes = computeDirectoryBytes(cacheDir)
        if (codeCacheDir == null ||
            !codeCacheDir.isDirectory ||
            Files.isSymbolicLink(codeCacheDir.toPath()) ||
            !isDistinctNonNestedDirectory(candidate = codeCacheDir, container = cacheDir)
        ) {
            return cacheBytes
        }
        return cacheBytes + computeDirectoryBytes(codeCacheDir)
    }

    /** Sums regular file bytes inside [root] iteratively without following symbolic links. */
    fun computeDirectoryBytes(root: File): Long {
        if (!root.exists() || Files.isSymbolicLink(root.toPath())) return 0L
        if (root.isFile) return root.length().coerceAtLeast(0L)
        var totalBytes = 0L
        val stack = ArrayDeque<File>()
        stack.addLast(root)
        while (stack.isNotEmpty()) {
            val current = stack.removeLast()
            if (Files.isSymbolicLink(current.toPath())) continue
            if (current.isFile) {
                totalBytes += current.length().coerceAtLeast(0L)
            } else if (current.isDirectory) {
                current.listFiles()?.forEach { child ->
                    if (!Files.isSymbolicLink(child.toPath())) {
                        stack.addLast(child)
                    }
                }
            }
        }
        return totalBytes
    }

    /** Computes storage bytes for [sandbox] across its `app_webview*` directory and isolated cache partition. */
    fun computeSandboxStorageBytes(
        dataDir: File,
        cacheDir: File,
        sandbox: Sandbox,
    ): Long = when {
        sandbox == Sandbox.INCOGNITO -> {
            val webViewBytes = runCatching {
                IncognitoDataCleaner.resolveSafeIncognitoDir(dataDir)
            }.getOrNull()?.let(::computeDirectoryBytes) ?: 0L
            val cacheBytes = runCatching {
                IncognitoDataCleaner.resolveSafeIncognitoCacheDir(cacheDir)
            }.getOrNull()?.let(::computeDirectoryBytes) ?: 0L
            webViewBytes + cacheBytes
        }

        sandbox == Sandbox.DEFAULT -> {
            val mainWebViewDir = File(dataDir, MAIN_APP_WEBVIEW_DIR_NAME)
            val webViewBytes = if (isStrictlyInside(mainWebViewDir, dataDir)) {
                computeDirectoryBytes(mainWebViewDir)
            } else {
                0L
            }
            val mainCacheBytes = if (cacheDir.isDirectory && !Files.isSymbolicLink(cacheDir.toPath())) {
                cacheDir.listFiles().orEmpty()
                    .filter {
                        it.name != SANDBOXES_DIR_NAME &&
                            it.name != IncognitoDataCleaner.EPHEMERAL_DOWNLOADS_DIR_NAME &&
                            it.name != PROXIED_DOWNLOADS_DIR_NAME
                    }
                    .filter { isStrictlyInside(it, cacheDir) }
                    .sumOf { computeDirectoryBytes(it) }
            } else {
                0L
            }
            val defaultEphemeralDownloadBytes = listOf(
                Sandbox.DEFAULT.suffix,
                SandboxId.DEFAULT_ROUTE_KEY,
            ).mapNotNull { key ->
                resolveEphemeralDownloadsTarget(cacheDir, key)
            }
                .distinct()
                .sumOf(::computeDirectoryBytes)
            webViewBytes + mainCacheBytes + defaultEphemeralDownloadBytes
        }

        sandbox.suffix.startsWith("sandbox.") -> {
            val webViewBytes = resolveColoredSandboxWebViewTarget(dataDir, sandbox)
                ?.let(::computeDirectoryBytes)
                ?: 0L
            val cacheBytes = resolveColoredSandboxCacheTarget(cacheDir, sandbox)
                ?.let(::computeDirectoryBytes)
                ?: 0L
            val ephemeralDownloadBytes = resolveEphemeralDownloadsTarget(cacheDir, sandbox.suffix)
                ?.let(::computeDirectoryBytes)
                ?: 0L
            webViewBytes + cacheBytes + ephemeralDownloadBytes
        }

        else -> 0L
    }

    /** Computes storage bytes for custom container [profileId] across `WebViewProfile_<profileId>` and `ephemeral_downloads/<safe_key>`. */
    fun computeCustomProfileStorageBytes(
        dataDir: File,
        cacheDir: File,
        profileId: String,
    ): Long {
        if (!SandboxId.isValidCustomProfileId(profileId)) return 0L
        val webViewBytes = resolveCustomProfileWebViewTarget(dataDir, profileId)
            ?.let(::computeDirectoryBytes)
            ?: 0L
        val ephemeralDownloadBytes = resolveEphemeralDownloadsTarget(cacheDir, profileId)
            ?.let(::computeDirectoryBytes)
            ?: 0L
        return webViewBytes + ephemeralDownloadBytes
    }

    /**
     * Canonically validates and symlink-safely deletes `dataDir/app_webview_<suffix>` and the
     * isolated sandbox's `cacheDir/sandboxes/<suffix>` directory (`:incognito` or `:sandbox.<color>`).
     */
    fun clearIsolatedSandboxFiles(
        dataDir: File,
        cacheDir: File,
        sandbox: Sandbox,
    ) {
        val resolvedCacheDir = ProcessCachePaths.resolve(cacheDir, sandbox).httpCacheDir
        clearIsolatedSandboxDirectories(
            dataDir = dataDir,
            cacheDir = cacheDir,
            sandbox = sandbox,
            expectedCacheDirOverride = resolvedCacheDir,
        )
    }

    private fun isDistinctNonNestedDirectory(candidate: File, container: File): Boolean = try {
        val canonicalCandidate = candidate.canonicalFile.toPath()
        val canonicalContainer = container.canonicalFile.toPath()
        canonicalCandidate != canonicalContainer && !canonicalCandidate.startsWith(canonicalContainer)
    } catch (_: IOException) {
        false
    } catch (_: SecurityException) {
        false
    }

    private fun deleteTreeWithoutFollowingSymlinks(file: File): Boolean {
        val path = file.toPath()
        if (Files.isSymbolicLink(path)) {
            return runCatching { Files.deleteIfExists(path) }.getOrDefault(false)
        }
        var allDeleted = true
        if (file.isDirectory) {
            file.listFiles()?.forEach { child ->
                if (!deleteTreeWithoutFollowingSymlinks(child)) {
                    allDeleted = false
                }
            }
        }
        return (file.delete() || !file.exists()) && allDeleted
    }
}
