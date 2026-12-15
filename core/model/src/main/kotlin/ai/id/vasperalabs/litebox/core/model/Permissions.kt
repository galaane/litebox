package ai.id.vasperalabs.litebox.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Tri-state runtime permission decision persisted per Lite-App. */
@Serializable
enum class PermissionState {
    UNKNOWN,
    GRANTED,
    DENIED,
}

/** Supported WebView runtime permission categories. */
enum class PermissionCategory {
    LOCATION,
    FILES,
    AUDIO_VIDEO,
}

/** Per-Lite-App runtime permission decisions for location, file access, and camera/microphone. */
@Serializable
data class Permissions(
    val location: PermissionState = PermissionState.UNKNOWN,
    val files: PermissionState = PermissionState.UNKNOWN,
    @SerialName("camera_mic")
    val cameraMic: PermissionState = PermissionState.UNKNOWN,
)
