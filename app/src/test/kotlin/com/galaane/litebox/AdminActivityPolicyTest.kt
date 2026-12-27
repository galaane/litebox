package com.galaane.litebox

import android.content.Intent
import com.galaane.litebox.core.model.AdminDestination
import com.galaane.litebox.core.model.LiteAppValidators
import com.galaane.litebox.core.model.LiteAppsLibraryCatalog
import com.galaane.litebox.core.domain.userscripts.UserScriptDiskStore
import com.galaane.litebox.feature.admin.AdminRoute
import com.galaane.litebox.feature.admin.AdminToastKey
import com.galaane.litebox.feature.admin.create.AdminUrlValidators
import com.galaane.litebox.feature.admin.userscripts.UserScriptsCatalogParser
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.litebox_core.parseUserscript
import java.io.File

class AdminActivityPolicyTest {
    @Test
    fun shouldAbortStartup_inPhoenixProcess_returnsTrue() {
        assertTrue(AdminActivity.shouldAbortStartup(isPhoenixProcess = true))
        assertFalse(AdminActivity.shouldAbortStartup(isPhoenixProcess = false))
    }

    @Test
    fun resolveAdminDestinationFromExtras_mapsWireValueOrDefaultsHome() {
        assertEquals(
            AdminDestination.MAIN_SETTINGS,
            AdminActivity.resolveAdminDestinationFromExtras("main_settings"),
        )
        assertEquals(
            AdminDestination.SANDBOX_SETTINGS,
            AdminActivity.resolveAdminDestinationFromExtras("sandbox_settings"),
        )
        assertEquals(
            AdminDestination.CONTENT_BLOCKER_SETTINGS,
            AdminActivity.resolveAdminDestinationFromExtras("content_blocker_settings"),
        )
        assertEquals(
            AdminDestination.USER_AGENT_SETTINGS,
            AdminActivity.resolveAdminDestinationFromExtras("user_agent_settings"),
        )
        assertEquals(
            AdminDestination.USER_SCRIPTS_SETTINGS,
            AdminActivity.resolveAdminDestinationFromExtras("user_scripts_settings"),
        )
        assertEquals(
            AdminDestination.USER_SCRIPT_LIBRARY,
            AdminActivity.resolveAdminDestinationFromExtras("user_script_library"),
        )
        assertEquals(
            AdminDestination.HOME,
            AdminActivity.resolveAdminDestinationFromExtras(null as String?),
        )
        assertEquals(
            AdminDestination.HOME,
            AdminActivity.resolveAdminDestinationFromExtras("unknown"),
        )
    }

    @Test
    fun isExternalScriptViewIntent_acceptsActionViewContentUriOnly() {
        assertFalse(AdminActivity.isExternalScriptViewIntent(null))
        assertTrue(
            AdminActivity.isExternalScriptViewIntent(
                action = Intent.ACTION_VIEW,
                dataUriString = "content://com.android.providers.downloads/document/scroll.user.js",
            ),
        )
        assertFalse(
            AdminActivity.isExternalScriptViewIntent(
                action = Intent.ACTION_MAIN,
                dataUriString = "content://com.android.providers.downloads/document/scroll.user.js",
            ),
        )
        assertFalse(
            AdminActivity.isExternalScriptViewIntent(
                action = Intent.ACTION_SEND,
                dataUriString = "content://com.android.providers.downloads/document/scroll.user.js",
            ),
        )
        assertFalse(
            AdminActivity.isExternalScriptViewIntent(
                action = Intent.ACTION_VIEW,
                dataUriString = "file:///sdcard/Download/scroll.user.js",
            ),
        )
        assertFalse(
            AdminActivity.isExternalScriptViewIntent(
                action = Intent.ACTION_VIEW,
                dataUriString = "https://example.com/scroll.user.js",
            ),
        )
        assertFalse(
            AdminActivity.isExternalScriptViewIntent(
                action = Intent.ACTION_VIEW,
                dataUriString = null,
            ),
        )
    }

    @Test
    fun adminToastStringRes_coversAllToastKeysWithAndWithoutArg() {
        for (key in AdminToastKey.entries) {
            val withArgRes = AdminActivity.toastStringRes(key = key, hasFormatArg = true)
            val withoutArgRes = AdminActivity.toastStringRes(key = key, hasFormatArg = false)
            assertNotEquals("Expected non-zero string res for $key (withArg=true)", 0, withArgRes)
            assertNotEquals("Expected non-zero string res for $key (withArg=false)", 0, withoutArgRes)
            if (AdminActivity.supportsFormatArg(key)) {
                assertNotEquals("Expected distinct format string res for $key", withoutArgRes, withArgRes)
            }
        }
    }

    @Test
    fun userAgentToastKeys_supportsFormatArgMatchesViewModelEmissions() {
        val keysWithArg = setOf(
            AdminToastKey.UA_RULE_SAVED,
            AdminToastKey.UA_RULE_DELETED,
            AdminToastKey.UA_PRESET_SAVED,
            AdminToastKey.UA_PRESET_DELETED,
            AdminToastKey.UA_BACKUP_RESTORED,
        )
        val keysWithoutArg = setOf(
            AdminToastKey.UA_CATALOG_UPDATED,
            AdminToastKey.UA_CATALOG_RESET,
            AdminToastKey.UA_BACKUP_EXPORTED,
            AdminToastKey.UA_BACKUP_FAILED,
        )

        for (key in keysWithArg) {
            assertTrue("Expected supportsFormatArg=true for $key", AdminActivity.supportsFormatArg(key))
        }
        for (key in keysWithoutArg) {
            assertFalse("Expected supportsFormatArg=false for $key", AdminActivity.supportsFormatArg(key))
        }
    }

    @Test
    fun sandboxGovernanceToastKeys_coverAll74DistinctStringsAndSupportsFormatArg() {
        assertEquals(74, AdminToastKey.entries.size)
        assertTrue(AdminActivity.supportsFormatArg(AdminToastKey.SANDBOX_IDLE_REAPED))
        assertFalse(AdminActivity.supportsFormatArg(AdminToastKey.SANDBOX_PROCESS_STOPPED))
        assertFalse(AdminActivity.supportsFormatArg(AdminToastKey.SANDBOX_NO_IDLE_PROCESSES))

        val keysWithArg = setOf(
            AdminToastKey.FOLDER_CREATED,
            AdminToastKey.FOLDER_RENAMED,
            AdminToastKey.FOLDER_DELETED,
            AdminToastKey.FOLDER_UPDATED,
            AdminToastKey.LITE_APP_FOLDER_UPDATED,
            AdminToastKey.CUSTOM_PROFILE_CREATED,
            AdminToastKey.CUSTOM_PROFILE_UPDATED,
            AdminToastKey.CUSTOM_PROFILE_DELETED,
            AdminToastKey.SANDBOX_POLICY_SAVED,
            AdminToastKey.DOMAIN_RULE_SAVED,
            AdminToastKey.DOMAIN_RULE_DELETED,
            AdminToastKey.SANDBOX_BACKUP_RESTORED,
        )
        val keysWithoutArg = setOf(
            AdminToastKey.CUSTOM_PROFILE_LIMIT_REACHED,
            AdminToastKey.SANDBOX_BACKUP_EXPORTED,
            AdminToastKey.SANDBOX_BACKUP_FAILED,
        )
        for (key in keysWithArg) {
            assertTrue("Expected supportsFormatArg=true for $key", AdminActivity.supportsFormatArg(key))
        }
        for (key in keysWithoutArg) {
            assertFalse("Expected supportsFormatArg=false for $key", AdminActivity.supportsFormatArg(key))
        }

        val withoutArgStrings = AdminToastKey.entries.map { key ->
            AdminActivity.toastStringRes(key = key, hasFormatArg = false)
        }
        assertEquals(74, withoutArgStrings.toSet().size)
    }

    @Test
    fun resolveAdminRouteFromExtras_deepLinksSandboxSettingsWithSandboxIdToPolicyEditor() {
        assertEquals(
            AdminRoute.SandboxPolicyEditor("profile.work"),
            AdminActivity.resolveAdminRouteFromExtras(
                destinationExtra = AdminDestination.SANDBOX_SETTINGS.wireValue,
                sandboxIdExtra = "profile.work",
            ),
        )
        assertEquals(
            AdminRoute.SandboxPolicyEditor("sandbox.blue"),
            AdminActivity.resolveAdminRouteFromExtras(
                destinationExtra = AdminDestination.SANDBOX_SETTINGS.wireValue,
                sandboxIdExtra = "sandbox.blue",
            ),
        )
        assertEquals(
            AdminRoute.SandboxSettings,
            AdminActivity.resolveAdminRouteFromExtras(
                destinationExtra = AdminDestination.SANDBOX_SETTINGS.wireValue,
                sandboxIdExtra = null,
            ),
        )
        assertEquals(
            AdminRoute.SandboxSettings,
            AdminActivity.resolveAdminRouteFromExtras(
                destinationExtra = AdminDestination.SANDBOX_SETTINGS.wireValue,
                sandboxIdExtra = "not-a-valid-sandbox",
            ),
        )
        assertEquals(
            AdminRoute.SandboxPolicyEditor("default"),
            AdminActivity.resolveAdminRouteFromExtras(
                destinationExtra = AdminDestination.SANDBOX_SETTINGS.wireValue,
                sandboxIdExtra = "default",
            ),
        )
        assertEquals(
            AdminRoute.SandboxPolicyEditor("incognito"),
            AdminActivity.resolveAdminRouteFromExtras(
                destinationExtra = AdminDestination.SANDBOX_SETTINGS.wireValue,
                sandboxIdExtra = "incognito",
            ),
        )
    }

    @Test
    fun bundledUserScriptsLibraryAsset_parses6CleanRoomCompatibleScriptsViaHostRust() {
        val assetsDirPath = requireNotNull(System.getProperty("litebox.assetsDir")) {
            "Expected litebox.assetsDir system property"
        }
        val assetFile = File(assetsDirPath, "userscripts-library.json")
        assertTrue("Missing bundled asset: ${assetFile.path}", assetFile.isFile)

        val items = UserScriptsCatalogParser.parseCatalogJson(
            rawJson = assetFile.readText(Charsets.UTF_8),
            isBundled = true,
        )
        assertEquals(6, items.size)

        val expectedFileNames = setOf(
            "scroll-to-top.user.js",
            "image-source-link.user.js",
            "readable-typography.user.js",
            "unstick-headers.user.js",
            "a11y-focus-ring.user.js",
            "clean-print-view.user.js",
        )
        assertEquals(expectedFileNames, items.map { it.fileName }.toSet())

        val seenIds = HashSet<String>()
        val disallowedMarkers = listOf("play.google.com", "billing", "firebase", "crashlytics")

        for (item in items) {
            assertTrue("Duplicate id: ${item.id}", seenIds.add(item.id))
            assertTrue("Invalid script filename: ${item.fileName}", UserScriptDiskStore.isValidScriptFileName(item.fileName))
            val source = item.source
            assertNotNull("Bundled item ${item.id} must include inline source", source)
            assertTrue("Source must not be blank for ${item.id}", source!!.isNotBlank())
            assertTrue(
                "Source exceeds 1 MiB for ${item.id}",
                source.toByteArray(Charsets.UTF_8).size.toLong() <= UserScriptDiskStore.MAX_USERSCRIPT_BYTES,
            )

            val parsed = parseUserscript(source, item.fileName)
            assertTrue("Expected Rust parser compatibility for ${item.fileName}", parsed.isCompatible)
            assertTrue("Expected non-blank displayName for ${item.fileName}", parsed.displayName.isNotBlank())

            val grants = parsed.headers
                .filter { it.key == "@grant" }
                .flatMap { it.values }
                .map { it.trim() }
                .filter { it.isNotEmpty() }
            assertEquals("Expected @grant none only for ${item.fileName}", listOf("none"), grants)

            val requires = parsed.headers
                .filter { it.key == "@require" }
                .flatMap { it.values }
                .filter { it.isNotBlank() }
            assertTrue("Expected zero @require directives for ${item.fileName}", requires.isEmpty())

            val allStrings = listOfNotNull(
                item.id,
                item.name,
                item.description,
                item.category,
                item.author,
                item.fileName,
                item.matchSummary,
                source,
            )
            for (text in allStrings) {
                for (marker in disallowedMarkers) {
                    assertFalse(
                        "Disallowed marker '$marker' found in ${item.id}",
                        text.contains(marker, ignoreCase = true),
                    )
                }
            }
        }
    }

    @Test
    fun bundledLiteAppsLibraryAsset_parses40PopularOrderedHttpsRecipes() {
        val assetsDirPath = requireNotNull(System.getProperty("litebox.assetsDir")) {
            "Expected litebox.assetsDir system property"
        }
        val assetFile = File(assetsDirPath, "liteapps-library.json")
        assertTrue("Missing bundled asset: ${assetFile.path}", assetFile.isFile)

        val json = Json {
            ignoreUnknownKeys = true
            isLenient = true
        }
        val catalog = json.decodeFromString<LiteAppsLibraryCatalog>(assetFile.readText(Charsets.UTF_8))

        assertEquals(40, catalog.apps.size)

        val expectedCategories = listOf(
            "Social",
            "AI",
            "Entertainment",
            "Search",
            "News",
            "Productivity",
            "Shopping",
            "Reference",
            "Developer",
        )
        assertEquals(expectedCategories, catalog.apps.map { it.category }.distinct())

        // Verify entries are contiguously grouped by category so chip order matches visual grouping.
        val closedCategories = HashSet<String>()
        var previousCategory: String? = null
        for (app in catalog.apps) {
            if (app.category != previousCategory) {
                if (previousCategory != null) {
                    closedCategories.add(previousCategory)
                }
                assertFalse("Non-contiguous category '${app.category}'", app.category in closedCategories)
                previousCategory = app.category
            }
        }

        val expectedCategoryCounts = mapOf(
            "Social" to 6,
            "AI" to 4,
            "Entertainment" to 4,
            "Search" to 4,
            "News" to 5,
            "Productivity" to 5,
            "Shopping" to 4,
            "Reference" to 4,
            "Developer" to 4,
        )
        assertEquals(expectedCategoryCounts, catalog.apps.groupingBy { it.category }.eachCount())

        val seenNamesLower = HashSet<String>()
        val seenStartUrls = HashSet<String>()
        val seenCanonicalUrls = HashSet<String>()
        val disallowedMarkers = listOf("play.google.com", "billing", "firebase", "crashlytics")

        for (app in catalog.apps) {
            assertTrue("Name must not be blank", app.name.isNotBlank())
            assertTrue("Duplicate name: ${app.name}", seenNamesLower.add(app.name.lowercase()))
            assertTrue("Description must not be blank for ${app.name}", !app.description.isNullOrBlank())
            assertTrue("startUrl must use https://: ${app.startUrl}", app.startUrl.startsWith("https://"))
            assertTrue(
                "startUrl must pass allowed HTTPS guard: ${app.startUrl}",
                AdminUrlValidators.isAllowedHttpsOrLoopbackUrl(app.startUrl),
            )
            assertTrue(
                "startUrl must be navigable: ${app.startUrl}",
                LiteAppValidators.isNavigableStartUrl(app.startUrl),
            )
            assertTrue("Duplicate startUrl: ${app.startUrl}", seenStartUrls.add(app.startUrl))
            assertTrue(
                "Duplicate canonical startUrl: ${app.startUrl}",
                seenCanonicalUrls.add(AdminUrlValidators.canonicalCompareUrl(app.startUrl)),
            )

            val hex = requireNotNull(app.themeColorHex) { "Missing themeColorHex for ${app.name}" }
            assertEquals(
                "themeColorHex must be normalized uppercase #RRGGBB for ${app.name}",
                AdminUrlValidators.normalizeThemeColorHex(hex),
                hex,
            )

            app.searchUrl?.let { searchUrl ->
                assertTrue("searchUrl must contain %s for ${app.name}: $searchUrl", searchUrl.contains("%s"))
                assertTrue(
                    "Invalid searchUrl '$searchUrl' for ${app.name}",
                    AdminUrlValidators.normalizeSearchQueryUrl(searchUrl).isSuccess,
                )
            }
            app.feedUrl?.let { feedUrl ->
                assertTrue("feedUrl must use https://: $feedUrl", feedUrl.startsWith("https://"))
                assertTrue(
                    "Invalid feedUrl '$feedUrl' for ${app.name}",
                    AdminUrlValidators.isAllowedHttpsOrLoopbackUrl(feedUrl),
                )
                assertTrue(
                    "feedUrl must be navigable for ${app.name}: $feedUrl",
                    LiteAppValidators.isNavigableStartUrl(feedUrl),
                )
            }

            val allStrings = listOfNotNull(app.name, app.startUrl, app.description, app.searchUrl, app.feedUrl)
            for (text in allStrings) {
                for (marker in disallowedMarkers) {
                    assertFalse(
                        "Disallowed marker '$marker' found in ${app.name}: $text",
                        text.contains(marker, ignoreCase = true),
                    )
                }
            }
        }

        assertTrue("Expected Google in catalog", catalog.apps.any { it.name == "Google" && it.startUrl == "https://www.google.com/" })
        assertTrue("Expected Google Maps in catalog", catalog.apps.any { it.name == "Google Maps" && it.startUrl == "https://www.google.com/maps" })
    }

    @Test
    fun refreshViewModelsOnHostStart_refreshesOnlyActiveRouteAndMarksOthersStale() {
        val refreshed = mutableListOf<String>()
        val markedStale = mutableListOf<String>()

        AdminActivity.refreshViewModelsOnHostStart(
            activeRoute = AdminRoute.SandboxSettings,
            refreshAdminHome = { refreshed += "adminHome" },
            markAdminHomeStale = { markedStale += "adminHome" },
            refreshGlobalSettings = { refreshed += "globalSettings" },
            markGlobalSettingsStale = { markedStale += "globalSettings" },
            refreshUserScriptsSettings = { refreshed += "userScriptsSettings" },
            markUserScriptsSettingsStale = { markedStale += "userScriptsSettings" },
            refreshUserScriptLibrary = { refreshed += "userScriptLibrary" },
            markUserScriptLibraryStale = { markedStale += "userScriptLibrary" },
            refreshUserAgentAdmin = { refreshed += "userAgentAdmin" },
            markUserAgentAdminStale = { markedStale += "userAgentAdmin" },
            refreshSandboxPolicy = { refreshed += "sandboxPolicy" },
            markSandboxPolicyStale = { markedStale += "sandboxPolicy" },
            refreshCreateLiteApp = { refreshed += "createLiteApp" },
            markCreateLiteAppStale = { markedStale += "createLiteApp" },
            refreshLiteAppsLibrary = { refreshed += "liteAppsLibrary" },
            markLiteAppsLibraryStale = { markedStale += "liteAppsLibrary" },
        )

        assertEquals(listOf("globalSettings"), refreshed)
        assertEquals(
            setOf(
                "adminHome",
                "userScriptsSettings",
                "userScriptLibrary",
                "userAgentAdmin",
                "sandboxPolicy",
                "createLiteApp",
                "liteAppsLibrary",
            ),
            markedStale.toSet(),
        )
    }

    @Test
    fun syncSiblingTargetsOnMutation_refreshesOnlyAffectedActiveTargetAndMarksAffectedInactiveStale() {
        val refreshed = mutableListOf<String>()
        val markedStale = mutableListOf<String>()

        AdminActivity.syncSiblingTargetsOnMutation(
            activeRoute = AdminRoute.LiteAppsSettings,
            targets = AdminActivity.AdminVmTarget.entries.toSet(),
            refreshAdminHome = { refreshed += "adminHome" },
            markAdminHomeStale = { markedStale += "adminHome" },
            refreshGlobalSettings = { refreshed += "globalSettings" },
            markGlobalSettingsStale = { markedStale += "globalSettings" },
            refreshUserScriptsSettings = { refreshed += "userScriptsSettings" },
            markUserScriptsSettingsStale = { markedStale += "userScriptsSettings" },
            refreshUserScriptLibrary = { refreshed += "userScriptLibrary" },
            markUserScriptLibraryStale = { markedStale += "userScriptLibrary" },
            refreshUserAgentAdmin = { refreshed += "userAgentAdmin" },
            markUserAgentAdminStale = { markedStale += "userAgentAdmin" },
            refreshSandboxPolicy = { refreshed += "sandboxPolicy" },
            markSandboxPolicyStale = { markedStale += "sandboxPolicy" },
            refreshCreateLiteApp = { refreshed += "createLiteApp" },
            markCreateLiteAppStale = { markedStale += "createLiteApp" },
            refreshLiteAppsLibrary = { refreshed += "liteAppsLibrary" },
            markLiteAppsLibraryStale = { markedStale += "liteAppsLibrary" },
        )

        assertEquals(listOf("globalSettings"), refreshed)
        assertEquals(
            setOf(
                "adminHome",
                "userScriptsSettings",
                "userScriptLibrary",
                "userAgentAdmin",
                "sandboxPolicy",
                "createLiteApp",
                "liteAppsLibrary",
            ),
            markedStale.toSet(),
        )
    }

    @Test
    fun refreshViewModelsOnHostStart_marksAllStaleOnPureUiAndEditorRoutes() {
        val refreshed = mutableListOf<String>()
        val markedStale = mutableListOf<String>()

        AdminActivity.refreshViewModelsOnHostStart(
            activeRoute = AdminRoute.TextFileEditor("script.user.js"),
            refreshAdminHome = { refreshed += "adminHome" },
            markAdminHomeStale = { markedStale += "adminHome" },
            refreshGlobalSettings = { refreshed += "globalSettings" },
            markGlobalSettingsStale = { markedStale += "globalSettings" },
            refreshUserScriptsSettings = { refreshed += "userScriptsSettings" },
            markUserScriptsSettingsStale = { markedStale += "userScriptsSettings" },
            refreshUserScriptLibrary = { refreshed += "userScriptLibrary" },
            markUserScriptLibraryStale = { markedStale += "userScriptLibrary" },
            refreshUserAgentAdmin = { refreshed += "userAgentAdmin" },
            markUserAgentAdminStale = { markedStale += "userAgentAdmin" },
            refreshSandboxPolicy = { refreshed += "sandboxPolicy" },
            markSandboxPolicyStale = { markedStale += "sandboxPolicy" },
            refreshCreateLiteApp = { refreshed += "createLiteApp" },
            markCreateLiteAppStale = { markedStale += "createLiteApp" },
            refreshLiteAppsLibrary = { refreshed += "liteAppsLibrary" },
            markLiteAppsLibraryStale = { markedStale += "liteAppsLibrary" },
        )

        assertEquals(emptyList<String>(), refreshed)
        assertEquals(
            setOf(
                "adminHome",
                "globalSettings",
                "userScriptsSettings",
                "userScriptLibrary",
                "userAgentAdmin",
                "sandboxPolicy",
                "createLiteApp",
                "liteAppsLibrary",
            ),
            markedStale.toSet(),
        )
        assertNull(AdminActivity.resolveVmTargetForRoute(AdminRoute.MaterialYouColors))
    }
}
