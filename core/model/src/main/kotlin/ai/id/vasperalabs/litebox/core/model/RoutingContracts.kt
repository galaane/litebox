package ai.id.vasperalabs.litebox.core.model

/** Target screen destination when routing into `BrowserActivity`. */
enum class BrowserDestination(val wireValue: String) {
    WEB("web"),
    READER("reader"),
    LITE_APP_SETTINGS("lite_app_settings");

    companion object {
        /** Resolves [raw] wire value to a [BrowserDestination], defaulting to [WEB]. */
        fun fromWireValue(raw: String?): BrowserDestination =
            entries.firstOrNull { it.wireValue == raw } ?: WEB
    }
}

/** Target screen destination when routing into `AdminActivity`. */
enum class AdminDestination(val wireValue: String) {
    HOME("home"),
    CREATE_LITE_APP("create_lite_app"),
    LITE_APPS_LIBRARY("lite_apps_library"),
    MAIN_SETTINGS("main_settings"),
    LITE_APPS_SETTINGS("lite_apps_settings"),
    SANDBOX_SETTINGS("sandbox_settings"),
    PRIVACY_SETTINGS("privacy_settings"),
    CONTENT_BLOCKER_SETTINGS("content_blocker_settings"),
    USER_AGENT_SETTINGS("user_agent_settings"),
    TAGS_SETTINGS("tags_settings"),
    USER_SCRIPTS_SETTINGS("user_scripts_settings"),
    USER_SCRIPT_LIBRARY("user_script_library"),
    ABOUT_SETTINGS("about_settings"),
    DEBUG("debug"),
    MATERIAL_YOU_COLORS("material_you_colors");

    companion object {
        /** Resolves [raw] wire value case-insensitively after trimming, defaulting to [HOME]. */
        fun fromWireValue(raw: String?): AdminDestination {
            val trimmed = raw?.trim() ?: return HOME
            return entries.firstOrNull { it.wireValue.equals(trimmed, ignoreCase = true) } ?: HOME
        }
    }
}

/** Shared `Intent` extra keys used across `:app`, `:feature:browser`, `:feature:admin`, and `:feature:shortcuts`. */
object LaunchIntentExtras {
    const val EXTRA_LITE_APP_KEY: String = "key"
    const val EXTRA_URL: String = "url"
    const val EXTRA_PAGE: String = "page"
    const val EXTRA_DESTINATION: String = "destination"
    const val EXTRA_DESTINATION_ID: String = "destination_id"
    const val EXTRA_SANDBOX_ID: String = "sandbox_id"
    const val EXTRA_MULTI_PROFILE_FALLBACK: String = "multi_profile_fallback"
    const val EXTRA_LAUNCHED_EXPLICITLY_BY_KEY: String = "launched_explicitly_by_key"
    const val SANDBOX_CATEGORY_PREFIX: String = "litebox.sandbox:"
}

/** Pure-Kotlin launch routing request resolved for a Lite-App or transient URL session. */
data class LiteAppLaunchRequest(
    val liteAppKey: String? = null,
    val url: String? = null,
    val destination: BrowserDestination = BrowserDestination.WEB,
    val forceIncognito: Boolean = false,
    val sandboxIdOverride: String? = null,
)
