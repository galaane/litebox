package com.galaane.litebox.feature.admin.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.galaane.litebox.core.ui.components.LiteBoxGroupCard
import com.galaane.litebox.core.ui.components.liteBoxPressScale
import com.galaane.litebox.core.ui.icons.LiteAppIconAvatar
import com.galaane.litebox.core.ui.motion.LiteBoxMotion
import com.galaane.litebox.core.ui.sandbox.SandboxColorDot
import com.galaane.litebox.core.ui.theme.liteBoxColors
import com.galaane.litebox.feature.admin.R
import com.galaane.litebox.feature.admin.home.AdminHomeEvent
import com.galaane.litebox.feature.admin.home.HomeEntryKey
import com.galaane.litebox.feature.admin.home.HomeFolderItemUi
import com.galaane.litebox.feature.admin.home.HomeFolderSandboxDot
import com.galaane.litebox.feature.admin.home.HomeLiteAppItemUi
import com.galaane.litebox.core.ui.R as CoreUiR

private const val MAX_PREVIEW_ICONS = 4
private const val MAX_PREVIEW_NAMES = 3

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun HomeGridFolderCard(
    folderItem: HomeFolderItemUi,
    isReorderMode: Boolean,
    isAtFirst: Boolean,
    isAtLast: Boolean,
    onEvent: (AdminHomeEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val folder = folderItem.folder
    val count = folderItem.items.size
    val moreActionsCd = stringResource(R.string.admin_home_more_actions_cd, folder.name)

    LiteBoxGroupCard(
        modifier = modifier.liteBoxPressScale(interactionSource),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .combinedClickable(
                    interactionSource = interactionSource,
                    indication = ripple(),
                    role = Role.Button,
                    onLongClickLabel = moreActionsCd,
                    onClick = { onEvent(AdminHomeEvent.OpenFolder(folder.id)) },
                    onLongClick = { onEvent(AdminHomeEvent.OpenFolderActions(folder.id)) },
                ),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
            ) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .padding(start = 12.dp, top = 12.dp),
                ) {
                    FolderPreviewIcon(
                        items = folderItem.items,
                        containerSize = HOME_GRID_AVATAR_SIZE_DP,
                        tileSize = 16.dp,
                        emptyIconSize = 22.dp,
                    )
                }
                if (!isReorderMode) {
                    IconButton(
                        onClick = { onEvent(AdminHomeEvent.OpenFolderActions(folder.id)) },
                        modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                    ) {
                        Icon(
                            painter = painterResource(CoreUiR.drawable.ic_litebox_more_vert),
                            contentDescription = moreActionsCd,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = HOME_GRID_MORE_ICON_ALPHA),
                            modifier = Modifier.size(16.dp),
                        )
                    }
                }
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 12.dp, top = 8.dp, end = 12.dp, bottom = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = folder.name,
                    style = MaterialTheme.typography.titleSmall,
                    textAlign = TextAlign.Start,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = pluralStringResource(R.plurals.admin_home_folder_app_count, count, count),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    if (folderItem.distinctSandboxes.isNotEmpty()) {
                        FolderSandboxDotsRow(dots = folderItem.distinctSandboxes)
                    }
                }
            }

            AnimatedVisibility(
                visible = isReorderMode,
                enter = expandVertically(
                    animationSpec = tween(
                        durationMillis = LiteBoxMotion.FastMs,
                        easing = LiteBoxMotion.EmphasizedDecelerate,
                    ),
                ) + fadeIn(tween(LiteBoxMotion.FastMs)),
                exit = shrinkVertically(
                    animationSpec = tween(
                        durationMillis = LiteBoxMotion.FastMs,
                        easing = LiteBoxMotion.EmphasizedAccelerate,
                    ),
                ) + fadeOut(tween(LiteBoxMotion.FastMs)),
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 4.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    AdminReorderButtons(
                        itemLabel = folder.name,
                        isAtFirst = isAtFirst,
                        isAtLast = isAtLast,
                        onMoveUp = { onEvent(AdminHomeEvent.MoveHomeEntry(HomeEntryKey.Folder(folder.id), moveUp = true)) },
                        onMoveDown = { onEvent(AdminHomeEvent.MoveHomeEntry(HomeEntryKey.Folder(folder.id), moveUp = false)) },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun HomeListFolderCard(
    folderItem: HomeFolderItemUi,
    isReorderMode: Boolean,
    isAtFirst: Boolean,
    isAtLast: Boolean,
    onEvent: (AdminHomeEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val folder = folderItem.folder
    val count = folderItem.items.size
    val countText = pluralStringResource(R.plurals.admin_home_folder_app_count, count, count)
    val subtitleText = if (count == 0) {
        countText
    } else {
        val previewNames = folderItem.items.take(MAX_PREVIEW_NAMES).joinToString(", ") { it.liteApp.name }
        stringResource(R.string.admin_home_folder_list_summary, countText, previewNames)
    }
    val moreActionsCd = stringResource(R.string.admin_home_more_actions_cd, folder.name)

    LiteBoxGroupCard(
        modifier = modifier.liteBoxPressScale(interactionSource),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 64.dp)
                    .combinedClickable(
                        interactionSource = interactionSource,
                        indication = ripple(),
                        role = Role.Button,
                        onLongClickLabel = moreActionsCd,
                        onClick = { onEvent(AdminHomeEvent.OpenFolder(folder.id)) },
                        onLongClick = { onEvent(AdminHomeEvent.OpenFolderActions(folder.id)) },
                    )
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                FolderPreviewIcon(
                    items = folderItem.items,
                    containerSize = 46.dp,
                    tileSize = 18.dp,
                    emptyIconSize = 24.dp,
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = folder.name,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = subtitleText,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (folderItem.distinctSandboxes.isNotEmpty()) {
                        FolderSandboxDotsRow(dots = folderItem.distinctSandboxes)
                    }
                }
            }

            if (isReorderMode) {
                AdminReorderButtons(
                    itemLabel = folder.name,
                    isAtFirst = isAtFirst,
                    isAtLast = isAtLast,
                    onMoveUp = { onEvent(AdminHomeEvent.MoveHomeEntry(HomeEntryKey.Folder(folder.id), moveUp = true)) },
                    onMoveDown = { onEvent(AdminHomeEvent.MoveHomeEntry(HomeEntryKey.Folder(folder.id), moveUp = false)) },
                    modifier = Modifier.padding(end = 4.dp),
                )
            } else {
                IconButton(
                    onClick = { onEvent(AdminHomeEvent.OpenFolderActions(folder.id)) },
                    modifier = Modifier
                        .padding(end = 4.dp)
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                ) {
                    Icon(
                        painter = painterResource(CoreUiR.drawable.ic_litebox_more_vert),
                        contentDescription = moreActionsCd,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
internal fun HomeLiteAppFolderBadge(
    folderName: String,
    modifier: Modifier = Modifier,
) {
    val inFolderCd = stringResource(R.string.admin_home_folder_in_label, folderName)
    Row(
        modifier = modifier.semantics(mergeDescendants = true) {
            contentDescription = inFolderCd
        },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Icon(
            painter = painterResource(CoreUiR.drawable.ic_litebox_folder),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(12.dp),
        )
        Text(
            text = folderName,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun FolderPreviewIcon(
    items: List<HomeLiteAppItemUi>,
    containerSize: Dp,
    tileSize: Dp,
    emptyIconSize: Dp,
) {
    Surface(
        modifier = Modifier.size(containerSize),
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(0.75.dp, MaterialTheme.liteBoxColors.frostedBorder),
    ) {
        Box(contentAlignment = Alignment.Center) {
            if (items.isEmpty()) {
                Icon(
                    painter = painterResource(CoreUiR.drawable.ic_litebox_folder),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(emptyIconSize),
                )
            } else {
                FolderMiniIconGrid(
                    items = items.take(MAX_PREVIEW_ICONS),
                    tileSize = tileSize,
                )
            }
        }
    }
}

@Composable
private fun FolderMiniIconGrid(
    items: List<HomeLiteAppItemUi>,
    tileSize: Dp,
) {
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        for (pair in items.chunked(2)) {
            Row(horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                for (item in pair) {
                    LiteAppIconAvatar(
                        name = item.liteApp.name,
                        themeColorHex = item.liteApp.themeColorHex,
                        iconFile = item.iconFile,
                        size = tileSize,
                        iconVersion = item.iconVersion,
                    )
                }
                if (pair.size == 1 && items.size > 1) {
                    Spacer(modifier = Modifier.size(tileSize))
                }
            }
        }
    }
}

@Composable
private fun FolderSandboxDotsRow(
    dots: List<HomeFolderSandboxDot>,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(3.dp),
    ) {
        for (dot in dots) {
            SandboxColorDot(
                sandboxId = dot.sandboxId,
                customProfile = dot.customProfile,
                size = 7.dp,
            )
        }
    }
}
