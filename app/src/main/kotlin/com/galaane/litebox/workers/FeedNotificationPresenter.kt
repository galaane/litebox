package com.galaane.litebox.workers

import com.galaane.litebox.core.model.EnabledEndpoint
import com.galaane.litebox.core.model.FeedEntry

/** Presents and cancels OS notifications for newly discovered feed and web-monitor entries. */
interface FeedNotificationPresenter {
    /** Returns `true` when notification runtime permission and app-level channel settings allow posting. */
    fun canPostNotifications(): Boolean

    /** Dispatches a single-item or summary notification for newly inserted [newEntries] under [endpoint]. */
    fun present(endpoint: EnabledEndpoint, newEntries: List<FeedEntry>)

    /** Cancels all active feed and web-monitor notifications posted by LiteBox. */
    fun cancelAll()
}
