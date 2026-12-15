package ai.id.vasperalabs.litebox.feature.browser.navigation

import ai.id.vasperalabs.litebox.core.model.EndpointRole
import kotlinx.serialization.Serializable

/** Type-safe navigation destinations inside `BrowserActivity`'s overlay `NavHost`. */
@Serializable
sealed interface BrowserRoute {
    /** Returns `true` for the 9 per-Lite-App settings destinations layered above the persistent Web view. */
    val isSettingsRoute: Boolean
        get() = this !is Web && this !is Reader

    /** Transparent overlay route revealing the persistent `screen_browser.xml` Web layer underneath. */
    @Serializable
    data object Web : BrowserRoute

    /** Distraction-free Rust Readability reader screen for [url]. */
    @Serializable
    data class Reader(val url: String) : BrowserRoute

    /** Root per-Lite-App settings destination (identity, icon, sandbox, categories, endpoints, delete). */
    @Serializable
    data object MainSettings : BrowserRoute

    /** Web content & navigation behavior settings for the active Lite-App. */
    @Serializable
    data object BehaviorSettings : BrowserRoute

    /** Security, blocking, and tri-state site permissions settings for the active Lite-App. */
    @Serializable
    data object PrivacySettings : BrowserRoute

    /** Theme color, dark mode override, darkening, text zoom, icon, and reader font settings. */
    @Serializable
    data object ThemeSettings : BrowserRoute

    /** Built-in & custom User-Agent preset management with live Rust `Sec-CH-UA` resolution preview. */
    @Serializable
    data object UserAgentSettings : BrowserRoute

    /** Tag assignment and creation for the active Lite-App. */
    @Serializable
    data object TagsSettings : BrowserRoute

    /** Per-role endpoint manager (`BOOKMARK`, `SEARCH`, `FEED`, `MONITOR`, `SHARE`). */
    @Serializable
    data class EndpointsSettings(val roleName: String) : BrowserRoute {
        constructor(role: EndpointRole) : this(role.name)

        /** Resolves [roleName] back to an [EndpointRole], defaulting to [EndpointRole.BOOKMARK] if unknown. */
        val role: EndpointRole
            get() = EndpointRole.entries.firstOrNull { it.name == roleName } ?: EndpointRole.BOOKMARK
    }

    /** Global Content Blocker catalog and per-app blocker controls. */
    @Serializable
    data object ContentBlockerSettings : BrowserRoute

    /** Active Material 3 dynamic/theme color token inspector. */
    @Serializable
    data object MaterialYouColors : BrowserRoute
}
