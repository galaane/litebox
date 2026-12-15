package ai.id.vasperalabs.litebox.core.database

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import ai.id.vasperalabs.litebox.core.database.litebox.LiteBoxDatabase
import ai.id.vasperalabs.litebox.core.model.CoreWebViewSettings
import ai.id.vasperalabs.litebox.core.model.CustomSandboxProfile
import ai.id.vasperalabs.litebox.core.model.DEFAULT_LITE_APP_KEY
import ai.id.vasperalabs.litebox.core.model.DayNightMode
import ai.id.vasperalabs.litebox.core.model.Endpoint
import ai.id.vasperalabs.litebox.core.model.EndpointRole
import ai.id.vasperalabs.litebox.core.model.LiteApp
import ai.id.vasperalabs.litebox.core.model.OpenLinksMode
import ai.id.vasperalabs.litebox.core.model.OutboundContainmentMode
import ai.id.vasperalabs.litebox.core.model.PendingUrlAction
import ai.id.vasperalabs.litebox.core.model.PermissionState
import ai.id.vasperalabs.litebox.core.model.Permissions
import ai.id.vasperalabs.litebox.core.model.ProxyScheme
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxAuthTimeout
import ai.id.vasperalabs.litebox.core.model.SandboxDomainRule
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.model.SandboxMetadata
import ai.id.vasperalabs.litebox.core.model.SandboxPolicy
import ai.id.vasperalabs.litebox.core.model.SandboxProxyConfig
import ai.id.vasperalabs.litebox.core.model.UserScriptRef
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class LiteAppRepositoryTest {
    private val testDispatcher = StandardTestDispatcher()
    private lateinit var driver: JdbcSqliteDriver
    private lateinit var database: LiteBoxDatabase
    private lateinit var repository: LiteAppRepository

    @Before
    fun setUp() {
        driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        LiteBoxDatabase.Schema.create(driver)
        driver.execute(null, "PRAGMA foreign_keys = ON", 0)
        database = DatabaseFactory.createLiteBoxDatabase(driver)
        repository = LiteAppRepository(database, driver, testDispatcher)
    }

    @After
    fun tearDown() {
        driver.close()
    }

    @Test
    fun upsertLiteApp_existingKeyWithChildren_preservesEndpointsTagsAndUserScripts() = runTest(testDispatcher) {
        val initial = LiteApp(
            key = "news-app",
            name = "News",
            startUrl = "https://news.example/",
            sandbox = Sandbox.BLUE.suffix,
            themeColorHex = "#112233",
            displayOrder = 1L,
            priority = 10L,
        )
        repository.upsertLiteApp(initial)

        repository.insertEndpoint(
            Endpoint(
                liteAppKey = "news-app",
                role = EndpointRole.BOOKMARK,
                url = "https://news.example/world",
                enabled = true,
                name = "World",
                displayOrder = 0L,
            )
        )
        repository.insertTag("Reading", displayOrder = 1L)
        val tag = repository.getAllTags().single { it.name == "Reading" }
        repository.addTagToLiteApp("news-app", tag.id)
        val scriptRef = UserScriptRef("reader-fix.user.js")
        repository.addUserScriptToLiteApp("news-app", scriptRef)

        val updated = initial.copy(
            name = "News Updated",
            startUrl = "https://news.example/home",
            sandbox = Sandbox.GREEN.suffix,
            themeColorHex = "#445566",
            displayOrder = 2L,
            priority = 20L,
        )
        repository.upsertLiteApp(updated)

        val stored = repository.getByKey("news-app")
        assertNotNull(stored)
        assertEquals("News Updated", stored?.name)
        assertEquals("https://news.example/home", stored?.startUrl)
        assertEquals(Sandbox.GREEN.suffix, stored?.sandbox)
        assertEquals(1, repository.getAllEndpoints("news-app").size)
        assertEquals(listOf("Reading"), repository.getTagNamesForLiteApp("news-app"))
        assertEquals(listOf(scriptRef), repository.getUserScriptsForLiteApp("news-app"))
    }

    @Test
    fun deleteLiteAppByKey_withForeignKeysEnabled_cascadesChildRows() = runTest(testDispatcher) {
        repository.upsertLiteApp(
            LiteApp(
                key = "cascade-app",
                name = "Cascade",
                startUrl = "https://cascade.example/",
            )
        )
        repository.insertEndpoint(
            Endpoint(
                liteAppKey = "cascade-app",
                role = EndpointRole.FEED,
                url = "https://cascade.example/rss.xml",
                enabled = true,
                name = "RSS",
            )
        )
        repository.insertTag("TempTag")
        val tag = repository.getAllTags().single { it.name == "TempTag" }
        repository.addTagToLiteApp("cascade-app", tag.id)
        repository.addUserScriptToLiteApp("cascade-app", UserScriptRef("dark.user.js"))

        repository.deleteLiteAppByKey("cascade-app")

        assertNull(repository.getByKey("cascade-app"))
        assertTrue(repository.getAllEndpoints("cascade-app").isEmpty())
        assertTrue(repository.getTagNamesForLiteApp("cascade-app").isEmpty())
        assertTrue(repository.getUserScriptsForLiteApp("cascade-app").isEmpty())
    }

    @Test
    fun liteAppsForHome_withDefaultKeyRow_excludesDefaultAndSortsByDisplayOrder() = runTest(testDispatcher) {
        repository.upsertLiteApp(
            LiteApp(
                key = DEFAULT_LITE_APP_KEY,
                name = "Defaults",
                startUrl = "https://default.invalid/",
                displayOrder = -1L,
            )
        )
        repository.upsertLiteApp(
            LiteApp(
                key = "app-b",
                name = "Beta",
                startUrl = "https://beta.example/",
                sandbox = Sandbox.DEFAULT.suffix,
                displayOrder = 2L,
            )
        )
        repository.upsertLiteApp(
            LiteApp(
                key = "app-a",
                name = "Alpha",
                startUrl = "https://alpha.example/",
                sandbox = Sandbox.RED.suffix,
                displayOrder = 1L,
            )
        )

        val homeApps = repository.observeHomeLiteApps().first()
        assertEquals(listOf("app-a", "app-b"), homeApps.map { it.key })
        assertFalse(homeApps.any { it.key == DEFAULT_LITE_APP_KEY })

        val allApps = repository.getAllLiteApps()
        assertEquals(listOf("app-a", "app-b"), allApps.map { it.key })

        val defaultSandboxApps = repository.getLiteAppsInSandbox(Sandbox.DEFAULT)
        assertEquals(listOf("app-b"), defaultSandboxApps.map { it.key })
        assertFalse(defaultSandboxApps.any { it.key == DEFAULT_LITE_APP_KEY })
        assertNull(repository.getByStartUrl("https://default.invalid/"))

        val redSandboxApps = repository.getLiteAppsInSandbox(Sandbox.RED)
        assertEquals(listOf("app-a"), redSandboxApps.map { it.key })
        assertEquals("app-a", repository.getByStartUrl("https://alpha.example/")?.key)

        repository.updateDisplayOrder("app-b", 0L)
        repository.updateSandbox("app-b", Sandbox.RED)
        val reorderedHome = repository.observeHomeLiteApps().first()
        assertEquals(listOf("app-b", "app-a"), reorderedHome.map { it.key })
        assertEquals(2, repository.getLiteAppsInSandbox(Sandbox.RED).size)
    }

    @Test
    fun consumePendingUrl_existingPendingAction_returnsOnceThenNull() = runTest(testDispatcher) {
        val action = PendingUrlAction(
            liteAppKey = "mail-app",
            url = "https://mail.example/inbox/42",
            navigateToSettings = true,
        )
        repository.putPendingUrl(action)

        val consumedFirst = repository.consumePendingUrl("mail-app")
        val consumedSecond = repository.consumePendingUrl("mail-app")

        assertEquals(action, consumedFirst)
        assertNull(consumedSecond)
    }

    @Test
    fun settingsAndPermissions_jsonAdapters_roundtripAndUpdateCleanly() = runTest(testDispatcher) {
        assertEquals(CoreWebViewSettings(), repository.getSettings(DEFAULT_LITE_APP_KEY))
        assertEquals(Permissions(), repository.getPermissions(DEFAULT_LITE_APP_KEY))

        val customSettings = CoreWebViewSettings(
            dayNightMode = DayNightMode.NIGHT,
            allowDarkening = false,
            loadImages = false,
            userAgent = CoreWebViewSettings.USER_AGENT_DESKTOP,
            textZoom = 130,
            saveData = true,
            javascript = false,
            blockMalware = false,
            blockPopups = true,
            blockThirdPartyCookies = true,
            allowAppLaunches = false,
            allowAppInstalls = false,
            fullScreen = true,
            frameless = true,
            pullToRefresh = true,
            openLinks = OpenLinksMode.BROWSER,
        )
        val customPermissions = Permissions(
            location = PermissionState.GRANTED,
            files = PermissionState.DENIED,
            cameraMic = PermissionState.GRANTED,
        )

        repository.upsertLiteApp(
            LiteApp(
                key = "custom-app",
                name = "Custom",
                startUrl = "https://custom.example/",
                settings = customSettings,
                permissions = customPermissions,
            )
        )

        assertEquals(customSettings, repository.getSettings("custom-app"))
        assertEquals(customPermissions, repository.getPermissions("custom-app"))

        val updatedSettings = customSettings.copy(textZoom = 90, openLinks = OpenLinksMode.IN_APP)
        val updatedPermissions = customPermissions.copy(files = PermissionState.GRANTED)
        repository.updateSettings("custom-app", updatedSettings)
        repository.updatePermissions("custom-app", updatedPermissions)

        assertEquals(updatedSettings, repository.getSettings("custom-app"))
        assertEquals(updatedPermissions, repository.getPermissions("custom-app"))

        repository.updateSettings(DEFAULT_LITE_APP_KEY, updatedSettings)
        assertEquals(updatedSettings, repository.getSettings(DEFAULT_LITE_APP_KEY))
    }

    @Test
    fun sandboxMetadataAndVacuum_roundtripAndExecuteOutsideTransaction() = runTest(testDispatcher) {
        val blueMeta = SandboxMetadata(
            sandbox = Sandbox.BLUE,
            label = "Work",
            enabled = true,
        )
        repository.upsertSandboxMetadata(blueMeta)
        repository.updateSandboxLabel(Sandbox.BLUE, "Work Account")
        repository.updateSandboxLabel(Sandbox.GREEN, "Personal")

        val metadataBySandbox = repository.getSandboxMetadata().associateBy { it.sandbox }
        assertEquals("Work Account", metadataBySandbox[Sandbox.BLUE]?.label)
        assertEquals(true, metadataBySandbox[Sandbox.BLUE]?.enabled)
        assertEquals("Personal", metadataBySandbox[Sandbox.GREEN]?.label)
        assertEquals(true, metadataBySandbox[Sandbox.GREEN]?.enabled)

        repository.vacuum()
    }

    @Test
    fun endpointsTagsAndUserScripts_crudOperations_updateToggleAndDeleteCleanly() = runTest(testDispatcher) {
        repository.upsertLiteApp(
            LiteApp(
                key = "crud-app",
                name = "CRUD App",
                startUrl = "https://crud.example/",
            )
        )
        repository.insertEndpoint(
            Endpoint(
                liteAppKey = "crud-app",
                role = EndpointRole.BOOKMARK,
                url = "https://crud.example/docs",
                enabled = true,
                name = "Docs",
                displayOrder = 1L,
            )
        )
        val inserted = repository.getEndpoints("crud-app", EndpointRole.BOOKMARK).single()
        repository.updateEndpoint(inserted.copy(name = "API Docs", url = "https://crud.example/api", displayOrder = 0L))
        repository.setEndpointEnabled(inserted.id, enabled = false)
        val updated = repository.getEndpoints("crud-app", EndpointRole.BOOKMARK).single()
        assertEquals("API Docs", updated.name)
        assertEquals("https://crud.example/api", updated.url)
        assertFalse(updated.enabled)
        repository.deleteEndpoint(inserted.id)
        assertTrue(repository.getEndpoints("crud-app", EndpointRole.BOOKMARK).isEmpty())

        repository.insertTag("TagA", displayOrder = 1L)
        repository.insertTag("TagB", displayOrder = 2L)
        val tags = repository.getAllTags()
        repository.addTagToLiteApp("crud-app", tags[0].id)
        repository.addTagToLiteApp("crud-app", tags[1].id)
        assertEquals(listOf("TagA", "TagB"), repository.getTagNamesForLiteApp("crud-app"))
        repository.removeTagFromLiteApp("crud-app", tags[0].id)
        assertEquals(listOf("TagB"), repository.getTagNamesForLiteApp("crud-app"))
        repository.deleteTag(tags[1].id)
        assertTrue(repository.getTagNamesForLiteApp("crud-app").isEmpty())

        val script = UserScriptRef("cleanup.user.js")
        repository.addUserScriptToLiteApp("crud-app", script)
        assertEquals(listOf(script), repository.getUserScriptsForLiteApp("crud-app"))
        repository.removeUserScriptFromLiteApp("crud-app", script)
        assertTrue(repository.getUserScriptsForLiteApp("crud-app").isEmpty())
    }

    @Test
    fun observeAllLiteApps_withDefaultRowAndMutations_emitsFullLiteAppsIncludingThemeColor() = runTest(testDispatcher) {
        repository.upsertLiteApp(
            LiteApp(
                key = DEFAULT_LITE_APP_KEY,
                name = "Defaults",
                startUrl = "https://default.invalid/",
                displayOrder = -1L,
            )
        )
        repository.upsertLiteApp(
            LiteApp(
                key = "app-b",
                name = "Beta",
                startUrl = "https://beta.example/",
                themeColorHex = "#112233",
                displayOrder = 2L,
            )
        )
        repository.upsertLiteApp(
            LiteApp(
                key = "app-a",
                name = "Alpha",
                startUrl = "https://alpha.example/",
                themeColorHex = "#445566",
                displayOrder = 1L,
            )
        )

        val observed = repository.observeAllLiteApps().first()
        assertEquals(listOf("app-a", "app-b"), observed.map { it.key })
        assertFalse(observed.any { it.key == DEFAULT_LITE_APP_KEY })
        assertEquals("#445566", observed[0].themeColorHex)
        assertEquals("#112233", observed[1].themeColorHex)
    }

    @Test
    fun tagWrappersAndReorder_persistOrderUpdatesAndAssignmentsAtomically() = runTest(testDispatcher) {
        repository.upsertLiteApp(
            LiteApp(
                key = "app-a",
                name = "Alpha",
                startUrl = "https://alpha.example/",
                displayOrder = 0L,
            ),
        )
        repository.upsertLiteApp(
            LiteApp(
                key = "app-b",
                name = "Beta",
                startUrl = "https://beta.example/",
                displayOrder = 1L,
            ),
        )
        repository.upsertLiteApp(
            LiteApp(
                key = "app-c",
                name = "Gamma",
                startUrl = "https://gamma.example/",
                displayOrder = 2L,
            ),
        )

        repository.insertTag("Work", displayOrder = 0L)
        repository.insertTag("News", displayOrder = 1L)
        val initialTags = repository.getAllTags()
        val workTag = initialTags.single { it.name == "Work" }
        val newsTag = initialTags.single { it.name == "News" }

        repository.updateTag(workTag.id, "Office", displayOrder = 5L)
        val afterUpdate = repository.getAllTags()
        assertEquals(listOf("News", "Office"), afterUpdate.map { it.name })
        assertEquals(5L, afterUpdate.single { it.id == workTag.id }.displayOrder)

        repository.addTagToLiteApp("app-b", workTag.id)
        repository.addTagToLiteApp("app-a", workTag.id)
        repository.addTagToLiteApp("app-a", newsTag.id)

        assertEquals(listOf("app-a", "app-b"), repository.getLiteAppKeysForTag(workTag.id))
        assertEquals(listOf("app-a"), repository.getLiteAppKeysForTag(newsTag.id))

        val tagMap = repository.getTagIdsByLiteApp()
        assertEquals(setOf(workTag.id, newsTag.id), tagMap["app-a"])
        assertEquals(setOf(workTag.id), tagMap["app-b"])
        assertNull(tagMap["app-c"])

        val updatedWorkTag = afterUpdate.single { it.id == workTag.id }
        val updatedNewsTag = afterUpdate.single { it.id == newsTag.id }
        repository.reorderTags(listOf(updatedWorkTag, updatedNewsTag))
        val reorderedTags = repository.getAllTags()
        assertEquals(listOf(workTag.id, newsTag.id), reorderedTags.map { it.id })
        assertEquals(listOf(0L, 1L), reorderedTags.map { it.displayOrder })

        repository.reorderLiteApps(listOf("app-c", "app-a", "app-b"))
        val reorderedApps = repository.getAllLiteApps()
        assertEquals(listOf("app-c", "app-a", "app-b"), reorderedApps.map { it.key })
        assertEquals(listOf(0L, 1L, 2L), reorderedApps.map { it.displayOrder })

        repository.updateSandboxLabel(Sandbox.BLUE, "Work Account")
        repository.setSandboxEnabled(Sandbox.BLUE, enabled = false)
        repository.setSandboxEnabled(Sandbox.RED, enabled = true)
        val sandboxByType = repository.getSandboxMetadata().associateBy { it.sandbox }
        assertEquals("Work Account", sandboxByType[Sandbox.BLUE]?.label)
        assertEquals(false, sandboxByType[Sandbox.BLUE]?.enabled)
        assertNull(sandboxByType[Sandbox.RED]?.label)
        assertEquals(true, sandboxByType[Sandbox.RED]?.enabled)

        assertEquals(0, repository.countAllEndpoints())
        repository.insertEndpoint(
            Endpoint(
                liteAppKey = "app-a",
                role = EndpointRole.BOOKMARK,
                url = "https://alpha.example/bm",
                enabled = true,
                name = "Bookmark",
            ),
        )
        repository.insertEndpoint(
            Endpoint(
                liteAppKey = "app-a",
                role = EndpointRole.FEED,
                url = "https://alpha.example/feed.xml",
                enabled = false,
                name = "Feed",
            ),
        )
        repository.insertEndpoint(
            Endpoint(
                liteAppKey = "app-b",
                role = EndpointRole.SEARCH,
                url = "https://beta.example/search?q=%s",
                enabled = true,
                name = "Search",
            ),
        )
        assertEquals(3, repository.countAllEndpoints())
    }

    @Test
    fun userScriptAttachmentsAndRemoveAll_tracksNonDefaultAppsAndDetachesEveryWhere() = runTest(testDispatcher) {
        repository.upsertLiteApp(
            LiteApp(
                key = DEFAULT_LITE_APP_KEY,
                name = "Defaults",
                startUrl = "",
            ),
        )
        repository.upsertLiteApp(
            LiteApp(
                key = "app-a",
                name = "Alpha",
                startUrl = "https://alpha.example/",
                displayOrder = 0L,
            ),
        )
        repository.upsertLiteApp(
            LiteApp(
                key = "app-b",
                name = "Beta",
                startUrl = "https://beta.example/",
                displayOrder = 1L,
            ),
        )
        repository.upsertLiteApp(
            LiteApp(
                key = "app-c",
                name = "Gamma",
                startUrl = "https://gamma.example/",
                displayOrder = 2L,
            ),
        )

        val darkScript = UserScriptRef("dark.user.js")
        val scrollScript = UserScriptRef("scroll.user.js")
        repository.addUserScriptToLiteApp(DEFAULT_LITE_APP_KEY, darkScript)
        repository.addUserScriptToLiteApp("app-a", darkScript)
        repository.addUserScriptToLiteApp("app-b", darkScript)
        repository.addUserScriptToLiteApp("app-b", scrollScript)

        val attachments = repository.getUserScriptAttachmentsByFileName()
        assertEquals(setOf("app-a", "app-b"), attachments["dark.user.js"])
        assertEquals(setOf("app-b"), attachments["scroll.user.js"])
        assertEquals(2, attachments.size)

        repository.removeUserScriptFromAllLiteApps(darkScript)

        assertTrue(repository.getUserScriptsForLiteApp(DEFAULT_LITE_APP_KEY).isEmpty())
        assertTrue(repository.getUserScriptsForLiteApp("app-a").isEmpty())
        assertEquals(listOf(scrollScript), repository.getUserScriptsForLiteApp("app-b"))
        assertEquals(mapOf("scroll.user.js" to setOf("app-b")), repository.getUserScriptAttachmentsByFileName())
    }

    @Test
    fun exportAndRestoreBundles_skipOverwriteNewTagsDisplayOrderAndDefaultRejection() = runTest(testDispatcher) {
        repository.upsertLiteApp(
            LiteApp(
                key = DEFAULT_LITE_APP_KEY,
                name = "Defaults",
                startUrl = "",
                displayOrder = 99L,
            ),
        )
        repository.upsertLiteApp(
            LiteApp(
                key = "app-1",
                name = "App One",
                startUrl = "https://one.example/",
                sandbox = Sandbox.BLUE.suffix,
                themeColorHex = "#112233",
                displayOrder = 2L,
                priority = 5L,
            ),
        )
        repository.insertEndpoint(
            Endpoint(
                liteAppKey = "app-1",
                role = EndpointRole.BOOKMARK,
                url = "https://one.example/docs",
                enabled = true,
                name = "Docs",
                displayOrder = 0L,
            ),
        )
        repository.insertTag("Work", displayOrder = 0L)
        repository.insertTag("News", displayOrder = 1L)
        val initialTags = repository.getAllTags()
        repository.addTagToLiteApp("app-1", initialTags.single { it.name == "Work" }.id)
        repository.addTagToLiteApp("app-1", initialTags.single { it.name == "News" }.id)
        repository.addUserScriptToLiteApp("app-1", UserScriptRef("alpha.user.js"))
        val pendingAction = PendingUrlAction(
            liteAppKey = "app-1",
            url = "https://one.example/pending",
            navigateToSettings = true,
        )
        repository.putPendingUrl(pendingAction)

        assertNull(repository.getLiteAppExportBundle(DEFAULT_LITE_APP_KEY))
        assertNull(repository.getLiteAppExportBundle("default"))
        assertNull(repository.getLiteAppExportBundle("missing-key"))

        val singleBundle = repository.getLiteAppExportBundle("app-1")
        assertNotNull(singleBundle)
        assertEquals("App One", singleBundle!!.liteApp.name)
        assertEquals(1, singleBundle.endpoints.size)
        assertEquals(listOf("Work", "News"), singleBundle.tagNames)
        assertEquals(listOf(UserScriptRef("alpha.user.js")), singleBundle.userScripts)

        val allBundles = repository.getAllLiteAppExportBundles()
        assertEquals(listOf("app-1"), allBundles.map { it.liteApp.key })

        for (badKey in listOf(DEFAULT_LITE_APP_KEY, "default", "", "../evil", ".hidden")) {
            var threw = false
            try {
                repository.restoreLiteAppBundle(
                    LiteAppRestoreBundle(
                        liteApp = LiteApp(key = badKey, name = "Invalid", startUrl = "https://bad.example/"),
                        endpoints = emptyList(),
                        tagNames = emptyList(),
                        userScripts = emptyList(),
                    ),
                    overwriteExisting = true,
                )
            } catch (_: IllegalArgumentException) {
                threw = true
            }
            assertTrue("Expected IllegalArgumentException for key '$badKey'", threw)
        }

        val originalId = repository.getByKey("app-1")!!.id
        val overwriteBundle = LiteAppRestoreBundle(
            liteApp = LiteApp(
                key = "app-1",
                name = "App One Restored",
                startUrl = "https://one.example/home",
                sandbox = Sandbox.GREEN.suffix,
                themeColorHex = "#445566",
                displayOrder = null,
                priority = 9L,
                settings = CoreWebViewSettings(textZoom = 125),
                permissions = Permissions(location = PermissionState.GRANTED),
            ),
            endpoints = listOf(
                Endpoint(
                    liteAppKey = "other-source-key",
                    role = EndpointRole.SEARCH,
                    url = "https://one.example/search?q=%s",
                    enabled = true,
                    name = "Search",
                    displayOrder = 0L,
                ),
            ),
            tagNames = listOf(" work ", "Reading", "reading"),
            userScripts = listOf(UserScriptRef("beta.user.js")),
        )

        // overwriteExisting = false skips conflict and preserves original app & children.
        assertFalse(repository.restoreLiteAppBundle(overwriteBundle, overwriteExisting = false))
        assertEquals("App One", repository.getByKey("app-1")?.name)
        assertEquals(listOf("Work", "News"), repository.getTagNamesForLiteApp("app-1"))
        assertEquals(listOf(UserScriptRef("alpha.user.js")), repository.getUserScriptsForLiteApp("app-1"))

        // overwriteExisting = true preserves _id, existing displayOrder (when null), and PendingUrl.
        assertTrue(repository.restoreLiteAppBundle(overwriteBundle, overwriteExisting = true))
        val restoredOne = repository.getByKey("app-1")!!
        assertEquals(originalId, restoredOne.id)
        assertEquals("App One Restored", restoredOne.name)
        assertEquals("https://one.example/home", restoredOne.startUrl)
        assertEquals(Sandbox.GREEN.suffix, restoredOne.sandbox)
        assertEquals(2L, restoredOne.displayOrder)
        assertEquals(125, restoredOne.settings.textZoom)
        assertEquals(PermissionState.GRANTED, restoredOne.permissions.location)
        assertEquals(pendingAction, repository.consumePendingUrl("app-1"))

        val restoredEndpoints = repository.getAllEndpoints("app-1")
        assertEquals(1, restoredEndpoints.size)
        assertEquals("app-1", restoredEndpoints.single().liteAppKey)
        assertEquals(EndpointRole.SEARCH, restoredEndpoints.single().role)
        assertEquals(listOf("Work", "Reading"), repository.getTagNamesForLiteApp("app-1"))
        assertEquals(listOf(UserScriptRef("beta.user.js")), repository.getUserScriptsForLiteApp("app-1"))

        // New insert with displayOrder == null gets (max existing non-DEFAULT 2L) + 1L = 3L.
        val newBundle = LiteAppRestoreBundle(
            liteApp = LiteApp(
                key = "app-2",
                name = "App Two",
                startUrl = "https://two.example/",
                displayOrder = null,
            ),
            endpoints = listOf(
                Endpoint(
                    liteAppKey = "app-2",
                    role = EndpointRole.FEED,
                    url = "https://two.example/rss.xml",
                    enabled = true,
                    name = "Feed",
                    displayOrder = 0L,
                ),
            ),
            tagNames = listOf("Tech", "reading"),
            userScripts = emptyList(),
        )
        assertTrue(repository.restoreLiteAppBundle(newBundle, overwriteExisting = false))
        val insertedTwo = repository.getByKey("app-2")!!
        assertEquals(3L, insertedTwo.displayOrder)
        assertEquals(listOf("Reading", "Tech"), repository.getTagNamesForLiteApp("app-2"))

        val tagsAfterRestore = repository.getAllTags().associateBy { it.name }
        assertEquals(0L, tagsAfterRestore["Work"]?.displayOrder)
        assertEquals(1L, tagsAfterRestore["News"]?.displayOrder)
        assertEquals(2L, tagsAfterRestore["Reading"]?.displayOrder)
        assertEquals(3L, tagsAfterRestore["Tech"]?.displayOrder)
        assertEquals(4, tagsAfterRestore.size)
    }

    @Test
    fun userAgentPropagation_replaceAndReset_updatesMatchingLiteAppsAndDefaultWhilePreservingOtherSettings() = runTest(testDispatcher) {
        // Without DEFAULT row present, count and mutations safely affect only matching rows.
        assertEquals(0, repository.countLiteAppsUsingUserAgent("CustomUA/1.0"))
        assertEquals(0, repository.replaceUserAgentAcrossLiteApps("CustomUA/1.0", "EditedUA/2.0"))
        assertEquals(0, repository.resetDeletedUserAgentAcrossLiteApps("CustomUA/1.0"))

        repository.upsertLiteApp(
            LiteApp(
                key = "app-1",
                name = "App One",
                startUrl = "https://one.example/",
                settings = CoreWebViewSettings(
                    userAgent = "CustomUA/1.0",
                    desktopMode = true,
                    textZoom = 130,
                    saveData = true,
                ),
            ),
        )
        repository.upsertLiteApp(
            LiteApp(
                key = "app-2",
                name = "App Two",
                startUrl = "https://two.example/",
                settings = CoreWebViewSettings(
                    userAgent = "CustomUA/1.0",
                    desktopMode = false,
                    textZoom = 110,
                ),
            ),
        )
        repository.upsertLiteApp(
            LiteApp(
                key = "app-3",
                name = "App Three",
                startUrl = "https://three.example/",
                settings = CoreWebViewSettings(
                    userAgent = "OtherUA/2.0",
                    desktopMode = true,
                    textZoom = 95,
                ),
            ),
        )
        repository.upsertLiteApp(
            LiteApp(
                key = DEFAULT_LITE_APP_KEY,
                name = DEFAULT_LITE_APP_KEY,
                startUrl = "",
                settings = CoreWebViewSettings(
                    userAgent = "CustomUA/1.0",
                    desktopMode = true,
                    textZoom = 105,
                ),
            ),
        )

        assertEquals(3, repository.countLiteAppsUsingUserAgent("CustomUA/1.0"))
        assertEquals(1, repository.countLiteAppsUsingUserAgent("OtherUA/2.0"))

        assertEquals(3, repository.replaceUserAgentAcrossLiteApps("CustomUA/1.0", "EditedUA/2.0"))

        val app1AfterReplace = repository.getSettings("app-1")
        assertEquals("EditedUA/2.0", app1AfterReplace.userAgent)
        assertTrue(app1AfterReplace.desktopMode)
        assertEquals(130, app1AfterReplace.textZoom)
        assertTrue(app1AfterReplace.saveData)

        val app2AfterReplace = repository.getSettings("app-2")
        assertEquals("EditedUA/2.0", app2AfterReplace.userAgent)
        assertFalse(app2AfterReplace.desktopMode)
        assertEquals(110, app2AfterReplace.textZoom)

        val defaultAfterReplace = repository.getSettings(DEFAULT_LITE_APP_KEY)
        assertEquals("EditedUA/2.0", defaultAfterReplace.userAgent)
        assertTrue(defaultAfterReplace.desktopMode)
        assertEquals(105, defaultAfterReplace.textZoom)

        val app3Untouched = repository.getSettings("app-3")
        assertEquals("OtherUA/2.0", app3Untouched.userAgent)
        assertTrue(app3Untouched.desktopMode)
        assertEquals(95, app3Untouched.textZoom)

        assertEquals(0, repository.countLiteAppsUsingUserAgent("CustomUA/1.0"))
        assertEquals(3, repository.countLiteAppsUsingUserAgent("EditedUA/2.0"))

        assertEquals(3, repository.resetDeletedUserAgentAcrossLiteApps("EditedUA/2.0"))

        val app1AfterReset = repository.getSettings("app-1")
        assertEquals(CoreWebViewSettings.USER_AGENT_MOBILE, app1AfterReset.userAgent)
        assertFalse(app1AfterReset.desktopMode)
        assertEquals(130, app1AfterReset.textZoom)
        assertTrue(app1AfterReset.saveData)

        val app2AfterReset = repository.getSettings("app-2")
        assertEquals(CoreWebViewSettings.USER_AGENT_MOBILE, app2AfterReset.userAgent)
        assertFalse(app2AfterReset.desktopMode)
        assertEquals(110, app2AfterReset.textZoom)

        val defaultAfterReset = repository.getSettings(DEFAULT_LITE_APP_KEY)
        assertEquals(CoreWebViewSettings.USER_AGENT_MOBILE, defaultAfterReset.userAgent)
        assertFalse(defaultAfterReset.desktopMode)
        assertEquals(105, defaultAfterReset.textZoom)

        assertEquals("OtherUA/2.0", repository.getSettings("app-3").userAgent)
        assertTrue(repository.getSettings("app-3").desktopMode)
    }

    @Test
    fun exportAndRestoreBundles_sandboxMetadataExportRulesAndMergeSemantics() = runTest(testDispatcher) {
        // Absent sandbox metadata -> omitted
        repository.upsertLiteApp(
            LiteApp(
                key = "blue-app",
                name = "Blue App",
                startUrl = "https://blue.example/",
                sandbox = Sandbox.BLUE.suffix,
            ),
        )
        assertNull(repository.getLiteAppExportBundle("blue-app")?.sandboxMetadata)

        // Default sandbox metadata (label=null, enabled=true) -> omitted
        repository.upsertSandboxMetadata(SandboxMetadata(Sandbox.BLUE, label = null, enabled = true))
        assertNull(repository.getLiteAppExportBundle("blue-app")?.sandboxMetadata)

        // Non-default sandbox metadata -> attached
        val blueCustom = SandboxMetadata(Sandbox.BLUE, label = "Work", enabled = false)
        repository.upsertSandboxMetadata(blueCustom)
        assertEquals(blueCustom, repository.getLiteAppExportBundle("blue-app")?.sandboxMetadata)

        // DEFAULT sandbox -> ignored even if row exists in SandboxMetadata
        repository.upsertLiteApp(
            LiteApp(
                key = "default-app",
                name = "Default App",
                startUrl = "https://default.example/",
                sandbox = Sandbox.DEFAULT.suffix,
            ),
        )
        repository.upsertSandboxMetadata(SandboxMetadata(Sandbox.DEFAULT, label = "Main", enabled = false))
        assertNull(repository.getLiteAppExportBundle("default-app")?.sandboxMetadata)

        // Restore on fresh DB (for GREEN) inserts SandboxMetadata
        val greenBundle = LiteAppRestoreBundle(
            liteApp = LiteApp(
                key = "green-app",
                name = "Green App",
                startUrl = "https://green.example/",
                sandbox = Sandbox.GREEN.suffix,
            ),
            endpoints = emptyList(),
            tagNames = emptyList(),
            userScripts = emptyList(),
            sandboxMetadata = SandboxMetadata(Sandbox.GREEN, label = "  Personal  ", enabled = false),
        )
        assertTrue(repository.restoreLiteAppBundle(greenBundle, overwriteExisting = false))
        val greenMeta = repository.getSandboxMetadata().single { it.sandbox == Sandbox.GREEN }
        assertEquals(SandboxMetadata(Sandbox.GREEN, label = "Personal", enabled = false), greenMeta)

        // Restore with overwriteExisting = false on a new app whose sandbox already has SandboxMetadata
        // fills only blank label while keeping existing enabled flag.
        repository.upsertSandboxMetadata(SandboxMetadata(Sandbox.RED, label = "   ", enabled = false))
        val redFillLabelBundle = LiteAppRestoreBundle(
            liteApp = LiteApp(
                key = "red-app-1",
                name = "Red App 1",
                startUrl = "https://red1.example/",
                sandbox = Sandbox.RED.suffix,
            ),
            endpoints = emptyList(),
            tagNames = emptyList(),
            userScripts = emptyList(),
            sandboxMetadata = SandboxMetadata(Sandbox.RED, label = "Finance", enabled = true),
        )
        assertTrue(repository.restoreLiteAppBundle(redFillLabelBundle, overwriteExisting = false))
        val redAfterFill = repository.getSandboxMetadata().single { it.sandbox == Sandbox.RED }
        assertEquals(SandboxMetadata(Sandbox.RED, label = "Finance", enabled = false), redAfterFill)

        // With non-blank existing label and overwriteExisting = false, neither label nor enabled is overwritten.
        val redDoNotOverwriteBundle = LiteAppRestoreBundle(
            liteApp = LiteApp(
                key = "red-app-2",
                name = "Red App 2",
                startUrl = "https://red2.example/",
                sandbox = Sandbox.RED.suffix,
            ),
            endpoints = emptyList(),
            tagNames = emptyList(),
            userScripts = emptyList(),
            sandboxMetadata = SandboxMetadata(Sandbox.RED, label = "Other", enabled = true),
        )
        assertTrue(repository.restoreLiteAppBundle(redDoNotOverwriteBundle, overwriteExisting = false))
        val redAfterSkip = repository.getSandboxMetadata().single { it.sandbox == Sandbox.RED }
        assertEquals(SandboxMetadata(Sandbox.RED, label = "Finance", enabled = false), redAfterSkip)

        // With overwriteExisting = true, restores both non-blank label and enabled.
        val redOverwriteBundle = redDoNotOverwriteBundle.copy(
            sandboxMetadata = SandboxMetadata(Sandbox.RED, label = "Shopping", enabled = true),
        )
        assertTrue(repository.restoreLiteAppBundle(redOverwriteBundle, overwriteExisting = true))
        val redAfterOverwrite = repository.getSandboxMetadata().single { it.sandbox == Sandbox.RED }
        assertEquals(SandboxMetadata(Sandbox.RED, label = "Shopping", enabled = true), redAfterOverwrite)

        // Mismatched sandbox metadata or DEFAULT/INCOGNITO metadata is ignored.
        val mismatchBundle = LiteAppRestoreBundle(
            liteApp = LiteApp(
                key = "purple-app",
                name = "Purple App",
                startUrl = "https://purple.example/",
                sandbox = Sandbox.PURPLE.suffix,
            ),
            endpoints = emptyList(),
            tagNames = emptyList(),
            userScripts = emptyList(),
            sandboxMetadata = SandboxMetadata(Sandbox.YELLOW, label = "Tampered", enabled = false),
        )
        assertTrue(repository.restoreLiteAppBundle(mismatchBundle, overwriteExisting = true))
        assertNull(repository.getSandboxMetadata().firstOrNull { it.sandbox == Sandbox.YELLOW })

        val incognitoBundle = LiteAppRestoreBundle(
            liteApp = LiteApp(
                key = "incognito-app",
                name = "Incognito App",
                startUrl = "https://incognito.example/",
                sandbox = Sandbox.INCOGNITO.suffix,
            ),
            endpoints = emptyList(),
            tagNames = emptyList(),
            userScripts = emptyList(),
            sandboxMetadata = SandboxMetadata(Sandbox.INCOGNITO, label = "Secret", enabled = false),
        )
        assertTrue(repository.restoreLiteAppBundle(incognitoBundle, overwriteExisting = true))
        assertNull(repository.getSandboxMetadata().firstOrNull { it.sandbox == Sandbox.INCOGNITO })
    }

    @Test
    fun exportAndRestoreBundles_v6CustomProfilePolicyAndDomainRuleConflictRules() = runTest(testDispatcher) {
        val policyRepo = SandboxPolicyRepository(database, testDispatcher)
        val workProfile = policyRepo.createCustomProfile("Work Profile", "#1188CC")
        val workId = SandboxId.CustomProfile(workProfile.profileId)
        val workPolicy = SandboxPolicy(
            sandboxId = workId,
            ephemeral = true,
            flagSecure = true,
            requireAuth = true,
            authTimeout = SandboxAuthTimeout.ONE_MINUTE,
            outboundMode = OutboundContainmentMode.ROUTE_TO_INCOGNITO,
        )
        policyRepo.upsertPolicy(workPolicy)
        policyRepo.upsertDomainRule(SandboxDomainRule("work.example", workId, enabled = true))
        policyRepo.upsertDomainRule(SandboxDomainRule("disabled.example", workId, enabled = false))

        repository.upsertLiteApp(
            LiteApp(
                key = "work-app",
                name = "Work App",
                startUrl = "https://work.example/",
                sandbox = workProfile.profileId,
            ),
        )

        val exported = repository.getLiteAppExportBundle("work-app")!!
        assertEquals(workProfile, exported.customSandboxProfile)
        assertEquals(workPolicy.copy(updatedAtMs = exported.sandboxPolicy!!.updatedAtMs), exported.sandboxPolicy)
        assertEquals(listOf("work.example"), exported.sandboxDomainRules.map { it.hostPattern })

        // Default policy is omitted from export.
        repository.upsertLiteApp(
            LiteApp(
                key = "plain-red",
                name = "Plain Red",
                startUrl = "https://red.example/",
                sandbox = Sandbox.RED.suffix,
            ),
        )
        assertNull(repository.getLiteAppExportBundle("plain-red")?.sandboxPolicy)

        // Restore a brand-new custom profile bundle onto a fresh app when < 64 profiles.
        val newProfileId = SandboxId.CustomProfile("profile.corp")
        val corpBundle = LiteAppRestoreBundle(
            liteApp = LiteApp(
                key = "corp-app",
                name = "Corp App",
                startUrl = "https://corp.example/",
                sandbox = newProfileId.profileId,
            ),
            endpoints = emptyList(),
            tagNames = emptyList(),
            userScripts = emptyList(),
            customSandboxProfile = CustomSandboxProfile(newProfileId.profileId, "Corp", "#224466", enabled = true),
            sandboxPolicy = SandboxPolicy(
                sandboxId = newProfileId,
                flagSecure = true,
                outboundMode = OutboundContainmentMode.BLOCK,
            ),
            sandboxDomainRules = listOf(
                SandboxDomainRule("corp.example", newProfileId),
                // Owned locally by workId -> must be skipped!
                SandboxDomainRule("work.example", newProfileId),
            ),
        )
        assertTrue(repository.restoreLiteAppBundle(corpBundle, overwriteExisting = false))
        assertEquals(newProfileId.profileId, repository.getByKey("corp-app")?.sandbox)
        assertTrue(policyRepo.getCustomProfiles().any { it.profileId == newProfileId.profileId })
        assertTrue(policyRepo.getPolicy(newProfileId).flagSecure)
        assertEquals(OutboundContainmentMode.BLOCK, policyRepo.getPolicy(newProfileId).outboundMode)

        val rulesAfterCorp = policyRepo.observeAllDomainRules().first().associateBy { it.hostPattern }
        assertEquals(newProfileId, rulesAfterCorp["corp.example"]?.sandboxId)
        assertEquals(workId, rulesAfterCorp["work.example"]?.sandboxId)

        // Restore onto a container that ALREADY has a local customized SandboxPolicy:
        // overwriteExisting = false preserves local policy (even when restoring a new Lite-App key).
        val blueId = SandboxId.BuiltIn(Sandbox.BLUE)
        val localBluePolicy = SandboxPolicy(
            sandboxId = blueId,
            proxy = SandboxProxyConfig(ProxyScheme.SOCKS5, "127.0.0.1", 1080),
            flagSecure = false,
            outboundMode = OutboundContainmentMode.ALLOW_ALL,
        )
        policyRepo.upsertPolicy(localBluePolicy)

        val blueNewAppBundle = LiteAppRestoreBundle(
            liteApp = LiteApp(
                key = "blue-new",
                name = "Blue New",
                startUrl = "https://blue.example/",
                sandbox = Sandbox.BLUE.suffix,
            ),
            endpoints = emptyList(),
            tagNames = emptyList(),
            userScripts = emptyList(),
            sandboxPolicy = SandboxPolicy(
                sandboxId = blueId,
                flagSecure = true,
                outboundMode = OutboundContainmentMode.ROUTE_EXTERNAL_BROWSER,
            ),
        )
        assertTrue(repository.restoreLiteAppBundle(blueNewAppBundle, overwriteExisting = false))
        val bluePolicyAfterNoOverwrite = policyRepo.getPolicy(blueId)
        assertEquals(localBluePolicy.proxy, bluePolicyAfterNoOverwrite.proxy)
        assertFalse(bluePolicyAfterNoOverwrite.flagSecure)

        // With overwriteExisting = true, local customized SandboxPolicy is overwritten.
        assertTrue(repository.restoreLiteAppBundle(blueNewAppBundle, overwriteExisting = true))
        val bluePolicyAfterOverwrite = policyRepo.getPolicy(blueId)
        assertNull(bluePolicyAfterOverwrite.proxy)
        assertTrue(bluePolicyAfterOverwrite.flagSecure)
        assertEquals(OutboundContainmentMode.ROUTE_EXTERNAL_BROWSER, bluePolicyAfterOverwrite.outboundMode)

        // When >= 64 custom profiles exist, restoring a missing profile.<slug> falls back to DEFAULT (null).
        val currentCount = policyRepo.getCustomProfiles().size
        for (i in currentCount until SandboxId.MAX_CUSTOM_PROFILES) {
            policyRepo.createCustomProfile("Filler $i", "#555555")
        }
        val overflowProfileId = SandboxId.CustomProfile("profile.overflow")
        val overflowBundle = LiteAppRestoreBundle(
            liteApp = LiteApp(
                key = "overflow-app",
                name = "Overflow App",
                startUrl = "https://overflow.example/",
                sandbox = overflowProfileId.profileId,
            ),
            endpoints = emptyList(),
            tagNames = emptyList(),
            userScripts = emptyList(),
            customSandboxProfile = CustomSandboxProfile(overflowProfileId.profileId, "Overflow", "#999999"),
            sandboxPolicy = SandboxPolicy(sandboxId = overflowProfileId, flagSecure = true),
            sandboxDomainRules = listOf(SandboxDomainRule("overflow.example", overflowProfileId)),
        )
        assertTrue(repository.restoreLiteAppBundle(overflowBundle, overwriteExisting = false))
        assertNull(repository.getByKey("overflow-app")?.sandbox)
        assertFalse(policyRepo.getCustomProfiles().any { it.profileId == overflowProfileId.profileId })
        assertFalse(policyRepo.getPolicy(SandboxId.BuiltIn(Sandbox.DEFAULT)).flagSecure)
        assertNull(policyRepo.observeAllDomainRules().first().firstOrNull { it.hostPattern == "overflow.example" })
    }

    @Test
    fun bulkQueries_constantStatementCountsAndFullParityAcrossHomeExportAndChildDeletes() = runTest(testDispatcher) {
        val rawDriver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY)
        LiteBoxDatabase.Schema.create(rawDriver)
        rawDriver.execute(null, "PRAGMA foreign_keys = ON", 0)
        val countedDriver = QueryCountingSqlDriver(rawDriver)
        val countedDb = DatabaseFactory.createLiteBoxDatabase(countedDriver)
        val countedRepo = LiteAppRepository(countedDb, countedDriver, testDispatcher)
        val policyRepo = SandboxPolicyRepository(countedDb, testDispatcher)

        try {
            countedRepo.upsertLiteApp(
                LiteApp(key = DEFAULT_LITE_APP_KEY, name = "Defaults", startUrl = "", displayOrder = 99L),
            )
            countedRepo.insertEndpoint(
                Endpoint(
                    liteAppKey = DEFAULT_LITE_APP_KEY,
                    role = EndpointRole.BOOKMARK,
                    url = "https://default.example/bm",
                    enabled = true,
                    name = "Default BM",
                ),
            )
            val customProfile = policyRepo.createCustomProfile("Work", "#1166EE")
            val customId = SandboxId.CustomProfile(customProfile.profileId)
            policyRepo.upsertPolicy(SandboxPolicy(sandboxId = customId, flagSecure = true))
            policyRepo.upsertDomainRule(SandboxDomainRule("work.example", customId, enabled = true))
            policyRepo.upsertDomainRule(SandboxDomainRule("disabled.example", customId, enabled = false))

            countedRepo.insertTag("Work", displayOrder = 0L)
            countedRepo.insertTag("News", displayOrder = 1L)
            val tagsByName = countedRepo.getAllTags().associateBy { it.name }

            val appCount = 8
            for (i in 0 until appCount) {
                val key = "app-$i"
                countedRepo.upsertLiteApp(
                    LiteApp(
                        key = key,
                        name = "App $i",
                        startUrl = "https://app$i.example/",
                        sandbox = if (i % 2 == 0) customId.storageKey else Sandbox.BLUE.suffix,
                        themeColorHex = "#0${i}2244",
                        displayOrder = i.toLong(),
                    ),
                )
                countedRepo.insertEndpoint(
                    Endpoint(
                        liteAppKey = key,
                        role = EndpointRole.FEED,
                        url = "https://app$i.example/feed.xml",
                        enabled = true,
                        name = "Feed $i",
                    ),
                )
                countedRepo.addTagToLiteApp(key, tagsByName.getValue("Work").id)
                countedRepo.addUserScriptToLiteApp(key, UserScriptRef("script-$i.user.js"))
            }

            // LiteAppSubset home projection includes themeColorHex & excludes DEFAULT.
            val homeSummaries = countedRepo.getLiteAppsForHome()
            assertEquals(appCount, homeSummaries.size)
            assertEquals("#002244", homeSummaries[0].themeColorHex)
            assertEquals("#072244", homeSummaries[7].themeColorHex)
            assertEquals(appCount, countedRepo.countLiteApps())

            // updateSandbox(key, SandboxId) updates custom profile cleanly.
            countedRepo.updateSandbox("app-1", customId)
            assertEquals(customId.storageKey, countedRepo.getByKey("app-1")?.sandbox)

            // Constant query counts regardless of appCount (8 apps).
            countedDriver.resetCounts()
            assertEquals(appCount, countedRepo.countAllEndpoints())
            assertEquals(1, countedDriver.queryAndExecCount)

            countedDriver.resetCounts()
            assertEquals(appCount, countedRepo.getTagIdsByLiteApp().size)
            assertEquals(1, countedDriver.queryAndExecCount)

            countedDriver.resetCounts()
            assertEquals(appCount, countedRepo.getUserScriptAttachmentsByFileName().size)
            assertEquals(1, countedDriver.queryAndExecCount)

            countedDriver.resetCounts()
            val bulkBundles = countedRepo.getAllLiteAppExportBundles()
            assertEquals(8, countedDriver.queryAndExecCount) // 1 + 7 constant batch queries, not 1 + 7*8
            assertEquals(appCount, bulkBundles.size)
            for (bundle in bulkBundles) {
                assertEquals(countedRepo.getLiteAppExportBundle(bundle.liteApp.key), bundle)
            }

            countedDriver.resetCounts()
            countedRepo.removeUserScriptFromAllLiteApps(UserScriptRef("script-0.user.js"))
            assertEquals(1, countedDriver.queryAndExecCount)
            assertTrue(countedRepo.getUserScriptsForLiteApp("app-0").isEmpty())
        } finally {
            rawDriver.close()
        }
    }

    private class QueryCountingSqlDriver(
        private val delegate: SqlDriver,
    ) : SqlDriver by delegate {
        var queryAndExecCount: Int = 0
            private set

        fun resetCounts() {
            queryAndExecCount = 0
        }

        override fun execute(
            identifier: Int?,
            sql: String,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<Long> {
            queryAndExecCount++
            return delegate.execute(identifier, sql, parameters, binders)
        }

        override fun <R> executeQuery(
            identifier: Int?,
            sql: String,
            mapper: (SqlCursor) -> QueryResult<R>,
            parameters: Int,
            binders: (SqlPreparedStatement.() -> Unit)?,
        ): QueryResult<R> {
            queryAndExecCount++
            return delegate.executeQuery(identifier, sql, mapper, parameters, binders)
        }
    }
}
