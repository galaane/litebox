package com.galaane.litebox.feature.admin.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.galaane.litebox.core.model.LiteAppsSortOrder
import com.galaane.litebox.core.model.LiteAppsViewMode
import com.galaane.litebox.core.ui.brand.LiteBoxBrandMark
import com.galaane.litebox.core.ui.brand.liteBoxLCornerAccent
import com.galaane.litebox.core.ui.components.LiteBoxGroupCard
import com.galaane.litebox.core.ui.components.liteBoxPressScale
import com.galaane.litebox.core.ui.icons.LiteAppIconAvatar
import com.galaane.litebox.core.ui.motion.LiteBoxMotion
import com.galaane.litebox.core.ui.sandbox.SandboxBadge
import com.galaane.litebox.core.ui.theme.liteBoxColors
import com.galaane.litebox.feature.admin.R
import com.galaane.litebox.feature.admin.home.AdminHomeEvent
import com.galaane.litebox.feature.admin.home.AdminHomeUiState
import com.galaane.litebox.feature.admin.home.HomeEntryKey
import com.galaane.litebox.feature.admin.home.HomeEntryUi
import com.galaane.litebox.feature.admin.home.HomeLiteAppItemUi
import com.galaane.litebox.core.ui.R as CoreUiR

internal val HOME_GRID_MIN_CARD_WIDTH_DP: Dp = 100.dp
internal val HOME_GRID_AVATAR_SIZE_DP: Dp = 40.dp
internal const val HOME_GRID_MORE_ICON_ALPHA: Float = 0.80f
internal val HOME_CONTROLS_WRAP_THRESHOLD_DP: Dp = 340.dp

/** Returns `true` on narrow viewports (< 340dp) where Home controls wrap onto a second row below the search bar. */
internal fun shouldWrapHomeControlsRow(maxWidth: Dp): Boolean = maxWidth < HOME_CONTROLS_WRAP_THRESHOLD_DP

private enum class HomeBodyMode {
    LOADING,
    EMPTY,
    FILTERED_EMPTY,
    GRID,
    LIST,
}

/** Launcher Home screen showing saved Lite-Apps, tag filters, search, sort/view/reorder controls, and active sandboxes pill. */
@Composable
fun HomeScreen(
    state: AdminHomeUiState,
    onEvent: (AdminHomeEvent) -> Unit,
    onOpenLibrary: () -> Unit,
    onOpenSettings: () -> Unit,
    onCreateLiteApp: () -> Unit,
    onOpenSandboxes: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val fabInteraction = remember { MutableInteractionSource() }
    var lastPositiveTaskCount by remember { mutableIntStateOf(1) }
    if (state.activeBrowserTaskCount > 0) {
        lastPositiveTaskCount = state.activeBrowserTaskCount
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            AdminTopBar(
                title = stringResource(R.string.admin_home_title),
                leadingContent = {
                    LiteBoxBrandMark(size = 28.dp)
                },
                actions = {
                    IconButton(
                        onClick = { onEvent(AdminHomeEvent.OpenCreateFolder()) },
                        modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                    ) {
                        Icon(
                            painter = painterResource(CoreUiR.drawable.ic_litebox_create_folder),
                            contentDescription = stringResource(R.string.admin_home_create_folder_cd),
                        )
                    }
                    IconButton(
                        onClick = onOpenLibrary,
                        modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                    ) {
                        Icon(
                            painter = painterResource(CoreUiR.drawable.ic_litebox_library),
                            contentDescription = stringResource(R.string.admin_home_library_cd),
                        )
                    }
                    IconButton(
                        onClick = onOpenSettings,
                        modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                    ) {
                        Icon(
                            painter = painterResource(CoreUiR.drawable.ic_litebox_settings),
                            contentDescription = stringResource(R.string.admin_home_settings_cd),
                        )
                    }
                },
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = onCreateLiteApp,
                interactionSource = fabInteraction,
                shape = RoundedCornerShape(16.dp),
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.liteBoxPressScale(fabInteraction),
            ) {
                Icon(
                    painter = painterResource(CoreUiR.drawable.ic_litebox_add),
                    contentDescription = stringResource(R.string.admin_home_create_lite_app_cd),
                )
            }
        },
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            Column(modifier = Modifier.fillMaxSize()) {
                if (state.isLoading) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }

                HomeFilterAndControlsHeader(
                    state = state,
                    onEvent = onEvent,
                )

                val bottomClearing = if (state.activeBrowserTaskCount > 0) 96.dp else 88.dp
                val isFiltered = state.searchQuery.isNotBlank() || state.selectedTagId != null
                val bodyMode = when {
                    state.isLoading && state.allItems.isEmpty() && state.folders.isEmpty() -> HomeBodyMode.LOADING
                    !state.isLoading && state.allItems.isEmpty() && state.folders.isEmpty() -> HomeBodyMode.EMPTY
                    !state.isLoading && state.visibleEntries.isEmpty() -> HomeBodyMode.FILTERED_EMPTY
                    state.viewMode == LiteAppsViewMode.GRID -> HomeBodyMode.GRID
                    else -> HomeBodyMode.LIST
                }

                AnimatedContent(
                    targetState = bodyMode,
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    transitionSpec = {
                        (
                            fadeIn(
                                animationSpec = tween(
                                    durationMillis = LiteBoxMotion.StandardMs,
                                    easing = LiteBoxMotion.EmphasizedDecelerate,
                                ),
                            ) + scaleIn(
                                initialScale = 0.98f,
                                animationSpec = tween(
                                    durationMillis = LiteBoxMotion.StandardMs,
                                    easing = LiteBoxMotion.EmphasizedDecelerate,
                                ),
                            )
                        ) togetherWith fadeOut(
                            animationSpec = tween(
                                durationMillis = LiteBoxMotion.ExitMs,
                                easing = LiteBoxMotion.EmphasizedAccelerate,
                            ),
                        )
                    },
                    label = "homeBodyMode",
                ) { mode ->
                    when (mode) {
                        HomeBodyMode.LOADING -> {
                            Box(modifier = Modifier.fillMaxSize())
                        }

                        HomeBodyMode.EMPTY -> {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(16.dp),
                            ) {
                                AdminEmptyStateCard(
                                    iconRes = CoreUiR.drawable.ic_litebox_empty_app,
                                    title = stringResource(R.string.admin_home_empty_title),
                                    body = stringResource(R.string.admin_home_empty_body),
                                    useBrandMark = true,
                                    actions = {
                                        HomeEmptyActions(
                                            onCreateLiteApp = onCreateLiteApp,
                                            onOpenLibrary = onOpenLibrary,
                                        )
                                    },
                                )
                            }
                        }

                        HomeBodyMode.FILTERED_EMPTY -> {
                            Box(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(16.dp),
                            ) {
                                AdminEmptyStateCard(
                                    iconRes = CoreUiR.drawable.ic_litebox_search,
                                    title = stringResource(R.string.admin_home_filtered_empty_title),
                                    body = stringResource(R.string.admin_home_filtered_empty_body),
                                    actions = {
                                        OutlinedButton(
                                            onClick = {
                                                onEvent(AdminHomeEvent.UpdateSearchQuery(""))
                                                onEvent(AdminHomeEvent.SelectTagFilter(null))
                                            },
                                            shape = RoundedCornerShape(14.dp),
                                            modifier = Modifier.heightIn(min = 48.dp),
                                        ) {
                                            Text(text = stringResource(R.string.admin_action_clear_filters))
                                        }
                                    },
                                )
                            }
                        }

                        HomeBodyMode.GRID -> {
                            LazyVerticalGrid(
                                columns = GridCells.Adaptive(minSize = HOME_GRID_MIN_CARD_WIDTH_DP),
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(
                                    start = 16.dp,
                                    end = 16.dp,
                                    top = 8.dp,
                                    bottom = bottomClearing,
                                ),
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                itemsIndexed(
                                    items = state.visibleEntries,
                                    key = { _, entry -> entry.entryKey.stableKey },
                                ) { index, entry ->
                                    val itemModifier = Modifier.animateItem(
                                        placementSpec = LiteBoxMotion.GentleSpring,
                                    )
                                    val isAtFirst = index == 0
                                    val isAtLast = index == state.visibleEntries.lastIndex
                                    when (entry) {
                                        is HomeEntryUi.Folder -> HomeGridFolderCard(
                                            folderItem = entry.folderItem,
                                            isReorderMode = state.isReorderMode,
                                            isAtFirst = isAtFirst,
                                            isAtLast = isAtLast,
                                            onEvent = onEvent,
                                            modifier = itemModifier,
                                        )
                                        is HomeEntryUi.LiteApp -> HomeGridLiteAppCard(
                                            item = entry.item,
                                            isReorderMode = state.isReorderMode,
                                            isAtFirst = isAtFirst,
                                            isAtLast = isAtLast,
                                            showFolderBadge = isFiltered,
                                            onEvent = onEvent,
                                            modifier = itemModifier,
                                        )
                                    }
                                }
                            }
                        }

                        HomeBodyMode.LIST -> {
                            LazyColumn(
                                modifier = Modifier.fillMaxSize(),
                                contentPadding = PaddingValues(
                                    start = 16.dp,
                                    end = 16.dp,
                                    top = 8.dp,
                                    bottom = bottomClearing,
                                ),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                itemsIndexed(
                                    items = state.visibleEntries,
                                    key = { _, entry -> entry.entryKey.stableKey },
                                ) { index, entry ->
                                    val itemModifier = Modifier.animateItem(
                                        placementSpec = LiteBoxMotion.GentleSpring,
                                    )
                                    val isAtFirst = index == 0
                                    val isAtLast = index == state.visibleEntries.lastIndex
                                    when (entry) {
                                        is HomeEntryUi.Folder -> HomeListFolderCard(
                                            folderItem = entry.folderItem,
                                            isReorderMode = state.isReorderMode,
                                            isAtFirst = isAtFirst,
                                            isAtLast = isAtLast,
                                            onEvent = onEvent,
                                            modifier = itemModifier,
                                        )
                                        is HomeEntryUi.LiteApp -> HomeListLiteAppCard(
                                            item = entry.item,
                                            isReorderMode = state.isReorderMode,
                                            isAtFirst = isAtFirst,
                                            isAtLast = isAtLast,
                                            showFolderBadge = isFiltered,
                                            onEvent = onEvent,
                                            modifier = itemModifier,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            AnimatedVisibility(
                visible = state.activeBrowserTaskCount > 0,
                enter = slideInVertically(
                    animationSpec = tween(
                        durationMillis = LiteBoxMotion.StandardMs,
                        easing = LiteBoxMotion.EmphasizedDecelerate,
                    ),
                ) { it } + fadeIn(
                    animationSpec = tween(
                        durationMillis = LiteBoxMotion.StandardMs,
                        easing = LiteBoxMotion.EmphasizedDecelerate,
                    ),
                ),
                exit = slideOutVertically(
                    animationSpec = tween(
                        durationMillis = LiteBoxMotion.ExitMs,
                        easing = LiteBoxMotion.EmphasizedAccelerate,
                    ),
                ) { it } + fadeOut(
                    animationSpec = tween(
                        durationMillis = LiteBoxMotion.ExitMs,
                        easing = LiteBoxMotion.EmphasizedAccelerate,
                    ),
                ),
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(start = 16.dp, end = 88.dp, bottom = 16.dp),
            ) {
                ActiveSandboxesPill(
                    activeCount = lastPositiveTaskCount,
                    enabled = state.activeBrowserTaskCount > 0,
                    onOpenSandboxes = onOpenSandboxes,
                    onCloseAll = { onEvent(AdminHomeEvent.CloseAllActiveTasks) },
                )
            }
        }
    }
}

@Composable
private fun HomeFilterAndControlsHeader(
    state: AdminHomeUiState,
    onEvent: (AdminHomeEvent) -> Unit,
) {
    var sortMenuExpanded by remember { mutableStateOf(false) }

    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
        val wrapControls = shouldWrapHomeControlsRow(maxWidth)

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (wrapControls) {
                AdminSearchField(
                    query = state.searchQuery,
                    onQueryChange = { onEvent(AdminHomeEvent.UpdateSearchQuery(it)) },
                    label = stringResource(R.string.admin_home_search_label),
                    placeholder = stringResource(R.string.admin_home_search_placeholder),
                    modifier = Modifier.fillMaxWidth(),
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    HomeHeaderControls(
                        state = state,
                        sortMenuExpanded = sortMenuExpanded,
                        onSortMenuExpandedChange = { sortMenuExpanded = it },
                        onEvent = onEvent,
                    )
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    AdminSearchField(
                        query = state.searchQuery,
                        onQueryChange = { onEvent(AdminHomeEvent.UpdateSearchQuery(it)) },
                        label = stringResource(R.string.admin_home_search_label),
                        placeholder = stringResource(R.string.admin_home_search_placeholder),
                        modifier = Modifier.weight(1f),
                    )
                    HomeHeaderControls(
                        state = state,
                        sortMenuExpanded = sortMenuExpanded,
                        onSortMenuExpandedChange = { sortMenuExpanded = it },
                        onEvent = onEvent,
                    )
                }
            }

            AnimatedVisibility(
                visible = state.isReorderMode,
                enter = expandVertically(
                    animationSpec = tween(
                        durationMillis = LiteBoxMotion.StandardMs,
                        easing = LiteBoxMotion.EmphasizedDecelerate,
                    ),
                ) + fadeIn(
                    animationSpec = tween(
                        durationMillis = LiteBoxMotion.StandardMs,
                        easing = LiteBoxMotion.EmphasizedDecelerate,
                    ),
                ),
                exit = shrinkVertically(
                    animationSpec = tween(
                        durationMillis = LiteBoxMotion.ExitMs,
                        easing = LiteBoxMotion.EmphasizedAccelerate,
                    ),
                ) + fadeOut(
                    animationSpec = tween(
                        durationMillis = LiteBoxMotion.ExitMs,
                        easing = LiteBoxMotion.EmphasizedAccelerate,
                    ),
                ),
            ) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurface,
                    border = BorderStroke(0.75.dp, MaterialTheme.liteBoxColors.frostedBorder),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 14.dp, top = 6.dp, end = 6.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            painter = painterResource(CoreUiR.drawable.ic_litebox_reorder),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = stringResource(R.string.admin_home_reorder_active),
                            style = MaterialTheme.typography.labelLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier
                                .weight(1f)
                                .semantics { liveRegion = LiveRegionMode.Polite },
                        )
                        FilledTonalButton(
                            onClick = { onEvent(AdminHomeEvent.ToggleReorderMode) },
                            shape = RoundedCornerShape(12.dp),
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(text = stringResource(R.string.admin_home_reorder_done))
                        }
                    }
                }
            }

            if (state.tags.isNotEmpty()) {
                LazyRow(
                    modifier = Modifier
                        .fillMaxWidth()
                        .selectableGroup(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    item(key = "tag_all") {
                        HomeTagFilterChip(
                            label = stringResource(R.string.admin_home_tag_all),
                            selected = state.selectedTagId == null,
                            onClick = { onEvent(AdminHomeEvent.SelectTagFilter(null)) },
                        )
                    }
                    items(
                        items = state.tags,
                        key = { it.tag.id },
                    ) { summary ->
                        val isSelected = state.selectedTagId == summary.tag.id
                        HomeTagFilterChip(
                            label = stringResource(
                                R.string.admin_home_tag_chip_label,
                                summary.tag.name,
                                summary.liteAppCount,
                            ),
                            selected = isSelected,
                            onClick = {
                                onEvent(AdminHomeEvent.SelectTagFilter(if (isSelected) null else summary.tag.id))
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HomeHeaderControls(
    state: AdminHomeUiState,
    sortMenuExpanded: Boolean,
    onSortMenuExpandedChange: (Boolean) -> Unit,
    onEvent: (AdminHomeEvent) -> Unit,
) {
    val isGrid = state.viewMode == LiteAppsViewMode.GRID
    HomeHeaderIconControl(
        iconRes = if (isGrid) CoreUiR.drawable.ic_litebox_list_view else CoreUiR.drawable.ic_litebox_grid_view,
        contentDescription = stringResource(
            if (isGrid) R.string.admin_home_switch_to_list_cd else R.string.admin_home_switch_to_grid_cd,
        ),
        active = false,
        enabled = true,
        onClick = { onEvent(AdminHomeEvent.ToggleViewMode) },
    )

    Box {
        val sortLabel = stringResource(sortOrderLabelRes(state.sortOrder))
        HomeHeaderIconControl(
            iconRes = CoreUiR.drawable.ic_litebox_sort,
            contentDescription = stringResource(R.string.admin_home_sort_button, sortLabel),
            active = sortMenuExpanded,
            enabled = true,
            onClick = { onSortMenuExpandedChange(true) },
        )

        DropdownMenu(
            expanded = sortMenuExpanded,
            onDismissRequest = { onSortMenuExpandedChange(false) },
            shape = RoundedCornerShape(16.dp),
            containerColor = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(0.75.dp, MaterialTheme.liteBoxColors.frostedBorder),
        ) {
            for (order in LiteAppsSortOrder.entries) {
                val isSelected = state.sortOrder == order
                DropdownMenuItem(
                    text = { Text(text = stringResource(sortOrderLabelRes(order))) },
                    trailingIcon = if (isSelected) {
                        {
                            Icon(
                                painter = painterResource(CoreUiR.drawable.ic_litebox_check),
                                contentDescription = stringResource(CoreUiR.string.litebox_selected),
                            )
                        }
                    } else {
                        null
                    },
                    onClick = {
                        onSortMenuExpandedChange(false)
                        onEvent(AdminHomeEvent.SelectSortOrder(order))
                    },
                    modifier = Modifier
                        .heightIn(min = 48.dp)
                        .semantics { selected = isSelected },
                )
            }
        }
    }

    HomeHeaderIconControl(
        iconRes = CoreUiR.drawable.ic_litebox_reorder,
        contentDescription = stringResource(
            if (state.isReorderMode) R.string.admin_home_reorder_done else R.string.admin_home_reorder_button,
        ),
        active = state.isReorderMode,
        enabled = state.canReorder,
        onClick = { onEvent(AdminHomeEvent.ToggleReorderMode) },
    )
}

@Composable
private fun HomeHeaderIconControl(
    @DrawableRes iconRes: Int,
    contentDescription: String,
    active: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val controlShape = remember { RoundedCornerShape(14.dp) }
    val containerColor by animateColorAsState(
        targetValue = if (active) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainer
        },
        animationSpec = tween(
            durationMillis = LiteBoxMotion.FastMs,
            easing = LiteBoxMotion.StandardEasing,
        ),
        label = "homeHeaderControlContainer",
    )
    val contentColor by animateColorAsState(
        targetValue = if (active) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        animationSpec = tween(
            durationMillis = LiteBoxMotion.FastMs,
            easing = LiteBoxMotion.StandardEasing,
        ),
        label = "homeHeaderControlContent",
    )

    Surface(
        modifier = Modifier
            .size(48.dp)
            .graphicsLayer { alpha = if (enabled) 1f else 0.38f }
            .clip(controlShape)
            .clickable(
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            ),
        shape = controlShape,
        color = containerColor,
        contentColor = contentColor,
        border = BorderStroke(0.75.dp, MaterialTheme.liteBoxColors.frostedBorder),
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = contentDescription,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

@Composable
private fun HomeTagFilterChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val chipShape = remember { RoundedCornerShape(10.dp) }
    val interactionSource = remember { MutableInteractionSource() }
    val containerColor by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.primaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainer
        },
        animationSpec = tween(
            durationMillis = LiteBoxMotion.FastMs,
            easing = LiteBoxMotion.StandardEasing,
        ),
        label = "homeTagChipContainer",
    )
    val contentColor by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.onPrimaryContainer
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
        animationSpec = tween(
            durationMillis = LiteBoxMotion.FastMs,
            easing = LiteBoxMotion.StandardEasing,
        ),
        label = "homeTagChipContent",
    )
    val borderColor by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
        } else {
            MaterialTheme.liteBoxColors.frostedBorder
        },
        animationSpec = tween(
            durationMillis = LiteBoxMotion.FastMs,
            easing = LiteBoxMotion.StandardEasing,
        ),
        label = "homeTagChipBorder",
    )

    Box(
        modifier = Modifier
            .widthIn(min = 48.dp)
            .heightIn(min = 48.dp)
            .selectable(
                selected = selected,
                interactionSource = interactionSource,
                indication = null,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .semantics { this.selected = selected }
            .padding(vertical = 4.dp)
            .clip(chipShape)
            .indication(interactionSource, ripple())
            .background(color = containerColor, shape = chipShape)
            .border(width = 0.75.dp, color = borderColor, shape = chipShape)
            .heightIn(min = 40.dp)
            .padding(horizontal = 12.dp, vertical = 8.dp),
        contentAlignment = Alignment.Center,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelMedium,
            color = contentColor,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HomeGridLiteAppCard(
    item: HomeLiteAppItemUi,
    isReorderMode: Boolean,
    isAtFirst: Boolean,
    isAtLast: Boolean,
    onEvent: (AdminHomeEvent) -> Unit,
    modifier: Modifier = Modifier,
    showFolderBadge: Boolean = false,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val moreActionsCd = stringResource(R.string.admin_home_more_actions_cd, item.liteApp.name)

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
                    onClick = { onEvent(AdminHomeEvent.OpenLiteApp(item.liteApp.key)) },
                    onLongClick = { onEvent(AdminHomeEvent.OpenLiteAppActions(item.liteApp.key)) },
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
                    LiteAppIconAvatar(
                        name = item.liteApp.name,
                        themeColorHex = item.liteApp.themeColorHex,
                        iconFile = item.iconFile,
                        size = HOME_GRID_AVATAR_SIZE_DP,
                        iconVersion = item.iconVersion,
                    )
                }
                if (!isReorderMode) {
                    IconButton(
                        onClick = { onEvent(AdminHomeEvent.OpenLiteAppActions(item.liteApp.key)) },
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
                    text = item.liteApp.name,
                    style = MaterialTheme.typography.titleSmall,
                    textAlign = TextAlign.Start,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                SandboxBadge(
                    sandboxId = item.sandboxId,
                    customProfile = item.customProfile,
                    customLabel = item.sandboxLabel,
                    compact = true,
                )
                if (showFolderBadge && item.folderName != null) {
                    HomeLiteAppFolderBadge(folderName = item.folderName)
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
                        itemLabel = item.liteApp.name,
                        isAtFirst = isAtFirst,
                        isAtLast = isAtLast,
                        onMoveUp = { onEvent(AdminHomeEvent.MoveHomeEntry(HomeEntryKey.LiteApp(item.liteApp.key), moveUp = true)) },
                        onMoveDown = { onEvent(AdminHomeEvent.MoveHomeEntry(HomeEntryKey.LiteApp(item.liteApp.key), moveUp = false)) },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HomeListLiteAppCard(
    item: HomeLiteAppItemUi,
    isReorderMode: Boolean,
    isAtFirst: Boolean,
    isAtLast: Boolean,
    onEvent: (AdminHomeEvent) -> Unit,
    modifier: Modifier = Modifier,
    showFolderBadge: Boolean = false,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val moreActionsCd = stringResource(R.string.admin_home_more_actions_cd, item.liteApp.name)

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
                        onClick = { onEvent(AdminHomeEvent.OpenLiteApp(item.liteApp.key)) },
                        onLongClick = { onEvent(AdminHomeEvent.OpenLiteAppActions(item.liteApp.key)) },
                    )
                    .padding(horizontal = 14.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                LiteAppIconAvatar(
                    name = item.liteApp.name,
                    themeColorHex = item.liteApp.themeColorHex,
                    iconFile = item.iconFile,
                    size = 46.dp,
                    iconVersion = item.iconVersion,
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = item.liteApp.name,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = item.liteApp.startUrl,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    SandboxBadge(
                        sandboxId = item.sandboxId,
                        customProfile = item.customProfile,
                        customLabel = item.sandboxLabel,
                        compact = true,
                    )
                    if (showFolderBadge && item.folderName != null) {
                        HomeLiteAppFolderBadge(folderName = item.folderName)
                    }
                }
            }

            if (isReorderMode) {
                AdminReorderButtons(
                    itemLabel = item.liteApp.name,
                    isAtFirst = isAtFirst,
                    isAtLast = isAtLast,
                    onMoveUp = { onEvent(AdminHomeEvent.MoveHomeEntry(HomeEntryKey.LiteApp(item.liteApp.key), moveUp = true)) },
                    onMoveDown = { onEvent(AdminHomeEvent.MoveHomeEntry(HomeEntryKey.LiteApp(item.liteApp.key), moveUp = false)) },
                    modifier = Modifier.padding(end = 4.dp),
                )
            } else {
                IconButton(
                    onClick = { onEvent(AdminHomeEvent.OpenLiteAppActions(item.liteApp.key)) },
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
private fun ActiveSandboxesPill(
    activeCount: Int,
    enabled: Boolean,
    onOpenSandboxes: () -> Unit,
    onCloseAll: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val pillShape = remember { RoundedCornerShape(16.dp) }
    val leftClickShape = remember { RoundedCornerShape(topStart = 16.dp, bottomStart = 16.dp) }

    Surface(
        modifier = modifier
            .clip(pillShape)
            .liteBoxLCornerAccent(
                color = MaterialTheme.colorScheme.primary,
                cornerRadius = 16.dp,
            ),
        shape = pillShape,
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(0.75.dp, MaterialTheme.liteBoxColors.frostedBorder),
        shadowElevation = 4.dp,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .weight(1f, fill = false)
                    .heightIn(min = 48.dp)
                    .clip(leftClickShape)
                    .clickable(
                        enabled = enabled,
                        role = Role.Button,
                        onClick = onOpenSandboxes,
                    )
                    .padding(start = 14.dp, end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    painter = painterResource(CoreUiR.drawable.ic_litebox_sandbox_circle),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
                Text(
                    text = pluralStringResource(
                        R.plurals.admin_active_tasks_count,
                        activeCount,
                        activeCount,
                    ),
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
            TextButton(
                onClick = onCloseAll,
                enabled = enabled,
                modifier = Modifier
                    .heightIn(min = 48.dp)
                    .padding(end = 4.dp),
            ) {
                Text(text = stringResource(R.string.admin_home_close_all_tasks))
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HomeEmptyActions(
    onCreateLiteApp: () -> Unit,
    onOpenLibrary: () -> Unit,
) {
    val buttonShape = remember { RoundedCornerShape(14.dp) }
    Spacer(modifier = Modifier.height(4.dp))
    FlowRow(
        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Button(
            onClick = onCreateLiteApp,
            shape = buttonShape,
            modifier = Modifier.heightIn(min = 48.dp),
        ) {
            Text(text = stringResource(R.string.admin_home_empty_create))
        }
        OutlinedButton(
            onClick = onOpenLibrary,
            shape = buttonShape,
            modifier = Modifier.heightIn(min = 48.dp),
        ) {
            Text(text = stringResource(R.string.admin_home_empty_library))
        }
    }
}

@StringRes
private fun sortOrderLabelRes(order: LiteAppsSortOrder): Int = when (order) {
    LiteAppsSortOrder.MANUAL -> R.string.admin_home_sort_manual
    LiteAppsSortOrder.ALPHABETICAL -> R.string.admin_home_sort_alphabetical
    LiteAppsSortOrder.SANDBOX -> R.string.admin_home_sort_sandbox
}
