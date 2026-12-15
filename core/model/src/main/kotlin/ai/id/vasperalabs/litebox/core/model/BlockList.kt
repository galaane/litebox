package ai.id.vasperalabs.litebox.core.model

import kotlinx.serialization.Serializable

/** Origin of a Content Blocker hosts list entry. */
@Serializable
enum class BlockListSource {
    BUNDLED,
    USER,
}

/** Content Blocker list metadata stored in `content-blocker.db`. */
data class BlockList(
    val id: Long = 0L,
    val name: String,
    val sourceUrl: String,
    val enabled: Boolean = true,
    val updatedAtMs: Long? = null,
    val hostCount: Long? = null,
    val source: BlockListSource? = null,
)
