package com.galaane.litebox.feature.admin.ui.modals

import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.galaane.litebox.core.ui.components.LiteBoxConfirmModal
import com.galaane.litebox.core.ui.sandbox.SandboxBadge
import com.galaane.litebox.core.ui.sandbox.SandboxPickerSheet
import com.galaane.litebox.feature.admin.R
import com.galaane.litebox.feature.admin.home.AdminHomeEvent
import com.galaane.litebox.feature.admin.home.AdminHomeModal
import com.galaane.litebox.feature.admin.home.AdminHomeUiState
import com.galaane.litebox.feature.admin.ui.AdminModalFrame
import com.galaane.litebox.feature.admin.ui.AdminModalPolicy
import com.galaane.litebox.core.ui.R as CoreUiR

@Composable
internal fun HomeModalContent(
    modal: AdminHomeModal,
    homeState: AdminHomeUiState,
    onEvent: (AdminHomeEvent) -> Unit,
    onExportLiteApp: (key: String, name: String) -> Unit,
    backHandlerEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val dismiss = { onEvent(AdminHomeEvent.DismissModal) }
    val behavior = AdminModalPolicy.describeHomeModal(modal)

    when (modal) {
        is AdminHomeModal.LiteAppActions -> {
            AdminModalFrame(
                title = modal.item.liteApp.name,
                onDismiss = dismiss,
                modifier = modifier,
                backHandlerEnabled = backHandlerEnabled,
                actions = {
                    TextButton(
                        onClick = dismiss,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(text = stringResource(R.string.admin_action_close))
                    }
                },
            ) {
                SandboxBadge(
                    sandboxId = modal.item.sandboxId,
                    customProfile = modal.item.customProfile,
                    customLabel = modal.item.sandboxLabel,
                )
                ModalActionRowCard(
                    iconRes = CoreUiR.drawable.ic_litebox_open_new,
                    label = stringResource(R.string.admin_modal_action_open),
                    onClick = { onEvent(AdminHomeEvent.OpenLiteApp(modal.item.liteApp.key)) },
                )
                ModalActionRowCard(
                    iconRes = CoreUiR.drawable.ic_litebox_edit,
                    label = stringResource(R.string.admin_modal_action_edit),
                    onClick = { onEvent(AdminHomeEvent.RequestEditLiteApp(modal.item.liteApp.key)) },
                )
                ModalActionRowCard(
                    iconRes = CoreUiR.drawable.ic_litebox_add_home,
                    label = stringResource(R.string.admin_modal_action_pin),
                    onClick = { onEvent(AdminHomeEvent.RequestPinShortcut(modal.item.liteApp.key)) },
                )
                ModalActionRowCard(
                    iconRes = CoreUiR.drawable.ic_litebox_swap_sandbox,
                    label = stringResource(R.string.admin_modal_action_change_sandbox),
                    onClick = { onEvent(AdminHomeEvent.RequestChangeSandbox(modal.item.liteApp.key)) },
                )
                ModalActionRowCard(
                    iconRes = CoreUiR.drawable.ic_litebox_folder,
                    label = modal.item.folderName?.let {
                        stringResource(R.string.admin_modal_action_move_to_folder_current, it)
                    } ?: stringResource(R.string.admin_modal_action_move_to_folder),
                    onClick = {
                        onEvent(
                            AdminHomeEvent.RequestMoveToFolder(
                                liteAppKey = modal.item.liteApp.key,
                                returnToFolderId = modal.returnToFolderId,
                            ),
                        )
                    },
                )
                ModalActionRowCard(
                    iconRes = CoreUiR.drawable.ic_litebox_backup,
                    label = stringResource(R.string.admin_modal_action_export_litebox),
                    onClick = {
                        onEvent(AdminHomeEvent.CloseAllModals)
                        onExportLiteApp(modal.item.liteApp.key, modal.item.liteApp.name)
                    },
                )
                ModalActionRowCard(
                    iconRes = CoreUiR.drawable.ic_litebox_delete,
                    label = stringResource(R.string.admin_modal_action_delete),
                    destructive = true,
                    onClick = { onEvent(AdminHomeEvent.RequestDeleteLiteApp(modal.item.liteApp.key)) },
                )
            }
        }

        is AdminHomeModal.ChangeSandbox -> {
            SandboxPickerSheet(
                selectedSandboxId = modal.currentSandboxId,
                sandboxLabels = homeState.sandboxLabels,
                disabledSandboxes = homeState.disabledSandboxes,
                customProfiles = homeState.customProfiles,
                supportsMultiProfile = homeState.supportsMultiProfile,
                onSelectSandboxId = { sandboxId ->
                    onEvent(AdminHomeEvent.ConfirmSandboxIdChange(modal.liteAppKey, sandboxId))
                },
                onDismiss = dismiss,
                modifier = modifier,
                backHandlerEnabled = backHandlerEnabled,
            )
        }

        is AdminHomeModal.ConfirmDeleteLiteApp -> {
            LiteBoxConfirmModal(
                title = stringResource(requireNotNull(behavior.titleRes)),
                message = stringResource(R.string.admin_modal_delete_app_message, modal.liteAppName),
                confirmLabel = stringResource(R.string.admin_action_delete),
                onConfirm = { onEvent(AdminHomeEvent.ConfirmDeleteLiteApp(modal.liteAppKey)) },
                onDismiss = dismiss,
                modifier = modifier,
                cancelLabel = stringResource(R.string.admin_action_cancel),
                destructive = behavior.destructive,
                backHandlerEnabled = backHandlerEnabled,
            )
        }

        is AdminHomeModal.IncognitoEditPrompt -> {
            LiteBoxConfirmModal(
                title = stringResource(requireNotNull(behavior.titleRes)),
                message = stringResource(R.string.admin_modal_incognito_edit_message, modal.liteAppName),
                confirmLabel = stringResource(R.string.admin_modal_incognito_switch_sandbox),
                onConfirm = { onEvent(AdminHomeEvent.RequestChangeSandbox(modal.liteAppKey)) },
                onDismiss = dismiss,
                modifier = modifier,
                cancelLabel = stringResource(R.string.admin_action_cancel),
                destructive = behavior.destructive,
                backHandlerEnabled = backHandlerEnabled,
            )
        }

        is AdminHomeModal.CreateTag -> {
            AdminSingleInputModal(
                title = stringResource(requireNotNull(behavior.titleRes)),
                label = stringResource(R.string.admin_modal_tag_name_label),
                value = modal.draftName,
                error = modal.error,
                confirmLabel = stringResource(R.string.admin_action_create),
                onValueChange = { onEvent(AdminHomeEvent.UpdateTagDraft(it)) },
                onConfirm = { onEvent(AdminHomeEvent.SubmitCreateTag) },
                onDismiss = dismiss,
                backHandlerEnabled = backHandlerEnabled,
                modifier = modifier,
            )
        }

        is AdminHomeModal.RenameTag -> {
            AdminSingleInputModal(
                title = stringResource(requireNotNull(behavior.titleRes)),
                label = stringResource(R.string.admin_modal_tag_name_label),
                value = modal.draftName,
                error = modal.error,
                confirmLabel = stringResource(R.string.admin_action_save),
                onValueChange = { onEvent(AdminHomeEvent.UpdateTagDraft(it)) },
                onConfirm = { onEvent(AdminHomeEvent.SubmitRenameTag) },
                onDismiss = dismiss,
                backHandlerEnabled = backHandlerEnabled,
                modifier = modifier,
            )
        }

        is AdminHomeModal.ConfirmDeleteTag -> {
            val message = if (behavior.usesPluralMessage) {
                pluralStringResource(
                    R.plurals.admin_modal_delete_tag_message_assigned,
                    modal.assignedCount,
                    modal.tagName,
                    modal.assignedCount,
                )
            } else {
                stringResource(R.string.admin_modal_delete_tag_message, modal.tagName)
            }
            LiteBoxConfirmModal(
                title = stringResource(requireNotNull(behavior.titleRes)),
                message = message,
                confirmLabel = stringResource(R.string.admin_action_delete),
                onConfirm = { onEvent(AdminHomeEvent.ConfirmDeleteTag(modal.tagId)) },
                onDismiss = dismiss,
                modifier = modifier,
                cancelLabel = stringResource(R.string.admin_action_cancel),
                destructive = behavior.destructive,
                backHandlerEnabled = backHandlerEnabled,
            )
        }

        is AdminHomeModal.FolderContents -> {
            val folderItem = homeState.folders.firstOrNull { it.folder.id == modal.folderId } ?: return
            FolderContentsModal(
                folderItem = folderItem,
                isReorderMode = modal.isReorderMode,
                sortOrder = homeState.sortOrder,
                onEvent = onEvent,
                onDismiss = dismiss,
                backHandlerEnabled = backHandlerEnabled,
                modifier = modifier,
            )
        }

        is AdminHomeModal.FolderActions -> {
            val folderItem = homeState.folders.firstOrNull { it.folder.id == modal.folderId } ?: return
            FolderActionsModal(
                folderItem = folderItem,
                onEvent = onEvent,
                onDismiss = dismiss,
                backHandlerEnabled = backHandlerEnabled,
                modifier = modifier,
            )
        }

        is AdminHomeModal.CreateFolder -> {
            CreateFolderModal(
                modal = modal,
                allItems = homeState.allItems,
                onEvent = onEvent,
                onDismiss = dismiss,
                backHandlerEnabled = backHandlerEnabled,
                modifier = modifier,
            )
        }

        is AdminHomeModal.ManageFolderApps -> {
            val folderItem = homeState.folders.firstOrNull { it.folder.id == modal.folderId } ?: return
            ManageFolderAppsModal(
                folderItem = folderItem,
                selectedAppKeys = modal.selectedAppKeys,
                allItems = homeState.allItems,
                onEvent = onEvent,
                onDismiss = dismiss,
                backHandlerEnabled = backHandlerEnabled,
                modifier = modifier,
            )
        }

        is AdminHomeModal.RenameFolder -> {
            AdminSingleInputModal(
                title = stringResource(requireNotNull(behavior.titleRes)),
                label = stringResource(R.string.admin_modal_folder_name_label),
                value = modal.draftName,
                error = modal.error,
                confirmLabel = stringResource(R.string.admin_action_save),
                onValueChange = { onEvent(AdminHomeEvent.UpdateFolderDraftName(it)) },
                onConfirm = { onEvent(AdminHomeEvent.SubmitRenameFolder) },
                onDismiss = dismiss,
                backHandlerEnabled = backHandlerEnabled,
                modifier = modifier,
            )
        }

        is AdminHomeModal.ConfirmDeleteFolder -> {
            val message = if (behavior.usesPluralMessage) {
                pluralStringResource(
                    R.plurals.admin_modal_delete_folder_message_assigned,
                    modal.memberCount,
                    modal.folderName,
                    modal.memberCount,
                )
            } else {
                stringResource(R.string.admin_modal_delete_folder_message, modal.folderName)
            }
            LiteBoxConfirmModal(
                title = stringResource(requireNotNull(behavior.titleRes)),
                message = message,
                confirmLabel = stringResource(R.string.admin_action_delete),
                onConfirm = { onEvent(AdminHomeEvent.ConfirmDeleteFolder(modal.folderId)) },
                onDismiss = dismiss,
                modifier = modifier,
                cancelLabel = stringResource(R.string.admin_action_cancel),
                destructive = behavior.destructive,
                backHandlerEnabled = backHandlerEnabled,
            )
        }

        is AdminHomeModal.MoveToFolder -> {
            MoveToFolderModal(
                modal = modal,
                folders = homeState.folders,
                onEvent = onEvent,
                onDismiss = dismiss,
                backHandlerEnabled = backHandlerEnabled,
                modifier = modifier,
            )
        }
    }
}
