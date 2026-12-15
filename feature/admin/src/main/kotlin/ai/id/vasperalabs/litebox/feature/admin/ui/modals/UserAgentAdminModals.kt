package ai.id.vasperalabs.litebox.feature.admin.ui.modals

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ai.id.vasperalabs.litebox.core.model.CoreWebViewSettings
import ai.id.vasperalabs.litebox.core.ui.components.EditUserAgentPresetModal
import ai.id.vasperalabs.litebox.core.ui.components.LiteBoxConfirmModal
import ai.id.vasperalabs.litebox.feature.admin.R
import ai.id.vasperalabs.litebox.feature.admin.ui.AdminModalFrame
import ai.id.vasperalabs.litebox.feature.admin.ui.AdminModalPolicy
import ai.id.vasperalabs.litebox.feature.admin.useragent.UserAgentAdminEvent
import ai.id.vasperalabs.litebox.feature.admin.useragent.UserAgentAdminModal
import ai.id.vasperalabs.litebox.feature.admin.useragent.UserAgentAdminUiState

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun UserAgentAdminModalContent(
    modal: UserAgentAdminModal,
    userAgentState: UserAgentAdminUiState,
    onEvent: (UserAgentAdminEvent) -> Unit,
    backHandlerEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val dismiss = { onEvent(UserAgentAdminEvent.DismissModal) }
    val behavior = AdminModalPolicy.describeUserAgentAdminModal(modal)

    when (modal) {
        is UserAgentAdminModal.EditDomainRule -> {
            AdminModalFrame(
                title = stringResource(requireNotNull(behavior.titleRes)),
                onDismiss = dismiss,
                modifier = modifier,
                backHandlerEnabled = backHandlerEnabled,
                actions = {
                    TextButton(
                        onClick = dismiss,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(text = stringResource(R.string.admin_action_cancel))
                    }
                    Button(
                        onClick = { onEvent(UserAgentAdminEvent.SubmitDomainRule) },
                        enabled = behavior.primaryActionEnabled,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(text = stringResource(R.string.admin_action_save))
                    }
                },
            ) {
                OutlinedTextField(
                    value = modal.hostPattern,
                    onValueChange = {
                        onEvent(UserAgentAdminEvent.UpdateDomainRuleFields(it, modal.userAgent, modal.enabled))
                    },
                    enabled = behavior.inputsEnabled,
                    label = { Text(text = stringResource(R.string.admin_modal_ua_rule_host_label)) },
                    placeholder = { Text(text = stringResource(R.string.admin_modal_ua_rule_host_placeholder)) },
                    singleLine = true,
                    isError = modal.error != null,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        autoCorrectEnabled = false,
                        imeAction = ImeAction.Next,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = stringResource(R.string.admin_modal_ua_rule_host_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                OutlinedTextField(
                    value = modal.userAgent,
                    onValueChange = {
                        onEvent(UserAgentAdminEvent.UpdateDomainRuleFields(modal.hostPattern, it, modal.enabled))
                    },
                    enabled = behavior.inputsEnabled,
                    label = { Text(text = stringResource(R.string.admin_modal_ua_rule_ua_label)) },
                    placeholder = { Text(text = stringResource(R.string.admin_modal_ua_rule_ua_placeholder)) },
                    minLines = 2,
                    maxLines = 4,
                    isError = modal.error != null,
                    keyboardOptions = KeyboardOptions(
                        autoCorrectEnabled = false,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = { if (behavior.primaryActionEnabled) onEvent(UserAgentAdminEvent.SubmitDomainRule) },
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = stringResource(R.string.admin_modal_ua_rule_quick_picks),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    val quickOptions = buildList {
                        add(stringResource(R.string.admin_ua_mobile_default) to CoreWebViewSettings.USER_AGENT_MOBILE)
                        add(stringResource(R.string.admin_ua_desktop_mode) to CoreWebViewSettings.USER_AGENT_DESKTOP)
                        userAgentState.presets.forEach { preset ->
                            add(preset.title to preset.userAgent)
                        }
                    }
                    quickOptions.forEach { (label, uaValue) ->
                        FilterChip(
                            selected = modal.userAgent == uaValue,
                            enabled = behavior.inputsEnabled,
                            onClick = {
                                onEvent(
                                    UserAgentAdminEvent.UpdateDomainRuleFields(
                                        hostPattern = modal.hostPattern,
                                        userAgent = uaValue,
                                        enabled = modal.enabled,
                                    ),
                                )
                            },
                            label = {
                                Text(
                                    text = label,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            modifier = Modifier.heightIn(min = 48.dp),
                        )
                    }
                }
                ModalCheckboxRow(
                    title = stringResource(R.string.admin_modal_ua_rule_enabled),
                    checked = modal.enabled,
                    enabled = behavior.inputsEnabled,
                    onCheckedChange = {
                        onEvent(UserAgentAdminEvent.UpdateDomainRuleFields(modal.hostPattern, modal.userAgent, it))
                    },
                )
                if (behavior.isBusy) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                ModalErrorText(error = modal.error)
            }
        }

        is UserAgentAdminModal.ConfirmDeleteDomainRule -> {
            LiteBoxConfirmModal(
                title = stringResource(requireNotNull(behavior.titleRes)),
                message = stringResource(R.string.admin_modal_ua_rule_delete_message, modal.rule.hostPattern),
                confirmLabel = stringResource(R.string.admin_action_delete),
                onConfirm = { onEvent(UserAgentAdminEvent.ConfirmDeleteDomainRule(modal.rule)) },
                onDismiss = dismiss,
                modifier = modifier,
                cancelLabel = stringResource(R.string.admin_action_cancel),
                destructive = behavior.destructive,
                backHandlerEnabled = backHandlerEnabled,
            )
        }

        is UserAgentAdminModal.CustomCatalogUrl -> {
            CustomCatalogUrlModal(
                title = stringResource(requireNotNull(behavior.titleRes)),
                label = stringResource(R.string.admin_modal_ua_catalog_label),
                placeholder = stringResource(R.string.admin_modal_ua_catalog_placeholder),
                draftUrl = modal.draftUrl,
                error = modal.error,
                isSubmitting = behavior.isBusy,
                onDraftChange = { onEvent(UserAgentAdminEvent.UpdateCustomCatalogUrlDraft(it)) },
                onUseBundled = { onEvent(UserAgentAdminEvent.ResetCustomCatalogToBundled) },
                onSave = { onEvent(UserAgentAdminEvent.SubmitCustomCatalogUrl) },
                onDismiss = dismiss,
                backHandlerEnabled = backHandlerEnabled,
                modifier = modifier,
            )
        }

        is UserAgentAdminModal.EditUserAgentPreset -> {
            EditUserAgentPresetModal(
                title = stringResource(requireNotNull(behavior.titleRes)),
                presetTitle = modal.title,
                userAgent = modal.userAgent,
                titleLabel = stringResource(R.string.admin_modal_ua_preset_title_label),
                userAgentLabel = stringResource(R.string.admin_modal_ua_preset_value_label),
                onPresetTitleChange = {
                    onEvent(UserAgentAdminEvent.UpdateUserAgentPresetFields(it, modal.userAgent))
                },
                onUserAgentChange = {
                    onEvent(UserAgentAdminEvent.UpdateUserAgentPresetFields(modal.title, it))
                },
                onSave = { onEvent(UserAgentAdminEvent.SubmitUserAgentPreset) },
                onDismiss = dismiss,
                modifier = modifier,
                titlePlaceholder = stringResource(R.string.admin_modal_ua_preset_title_placeholder),
                userAgentPlaceholder = stringResource(R.string.admin_modal_ua_preset_value_placeholder),
                editNote = if (modal.editingId != null) {
                    stringResource(R.string.admin_modal_ua_preset_edit_note)
                } else {
                    null
                },
                errorMessage = modal.error,
                cancelLabel = stringResource(R.string.admin_action_cancel),
                saveLabel = stringResource(R.string.admin_action_save),
                backHandlerEnabled = backHandlerEnabled,
            )
        }

        is UserAgentAdminModal.ConfirmDeleteUserAgentPreset -> {
            val message = if (behavior.usesPluralMessage) {
                pluralStringResource(
                    R.plurals.admin_modal_ua_preset_delete_message_affected,
                    modal.affectedLiteAppCount,
                    modal.preset.title,
                    modal.affectedLiteAppCount,
                )
            } else {
                stringResource(R.string.admin_modal_ua_preset_delete_message, modal.preset.title)
            }
            LiteBoxConfirmModal(
                title = stringResource(requireNotNull(behavior.titleRes)),
                message = message,
                confirmLabel = stringResource(R.string.admin_action_delete),
                onConfirm = { onEvent(UserAgentAdminEvent.ConfirmDeleteUserAgentPreset(modal.preset)) },
                onDismiss = dismiss,
                modifier = modifier,
                cancelLabel = stringResource(R.string.admin_action_cancel),
                destructive = behavior.destructive,
                backHandlerEnabled = backHandlerEnabled,
            )
        }
    }
}
