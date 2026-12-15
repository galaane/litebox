package ai.id.vasperalabs.litebox.core.ui.blocker

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ai.id.vasperalabs.litebox.core.model.BlockList
import ai.id.vasperalabs.litebox.core.model.BlockListSource
import ai.id.vasperalabs.litebox.core.ui.R
import ai.id.vasperalabs.litebox.core.ui.components.LiteBoxGroupCard
import ai.id.vasperalabs.litebox.core.ui.components.LiteBoxInsetDivider
import ai.id.vasperalabs.litebox.core.ui.components.LiteBoxModalFrame
import java.text.DateFormat
import java.text.NumberFormat
import java.util.Date

/**
 * Reusable Content Blocker catalog UI shared between Lite-App settings and global Admin settings.
 * Displays global scope notice, active host summary, sync/add controls, inline errors, and toggleable rows.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun BlockListCatalogSection(
    blockLists: List<BlockList>,
    blockedHostCount: Long,
    lastFetchedMs: Long,
    isSyncing: Boolean,
    errorMessage: String?,
    onRefresh: () -> Unit,
    onToggleEnabled: (id: Long, enabled: Boolean) -> Unit,
    onRequestAddList: () -> Unit,
    onRequestDeleteList: (BlockList) -> Unit,
    onDismissError: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val integerFormatter = remember { NumberFormat.getIntegerInstance() }
    val dateFormatter = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
    val formattedHostCount = remember(blockedHostCount) {
        integerFormatter.format(blockedHostCount.coerceAtLeast(0L))
    }
    val formattedLastSynced = remember(lastFetchedMs) {
        if (lastFetchedMs > 0L) dateFormatter.format(Date(lastFetchedMs)) else null
    }
    val rowFormattedMetadata = remember(blockLists, integerFormatter, dateFormatter) {
        blockLists.map { blockList ->
            val hostCountText = blockList.hostCount?.takeIf { it >= 0L }?.let(integerFormatter::format)
            val updatedAtText = blockList.updatedAtMs?.takeIf { it > 0L }?.let { ts ->
                dateFormatter.format(Date(ts))
            }
            hostCountText to updatedAtText
        }
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        ) {
            Text(
                text = stringResource(R.string.blocklist_global_scope_note),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(horizontal = 14.dp, vertical = 10.dp),
            )
        }

        LiteBoxGroupCard {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Text(
                    text = stringResource(R.string.blocklist_active_hosts_count, formattedHostCount),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )

                Text(
                    text = stringResource(
                        R.string.blocklist_last_synced,
                        formattedLastSynced ?: stringResource(R.string.blocklist_never_synced),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                if (isSyncing) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }

                FlowRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilledTonalButton(
                        onClick = onRefresh,
                        enabled = !isSyncing,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_litebox_refresh),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = if (isSyncing) {
                                stringResource(R.string.blocklist_syncing)
                            } else {
                                stringResource(R.string.blocklist_refresh)
                            },
                        )
                    }

                    OutlinedButton(
                        onClick = onRequestAddList,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_litebox_add),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(text = stringResource(R.string.blocklist_add_button))
                    }
                }
            }
        }

        if (errorMessage != null) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                color = MaterialTheme.colorScheme.errorContainer,
                contentColor = MaterialTheme.colorScheme.onErrorContainer,
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 14.dp, top = 8.dp, end = 6.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_litebox_warning),
                        contentDescription = null,
                        modifier = Modifier.size(20.dp),
                    )
                    Spacer(modifier = Modifier.width(10.dp))
                    Text(
                        text = errorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier
                            .weight(1f)
                            .semantics { liveRegion = LiveRegionMode.Polite },
                    )
                    TextButton(
                        onClick = onDismissError,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(text = stringResource(R.string.dismiss))
                    }
                }
            }
        }

        if (blockLists.isEmpty()) {
            Text(
                text = stringResource(R.string.blocklist_empty_state),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(vertical = 8.dp),
            )
        } else {
            LiteBoxGroupCard {
                blockLists.forEachIndexed { index, blockList ->
                    val (hostCountText, updatedAtText) = rowFormattedMetadata[index]
                    key(blockList.id) {
                        if (index > 0) {
                            LiteBoxInsetDivider(hasLeadingIcon = false)
                        }
                        BlockListRow(
                            blockList = blockList,
                            hostCountText = hostCountText,
                            updatedAtText = updatedAtText,
                            onToggleEnabled = { enabled -> onToggleEnabled(blockList.id, enabled) },
                            onRequestDelete = { onRequestDeleteList(blockList) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun BlockListRow(
    blockList: BlockList,
    hostCountText: String?,
    updatedAtText: String?,
    onToggleEnabled: (Boolean) -> Unit,
    onRequestDelete: () -> Unit,
) {
    val isUserList = blockList.source == BlockListSource.USER
    val hostLabel = hostCountText?.let { countText ->
        stringResource(R.string.blocklist_hosts_entry_count, countText)
    }
    val updatedLabel = updatedAtText?.let { timestampText ->
        stringResource(R.string.blocklist_updated_prefix, timestampText)
    }
    val metadataSummary = remember(hostLabel, updatedLabel) {
        listOfNotNull(hostLabel, updatedLabel).joinToString(" · ")
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Row(
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp)
                .toggleable(
                    value = blockList.enabled,
                    role = Role.Switch,
                    onValueChange = onToggleEnabled,
                )
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = blockList.name,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false),
                    )
                    BlockListSourceChip(isUserList = isUserList)
                }

                if (metadataSummary.isNotEmpty()) {
                    Text(
                        text = metadataSummary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                Text(
                    text = blockList.sourceUrl,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }

            Spacer(modifier = Modifier.width(12.dp))

            Switch(
                checked = blockList.enabled,
                onCheckedChange = null,
            )
        }

        if (isUserList) {
            IconButton(
                onClick = onRequestDelete,
                modifier = Modifier
                    .padding(end = 4.dp)
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp),
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_litebox_delete),
                    contentDescription = stringResource(R.string.blocklist_delete_cd, blockList.name),
                    tint = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun BlockListSourceChip(isUserList: Boolean) {
    val containerColor = if (isUserList) {
        MaterialTheme.colorScheme.tertiaryContainer
    } else {
        MaterialTheme.colorScheme.surfaceContainerHighest
    }
    val contentColor = if (isUserList) {
        MaterialTheme.colorScheme.onTertiaryContainer
    } else {
        MaterialTheme.colorScheme.onSurfaceVariant
    }
    val label = if (isUserList) {
        stringResource(R.string.blocklist_source_custom)
    } else {
        stringResource(R.string.blocklist_source_bundled)
    }

    Surface(
        shape = RoundedCornerShape(8.dp),
        color = containerColor,
        contentColor = contentColor,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}

/** In-window modal dialog for adding a custom HTTPS or loopback hosts blocklist URL. */
@Composable
fun AddBlockListModal(
    name: String,
    url: String,
    validationError: String?,
    isSubmitting: Boolean,
    onNameChange: (String) -> Unit,
    onUrlChange: (String) -> Unit,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    backHandlerEnabled: Boolean = true,
) {
    LiteBoxModalFrame(
        title = stringResource(R.string.add_blocklist_title),
        onDismiss = onDismiss,
        modifier = modifier,
        backHandlerEnabled = backHandlerEnabled,
        actions = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(text = stringResource(R.string.cancel))
            }
            FilledTonalButton(
                onClick = onConfirm,
                enabled = !isSubmitting,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(
                    text = if (isSubmitting) {
                        stringResource(R.string.add_blocklist_adding)
                    } else {
                        stringResource(R.string.add_blocklist_confirm)
                    },
                )
            }
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            OutlinedTextField(
                value = name,
                onValueChange = onNameChange,
                enabled = !isSubmitting,
                singleLine = true,
                label = { Text(text = stringResource(R.string.add_blocklist_name_label)) },
                placeholder = { Text(text = stringResource(R.string.add_blocklist_name_placeholder)) },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                modifier = Modifier.fillMaxWidth(),
            )

            OutlinedTextField(
                value = url,
                onValueChange = onUrlChange,
                enabled = !isSubmitting,
                singleLine = true,
                isError = validationError != null,
                label = { Text(text = stringResource(R.string.add_blocklist_url_label)) },
                placeholder = { Text(text = stringResource(R.string.add_blocklist_url_placeholder)) },
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(
                    onDone = { if (!isSubmitting) onConfirm() },
                ),
                modifier = Modifier.fillMaxWidth(),
            )

            if (validationError != null) {
                Text(
                    text = validationError,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }

            if (isSubmitting) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        }
    }
}
