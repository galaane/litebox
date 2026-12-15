package ai.id.vasperalabs.litebox.feature.admin.ui.modals

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import ai.id.vasperalabs.litebox.core.ui.components.LiteBoxConfirmModal
import ai.id.vasperalabs.litebox.core.ui.components.LiteBoxInsetDivider
import ai.id.vasperalabs.litebox.core.ui.sandbox.SandboxBadge
import ai.id.vasperalabs.litebox.feature.admin.R
import ai.id.vasperalabs.litebox.feature.admin.ui.AdminModalFrame
import ai.id.vasperalabs.litebox.feature.admin.ui.AdminModalPolicy
import ai.id.vasperalabs.litebox.feature.admin.ui.UserScriptCompatibilityBadge
import ai.id.vasperalabs.litebox.feature.admin.ui.runAtLabelRes
import ai.id.vasperalabs.litebox.feature.admin.userscripts.TextFileEditorEvent
import ai.id.vasperalabs.litebox.feature.admin.userscripts.TextFileEditorModal
import ai.id.vasperalabs.litebox.feature.admin.userscripts.UserScriptLibraryEvent
import ai.id.vasperalabs.litebox.feature.admin.userscripts.UserScriptLibraryModal
import ai.id.vasperalabs.litebox.feature.admin.userscripts.UserScriptLibraryUiState
import ai.id.vasperalabs.litebox.feature.admin.userscripts.UserScriptsSettingsEvent
import ai.id.vasperalabs.litebox.feature.admin.userscripts.UserScriptsSettingsModal
import ai.id.vasperalabs.litebox.feature.admin.userscripts.UserScriptsUiState

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun UserScriptsSettingsModalContent(
    modal: UserScriptsSettingsModal,
    userScriptsState: UserScriptsUiState,
    onEvent: (UserScriptsSettingsEvent) -> Unit,
    backHandlerEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val dismiss = { onEvent(UserScriptsSettingsEvent.DismissModal) }
    val behavior = AdminModalPolicy.describeUserScriptsSettingsModal(
        modal = modal,
        userScriptsState = userScriptsState,
    )

    when (modal) {
        is UserScriptsSettingsModal.CreateScript -> {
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
                        onClick = { onEvent(UserScriptsSettingsEvent.ConfirmCreateScript) },
                        enabled = behavior.primaryActionEnabled,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(text = stringResource(R.string.admin_action_create))
                    }
                },
            ) {
                OutlinedTextField(
                    value = modal.nameDraft,
                    onValueChange = { onEvent(UserScriptsSettingsEvent.UpdateCreateScriptDraft(name = it)) },
                    enabled = behavior.inputsEnabled,
                    label = { Text(text = stringResource(R.string.admin_modal_create_script_name_label)) },
                    placeholder = { Text(text = stringResource(R.string.admin_modal_create_script_name_placeholder)) },
                    singleLine = true,
                    isError = modal.error != null,
                    keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                    modifier = Modifier.fillMaxWidth(),
                )
                OutlinedTextField(
                    value = modal.matchDraft,
                    onValueChange = { onEvent(UserScriptsSettingsEvent.UpdateCreateScriptDraft(matchPattern = it)) },
                    enabled = behavior.inputsEnabled,
                    label = { Text(text = stringResource(R.string.admin_modal_create_script_match_label)) },
                    placeholder = { Text(text = stringResource(R.string.admin_modal_create_script_match_placeholder)) },
                    singleLine = true,
                    isError = modal.error != null,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        autoCorrectEnabled = false,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            if (behavior.primaryActionEnabled) {
                                onEvent(UserScriptsSettingsEvent.ConfirmCreateScript)
                            }
                        },
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                ModalCheckboxRow(
                    title = stringResource(R.string.admin_modal_create_script_open_editor),
                    checked = modal.openEditorAfterCreate,
                    enabled = behavior.inputsEnabled,
                    onCheckedChange = {
                        onEvent(UserScriptsSettingsEvent.UpdateCreateScriptDraft(openEditorAfterCreate = it))
                    },
                )
                if (behavior.isBusy) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                ModalErrorText(error = modal.error)
            }
        }

        is UserScriptsSettingsModal.ManageLiteAppAssignments -> {
            val isCompatible = AdminModalPolicy.resolveManageAssignmentsCompatible(modal, userScriptsState)
            AdminModalFrame(
                title = stringResource(requireNotNull(behavior.titleRes), modal.displayName),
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
                        onClick = { onEvent(UserScriptsSettingsEvent.SaveAssignments) },
                        enabled = behavior.primaryActionEnabled,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(text = stringResource(R.string.admin_action_save))
                    }
                },
            ) {
                if (!isCompatible) {
                    ModalStatusBanner(
                        text = stringResource(R.string.admin_modal_assign_scripts_incompatible),
                        isError = true,
                        isLiveRegion = true,
                    )
                }
                if (userScriptsState.allLiteApps.isEmpty()) {
                    Text(
                        text = stringResource(R.string.admin_modal_assign_scripts_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    userScriptsState.allLiteApps.forEachIndexed { index, app ->
                        if (index > 0) LiteBoxInsetDivider(hasLeadingIcon = false)
                        ModalCheckboxRow(
                            title = app.name,
                            checked = app.key in modal.selectedKeys,
                            enabled = behavior.inputsEnabled,
                            onCheckedChange = {
                                onEvent(UserScriptsSettingsEvent.ToggleAssignmentTarget(app.key))
                            },
                            trailingContent = {
                                SandboxBadge(sandbox = app.sandbox, customLabel = null)
                            },
                        )
                    }
                }
                if (behavior.isBusy) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        }

        is UserScriptsSettingsModal.ConfirmDeleteScript -> {
            val message = if (behavior.usesPluralMessage) {
                pluralStringResource(
                    R.plurals.admin_userscript_delete_attached_apps,
                    modal.attachedCount,
                    modal.displayName,
                    modal.fileName,
                    modal.attachedCount,
                )
            } else {
                stringResource(R.string.admin_modal_delete_script_message, modal.displayName, modal.fileName)
            }
            LiteBoxConfirmModal(
                title = stringResource(requireNotNull(behavior.titleRes)),
                message = message,
                confirmLabel = stringResource(R.string.admin_action_delete),
                onConfirm = { onEvent(UserScriptsSettingsEvent.ConfirmDeleteScript) },
                onDismiss = dismiss,
                modifier = modifier,
                cancelLabel = stringResource(R.string.admin_action_cancel),
                destructive = behavior.destructive,
                backHandlerEnabled = backHandlerEnabled,
            )
        }

        is UserScriptsSettingsModal.InstallFromUrl -> {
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
                        onClick = { onEvent(UserScriptsSettingsEvent.ConfirmFetchInstallFromUrl) },
                        enabled = behavior.primaryActionEnabled,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(text = stringResource(R.string.admin_action_fetch))
                    }
                },
            ) {
                OutlinedTextField(
                    value = modal.urlDraft,
                    onValueChange = { onEvent(UserScriptsSettingsEvent.UpdateInstallUrlDraft(it)) },
                    enabled = behavior.inputsEnabled,
                    label = { Text(text = stringResource(R.string.admin_modal_install_url_label)) },
                    placeholder = { Text(text = stringResource(R.string.admin_modal_install_url_placeholder)) },
                    singleLine = true,
                    isError = modal.error != null,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        autoCorrectEnabled = false,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            if (behavior.primaryActionEnabled) {
                                onEvent(UserScriptsSettingsEvent.ConfirmFetchInstallFromUrl)
                            }
                        },
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = stringResource(R.string.admin_modal_install_url_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (behavior.isBusy) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                ModalErrorText(error = modal.error)
            }
        }

        is UserScriptsSettingsModal.ReviewExternalScript -> {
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
                        onClick = { onEvent(UserScriptsSettingsEvent.ConfirmReviewInstall) },
                        enabled = behavior.primaryActionEnabled,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(text = stringResource(R.string.admin_action_install))
                    }
                },
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = modal.parsedDisplayName,
                        style = MaterialTheme.typography.titleMedium,
                    )
                    if (!modal.parsedVersion.isNullOrBlank()) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHighest,
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        ) {
                            Text(
                                text = stringResource(R.string.admin_userscripts_version_prefix, modal.parsedVersion),
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            )
                        }
                    }
                    UserScriptCompatibilityBadge(isCompatible = modal.isCompatible)
                }

                if (!modal.suggestedFileName.isNullOrBlank()) {
                    Text(
                        text = stringResource(R.string.admin_modal_review_filename, modal.suggestedFileName),
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                Text(
                    text = stringResource(runAtLabelRes(modal.runAt)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                if (!modal.isCompatible) {
                    ModalStatusBanner(
                        text = modal.error?.takeIf { it.isNotBlank() }
                            ?: stringResource(R.string.admin_userscripts_incompatible_note),
                        isError = true,
                        isLiveRegion = true,
                    )
                }

                Text(
                    text = stringResource(R.string.admin_modal_review_matches_heading),
                    style = MaterialTheme.typography.labelLarge,
                )
                Text(
                    text = if (modal.matchPatterns.isEmpty()) {
                        stringResource(R.string.admin_userscripts_no_matches)
                    } else {
                        modal.matchPatterns.joinToString("\n")
                    },
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Text(
                    text = stringResource(R.string.admin_modal_review_source_heading),
                    style = MaterialTheme.typography.labelLarge,
                )
                ScriptSourcePreviewBox(rawSource = modal.rawSource)

                if (modal.isCompatible && modal.attachTargets.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.admin_modal_review_attach_heading),
                        style = MaterialTheme.typography.labelLarge,
                    )
                    modal.attachTargets.forEachIndexed { index, app ->
                        if (index > 0) LiteBoxInsetDivider(hasLeadingIcon = false)
                        ModalCheckboxRow(
                            title = app.name,
                            checked = app.key in modal.selectedAttachKeys,
                            enabled = behavior.inputsEnabled,
                            onCheckedChange = {
                                onEvent(UserScriptsSettingsEvent.ToggleExternalReviewTarget(app.key))
                            },
                            trailingContent = {
                                SandboxBadge(sandbox = app.sandbox, customLabel = null)
                            },
                        )
                    }
                }

                if (behavior.isBusy) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                if (modal.isCompatible) {
                    ModalErrorText(error = modal.error)
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun UserScriptLibraryModalContent(
    modal: UserScriptLibraryModal,
    userScriptLibraryState: UserScriptLibraryUiState,
    onEvent: (UserScriptLibraryEvent) -> Unit,
    backHandlerEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val dismiss = { onEvent(UserScriptLibraryEvent.DismissModal) }
    val behavior = AdminModalPolicy.describeUserScriptLibraryModal(
        modal = modal,
        userScriptLibraryState = userScriptLibraryState,
    )

    when (modal) {
        is UserScriptLibraryModal.PreviewLibraryScript -> {
            val isInstalled = AdminModalPolicy.resolvePreviewLibraryScriptInstalled(
                modal = modal,
                userScriptLibraryState = userScriptLibraryState,
            )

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
                        onClick = { onEvent(UserScriptLibraryEvent.ConfirmInstallLibraryScript) },
                        enabled = behavior.primaryActionEnabled,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(
                            text = stringResource(
                                if (isInstalled) {
                                    R.string.admin_action_reinstall
                                } else {
                                    R.string.admin_action_install
                                },
                            ),
                        )
                    }
                },
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = modal.item.name,
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.secondaryContainer,
                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                    ) {
                        Text(
                            text = modal.item.category,
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHighest,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    ) {
                        Text(
                            text = stringResource(R.string.admin_userscripts_version_prefix, modal.item.version),
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                    UserScriptCompatibilityBadge(isCompatible = modal.isCompatible)
                }

                Text(
                    text = modal.item.fileName,
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!modal.item.author.isNullOrBlank()) {
                    Text(
                        text = stringResource(R.string.admin_userscripts_library_author, modal.item.author.orEmpty()),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Text(
                    text = modal.item.matchSummary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (modal.item.description.isNotBlank()) {
                    Text(
                        text = modal.item.description,
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }

                if (isInstalled) {
                    ModalStatusBanner(
                        text = stringResource(R.string.admin_modal_preview_reinstall_note),
                        isError = false,
                    )
                }
                if (!modal.isCompatible) {
                    ModalStatusBanner(
                        text = modal.error?.takeIf { it.isNotBlank() }
                            ?: stringResource(R.string.admin_userscripts_incompatible_note),
                        isError = true,
                        isLiveRegion = true,
                    )
                }

                Text(
                    text = stringResource(R.string.admin_modal_review_source_heading),
                    style = MaterialTheme.typography.labelLarge,
                )
                ScriptSourcePreviewBox(rawSource = modal.rawSource)

                if (behavior.isBusy) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                if (modal.isCompatible) {
                    ModalErrorText(error = modal.error)
                }
            }
        }

        is UserScriptLibraryModal.CustomUserScriptCatalogUrl -> {
            CustomCatalogUrlModal(
                title = stringResource(requireNotNull(behavior.titleRes)),
                label = stringResource(R.string.admin_modal_custom_scripts_catalog_label),
                placeholder = stringResource(R.string.admin_modal_custom_scripts_catalog_placeholder),
                draftUrl = modal.draftUrl,
                error = modal.error,
                isSubmitting = behavior.isBusy,
                onDraftChange = { onEvent(UserScriptLibraryEvent.UpdateCustomCatalogUrlDraft(it)) },
                onUseBundled = { onEvent(UserScriptLibraryEvent.ResetCustomCatalogUrl) },
                onSave = { onEvent(UserScriptLibraryEvent.SaveCustomCatalogUrl) },
                onDismiss = dismiss,
                backHandlerEnabled = backHandlerEnabled,
                modifier = modifier,
            )
        }
    }
}

@Composable
internal fun TextFileEditorModalContent(
    modal: TextFileEditorModal,
    onEvent: (TextFileEditorEvent) -> Unit,
    backHandlerEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val behavior = AdminModalPolicy.describeTextFileEditorModal(modal)
    when (modal) {
        is TextFileEditorModal.ConfirmDiscardEditorChanges -> {
            LiteBoxConfirmModal(
                title = stringResource(requireNotNull(behavior.titleRes)),
                message = stringResource(R.string.admin_modal_discard_editor_message, modal.fileName),
                confirmLabel = stringResource(R.string.admin_action_discard),
                onConfirm = { onEvent(TextFileEditorEvent.ConfirmDiscardEditor) },
                onDismiss = { onEvent(TextFileEditorEvent.DismissModal) },
                modifier = modifier,
                cancelLabel = stringResource(R.string.admin_action_cancel),
                destructive = behavior.destructive,
                backHandlerEnabled = backHandlerEnabled,
            )
        }
    }
}
