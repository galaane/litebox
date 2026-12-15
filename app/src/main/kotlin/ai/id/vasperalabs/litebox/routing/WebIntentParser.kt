package ai.id.vasperalabs.litebox.routing

import android.content.Intent
import ai.id.vasperalabs.litebox.core.model.BrowserDestination
import ai.id.vasperalabs.litebox.core.model.LaunchIntentExtras
import ai.id.vasperalabs.litebox.core.model.LiteAppValidators
import ai.id.vasperalabs.litebox.core.webview.ExternalIntentSanitizer
import ai.id.vasperalabs.litebox.workers.AndroidFeedNotificationPresenter
import java.util.Locale

/** Sanitized feed/monitor notification acknowledgment payload extracted from a launch `Intent`. */
data class NotificationAckPayload(
    val entryIds: List<Long>,
    val feedSourceUrl: String?,
    val notificationId: Int?,
)

/** Result of validating the URI carried by an incoming `WebActivity` `Intent`. */
sealed interface WebUrlValidationResult {
    data class Valid(val url: String) : WebUrlValidationResult

    data object Empty : WebUrlValidationResult

    data object OpenAdminHome : WebUrlValidationResult

    data class RejectedUnsafeScheme(val rawUri: String) : WebUrlValidationResult
}

/** Parsed and security-validated payload extracted from an external or shortcut `WebActivity` `Intent`. */
data class ParsedWebIntent(
    val explicitKey: String?,
    val urlExtraFallback: String?,
    val urlResult: WebUrlValidationResult,
    val destination: BrowserDestination,
    val notificationAck: NotificationAckPayload?,
)

/** Hardened `Intent` parser for `WebActivity` enforcing URI scheme allowlisting and key validation. */
object WebIntentParser {
    private const val ABOUT_BLANK: String = "about:blank"

    /** Parses an Android [intent] safely, isolating malformed Parcelable extras from external callers. */
    fun parse(intent: Intent?): ParsedWebIntent {
        if (intent == null) {
            return parseRaw(
                intentDataString = null,
                pageExtra = null,
                urlExtra = null,
                explicitKeyExtra = null,
                destinationExtra = null,
                hasAppBrowserCategory = false,
                feedSourceUrlExtra = null,
                entryIdsExtra = null,
                hasNotificationId = false,
                notificationIdExtra = 0,
            )
        }

        val intentDataString = runCatching { intent.dataString }.getOrNull()
        val pageExtra = safeGetStringExtra(intent, LaunchIntentExtras.EXTRA_PAGE)
        val urlExtra = safeGetStringExtra(intent, LaunchIntentExtras.EXTRA_URL)
        val explicitKeyExtra = safeGetStringExtra(intent, LaunchIntentExtras.EXTRA_LITE_APP_KEY)
        val destinationExtra = safeGetStringExtra(intent, LaunchIntentExtras.EXTRA_DESTINATION)
        val hasAppBrowserCategory = runCatching { intent.hasCategory(Intent.CATEGORY_APP_BROWSER) }.getOrDefault(false)
        val feedSourceUrlExtra = safeGetStringExtra(intent, AndroidFeedNotificationPresenter.EXTRA_FEED_SOURCE_URL)
        val entryIdsExtra = runCatching {
            intent.getLongArrayExtra(AndroidFeedNotificationPresenter.EXTRA_ENTRY_IDS)
        }.getOrNull()
        val hasNotificationId = runCatching {
            intent.hasExtra(AndroidFeedNotificationPresenter.EXTRA_NOTIFICATION_ID)
        }.getOrDefault(false)
        val notificationIdExtra = if (hasNotificationId) {
            runCatching {
                intent.getIntExtra(AndroidFeedNotificationPresenter.EXTRA_NOTIFICATION_ID, 0)
            }.getOrDefault(0)
        } else {
            0
        }

        return parseRaw(
            intentDataString = intentDataString,
            pageExtra = pageExtra,
            urlExtra = urlExtra,
            explicitKeyExtra = explicitKeyExtra,
            destinationExtra = destinationExtra,
            hasAppBrowserCategory = hasAppBrowserCategory,
            feedSourceUrlExtra = feedSourceUrlExtra,
            entryIdsExtra = entryIdsExtra,
            hasNotificationId = hasNotificationId,
            notificationIdExtra = notificationIdExtra,
        )
    }

    /** Pure-JVM parser enforcing URI priority (`data` -> `page` -> `url`), key safety, and scheme validation. */
    internal fun parseRaw(
        intentDataString: String?,
        pageExtra: String?,
        urlExtra: String?,
        explicitKeyExtra: String?,
        destinationExtra: String?,
        hasAppBrowserCategory: Boolean,
        feedSourceUrlExtra: String?,
        entryIdsExtra: LongArray?,
        hasNotificationId: Boolean,
        notificationIdExtra: Int,
    ): ParsedWebIntent {
        val explicitKey = explicitKeyExtra
            ?.trim()
            ?.takeIf { LiteAppValidators.isValidStorageKey(it) }

        val urlExtraFallback = urlExtra?.trim()?.takeIf { it.isNotEmpty() }
        val rawUri = firstNonBlank(intentDataString, pageExtra, urlExtra)

        val urlResult = if (rawUri == null) {
            if (explicitKey == null && hasAppBrowserCategory) {
                WebUrlValidationResult.OpenAdminHome
            } else {
                WebUrlValidationResult.Empty
            }
        } else {
            validateExternalUri(rawUri)
        }

        val destination = BrowserDestination.fromWireValue(
            destinationExtra?.trim()?.lowercase(Locale.ROOT),
        )

        val notificationAck = buildNotificationAck(
            feedSourceUrlExtra = feedSourceUrlExtra,
            entryIdsExtra = entryIdsExtra,
            hasNotificationId = hasNotificationId,
            notificationIdExtra = notificationIdExtra,
        )

        return ParsedWebIntent(
            explicitKey = explicitKey,
            urlExtraFallback = urlExtraFallback,
            urlResult = urlResult,
            destination = destination,
            notificationAck = notificationAck,
        )
    }

    private fun validateExternalUri(rawUri: String): WebUrlValidationResult {
        if (rawUri.equals(ABOUT_BLANK, ignoreCase = true)) {
            return WebUrlValidationResult.Valid(ABOUT_BLANK)
        }
        val hasControlChars = rawUri.any { it.isISOControl() }
        if (!hasControlChars && ExternalIntentSanitizer.isAllowedHttpRedirectFallback(rawUri)) {
            return WebUrlValidationResult.Valid(rawUri)
        }
        return WebUrlValidationResult.RejectedUnsafeScheme(rawUri)
    }

    private fun buildNotificationAck(
        feedSourceUrlExtra: String?,
        entryIdsExtra: LongArray?,
        hasNotificationId: Boolean,
        notificationIdExtra: Int,
    ): NotificationAckPayload? {
        val filteredIds = entryIdsExtra
            ?.asSequence()
            ?.filter { it > 0L }
            ?.distinct()
            ?.toList()
            .orEmpty()
        val feedSourceUrl = feedSourceUrlExtra?.trim()?.takeIf { it.isNotEmpty() }
        val notificationId = if (hasNotificationId) notificationIdExtra else null

        if (filteredIds.isEmpty() && feedSourceUrl == null && notificationId == null) {
            return null
        }
        return NotificationAckPayload(
            entryIds = filteredIds,
            feedSourceUrl = feedSourceUrl,
            notificationId = notificationId,
        )
    }

    private fun firstNonBlank(vararg candidates: String?): String? =
        candidates.asSequence()
            .mapNotNull { it?.trim() }
            .firstOrNull { it.isNotEmpty() }

    private fun safeGetStringExtra(intent: Intent, key: String): String? =
        runCatching { intent.getStringExtra(key) }.getOrNull()
}
