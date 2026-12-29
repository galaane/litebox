package com.galaane.litebox.feature.admin

import com.galaane.litebox.core.model.AdminDestination
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

class AdminRoutesTest {
    @Test
    fun toAdminRoute_all15DestinationsMapBijectively() {
        assertEquals(15, AdminDestination.entries.size)

        val expectedByDestination = mapOf(
            AdminDestination.HOME to AdminRoute.Home,
            AdminDestination.CREATE_LITE_APP to AdminRoute.CreateLiteApp(),
            AdminDestination.LITE_APPS_LIBRARY to AdminRoute.LiteAppsLibrary,
            AdminDestination.MAIN_SETTINGS to AdminRoute.MainSettings,
            AdminDestination.LITE_APPS_SETTINGS to AdminRoute.LiteAppsSettings,
            AdminDestination.SANDBOX_SETTINGS to AdminRoute.SandboxSettings,
            AdminDestination.PRIVACY_SETTINGS to AdminRoute.PrivacySettings,
            AdminDestination.CONTENT_BLOCKER_SETTINGS to AdminRoute.ContentBlockerSettings,
            AdminDestination.USER_AGENT_SETTINGS to AdminRoute.UserAgentSettings,
            AdminDestination.TAGS_SETTINGS to AdminRoute.TagsSettings,
            AdminDestination.USER_SCRIPTS_SETTINGS to AdminRoute.UserScriptsSettings,
            AdminDestination.USER_SCRIPT_LIBRARY to AdminRoute.UserScriptLibrary,
            AdminDestination.ABOUT_SETTINGS to AdminRoute.AboutSettings,
            AdminDestination.DEBUG to AdminRoute.Debug,
            AdminDestination.MATERIAL_YOU_COLORS to AdminRoute.MaterialYouColors,
        )

        assertEquals(AdminDestination.entries.toSet(), expectedByDestination.keys)

        val mappedRoutes = AdminDestination.entries.map { destination ->
            val route = destination.toAdminRoute()
            assertEquals(expectedByDestination[destination], route)
            route
        }
        assertEquals(15, mappedRoutes.toSet().size)
    }

    @Test
    fun adminRoute_createLiteAppAndAllRoutesRoundTripViaJson() {
        val routes: List<AdminRoute> = listOf(
            AdminRoute.Home,
            AdminRoute.CreateLiteApp(),
            AdminRoute.CreateLiteApp(
                prefillName = "Encyclopedia",
                prefillUrl = "https://en.wikipedia.org/",
                prefillThemeColorHex = "#3366CC",
                prefillSearchUrl = "https://en.wikipedia.org/w/index.php?search=%s",
                prefillFeedUrl = "https://en.wikipedia.org/w/api.php?action=featuredfeed",
            ),
            AdminRoute.LiteAppsLibrary,
            AdminRoute.MainSettings,
            AdminRoute.LiteAppsSettings,
            AdminRoute.SandboxSettings,
            AdminRoute.PrivacySettings,
            AdminRoute.ContentBlockerSettings,
            AdminRoute.UserAgentSettings,
            AdminRoute.TagsSettings,
            AdminRoute.UserScriptsSettings,
            AdminRoute.TextFileEditor("night.user.js"),
            AdminRoute.UserScriptLibrary,
            AdminRoute.AboutSettings,
            AdminRoute.Debug,
            AdminRoute.MaterialYouColors,
            AdminRoute.SandboxPolicyEditor("profile.work"),
            AdminRoute.SandboxPolicyEditor("sandbox.blue"),
            AdminRoute.SandboxPolicyEditor("default"),
        )

        routes.forEach { route ->
            val encoded = Json.encodeToString(route)
            val decoded = Json.decodeFromString<AdminRoute>(encoded)
            assertEquals(route, decoded)
        }
    }

    @Test
    fun adminToastKey_includesAllUserScriptsBackupAndUserAgentKeys() {
        val expectedNewKeys = setOf(
            AdminToastKey.USERSCRIPT_CREATED,
            AdminToastKey.USERSCRIPT_SAVED,
            AdminToastKey.USERSCRIPT_IMPORTED,
            AdminToastKey.USERSCRIPT_INSTALLED,
            AdminToastKey.USERSCRIPT_DELETED,
            AdminToastKey.USERSCRIPT_ASSIGNMENTS_SAVED,
            AdminToastKey.USERSCRIPT_INCOMPATIBLE,
            AdminToastKey.USERSCRIPT_READ_FAILED,
            AdminToastKey.BACKUP_EXPORTED,
            AdminToastKey.BACKUP_BATCH_EXPORTED,
            AdminToastKey.BACKUP_EXPORT_FAILED,
            AdminToastKey.BACKUP_RESTORED,
            AdminToastKey.BACKUP_RESTORE_FAILED,
            AdminToastKey.UA_CATALOG_UPDATED,
            AdminToastKey.UA_CATALOG_RESET,
            AdminToastKey.UA_RULE_SAVED,
            AdminToastKey.UA_RULE_DELETED,
            AdminToastKey.UA_PRESET_SAVED,
            AdminToastKey.UA_PRESET_DELETED,
            AdminToastKey.UA_BACKUP_EXPORTED,
            AdminToastKey.UA_BACKUP_RESTORED,
            AdminToastKey.UA_BACKUP_FAILED,
            AdminToastKey.SANDBOX_PROCESS_STOPPED,
            AdminToastKey.SANDBOX_IDLE_REAPED,
            AdminToastKey.SANDBOX_NO_IDLE_PROCESSES,
            AdminToastKey.CUSTOM_PROFILE_CREATED,
            AdminToastKey.CUSTOM_PROFILE_UPDATED,
            AdminToastKey.CUSTOM_PROFILE_DELETED,
            AdminToastKey.CUSTOM_PROFILE_LIMIT_REACHED,
            AdminToastKey.SANDBOX_POLICY_SAVED,
            AdminToastKey.DOMAIN_RULE_SAVED,
            AdminToastKey.DOMAIN_RULE_DELETED,
            AdminToastKey.SANDBOX_BACKUP_EXPORTED,
            AdminToastKey.SANDBOX_BACKUP_RESTORED,
            AdminToastKey.SANDBOX_BACKUP_FAILED,
            AdminToastKey.FOLDER_CREATED,
            AdminToastKey.FOLDER_RENAMED,
            AdminToastKey.FOLDER_DELETED,
            AdminToastKey.FOLDER_UPDATED,
            AdminToastKey.LITE_APP_FOLDER_UPDATED,
        )
        assertEquals(40, expectedNewKeys.size)
        assertEquals(74, AdminToastKey.entries.size)
    }

    @Test
    fun resolveInitialDestination_handlesCaseWhitespaceNullAndUnknownSafely() {
        for (destination in AdminDestination.entries) {
            assertEquals(destination, resolveInitialDestination(destination.wireValue))
            assertEquals(destination, resolveInitialDestination("  ${destination.wireValue.uppercase()}  "))
        }

        assertEquals(AdminDestination.SANDBOX_SETTINGS, resolveInitialDestination("Sandbox_Settings"))
        assertEquals(AdminDestination.HOME, resolveInitialDestination(null))
        assertEquals(AdminDestination.HOME, resolveInitialDestination(""))
        assertEquals(AdminDestination.HOME, resolveInitialDestination("   "))
        assertEquals(AdminDestination.HOME, resolveInitialDestination("unknown_destination"))
    }
}
