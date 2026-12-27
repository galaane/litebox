package com.galaane.litebox.feature.admin.home

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.galaane.litebox.core.database.DatabaseFactory
import com.galaane.litebox.core.database.LiteAppRepository
import com.galaane.litebox.core.database.SandboxPolicyRepository
import com.galaane.litebox.core.model.BrowserDestination
import com.galaane.litebox.core.model.LiteApp
import com.galaane.litebox.core.model.LiteAppLaunchRequest
import com.galaane.litebox.core.model.LiteAppsSortOrder
import com.galaane.litebox.core.model.LiteAppsViewMode
import com.galaane.litebox.core.model.Sandbox
import com.galaane.litebox.core.model.SandboxId
import com.galaane.litebox.core.model.SandboxMetadata
import com.galaane.litebox.core.prefs.PrefsKeys
import com.galaane.litebox.core.prefs.PrefsRepository
import com.galaane.litebox.core.ui.icons.LiteAppIconStore
import com.galaane.litebox.feature.admin.ActiveSandboxTasksSnapshot
import com.galaane.litebox.feature.admin.AdminToastKey
import com.galaane.litebox.feature.admin.FakeSandboxRuntimeGateway
import com.galaane.litebox.feature.admin.FakeShortcutPinGateway
import com.galaane.litebox.feature.admin.OutOfOrderIoDispatcher
import com.galaane.litebox.feature.admin.PinShortcutOutcome
import com.galaane.litebox.feature.admin.SAMPLE_PNG_BYTES
import com.galaane.litebox.feature.admin.collectFlow
import com.galaane.litebox.feature.admin.openInMemoryLiteBoxDb
import com.galaane.litebox.feature.admin.openInMemoryPrefsDb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class AdminHomeViewModelTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var liteBoxDriver: JdbcSqliteDriver
    private lateinit var prefsDriver: JdbcSqliteDriver
    private lateinit var liteAppRepository: LiteAppRepository
    private lateinit var sandboxPolicyRepository: SandboxPolicyRepository
    private lateinit var prefsRepository: PrefsRepository
    private lateinit var filesDir: File
    private lateinit var fakeSandboxGateway: FakeSandboxRuntimeGateway
    private lateinit var fakeShortcutGateway: FakeShortcutPinGateway
    private var fakeClockMs: Long = 1_750_000_000_000L

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        val liteBox = openInMemoryLiteBoxDb()
        val prefs = openInMemoryPrefsDb()
        liteBoxDriver = liteBox.driver
        prefsDriver = prefs.driver

        liteAppRepository = LiteAppRepository(liteBox.db, liteBoxDriver, testDispatcher)
        sandboxPolicyRepository = SandboxPolicyRepository(liteBox.db, testDispatcher)
        prefsRepository = PrefsRepository(prefs.db, ioDispatcher = testDispatcher)
        filesDir = tempFolder.newFolder("litebox-admin-files")
        fakeSandboxGateway = FakeSandboxRuntimeGateway()
        fakeShortcutGateway = FakeShortcutPinGateway()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        liteBoxDriver.close()
        prefsDriver.close()
    }

    @Test
    fun initialLoadAndRefreshOnHostStart_loadsAppsTagsIconsAndActiveTasksWithoutClearingModalOrSearch() =
        runTest(testDispatcher) {
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = "news-app",
                    name = "Daily News",
                    startUrl = "https://news.example/",
                    sandbox = Sandbox.BLUE.suffix,
                    displayOrder = 0L,
                ),
            )
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = "docs-app",
                    name = "Kotlin Docs",
                    startUrl = "https://kotlinlang.org/docs",
                    sandbox = Sandbox.DEFAULT.suffix,
                    displayOrder = 1L,
                ),
            )
            liteAppRepository.upsertSandboxMetadata(
                SandboxMetadata(sandbox = Sandbox.BLUE, label = "Reading", enabled = true),
            )
            liteAppRepository.insertTag("News", displayOrder = 0L)
            val newsTag = liteAppRepository.getAllTags().single()
            liteAppRepository.addTagToLiteApp("news-app", newsTag.id)

            val iconInfo = LiteAppIconStore.writeIconPng(filesDir, "news-app", SAMPLE_PNG_BYTES, testDispatcher)
                .getOrThrow()
            prefsRepository.setLiteAppsViewMode(LiteAppsViewMode.GRID)
            prefsRepository.setLiteAppsSortOrder(LiteAppsSortOrder.MANUAL)
            fakeSandboxGateway.activeSnapshot = ActiveSandboxTasksSnapshot(
                totalBrowserTasks = 3,
                countsBySandbox = mapOf(Sandbox.BLUE to 2, Sandbox.DEFAULT to 1),
            )

            val vm = createViewModel()
            advanceUntilIdle()

            val initial = vm.state.value
            assertFalse(initial.isLoading)
            assertEquals(2, initial.allItems.size)
            assertEquals(2, initial.visibleItems.size)
            assertEquals(LiteAppsViewMode.GRID, initial.viewMode)
            assertEquals(LiteAppsSortOrder.MANUAL, initial.sortOrder)
            assertEquals(3, initial.activeBrowserTaskCount)
            assertEquals("Reading", initial.sandboxLabels[Sandbox.BLUE])
            assertEquals(1, initial.tags.size)
            assertEquals(1, initial.tags.single().liteAppCount)

            val newsItem = initial.allItems.first { it.liteApp.key == "news-app" }
            assertEquals(Sandbox.BLUE, newsItem.sandbox)
            assertEquals("Reading", newsItem.sandboxLabel)
            assertEquals(iconInfo.file.canonicalPath, newsItem.iconFile?.canonicalPath)
            assertTrue(newsItem.iconVersion > 0L)
            assertEquals(setOf(newsTag.id), newsItem.tagIds)

            // User sets active search filter, tag filter, and opens a modal before host pause/resume.
            vm.onEvent(AdminHomeEvent.UpdateSearchQuery("news"))
            vm.onEvent(AdminHomeEvent.SelectTagFilter(newsTag.id))
            vm.onEvent(AdminHomeEvent.OpenCreateTag)
            vm.onEvent(AdminHomeEvent.UpdateTagDraft("Draft Tag"))
            assertEquals(1, vm.state.value.visibleItems.size)

            // External persistence updates while Activity was backgrounded.
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = "news-world",
                    name = "World News",
                    startUrl = "https://worldnews.example/",
                    sandbox = Sandbox.RED.suffix,
                    displayOrder = 2L,
                ),
            )
            liteAppRepository.addTagToLiteApp("news-world", newsTag.id)
            fakeSandboxGateway.activeSnapshot = ActiveSandboxTasksSnapshot(
                totalBrowserTasks = 5,
                countsBySandbox = mapOf(Sandbox.BLUE to 3, Sandbox.RED to 2),
            )

            vm.refreshOnHostStart()
            assertFalse(vm.state.value.isLoading)
            advanceUntilIdle()

            val refreshed = vm.state.value
            assertFalse(refreshed.isLoading)
            assertEquals("news", refreshed.searchQuery)
            assertEquals(newsTag.id, refreshed.selectedTagId)
            val preservedModal = refreshed.activeModal as? AdminHomeModal.CreateTag
            assertNotNull(preservedModal)
            assertEquals("Draft Tag", preservedModal!!.draftName)
            assertEquals(3, refreshed.allItems.size)
            assertEquals(2, refreshed.visibleItems.size)
            assertEquals(5, refreshed.activeBrowserTaskCount)
        }

    @Test
    fun searchTagFilterAndSortOrders_filterAndSortDeterministically() = runTest(testDispatcher) {
        liteAppRepository.upsertLiteApp(
            LiteApp(
                key = "k-beta",
                name = "Beta Reader",
                startUrl = "https://beta.example/feed",
                sandbox = Sandbox.RED.suffix,
                displayOrder = 2L,
            ),
        )
        liteAppRepository.upsertLiteApp(
            LiteApp(
                key = "k-alpha",
                name = "alpha Portal",
                startUrl = "https://portal.example/home",
                sandbox = Sandbox.DEFAULT.suffix,
                displayOrder = 5L,
            ),
        )
        liteAppRepository.upsertLiteApp(
            LiteApp(
                key = "k-gamma",
                name = "Gamma Hub",
                startUrl = "https://gamma.example/search",
                sandbox = Sandbox.GREEN.suffix,
                displayOrder = 0L,
            ),
        )
        liteAppRepository.insertTag("Work", displayOrder = 0L)
        liteAppRepository.insertTag("Media", displayOrder = 1L)
        val tags = liteAppRepository.getAllTags()
        val workTag = tags.first { it.name == "Work" }
        val mediaTag = tags.first { it.name == "Media" }
        liteAppRepository.addTagToLiteApp("k-alpha", workTag.id)
        liteAppRepository.addTagToLiteApp("k-gamma", workTag.id)
        liteAppRepository.addTagToLiteApp("k-beta", mediaTag.id)

        val vm = createViewModel()
        advanceUntilIdle()

        // Default MANUAL sort: displayOrder ASC -> k-gamma (0), k-beta (2), k-alpha (5)
        assertEquals(LiteAppsSortOrder.MANUAL, vm.state.value.sortOrder)
        assertEquals(listOf("k-gamma", "k-beta", "k-alpha"), vm.state.value.visibleItems.map { it.liteApp.key })
        assertTrue(vm.state.value.canReorder)

        vm.onEvent(AdminHomeEvent.ToggleReorderMode)
        assertTrue(vm.state.value.isReorderMode)

        // ALPHABETICAL sort (case-insensitive): alpha Portal, Beta Reader, Gamma Hub
        vm.onEvent(AdminHomeEvent.SelectSortOrder(LiteAppsSortOrder.ALPHABETICAL))
        advanceUntilIdle()
        assertEquals(listOf("k-alpha", "k-beta", "k-gamma"), vm.state.value.visibleItems.map { it.liteApp.key })
        assertFalse(vm.state.value.canReorder)
        assertFalse(vm.state.value.isReorderMode)
        assertEquals(LiteAppsSortOrder.ALPHABETICAL, prefsRepository.getLiteAppsSortOrder())

        // SANDBOX sort: DEFAULT (index 0), RED (index 2), GREEN (index 3)
        vm.onEvent(AdminHomeEvent.SelectSortOrder(LiteAppsSortOrder.SANDBOX))
        advanceUntilIdle()
        assertEquals(listOf("k-alpha", "k-beta", "k-gamma"), vm.state.value.visibleItems.map { it.liteApp.key })
        assertFalse(vm.state.value.canReorder)

        // Back to MANUAL restores canReorder = true when unfiltered and > 1 items
        vm.onEvent(AdminHomeEvent.SelectSortOrder(LiteAppsSortOrder.MANUAL))
        advanceUntilIdle()
        assertTrue(vm.state.value.canReorder)
        vm.onEvent(AdminHomeEvent.ToggleReorderMode)
        assertTrue(vm.state.value.isReorderMode)

        // Tag filter disables canReorder and resets isReorderMode
        vm.onEvent(AdminHomeEvent.SelectTagFilter(workTag.id))
        assertEquals(listOf("k-gamma", "k-alpha"), vm.state.value.visibleItems.map { it.liteApp.key })
        assertFalse(vm.state.value.canReorder)
        assertFalse(vm.state.value.isReorderMode)

        // Case-insensitive search matches URL substring inside active tag filter
        vm.onEvent(AdminHomeEvent.UpdateSearchQuery("PORTAL.EXAMPLE"))
        assertEquals(listOf("k-alpha"), vm.state.value.visibleItems.map { it.liteApp.key })
        assertFalse(vm.state.value.canReorder)

        // Clear tag filter while search remains active -> matches name/URL case-insensitively across all items
        vm.onEvent(AdminHomeEvent.SelectTagFilter(null))
        assertEquals(listOf("k-alpha"), vm.state.value.visibleItems.map { it.liteApp.key })
        assertFalse(vm.state.value.canReorder)

        vm.onEvent(AdminHomeEvent.UpdateSearchQuery("FEED"))
        assertEquals(listOf("k-beta"), vm.state.value.visibleItems.map { it.liteApp.key })

        // Clearing search restores full list & canReorder = true
        vm.onEvent(AdminHomeEvent.UpdateSearchQuery("   "))
        assertEquals(listOf("k-gamma", "k-beta", "k-alpha"), vm.state.value.visibleItems.map { it.liteApp.key })
        assertTrue(vm.state.value.canReorder)

        // ToggleViewMode persists GRID/LIST cleanly
        assertEquals(LiteAppsViewMode.LIST, vm.state.value.viewMode)
        vm.onEvent(AdminHomeEvent.ToggleViewMode)
        advanceUntilIdle()
        assertEquals(LiteAppsViewMode.GRID, vm.state.value.viewMode)
        assertEquals(LiteAppsViewMode.GRID, prefsRepository.getLiteAppsViewMode())

        // With <= 1 item, canReorder must be false even in MANUAL with no filter
        liteAppRepository.deleteLiteAppByKey("k-beta")
        liteAppRepository.deleteLiteAppByKey("k-gamma")
        vm.refreshFromPersistence()
        advanceUntilIdle()
        assertEquals(1, vm.state.value.allItems.size)
        assertFalse(vm.state.value.canReorder)
    }

    @Test
    fun moveLiteApp_manualReorder_persistsContiguousDisplayOrder() = runTest(testDispatcher) {
        liteAppRepository.upsertLiteApp(
            LiteApp(key = "app-0", name = "First", startUrl = "https://0.example/", displayOrder = 0L),
        )
        liteAppRepository.upsertLiteApp(
            LiteApp(key = "app-1", name = "Second", startUrl = "https://1.example/", displayOrder = 1L),
        )
        liteAppRepository.upsertLiteApp(
            LiteApp(key = "app-2", name = "Third", startUrl = "https://2.example/", displayOrder = 2L),
        )

        val vm = createViewModel()
        advanceUntilIdle()
        assertEquals(listOf("app-0", "app-1", "app-2"), vm.state.value.visibleItems.map { it.liteApp.key })

        // Move bottom item up twice -> reaches index 0
        vm.onEvent(AdminHomeEvent.MoveLiteApp(key = "app-2", moveUp = true))
        assertEquals(listOf("app-0", "app-2", "app-1"), vm.state.value.visibleItems.map { it.liteApp.key })

        vm.onEvent(AdminHomeEvent.MoveLiteApp(key = "app-2", moveUp = true))
        assertEquals(listOf("app-2", "app-0", "app-1"), vm.state.value.visibleItems.map { it.liteApp.key })

        // Boundary move up at index 0 is a safe no-op
        vm.onEvent(AdminHomeEvent.MoveLiteApp(key = "app-2", moveUp = true))
        advanceUntilIdle()
        assertEquals(listOf("app-2", "app-0", "app-1"), vm.state.value.visibleItems.map { it.liteApp.key })

        val persisted = liteAppRepository.getAllLiteApps()
        assertEquals(listOf("app-2", "app-0", "app-1"), persisted.map { it.key })
        assertEquals(listOf(0L, 1L, 2L), persisted.map { it.displayOrder })
    }

    @Test
    fun editLiteApp_incognitoAssigned_opensIncognitoEditPromptInsteadOfLaunchingBrowser() =
        runTest(testDispatcher) {
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = "normal-app",
                    name = "Normal App",
                    startUrl = "https://normal.example/",
                    sandbox = Sandbox.BLUE.suffix,
                ),
            )
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = "incog-app",
                    name = "Secret App",
                    startUrl = "https://secret.example/",
                    sandbox = Sandbox.INCOGNITO.suffix,
                ),
            )

            val vm = createViewModel()
            val effects = mutableListOf<AdminHomeEffect>()
            val collectJob = collectEffects(vm, effects)
            advanceUntilIdle()

            // Normal sandbox launches BrowserDestination.LITE_APP_SETTINGS
            vm.onEvent(AdminHomeEvent.RequestEditLiteApp("normal-app"))
            runCurrent()
            assertNull(vm.state.value.activeModal)
            assertEquals(
                listOf(
                    AdminHomeEffect.LaunchLiteApp(
                        LiteAppLaunchRequest(
                            liteAppKey = "normal-app",
                            destination = BrowserDestination.LITE_APP_SETTINGS,
                        ),
                    ),
                ),
                effects,
            )

            // Incognito sandbox opens IncognitoEditPrompt and NEVER emits LaunchLiteApp
            effects.clear()
            vm.onEvent(AdminHomeEvent.RequestEditLiteApp("incog-app"))
            runCurrent()
            val promptModal = vm.state.value.activeModal as? AdminHomeModal.IncognitoEditPrompt
            assertNotNull(promptModal)
            assertEquals("incog-app", promptModal!!.liteAppKey)
            assertEquals("Secret App", promptModal.liteAppName)
            assertTrue(effects.none { it is AdminHomeEffect.LaunchLiteApp })

            // User clicks Change Sandbox -> opens ChangeSandbox -> confirms Sandbox.RED
            vm.onEvent(AdminHomeEvent.RequestChangeSandbox("incog-app"))
            val sandboxModal = vm.state.value.activeModal as? AdminHomeModal.ChangeSandbox
            assertNotNull(sandboxModal)
            assertEquals(Sandbox.INCOGNITO, sandboxModal!!.currentSandbox)

            vm.onEvent(AdminHomeEvent.ConfirmSandboxChange("incog-app", Sandbox.RED))
            advanceUntilIdle()

            assertNull(vm.state.value.activeModal)
            assertEquals(Sandbox.RED.suffix, liteAppRepository.getByKey("incog-app")?.sandbox)
            assertEquals(
                Sandbox.RED,
                vm.state.value.allItems.first { it.liteApp.key == "incog-app" }.sandbox,
            )
            assertTrue(AdminHomeEffect.NotifyOtherViewModelsChanged in effects)
            assertTrue(
                effects.any { it is AdminHomeEffect.ShowToast && it.key == AdminToastKey.SANDBOX_UPDATED },
            )

            // Now editing the switched app launches LITE_APP_SETTINGS cleanly
            effects.clear()
            vm.onEvent(AdminHomeEvent.RequestEditLiteApp("incog-app"))
            runCurrent()
            assertEquals(
                listOf(
                    AdminHomeEffect.LaunchLiteApp(
                        LiteAppLaunchRequest(
                            liteAppKey = "incog-app",
                            destination = BrowserDestination.LITE_APP_SETTINGS,
                        ),
                    ),
                ),
                effects,
            )

            collectJob.cancel()
        }

    @Test
    fun deleteLiteApp_removesDbRowAndIconWithoutClosingSandboxTasks() = runTest(testDispatcher) {
        val targetKey = "delete-me"
        val siblingKey = "keep-me"
        liteAppRepository.upsertLiteApp(
            LiteApp(
                key = targetKey,
                name = "Delete Me",
                startUrl = "https://delete.example/",
                sandbox = Sandbox.GREEN.suffix,
                displayOrder = 0L,
            ),
        )
        liteAppRepository.upsertLiteApp(
            LiteApp(
                key = siblingKey,
                name = "Keep Me",
                startUrl = "https://keep.example/",
                sandbox = Sandbox.GREEN.suffix,
                displayOrder = 1L,
            ),
        )
        val iconInfo = LiteAppIconStore.writeIconPng(filesDir, targetKey, SAMPLE_PNG_BYTES, testDispatcher)
            .getOrThrow()
        assertTrue(iconInfo.file.exists())

        val vm = createViewModel()
        val effects = mutableListOf<AdminHomeEffect>()
        val collectJob = collectEffects(vm, effects)
        advanceUntilIdle()

        vm.onEvent(AdminHomeEvent.RequestDeleteLiteApp(targetKey))
        val confirmModal = vm.state.value.activeModal as? AdminHomeModal.ConfirmDeleteLiteApp
        assertNotNull(confirmModal)
        assertEquals(targetKey, confirmModal!!.liteAppKey)

        vm.onEvent(AdminHomeEvent.ConfirmDeleteLiteApp(targetKey))
        advanceUntilIdle()

        assertNull(vm.state.value.activeModal)
        assertNull(liteAppRepository.getByKey(targetKey))
        assertNotNull(liteAppRepository.getByKey(siblingKey))
        assertFalse(iconInfo.file.exists())
        assertEquals(listOf(siblingKey), vm.state.value.allItems.map { it.liteApp.key })
        assertEquals(0, fakeSandboxGateway.closeSandboxTasksCalls.size)
        assertEquals(0, fakeSandboxGateway.closeAllBrowserTasksCalls)
        assertTrue(
            effects.any { it is AdminHomeEffect.ShowToast && it.key == AdminToastKey.LITE_APP_DELETED },
        )
        assertTrue(AdminHomeEffect.NotifyOtherViewModelsChanged in effects)

        collectJob.cancel()
    }

    @Test
    fun tagsCrud_createDuplicatePreCheckRenameReorderDelete_updatesDbAndClearsDeletedFilter() =
        runTest(testDispatcher) {
            liteAppRepository.upsertLiteApp(
                LiteApp(key = "app-one", name = "One", startUrl = "https://one.example/", displayOrder = 0L),
            )
            liteAppRepository.upsertLiteApp(
                LiteApp(key = "app-two", name = "Two", startUrl = "https://two.example/", displayOrder = 1L),
            )

            val vm = createViewModel()
            val effects = mutableListOf<AdminHomeEffect>()
            val collectJob = collectEffects(vm, effects)
            advanceUntilIdle()

            // Create Tag: blank rejected without DB write
            vm.onEvent(AdminHomeEvent.OpenCreateTag)
            vm.onEvent(AdminHomeEvent.UpdateTagDraft("   "))
            vm.onEvent(AdminHomeEvent.SubmitCreateTag)
            advanceUntilIdle()
            val blankErrorModal = vm.state.value.activeModal as? AdminHomeModal.CreateTag
            assertNotNull(blankErrorModal?.error)
            assertTrue(liteAppRepository.getAllTags().isEmpty())

            // Create Tag: > 40 chars rejected
            vm.onEvent(AdminHomeEvent.UpdateTagDraft("X".repeat(41)))
            vm.onEvent(AdminHomeEvent.SubmitCreateTag)
            advanceUntilIdle()
            assertNotNull((vm.state.value.activeModal as? AdminHomeModal.CreateTag)?.error)
            assertTrue(liteAppRepository.getAllTags().isEmpty())

            // Create two valid tags
            vm.onEvent(AdminHomeEvent.UpdateTagDraft("  News  "))
            vm.onEvent(AdminHomeEvent.SubmitCreateTag)
            advanceUntilIdle()
            assertNull(vm.state.value.activeModal)

            vm.onEvent(AdminHomeEvent.OpenCreateTag)
            vm.onEvent(AdminHomeEvent.UpdateTagDraft("Tools"))
            vm.onEvent(AdminHomeEvent.SubmitCreateTag)
            advanceUntilIdle()

            // Case-insensitive duplicate rejected before DB insert
            vm.onEvent(AdminHomeEvent.OpenCreateTag)
            vm.onEvent(AdminHomeEvent.UpdateTagDraft("news"))
            vm.onEvent(AdminHomeEvent.SubmitCreateTag)
            advanceUntilIdle()
            assertNotNull((vm.state.value.activeModal as? AdminHomeModal.CreateTag)?.error)
            assertEquals(2, liteAppRepository.getAllTags().size)
            vm.onEvent(AdminHomeEvent.DismissModal)

            val newsTag = vm.state.value.tags.first { it.tag.name == "News" }.tag
            val toolsTag = vm.state.value.tags.first { it.tag.name == "Tools" }.tag

            // Assign News tag to app-one and select it as filter
            liteAppRepository.addTagToLiteApp("app-one", newsTag.id)
            vm.refreshFromPersistence()
            advanceUntilIdle()
            assertEquals(1, vm.state.value.tags.first { it.tag.id == newsTag.id }.liteAppCount)

            vm.onEvent(AdminHomeEvent.SelectTagFilter(newsTag.id))
            assertEquals(listOf("app-one"), vm.state.value.visibleItems.map { it.liteApp.key })

            // Rename News -> duplicate "TOOLS" rejected; self case-change "NEWS" allowed; rename to "Reading" succeeds
            vm.onEvent(AdminHomeEvent.OpenRenameTag(newsTag.id))
            vm.onEvent(AdminHomeEvent.UpdateTagDraft("TOOLS"))
            vm.onEvent(AdminHomeEvent.SubmitRenameTag)
            advanceUntilIdle()
            assertNotNull((vm.state.value.activeModal as? AdminHomeModal.RenameTag)?.error)
            assertEquals("News", liteAppRepository.getAllTags().first { it.id == newsTag.id }.name)

            vm.onEvent(AdminHomeEvent.UpdateTagDraft("  Reading  "))
            vm.onEvent(AdminHomeEvent.SubmitRenameTag)
            advanceUntilIdle()
            assertNull(vm.state.value.activeModal)
            assertEquals("Reading", liteAppRepository.getAllTags().first { it.id == newsTag.id }.name)
            assertTrue(effects.any { it is AdminHomeEffect.ShowToast && it.key == AdminToastKey.TAG_RENAMED })

            // Move Tools up -> order becomes [Tools, Reading] with contiguous 0, 1 displayOrder
            vm.onEvent(AdminHomeEvent.MoveTag(toolsTag.id, moveUp = true))
            advanceUntilIdle()
            val reorderedTags = liteAppRepository.getAllTags()
            assertEquals(listOf("Tools", "Reading"), reorderedTags.map { it.name })
            assertEquals(listOf(0L, 1L), reorderedTags.map { it.displayOrder })
            assertEquals(listOf("Tools", "Reading"), vm.state.value.tags.map { it.tag.name })

            // Delete currently selected filter tag (Reading) -> clears selectedTagId = null without deleting Lite Apps
            vm.onEvent(AdminHomeEvent.RequestDeleteTag(newsTag.id))
            val deleteModal = vm.state.value.activeModal as? AdminHomeModal.ConfirmDeleteTag
            assertNotNull(deleteModal)
            assertEquals(1, deleteModal!!.assignedCount)

            vm.onEvent(AdminHomeEvent.ConfirmDeleteTag(newsTag.id))
            advanceUntilIdle()

            assertNull(vm.state.value.activeModal)
            assertNull(vm.state.value.selectedTagId)
            assertEquals(listOf("Tools"), liteAppRepository.getAllTags().map { it.name })
            assertEquals(2, liteAppRepository.getAllLiteApps().size)
            assertEquals(listOf("app-one", "app-two"), vm.state.value.visibleItems.map { it.liteApp.key })
            assertTrue(vm.state.value.canReorder)
            assertTrue(effects.any { it is AdminHomeEffect.ShowToast && it.key == AdminToastKey.TAG_DELETED })

            collectJob.cancel()
        }

    @Test
    fun pinShortcutCloseAllTasksAndFifoQueue_executeSafelyWithCancellationRecovery() =
        runTest(testDispatcher) {
            liteAppRepository.upsertLiteApp(
                LiteApp(key = "a", name = "App A", startUrl = "https://a.example/", displayOrder = 0L),
            )
            liteAppRepository.upsertLiteApp(
                LiteApp(key = "b", name = "App B", startUrl = "https://b.example/", displayOrder = 1L),
            )
            liteAppRepository.upsertLiteApp(
                LiteApp(key = "c", name = "App C", startUrl = "https://c.example/", displayOrder = 2L),
            )

            val outOfOrderIo = OutOfOrderIoDispatcher(testDispatcher)
            val liteBoxDb = DatabaseFactory.createLiteBoxDatabase(liteBoxDriver)
            val prefsDb = DatabaseFactory.createPrefsDatabase(prefsDriver)
            val outOfOrderLiteRepo = LiteAppRepository(liteBoxDb, liteBoxDriver, outOfOrderIo)
            val outOfOrderPrefsRepo = PrefsRepository(prefsDb, ioDispatcher = outOfOrderIo)
            fakeSandboxGateway.activeSnapshot = ActiveSandboxTasksSnapshot(totalBrowserTasks = 4)

            val store = ViewModelStore()
            val factory = object : ViewModelProvider.Factory {
                override fun <T : ViewModel> create(modelClass: Class<T>): T {
                    require(modelClass.isAssignableFrom(AdminHomeViewModel::class.java))
                    return requireNotNull(
                        modelClass.cast(
                            AdminHomeViewModel(
                                liteAppRepository = outOfOrderLiteRepo,
                                prefsRepository = outOfOrderPrefsRepo,
                                sandboxRuntimeGateway = fakeSandboxGateway,
                                shortcutPinGateway = fakeShortcutGateway,
                                filesDir = filesDir,
                                ioDispatcher = outOfOrderIo,
                                clock = { fakeClockMs },
                            ),
                        ),
                    )
                }
            }
            val vm = ViewModelProvider(store, factory)[AdminHomeViewModel::class.java]
            val effects = mutableListOf<AdminHomeEffect>()
            val collectJob = collectEffects(vm, effects)
            advanceUntilIdle()

            // Pin shortcut outcomes
            fakeShortcutGateway.nextOutcome = PinShortcutOutcome.REQUESTED
            vm.onEvent(AdminHomeEvent.RequestPinShortcut("a"))
            advanceUntilIdle()
            assertTrue(effects.any { it is AdminHomeEffect.ShowToast && it.key == AdminToastKey.SHORTCUT_PINNED })

            effects.clear()
            fakeShortcutGateway.nextOutcome = PinShortcutOutcome.UNSUPPORTED
            vm.onEvent(AdminHomeEvent.RequestPinShortcut("a"))
            advanceUntilIdle()
            assertTrue(effects.any { it is AdminHomeEffect.ShowToast && it.key == AdminToastKey.SHORTCUT_UNSUPPORTED })

            effects.clear()
            fakeShortcutGateway.nextOutcome = PinShortcutOutcome.FAILED
            vm.onEvent(AdminHomeEvent.RequestPinShortcut("a"))
            advanceUntilIdle()
            assertTrue(effects.any { it is AdminHomeEffect.ShowToast && it.key == AdminToastKey.SHORTCUT_FAILED })

            // CloseAllActiveTasks
            effects.clear()
            vm.onEvent(AdminHomeEvent.CloseAllActiveTasks)
            advanceUntilIdle()
            assertEquals(1, fakeSandboxGateway.closeAllBrowserTasksCalls)
            assertEquals(0, vm.state.value.activeBrowserTaskCount)
            assertTrue(effects.any { it is AdminHomeEffect.ShowToast && it.key == AdminToastKey.TASKS_CLOSED })
            assertTrue(AdminHomeEffect.NotifyOtherViewModelsChanged in effects)

            // FIFO persistence queue ordering even when IO dispatcher drains LIFO
            outOfOrderIo.reverseQueuedBlocks = true
            vm.onEvent(AdminHomeEvent.MoveLiteApp("c", moveUp = true)) // [a, c, b]
            vm.onEvent(AdminHomeEvent.MoveLiteApp("c", moveUp = true)) // [c, a, b]
            vm.onEvent(AdminHomeEvent.ConfirmSandboxChange("b", Sandbox.TEAL))
            outOfOrderIo.drainLifoUntilIdle { advanceUntilIdle() }

            val persisted = liteAppRepository.getAllLiteApps()
            assertEquals(listOf("c", "a", "b"), persisted.map { it.key })
            assertEquals(Sandbox.TEAL.suffix, persisted.first { it.key == "b" }.sandbox)

            // ViewModelStore.clear() cancels queue cleanly without throwing
            outOfOrderIo.reverseQueuedBlocks = true
            vm.onEvent(AdminHomeEvent.ToggleViewMode)
            runCurrent()
            store.clear()
            outOfOrderIo.drainLifoUntilIdle { advanceUntilIdle() }
            assertEquals(LiteAppsViewMode.LIST, prefsRepository.getLiteAppsViewMode())

            collectJob.cancel()
        }

    @Test
    fun renameTag_selfCaseChange_succeedsAndEmitsRenamedToast() = runTest(testDispatcher) {
        liteAppRepository.insertTag("News", displayOrder = 0L)
        liteAppRepository.insertTag("Tools", displayOrder = 1L)

        val vm = createViewModel()
        val effects = mutableListOf<AdminHomeEffect>()
        val collectJob = collectEffects(vm, effects)
        advanceUntilIdle()

        val newsTag = vm.state.value.tags.first { it.tag.name == "News" }.tag
        vm.onEvent(AdminHomeEvent.OpenRenameTag(newsTag.id))
        vm.onEvent(AdminHomeEvent.UpdateTagDraft("NEWS"))
        vm.onEvent(AdminHomeEvent.SubmitRenameTag)
        advanceUntilIdle()

        assertNull(vm.state.value.activeModal)
        assertEquals("NEWS", liteAppRepository.getAllTags().first { it.id == newsTag.id }.name)
        assertEquals("NEWS", vm.state.value.tags.first { it.tag.id == newsTag.id }.tag.name)
        assertTrue(
            effects.any {
                it is AdminHomeEffect.ShowToast &&
                    it.key == AdminToastKey.TAG_RENAMED &&
                    it.arg == "NEWS"
            },
        )
        assertTrue(AdminHomeEffect.NotifyOtherViewModelsChanged in effects)

        collectJob.cancel()
    }

    @Test
    fun sortItems_manualEqualAndNullDisplayOrder_tieBreaksByLowercaseNameThenKey() = runTest(testDispatcher) {
        liteAppRepository.upsertLiteApp(
            LiteApp(key = "k-b", name = "Beta", startUrl = "https://b.example/", displayOrder = 1L),
        )
        liteAppRepository.upsertLiteApp(
            LiteApp(key = "k-a", name = "alpha", startUrl = "https://a.example/", displayOrder = 1L),
        )
        liteAppRepository.upsertLiteApp(
            LiteApp(key = "k-c2", name = "Same", startUrl = "https://c2.example/", displayOrder = 2L),
        )
        liteAppRepository.upsertLiteApp(
            LiteApp(key = "k-c1", name = "same", startUrl = "https://c1.example/", displayOrder = 2L),
        )
        liteAppRepository.upsertLiteApp(
            LiteApp(key = "k-null-z", name = "Zeta", startUrl = "https://z.example/", displayOrder = null),
        )
        liteAppRepository.upsertLiteApp(
            LiteApp(key = "k-null-a", name = "Alpha Null", startUrl = "https://an.example/", displayOrder = null),
        )

        val vm = createViewModel()
        advanceUntilIdle()

        assertEquals(LiteAppsSortOrder.MANUAL, vm.state.value.sortOrder)
        assertEquals(
            listOf("k-a", "k-b", "k-c1", "k-c2", "k-null-a", "k-null-z"),
            vm.state.value.visibleItems.map { it.liteApp.key },
        )
    }

    @Test
    fun toggleViewModeAndSortOrder_writeFailures_reloadPersistedPrefsImmediatelyAndAfterQueuedWrites() =
        runTest(testDispatcher) {
            prefsDriver.execute(
                null,
                """
                CREATE TRIGGER fail_view_mode_insert BEFORE INSERT ON Pref
                WHEN NEW.key = '${PrefsKeys.LITE_APPS_VIEW}'
                BEGIN
                    SELECT RAISE(ABORT, 'simulated view mode insert failure');
                END;
                """.trimIndent(),
                0,
            )
            prefsDriver.execute(
                null,
                """
                CREATE TRIGGER fail_view_mode_update BEFORE UPDATE ON Pref
                WHEN NEW.key = '${PrefsKeys.LITE_APPS_VIEW}'
                BEGIN
                    SELECT RAISE(ABORT, 'simulated view mode update failure');
                END;
                """.trimIndent(),
                0,
            )

            val vm = createViewModel()
            val effects = mutableListOf<AdminHomeEffect>()
            val collectJob = collectEffects(vm, effects)
            advanceUntilIdle()
            assertEquals(LiteAppsViewMode.LIST, vm.state.value.viewMode)
            assertEquals(LiteAppsSortOrder.MANUAL, vm.state.value.sortOrder)

            // 1. Direct ToggleViewMode failure with empty queue reverts viewMode back to LIST
            vm.onEvent(AdminHomeEvent.ToggleViewMode)
            assertEquals(LiteAppsViewMode.GRID, vm.state.value.viewMode)
            advanceUntilIdle()
            assertEquals(LiteAppsViewMode.LIST, vm.state.value.viewMode)
            assertEquals(LiteAppsViewMode.LIST, prefsRepository.getLiteAppsViewMode())
            assertTrue(
                effects.any { it is AdminHomeEffect.ShowToast && it.key == AdminToastKey.OPERATION_FAILED },
            )

            // 2. ToggleViewMode fails while SelectSortOrder is queued behind it -> pendingSnapshotReload drains after queue empties
            effects.clear()
            vm.onEvent(AdminHomeEvent.ToggleViewMode)
            vm.onEvent(AdminHomeEvent.SelectSortOrder(LiteAppsSortOrder.ALPHABETICAL))
            assertEquals(LiteAppsViewMode.GRID, vm.state.value.viewMode)
            assertEquals(LiteAppsSortOrder.ALPHABETICAL, vm.state.value.sortOrder)
            advanceUntilIdle()
            assertEquals(LiteAppsViewMode.LIST, vm.state.value.viewMode)
            assertEquals(LiteAppsSortOrder.ALPHABETICAL, vm.state.value.sortOrder)
            assertEquals(LiteAppsSortOrder.ALPHABETICAL, prefsRepository.getLiteAppsSortOrder())
            assertTrue(
                effects.any { it is AdminHomeEffect.ShowToast && it.key == AdminToastKey.OPERATION_FAILED },
            )

            // 3. SelectSortOrder write failure reverts sortOrder back to persisted ALPHABETICAL
            prefsDriver.execute(
                null,
                """
                CREATE TRIGGER fail_sort_order_update BEFORE UPDATE ON Pref
                WHEN NEW.key = '${PrefsKeys.LITE_APPS_SORT_ORDER}'
                BEGIN
                    SELECT RAISE(ABORT, 'simulated sort order failure');
                END;
                """.trimIndent(),
                0,
            )
            effects.clear()
            vm.onEvent(AdminHomeEvent.SelectSortOrder(LiteAppsSortOrder.SANDBOX))
            assertEquals(LiteAppsSortOrder.SANDBOX, vm.state.value.sortOrder)
            advanceUntilIdle()
            assertEquals(LiteAppsSortOrder.ALPHABETICAL, vm.state.value.sortOrder)
            assertEquals(LiteAppsSortOrder.ALPHABETICAL, prefsRepository.getLiteAppsSortOrder())
            assertTrue(
                effects.any { it is AdminHomeEffect.ShowToast && it.key == AdminToastKey.OPERATION_FAILED },
            )

            collectJob.cancel()
        }

    @Test
    fun confirmDeleteTag_missingOrAlreadyDeletedId_closesModalWithoutDeleteOrTagDeletedToast() =
        runTest(testDispatcher) {
            liteAppRepository.insertTag("News", displayOrder = 0L)

            val vm = createViewModel()
            val effects = mutableListOf<AdminHomeEffect>()
            val collectJob = collectEffects(vm, effects)
            advanceUntilIdle()

            val tag = vm.state.value.tags.single().tag
            vm.onEvent(AdminHomeEvent.RequestDeleteTag(tag.id))
            assertTrue(vm.state.value.activeModal is AdminHomeModal.ConfirmDeleteTag)

            // Unknown tag ID closes modal and exits without emitting TAG_DELETED
            vm.onEvent(AdminHomeEvent.ConfirmDeleteTag(999_999L))
            advanceUntilIdle()
            assertNull(vm.state.value.activeModal)
            assertEquals(listOf("News"), liteAppRepository.getAllTags().map { it.name })
            assertTrue(effects.none { it is AdminHomeEffect.ShowToast && it.key == AdminToastKey.TAG_DELETED })
            assertTrue(AdminHomeEffect.NotifyOtherViewModelsChanged !in effects)

            // Rapid double-confirm on valid tag emits TAG_DELETED once
            vm.onEvent(AdminHomeEvent.RequestDeleteTag(tag.id))
            vm.onEvent(AdminHomeEvent.ConfirmDeleteTag(tag.id))
            vm.onEvent(AdminHomeEvent.ConfirmDeleteTag(tag.id))
            advanceUntilIdle()
            assertNull(vm.state.value.activeModal)
            assertTrue(liteAppRepository.getAllTags().isEmpty())
            assertEquals(
                1,
                effects.count { it is AdminHomeEffect.ShowToast && it.key == AdminToastKey.TAG_DELETED },
            )

            collectJob.cancel()
        }

    @Test
    fun disabledSandboxes_tracksDisabledColoredSandboxesOnlyAndRefreshes() = runTest(testDispatcher) {
        liteAppRepository.upsertSandboxMetadata(
            SandboxMetadata(sandbox = Sandbox.BLUE, label = "Work", enabled = false),
        )
        liteAppRepository.upsertSandboxMetadata(
            SandboxMetadata(sandbox = Sandbox.RED, label = "Personal", enabled = true),
        )
        liteAppRepository.upsertSandboxMetadata(
            SandboxMetadata(sandbox = Sandbox.DEFAULT, label = null, enabled = false),
        )
        liteAppRepository.upsertSandboxMetadata(
            SandboxMetadata(sandbox = Sandbox.INCOGNITO, label = null, enabled = false),
        )

        val vm = createViewModel()
        advanceUntilIdle()

        assertEquals(setOf(Sandbox.BLUE), vm.state.value.disabledSandboxes)

        liteAppRepository.setSandboxEnabled(Sandbox.BLUE, true)
        liteAppRepository.setSandboxEnabled(Sandbox.GREEN, false)
        vm.refreshFromPersistence()
        advanceUntilIdle()

        assertEquals(setOf(Sandbox.GREEN), vm.state.value.disabledSandboxes)
    }

    @Test
    fun customProfileLiteApps_loadAndSwitchSandboxIdCorrectly() = runTest(testDispatcher) {
        val workProfile = sandboxPolicyRepository.createCustomProfile("Work", "#2979FF")
        liteAppRepository.upsertLiteApp(
            LiteApp(
                key = "work-mail",
                name = "Work Mail",
                startUrl = "https://mail.work.example/",
                sandbox = workProfile.profileId,
                displayOrder = 0L,
            ),
        )
        liteAppRepository.upsertLiteApp(
            LiteApp(
                key = "personal-site",
                name = "Personal",
                startUrl = "https://personal.example/",
                sandbox = null,
                displayOrder = 1L,
            ),
        )

        val vm = createViewModel()
        advanceUntilIdle()

        assertEquals(listOf(workProfile), vm.state.value.customProfiles)
        val workItem = vm.state.value.allItems.first { it.liteApp.key == "work-mail" }
        assertEquals(SandboxId.CustomProfile(workProfile.profileId), workItem.sandboxId)
        assertEquals(workProfile, workItem.customProfile)
        assertEquals("Work", workItem.sandboxLabel)

        // Switch personal-site to CustomProfile
        vm.onEvent(AdminHomeEvent.RequestChangeSandbox("personal-site"))
        val modal = vm.state.value.activeModal as? AdminHomeModal.ChangeSandbox
        assertEquals(SandboxId.BuiltIn(Sandbox.DEFAULT), modal?.currentSandboxId)

        vm.onEvent(
            AdminHomeEvent.ConfirmSandboxIdChange(
                key = "personal-site",
                sandboxId = SandboxId.CustomProfile(workProfile.profileId),
            ),
        )
        advanceUntilIdle()

        assertEquals(workProfile.profileId, liteAppRepository.getByKey("personal-site")?.sandbox)
        val updatedPersonal = vm.state.value.allItems.first { it.liteApp.key == "personal-site" }
        assertEquals(SandboxId.CustomProfile(workProfile.profileId), updatedPersonal.sandboxId)
        assertEquals("Work", updatedPersonal.sandboxLabel)
    }

    @Test
    fun refreshOnHostStart_reconcilesAllSevenModalVariantsOnRenameSandboxChangeAndDeletion() =
        runTest(testDispatcher) {
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = "app-incognito",
                    name = "Private App",
                    startUrl = "https://private.example/",
                    sandbox = Sandbox.INCOGNITO.suffix,
                    displayOrder = 0L,
                ),
            )
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = "app-normal",
                    name = "Normal App",
                    startUrl = "https://normal.example/",
                    sandbox = Sandbox.RED.suffix,
                    displayOrder = 1L,
                ),
            )
            liteAppRepository.insertTag("News", displayOrder = 0L)
            liteAppRepository.insertTag("Work", displayOrder = 1L)
            val newsTag = liteAppRepository.getAllTags().first { it.name == "News" }
            val workTag = liteAppRepository.getAllTags().first { it.name == "Work" }
            liteAppRepository.addTagToLiteApp("app-normal", newsTag.id)
            liteAppRepository.addTagToLiteApp("app-incognito", newsTag.id)
            liteAppRepository.addTagToLiteApp("app-normal", workTag.id)

            val vm = createViewModel()
            advanceUntilIdle()

            // 1. CreateTag draft remains intact across external deletions
            vm.onEvent(AdminHomeEvent.OpenCreateTag)
            vm.onEvent(AdminHomeEvent.UpdateTagDraft("Draft Keep"))
            liteAppRepository.deleteTag(workTag.id)
            vm.refreshOnHostStart()
            advanceUntilIdle()
            val preservedCreateTag = vm.state.value.activeModal as? AdminHomeModal.CreateTag
            assertNotNull(preservedCreateTag)
            assertEquals("Draft Keep", preservedCreateTag!!.draftName)
            vm.onEvent(AdminHomeEvent.DismissModal)

            // 2. RenameTag refreshes originalName and closes on external deletion
            vm.onEvent(AdminHomeEvent.OpenRenameTag(newsTag.id))
            vm.onEvent(AdminHomeEvent.UpdateTagDraft("Typed Draft"))
            liteAppRepository.updateTag(newsTag.id, "Breaking News", newsTag.displayOrder)
            vm.refreshOnHostStart()
            advanceUntilIdle()
            val refreshedRenameTag = vm.state.value.activeModal as? AdminHomeModal.RenameTag
            assertNotNull(refreshedRenameTag)
            assertEquals("Breaking News", refreshedRenameTag!!.originalName)
            assertEquals("Typed Draft", refreshedRenameTag.draftName)

            // 3. ConfirmDeleteTag updates tagName + assignedCount and closes on external deletion
            vm.onEvent(AdminHomeEvent.RequestDeleteTag(newsTag.id))
            liteAppRepository.updateTag(newsTag.id, "World News", newsTag.displayOrder)
            liteAppRepository.removeTagFromLiteApp("app-incognito", newsTag.id)
            vm.refreshOnHostStart()
            advanceUntilIdle()
            val refreshedDeleteTag = vm.state.value.activeModal as? AdminHomeModal.ConfirmDeleteTag
            assertNotNull(refreshedDeleteTag)
            assertEquals("World News", refreshedDeleteTag!!.tagName)
            assertEquals(1, refreshedDeleteTag.assignedCount)

            liteAppRepository.deleteTag(newsTag.id)
            vm.refreshOnHostStart()
            advanceUntilIdle()
            assertNull("Deleted tag ConfirmDeleteTag modal must close", vm.state.value.activeModal)

            // Re-insert a tag for RenameTag deletion test
            liteAppRepository.insertTag("TempTag", displayOrder = 2L)
            val tempTag = liteAppRepository.getAllTags().first { it.name == "TempTag" }
            vm.refreshOnHostStart()
            advanceUntilIdle()
            vm.onEvent(AdminHomeEvent.OpenRenameTag(tempTag.id))
            liteAppRepository.deleteTag(tempTag.id)
            vm.refreshOnHostStart()
            advanceUntilIdle()
            assertNull("Deleted tag RenameTag modal must close", vm.state.value.activeModal)

            // 4. IncognitoEditPrompt updates name while INCOGNITO, then closes when switched away from INCOGNITO
            vm.onEvent(AdminHomeEvent.RequestEditLiteApp("app-incognito"))
            assertTrue(vm.state.value.activeModal is AdminHomeModal.IncognitoEditPrompt)
            liteAppRepository.upsertLiteApp(
                liteAppRepository.getByKey("app-incognito")!!.copy(name = "Private App v2"),
            )
            vm.refreshOnHostStart()
            advanceUntilIdle()
            val refreshedIncognitoPrompt = vm.state.value.activeModal as? AdminHomeModal.IncognitoEditPrompt
            assertEquals("Private App v2", refreshedIncognitoPrompt?.liteAppName)

            liteAppRepository.updateSandbox("app-incognito", Sandbox.DEFAULT)
            vm.refreshOnHostStart()
            advanceUntilIdle()
            assertNull(
                "IncognitoEditPrompt must close when app is no longer in INCOGNITO",
                vm.state.value.activeModal,
            )

            // 5. ChangeSandbox refreshes name/sandbox and closes on deletion
            vm.onEvent(AdminHomeEvent.RequestChangeSandbox("app-normal"))
            liteAppRepository.upsertLiteApp(
                liteAppRepository.getByKey("app-normal")!!.copy(name = "Normal App v2", sandbox = Sandbox.BLUE.suffix),
            )
            vm.refreshOnHostStart()
            advanceUntilIdle()
            val refreshedChangeSandbox = vm.state.value.activeModal as? AdminHomeModal.ChangeSandbox
            assertEquals("Normal App v2", refreshedChangeSandbox?.liteAppName)
            assertEquals(Sandbox.BLUE, refreshedChangeSandbox?.currentSandbox)

            // 6. ConfirmDeleteLiteApp refreshes name and closes on deletion
            vm.onEvent(AdminHomeEvent.RequestDeleteLiteApp("app-normal"))
            liteAppRepository.upsertLiteApp(
                liteAppRepository.getByKey("app-normal")!!.copy(name = "Normal App v3"),
            )
            vm.refreshOnHostStart()
            advanceUntilIdle()
            assertEquals(
                "Normal App v3",
                (vm.state.value.activeModal as? AdminHomeModal.ConfirmDeleteLiteApp)?.liteAppName,
            )

            // 7. LiteAppActions closes on deletion, as do ChangeSandbox and ConfirmDeleteLiteApp
            liteAppRepository.deleteLiteAppByKey("app-normal")
            vm.refreshOnHostStart()
            advanceUntilIdle()
            assertNull("Deleted app ConfirmDeleteLiteApp modal must close", vm.state.value.activeModal)

            vm.onEvent(AdminHomeEvent.OpenLiteAppActions("app-incognito"))
            assertTrue(vm.state.value.activeModal is AdminHomeModal.LiteAppActions)
            liteAppRepository.deleteLiteAppByKey("app-incognito")
            vm.refreshOnHostStart()
            advanceUntilIdle()
            assertNull("Deleted app LiteAppActions modal must close", vm.state.value.activeModal)

            // Also verify ChangeSandbox closes on deletion
            liteAppRepository.upsertLiteApp(
                LiteApp(key = "app-temp", name = "Temp", startUrl = "https://temp.example/"),
            )
            vm.refreshOnHostStart()
            advanceUntilIdle()
            vm.onEvent(AdminHomeEvent.RequestChangeSandbox("app-temp"))
            liteAppRepository.deleteLiteAppByKey("app-temp")
            vm.refreshOnHostStart()
            advanceUntilIdle()
            assertNull("Deleted app ChangeSandbox modal must close", vm.state.value.activeModal)

            // 8. Also verify syncTagsFromDb reconciles ConfirmDeleteTag when tag was externally deleted before queued tag op
            liteAppRepository.insertTag("TagA", displayOrder = 0L)
            liteAppRepository.insertTag("TagB", displayOrder = 1L)
            vm.refreshOnHostStart()
            advanceUntilIdle()
            val tagA = vm.state.value.tags.first { it.tag.name == "TagA" }.tag
            vm.onEvent(AdminHomeEvent.RequestDeleteTag(tagA.id))
            assertTrue(vm.state.value.activeModal is AdminHomeModal.ConfirmDeleteTag)
            // Externally delete TagA, then trigger MoveTag on TagB (or CreateTag) which calls syncTagsFromDb()
            liteAppRepository.deleteTag(tagA.id)
            vm.onEvent(AdminHomeEvent.MoveTag(vm.state.value.tags.first { it.tag.name == "TagB" }.tag.id, moveUp = true))
            advanceUntilIdle()
            assertNull("syncTagsFromDb must close ConfirmDeleteTag for externally deleted tag", vm.state.value.activeModal)
        }

    @Test
    fun createFolder_withSelectedApps_hidesAppsFromRootAndRejectsCaseInsensitiveDuplicate() = runTest(testDispatcher) {
        liteAppRepository.upsertLiteApp(LiteApp(key = "ig-1", name = "IG Main", startUrl = "https://ig.example/1", sandbox = Sandbox.DEFAULT.suffix, displayOrder = 0L))
        liteAppRepository.upsertLiteApp(LiteApp(key = "ig-2", name = "IG Work", startUrl = "https://ig.example/2", sandbox = Sandbox.BLUE.suffix, displayOrder = 1L))
        liteAppRepository.upsertLiteApp(LiteApp(key = "gh-1", name = "GitHub", startUrl = "https://github.com/", sandbox = Sandbox.RED.suffix, displayOrder = 2L))
        val effects = mutableListOf<AdminHomeEffect>()
        val vm = createViewModel()
        val job = collectEffects(vm, effects)
        advanceUntilIdle()

        vm.onEvent(AdminHomeEvent.OpenCreateFolder())
        vm.onEvent(AdminHomeEvent.UpdateFolderDraftName("  Social  "))
        vm.onEvent(AdminHomeEvent.ToggleFolderDraftAppSelection("ig-1"))
        vm.onEvent(AdminHomeEvent.ToggleFolderDraftAppSelection("ig-2"))
        vm.onEvent(AdminHomeEvent.SubmitCreateFolder)
        advanceUntilIdle()

        assertNull(vm.state.value.activeModal)
        assertEquals(listOf("Social"), vm.state.value.folders.map { it.folder.name })
        assertEquals(listOf("ig-1", "ig-2"), vm.state.value.folders.single().items.map { it.liteApp.key })
        assertEquals(listOf("folder:${vm.state.value.folders.single().folder.id}", "app:gh-1"), vm.state.value.visibleEntries.map { it.entryKey.stableKey })
        assertTrue(effects.any { it == AdminHomeEffect.ShowToast(AdminToastKey.FOLDER_CREATED, arg = "Social") })

        vm.onEvent(AdminHomeEvent.OpenCreateFolder())
        vm.onEvent(AdminHomeEvent.UpdateFolderDraftName("social"))
        vm.onEvent(AdminHomeEvent.SubmitCreateFolder)
        val dupModal = vm.state.value.activeModal as? AdminHomeModal.CreateFolder
        assertNotNull(dupModal?.error)
        job.cancel()
    }

    @Test
    fun createEmptyFolder_remainsVisibleAndSearchableByName() = runTest(testDispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()

        vm.onEvent(AdminHomeEvent.OpenCreateFolder())
        vm.onEvent(AdminHomeEvent.UpdateFolderDraftName("Reading"))
        vm.onEvent(AdminHomeEvent.SubmitCreateFolder)
        advanceUntilIdle()

        val folder = vm.state.value.folders.single()
        assertEquals("Reading", folder.folder.name)
        assertTrue(folder.items.isEmpty())
        assertEquals(listOf("folder:${folder.folder.id}"), vm.state.value.visibleEntries.map { it.entryKey.stableKey })

        vm.onEvent(AdminHomeEvent.UpdateSearchQuery("read"))
        assertEquals(listOf("folder:${folder.folder.id}"), vm.state.value.visibleEntries.map { it.entryKey.stableKey })
    }

    @Test
    fun renameDeleteAndMoveFolder_ungroupsAppsAndSupportsReturnToFolderNavigation() = runTest(testDispatcher) {
        liteAppRepository.upsertLiteApp(LiteApp(key = "ig-1", name = "IG Main", startUrl = "https://ig.example/1", displayOrder = 0L))
        liteAppRepository.upsertLiteApp(LiteApp(key = "ig-2", name = "IG Work", startUrl = "https://ig.example/2", displayOrder = 1L))
        val social = liteAppRepository.createFolderWithMembers("Social", 0L, listOf("ig-1", "ig-2"))!!
        val work = liteAppRepository.createFolderWithMembers("Work", 1L, emptyList())!!
        val effects = mutableListOf<AdminHomeEffect>()
        val vm = createViewModel()
        val job = collectEffects(vm, effects)
        advanceUntilIdle()

        // Rename from inside folder returns to FolderContents
        vm.onEvent(AdminHomeEvent.OpenFolder(social.id))
        vm.onEvent(AdminHomeEvent.OpenRenameFolder(social.id, returnToFolder = true))
        vm.onEvent(AdminHomeEvent.UpdateFolderDraftName("Media"))
        vm.onEvent(AdminHomeEvent.SubmitRenameFolder)
        advanceUntilIdle()
        assertEquals("Media", vm.state.value.folders.single { it.folder.id == social.id }.folder.name)
        assertEquals(AdminHomeModal.FolderContents(social.id), vm.state.value.activeModal)

        // Open LiteAppActions from folder -> dismiss returns to FolderContents
        vm.onEvent(AdminHomeEvent.OpenLiteAppActions("ig-1", fromFolderId = social.id))
        assertTrue(vm.state.value.activeModal is AdminHomeModal.LiteAppActions)
        vm.onEvent(AdminHomeEvent.DismissModal)
        assertEquals(AdminHomeModal.FolderContents(social.id), vm.state.value.activeModal)

        // Move ig-1 to Work from inside Social -> returns to Social
        vm.onEvent(AdminHomeEvent.RequestMoveToFolder("ig-1", returnToFolderId = social.id))
        vm.onEvent(AdminHomeEvent.ConfirmMoveToFolder("ig-1", targetFolderId = work.id))
        advanceUntilIdle()
        assertEquals(AdminHomeModal.FolderContents(social.id), vm.state.value.activeModal)
        assertEquals(listOf("ig-2"), vm.state.value.folders.single { it.folder.id == social.id }.items.map { it.liteApp.key })
        assertEquals(listOf("ig-1"), vm.state.value.folders.single { it.folder.id == work.id }.items.map { it.liteApp.key })

        // Launching app from inside folder dismisses modal cleanly
        vm.onEvent(AdminHomeEvent.OpenLiteApp("ig-2"))
        assertNull(vm.state.value.activeModal)

        // Delete Media -> ig-2 returns to Home without being deleted
        vm.onEvent(AdminHomeEvent.RequestDeleteFolder(social.id))
        vm.onEvent(AdminHomeEvent.ConfirmDeleteFolder(social.id))
        advanceUntilIdle()
        assertNull(vm.state.value.folders.firstOrNull { it.folder.id == social.id })
        assertNotNull(vm.state.value.allItems.firstOrNull { it.liteApp.key == "ig-2" })
        assertTrue(effects.any { it == AdminHomeEffect.ShowToast(AdminToastKey.FOLDER_DELETED, arg = "Media") })
        job.cancel()
    }

    @Test
    fun manageFolderApps_andReorderMixedRootAndMembers_persistAcrossRefresh() = runTest(testDispatcher) {
        liteAppRepository.upsertLiteApp(LiteApp(key = "loose", name = "Loose", startUrl = "https://loose.example/", displayOrder = 0L))
        liteAppRepository.upsertLiteApp(LiteApp(key = "a", name = "A", startUrl = "https://a.example/", displayOrder = 1L))
        liteAppRepository.upsertLiteApp(LiteApp(key = "b", name = "B", startUrl = "https://b.example/", displayOrder = 2L))
        liteAppRepository.upsertLiteApp(LiteApp(key = "c", name = "C", startUrl = "https://c.example/", displayOrder = 3L))
        val folder = liteAppRepository.createFolderWithMembers("Group", 1L, listOf("a", "b"))!!
        val vm = createViewModel()
        advanceUntilIdle()

        // Add "c" while keeping ["a", "b"] order
        vm.onEvent(AdminHomeEvent.OpenManageFolderApps(folder.id, returnToFolder = true))
        vm.onEvent(AdminHomeEvent.ToggleFolderDraftAppSelection("c"))
        vm.onEvent(AdminHomeEvent.SubmitManageFolderApps)
        advanceUntilIdle()
        assertEquals(listOf("a", "b", "c"), vm.state.value.folders.single().items.map { it.liteApp.key })
        assertEquals(AdminHomeModal.FolderContents(folder.id), vm.state.value.activeModal)

        // Reorder member "c" up inside folder
        vm.onEvent(AdminHomeEvent.ToggleFolderReorderMode)
        vm.onEvent(AdminHomeEvent.MoveFolderMember(folder.id, "c", moveUp = true))
        advanceUntilIdle()
        assertEquals(listOf("a", "c", "b"), vm.state.value.folders.single().items.map { it.liteApp.key })

        // Reorder mixed root entries (move folder above "loose")
        vm.onEvent(AdminHomeEvent.DismissModal)
        vm.onEvent(AdminHomeEvent.ToggleReorderMode)
        vm.onEvent(AdminHomeEvent.MoveHomeEntry(HomeEntryKey.Folder(folder.id), moveUp = true))
        advanceUntilIdle()
        assertEquals(listOf("folder:${folder.id}", "app:loose"), vm.state.value.visibleEntries.map { it.entryKey.stableKey })

        // Refresh from DB confirms persistence
        vm.refreshOnHostStart()
        advanceUntilIdle()
        assertEquals(listOf("folder:${folder.id}", "app:loose"), vm.state.value.visibleEntries.map { it.entryKey.stableKey })
        assertEquals(listOf("a", "c", "b"), vm.state.value.folders.single().items.map { it.liteApp.key })
    }

    @Test
    fun reconcileActiveModal_dismissesOpenFolderOrReturnTargetWhenFolderDeletedExternally() = runTest(testDispatcher) {
        liteAppRepository.upsertLiteApp(LiteApp(key = "ig-1", name = "IG Main", startUrl = "https://ig.example/1", displayOrder = 0L))
        val folder = liteAppRepository.createFolderWithMembers("Social", 0L, listOf("ig-1"))!!
        val vm = createViewModel()
        advanceUntilIdle()

        // Open FolderContents then delete externally
        vm.onEvent(AdminHomeEvent.OpenFolder(folder.id))
        liteAppRepository.deleteFolder(folder.id)
        vm.refreshOnHostStart()
        advanceUntilIdle()
        assertNull("Open FolderContents must close when folder deleted externally", vm.state.value.activeModal)

        // Open LiteAppActions with returnToFolderId then delete folder externally -> clears returnToFolderId
        val folder2 = liteAppRepository.createFolderWithMembers("Work", 0L, listOf("ig-1"))!!
        vm.refreshOnHostStart()
        advanceUntilIdle()
        vm.onEvent(AdminHomeEvent.OpenLiteAppActions("ig-1", fromFolderId = folder2.id))
        liteAppRepository.deleteFolder(folder2.id)
        vm.refreshOnHostStart()
        advanceUntilIdle()
        val reconciledActions = vm.state.value.activeModal as? AdminHomeModal.LiteAppActions
        assertNotNull(reconciledActions)
        assertNull(reconciledActions?.returnToFolderId)
        vm.onEvent(AdminHomeEvent.DismissModal)
        assertNull(vm.state.value.activeModal)
    }

    @Test
    fun submitManageFolderApps_whenSortedAlphabetical_preservesSavedManualMemberOrder() = runTest(testDispatcher) {
        liteAppRepository.upsertLiteApp(LiteApp(key = "z", name = "Zeta", startUrl = "https://z.example/", displayOrder = 0L))
        liteAppRepository.upsertLiteApp(LiteApp(key = "a", name = "Alpha", startUrl = "https://a.example/", displayOrder = 1L))
        liteAppRepository.upsertLiteApp(LiteApp(key = "m", name = "Mid", startUrl = "https://m.example/", displayOrder = 2L))
        val folder = liteAppRepository.createFolderWithMembers("Group", 0L, listOf("z", "a"))!!
        prefsRepository.setLiteAppsSortOrder(LiteAppsSortOrder.ALPHABETICAL)

        val vm = createViewModel()
        advanceUntilIdle()
        assertEquals(listOf("a", "z"), vm.state.value.folders.single().items.map { it.liteApp.key })

        vm.onEvent(AdminHomeEvent.OpenManageFolderApps(folder.id, returnToFolder = true))
        vm.onEvent(AdminHomeEvent.ToggleFolderDraftAppSelection("m"))
        vm.onEvent(AdminHomeEvent.SubmitManageFolderApps)
        advanceUntilIdle()

        val savedOrder = liteAppRepository.getAllFolderMemberships()
            .filter { it.folderId == folder.id }
            .sortedBy { it.displayOrder }
            .map { it.liteAppKey }
        assertEquals(listOf("z", "a", "m"), savedOrder)
    }

    @Test
    fun folderMutations_whenRepoReturnsFalseOrNull_rollBackAndEmitOperationFailed() = runTest(testDispatcher) {
        liteAppRepository.upsertLiteApp(LiteApp(key = "ig-1", name = "IG 1", startUrl = "https://ig.example/1", displayOrder = 0L))
        val social = liteAppRepository.createFolderWithMembers("Social", 0L, listOf("ig-1"))!!
        val work = liteAppRepository.createFolderWithMembers("Work", 1L, emptyList())!!
        val effects = mutableListOf<AdminHomeEffect>()
        val vm = createViewModel()
        val job = collectEffects(vm, effects)
        advanceUntilIdle()

        // 1. Concurrent duplicate inserted before SubmitCreateFolder queued write -> OPERATION_FAILED + reload
        vm.onEvent(AdminHomeEvent.OpenCreateFolder())
        vm.onEvent(AdminHomeEvent.UpdateFolderDraftName("Media"))
        liteAppRepository.createFolderWithMembers("media", 2L)
        vm.onEvent(AdminHomeEvent.SubmitCreateFolder)
        advanceUntilIdle()
        assertTrue(effects.any { it == AdminHomeEffect.ShowToast(AdminToastKey.OPERATION_FAILED) })
        assertTrue(vm.state.value.folders.any { it.folder.name == "media" })

        // 2. Rename target collides with externally added folder -> rolls back name and emits OPERATION_FAILED
        effects.clear()
        vm.onEvent(AdminHomeEvent.OpenRenameFolder(social.id, returnToFolder = false))
        vm.onEvent(AdminHomeEvent.UpdateFolderDraftName("News"))
        liteAppRepository.createFolderWithMembers("news", 3L)
        vm.onEvent(AdminHomeEvent.SubmitRenameFolder)
        advanceUntilIdle()
        assertTrue(effects.any { it == AdminHomeEffect.ShowToast(AdminToastKey.OPERATION_FAILED) })
        assertEquals("Social", vm.state.value.folders.single { it.folder.id == social.id }.folder.name)

        // 3. Move target folder deleted externally -> rolls back membership and emits OPERATION_FAILED
        effects.clear()
        vm.onEvent(AdminHomeEvent.RequestMoveToFolder("ig-1"))
        liteAppRepository.deleteFolder(work.id)
        vm.onEvent(AdminHomeEvent.ConfirmMoveToFolder("ig-1", targetFolderId = work.id))
        advanceUntilIdle()
        assertTrue(effects.any { it == AdminHomeEffect.ShowToast(AdminToastKey.OPERATION_FAILED) })
        assertEquals(social.id, vm.state.value.allItems.single { it.liteApp.key == "ig-1" }.folderId)
        assertTrue(vm.state.value.folders.none { it.folder.id == work.id })

        // 4. ManageFolderApps target deleted externally -> rolls back and emits OPERATION_FAILED
        effects.clear()
        vm.onEvent(AdminHomeEvent.OpenManageFolderApps(social.id, returnToFolder = false))
        liteAppRepository.deleteFolder(social.id)
        vm.onEvent(AdminHomeEvent.SubmitManageFolderApps)
        advanceUntilIdle()
        assertTrue(effects.any { it == AdminHomeEffect.ShowToast(AdminToastKey.OPERATION_FAILED) })
        assertTrue(vm.state.value.folders.none { it.folder.id == social.id })
        assertNull(vm.state.value.allItems.single { it.liteApp.key == "ig-1" }.folderId)

        job.cancel()
    }

    @Test
    fun submitCreateFolder_followedByImmediateMove_keepsUiStateInSyncWithDb() = runTest(testDispatcher) {
        liteAppRepository.upsertLiteApp(LiteApp(key = "ig-1", name = "IG 1", startUrl = "https://ig.example/1", displayOrder = 0L))
        val social = liteAppRepository.createFolderWithMembers("Social", 0L, emptyList())!!
        val vm = createViewModel()
        advanceUntilIdle()

        vm.onEvent(AdminHomeEvent.OpenCreateFolder(preselectedAppKeys = setOf("ig-1")))
        vm.onEvent(AdminHomeEvent.UpdateFolderDraftName("Work"))
        vm.onEvent(AdminHomeEvent.SubmitCreateFolder)
        // Immediately move ig-1 to Social before SubmitCreateFolder's queued IO write finishes.
        vm.onEvent(AdminHomeEvent.RequestMoveToFolder("ig-1"))
        vm.onEvent(AdminHomeEvent.ConfirmMoveToFolder("ig-1", targetFolderId = social.id))
        advanceUntilIdle()

        val dbFoldersByName = liteAppRepository.getAllFolders().associateBy { it.name }
        val workId = dbFoldersByName.getValue("Work").id
        val dbMembership = liteAppRepository.getAllFolderMemberships().single { it.liteAppKey == "ig-1" }
        assertEquals(social.id, dbMembership.folderId)

        val stateSocial = vm.state.value.folders.single { it.folder.id == social.id }
        val stateWork = vm.state.value.folders.single { it.folder.id == workId }
        assertEquals(listOf("ig-1"), stateSocial.items.map { it.liteApp.key })
        assertTrue(stateWork.items.isEmpty())
        assertEquals(social.id, vm.state.value.allItems.single { it.liteApp.key == "ig-1" }.folderId)
    }

    private fun createViewModel(): AdminHomeViewModel = AdminHomeViewModel(
        liteAppRepository = liteAppRepository,
        prefsRepository = prefsRepository,
        sandboxRuntimeGateway = fakeSandboxGateway,
        shortcutPinGateway = fakeShortcutGateway,
        filesDir = filesDir,
        ioDispatcher = testDispatcher,
        clock = { fakeClockMs },
        sandboxPolicyRepository = sandboxPolicyRepository,
    )

    private fun TestScope.collectEffects(
        vm: AdminHomeViewModel,
        target: MutableList<AdminHomeEffect>,
    ): Job = collectFlow(vm.effects, target)
}
