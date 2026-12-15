package ai.id.vasperalabs.litebox.feature.admin.ui.modals

import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import ai.id.vasperalabs.litebox.core.ui.components.LiteBoxConfirmModal
import ai.id.vasperalabs.litebox.core.ui.sandbox.SandboxBadge
import ai.id.vasperalabs.litebox.core.ui.sandbox.SandboxPickerSheet
import ai.id.vasperalabs.litebox.feature.admin.R
import ai.id.vasperalabs.litebox.feature.admin.home.AdminHomeEvent
import ai.id.vasperalabs.litebox.feature.admin.home.AdminHomeModal
import ai.id.vasperalabs.litebox.feature.admin.home.AdminHomeUiState
import ai.id.vasperalabs.litebox.feature.admin.ui.AdminModalFrame
import ai.id.vasperalabs.litebox.feature.admin.ui.AdminModalPolicy
import ai.id.vasperalabs.litebox.core.ui.R as CoreUiR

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
                    iconRes = CoreUiR.drawable.ic_litebox_backup,
                    label = stringResource(R.string.admin_modal_action_export_litebox),
                    onClick = {
                        onEvent(AdminHomeEvent.DismissModal)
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
    }
}
