package ai.id.vasperalabs.litebox.feature.admin.ui

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ai.id.vasperalabs.litebox.core.ui.components.liteBoxPressScale
import ai.id.vasperalabs.litebox.core.ui.motion.LiteBoxMotion
import ai.id.vasperalabs.litebox.feature.admin.R
import ai.id.vasperalabs.litebox.feature.admin.home.AdminHomeEvent
import ai.id.vasperalabs.litebox.feature.admin.home.AdminHomeUiState
import ai.id.vasperalabs.litebox.feature.admin.home.TagSummaryUi
import ai.id.vasperalabs.litebox.core.ui.R as CoreUiR

/** Global Tags management screen supporting Create, Rename, Delete, and accessible 48dp Up/Down reordering. */
@Composable
fun TagsSettingsScreen(
    state: AdminHomeUiState,
    onBack: () -> Unit,
    onEvent: (AdminHomeEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val fabInteraction = remember { MutableInteractionSource() }
    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            AdminTopBar(
                title = stringResource(R.string.admin_tags_title),
                onBack = onBack,
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = { onEvent(AdminHomeEvent.OpenCreateTag) },
                interactionSource = fabInteraction,
                shape = RoundedCornerShape(16.dp),
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.liteBoxPressScale(fabInteraction),
            ) {
                Icon(
                    painter = painterResource(CoreUiR.drawable.ic_litebox_add),
                    contentDescription = stringResource(R.string.admin_tags_add_cd),
                )
            }
        },
    ) { innerPadding ->
        if (state.tags.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
                    .padding(16.dp),
            ) {
                AdminEmptyStateCard(
                    iconRes = CoreUiR.drawable.ic_litebox_tag,
                    title = stringResource(R.string.admin_tags_empty_title),
                    body = stringResource(R.string.admin_tags_empty_body),
                    actions = {
                        Spacer(modifier = Modifier.height(4.dp))
                        FilledTonalButton(
                            onClick = { onEvent(AdminHomeEvent.OpenCreateTag) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(text = stringResource(R.string.admin_tags_add_button))
                        }
                    },
                )
            }
        } else {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = 16.dp,
                    bottom = 88.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                itemsIndexed(
                    items = state.tags,
                    key = { _, summary -> summary.tag.id },
                ) { index, summary ->
                    TagSummaryRowCard(
                        summary = summary,
                        isAtFirst = index == 0,
                        isAtLast = index == state.tags.lastIndex,
                        onMoveUp = { onEvent(AdminHomeEvent.MoveTag(summary.tag.id, moveUp = true)) },
                        onMoveDown = { onEvent(AdminHomeEvent.MoveTag(summary.tag.id, moveUp = false)) },
                        onRename = { onEvent(AdminHomeEvent.OpenRenameTag(summary.tag.id)) },
                        onDelete = { onEvent(AdminHomeEvent.RequestDeleteTag(summary.tag.id)) },
                        modifier = Modifier.animateItem(placementSpec = LiteBoxMotion.GentleSpring),
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TagSummaryRowCard(
    summary: TagSummaryUi,
    isAtFirst: Boolean,
    isAtLast: Boolean,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onRename: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    AdminGroupCard(modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, top = 12.dp, end = 8.dp, bottom = 6.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(end = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    painter = painterResource(CoreUiR.drawable.ic_litebox_tag),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(modifier = Modifier.width(12.dp))
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = summary.tag.name,
                        style = MaterialTheme.typography.titleMedium,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = pluralStringResource(
                            R.plurals.admin_tag_assigned_apps,
                            summary.liteAppCount,
                            summary.liteAppCount,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                AdminReorderButtons(
                    itemLabel = summary.tag.name,
                    isAtFirst = isAtFirst,
                    isAtLast = isAtLast,
                    onMoveUp = onMoveUp,
                    onMoveDown = onMoveDown,
                )

                IconButton(
                    onClick = onRename,
                    modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                ) {
                    Icon(
                        painter = painterResource(CoreUiR.drawable.ic_litebox_edit),
                        contentDescription = stringResource(R.string.admin_tags_rename_cd, summary.tag.name),
                    )
                }

                IconButton(
                    onClick = onDelete,
                    modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                ) {
                    Icon(
                        painter = painterResource(CoreUiR.drawable.ic_litebox_delete),
                        contentDescription = stringResource(R.string.admin_tags_delete_cd, summary.tag.name),
                        tint = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
    }
}
