package ai.id.vasperalabs.litebox.core.webview

import android.content.Context
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import android.webkit.WebViewDatabase
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxId
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.Path

/** Clears Incognito WebView caches, cookies, WebStorage, session TLS overrides, and ephemeral disk storage. */
object IncognitoDataCleaner {
    /** Fixed WebView data directory name created by `WebView.setDataDirectorySuffix("incognito")`. */
    const val INCOGNITO_WEBVIEW_DIR_NAME: String = "app_webview_incognito"

    /** Prefix for Android `WebView.setDataDirectorySuffix(...)` directories inside `dataDir`. */
    const val WEBVIEW_SUFFIX_DIR_PREFIX: String = "app_webview_"

    /** Parent subdirectory inside `cacheDir` holding per-sandbox ephemeral directories. */
    const val INCOGNITO_CACHE_SANDBOXES_DIR: String = "sandboxes"

    /** Subdirectory inside `cacheDir/sandboxes` reserved exclusively for `:incognito`. */
    const val INCOGNITO_CACHE_SUFFIX_DIR: String = "incognito"

    /** Subdirectory inside `cacheDir/sandboxes/incognito` holding ephemeral Incognito downloads. */
    const val INCOGNITO_DOWNLOADS_DIR_NAME: String = "downloads"

    /** Parent subdirectory inside `cacheDir` holding generalized ephemeral container downloads. */
    const val EPHEMERAL_DOWNLOADS_DIR_NAME: String = "ephemeral_downloads"

    /** Canonical `cacheDir`-relative segments for `:incognito` ephemeral downloads. */
    val INCOGNITO_DOWNLOADS_SUBDIR_SEGMENTS: List<String> = listOf(
        INCOGNITO_CACHE_SANDBOXES_DIR,
        INCOGNITO_CACHE_SUFFIX_DIR,
        INCOGNITO_DOWNLOADS_DIR_NAME,
    )

    private val NON_ALNUM_UNDERSCORE_REGEX: Regex = Regex("[^a-zA-Z0-9_]")

    /** Sanitizes a sandbox/profile [storageKey] (e.g. `sandbox.red` -> `sandbox_red`, `profile.work` -> `profile_work`). */
    fun sanitizeEphemeralStorageKey(storageKey: String): String {
        val cleaned = storageKey.trim()
            .replace('.', '_')
            .replace('-', '_')
            .replace(NON_ALNUM_UNDERSCORE_REGEX, "_")
            .trim('_')
        return cleaned.ifEmpty { "ephemeral" }
    }

    /** Returns `cacheDir`-relative segments `["ephemeral_downloads", safeStorageKey]` for non-`:incognito` containers. */
    fun ephemeralDownloadsSubDirSegments(storageKey: String): List<String> =
        listOf(EPHEMERAL_DOWNLOADS_DIR_NAME, sanitizeEphemeralStorageKey(storageKey))

    /** Returns `cacheDir`-relative download directory segments for [sandboxId] (preserving `:incognito` path). */
    fun ephemeralDownloadsSubDirSegments(
        sandboxId: SandboxId,
        incognito: Boolean = (sandboxId == SandboxId.BuiltIn(Sandbox.INCOGNITO)),
    ): List<String> = if (incognito || sandboxId == SandboxId.BuiltIn(Sandbox.INCOGNITO)) {
        INCOGNITO_DOWNLOADS_SUBDIR_SEGMENTS
    } else {
        ephemeralDownloadsSubDirSegments(sandboxId.storageKey)
    }

    /** Resolves and validates without following symlinks that [segments] form a strict descendant of [rootDir]. */
    fun resolveSafeSubDir(rootDir: File, segments: List<String>): File {
        require(segments.isNotEmpty()) { "Ephemeral path segments must not be empty" }
        for (segment in segments) {
            require(
                segment.isNotBlank() &&
                    segment != "." &&
                    segment != ".." &&
                    '/' !in segment &&
                    '\\' !in segment,
            ) {
                "Invalid ephemeral path segment: $segment"
            }
        }
        return resolveSafeDescendant(rootDir, *segments.toTypedArray())
    }

    /** Resolves and validates without following symlinks that `cacheDir/ephemeral_downloads/<safeStorageKey>` is inside [cacheDir]. */
    fun resolveSafeEphemeralDownloadsDir(cacheDir: File, storageKey: String): File =
        resolveSafeSubDir(cacheDir, ephemeralDownloadsSubDirSegments(storageKey))

    /** Resolves and validates without following symlinks that `app_webview_incognito` is inside [dataDir]. */
    fun resolveSafeIncognitoDir(dataDir: File): File =
        resolveSafeDescendant(dataDir, INCOGNITO_WEBVIEW_DIR_NAME)

    /** Resolves and validates without following symlinks that `cacheDir/sandboxes/incognito` is inside [cacheDir]. */
    fun resolveSafeIncognitoCacheDir(cacheDir: File): File =
        resolveSafeDescendant(cacheDir, INCOGNITO_CACHE_SANDBOXES_DIR, INCOGNITO_CACHE_SUFFIX_DIR)

    /** Resolves and validates without following symlinks that `cacheDir/sandboxes/incognito/downloads` is inside [cacheDir]. */
    fun resolveSafeIncognitoDownloadsDir(cacheDir: File): File =
        resolveSafeSubDir(cacheDir, INCOGNITO_DOWNLOADS_SUBDIR_SEGMENTS)

    /**
     * Deletes [target] recursively within [allowedParent] without descending into symbolic links.
     * Symlinks inside [allowedParent] have only the link itself removed via [Files.deleteIfExists].
     */
    fun deleteRecursivelySafely(target: File, allowedParent: File): Boolean {
        val canonicalParent = allowedParent.canonicalFile
        val canonicalParentPath = canonicalParent.toPath()
        val targetPath = target.toPath()
        if (!Files.exists(targetPath, LinkOption.NOFOLLOW_LINKS)) {
            return false
        }
        if (Files.isSymbolicLink(targetPath)) {
            val linkParent = targetPath.toAbsolutePath().parent?.toFile()?.canonicalFile?.toPath()
                ?: return false
            if (!linkParent.startsWith(canonicalParentPath)) {
                return false
            }
            return runCatching { Files.deleteIfExists(targetPath) }.getOrDefault(false)
        }
        val canonicalTargetPath = target.canonicalFile.toPath()
        if (canonicalTargetPath == canonicalParentPath || !canonicalTargetPath.startsWith(canonicalParentPath)) {
            return false
        }
        return deleteTreeSafely(targetPath, canonicalParentPath)
    }

    /**
     * Returns `true` if any storage directory for colored [sandbox] exists on disk (without following symlinks).
     * Always returns `false` for [Sandbox.DEFAULT] and [Sandbox.INCOGNITO].
     */
    fun hasStaleColoredSandboxStorage(
        dataDir: File,
        cacheDir: File,
        sandbox: Sandbox,
    ): Boolean {
        if (sandbox == Sandbox.DEFAULT || sandbox == Sandbox.INCOGNITO || sandbox.colorName == null) {
            return false
        }
        val webViewDir = File(dataDir, "$WEBVIEW_SUFFIX_DIR_PREFIX${sandbox.suffix}").toPath()
        if (Files.exists(webViewDir, LinkOption.NOFOLLOW_LINKS)) {
            return true
        }
        val cacheSandboxDir = File(File(cacheDir, INCOGNITO_CACHE_SANDBOXES_DIR), sandbox.suffix).toPath()
        if (Files.exists(cacheSandboxDir, LinkOption.NOFOLLOW_LINKS)) {
            return true
        }
        val ephemeralDownloadsDir = File(
            File(cacheDir, EPHEMERAL_DOWNLOADS_DIR_NAME),
            sanitizeEphemeralStorageKey(sandbox.suffix),
        ).toPath()
        return Files.exists(ephemeralDownloadsDir, LinkOption.NOFOLLOW_LINKS)
    }

    /**
     * Synchronously wipes both `dataDir/app_webview_incognito` and `cacheDir/sandboxes/incognito`
     * (including `downloads/`) before `WebView.setDataDirectorySuffix("incognito")` initializes Chromium.
     */
    fun sweepStaleIncognitoStorageSync(dataDir: File, cacheDir: File) {
        deleteSandboxStorageDirs(
            dataDir = dataDir,
            cacheDir = cacheDir,
            webViewDirName = INCOGNITO_WEBVIEW_DIR_NAME,
            sandboxCacheSuffix = INCOGNITO_CACHE_SUFFIX_DIR,
            clearCacheDir = true,
        )
    }

    /**
     * Synchronously wipes an ephemeral colored [sandbox] partition (`dataDir/app_webview_sandbox.<color>`,
     * `cacheDir/sandboxes/sandbox.<color>`, and `cacheDir/ephemeral_downloads/<safe_key>`). Never touches `:main`.
     */
    fun sweepStaleEphemeralColoredSandboxSync(dataDir: File, cacheDir: File, sandbox: Sandbox) {
        if (sandbox == Sandbox.DEFAULT) return
        if (sandbox == Sandbox.INCOGNITO) {
            sweepStaleIncognitoStorageSync(dataDir = dataDir, cacheDir = cacheDir)
            return
        }
        deleteSandboxStorageDirs(
            dataDir = dataDir,
            cacheDir = cacheDir,
            webViewDirName = "$WEBVIEW_SUFFIX_DIR_PREFIX${sandbox.suffix}",
            sandboxCacheSuffix = sandbox.suffix,
            clearCacheDir = true,
        )
        clearEphemeralDownloadsDir(cacheDir = cacheDir, storageKey = sandbox.suffix)
    }

    /** Symlink-safely deletes `cacheDir/ephemeral_downloads/<safe_key>` (or `:incognito` downloads dir). */
    fun clearEphemeralDownloadsDir(cacheDir: File, storageKey: String) {
        if (storageKey == Sandbox.INCOGNITO.suffix) {
            try {
                val safeIncognitoDir = resolveSafeIncognitoCacheDir(cacheDir)
                val downloadsDir = File(safeIncognitoDir, INCOGNITO_DOWNLOADS_DIR_NAME)
                deleteRecursivelySafely(downloadsDir, cacheDir)
            } catch (_: Throwable) {
            }
            return
        }
        try {
            val safeDownloadsRoot = resolveSafeDescendant(cacheDir, EPHEMERAL_DOWNLOADS_DIR_NAME)
            val targetDir = File(safeDownloadsRoot, sanitizeEphemeralStorageKey(storageKey))
            deleteRecursivelySafely(targetDir, cacheDir)
        } catch (_: Throwable) {
        }
    }

    /** Clears all Incognito browsing data across WebView state, cookies, WebStorage, session SSL, and disk. */
    suspend fun cleanIncognitoData(
        context: Context,
        webView: WebView? = null,
        sslOverrideRepository: SslOverrideRepository? = null,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
        clearCacheDir: Boolean = true,
        shouldContinue: () -> Boolean = { true },
    ) {
        if (!shouldContinue()) return
        val appContext = context.applicationContext ?: context

        withContext(mainDispatcher) {
            if (!shouldContinue()) return@withContext
            webView?.clearCache(true)
            webView?.clearHistory()
            if (!shouldContinue()) return@withContext
            try {
                WebStorage.getInstance().deleteAllData()
            } catch (_: Throwable) {
            }
            if (!shouldContinue()) return@withContext
            try {
                CookieManager.getInstance().apply {
                    removeAllCookies(null)
                    flush()
                }
            } catch (_: Throwable) {
            }
        }

        if (!shouldContinue()) return
        sslOverrideRepository?.clearSessionOverrides()

        if (!shouldContinue()) return
        withContext(ioDispatcher) {
            if (!shouldContinue()) return@withContext
            try {
                @Suppress("DEPRECATION")
                WebViewDatabase.getInstance(appContext).apply {
                    clearFormData()
                    clearHttpAuthUsernamePassword()
                }
            } catch (_: Throwable) {
            }
            if (!shouldContinue()) return@withContext
            deleteSandboxStorageDirs(
                dataDir = appContext.dataDir,
                cacheDir = appContext.cacheDir,
                webViewDirName = INCOGNITO_WEBVIEW_DIR_NAME,
                sandboxCacheSuffix = INCOGNITO_CACHE_SUFFIX_DIR,
                clearCacheDir = clearCacheDir,
            )
        }
    }

    private fun deleteSandboxStorageDirs(
        dataDir: File,
        cacheDir: File,
        webViewDirName: String,
        sandboxCacheSuffix: String,
        clearCacheDir: Boolean,
    ) {
        try {
            val safeDataDir = resolveSafeDescendant(dataDir)
            val webViewDir = File(safeDataDir, webViewDirName)
            deleteRecursivelySafely(webViewDir, safeDataDir)
        } catch (_: Throwable) {
        }
        if (clearCacheDir) {
            try {
                val safeSandboxesDir = resolveSafeDescendant(cacheDir, INCOGNITO_CACHE_SANDBOXES_DIR)
                val sandboxCacheDir = File(safeSandboxesDir, sandboxCacheSuffix)
                deleteRecursivelySafely(sandboxCacheDir, cacheDir)
            } catch (_: Throwable) {
            }
        }
    }

    private fun resolveSafeDescendant(rootDir: File, vararg segments: String): File {
        require(!Files.isSymbolicLink(rootDir.toPath())) {
            "Root directory must not be a symbolic link: $rootDir"
        }
        val canonicalRoot = rootDir.canonicalFile
        val canonicalRootPath = canonicalRoot.toPath()
        var current = canonicalRoot
        for (segment in segments) {
            val rawCandidate = File(current, segment)
            require(!Files.isSymbolicLink(rawCandidate.toPath())) {
                "Incognito path segment must not be a symbolic link: $rawCandidate"
            }
            val canonicalCandidate = rawCandidate.canonicalFile
            val candidatePath = canonicalCandidate.toPath()
            require(
                canonicalCandidate.parentFile == current &&
                    canonicalCandidate.name == segment &&
                    candidatePath != canonicalRootPath &&
                    candidatePath.startsWith(canonicalRootPath),
            ) {
                "Resolved incognito path escaped rootDir: $canonicalCandidate"
            }
            current = canonicalCandidate
        }
        return current
    }

    private fun deleteTreeSafely(
        path: Path,
        allowedParentPath: Path,
    ): Boolean {
        if (Files.isSymbolicLink(path)) {
            val linkParent = path.toAbsolutePath().parent?.toFile()?.canonicalFile?.toPath()
                ?: return false
            if (!linkParent.startsWith(allowedParentPath)) {
                return false
            }
            return runCatching { Files.deleteIfExists(path) }.getOrDefault(false)
        }
        val realPath = runCatching { path.toRealPath() }.getOrNull() ?: return false
        if (realPath == allowedParentPath || !realPath.startsWith(allowedParentPath)) {
            return false
        }
        var allDeleted = true
        if (Files.isDirectory(path, LinkOption.NOFOLLOW_LINKS)) {
            val children = runCatching {
                buildList {
                    Files.newDirectoryStream(path).use { stream ->
                        for (entry in stream) {
                            add(entry)
                        }
                    }
                }
            }.getOrNull() ?: return false
            for (child in children) {
                if (!deleteTreeSafely(child, allowedParentPath)) {
                    allDeleted = false
                }
            }
        }
        val selfDeleted = runCatching { Files.deleteIfExists(path) }.getOrDefault(false)
        return allDeleted && selfDeleted
    }
}
