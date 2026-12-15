package ai.id.vasperalabs.litebox.feature.admin.userscripts

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import ai.id.vasperalabs.litebox.core.database.LiteAppRepository
import ai.id.vasperalabs.litebox.core.domain.userscripts.UserScriptDiskStore
import ai.id.vasperalabs.litebox.core.model.LiteApp
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.UserScriptRef
import ai.id.vasperalabs.litebox.feature.admin.AdminToastKey
import ai.id.vasperalabs.litebox.feature.admin.collectFlow
import ai.id.vasperalabs.litebox.feature.admin.openInMemoryLiteBoxDb
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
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
import uniffi.litebox_core.UserScriptRunAt
import uniffi.litebox_core.parseUserscript
import uniffi.litebox_core.sanitizeFilename
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class TextFileEditorViewModelTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var liteBoxDriver: JdbcSqliteDriver
    private lateinit var liteAppRepository: LiteAppRepository
    private lateinit var filesDir: File
    private lateinit var userScriptDiskStore: UserScriptDiskStore
    private val activeStores = mutableListOf<ViewModelStore>()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        val liteBox = openInMemoryLiteBoxDb()
        liteBoxDriver = liteBox.driver
        liteAppRepository = LiteAppRepository(liteBox.db, liteBoxDriver, testDispatcher)
        filesDir = tempFolder.newFolder("litebox-text-editor-files")
        userScriptDiskStore = UserScriptDiskStore(
            filesDir = filesDir,
            parseUserscriptFn = { raw, name -> parseUserscript(raw, name) },
            sanitizeFilenameFn = ::sanitizeFilename,
            ioDispatcher = testDispatcher,
        )
    }

    @After
    fun tearDown() {
        activeStores.forEach { it.clear() }
        activeStores.clear()
        Dispatchers.resetMain()
        liteBoxDriver.close()
    }

    @Test
    fun textFileEditor_debouncedValidationOverwriteInPlaceWhenNameChangesAndDirtyBackPrompt() =
        runTest(testDispatcher) {
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = "app-1",
                    name = "Reader",
                    startUrl = "https://reader.example/",
                    sandbox = Sandbox.DEFAULT.suffix,
                    displayOrder = 0L,
                ),
            )
            val originalSource = compatibleScript(
                name = "Original Name",
                match = "https://reader.example/*",
                body = "console.log('v1');",
            )
            val saved = userScriptDiskStore.saveScript(originalSource).getOrThrow()
            val originalFileName = saved.fileName
            assertEquals("Original Name.user.js", originalFileName)
            liteAppRepository.addUserScriptToLiteApp("app-1", UserScriptRef(originalFileName))

            val vm = createViewModel()
            val effects = mutableListOf<TextFileEditorEffect>()
            val collectJob = collectEffects(vm, effects)
            advanceUntilIdle()

            vm.onEvent(TextFileEditorEvent.LoadEditor(originalFileName))
            advanceUntilIdle()

            val loaded = vm.state.value
            assertFalse(loaded.isLoading)
            assertFalse(loaded.isDirty)
            assertEquals(originalFileName, loaded.fileName)
            assertEquals("Original Name", loaded.displayName)
            assertEquals(originalSource, loaded.content)
            assertTrue(loaded.isCompatible)
            assertNull(loaded.parseError)
            assertEquals(UserScriptRunAt.DOCUMENT_IDLE, loaded.parsedRunAt)
            assertEquals(1, loaded.matchCount)

            // @require triggers debounced incompatibility & blocks Save
            val requireSource = """
                // ==UserScript==
                // @name Original Name
                // @require https://cdn.example/dep.js
                // @grant none
                // ==/UserScript==
                console.log('bad');
            """.trimIndent()
            vm.onEvent(TextFileEditorEvent.UpdateEditorContent(requireSource))
            assertTrue(vm.state.value.isDirty)
            assertTrue(vm.state.value.isCompatible) // not yet validated before 180ms debounce

            advanceTimeBy(179)
            runCurrent()
            assertTrue(vm.state.value.isCompatible)

            advanceTimeBy(1)
            advanceUntilIdle()
            assertFalse(vm.state.value.isCompatible)
            assertNull(vm.state.value.parseError)

            vm.onEvent(TextFileEditorEvent.SaveEditor)
            advanceUntilIdle()
            assertEquals(originalSource, userScriptDiskStore.readRawSource(originalFileName).getOrThrow())
            assertTrue(
                effects.any {
                    it is TextFileEditorEffect.ShowToast && it.key == AdminToastKey.USERSCRIPT_INCOMPATIBLE
                },
            )

            // Unterminated metadata header triggers parseError & blocks Save
            effects.clear()
            vm.onEvent(TextFileEditorEvent.UpdateEditorContent("// ==UserScript==\n// @name Broken\n1;"))
            advanceTimeBy(180)
            advanceUntilIdle()
            assertNotNull(vm.state.value.parseError)
            vm.onEvent(TextFileEditorEvent.SaveEditor)
            advanceUntilIdle()
            assertEquals(originalSource, userScriptDiskStore.readRawSource(originalFileName).getOrThrow())
            assertTrue(
                effects.any {
                    it is TextFileEditorEffect.ShowToast && it.key == AdminToastKey.OPERATION_FAILED
                },
            )

            // Dirty back opens ConfirmDiscardEditorChanges without navigating back
            effects.clear()
            vm.onEvent(TextFileEditorEvent.RequestCloseEditor)
            val discardModal = vm.state.value.activeModal as? TextFileEditorModal.ConfirmDiscardEditorChanges
            assertNotNull(discardModal)
            assertEquals(originalFileName, discardModal!!.fileName)
            assertTrue(TextFileEditorEffect.NavigateBackFromEditor !in effects)

            vm.onEvent(TextFileEditorEvent.DismissModal)
            assertNull(vm.state.value.activeModal)

            // Rename @name inside script and Save immediately (cancels pending debounce) -> overwrites in-place!
            val updatedSource = """
                // ==UserScript==
                // @name Renamed Script Title
                // @version 2.0
                // @run-at document-end
                // @match https://reader.example/*
                // @match https://notes.example/*
                // @grant none
                // ==/UserScript==
                console.log('v2');
            """.trimIndent()
            val revisionBeforeSave = userScriptDiskStore.mutationRevision.value
            vm.onEvent(TextFileEditorEvent.UpdateEditorContent(updatedSource))
            vm.onEvent(TextFileEditorEvent.SaveEditor)
            advanceUntilIdle()

            val afterSave = vm.state.value
            assertFalse(afterSave.isDirty)
            assertFalse(afterSave.isSaving)
            assertEquals(originalFileName, afterSave.fileName)
            assertEquals("Renamed Script Title", afterSave.displayName)
            assertEquals(updatedSource, afterSave.savedContent)
            assertTrue(afterSave.isCompatible)
            assertNull(afterSave.parseError)
            assertEquals(UserScriptRunAt.DOCUMENT_END, afterSave.parsedRunAt)
            assertEquals(2, afterSave.matchCount)
            assertEquals(revisionBeforeSave + 1L, userScriptDiskStore.mutationRevision.value)

            val diskScripts = userScriptDiskStore.listScripts()
            assertEquals(1, diskScripts.size)
            assertEquals(originalFileName, diskScripts.single().fileName)
            assertEquals("Renamed Script Title", diskScripts.single().record.displayName)
            assertEquals(updatedSource, userScriptDiskStore.readRawSource(originalFileName).getOrThrow())
            assertEquals(
                listOf(UserScriptRef(originalFileName)),
                liteAppRepository.getUserScriptsForLiteApp("app-1"),
            )
            assertTrue(TextFileEditorEffect.NotifyScriptsChanged in effects)
            assertTrue(
                effects.any {
                    it == TextFileEditorEffect.ShowToast(AdminToastKey.USERSCRIPT_SAVED, "Renamed Script Title")
                },
            )

            // Clean back navigates directly
            effects.clear()
            vm.onEvent(TextFileEditorEvent.RequestCloseEditor)
            runCurrent()
            assertNull(vm.state.value.activeModal)
            assertTrue(TextFileEditorEffect.NavigateBackFromEditor in effects)

            // Dirty edit + ConfirmDiscardEditor navigates back & clears dirty flag
            effects.clear()
            vm.onEvent(TextFileEditorEvent.LoadEditor(originalFileName))
            advanceUntilIdle()
            vm.onEvent(TextFileEditorEvent.UpdateEditorContent("// dirty edit"))
            assertTrue(vm.state.value.isDirty)
            vm.onEvent(TextFileEditorEvent.RequestCloseEditor)
            assertTrue(vm.state.value.activeModal is TextFileEditorModal.ConfirmDiscardEditorChanges)
            vm.onEvent(TextFileEditorEvent.ConfirmDiscardEditor)
            runCurrent()
            assertNull(vm.state.value.activeModal)
            assertFalse(vm.state.value.isDirty)
            assertTrue(TextFileEditorEffect.NavigateBackFromEditor in effects)

            collectJob.cancel()
        }

    @Test
    fun textFileEditor_oversizedInvalidOrMissingFile_handlesBoundariesSafely() = runTest(testDispatcher) {
        val validSource = compatibleScript(name = "Boundary Script")
        userScriptDiskStore.saveScript(validSource).getOrThrow().let { }

        val vm = createViewModel()
        val effects = mutableListOf<TextFileEditorEffect>()
        val collectJob = collectEffects(vm, effects)
        advanceUntilIdle()

        // Traversal or missing filename sets loadError with isDirty == false
        vm.onEvent(TextFileEditorEvent.LoadEditor("../escape.user.js"))
        advanceUntilIdle()
        assertNotNull(vm.state.value.loadError)
        assertFalse(vm.state.value.isDirty)

        vm.onEvent(TextFileEditorEvent.LoadEditor("missing.user.js"))
        advanceUntilIdle()
        assertNotNull(vm.state.value.loadError)
        assertFalse(vm.state.value.isDirty)

        // Load valid file, then exceed 1 MiB -> parseError set & SaveEditor blocks without touching disk
        vm.onEvent(TextFileEditorEvent.LoadEditor("Boundary Script.user.js"))
        advanceUntilIdle()
        assertNull(vm.state.value.loadError)

        val header = "// ==UserScript==\n// @name Boundary Script\n// @grant none\n// ==/UserScript==\n"
        val oversized = header + "a".repeat(UserScriptDiskStore.MAX_USERSCRIPT_BYTES.toInt() + 1 - header.length)
        vm.onEvent(TextFileEditorEvent.UpdateEditorContent(oversized))
        advanceTimeBy(TextFileEditorViewModel.EDITOR_VALIDATION_DEBOUNCE_MS)
        advanceUntilIdle()

        assertNotNull(vm.state.value.parseError)
        assertFalse(vm.state.value.isCompatible)
        vm.onEvent(TextFileEditorEvent.SaveEditor)
        advanceUntilIdle()
        assertEquals(validSource, userScriptDiskStore.readRawSource("Boundary Script.user.js").getOrThrow())
        assertTrue(effects.any { it == TextFileEditorEffect.ShowToast(AdminToastKey.OPERATION_FAILED) })

        collectJob.cancel()
    }

    @Test
    fun dirtyEditorBuffer_isPreservedAcrossExternalDiskMutations() = runTest(testDispatcher) {
        val firstSource = compatibleScript(name = "First Script")
        userScriptDiskStore.saveScript(firstSource).getOrThrow().let { }

        val vm = createViewModel()
        advanceUntilIdle()

        vm.onEvent(TextFileEditorEvent.LoadEditor("First Script.user.js"))
        advanceUntilIdle()
        val dirtyDraft = compatibleScript(name = "First Script", body = "console.log('unsaved');")
        vm.onEvent(TextFileEditorEvent.UpdateEditorContent(dirtyDraft))
        assertTrue(vm.state.value.isDirty)

        // Sibling disk mutations never overwrite an active editor dirty draft
        userScriptDiskStore.saveScript(compatibleScript(name = "Second Script")).getOrThrow().let { }
        advanceUntilIdle()

        assertTrue(vm.state.value.isDirty)
        assertEquals(dirtyDraft, vm.state.value.content)
        assertEquals(firstSource, vm.state.value.savedContent)
    }

    private fun createViewModel(): TextFileEditorViewModel {
        val store = ViewModelStore().also { activeStores += it }
        val factory = object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                require(modelClass.isAssignableFrom(TextFileEditorViewModel::class.java))
                return requireNotNull(
                    modelClass.cast(
                        TextFileEditorViewModel(
                            userScriptDiskStore = userScriptDiskStore,
                            parseUserscriptFn = { raw, name -> parseUserscript(raw, name) },
                            ioDispatcher = testDispatcher,
                            defaultDispatcher = testDispatcher,
                        ),
                    ),
                )
            }
        }
        return ViewModelProvider(store, factory)[TextFileEditorViewModel::class.java]
    }

    private fun TestScope.collectEffects(
        vm: TextFileEditorViewModel,
        target: MutableList<TextFileEditorEffect>,
    ): Job = collectFlow(vm.effects, target)

    private fun compatibleScript(
        name: String,
        match: String = "https://*/*",
        body: String = "console.log('ok');",
    ): String = """
        // ==UserScript==
        // @name $name
        // @version 1.0
        // @run-at document-idle
        // @match $match
        // @grant none
        // ==/UserScript==
        $body
    """.trimIndent()
}
