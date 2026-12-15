package ai.id.vasperalabs.litebox.core.webview

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.core.net.toUri
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.net.URISyntaxException
import java.util.Locale

/** Sanitized external launch plan containing the stripped [primaryIntent] and validated [fallbackHttpUrl]. */
data class SanitizedIntentPlan(
    val primaryIntent: Intent,
    val fallbackHttpUrl: String?,
)

/** Sanitizes `intent://` / non-HTTP(S) URIs and external browser intents against component, grant, and fallback abuse. */
object ExternalIntentSanitizer {
    private const val EXTRA_BROWSER_FALLBACK_URL: String = "browser_fallback_url"
    private const val PLAY_STORE_PACKAGE: String = "com.android.vending"
    private val PLAY_STORE_HOSTS: Set<String> = setOf("play.app.goo.gl", "play.google.com")
    internal val UNSAFE_SCHEMES: Set<String> = setOf("file", "content", "javascript", "data", "blob", "about", "intent")
    private val BLOCKED_EXTRA_KEYS: Set<String> = setOf(
        EXTRA_BROWSER_FALLBACK_URL,
        "com.android.browser.application_id",
        "com.android.browser.headers",
        "trusted_application_code_extra",
    )
    private const val URI_GRANT_FLAGS_MASK: Int =
        Intent.FLAG_GRANT_READ_URI_PERMISSION or
            Intent.FLAG_GRANT_WRITE_URI_PERMISSION or
            Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION or
            Intent.FLAG_GRANT_PREFIX_URI_PERMISSION

    /** Returns `true` only for valid `http://` or `https://` URLs with a non-blank host, rejecting dangerous schemes (and Play Store hosts when [allowPlayStore] is `false`). */
    fun isAllowedHttpRedirectFallback(
        rawUrl: String,
        allowPlayStore: Boolean = true,
    ): Boolean {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return false
        val httpUrl = trimmed.toHttpUrlOrNull() ?: return false
        val isHttpOrHttps = httpUrl.scheme.equals("http", ignoreCase = true) ||
            httpUrl.scheme.equals("https", ignoreCase = true)
        if (!isHttpOrHttps || httpUrl.host.isBlank()) return false
        if (!allowPlayStore && isPlayStoreHost(httpUrl.host)) return false
        return true
    }

    internal fun isUnsafeScheme(scheme: String?): Boolean =
        scheme != null && scheme.trim().lowercase(Locale.US) in UNSAFE_SCHEMES

    internal fun isSelfTargetingPackage(targetPackage: String?, selfPackageName: String?): Boolean =
        !targetPackage.isNullOrBlank() &&
            !selfPackageName.isNullOrBlank() &&
            targetPackage.trim().equals(selfPackageName.trim(), ignoreCase = true)

    internal fun isPlayStoreHost(host: String?): Boolean {
        val normalized = host?.trim()?.lowercase(Locale.ROOT)?.trimEnd('.') ?: return false
        return normalized in PLAY_STORE_HOSTS
    }

    internal fun isSafeLaunchableIntentUri(
        rawUri: String,
        selfPackageName: String? = null,
        allowAppInstalls: Boolean = true,
    ): Boolean {
        val trimmed = rawUri.trim()
        if (trimmed.isEmpty()) return false
        val inspected = IntentUriInspector.parse(trimmed)
        if (inspected != null) {
            if (isUnsafeScheme(inspected.innerScheme)) return false
            if (isSelfTargetingPackage(inspected.packageName, selfPackageName)) return false
            if (!allowAppInstalls && (
                    inspected.innerScheme.equals("market", ignoreCase = true) ||
                        inspected.packageName.equals(PLAY_STORE_PACKAGE, ignoreCase = true)
                    )
            ) {
                return false
            }
            val fallback = inspected.fallbackUrl
            if (fallback != null && !isAllowedHttpRedirectFallback(fallback, allowPlayStore = allowAppInstalls)) {
                return false
            }
            if (!allowAppInstalls && inspected.reconstructedUrl != null) {
                val reconstructedHost = inspected.reconstructedUrl.toHttpUrlOrNull()?.host
                if (isPlayStoreHost(reconstructedHost)) return false
            }
        } else {
            val colonIndex = trimmed.indexOf(':')
            val scheme = if (colonIndex > 0) trimmed.substring(0, colonIndex) else null
            if (isUnsafeScheme(scheme)) return false
        }
        return true
    }

    /** Parses [rawUri] and strips component, selector, URI grant flags, self-targeting package, and unsafe extras/fallback URLs. */
    fun parseAndSanitizeIntent(
        rawUri: String,
        selfPackageName: String? = null,
    ): SanitizedIntentPlan? {
        val trimmed = rawUri.trim()
        if (trimmed.isEmpty()) return null
        if (!isSafeLaunchableIntentUri(trimmed, selfPackageName = selfPackageName)) {
            return null
        }

        val parsed = try {
            Intent.parseUri(trimmed, Intent.URI_INTENT_SCHEME)
        } catch (_: URISyntaxException) {
            return null
        }

        if (isUnsafeScheme(parsed.scheme) || isUnsafeScheme(parsed.data?.scheme)) {
            return null
        }
        if (isSelfTargetingPackage(parsed.`package`, selfPackageName)) {
            return null
        }

        val rawFallback = parsed.getStringExtra(EXTRA_BROWSER_FALLBACK_URL)
        val validFallback = rawFallback?.takeIf { isAllowedHttpRedirectFallback(it) }

        sanitizeParsedIntent(parsed, selfPackageName)

        return SanitizedIntentPlan(
            primaryIntent = parsed,
            fallbackHttpUrl = validFallback,
        )
    }

    /** Sanitizes [intent] in place by removing component, selector, grant flags, clipData, self-package, unsafe data, and internal extras. */
    fun sanitizeParsedIntent(
        intent: Intent,
        selfPackageName: String? = null,
    ) {
        intent.component = null
        intent.selector = null
        intent.clipData = null
        if (isSelfTargetingPackage(intent.`package`, selfPackageName)) {
            intent.`package` = null
        }
        if (isUnsafeScheme(intent.scheme) || isUnsafeScheme(intent.data?.scheme)) {
            intent.data = null
        }
        intent.addCategory(Intent.CATEGORY_BROWSABLE)
        intent.setFlags(intent.flags and URI_GRANT_FLAGS_MASK.inv())

        val extras = intent.extras ?: return
        val selfPrefix = selfPackageName?.trim()?.takeIf { it.isNotEmpty() }?.let { "$it." }
        val keysToRemove = extras.keySet().filter { key ->
            key in BLOCKED_EXTRA_KEYS ||
                key.startsWith("ai.id.vasperalabs.litebox.", ignoreCase = true) ||
                (selfPrefix != null && key.startsWith(selfPrefix, ignoreCase = true)) ||
                key.startsWith("androidx.", ignoreCase = true) ||
                key.startsWith("android.support.", ignoreCase = true)
        }
        for (key in keysToRemove) {
            intent.removeExtra(key)
        }
    }

    /** Sanitizes and launches a non-HTTP(S) [rawUri], falling back only to validated `browser_fallback_url`. */
    fun launchNonHttpUri(context: Context, rawUri: String): Boolean {
        val plan = parseAndSanitizeIntent(rawUri, selfPackageName = context.packageName) ?: return false
        return try {
            startActivityWithNewTaskRetry(context, plan.primaryIntent)
        } catch (_: ActivityNotFoundException) {
            val fallback = plan.fallbackHttpUrl?.takeIf { isAllowedHttpRedirectFallback(it) } ?: return false
            launchExternalHttpUrl(context, fallback)
        } catch (_: SecurityException) {
            false
        } catch (_: RuntimeException) {
            false
        }
    }

    /** Launches an external `http://` or `https://` [url] with `ACTION_VIEW` + `CATEGORY_BROWSABLE`. */
    fun launchExternalHttpUrl(context: Context, url: String): Boolean {
        if (!isAllowedHttpRedirectFallback(url)) return false
        val intent = Intent(Intent.ACTION_VIEW, url.trim().toUri()).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
        }
        return try {
            startActivityWithNewTaskRetry(context, intent)
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        } catch (_: RuntimeException) {
            false
        }
    }

    private fun startActivityWithNewTaskRetry(context: Context, intent: Intent): Boolean {
        if (context !is Activity) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return try {
            context.startActivity(intent)
            true
        } catch (notFound: ActivityNotFoundException) {
            throw notFound
        } catch (runtimeError: RuntimeException) {
            if ((intent.flags and Intent.FLAG_ACTIVITY_NEW_TASK) == 0) {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                context.startActivity(intent)
                true
            } else {
                throw runtimeError
            }
        }
    }
}
