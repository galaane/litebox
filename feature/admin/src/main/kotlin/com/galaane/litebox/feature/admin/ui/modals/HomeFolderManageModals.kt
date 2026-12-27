package com.galaane.litebox.feature.admin.ui.modals

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.galaane.litebox.core.ui.icons.LiteAppIconAvatar
import com.galaane.litebox.core.ui.sandbox.SandboxBadge
import com.galaane.litebox.core.ui.theme.liteBoxColors
import com.galaane.litebox.feature.admin.R
import com.galaane.litebox.feature.admin.home.AdminHomeEvent
import com.galaane.litebox.feature.admin.home.AdminHomeModal
import com.galaane.litebox.feature.admin.home.HomeFolderItemUi
import com.galaane.litebox.feature.admin.home.HomeLiteAppItemUi
import com.galaane.litebox.feature.admin.ui.AdminModalFrame
import com.galaane.litebox.core.ui.R as CoreUiR

@Composable
internal fun FolderActionsModal(
    folderItem: HomeFolderItemUi,
    onEvent: (AdminHomeEvent) -> Unit,
    onDismiss: () -> Unit,
    backHandlerEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    AdminModalFrame(
        title = folderItem.folder.name,
        onDismiss = onDismiss,
        modifier = modifier,
        backHandlerEnabled = backHandlerEnabled,
        actions = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(text = stringResource(R.string.admin_action_close))
            }
        },
    ) {
        Text(
            text = pluralStringResource(
                R.plurals.admin_home_folder_app_count,
                folderItem.items.size,
                folderItem.items.size,
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        ModalActionRowCard(
            iconRes = CoreUiR.drawable.ic_litebox_folder,
            label = stringResource(R.string.admin_modal_folder_action_open),
            onClick = { onEvent(AdminHomeEvent.OpenFolder(folderItem.folder.id)) },
        )
        ModalActionRowCard(
            iconRes = CoreUiR.drawable.ic_litebox_add,
            label = stringResource(R.string.admin_modal_folder_action_manage),
            onClick = { onEvent(AdminHomeEvent.OpenManageFolderApps(folderItem.folder.id, returnToFolder = false)) },
        )
        ModalActionRowCard(
            iconRes = CoreUiR.drawable.ic_litebox_edit,
            label = stringResource(R.string.admin_modal_folder_action_rename),
            onClick = { onEvent(AdminHomeEvent.OpenRenameFolder(folderItem.folder.id, returnToFolder = false)) },
        )
        ModalActionRowCard(
            iconRes = CoreUiR.drawable.ic_litebox_delete,
            label = stringResource(R.string.admin_modal_folder_action_delete),
            destructive = true,
            onClick = { onEvent(AdminHomeEvent.RequestDeleteFolder(folderItem.folder.id)) },
        )
    }
}

@Composable
internal fun CreateFolderModal(
    modal: AdminHomeModal.CreateFolder,
    allItems: List<HomeLiteAppItemUi>,
    onEvent: (AdminHomeEvent) -> Unit,
    onDismiss: () -> Unit,
    backHandlerEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    AdminModalFrame(
        title = stringResource(R.string.admin_modal_create_folder_title),
        onDismiss = onDismiss,
        modifier = modifier,
        backHandlerEnabled = backHandlerEnabled,
        actions = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(text = stringResource(R.string.admin_action_cancel))
            }
            Button(
                onClick = { onEvent(AdminHomeEvent.SubmitCreateFolder) },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(text = stringResource(R.string.admin_action_create))
            }
        },
    ) {
        OutlinedTextField(
            value = modal.draftName,
            onValueChange = { onEvent(AdminHomeEvent.UpdateFolderDraftName(it)) },
            label = { Text(text = stringResource(R.string.admin_modal_folder_name_label)) },
            singleLine = true,
            isError = modal.error != null,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { onEvent(AdminHomeEvent.SubmitCreateFolder) }),
            modifier = Modifier.fillMaxWidth(),
        )
        ModalErrorText(error = modal.error)
        Text(
            text = stringResource(R.string.admin_modal_folder_select_apps_label),
            style = MaterialTheme.typography.labelLarge,
        )
        FolderAppChecklist(
            allItems = allItems,
            selectedKeys = modal.selectedAppKeys,
            currentFolderId = null,
            onToggleApp = { onEvent(AdminHomeEvent.ToggleFolderDraftAppSelection(it)) },
        )
    }
}

@Composable
internal fun ManageFolderAppsModal(
    folderItem: HomeFolderItemUi,
    selectedAppKeys: Set<String>,
    allItems: List<HomeLiteAppItemUi>,
    onEvent: (AdminHomeEvent) -> Unit,
    onDismiss: () -> Unit,
    backHandlerEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    AdminModalFrame(
        title = stringResource(R.string.admin_modal_manage_folder_title, folderItem.folder.name),
        onDismiss = onDismiss,
        modifier = modifier,
        backHandlerEnabled = backHandlerEnabled,
        actions = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(text = stringResource(R.string.admin_action_cancel))
            }
            Button(
                onClick = { onEvent(AdminHomeEvent.SubmitManageFolderApps) },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(text = stringResource(R.string.admin_action_save))
            }
        },
    ) {
        FolderAppChecklist(
            allItems = allItems,
            selectedKeys = selectedAppKeys,
            currentFolderId = folderItem.folder.id,
            onToggleApp = { onEvent(AdminHomeEvent.ToggleFolderDraftAppSelection(it)) },
        )
    }
}

@Composable
private fun FolderAppChecklist(
    allItems: List<HomeLiteAppItemUi>,
    selectedKeys: Set<String>,
    currentFolderId: Long?,
    onToggleApp: (String) -> Unit,
) {
    if (allItems.isEmpty()) {
        Text(
            text = stringResource(R.string.admin_modal_folder_no_apps_available),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        return
    }
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        for (item in allItems) {
            val otherFolderName = item.folderName?.takeIf { item.folderId != currentFolderId }
            FolderChecklistRow(
                item = item,
                checked = item.liteApp.key in selectedKeys,
                otherFolderName = otherFolderName,
                onToggle = { onToggleApp(item.liteApp.key) },
            )
        }
    }
}

@Composable
private fun FolderChecklistRow(
    item: HomeLiteAppItemUi,
    checked: Boolean,
    otherFolderName: String?,
    onToggle: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .toggleable(value = checked, role = Role.Checkbox, onValueChange = { onToggle() })
            .padding(horizontal = 4.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Checkbox(checked = checked, onCheckedChange = null)
        LiteAppIconAvatar(
            name = item.liteApp.name,
            themeColorHex = item.liteApp.themeColorHex,
            iconFile = item.iconFile,
            size = 28.dp,
            iconVersion = item.iconVersion,
        )
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = item.liteApp.name,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                SandboxBadge(
                    sandboxId = item.sandboxId,
                    customProfile = item.customProfile,
                    customLabel = item.sandboxLabel,
                    compact = true,
                )
                if (otherFolderName != null) {
                    Text(
                        text = stringResource(R.string.admin_home_folder_in_label, otherFolderName),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                }
            }
        }
    }
}

@Composable
internal fun MoveToFolderModal(
    modal: AdminHomeModal.MoveToFolder,
    folders: List<HomeFolderItemUi>,
    onEvent: (AdminHomeEvent) -> Unit,
    onDismiss: () -> Unit,
    backHandlerEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    AdminModalFrame(
        title = stringResource(R.string.admin_modal_move_to_folder_title, modal.liteAppName),
        onDismiss = onDismiss,
        modifier = modifier,
        backHandlerEnabled = backHandlerEnabled,
        actions = {
            TextButton(onClick = onDismiss, modifier = Modifier.heightIn(min = 48.dp)) {
                Text(text = stringResource(R.string.admin_action_cancel))
            }
        },
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FolderPickOptionRow(
                label = stringResource(R.string.admin_modal_move_to_folder_none),
                subtitle = null,
                selected = modal.currentFolderId == null,
                onClick = { onEvent(AdminHomeEvent.ConfirmMoveToFolder(modal.liteAppKey, targetFolderId = null)) },
            )
            for (folderItem in folders) {
                FolderPickOptionRow(
                    label = folderItem.folder.name,
                    subtitle = pluralStringResource(
                        R.plurals.admin_home_folder_app_count,
                        folderItem.items.size,
                        folderItem.items.size,
                    ),
                    selected = modal.currentFolderId == folderItem.folder.id,
                    onClick = { onEvent(AdminHomeEvent.ConfirmMoveToFolder(modal.liteAppKey, targetFolderId = folderItem.folder.id)) },
                )
            }
        }
        ModalActionRowCard(
            iconRes = CoreUiR.drawable.ic_litebox_create_folder,
            label = stringResource(R.string.admin_modal_move_to_folder_create_new),
            onClick = {
                onEvent(
                    AdminHomeEvent.OpenCreateFolder(
                        preselectedAppKeys = setOf(modal.liteAppKey),
                        returnToFolderId = modal.returnToFolderId,
                    ),
                )
            },
        )
    }
}

@Composable
private fun FolderPickOptionRow(
    label: String,
    subtitle: String?,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = shape,
        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerLow,
        border = BorderStroke(0.75.dp, MaterialTheme.liteBoxColors.frostedBorder),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clip(shape)
                .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painter = painterResource(CoreUiR.drawable.ic_litebox_folder),
                contentDescription = null,
                tint = if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
            Spacer(modifier = Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!subtitle.isNullOrBlank()) {
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            if (selected) {
                Icon(
                    painter = painterResource(CoreUiR.drawable.ic_litebox_check),
                    contentDescription = stringResource(CoreUiR.string.litebox_selected),
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}
