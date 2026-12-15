package ai.id.vasperalabs.litebox.admin

import android.content.Context
import android.content.Intent
import ai.id.vasperalabs.litebox.AdminActivity.AdminVmTarget
import ai.id.vasperalabs.litebox.core.model.AdminDestination
import ai.id.vasperalabs.litebox.core.model.LaunchIntentExtras
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.feature.admin.AdminRoute
import ai.id.vasperalabs.litebox.feature.admin.resolveInitialDestination
import ai.id.vasperalabs.litebox.feature.admin.toAdminRoute
import java.io.File
import java.nio.file.Files

/** Pure routing, staleness-synchronization, and diagnostics policy helpers for [ai.id.vasperalabs.litebox.AdminActivity]. */
internal object AdminActivityPolicy {
    private const val ICONS_DIRECTORY_NAME: String = "icons"
    private val DATABASE_FILE_NAMES = listOf("litebox.db", "prefs.db", "content-blocker.db")

    val ALL_REFRESHABLE_TARGETS: Set<AdminVmTarget> = AdminVmTarget.entries.toSet()

    val SIBLING_TARGETS_FROM_HOME: Set<AdminVmTarget> = setOf(
        AdminVmTarget.CREATE_LITE_APP,
        AdminVmTarget.LITE_APPS_LIBRARY,
        AdminVmTarget.GLOBAL_SETTINGS,
        AdminVmTarget.USER_SCRIPTS_SETTINGS,
        AdminVmTarget.USER_SCRIPT_LIBRARY,
        AdminVmTarget.USER_AGENT,
        AdminVmTarget.SANDBOX_POLICY,
    )

    val SIBLING_TARGETS_FROM_CREATE: Set<AdminVmTarget> = setOf(
        AdminVmTarget.HOME,
        AdminVmTarget.LITE_APPS_LIBRARY,
        AdminVmTarget.GLOBAL_SETTINGS,
        AdminVmTarget.USER_SCRIPTS_SETTINGS,
        AdminVmTarget.USER_SCRIPT_LIBRARY,
        AdminVmTarget.USER_AGENT,
        AdminVmTarget.SANDBOX_POLICY,
    )

    val SIBLING_TARGETS_FROM_LIBRARY: Set<AdminVmTarget> = setOf(
        AdminVmTarget.HOME,
        AdminVmTarget.GLOBAL_SETTINGS,
        AdminVmTarget.USER_SCRIPTS_SETTINGS,
        AdminVmTarget.USER_SCRIPT_LIBRARY,
        AdminVmTarget.USER_AGENT,
        AdminVmTarget.SANDBOX_POLICY,
    )

    val SIBLING_TARGETS_FROM_SETTINGS: Set<AdminVmTarget> = setOf(
        AdminVmTarget.HOME,
        AdminVmTarget.CREATE_LITE_APP,
        AdminVmTarget.USER_SCRIPTS_SETTINGS,
        AdminVmTarget.USER_SCRIPT_LIBRARY,
        AdminVmTarget.USER_AGENT,
        AdminVmTarget.SANDBOX_POLICY,
    )

    val SIBLING_TARGETS_FROM_USER_SCRIPTS_SETTINGS: Set<AdminVmTarget> = setOf(
        AdminVmTarget.USER_SCRIPT_LIBRARY,
    )

    val SIBLING_TARGETS_FROM_TEXT_EDITOR: Set<AdminVmTarget> = setOf(
        AdminVmTarget.USER_SCRIPTS_SETTINGS,
        AdminVmTarget.USER_SCRIPT_LIBRARY,
    )

    val SIBLING_TARGETS_FROM_USER_SCRIPT_LIBRARY: Set<AdminVmTarget> = setOf(
        AdminVmTarget.USER_SCRIPTS_SETTINGS,
    )

    val SIBLING_TARGETS_FROM_SANDBOX_POLICY: Set<AdminVmTarget> = setOf(
        AdminVmTarget.GLOBAL_SETTINGS,
        AdminVmTarget.HOME,
        AdminVmTarget.CREATE_LITE_APP,
    )

    val SIBLING_TARGETS_FROM_USER_AGENT: Set<AdminVmTarget> = setOf(
        AdminVmTarget.HOME,
        AdminVmTarget.CREATE_LITE_APP,
        AdminVmTarget.GLOBAL_SETTINGS,
    )

    /** Returns `true` when [isPhoenixProcess] indicates `:phoenix`, aborting Admin startup cleanly. */
    fun shouldAbortStartup(isPhoenixProcess: Boolean): Boolean = isPhoenixProcess

    /** Returns `true` only when [intent] is `ACTION_VIEW` carrying a `content://` URI for UserScript intake. */
    fun isExternalScriptViewIntent(intent: Intent?): Boolean {
        if (intent == null) return false
        val action = runCatching { intent.action }.getOrNull()
        val dataUri = runCatching { intent.data }.getOrNull()
        return action == Intent.ACTION_VIEW && ContentUriSafIo.isAllowedContentUri(dataUri)
    }

    /** Pure-JVM check matching `ACTION_VIEW` paired with a `content://` URI string. */
    fun isExternalScriptViewIntent(
        action: String?,
        dataUriString: String?,
    ): Boolean = action == Intent.ACTION_VIEW &&
        ContentUriSafIo.isAllowedContentUriString(dataUriString)

    /** Safely extracts [LaunchIntentExtras.EXTRA_DESTINATION] (or fallback ID) from [intent]. */
    fun resolveAdminDestinationFromExtras(intent: Intent?): AdminDestination {
        if (intent == null) return AdminDestination.HOME
        val destinationExtra = runCatching {
            intent.getStringExtra(LaunchIntentExtras.EXTRA_DESTINATION)
        }.getOrNull()
        val destinationIdExtra = runCatching {
            intent.getStringExtra(LaunchIntentExtras.EXTRA_DESTINATION_ID)
        }.getOrNull()
        return resolveAdminDestinationFromExtras(destinationExtra, destinationIdExtra)
    }

    /** Maps raw destination wire extras safely to [AdminDestination], defaulting to [AdminDestination.HOME]. */
    fun resolveAdminDestinationFromExtras(
        destinationExtra: String?,
        destinationIdFallback: String? = null,
    ): AdminDestination {
        val candidate = destinationExtra?.trim()?.takeIf { it.isNotEmpty() }
            ?: destinationIdFallback?.trim()?.takeIf { it.isNotEmpty() }
        return resolveInitialDestination(candidate)
    }

    /** Resolves [intent] extras to an [AdminRoute], deep-linking `SANDBOX_SETTINGS` + `EXTRA_SANDBOX_ID` to `SandboxPolicyEditor`. */
    fun resolveAdminRouteFromExtras(intent: Intent?): AdminRoute {
        if (intent == null) return AdminRoute.Home
        val destinationExtra = runCatching {
            intent.getStringExtra(LaunchIntentExtras.EXTRA_DESTINATION)
        }.getOrNull()
        val destinationIdExtra = runCatching {
            intent.getStringExtra(LaunchIntentExtras.EXTRA_DESTINATION_ID)
        }.getOrNull()
        val sandboxIdExtra = runCatching {
            intent.getStringExtra(LaunchIntentExtras.EXTRA_SANDBOX_ID)
        }.getOrNull()
        return resolveAdminRouteFromExtras(destinationExtra, destinationIdExtra, sandboxIdExtra)
    }

    /** Pure-JVM route resolver deep-linking `SANDBOX_SETTINGS` + valid `EXTRA_SANDBOX_ID` to [AdminRoute.SandboxPolicyEditor]. */
    fun resolveAdminRouteFromExtras(
        destinationExtra: String?,
        destinationIdFallback: String? = null,
        sandboxIdExtra: String? = null,
    ): AdminRoute {
        val destination = resolveAdminDestinationFromExtras(destinationExtra, destinationIdFallback)
        if (destination == AdminDestination.SANDBOX_SETTINGS) {
            val parsedSandboxId = sandboxIdExtra?.trim()?.takeIf { it.isNotEmpty() }?.let(SandboxId::parse)
            if (parsedSandboxId != null) {
                return AdminRoute.SandboxPolicyEditor(parsedSandboxId.routeKey)
            }
        }
        return destination.toAdminRoute()
    }

    fun resolveVmTargetForRoute(route: AdminRoute?): AdminVmTarget? = when (route) {
        AdminRoute.Home,
        AdminRoute.TagsSettings,
        -> AdminVmTarget.HOME
        is AdminRoute.CreateLiteApp -> AdminVmTarget.CREATE_LITE_APP
        AdminRoute.LiteAppsLibrary -> AdminVmTarget.LITE_APPS_LIBRARY
        AdminRoute.MainSettings,
        AdminRoute.LiteAppsSettings,
        AdminRoute.SandboxSettings,
        AdminRoute.PrivacySettings,
        AdminRoute.ContentBlockerSettings,
        AdminRoute.AboutSettings,
        AdminRoute.Debug,
        -> AdminVmTarget.GLOBAL_SETTINGS
        is AdminRoute.SandboxPolicyEditor -> AdminVmTarget.SANDBOX_POLICY
        AdminRoute.UserAgentSettings -> AdminVmTarget.USER_AGENT
        AdminRoute.UserScriptsSettings -> AdminVmTarget.USER_SCRIPTS_SETTINGS
        AdminRoute.UserScriptLibrary -> AdminVmTarget.USER_SCRIPT_LIBRARY
        is AdminRoute.TextFileEditor,
        AdminRoute.MaterialYouColors,
        null,
        -> null
    }

    /** Refreshes only the active route's ViewModel on host start and marks inactive ViewModels stale. */
    fun refreshViewModelsOnHostStart(
        activeRoute: AdminRoute,
        refreshAdminHome: () -> Unit,
        markAdminHomeStale: () -> Unit,
        refreshGlobalSettings: () -> Unit,
        markGlobalSettingsStale: () -> Unit,
        refreshUserScriptsSettings: () -> Unit,
        markUserScriptsSettingsStale: () -> Unit,
        refreshUserScriptLibrary: () -> Unit,
        markUserScriptLibraryStale: () -> Unit,
        refreshUserAgentAdmin: () -> Unit,
        markUserAgentAdminStale: () -> Unit,
        refreshSandboxPolicy: () -> Unit,
        markSandboxPolicyStale: () -> Unit,
        refreshCreateLiteApp: () -> Unit,
        markCreateLiteAppStale: () -> Unit,
        refreshLiteAppsLibrary: () -> Unit,
        markLiteAppsLibraryStale: () -> Unit,
    ) {
        syncSiblingTargetsOnMutation(
            activeRoute = activeRoute,
            targets = ALL_REFRESHABLE_TARGETS,
            refreshAdminHome = refreshAdminHome,
            markAdminHomeStale = markAdminHomeStale,
            refreshGlobalSettings = refreshGlobalSettings,
            markGlobalSettingsStale = markGlobalSettingsStale,
            refreshUserScriptsSettings = refreshUserScriptsSettings,
            markUserScriptsSettingsStale = markUserScriptsSettingsStale,
            refreshUserScriptLibrary = refreshUserScriptLibrary,
            markUserScriptLibraryStale = markUserScriptLibraryStale,
            refreshUserAgentAdmin = refreshUserAgentAdmin,
            markUserAgentAdminStale = markUserAgentAdminStale,
            refreshSandboxPolicy = refreshSandboxPolicy,
            markSandboxPolicyStale = markSandboxPolicyStale,
            refreshCreateLiteApp = refreshCreateLiteApp,
            markCreateLiteAppStale = markCreateLiteAppStale,
            refreshLiteAppsLibrary = refreshLiteAppsLibrary,
            markLiteAppsLibraryStale = markLiteAppsLibraryStale,
        )
    }

    /** Immediately refreshes only an active affected target and marks inactive affected targets stale. */
    fun syncSiblingTargetsOnMutation(
        activeRoute: AdminRoute,
        targets: Set<AdminVmTarget>,
        refreshAdminHome: () -> Unit,
        markAdminHomeStale: () -> Unit,
        refreshGlobalSettings: () -> Unit,
        markGlobalSettingsStale: () -> Unit,
        refreshUserScriptsSettings: () -> Unit,
        markUserScriptsSettingsStale: () -> Unit,
        refreshUserScriptLibrary: () -> Unit,
        markUserScriptLibraryStale: () -> Unit,
        refreshUserAgentAdmin: () -> Unit,
        markUserAgentAdminStale: () -> Unit,
        refreshSandboxPolicy: () -> Unit,
        markSandboxPolicyStale: () -> Unit,
        refreshCreateLiteApp: () -> Unit,
        markCreateLiteAppStale: () -> Unit,
        refreshLiteAppsLibrary: () -> Unit,
        markLiteAppsLibraryStale: () -> Unit,
    ) {
        val activeTarget = resolveVmTargetForRoute(activeRoute)
        val actions = mapOf(
            AdminVmTarget.HOME to (refreshAdminHome to markAdminHomeStale),
            AdminVmTarget.GLOBAL_SETTINGS to (refreshGlobalSettings to markGlobalSettingsStale),
            AdminVmTarget.USER_SCRIPTS_SETTINGS to (refreshUserScriptsSettings to markUserScriptsSettingsStale),
            AdminVmTarget.USER_SCRIPT_LIBRARY to (refreshUserScriptLibrary to markUserScriptLibraryStale),
            AdminVmTarget.USER_AGENT to (refreshUserAgentAdmin to markUserAgentAdminStale),
            AdminVmTarget.SANDBOX_POLICY to (refreshSandboxPolicy to markSandboxPolicyStale),
            AdminVmTarget.CREATE_LITE_APP to (refreshCreateLiteApp to markCreateLiteAppStale),
            AdminVmTarget.LITE_APPS_LIBRARY to (refreshLiteAppsLibrary to markLiteAppsLibraryStale),
        )
        for (target in targets) {
            val (refresh, markStale) = actions.getValue(target)
            if (target == activeTarget) {
                refresh()
            } else {
                markStale()
            }
        }
    }

    fun computeDatabaseFileSizes(context: Context): Map<String, Long> {
        val sizes = LinkedHashMap<String, Long>(DATABASE_FILE_NAMES.size)
        for (dbName in DATABASE_FILE_NAMES) {
            val dbFile = runCatching { context.getDatabasePath(dbName) }.getOrNull() ?: continue
            val totalBytes = listOf(
                dbFile,
                File("${dbFile.path}-wal"),
                File("${dbFile.path}-shm"),
            ).sumOf { file ->
                if (file.isFile && !Files.isSymbolicLink(file.toPath())) {
                    file.length().coerceAtLeast(0L)
                } else {
                    0L
                }
            }
            sizes[dbName] = totalBytes
        }
        return sizes
    }

    fun countSavedIconFiles(filesDir: File): Int {
        val iconsDir = File(filesDir, ICONS_DIRECTORY_NAME)
        if (!iconsDir.isDirectory || Files.isSymbolicLink(iconsDir.toPath())) return 0
        return iconsDir.listFiles().orEmpty().count { file ->
            !Files.isSymbolicLink(file.toPath()) &&
                file.isFile &&
                file.length() > 0L &&
                file.name.endsWith(".png", ignoreCase = true)
        }
    }
}
