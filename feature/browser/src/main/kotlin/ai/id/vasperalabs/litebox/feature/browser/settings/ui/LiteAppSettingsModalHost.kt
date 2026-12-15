package ai.id.vasperalabs.litebox.feature.browser.settings.ui

import androidx.annotation.DrawableRes
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ai.id.vasperalabs.litebox.core.ui.blocker.AddBlockListModal
import ai.id.vasperalabs.litebox.core.ui.components.AnimatedInWindowModalHost
import ai.id.vasperalabs.litebox.core.ui.components.EditUserAgentPresetModal
import ai.id.vasperalabs.litebox.core.ui.components.LiteBoxConfirmModal
import ai.id.vasperalabs.litebox.core.ui.fonts.FontPickerSheet
import ai.id.vasperalabs.litebox.core.ui.sandbox.SandboxPickerSheet
import ai.id.vasperalabs.litebox.core.ui.theme.liteBoxColors
import ai.id.vasperalabs.litebox.feature.browser.R
import ai.id.vasperalabs.litebox.feature.browser.settings.LiteAppSettingsEvent
import ai.id.vasperalabs.litebox.feature.browser.settings.LiteAppSettingsModal
import ai.id.vasperalabs.litebox.feature.browser.settings.LiteAppSettingsUiState
import ai.id.vasperalabs.litebox.feature.browser.settings.SettingsValidationError
import kotlinx.coroutines.flow.StateFlow
import ai.id.vasperalabs.litebox.core.ui.R as CoreUiR

/**
 * Renders all 11 [LiteAppSettingsModal] dialogs and sheets strictly as in-window Compose overlays
 * above the settings `NavHost`, delegating shared pickers/modals to `:core:ui`.
 */
@Composable
fun LiteAppSettingsModalHost(
    modal: LiteAppSettingsModal?,
    settingsStateFlow: StateFlow<LiteAppSettingsUiState>,
    onEvent: (LiteAppSettingsEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    AnimatedInWindowModalHost(
        modal = modal,
        modifier = modifier,
    ) { activeModal, isLive ->
        val settingsState by settingsStateFlow.collectAsStateWithLifecycle()
        when (activeModal) {
            is LiteAppSettingsModal.EditIdentity -> {
                EditIdentityModal(
                    modal = activeModal,
                    onEvent = onEvent,
                    backHandlerEnabled = isLive,
                )
            }
            is LiteAppSettingsModal.IconActions -> {
                IconActionsModal(
                    modal = activeModal,
                    onEvent = onEvent,
                    backHandlerEnabled = isLive,
                )
            }
            LiteAppSettingsModal.SandboxPicker -> SandboxPickerSheet(
                selectedSandboxId = settingsState.sandboxId,
                sandboxLabels = settingsState.sandboxLabels,
                disabledSandboxes = settingsState.disabledSandboxes,
                customProfiles = settingsState.customProfiles,
                supportsMultiProfile = settingsState.supportsMultiProfile,
                onSelectSandboxId = { onEvent(LiteAppSettingsEvent.SelectSandboxId(it)) },
                onDismiss = { onEvent(LiteAppSettingsEvent.DismissModal) },
                backHandlerEnabled = isLive,
            )
            LiteAppSettingsModal.ReaderFontPicker -> FontPickerSheet(
                fonts = settingsState.installedFonts,
                selectedFontPath = settingsState.selectedReaderFontPath,
                isDownloading = settingsState.isDownloadingFonts,
                allowDownloads = !settingsState.isIncognito,
                errorMessage = settingsState.fontDownloadError,
                onSelectFont = { onEvent(LiteAppSettingsEvent.SelectReaderFont(it)) },
                onDownloadBundledFonts = { onEvent(LiteAppSettingsEvent.DownloadReaderFonts) },
                onDismiss = { onEvent(LiteAppSettingsEvent.DismissModal) },
                backHandlerEnabled = isLive,
            )
            is LiteAppSettingsModal.ConfirmDeleteLiteApp -> {
                val appLabel = LiteAppSettingsModalPolicy.resolveDeleteLiteAppDisplayName(
                    rawName = activeModal.liteAppName,
                    fallbackLabel = stringResource(R.string.browser_default_lite_app),
                )
                LiteBoxConfirmModal(
                    title = stringResource(R.string.settings_modal_delete_app_title),
                    message = stringResource(R.string.settings_modal_delete_app_message, appLabel),
                    confirmLabel = stringResource(R.string.settings_delete),
                    onConfirm = { onEvent(LiteAppSettingsEvent.ConfirmDeleteLiteApp) },
                    onDismiss = { onEvent(LiteAppSettingsEvent.DismissModal) },
                    destructive = true,
                    backHandlerEnabled = isLive,
                )
            }
            is LiteAppSettingsModal.EditUserAgentPreset -> {
                val uiState = LiteAppSettingsModalPolicy.resolveEditUserAgentPresetUiState(activeModal)
                val errorText = activeModal.validationError?.let {
                    stringResource(SettingsUiPolicy.validationErrorMessageRes(it))
                }
                EditUserAgentPresetModal(
                    title = stringResource(uiState.titleRes),
                    presetTitle = activeModal.title,
                    userAgent = activeModal.userAgent,
                    titleLabel = stringResource(R.string.settings_modal_ua_title_label),
                    userAgentLabel = stringResource(R.string.settings_modal_ua_value_label),
                    onPresetTitleChange = {
                        onEvent(LiteAppSettingsEvent.UpdateEditUserAgentPresetFields(it, activeModal.userAgent))
                    },
                    onUserAgentChange = {
                        onEvent(LiteAppSettingsEvent.UpdateEditUserAgentPresetFields(activeModal.title, it))
                    },
                    onSave = {
                        onEvent(
                            LiteAppSettingsEvent.SaveUserAgentPreset(
                                editingId = activeModal.editingId,
                                title = activeModal.title,
                                userAgent = activeModal.userAgent,
                            ),
                        )
                    },
                    onDismiss = { onEvent(LiteAppSettingsEvent.DismissModal) },
                    errorMessage = errorText,
                    isTitleError = uiState.isTitleError,
                    isUserAgentError = uiState.isUserAgentError,
                    saveLabel = stringResource(R.string.dialog_save),
                    backHandlerEnabled = isLive,
                )
            }
            is LiteAppSettingsModal.AddTag -> {
                AddTagModal(
                    modal = activeModal,
                    onEvent = onEvent,
                    backHandlerEnabled = isLive,
                )
            }
            is LiteAppSettingsModal.EditEndpoint -> {
                EditEndpointModal(
                    modal = activeModal,
                    settingsState = settingsState,
                    onEvent = onEvent,
                    backHandlerEnabled = isLive,
                )
            }
            is LiteAppSettingsModal.ConfirmDeleteEndpoint -> {
                val meta = SettingsUiPolicy.endpointRoleMetadata(activeModal.endpoint.role)
                LiteBoxConfirmModal(
                    title = stringResource(R.string.settings_modal_delete_endpoint_title, stringResource(meta.titleRes)),
                    message = stringResource(
                        R.string.settings_modal_delete_endpoint_message,
                        activeModal.endpoint.name,
                        activeModal.endpoint.url,
                    ),
                    confirmLabel = stringResource(R.string.settings_delete),
                    onConfirm = { onEvent(LiteAppSettingsEvent.ConfirmDeleteEndpoint(activeModal.endpoint)) },
                    onDismiss = { onEvent(LiteAppSettingsEvent.DismissModal) },
                    destructive = true,
                    backHandlerEnabled = isLive,
                )
            }
            is LiteAppSettingsModal.AddBlockList -> {
                val validationText = activeModal.validationError?.let {
                    stringResource(SettingsUiPolicy.validationErrorMessageRes(it))
                }
                AddBlockListModal(
                    name = activeModal.name,
                    url = activeModal.url,
                    validationError = SettingsUiPolicy.resolveBlockListModalError(
                        validationText,
                        activeModal.errorMessage,
                    ),
                    isSubmitting = activeModal.isSubmitting,
                    onNameChange = {
                        onEvent(LiteAppSettingsEvent.UpdateAddBlockListFields(it, activeModal.url))
                    },
                    onUrlChange = {
                        onEvent(LiteAppSettingsEvent.UpdateAddBlockListFields(activeModal.name, it))
                    },
                    onConfirm = { onEvent(LiteAppSettingsEvent.SubmitAddBlockList) },
                    onDismiss = { onEvent(LiteAppSettingsEvent.DismissModal) },
                    backHandlerEnabled = isLive,
                )
            }
            is LiteAppSettingsModal.ConfirmDeleteBlockList -> {
                LiteBoxConfirmModal(
                    title = stringResource(R.string.settings_modal_delete_blocklist_title),
                    message = stringResource(
                        R.string.settings_modal_delete_blocklist_message,
                        activeModal.blockList.name,
                        activeModal.blockList.sourceUrl,
                    ),
                    confirmLabel = stringResource(R.string.settings_delete),
                    onConfirm = { onEvent(LiteAppSettingsEvent.ConfirmDeleteBlockList(activeModal.blockList)) },
                    onDismiss = { onEvent(LiteAppSettingsEvent.DismissModal) },
                    destructive = true,
                    backHandlerEnabled = isLive,
                )
            }
        }
    }
}

@Composable
private fun EditIdentityModal(
    modal: LiteAppSettingsModal.EditIdentity,
    onEvent: (LiteAppSettingsEvent) -> Unit,
    backHandlerEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val focusManager = LocalFocusManager.current
    val dismiss = { onEvent(LiteAppSettingsEvent.DismissModal) }
    val save = { onEvent(LiteAppSettingsEvent.SaveIdentity(modal.name, modal.startUrl)) }
    val fieldState = LiteAppSettingsModalPolicy.resolveEditIdentityFieldState(modal)

    InWindowSettingsModalShell(
        title = stringResource(R.string.settings_modal_edit_identity_title),
        onDismiss = dismiss,
        modifier = modifier,
        backHandlerEnabled = backHandlerEnabled,
        actions = {
            TextButton(
                onClick = dismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(text = stringResource(CoreUiR.string.cancel))
            }
            Button(
                onClick = save,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(text = stringResource(R.string.dialog_save))
            }
        },
    ) {
        OutlinedTextField(
            value = modal.name,
            onValueChange = { onEvent(LiteAppSettingsEvent.UpdateEditIdentityFields(it, modal.startUrl)) },
            label = { Text(text = stringResource(R.string.settings_modal_identity_name_label)) },
            isError = fieldState.isNameError,
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
            keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = modal.startUrl,
            onValueChange = { onEvent(LiteAppSettingsEvent.UpdateEditIdentityFields(modal.name, it)) },
            label = { Text(text = stringResource(R.string.settings_modal_identity_url_label)) },
            isError = fieldState.isUrlError,
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { save() }),
            modifier = Modifier.fillMaxWidth(),
        )
        ValidationErrorText(error = modal.validationError)
    }
}

@Composable
private fun IconActionsModal(
    modal: LiteAppSettingsModal.IconActions,
    onEvent: (LiteAppSettingsEvent) -> Unit,
    backHandlerEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val dismiss = { onEvent(LiteAppSettingsEvent.DismissModal) }
    val uiState = LiteAppSettingsModalPolicy.resolveIconActionsUiState(modal)

    InWindowSettingsModalShell(
        title = stringResource(R.string.settings_modal_icon_title),
        onDismiss = dismiss,
        modifier = modifier,
        backHandlerEnabled = backHandlerEnabled,
        actions = {
            TextButton(
                onClick = dismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(text = stringResource(CoreUiR.string.close))
            }
        },
    ) {
        if (modal.isUpdatingIcon) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        IconActionOptionCard(
            iconRes = CoreUiR.drawable.ic_litebox_image,
            title = stringResource(R.string.settings_modal_icon_pick_device),
            subtitle = stringResource(R.string.settings_modal_icon_pick_device_desc),
            enabled = uiState.actionsEnabled,
            onClick = { onEvent(LiteAppSettingsEvent.RequestPickIconFromDevice) },
        )

        val discoveredUrl = uiState.discoveredFaviconUrl
        if (uiState.showPageFaviconAction && discoveredUrl != null) {
            IconActionOptionCard(
                iconRes = CoreUiR.drawable.ic_litebox_download,
                title = stringResource(R.string.settings_modal_icon_use_page_favicon),
                subtitle = discoveredUrl,
                enabled = uiState.actionsEnabled,
                onClick = { onEvent(LiteAppSettingsEvent.FetchDiscoveredFavicon) },
            )
        }

        if (uiState.showResetMonogramAction) {
            IconActionOptionCard(
                iconRes = CoreUiR.drawable.ic_litebox_refresh,
                title = stringResource(R.string.settings_modal_icon_reset_monogram),
                subtitle = stringResource(R.string.settings_modal_icon_reset_monogram_desc),
                enabled = uiState.actionsEnabled,
                onClick = { onEvent(LiteAppSettingsEvent.ResetIconToMonogram) },
            )
        }
    }
}

@Composable
private fun IconActionOptionCard(
    @DrawableRes iconRes: Int,
    title: String,
    subtitle: String,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .graphicsLayer { alpha = if (enabled) 1f else 0.38f },
        shape = shape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(0.75.dp, MaterialTheme.liteBoxColors.frostedBorder),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(shape)
                .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(22.dp),
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = title,
                    style = MaterialTheme.typography.bodyLarge,
                )
                Text(
                    text = subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun AddTagModal(
    modal: LiteAppSettingsModal.AddTag,
    onEvent: (LiteAppSettingsEvent) -> Unit,
    backHandlerEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val dismiss = { onEvent(LiteAppSettingsEvent.DismissModal) }
    val submit = { onEvent(LiteAppSettingsEvent.CreateAndAssignTag(modal.name)) }

    InWindowSettingsModalShell(
        title = stringResource(R.string.settings_modal_add_tag_title),
        onDismiss = dismiss,
        modifier = modifier,
        backHandlerEnabled = backHandlerEnabled,
        actions = {
            TextButton(
                onClick = dismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(text = stringResource(CoreUiR.string.cancel))
            }
            Button(
                onClick = submit,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(text = stringResource(R.string.settings_add))
            }
        },
    ) {
        OutlinedTextField(
            value = modal.name,
            onValueChange = { onEvent(LiteAppSettingsEvent.UpdateAddTagName(it)) },
            label = { Text(text = stringResource(R.string.settings_modal_add_tag_label)) },
            isError = modal.validationError != null,
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit() }),
            modifier = Modifier.fillMaxWidth(),
        )
        ValidationErrorText(error = modal.validationError)
    }
}

@Composable
private fun EditEndpointModal(
    modal: LiteAppSettingsModal.EditEndpoint,
    settingsState: LiteAppSettingsUiState,
    onEvent: (LiteAppSettingsEvent) -> Unit,
    backHandlerEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val focusManager = LocalFocusManager.current
    val testState = settingsState.endpointTestState
    val uiState = LiteAppSettingsModalPolicy.resolveEditEndpointUiState(modal, testState)
    val meta = uiState.meta
    val roleTitle = stringResource(meta.titleRes)
    val dialogTitle = stringResource(
        if (uiState.isAddMode) {
            R.string.settings_modal_endpoint_add_title
        } else {
            R.string.settings_modal_endpoint_edit_title
        },
        roleTitle,
    )
    val dismiss = { onEvent(LiteAppSettingsEvent.DismissModal) }
    val save = {
        onEvent(
            LiteAppSettingsEvent.SaveEndpoint(
                role = modal.role,
                editingId = modal.editingId,
                name = modal.name,
                url = modal.url,
                selector = modal.selector,
            ),
        )
    }

    InWindowSettingsModalShell(
        title = dialogTitle,
        onDismiss = dismiss,
        modifier = modifier,
        backHandlerEnabled = backHandlerEnabled,
        actions = {
            TextButton(
                onClick = dismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(text = stringResource(CoreUiR.string.cancel))
            }
            if (meta.supportsTest) {
                OutlinedButton(
                    onClick = {
                        onEvent(LiteAppSettingsEvent.TestEndpoint(modal.role, modal.url, modal.selector))
                    },
                    enabled = uiState.canRunTest,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(
                        painter = painterResource(CoreUiR.drawable.ic_litebox_play_test),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(
                            if (testState.isTesting) R.string.settings_testing else R.string.settings_test,
                        ),
                    )
                }
            }
            Button(
                onClick = save,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(text = stringResource(R.string.dialog_save))
            }
        },
    ) {
        OutlinedTextField(
            value = modal.name,
            onValueChange = { onEvent(LiteAppSettingsEvent.UpdateEditEndpointFields(it, modal.url, modal.selector)) },
            label = { Text(text = stringResource(R.string.settings_modal_endpoint_name_label)) },
            isError = uiState.isNameError,
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
            keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = modal.url,
            onValueChange = { onEvent(LiteAppSettingsEvent.UpdateEditEndpointFields(modal.name, it, modal.selector)) },
            label = { Text(text = stringResource(R.string.settings_modal_endpoint_url_label)) },
            placeholder = { Text(text = stringResource(meta.urlHintRes)) },
            isError = uiState.isUrlError,
            singleLine = true,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Uri,
                imeAction = uiState.urlImeAction,
            ),
            keyboardActions = KeyboardActions(
                onNext = { focusManager.moveFocus(FocusDirection.Down) },
                onDone = { save() },
            ),
            modifier = Modifier.fillMaxWidth(),
        )
        if (uiState.showPlaceholderGuide) {
            Text(
                text = stringResource(
                    R.string.settings_endpoints_placeholder_guide,
                    meta.placeholderTokens.joinToString(", "),
                ),
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (meta.supportsSelector) {
            OutlinedTextField(
                value = modal.selector,
                onValueChange = { onEvent(LiteAppSettingsEvent.UpdateEditEndpointFields(modal.name, modal.url, it)) },
                label = { Text(text = stringResource(R.string.settings_modal_endpoint_selector_label)) },
                isError = uiState.isSelectorError,
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { save() }),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        ValidationErrorText(error = modal.validationError)
        if (uiState.showTestResult) {
            EndpointTestResultCard(
                testState = testState,
                onClear = { onEvent(LiteAppSettingsEvent.ClearEndpointTest) },
            )
        }
    }
}

@Composable
private fun ValidationErrorText(error: SettingsValidationError?) {
    if (error == null) return
    Text(
        text = stringResource(SettingsUiPolicy.validationErrorMessageRes(error)),
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.error,
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    )
}
