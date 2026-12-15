package ai.id.vasperalabs.litebox.core.webview

import android.annotation.SuppressLint
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import androidx.webkit.Profile
import androidx.webkit.ProfileStore
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxId
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/** Outcome of resolving and binding a `MULTI_PROFILE` WebView profile prior to settings configuration. */
data class WebViewProfileSetupResult<C>(
    val profileName: String?,
    val profileApplied: Boolean,
    val cookieManager: C,
)

/** Thin pure-Kotlin adapter over AndroidX `MULTI_PROFILE` WebView binding and Main-thread invariants. */
interface WebViewProfileOps<C> {
    fun isMainThread(): Boolean
    fun isMultiProfileSupported(): Boolean
    fun setWebViewProfile(profileName: String)
    fun getWebViewProfileCookieManager(): C?
    fun defaultCookieManager(): C
}

/** Thin pure-Kotlin adapter over `ProfileStore.deleteProfile` and WebStorage/Cookie cleanup. */
interface WebViewProfileStoreOps {
    fun isMainThread(): Boolean
    fun isMultiProfileSupported(): Boolean
    fun deleteProfile(profileName: String): Boolean
    fun clearDefaultWebStorageAndCookies()
    fun clearProfileWebStorageAndCookies(profileName: String)
}

/** Tracks live `CoreWebView` references per `MULTI_PROFILE` name so profiles are deleted only when unused. */
object WebViewProfileRegistry {
    private val activeCounts = ConcurrentHashMap<String, Int>()

    /** Records an active WebView bound to [profileName]. */
    fun registerUse(profileName: String) {
        activeCounts.compute(profileName) { _, count -> (count ?: 0) + 1 }
    }

    /** Decrements the active WebView count for [profileName], returning the remaining count. */
    fun unregisterUse(profileName: String): Int {
        var remaining = 0
        activeCounts.compute(profileName) { _, count ->
            val next = (count ?: 0) - 1
            if (next <= 0) {
                remaining = 0
                null
            } else {
                remaining = next
                next
            }
        }
        return remaining
    }

    /** Returns the number of live WebViews currently bound to [profileName]. */
    fun activeUseCount(profileName: String): Int = activeCounts[profileName] ?: 0

    internal fun clearForTesting() {
        activeCounts.clear()
    }
}

/**
 * Enforces Main-thread and `MULTI_PROFILE` support invariants before binding [webViewProfileName]
 * on a main or popup WebView, returning the resolved profile-scoped cookie manager (or default).
 */
fun <C> resolveWebViewProfileSetup(
    webViewProfileName: String?,
    ops: WebViewProfileOps<C>,
): WebViewProfileSetupResult<C> {
    val normalizedName = webViewProfileName?.trim()?.takeIf { it.isNotEmpty() }
    if (normalizedName == null) {
        return WebViewProfileSetupResult(
            profileName = null,
            profileApplied = false,
            cookieManager = ops.defaultCookieManager(),
        )
    }
    check(ops.isMainThread()) {
        "WebViewCompat.setProfile must run on the Android Main thread"
    }
    check(ops.isMultiProfileSupported()) {
        "WebViewFeature.MULTI_PROFILE is not supported on this WebView"
    }
    ops.setWebViewProfile(normalizedName)
    val profileCookieManager = checkNotNull(ops.getWebViewProfileCookieManager()) {
        "WebViewCompat.getProfile returned null after setProfile($normalizedName)"
    }
    return WebViewProfileSetupResult(
        profileName = normalizedName,
        profileApplied = true,
        cookieManager = profileCookieManager,
    )
}

/**
 * Deletes [profileName] from `ProfileStore` strictly on the Main thread when `MULTI_PROFILE` is supported
 * and zero live WebViews remain bound to [profileName].
 */
fun deleteProfileIfUnused(
    profileName: String?,
    storeOps: WebViewProfileStoreOps,
): Boolean {
    val normalizedName = profileName?.trim()?.takeIf { it.isNotEmpty() } ?: return false
    if (!storeOps.isMainThread() || !storeOps.isMultiProfileSupported()) {
        return false
    }
    if (WebViewProfileRegistry.activeUseCount(normalizedName) > 0) {
        return false
    }
    return runCatching { storeOps.deleteProfile(normalizedName) }.getOrDefault(false)
}

/**
 * Unregisters one WebView reference to [boundProfileName] and, when [runEphemeralCleanup] is true and
 * no live WebViews remain on that profile, deletes the profile from `ProfileStore` on the Main thread.
 *
 * Returns `true` when ephemeral downloads and sandbox SSL overrides should also be wiped on IO.
 */
internal fun releaseProfileUseAndDeleteIfUnused(
    boundProfileName: String?,
    runEphemeralCleanup: Boolean,
    storeOps: WebViewProfileStoreOps,
): Boolean {
    val remainingUsers = if (boundProfileName != null) {
        WebViewProfileRegistry.unregisterUse(boundProfileName)
    } else {
        0
    }
    val profileFullyUnused = boundProfileName == null || remainingUsers == 0
    if (!runEphemeralCleanup || !profileFullyUnused) {
        return false
    }
    if (boundProfileName != null) {
        deleteProfileIfUnused(boundProfileName, storeOps)
    }
    return true
}

/**
 * Returns `true` when ephemeral teardown with no bound `MULTI_PROFILE` profile should clear `:main`
 * default `WebStorage`/`CookieManager` (applicable to `Sandbox.DEFAULT` and colored built-in sandboxes,
 * never `:incognito` or `CustomProfile`).
 */
fun shouldClearDefaultWebStorageOnEphemeralTeardown(
    runIncognitoCleanup: Boolean,
    runEphemeralCleanup: Boolean,
    boundProfileName: String?,
    effectiveSandboxId: SandboxId,
): Boolean = !runIncognitoCleanup &&
    runEphemeralCleanup &&
    boundProfileName == null &&
    effectiveSandboxId is SandboxId.BuiltIn &&
    effectiveSandboxId.sandbox != Sandbox.INCOGNITO

/**
 * Runs disk and SSL override cleanup for an ephemeral non-`:incognito` container strictly when
 * [shouldRun] and [shouldContinue] both return `true`.
 */
suspend fun runEphemeralStorageCleanup(
    shouldRun: Boolean,
    sandboxId: SandboxId,
    boundProfileName: String?,
    dataDir: File,
    cacheDir: File,
    sslOverrides: SslOverrideRepository?,
    shouldContinue: () -> Boolean = { true },
) {
    if (!shouldRun || !shouldContinue()) return
    if (boundProfileName != null || sandboxId is SandboxId.CustomProfile) {
        if (!shouldContinue()) return
        IncognitoDataCleaner.clearEphemeralDownloadsDir(
            cacheDir = cacheDir,
            storageKey = sandboxId.storageKey,
        )
    } else if (sandboxId is SandboxId.BuiltIn) {
        if (sandboxId.sandbox == Sandbox.DEFAULT) {
            if (!shouldContinue()) return
            IncognitoDataCleaner.clearEphemeralDownloadsDir(
                cacheDir = cacheDir,
                storageKey = Sandbox.DEFAULT.suffix,
            )
        } else if (sandboxId.sandbox.colorName != null) {
            if (!shouldContinue()) return
            IncognitoDataCleaner.sweepStaleEphemeralColoredSandboxSync(
                dataDir = dataDir,
                cacheDir = cacheDir,
                sandbox = sandboxId.sandbox,
            )
        }
    }
    if (!shouldContinue()) return
    sslOverrides?.clearForSandbox(sandboxId)
}

/** Production [WebViewProfileOps] backed by Android `Looper`, `WebViewFeature`, and `WebViewCompat`. */
internal class AndroidWebViewProfileOps(
    private val webView: WebView,
) : WebViewProfileOps<CookieManager> {
    override fun isMainThread(): Boolean = Looper.myLooper() == Looper.getMainLooper()

    override fun isMultiProfileSupported(): Boolean =
        WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)

    @SuppressLint("RequiresFeature")
    override fun setWebViewProfile(profileName: String) {
        WebViewCompat.setProfile(webView, profileName)
    }

    @SuppressLint("RequiresFeature")
    override fun getWebViewProfileCookieManager(): CookieManager? =
        WebViewCompat.getProfile(webView).cookieManager

    override fun defaultCookieManager(): CookieManager = CookieManager.getInstance()
}

/** Production [WebViewProfileStoreOps] backed by `ProfileStore` and `Profile` storage APIs. */
class AndroidWebViewProfileStoreOps(
    private val activeProfileProvider: () -> Profile? = { null },
) : WebViewProfileStoreOps {
    override fun isMainThread(): Boolean = Looper.myLooper() == Looper.getMainLooper()

    override fun isMultiProfileSupported(): Boolean =
        WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)

    @SuppressLint("RequiresFeature")
    override fun deleteProfile(profileName: String): Boolean =
        ProfileStore.getInstance().deleteProfile(profileName)

    override fun clearDefaultWebStorageAndCookies() {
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
    override fun clearProfileWebStorageAndCookies(profileName: String) {
        val profile = activeProfileProvider()
            ?: runCatching { ProfileStore.getInstance().getProfile(profileName) }.getOrNull()
            ?: return
        try {
            profile.webStorage.deleteAllData()
        } catch (_: Throwable) {
        }
        try {
            profile.cookieManager.apply {
                removeAllCookies(null)
                flush()
            }
        } catch (_: Throwable) {
        }
    }
}
