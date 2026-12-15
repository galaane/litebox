package ai.id.vasperalabs.litebox.feature.admin.ui.modals

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ai.id.vasperalabs.litebox.core.ui.components.LiteBoxInsetDivider
import ai.id.vasperalabs.litebox.core.ui.sandbox.SandboxBadge
import ai.id.vasperalabs.litebox.core.ui.theme.liteBoxColors
import ai.id.vasperalabs.litebox.feature.admin.R
import ai.id.vasperalabs.litebox.feature.admin.backup.BackupRestoreEvent
import ai.id.vasperalabs.litebox.feature.admin.backup.BackupRestoreModal
import ai.id.vasperalabs.litebox.feature.admin.backup.RestoreConflictPolicy
import ai.id.vasperalabs.litebox.feature.admin.ui.AdminGroupCard
import ai.id.vasperalabs.litebox.feature.admin.ui.AdminModalFrame
import ai.id.vasperalabs.litebox.feature.admin.ui.AdminModalPolicy
import ai.id.vasperalabs.litebox.feature.admin.ui.AdminRadioOptionRow
import ai.id.vasperalabs.litebox.feature.admin.ui.AdminSwitchRow
import ai.id.vasperalabs.litebox.core.ui.R as CoreUiR

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun BackupRestoreModalContent(
    modal: BackupRestoreModal,
    onEvent: (BackupRestoreEvent) -> Unit,
    backHandlerEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val dismiss = { onEvent(BackupRestoreEvent.DismissModal) }
    val behavior = AdminModalPolicy.describeBackupRestoreModal(modal)

    when (modal) {
        is BackupRestoreModal.ExportOptions -> {
            val isSingle = modal.targetKey != null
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
                        onClick = { onEvent(BackupRestoreEvent.ConfirmExportOptions) },
                        enabled = behavior.primaryActionEnabled,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(text = stringResource(R.string.admin_action_export))
                    }
                },
            ) {
                val summaryText = if (isSingle) {
                    stringResource(R.string.admin_modal_export_single_summary, modal.targetName.orEmpty())
                } else {
                    pluralStringResource(
                        R.plurals.admin_backup_export_batch_summary,
                        modal.totalCount,
                        modal.totalCount,
                    )
                }
                Text(
                    text = summaryText,
                    style = MaterialTheme.typography.bodyMedium,
                )

                AdminGroupCard {
                    AdminSwitchRow(
                        title = stringResource(R.string.admin_modal_export_encrypt_toggle),
                        subtitle = stringResource(R.string.admin_modal_export_encrypt_desc),
                        iconRes = CoreUiR.drawable.ic_litebox_lock,
                        checked = modal.encryptWithPassphrase,
                        onCheckedChange = { onEvent(BackupRestoreEvent.ToggleEncryptExport(it)) },
                    )
                }

                if (modal.encryptWithPassphrase) {
                    PassphraseField(
                        value = modal.passphraseDraft,
                        label = stringResource(R.string.admin_modal_export_passphrase_label),
                        isError = modal.error != null,
                        enabled = true,
                        imeAction = ImeAction.Next,
                        onValueChange = { onEvent(BackupRestoreEvent.UpdateExportPassphrase(it)) },
                    )
                    PassphraseField(
                        value = modal.confirmPassphraseDraft,
                        label = stringResource(R.string.admin_modal_export_confirm_passphrase_label),
                        isError = modal.error != null,
                        enabled = true,
                        imeAction = ImeAction.Done,
                        onDone = {
                            if (behavior.primaryActionEnabled) {
                                onEvent(BackupRestoreEvent.ConfirmExportOptions)
                            }
                        },
                        onValueChange = { onEvent(BackupRestoreEvent.UpdateExportConfirmPassphrase(it)) },
                    )
                }

                ModalErrorText(error = modal.error)
            }
        }

        is BackupRestoreModal.RestorePassphrasePrompt -> {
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
                    OutlinedButton(
                        onClick = { onEvent(BackupRestoreEvent.SkipEncryptedAndContinue) },
                        enabled = behavior.primaryActionEnabled,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(text = stringResource(R.string.admin_modal_restore_skip_encrypted))
                    }
                    Button(
                        onClick = { onEvent(BackupRestoreEvent.SubmitRestorePassphrase) },
                        enabled = behavior.primaryActionEnabled,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(text = stringResource(R.string.admin_action_unlock))
                    }
                },
            ) {
                Text(
                    text = pluralStringResource(
                        R.plurals.admin_restore_locked_archives_count,
                        modal.lockedCount,
                        modal.lockedCount,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
                if (modal.decodedSoFarCount > 0) {
                    Text(
                        text = pluralStringResource(
                            R.plurals.admin_restore_decoded_so_far_count,
                            modal.decodedSoFarCount,
                            modal.decodedSoFarCount,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                PassphraseField(
                    value = modal.passphraseDraft,
                    label = stringResource(R.string.admin_modal_restore_passphrase_label),
                    isError = modal.error != null,
                    enabled = behavior.inputsEnabled,
                    imeAction = ImeAction.Done,
                    onDone = {
                        if (behavior.primaryActionEnabled) {
                            onEvent(BackupRestoreEvent.SubmitRestorePassphrase)
                        }
                    },
                    onValueChange = { onEvent(BackupRestoreEvent.UpdateRestorePassphrase(it)) },
                )

                if (behavior.isBusy) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                ModalErrorText(error = modal.error)
            }
        }

        is BackupRestoreModal.RestorePreview -> {
            val previewSummary = remember(modal.items) {
                AdminModalPolicy.resolveRestorePreviewSummary(modal)
            }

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
                        onClick = { onEvent(BackupRestoreEvent.ConfirmApplyRestore) },
                        enabled = behavior.primaryActionEnabled,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(text = stringResource(R.string.admin_action_restore))
                    }
                },
            ) {
                Text(
                    text = pluralStringResource(
                        R.plurals.admin_restore_preview_ready_count,
                        modal.items.size,
                        modal.items.size,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )

                if (previewSummary.conflictCount > 0) {
                    Text(
                        text = pluralStringResource(
                            R.plurals.admin_restore_conflicts_count,
                            previewSummary.conflictCount,
                            previewSummary.conflictCount,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                    )
                }

                if (modal.skippedFileNames.isNotEmpty()) {
                    ModalStatusBanner(
                        text = stringResource(
                            R.string.admin_modal_restore_skipped_files,
                            modal.skippedFileNames.joinToString(", "),
                        ),
                        isError = true,
                    )
                }

                if (previewSummary.allMissingScripts.isNotEmpty()) {
                    ModalStatusBanner(
                        text = stringResource(
                            R.string.admin_modal_restore_missing_scripts_warning,
                            previewSummary.allMissingScripts.joinToString(", "),
                        ),
                        isError = true,
                    )
                }

                Text(
                    text = stringResource(R.string.admin_modal_restore_policy_heading),
                    style = MaterialTheme.typography.labelLarge,
                )
                AdminGroupCard {
                    Column(modifier = Modifier.selectableGroup()) {
                        RestoreConflictPolicy.entries.forEachIndexed { index, policy ->
                            if (index > 0) LiteBoxInsetDivider(hasLeadingIcon = true)
                            val (titleRes, descRes) = AdminModalPolicy.restoreConflictPolicyStringRes(policy)
                            AdminRadioOptionRow(
                                title = stringResource(titleRes),
                                subtitle = stringResource(descRes),
                                selected = modal.conflictPolicy == policy,
                                enabled = behavior.inputsEnabled,
                                onClick = { onEvent(BackupRestoreEvent.SelectConflictPolicy(policy)) },
                            )
                        }
                    }
                }

                modal.items.forEach { candidate ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(0.75.dp, MaterialTheme.liteBoxColors.frostedBorder),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                Text(
                                    text = candidate.name,
                                    style = MaterialTheme.typography.titleSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                SandboxBadge(
                                    sandboxId = candidate.sandboxId,
                                    customProfile = candidate.customProfile,
                                    customLabel = null,
                                    compact = true,
                                )
                                if (candidate.conflictsWithExisting) {
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = MaterialTheme.colorScheme.errorContainer,
                                        contentColor = MaterialTheme.colorScheme.onErrorContainer,
                                    ) {
                                        Text(
                                            text = stringResource(R.string.admin_modal_restore_conflict_badge),
                                            style = MaterialTheme.typography.labelSmall,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                        )
                                    }
                                }
                                if (candidate.hasIcon) {
                                    Surface(
                                        shape = RoundedCornerShape(8.dp),
                                        color = MaterialTheme.colorScheme.secondaryContainer,
                                        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                                    ) {
                                        Text(
                                            text = stringResource(R.string.admin_modal_restore_has_icon_badge),
                                            style = MaterialTheme.typography.labelSmall,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                        )
                                    }
                                }
                            }
                            Text(
                                text = candidate.startUrl,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = stringResource(
                                    R.string.admin_modal_restore_source_file,
                                    candidate.sourceFileName,
                                ),
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (candidate.missingUserScripts.isNotEmpty()) {
                                Text(
                                    text = stringResource(
                                        R.string.admin_modal_restore_missing_scripts_warning,
                                        candidate.missingUserScripts.joinToString(", "),
                                    ),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                        }
                    }
                }

                if (behavior.isBusy) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }
        }

        is BackupRestoreModal.BackupResultSummary -> {
            val hasFailures = modal.failedNames.isNotEmpty()
            val primaryCountText = pluralStringResource(
                if (modal.isRestore) {
                    R.plurals.admin_backup_summary_restored_count
                } else {
                    R.plurals.admin_backup_summary_exported_count
                },
                modal.succeededCount,
                modal.succeededCount,
            )
            val statusMessage = if (modal.skippedCount > 0) {
                "$primaryCountText ${
                    pluralStringResource(
                        R.plurals.admin_backup_summary_skipped_count,
                        modal.skippedCount,
                        modal.skippedCount,
                    )
                }"
            } else {
                primaryCountText
            }

            AdminModalFrame(
                title = stringResource(requireNotNull(behavior.titleRes)),
                onDismiss = dismiss,
                modifier = modifier,
                backHandlerEnabled = backHandlerEnabled,
                actions = {
                    Button(
                        onClick = dismiss,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(text = stringResource(R.string.admin_action_close))
                    }
                },
            ) {
                ModalStatusBanner(
                    text = statusMessage,
                    isError = AdminModalPolicy.isBackupSummaryError(modal),
                    isLiveRegion = true,
                )

                if (hasFailures) {
                    Text(
                        text = stringResource(R.string.admin_modal_summary_failed_heading),
                        style = MaterialTheme.typography.labelLarge,
                    )
                    ModalStatusBanner(
                        text = modal.failedNames.joinToString("\n"),
                        isError = true,
                    )
                }

                if (modal.missingUserScripts.isNotEmpty()) {
                    Text(
                        text = stringResource(R.string.admin_modal_summary_missing_scripts_heading),
                        style = MaterialTheme.typography.labelLarge,
                    )
                    Text(
                        text = stringResource(R.string.admin_modal_summary_missing_scripts_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    ModalStatusBanner(
                        text = modal.missingUserScripts.joinToString("\n"),
                        isError = true,
                    )
                }
            }
        }
    }
}
