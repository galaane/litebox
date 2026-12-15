package ai.id.vasperalabs.litebox.feature.admin

import ai.id.vasperalabs.litebox.core.model.AdminDestination
import kotlinx.serialization.Serializable

/** Type-safe navigation destinations inside `AdminActivity`'s `NavHost`. */
@Serializable
sealed interface AdminRoute {
    @Serializable
    data object Home : AdminRoute

    @Serializable
    data class CreateLiteApp(
        val prefillName: String? = null,
        val prefillUrl: String? = null,
        val prefillThemeColorHex: String? = null,
        val prefillSearchUrl: String? = null,
        val prefillFeedUrl: String? = null,
    ) : AdminRoute

    @Serializable
    data object LiteAppsLibrary : AdminRoute

    @Serializable
    data object MainSettings : AdminRoute

    @Serializable
    data object LiteAppsSettings : AdminRoute

    @Serializable
    data object SandboxSettings : AdminRoute

    @Serializable
    data object PrivacySettings : AdminRoute

    @Serializable
    data object ContentBlockerSettings : AdminRoute

    @Serializable
    data object UserAgentSettings : AdminRoute

    @Serializable
    data object TagsSettings : AdminRoute

    @Serializable
    data object UserScriptsSettings : AdminRoute

    @Serializable
    data class TextFileEditor(val fileName: String) : AdminRoute

    @Serializable
    data object UserScriptLibrary : AdminRoute

    @Serializable
    data object AboutSettings : AdminRoute

    @Serializable
    data object Debug : AdminRoute

    @Serializable
    data object MaterialYouColors : AdminRoute

    @Serializable
    data class SandboxPolicyEditor(val sandboxId: String) : AdminRoute
}

/** Maps a wire-level [AdminDestination] to its corresponding Compose [AdminRoute]. */
fun AdminDestination.toAdminRoute(): AdminRoute = when (this) {
    AdminDestination.HOME -> AdminRoute.Home
    AdminDestination.CREATE_LITE_APP -> AdminRoute.CreateLiteApp()
    AdminDestination.LITE_APPS_LIBRARY -> AdminRoute.LiteAppsLibrary
    AdminDestination.MAIN_SETTINGS -> AdminRoute.MainSettings
    AdminDestination.LITE_APPS_SETTINGS -> AdminRoute.LiteAppsSettings
    AdminDestination.SANDBOX_SETTINGS -> AdminRoute.SandboxSettings
    AdminDestination.PRIVACY_SETTINGS -> AdminRoute.PrivacySettings
    AdminDestination.CONTENT_BLOCKER_SETTINGS -> AdminRoute.ContentBlockerSettings
    AdminDestination.USER_AGENT_SETTINGS -> AdminRoute.UserAgentSettings
    AdminDestination.TAGS_SETTINGS -> AdminRoute.TagsSettings
    AdminDestination.USER_SCRIPTS_SETTINGS -> AdminRoute.UserScriptsSettings
    AdminDestination.USER_SCRIPT_LIBRARY -> AdminRoute.UserScriptLibrary
    AdminDestination.ABOUT_SETTINGS -> AdminRoute.AboutSettings
    AdminDestination.DEBUG -> AdminRoute.Debug
    AdminDestination.MATERIAL_YOU_COLORS -> AdminRoute.MaterialYouColors
}

/** Resolves an intent [destinationWireValue] safely to an [AdminDestination], defaulting to [AdminDestination.HOME]. */
fun resolveInitialDestination(destinationWireValue: String?): AdminDestination =
    AdminDestination.fromWireValue(destinationWireValue)
