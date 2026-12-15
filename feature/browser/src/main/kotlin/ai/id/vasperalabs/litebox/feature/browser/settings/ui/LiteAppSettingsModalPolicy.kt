package ai.id.vasperalabs.litebox.feature.browser.settings.ui

import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import androidx.compose.ui.text.input.ImeAction
import ai.id.vasperalabs.litebox.feature.browser.R
import ai.id.vasperalabs.litebox.feature.browser.settings.EndpointTestState
import ai.id.vasperalabs.litebox.feature.browser.settings.LiteAppSettingsModal
import ai.id.vasperalabs.litebox.feature.browser.settings.SettingsValidationError

/** Field error state resolved for [LiteAppSettingsModal.EditIdentity]. */
@Immutable
internal data class EditIdentityFieldState(
    val isNameError: Boolean,
    val isUrlError: Boolean,
)

/** Title and per-field error flags resolved for [LiteAppSettingsModal.EditUserAgentPreset]. */
@Immutable
internal data class EditUserAgentPresetModalUiState(
    @StringRes val titleRes: Int,
    val isTitleError: Boolean,
    val isUserAgentError: Boolean,
)

/** Visible action flags and busy gating resolved for [LiteAppSettingsModal.IconActions]. */
@Immutable
internal data class IconActionsModalUiState(
    val discoveredFaviconUrl: String?,
    val showPageFaviconAction: Boolean,
    val showResetMonogramAction: Boolean,
    val actionsEnabled: Boolean,
)

/** Role-driven field, test, and error flags resolved for [LiteAppSettingsModal.EditEndpoint]. */
@Immutable
internal data class EditEndpointModalUiState(
    val isAddMode: Boolean,
    val meta: EndpointRoleUiMeta,
    val isNameError: Boolean,
    val isUrlError: Boolean,
    val isSelectorError: Boolean,
    val urlImeAction: ImeAction,
    val showPlaceholderGuide: Boolean,
    val canRunTest: Boolean,
    val showTestResult: Boolean,
)

/** Pure-Kotlin modal branch policy helpers consumed by `LiteAppSettingsModalHost`. */
internal object LiteAppSettingsModalPolicy {
    fun resolveEditIdentityFieldState(
        modal: LiteAppSettingsModal.EditIdentity,
    ): EditIdentityFieldState = EditIdentityFieldState(
        isNameError = modal.validationError == SettingsValidationError.NAME_BLANK ||
            modal.validationError == SettingsValidationError.NAME_TOO_LONG,
        isUrlError = modal.validationError == SettingsValidationError.URL_INVALID,
    )

    fun resolveIconActionsUiState(
        modal: LiteAppSettingsModal.IconActions,
    ): IconActionsModalUiState {
        val discovered = modal.discoveredFaviconUrl?.trim()?.takeIf { it.isNotEmpty() }
        return IconActionsModalUiState(
            discoveredFaviconUrl = discovered,
            showPageFaviconAction = discovered != null,
            showResetMonogramAction = modal.hasCustomIcon,
            actionsEnabled = !modal.isUpdatingIcon,
        )
    }

    fun resolveEditUserAgentPresetUiState(
        modal: LiteAppSettingsModal.EditUserAgentPreset,
    ): EditUserAgentPresetModalUiState = EditUserAgentPresetModalUiState(
        titleRes = if (modal.editingId == null) {
            R.string.settings_modal_ua_add_title
        } else {
            R.string.settings_modal_ua_edit_title
        },
        isTitleError = modal.validationError == SettingsValidationError.USER_AGENT_TITLE_BLANK ||
            modal.validationError == SettingsValidationError.USER_AGENT_TITLE_TOO_LONG,
        isUserAgentError = modal.validationError == SettingsValidationError.USER_AGENT_BLANK ||
            modal.validationError == SettingsValidationError.USER_AGENT_TOO_LONG ||
            modal.validationError == SettingsValidationError.USER_AGENT_DUPLICATE,
    )

    fun resolveEditEndpointUiState(
        modal: LiteAppSettingsModal.EditEndpoint,
        testState: EndpointTestState,
    ): EditEndpointModalUiState {
        val meta = SettingsUiPolicy.endpointRoleMetadata(modal.role)
        return EditEndpointModalUiState(
            isAddMode = modal.editingId == null,
            meta = meta,
            isNameError = modal.validationError == SettingsValidationError.NAME_BLANK ||
                modal.validationError == SettingsValidationError.NAME_TOO_LONG,
            isUrlError = modal.validationError == SettingsValidationError.URL_INVALID ||
                modal.validationError == SettingsValidationError.URL_REQUIRES_HTTPS_OR_LOOPBACK ||
                modal.validationError == SettingsValidationError.ENDPOINT_DUPLICATE,
            isSelectorError = modal.validationError == SettingsValidationError.SELECTOR_TOO_LONG,
            urlImeAction = if (meta.supportsSelector) ImeAction.Next else ImeAction.Done,
            showPlaceholderGuide = meta.placeholderTokens.isNotEmpty(),
            canRunTest = meta.supportsTest && !testState.isTesting && modal.url.isNotBlank(),
            showTestResult = meta.supportsTest && (
                testState.isTesting ||
                    testState.testedUrl != null ||
                    testState.matchedCount != null ||
                    testState.errorMessage != null
                ),
        )
    }

    fun resolveDeleteLiteAppDisplayName(
        rawName: String,
        fallbackLabel: String,
    ): String = rawName.trim().ifEmpty { fallbackLabel }
}
