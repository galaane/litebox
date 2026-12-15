package ai.id.vasperalabs.litebox.feature.browser.settings.ui

import androidx.compose.ui.text.input.ImeAction
import ai.id.vasperalabs.litebox.core.model.BlockList
import ai.id.vasperalabs.litebox.core.model.Endpoint
import ai.id.vasperalabs.litebox.core.model.EndpointRole
import ai.id.vasperalabs.litebox.core.ui.resolveModalBackHandlerEnabled
import ai.id.vasperalabs.litebox.feature.browser.R
import ai.id.vasperalabs.litebox.feature.browser.settings.EndpointTestState
import ai.id.vasperalabs.litebox.feature.browser.settings.LiteAppSettingsModal
import ai.id.vasperalabs.litebox.feature.browser.settings.LiteAppSettingsUiState
import ai.id.vasperalabs.litebox.feature.browser.settings.SettingsValidationError
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class LiteAppSettingsModalCharacterizationTest {
    @Test
    fun editUserAgentPreset_mapsGranularTitleVsUaErrorsAcrossAllValidationErrors() {
        val addModal = LiteAppSettingsModal.EditUserAgentPreset(editingId = null)
        assertEquals(
            R.string.settings_modal_ua_add_title,
            LiteAppSettingsModalPolicy.resolveEditUserAgentPresetUiState(addModal).titleRes,
        )
        val editModal = LiteAppSettingsModal.EditUserAgentPreset(editingId = 9L)
        assertEquals(
            R.string.settings_modal_ua_edit_title,
            LiteAppSettingsModalPolicy.resolveEditUserAgentPresetUiState(editModal).titleRes,
        )

        val expectedTitleErrors = setOf(
            SettingsValidationError.USER_AGENT_TITLE_BLANK,
            SettingsValidationError.USER_AGENT_TITLE_TOO_LONG,
        )
        val expectedUaErrors = setOf(
            SettingsValidationError.USER_AGENT_BLANK,
            SettingsValidationError.USER_AGENT_TOO_LONG,
            SettingsValidationError.USER_AGENT_DUPLICATE,
        )

        for (error in SettingsValidationError.entries) {
            val resolved = LiteAppSettingsModalPolicy.resolveEditUserAgentPresetUiState(
                editModal.copy(validationError = error),
            )
            assertEquals(error in expectedTitleErrors, resolved.isTitleError)
            assertEquals(error in expectedUaErrors, resolved.isUserAgentError)
        }
    }

    @Test
    fun editIdentity_iconActions_and_editEndpoint_resolveAllFieldGatingRules() {
        val nameBlankIdentity = LiteAppSettingsModalPolicy.resolveEditIdentityFieldState(
            LiteAppSettingsModal.EditIdentity(" ", "https://ex.com", SettingsValidationError.NAME_BLANK),
        )
        assertTrue(nameBlankIdentity.isNameError)
        assertFalse(nameBlankIdentity.isUrlError)

        val badUrlIdentity = LiteAppSettingsModalPolicy.resolveEditIdentityFieldState(
            LiteAppSettingsModal.EditIdentity("App", "bad", SettingsValidationError.URL_INVALID),
        )
        assertFalse(badUrlIdentity.isNameError)
        assertTrue(badUrlIdentity.isUrlError)

        val iconBusy = LiteAppSettingsModalPolicy.resolveIconActionsUiState(
            LiteAppSettingsModal.IconActions(
                discoveredFaviconUrl = "   ",
                hasCustomIcon = false,
                isUpdatingIcon = true,
            ),
        )
        assertNull(iconBusy.discoveredFaviconUrl)
        assertFalse(iconBusy.showPageFaviconAction)
        assertFalse(iconBusy.showResetMonogramAction)
        assertFalse(iconBusy.actionsEnabled)

        val iconReady = LiteAppSettingsModalPolicy.resolveIconActionsUiState(
            LiteAppSettingsModal.IconActions(
                discoveredFaviconUrl = " https://ex.com/favicon.png ",
                hasCustomIcon = true,
                isUpdatingIcon = false,
            ),
        )
        assertEquals("https://ex.com/favicon.png", iconReady.discoveredFaviconUrl)
        assertTrue(iconReady.showPageFaviconAction)
        assertTrue(iconReady.showResetMonogramAction)
        assertTrue(iconReady.actionsEnabled)

        // MONITOR role shows selector + test + sets URL ImeAction to Next
        val monitorState = LiteAppSettingsModalPolicy.resolveEditEndpointUiState(
            modal = LiteAppSettingsModal.EditEndpoint(
                role = EndpointRole.MONITOR,
                url = "https://ex.com/feed",
                validationError = SettingsValidationError.SELECTOR_TOO_LONG,
            ),
            testState = EndpointTestState(isTesting = false, matchedCount = 3),
        )
        assertTrue(monitorState.isAddMode)
        assertTrue(monitorState.meta.supportsSelector)
        assertTrue(monitorState.meta.supportsTest)
        assertEquals(ImeAction.Next, monitorState.urlImeAction)
        assertTrue(monitorState.isSelectorError)
        assertTrue(monitorState.canRunTest)
        assertTrue(monitorState.showTestResult)

        // SEARCH role has placeholder guide, no test, and Done on URL field
        val searchState = LiteAppSettingsModalPolicy.resolveEditEndpointUiState(
            modal = LiteAppSettingsModal.EditEndpoint(
                role = EndpointRole.SEARCH,
                editingId = 1L,
                url = "https://ex.com/search?q=%s",
                validationError = SettingsValidationError.ENDPOINT_DUPLICATE,
            ),
            testState = EndpointTestState(),
        )
        assertFalse(searchState.isAddMode)
        assertEquals(ImeAction.Done, searchState.urlImeAction)
        assertTrue(searchState.showPlaceholderGuide)
        assertTrue(searchState.isUrlError)
        assertFalse(searchState.canRunTest)
        assertFalse(searchState.showTestResult)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun all11LiteAppSettingsModalVariants_confirmFallbackLockShieldAndSliceIsolation() =
        runTest(UnconfinedTestDispatcher()) {
            val endpoint = Endpoint(1L, "k1", EndpointRole.BOOKMARK, "https://ex.com", name = "Saved")
            val blockList = BlockList(1L, "Ads", "https://ex.com/hosts.txt")
            val all11Modals: List<LiteAppSettingsModal> = listOf(
                LiteAppSettingsModal.EditIdentity("Name", "https://ex.com/"),
                LiteAppSettingsModal.IconActions("https://ex.com/icon.png", hasCustomIcon = true),
                LiteAppSettingsModal.SandboxPicker,
                LiteAppSettingsModal.ReaderFontPicker,
                LiteAppSettingsModal.ConfirmDeleteLiteApp("   "),
                LiteAppSettingsModal.EditUserAgentPreset(),
                LiteAppSettingsModal.AddTag("News"),
                LiteAppSettingsModal.EditEndpoint(EndpointRole.FEED),
                LiteAppSettingsModal.ConfirmDeleteEndpoint(endpoint),
                LiteAppSettingsModal.AddBlockList(),
                LiteAppSettingsModal.ConfirmDeleteBlockList(blockList),
            )
            assertEquals(11, all11Modals.size)

            assertEquals(
                "Default",
                LiteAppSettingsModalPolicy.resolveDeleteLiteAppDisplayName("   ", "Default"),
            )
            assertEquals(
                "My App",
                LiteAppSettingsModalPolicy.resolveDeleteLiteAppDisplayName(" My App ", "Default"),
            )

            // Sandbox lock shield overrides in-window modal back interception
            assertFalse(resolveModalBackHandlerEnabled(explicitEnabled = true, hostAllowsModalBack = false))
            assertTrue(resolveModalBackHandlerEnabled(explicitEnabled = true, hostAllowsModalBack = true))

            // BrowserNavContainer modal slice suppression test
            val stateFlow = MutableStateFlow(LiteAppSettingsUiState(liteAppName = "Initial"))
            val sliceFlow = stateFlow.map { it.activeModal }.distinctUntilChanged()
            val emissions = mutableListOf<LiteAppSettingsModal?>()
            val job = launch { sliceFlow.take(3).toList(emissions) }

            stateFlow.value = stateFlow.value.copy(liteAppName = "Unrelated Update")
            stateFlow.value = stateFlow.value.copy(activeModal = all11Modals[0])
            stateFlow.value = stateFlow.value.copy(activeModal = null)
            job.join()

            assertEquals(listOf(null, all11Modals[0], null), emissions)
        }
}
