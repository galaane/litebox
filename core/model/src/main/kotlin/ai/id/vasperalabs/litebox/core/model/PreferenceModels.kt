package ai.id.vasperalabs.litebox.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Reader Mode background and typography color palette. */
enum class ReaderColorTheme(val wireValue: String) {
    LIGHT("light"),
    SEPIA("sepia"),
    DARK("dark"),
    BLACK("black");

    companion object {
        /** Parses a persisted wire value, defaulting to [DARK] when unrecognized. */
        fun fromWireValue(value: String?): ReaderColorTheme =
            entries.firstOrNull { it.wireValue.equals(value, ignoreCase = true) } ?: DARK
    }
}

/** Home library layout mode for Lite-Apps. */
enum class LiteAppsViewMode(val wireValue: String) {
    GRID("grid"),
    LIST("list");

    companion object {
        /** Parses a persisted wire value, defaulting to [LIST] when unrecognized. */
        fun fromWireValue(value: String?): LiteAppsViewMode =
            entries.firstOrNull { it.wireValue.equals(value, ignoreCase = true) } ?: LIST
    }
}

/** Sort order for Lite-Apps displayed on the Admin home library. */
enum class LiteAppsSortOrder(val wireValue: String) {
    MANUAL("manual"),
    ALPHABETICAL("alphabetical"),
    SANDBOX("sandbox");

    companion object {
        /** Parses a persisted wire value, defaulting to [MANUAL] when unrecognized. */
        fun fromWireValue(value: String?): LiteAppsSortOrder {
            val trimmed = value?.trim() ?: return MANUAL
            return entries.firstOrNull { it.wireValue.equals(trimmed, ignoreCase = true) } ?: MANUAL
        }
    }
}

/** Placement of the Lite-App browser toolbar. */
enum class ToolbarPosition(val wireValue: String) {
    TOP("top"),
    BOTTOM("bottom");

    companion object {
        /** Parses a persisted wire value, defaulting to [TOP] when unrecognized. */
        fun fromWireValue(value: String?): ToolbarPosition =
            entries.firstOrNull { it.wireValue.equals(value, ignoreCase = true) } ?: TOP
    }
}

/** Time-bounded TLS override bound to a `(host, spkiSha256, sandbox)` tuple. */
@Serializable
data class SslOverride(
    val host: String,
    @SerialName("spki_sha256")
    val spkiSha256: String,
    @SerialName("expires_at_ms")
    val expiresAtMs: Long,
    val sandbox: String = Sandbox.DEFAULT.suffix,
)
