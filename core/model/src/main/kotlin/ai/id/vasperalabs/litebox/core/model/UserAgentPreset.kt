package ai.id.vasperalabs.litebox.core.model

import kotlinx.serialization.Serializable

/** Origin of a User-Agent preset entry. */
@Serializable
enum class UserAgentSource {
    BUNDLED,
    USER,
}

/** Selectable User-Agent string preset stored in `litebox.db`. */
data class UserAgentPreset(
    val id: Long = 0L,
    val userAgent: String,
    val title: String,
    val source: UserAgentSource = UserAgentSource.BUNDLED,
)
