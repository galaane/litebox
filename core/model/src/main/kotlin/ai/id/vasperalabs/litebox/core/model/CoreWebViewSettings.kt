package ai.id.vasperalabs.litebox.core.model

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonNames

/** Page day/night appearance mode for a Lite-App or global browser defaults. */
@Serializable
enum class DayNightMode {
    @SerialName("day")
    DAY,

    @SerialName("night")
    NIGHT,

    @SerialName("system")
    SYSTEM,
}

/** Policy controlling whether external links open inside the Lite-App or external browser. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
enum class OpenLinksMode {
    @SerialName("in_app")
    @JsonNames("")
    IN_APP,

    @SerialName("browser")
    BROWSER,
}

/** Per-Lite-App and global browser WebView configuration matching the 17-field storage schema. */
@Serializable
data class CoreWebViewSettings(
    @SerialName("day_night_mode")
    val dayNightMode: DayNightMode = DayNightMode.SYSTEM,
    @SerialName("allow_darkening")
    val allowDarkening: Boolean = true,
    @SerialName("load_images")
    val loadImages: Boolean = true,
    @SerialName("user_agent")
    val userAgent: String = USER_AGENT_MOBILE,
    @SerialName("text_zoom")
    val textZoom: Int = 100,
    @SerialName("save_data")
    val saveData: Boolean = false,
    @SerialName("javascript")
    val javascript: Boolean = true,
    @SerialName("block_malware")
    val blockMalware: Boolean = true,
    @SerialName("block_popups")
    val blockPopups: Boolean = false,
    @SerialName("block_third_party_cookies")
    val blockThirdPartyCookies: Boolean = false,
    @SerialName("allow_app_launches")
    val allowAppLaunches: Boolean = true,
    @SerialName("allow_app_installs")
    val allowAppInstalls: Boolean = true,
    @SerialName("full_screen")
    val fullScreen: Boolean = false,
    @SerialName("frameless")
    val frameless: Boolean = false,
    @SerialName("pull_to_refresh")
    val pullToRefresh: Boolean = false,
    @SerialName("open_links")
    val openLinks: OpenLinksMode = OpenLinksMode.IN_APP,
    @SerialName("desktop_mode")
    val desktopMode: Boolean = false,
) {
    /** Whether Desktop Mode is active via [desktopMode] or legacy `"desktop"` [userAgent]. */
    val isDesktopModeActive: Boolean
        get() = desktopMode || userAgent == USER_AGENT_DESKTOP

    /** Returns a copy with [desktopMode] updated non-destructively, migrating legacy `"desktop"` on disable. */
    fun withDesktopMode(enabled: Boolean): CoreWebViewSettings =
        if (enabled) {
            copy(desktopMode = true)
        } else {
            copy(
                desktopMode = false,
                userAgent = if (userAgent == USER_AGENT_DESKTOP) USER_AGENT_MOBILE else userAgent,
            )
        }

    /** Returns a copy with sanitized [rawUserAgent] and [desktopMode] cleared so the selection applies immediately. */
    fun withSelectedUserAgent(rawUserAgent: String): CoreWebViewSettings {
        val normalized = rawUserAgent
            .replace(CONTROL_CHAR_RUN_REGEX, " ")
            .trim()
            .ifBlank { USER_AGENT_MOBILE }
        return copy(userAgent = normalized, desktopMode = false)
    }

    /** Built-in User-Agent profile sentinel strings. */
    companion object {
        const val USER_AGENT_MOBILE: String = "mobile"
        const val USER_AGENT_DESKTOP: String = "desktop"

        private val CONTROL_CHAR_RUN_REGEX: Regex = Regex("[\\u0000-\\u001F\\u007F-\\u009F]+")
    }
}
