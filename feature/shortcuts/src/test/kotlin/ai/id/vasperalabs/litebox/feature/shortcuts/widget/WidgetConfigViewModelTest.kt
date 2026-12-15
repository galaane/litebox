package ai.id.vasperalabs.litebox.feature.shortcuts.widget

import ai.id.vasperalabs.litebox.core.model.CustomSandboxProfile
import ai.id.vasperalabs.litebox.core.model.LiteApp
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxId
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class WidgetConfigViewModelTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = StandardTestDispatcher()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun observeLiteApps_emitsItemsAndResolvesExistingIcon() = runTest(testDispatcher) {
        val filesDir = tempFolder.newFolder("widget-files")
        val iconFile = File(filesDir, "icons/app-1.png").apply {
            parentFile!!.mkdirs()
            writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47))
        }
        val app1 = LiteApp(
            key = "app-1",
            name = "Alpha",
            startUrl = "https://alpha.example/",
            sandbox = "sandbox.teal",
            themeColorHex = "#00695C",
        )
        val app2 = LiteApp(
            key = "app-2",
            name = "Beta",
            startUrl = "https://beta.example/",
            sandbox = null,
            themeColorHex = null,
        )
        val source = MutableStateFlow(listOf(app1, app2))

        val viewModel = WidgetConfigViewModel(
            observeLiteApps = { source },
            filesDir = filesDir,
            ioDispatcher = testDispatcher,
        )
        advanceUntilIdle()

        val state = viewModel.state.value
        assertFalse(state.isLoading)
        assertFalse(state.isCreatingShortcut)
        assertEquals(2, state.items.size)

        assertEquals(
            ShortcutPickerItemUiModel(
                key = "app-1",
                name = "Alpha",
                startUrl = "https://alpha.example/",
                sandbox = Sandbox.TEAL,
                themeColorHex = "#00695C",
                iconFile = iconFile.canonicalFile,
            ),
            state.items[0],
        )
        assertEquals(
            ShortcutPickerItemUiModel(
                key = "app-2",
                name = "Beta",
                startUrl = "https://beta.example/",
                sandbox = Sandbox.DEFAULT,
                themeColorHex = null,
                iconFile = null,
            ),
            state.items[1],
        )
        assertNull(state.items[1].iconFile)
    }

    @Test
    fun onEvent_selectLiteApp_emitsOnceAndBlocksDuplicateTap() = runTest(testDispatcher) {
        val filesDir = tempFolder.newFolder("widget-dup")
        val app1 = LiteApp(
            key = "app-1",
            name = "Alpha",
            startUrl = "https://alpha.example/",
        )
        val app2 = LiteApp(
            key = "app-2",
            name = "Beta",
            startUrl = "https://beta.example/",
        )
        val source = MutableStateFlow(listOf(app1, app2))

        val viewModel = WidgetConfigViewModel(
            observeLiteApps = { source },
            filesDir = filesDir,
            ioDispatcher = testDispatcher,
        )
        val emitted = mutableListOf<WidgetConfigEffect>()
        val collectJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.effects.collect { emitted.add(it) }
        }
        advanceUntilIdle()

        viewModel.onEvent(WidgetConfigEvent.SelectLiteApp("app-1"))
        viewModel.onEvent(WidgetConfigEvent.SelectLiteApp("app-2"))
        advanceUntilIdle()

        assertTrue(viewModel.state.value.isCreatingShortcut)
        assertEquals(listOf(WidgetConfigEffect.CreateShortcutResult(app1)), emitted)

        viewModel.onEvent(WidgetConfigEvent.Dismiss)
        advanceUntilIdle()

        assertEquals(
            listOf(
                WidgetConfigEffect.CreateShortcutResult(app1),
                WidgetConfigEffect.Cancel,
            ),
            emitted,
        )
        collectJob.cancel()
    }

    @Test
    fun onEvent_pendingEffectLifecycle_clearsAndResetsAfterFailure() = runTest(testDispatcher) {
        val filesDir = tempFolder.newFolder("widget-pending")
        val app1 = LiteApp(
            key = "app-1",
            name = "Alpha",
            startUrl = "https://alpha.example/",
        )
        val app2 = LiteApp(
            key = "app-2",
            name = "Beta",
            startUrl = "https://beta.example/",
        )
        val source = MutableStateFlow(listOf(app1, app2))

        val viewModel = WidgetConfigViewModel(
            observeLiteApps = { source },
            filesDir = filesDir,
            ioDispatcher = testDispatcher,
        )
        advanceUntilIdle()

        assertNull(viewModel.pendingEffect.value)

        viewModel.onEvent(WidgetConfigEvent.SelectLiteApp("app-1"))
        assertEquals(WidgetConfigEffect.CreateShortcutResult(app1), viewModel.pendingEffect.value)
        assertTrue(viewModel.state.value.isCreatingShortcut)

        viewModel.resetAfterCreationFailure()
        assertNull(viewModel.pendingEffect.value)
        assertFalse(viewModel.state.value.isCreatingShortcut)

        viewModel.onEvent(WidgetConfigEvent.SelectLiteApp("app-2"))
        assertEquals(WidgetConfigEffect.CreateShortcutResult(app2), viewModel.pendingEffect.value)
        assertTrue(viewModel.state.value.isCreatingShortcut)

        viewModel.clearPendingEffect()
        assertNull(viewModel.pendingEffect.value)
        assertTrue(viewModel.state.value.isCreatingShortcut)

        viewModel.onEvent(WidgetConfigEvent.Dismiss)
        assertEquals(WidgetConfigEffect.Cancel, viewModel.pendingEffect.value)

        viewModel.clearPendingEffect()
        assertNull(viewModel.pendingEffect.value)
        advanceUntilIdle()
    }

    @Test
    fun observeLiteApps_upstreamException_settlesEmptyNotLoadingWithoutCrashing() = runTest(testDispatcher) {
        val filesDir = tempFolder.newFolder("widget-error")
        val app1 = LiteApp(
            key = "app-1",
            name = "Alpha",
            startUrl = "https://alpha.example/",
        )

        val immediateErrorVm = WidgetConfigViewModel(
            observeLiteApps = { flow { throw IllegalStateException("database read failure") } },
            filesDir = filesDir,
            ioDispatcher = testDispatcher,
        )
        advanceUntilIdle()

        assertFalse(immediateErrorVm.state.value.isLoading)
        assertTrue(immediateErrorVm.state.value.items.isEmpty())
        assertFalse(immediateErrorVm.state.value.isCreatingShortcut)
        assertNull(immediateErrorVm.pendingEffect.value)

        val emitThenThrowVm = WidgetConfigViewModel(
            observeLiteApps = {
                flow {
                    emit(listOf(app1))
                    throw IllegalStateException("stream closed")
                }
            },
            filesDir = filesDir,
            ioDispatcher = testDispatcher,
        )
        advanceUntilIdle()

        assertFalse(emitThenThrowVm.state.value.isLoading)
        assertTrue(emitThenThrowVm.state.value.items.isEmpty())
        emitThenThrowVm.onEvent(WidgetConfigEvent.SelectLiteApp("app-1"))
        advanceUntilIdle()
        assertFalse(emitThenThrowVm.state.value.isCreatingShortcut)
        assertNull(emitThenThrowVm.pendingEffect.value)
    }

    @Test
    fun onEvent_selectLiteAppWithUnknownKey_leavesCreatingFalseAndEmitsNothing() = runTest(testDispatcher) {
        val filesDir = tempFolder.newFolder("widget-unknown")
        val app1 = LiteApp(
            key = "app-1",
            name = "Alpha",
            startUrl = "https://alpha.example/",
        )
        val source = MutableStateFlow(listOf(app1))

        val viewModel = WidgetConfigViewModel(
            observeLiteApps = { source },
            filesDir = filesDir,
            ioDispatcher = testDispatcher,
        )
        val emitted = mutableListOf<WidgetConfigEffect>()
        val collectJob = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            viewModel.effects.collect { emitted.add(it) }
        }
        advanceUntilIdle()

        viewModel.onEvent(WidgetConfigEvent.SelectLiteApp("unknown-key"))
        advanceUntilIdle()

        assertFalse(viewModel.state.value.isCreatingShortcut)
        assertNull(viewModel.pendingEffect.value)
        assertTrue(emitted.isEmpty())
        collectJob.cancel()
    }

    @Test
    fun observeLiteApps_withCustomProfiles_resolvesSandboxIdAndCustomProfile() = runTest(testDispatcher) {
        val filesDir = tempFolder.newFolder("widget-custom")
        val workProfile = CustomSandboxProfile(
            profileId = "profile.work",
            displayName = "Work",
            colorHex = "#2979FF",
            enabled = true,
        )
        val appCustom = LiteApp(
            key = "app-custom",
            name = "Work Mail",
            startUrl = "https://mail.work.example/",
            sandbox = "profile.work",
        )
        val appsFlow = MutableStateFlow(listOf(appCustom))
        val profilesFlow = MutableStateFlow(listOf(workProfile))

        val viewModel = WidgetConfigViewModel(
            observeLiteApps = { appsFlow },
            filesDir = filesDir,
            ioDispatcher = testDispatcher,
            observeCustomProfiles = { profilesFlow },
        )
        advanceUntilIdle()

        val item = viewModel.state.value.items.single()
        assertEquals(SandboxId.CustomProfile("profile.work"), item.sandboxId)
        assertEquals(workProfile, item.customProfile)
        assertEquals(Sandbox.DEFAULT, item.sandbox)

        val updatedProfile = workProfile.copy(displayName = "Corp Mail", colorHex = "#388E3C")
        profilesFlow.value = listOf(updatedProfile)
        advanceUntilIdle()

        assertEquals(updatedProfile, viewModel.state.value.items.single().customProfile)
    }
}
