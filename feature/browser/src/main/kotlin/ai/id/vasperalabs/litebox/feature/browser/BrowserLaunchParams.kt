package ai.id.vasperalabs.litebox.feature.browser

import android.content.Intent
import ai.id.vasperalabs.litebox.core.model.BrowserDestination
import ai.id.vasperalabs.litebox.core.model.LaunchIntentExtras
import ai.id.vasperalabs.litebox.core.model.LiteAppValidators
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.webview.ExternalIntentSanitizer
import java.util.Locale

/** Validated launch parameters extracted from an Activity `Intent` for `BrowserViewModel`. */
data class BrowserLaunchParams(
    val liteAppKey: String?,
    val initialUrl: String?,
    val destination: BrowserDestination,
    val sandboxIdOverride: SandboxId? = null,
    val multiProfileFallbackNotice: Boolean = false,
    val launchedExplicitlyByKey: Boolean = false,
)

/** Hardened parser converting incoming `BrowserActivity` / `IncognitoActivity` `Intent`s to [BrowserLaunchParams]. */
object BrowserLaunchParamsParser {
    private const val ABOUT_BLANK: String = "about:blank"

    /**
     * Parses [intent] isolating malformed Parcelable extras from external callers.
     *
     * Preserves valid [LaunchIntentExtras.EXTRA_LITE_APP_KEY] even on `IncognitoActivity` so saved
     * Lite-Apps assigned `Sandbox.INCOGNITO` keep read-only bookmarks, `PendingUrl`, and Sandbox Switcher.
     */
    fun parse(intent: Intent?): BrowserLaunchParams {
        if (intent == null) {
            return BrowserLaunchParams(
                liteAppKey = null,
                initialUrl = null,
                destination = BrowserDestination.WEB,
            )
        }

        val intentDataString = runCatching { intent.dataString }.getOrNull()
        val pageExtra = runCatching { intent.getStringExtra(LaunchIntentExtras.EXTRA_PAGE) }.getOrNull()
        val urlExtra = runCatching { intent.getStringExtra(LaunchIntentExtras.EXTRA_URL) }.getOrNull()
        val explicitKeyExtra = runCatching { intent.getStringExtra(LaunchIntentExtras.EXTRA_LITE_APP_KEY) }.getOrNull()
        val destinationExtra = runCatching { intent.getStringExtra(LaunchIntentExtras.EXTRA_DESTINATION) }.getOrNull()
        val sandboxIdOverrideExtra = runCatching {
            intent.getStringExtra(LaunchIntentExtras.EXTRA_SANDBOX_ID)
        }.getOrNull()
        val multiProfileFallbackExtra = runCatching {
            intent.getBooleanExtra(LaunchIntentExtras.EXTRA_MULTI_PROFILE_FALLBACK, false)
        }.getOrDefault(false)
        val hasExplicitFlag = runCatching {
            intent.hasExtra(LaunchIntentExtras.EXTRA_LAUNCHED_EXPLICITLY_BY_KEY)
        }.getOrDefault(false)
        val launchedExplicitlyByKeyExtra = if (hasExplicitFlag) {
            runCatching {
                intent.getBooleanExtra(LaunchIntentExtras.EXTRA_LAUNCHED_EXPLICITLY_BY_KEY, false)
            }.getOrNull()
        } else {
            null
        }

        return parseRaw(
            intentDataString = intentDataString,
            pageExtra = pageExtra,
            urlExtra = urlExtra,
            explicitKeyExtra = explicitKeyExtra,
            destinationExtra = destinationExtra,
            sandboxIdOverrideExtra = sandboxIdOverrideExtra,
            multiProfileFallbackExtra = multiProfileFallbackExtra,
            launchedExplicitlyByKeyExtra = launchedExplicitlyByKeyExtra,
        )
    }

    /** Pure-JVM parser enforcing URI priority (`data` -> `page` -> `url`), key validation, and scheme allowlisting. */
    fun parseRaw(
        intentDataString: String?,
        pageExtra: String?,
        urlExtra: String?,
        explicitKeyExtra: String?,
        destinationExtra: String?,
        sandboxIdOverrideExtra: String? = null,
        multiProfileFallbackExtra: Boolean = false,
        launchedExplicitlyByKeyExtra: Boolean? = null,
    ): BrowserLaunchParams {
        val liteAppKey = explicitKeyExtra
            ?.trim()
            ?.takeIf { LiteAppValidators.isValidStorageKey(it) }

        val rawUri = firstNonBlank(intentDataString, pageExtra, urlExtra)
        val initialUrl = rawUri?.let(::normalizeNavigableOrBlankUrl)

        val destination = BrowserDestination.fromWireValue(
            destinationExtra?.trim()?.lowercase(Locale.ROOT),
        )
        val sandboxIdOverride = sandboxIdOverrideExtra
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { SandboxId.parse(it) }
        val launchedExplicitlyByKey = liteAppKey != null && (launchedExplicitlyByKeyExtra ?: true)

        return BrowserLaunchParams(
            liteAppKey = liteAppKey,
            initialUrl = initialUrl,
            destination = destination,
            sandboxIdOverride = sandboxIdOverride,
            multiProfileFallbackNotice = multiProfileFallbackExtra,
            launchedExplicitlyByKey = launchedExplicitlyByKey,
        )
    }

    internal fun normalizeNavigableOrBlankUrl(rawUrl: String): String? {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return null
        if (trimmed.equals(ABOUT_BLANK, ignoreCase = true)) return ABOUT_BLANK
        val hasControlChars = trimmed.any { it.isISOControl() }
        return if (!hasControlChars && ExternalIntentSanitizer.isAllowedHttpRedirectFallback(trimmed)) {
            trimmed
        } else {
            null
        }
    }

    private fun firstNonBlank(vararg candidates: String?): String? =
        candidates.asSequence()
            .mapNotNull { it?.trim() }
            .firstOrNull { it.isNotEmpty() }
}
