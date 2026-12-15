package ai.id.vasperalabs.litebox.core.model

/** Persisted RSS/Atom feed or CSS page-monitor item tracked for deduplication and notifications. */
data class FeedEntry(
    val id: Long = 0L,
    val title: String? = null,
    val description: String? = null,
    val url: String? = null,
    val imageUrl: String? = null,
    val notificationId: Long? = null,
    val publishedAtMs: Long? = null,
    val notifiedAtMs: Long? = null,
    val acknowledgedAtMs: Long? = null,
    val feedSourceUrl: String? = null,
)
