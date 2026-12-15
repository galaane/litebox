package ai.id.vasperalabs.litebox.feeds

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationManagerCompat
import ai.id.vasperalabs.litebox.LiteBoxApplication
import ai.id.vasperalabs.litebox.core.rustbridge.ProcessGuard
import ai.id.vasperalabs.litebox.workers.AndroidFeedNotificationPresenter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Handles notification swipe-dismiss broadcasts by acknowledging entry IDs and canceling the notification. */
class NotificationDismissReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (ProcessGuard.isCurrentProcessPhoenix()) return
        val payload = sanitizeDismissPayload(
            action = intent.action,
            feedSourceUrl = intent.getStringExtra(AndroidFeedNotificationPresenter.EXTRA_FEED_SOURCE_URL),
            entryIds = intent.getLongArrayExtra(AndroidFeedNotificationPresenter.EXTRA_ENTRY_IDS),
            hasNotificationId = intent.hasExtra(AndroidFeedNotificationPresenter.EXTRA_NOTIFICATION_ID),
            notificationId = intent.getIntExtra(AndroidFeedNotificationPresenter.EXTRA_NOTIFICATION_ID, -1),
        ) ?: return

        val app = context.applicationContext as? LiteBoxApplication ?: return
        val pendingResult = goAsync() ?: return
        app.applicationScope.launch(Dispatchers.IO) {
            try {
                withTimeoutOrNull(DISMISS_TIMEOUT_MS) {
                    if (payload.entryIds.isNotEmpty()) {
                        app.appContainer.feedRepository.markAcknowledged(
                            entryIds = payload.entryIds.toList(),
                            acknowledgedAtMs = System.currentTimeMillis(),
                        )
                    }
                    if (payload.feedSourceUrl != null && payload.notificationId != null) {
                        NotificationManagerCompat.from(app)
                            .cancel(payload.feedSourceUrl, payload.notificationId)
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // Dismiss acknowledgment is best-effort and must never crash the broadcast receiver.
            } finally {
                pendingResult.finish()
            }
        }
    }

    internal data class DismissPayload(
        val feedSourceUrl: String?,
        val entryIds: LongArray,
        val notificationId: Int?,
    ) {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is DismissPayload) return false
            return feedSourceUrl == other.feedSourceUrl &&
                entryIds.contentEquals(other.entryIds) &&
                notificationId == other.notificationId
        }

        override fun hashCode(): Int {
            var result = feedSourceUrl?.hashCode() ?: 0
            result = 31 * result + entryIds.contentHashCode()
            result = 31 * result + (notificationId ?: 0)
            return result
        }
    }

    companion object {
        private const val DISMISS_TIMEOUT_MS = 8_000L

        /** Validates and sanitizes notification dismiss extras before async database/manager calls. */
        internal fun sanitizeDismissPayload(
            action: String?,
            feedSourceUrl: String?,
            entryIds: LongArray?,
            hasNotificationId: Boolean,
            notificationId: Int,
        ): DismissPayload? {
            if (action != AndroidFeedNotificationPresenter.ACTION_DISMISS_NOTIFICATION) {
                return null
            }
            val normalizedUrl = feedSourceUrl?.trim()?.takeIf { it.isNotEmpty() }
            val normalizedIds = entryIds
                ?.asSequence()
                ?.filter { it > 0L }
                ?.distinct()
                ?.toList()
                ?.toLongArray()
                ?: LongArray(0)
            val normalizedNotificationId = if (hasNotificationId) notificationId else null
            if (normalizedIds.isEmpty() && (normalizedUrl == null || normalizedNotificationId == null)) {
                return null
            }
            return DismissPayload(
                feedSourceUrl = normalizedUrl,
                entryIds = normalizedIds,
                notificationId = normalizedNotificationId,
            )
        }
    }
}
