package com.galaane.litebox.feature.admin.ui.modals

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.galaane.litebox.core.model.LiteAppsSortOrder
import com.galaane.litebox.core.ui.components.LiteBoxGroupCard
import com.galaane.litebox.core.ui.icons.LiteAppIconAvatar
import com.galaane.litebox.core.ui.sandbox.SandboxBadge
import com.galaane.litebox.feature.admin.R
import com.galaane.litebox.feature.admin.home.AdminHomeEvent
import com.galaane.litebox.feature.admin.home.HomeFolderItemUi
import com.galaane.litebox.feature.admin.home.HomeLiteAppItemUi
import com.galaane.litebox.feature.admin.ui.AdminModalFrame
import com.galaane.litebox.feature.admin.ui.AdminReorderButtons
import com.galaane.litebox.core.ui.R as CoreUiR

@Composable
internal fun FolderContentsModal(
    folderItem: HomeFolderItemUi,
    isReorderMode: Boolean,
    sortOrder: LiteAppsSortOrder,
    onEvent: (AdminHomeEvent) -> Unit,
    onDismiss: () -> Unit,
    backHandlerEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val canReorder = sortOrder == LiteAppsSortOrder.MANUAL && folderItem.items.size > 1
    AdminModalFrame(
        title = folderItem.folder.name,
        onDismiss = onDismiss,
        modifier = modifier,
        backHandlerEnabled = backHandlerEnabled,
        actions = {
            OutlinedButton(
                onClick = { onEvent(AdminHomeEvent.OpenManageFolderApps(folderItem.folder.id, returnToFolder = true)) },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(text = stringResource(R.string.admin_modal_folder_action_manage))
            }
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(text = stringResource(R.string.admin_action_close))
            }
        },
    ) {
        FolderContentsHeaderRow(
            folderItem = folderItem,
            canReorder = canReorder,
            isReorderMode = isReorderMode,
            onEvent = onEvent,
        )
        if (folderItem.items.isEmpty()) {
            FolderEmptyBody(
                onAddApps = {
                    onEvent(AdminHomeEvent.OpenManageFolderApps(folderItem.folder.id, returnToFolder = true))
                },
            )
        } else if (isReorderMode && canReorder) {
            FolderMemberReorderList(
                folderId = folderItem.folder.id,
                items = folderItem.items,
                onEvent = onEvent,
            )
        } else {
            FolderMemberTwoColumnGrid(
                folderId = folderItem.folder.id,
                items = folderItem.items,
                onEvent = onEvent,
            )
        }
    }
}

@Composable
private fun FolderContentsHeaderRow(
    folderItem: HomeFolderItemUi,
    canReorder: Boolean,
    isReorderMode: Boolean,
    onEvent: (AdminHomeEvent) -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = pluralStringResource(
                R.plurals.admin_home_folder_app_count,
                folderItem.items.size,
                folderItem.items.size,
            ),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        if (canReorder) {
            IconButton(
                onClick = { onEvent(AdminHomeEvent.ToggleFolderReorderMode) },
                modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
            ) {
                Icon(
                    painter = painterResource(
                        if (isReorderMode) CoreUiR.drawable.ic_litebox_check else CoreUiR.drawable.ic_litebox_reorder,
                    ),
                    contentDescription = stringResource(
                        if (isReorderMode) {
                            R.string.admin_modal_folder_reorder_done_cd
                        } else {
                            R.string.admin_modal_folder_reorder_cd
                        },
                    ),
                    tint = if (isReorderMode) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        IconButton(
            onClick = { onEvent(AdminHomeEvent.OpenRenameFolder(folderItem.folder.id, returnToFolder = true)) },
            modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
        ) {
            Icon(
                painter = painterResource(CoreUiR.drawable.ic_litebox_edit),
                contentDescription = stringResource(R.string.admin_modal_folder_rename_cd),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        IconButton(
            onClick = { onEvent(AdminHomeEvent.RequestDeleteFolder(folderItem.folder.id)) },
            modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
        ) {
            Icon(
                painter = painterResource(CoreUiR.drawable.ic_litebox_delete),
                contentDescription = stringResource(R.string.admin_modal_folder_delete_cd),
                tint = MaterialTheme.colorScheme.error,
            )
        }
    }
}

@Composable
private fun FolderEmptyBody(onAddApps: () -> Unit) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            painter = painterResource(CoreUiR.drawable.ic_litebox_folder),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(32.dp),
        )
        Text(
            text = stringResource(R.string.admin_modal_folder_empty_title),
            style = MaterialTheme.typography.titleSmall,
        )
        Text(
            text = stringResource(R.string.admin_modal_folder_empty_body),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedButton(
            onClick = onAddApps,
            modifier = Modifier.heightIn(min = 48.dp),
        ) {
            Text(text = stringResource(R.string.admin_modal_folder_add_apps))
        }
    }
}

@Composable
private fun FolderMemberTwoColumnGrid(
    folderId: Long,
    items: List<HomeLiteAppItemUi>,
    onEvent: (AdminHomeEvent) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        for (pair in items.chunked(2)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                for (item in pair) {
                    FolderPopupAppTile(
                        item = item,
                        folderId = folderId,
                        onEvent = onEvent,
                        modifier = Modifier.weight(1f),
                    )
                }
                if (pair.size == 1) {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun FolderPopupAppTile(
    item: HomeLiteAppItemUi,
    folderId: Long,
    onEvent: (AdminHomeEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val moreCd = stringResource(R.string.admin_home_more_actions_cd, item.liteApp.name)
    LiteBoxGroupCard(modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(
                    interactionSource = interactionSource,
                    indication = ripple(),
                    role = Role.Button,
                    onLongClickLabel = moreCd,
                    onClick = { onEvent(AdminHomeEvent.OpenLiteApp(item.liteApp.key)) },
                    onLongClick = { onEvent(AdminHomeEvent.OpenLiteAppActions(item.liteApp.key, fromFolderId = folderId)) },
                ),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
            ) {
                Box(modifier = Modifier.weight(1f).padding(start = 10.dp, top = 10.dp)) {
                    LiteAppIconAvatar(
                        name = item.liteApp.name,
                        themeColorHex = item.liteApp.themeColorHex,
                        iconFile = item.iconFile,
                        size = 36.dp,
                        iconVersion = item.iconVersion,
                    )
                }
                IconButton(
                    onClick = { onEvent(AdminHomeEvent.OpenLiteAppActions(item.liteApp.key, fromFolderId = folderId)) },
                    modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                ) {
                    Icon(
                        painter = painterResource(CoreUiR.drawable.ic_litebox_more_vert),
                        contentDescription = moreCd,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(16.dp),
                    )
                }
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 10.dp, end = 10.dp, bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = item.liteApp.name,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                SandboxBadge(
                    sandboxId = item.sandboxId,
                    customProfile = item.customProfile,
                    customLabel = item.sandboxLabel,
                    compact = true,
                )
            }
        }
    }
}

@Composable
private fun FolderMemberReorderList(
    folderId: Long,
    items: List<HomeLiteAppItemUi>,
    onEvent: (AdminHomeEvent) -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        items.forEachIndexed { index, item ->
            LiteBoxGroupCard(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 10.dp, top = 6.dp, bottom = 6.dp, end = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    LiteAppIconAvatar(
                        name = item.liteApp.name,
                        themeColorHex = item.liteApp.themeColorHex,
                        iconFile = item.iconFile,
                        size = 32.dp,
                        iconVersion = item.iconVersion,
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(2.dp),
                    ) {
                        Text(
                            text = item.liteApp.name,
                            style = MaterialTheme.typography.bodyMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        SandboxBadge(
                            sandboxId = item.sandboxId,
                            customProfile = item.customProfile,
                            customLabel = item.sandboxLabel,
                            compact = true,
                        )
                    }
                    AdminReorderButtons(
                        itemLabel = item.liteApp.name,
                        isAtFirst = index == 0,
                        isAtLast = index == items.lastIndex,
                        onMoveUp = { onEvent(AdminHomeEvent.MoveFolderMember(folderId, item.liteApp.key, moveUp = true)) },
                        onMoveDown = { onEvent(AdminHomeEvent.MoveFolderMember(folderId, item.liteApp.key, moveUp = false)) },
                    )
                }
            }
        }
    }
}
