package ai.id.vasperalabs.litebox.di

import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.webview.IncognitoDataCleaner
import java.io.File

/** Resolved per-process OkHttp, OAuth, and Coil 3 disk cache directories (`null` disables disk caching in `:incognito`). */
data class ResolvedCacheDirs(
    val httpCacheDir: File?,
    val oAuthCacheDir: File?,
    val coilCacheDir: File?,
)

/** Isolates disk cache directories across `:main`, `:sandbox.<color>`, `:incognito`, and ephemeral download paths. */
object ProcessCachePaths {
    private const val OAUTH_CACHE_DIR_NAME = "oauth_hosts_cache"
    private const val COIL_CACHE_DIR_NAME = "coil_cache"
    private const val SANDBOXES_DIR_NAME = "sandboxes"

    /** Resolves isolated HTTP, OAuth, and Coil 3 disk cache directories for [sandbox] under [baseCacheDir]. */
    fun resolve(baseCacheDir: File, sandbox: Sandbox): ResolvedCacheDirs = when (sandbox) {
        Sandbox.DEFAULT -> ResolvedCacheDirs(
            httpCacheDir = baseCacheDir,
            oAuthCacheDir = File(baseCacheDir, OAUTH_CACHE_DIR_NAME),
            coilCacheDir = File(baseCacheDir, COIL_CACHE_DIR_NAME),
        )

        Sandbox.INCOGNITO -> ResolvedCacheDirs(
            httpCacheDir = null,
            oAuthCacheDir = null,
            coilCacheDir = null,
        )

        else -> {
            val sandboxDir = File(File(baseCacheDir, SANDBOXES_DIR_NAME), sandbox.suffix)
            ResolvedCacheDirs(
                httpCacheDir = sandboxDir,
                oAuthCacheDir = File(sandboxDir, OAUTH_CACHE_DIR_NAME),
                coilCacheDir = File(sandboxDir, COIL_CACHE_DIR_NAME),
            )
        }
    }

    /** Resolves disk cache directories for [sandboxId] (custom profiles share `:main`'s HTTP/OAuth/Coil caches). */
    fun resolve(baseCacheDir: File, sandboxId: SandboxId): ResolvedCacheDirs = when (sandboxId) {
        is SandboxId.BuiltIn -> resolve(baseCacheDir, sandboxId.sandbox)
        is SandboxId.CustomProfile -> resolve(baseCacheDir, Sandbox.DEFAULT)
    }

    /** Resolves the canonically contained ephemeral downloads directory for [sandboxId] under [baseCacheDir]. */
    fun resolveEphemeralDownloadsDir(baseCacheDir: File, sandboxId: SandboxId): File =
        IncognitoDataCleaner.resolveSafeSubDir(
            rootDir = baseCacheDir,
            segments = IncognitoDataCleaner.ephemeralDownloadsSubDirSegments(sandboxId),
        )
}
