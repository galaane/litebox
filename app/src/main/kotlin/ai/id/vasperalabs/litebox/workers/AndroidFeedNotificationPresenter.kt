package ai.id.vasperalabs.litebox.workers

import android.Manifest
import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationChannelGroup
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.core.graphics.toColorInt
import androidx.core.net.toUri
import ai.id.vasperalabs.litebox.R
import ai.id.vasperalabs.litebox.WebActivity
import ai.id.vasperalabs.litebox.core.model.EnabledEndpoint
import ai.id.vasperalabs.litebox.core.model.FeedEntry
import ai.id.vasperalabs.litebox.feeds.NotificationDismissReceiver
import java.util.Objects

/** Android [FeedNotificationPresenter] creating per-app channel groups and posting feed/monitor alerts. */
class AndroidFeedNotificationPresenter(
    private val context: Context,
) : FeedNotificationPresenter {
    private val appContext: Context = context.applicationContext ?: context

    override fun canPostNotifications(): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                appContext,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return false
        }
        return NotificationManagerCompat.from(appContext).areNotificationsEnabled()
    }

    override fun present(endpoint: EnabledEndpoint, newEntries: List<FeedEntry>) {
        if (newEntries.isEmpty() || !canPostNotifications()) return

        val themeColor = parseThemeColorOrDefault(endpoint.themeColorHex)
        val notificationManager = NotificationManagerCompat.from(appContext)
        ensureChannelAndGroup(notificationManager, endpoint, themeColor)

        val notificationId = if (newEntries.size == 1) {
            val single = newEntries.single()
            (single.notificationId ?: single.id).toInt()
        } else {
            SUMMARY_NOTIFICATION_ID
        }

        val entryIds = newEntries.map { it.id }.toLongArray()
        val targetUrl = resolveNotificationTargetUrl(endpoint, newEntries)
        val contentPendingIntent = createContentPendingIntent(
            endpoint = endpoint,
            targetUrl = targetUrl,
            entryIds = entryIds,
            notificationId = notificationId,
        )
        val deletePendingIntent = createDeletePendingIntent(
            feedSourceUrl = endpoint.url,
            entryIds = entryIds,
            notificationId = notificationId,
        )

        val notification = buildNotification(
            endpoint = endpoint,
            newEntries = newEntries,
            themeColor = themeColor,
            contentPendingIntent = contentPendingIntent,
            deletePendingIntent = deletePendingIntent,
        )
        notifySafely(notificationManager, endpoint.url, notificationId, notification)
    }

    override fun cancelAll() {
        NotificationManagerCompat.from(appContext).cancelAll()
    }

    private fun ensureChannelAndGroup(
        notificationManager: NotificationManagerCompat,
        endpoint: EnabledEndpoint,
        themeColor: Int,
    ) {
        val groupName = endpoint.liteAppName.ifBlank { endpoint.liteAppKey }
        val group = NotificationChannelGroup(endpoint.liteAppKey, groupName)
        notificationManager.createNotificationChannelGroup(group)

        val channelName = endpoint.endpointName.ifBlank { groupName }
        val channel = NotificationChannel(
            endpoint.url,
            channelName,
            NotificationManager.IMPORTANCE_DEFAULT,
        ).apply {
            this.group = endpoint.liteAppKey
            setShowBadge(true)
            enableLights(true)
            lightColor = themeColor
            enableVibration(true)
        }
        notificationManager.createNotificationChannel(channel)
    }

    private fun buildNotification(
        endpoint: EnabledEndpoint,
        newEntries: List<FeedEntry>,
        themeColor: Int,
        contentPendingIntent: PendingIntent,
        deletePendingIntent: PendingIntent,
    ): Notification {
        val fallbackAppTitle = endpoint.liteAppName.ifBlank { endpoint.endpointName }
        val channelTitle = endpoint.endpointName.ifBlank { fallbackAppTitle }
        val builder = NotificationCompat.Builder(appContext, endpoint.url)
            .setSmallIcon(R.drawable.ic_stat_litebox)
            .setColor(themeColor)
            .setAutoCancel(true)
            .setContentIntent(contentPendingIntent)
            .setDeleteIntent(deletePendingIntent)

        val latestPublishedAtMs = newEntries.mapNotNull { it.publishedAtMs }.maxOrNull()
        if (latestPublishedAtMs != null && latestPublishedAtMs > 0L) {
            builder.setWhen(latestPublishedAtMs)
        }

        if (newEntries.size == 1) {
            val single = newEntries.single()
            val title = single.title?.trim()?.takeIf { it.isNotEmpty() }
                ?.take(FeedSyncCoordinator.MAX_CONTENT_CHARS)
                ?: channelTitle.take(FeedSyncCoordinator.MAX_CONTENT_CHARS)
            val body = single.description?.trim()?.takeIf { it.isNotEmpty() }
                ?.take(FeedSyncCoordinator.MAX_CONTENT_CHARS)

            builder.setContentTitle(title)
            if (body != null) {
                builder.setContentText(body)
                builder.setStyle(NotificationCompat.BigTextStyle().bigText(body))
            } else {
                builder.setContentText(fallbackAppTitle)
            }
            if (endpoint.liteAppName.isNotBlank()) {
                builder.setSubText(endpoint.liteAppName)
            }
        } else {
            val countText = appContext.resources.getQuantityString(
                R.plurals.x_new_notifications,
                newEntries.size,
                newEntries.size,
            )
            val inboxStyle = NotificationCompat.InboxStyle()
                .setBigContentTitle(countText)
                .setSummaryText(fallbackAppTitle)
            newEntries.take(MAX_INBOX_LINES).forEach { entry ->
                val line = entry.title?.trim()?.takeIf { it.isNotEmpty() }
                    ?: entry.description?.trim()?.takeIf { it.isNotEmpty() }
                    ?: entry.url
                if (!line.isNullOrBlank()) {
                    inboxStyle.addLine(line.take(FeedSyncCoordinator.MAX_CONTENT_CHARS))
                }
            }
            builder
                .setContentTitle(channelTitle.take(FeedSyncCoordinator.MAX_CONTENT_CHARS))
                .setContentText(countText)
                .setNumber(newEntries.size)
                .setStyle(inboxStyle)
        }

        return builder.build()
    }

    private fun resolveNotificationTargetUrl(
        endpoint: EnabledEndpoint,
        newEntries: List<FeedEntry>,
    ): String? {
        val singleEntryUrl = if (newEntries.size == 1) {
            newEntries.single().url?.trim()?.takeIf { it.isAllowedHttpsOrLoopbackUrl() }
        } else {
            null
        }
        return singleEntryUrl
            ?: endpoint.startUrl.trim().takeIf { it.isAllowedHttpsOrLoopbackUrl() }
            ?: endpoint.url.trim().takeIf { it.isAllowedHttpsOrLoopbackUrl() }
    }

    private fun createContentPendingIntent(
        endpoint: EnabledEndpoint,
        targetUrl: String?,
        entryIds: LongArray,
        notificationId: Int,
    ): PendingIntent {
        val intent = Intent(appContext, WebActivity::class.java).apply {
            action = Intent.ACTION_VIEW
            identifier = buildContentIntentIdentifier(
                targetUrl = targetUrl,
                endpointUrl = endpoint.url,
                liteAppKey = endpoint.liteAppKey,
                notificationId = notificationId,
            )
            if (targetUrl != null) {
                data = targetUrl.toUri()
            }
            putExtra(EXTRA_LITE_APP_KEY, endpoint.liteAppKey)
            putExtra(EXTRA_FEED_SOURCE_URL, endpoint.url)
            putExtra(EXTRA_ENTRY_IDS, entryIds)
            putExtra(EXTRA_NOTIFICATION_ID, notificationId)
        }
        return PendingIntent.getActivity(
            appContext,
            Objects.hash("content", endpoint.url, notificationId),
            intent,
            PENDING_INTENT_FLAGS,
        )
    }

    private fun createDeletePendingIntent(
        feedSourceUrl: String,
        entryIds: LongArray,
        notificationId: Int,
    ): PendingIntent {
        val intent = Intent(appContext, NotificationDismissReceiver::class.java).apply {
            action = ACTION_DISMISS_NOTIFICATION
            identifier = "$feedSourceUrl#$notificationId"
            putExtra(EXTRA_FEED_SOURCE_URL, feedSourceUrl)
            putExtra(EXTRA_ENTRY_IDS, entryIds)
            putExtra(EXTRA_NOTIFICATION_ID, notificationId)
        }
        return PendingIntent.getBroadcast(
            appContext,
            Objects.hash("dismiss", feedSourceUrl, notificationId),
            intent,
            PENDING_INTENT_FLAGS,
        )
    }

    @SuppressLint("MissingPermission")
    private fun notifySafely(
        notificationManager: NotificationManagerCompat,
        tag: String,
        id: Int,
        notification: Notification,
    ) {
        try {
            notificationManager.notify(tag, id, notification)
        } catch (_: SecurityException) {
            // Permission may be revoked concurrently between canPostNotifications() and notify().
        }
    }

    internal fun parseThemeColorOrDefault(hexColor: String?): Int {
        val trimmed = hexColor?.trim()?.takeIf { it.isNotEmpty() } ?: return DEFAULT_THEME_COLOR
        return try {
            trimmed.toColorInt()
        } catch (_: IllegalArgumentException) {
            DEFAULT_THEME_COLOR
        }
    }

    companion object {
        /** Intent extra carrying the feed/monitor endpoint URL used as channel ID and notification tag. */
        const val EXTRA_FEED_SOURCE_URL = "feed_source_url"

        /** Intent extra carrying the `LongArray` of [FeedEntry.id] values represented by a notification. */
        const val EXTRA_ENTRY_IDS = "entry_ids"

        /** Intent extra carrying the integer notification ID passed to `NotificationManagerCompat.notify`. */
        const val EXTRA_NOTIFICATION_ID = "notification_id"

        /** Intent extra carrying the owning Lite-App storage key for `WebActivity` routing. */
        const val EXTRA_LITE_APP_KEY = "key"

        /** Explicit broadcast action emitted by notification delete `PendingIntent`s. */
        const val ACTION_DISMISS_NOTIFICATION = "ai.id.vasperalabs.litebox.feeds.ACTION_DISMISS_NOTIFICATION"

        /** Fallback accent/LED color (`0xFF007FEF`) when a Lite-App theme hex color is missing or invalid. */
        const val DEFAULT_THEME_COLOR: Int = 0xFF007FEF.toInt()

        private const val SUMMARY_NOTIFICATION_ID = 0
        private const val MAX_INBOX_LINES = 5
        private const val PENDING_INTENT_FLAGS =
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE

        /** Builds an `Intent.identifier` distinguishing target URL, feed endpoint URL, Lite-App key, and notification ID. */
        internal fun buildContentIntentIdentifier(
            targetUrl: String?,
            endpointUrl: String,
            liteAppKey: String,
            notificationId: Int,
        ): String = "${targetUrl ?: ""}#$endpointUrl#$liteAppKey#$notificationId"
    }
}
