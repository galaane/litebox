package ai.id.vasperalabs.litebox.feature.admin.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import ai.id.vasperalabs.litebox.core.ui.components.LiteBoxInsetDivider
import ai.id.vasperalabs.litebox.feature.admin.R
import ai.id.vasperalabs.litebox.feature.admin.settings.GlobalSettingsEvent
import ai.id.vasperalabs.litebox.feature.admin.settings.GlobalSettingsUiState
import java.text.NumberFormat
import ai.id.vasperalabs.litebox.core.ui.R as CoreUiR

/** Local-only Diagnostics screen showing versions, PSL check, DB counts/sizes, cache, WorkManager, and VACUUM. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun DebugScreen(
    state: GlobalSettingsUiState,
    onBack: () -> Unit,
    onOpenMaterialYouColors: () -> Unit,
    onEvent: (GlobalSettingsEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val diag = state.diagnostics
    val integerFormatter = remember { NumberFormat.getIntegerInstance() }
    val sortedDbSizes = remember(diag.dbFileSizesBytes) {
        diag.dbFileSizesBytes.entries.sortedBy { it.key }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            AdminTopBar(
                title = stringResource(R.string.admin_debug_title),
                onBack = onBack,
                actions = {
                    IconButton(
                        onClick = { onEvent(GlobalSettingsEvent.RefreshDebugDiagnostics) },
                        enabled = !diag.isLoading && !diag.isVacuuming,
                        modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                    ) {
                        Icon(
                            painter = painterResource(CoreUiR.drawable.ic_litebox_refresh),
                            contentDescription = stringResource(R.string.admin_debug_refresh_cd),
                        )
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            if (diag.isLoading || diag.isVacuuming) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                item(key = "versions_core") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        AdminSectionHeader(title = stringResource(R.string.admin_debug_versions_section))
                        AdminGroupCard {
                            AdminKeyValueRow(
                                label = stringResource(R.string.admin_debug_app_version),
                                value = "${diag.appVersionName.ifBlank { "—" }} (${diag.appVersionCode})",
                            )
                            LiteBoxInsetDivider(hasLeadingIcon = false)
                            AdminKeyValueRow(
                                label = stringResource(R.string.admin_debug_rust_version),
                                value = diag.rustCoreVersion.ifBlank { "—" },
                            )
                            LiteBoxInsetDivider(hasLeadingIcon = false)
                            AdminKeyValueRow(
                                label = stringResource(R.string.admin_debug_psl_sample),
                                value = diag.pslSampleResult.ifBlank { "—" },
                            )
                            LiteBoxInsetDivider(hasLeadingIcon = false)
                            AdminKeyValueRow(
                                label = stringResource(R.string.admin_debug_launches),
                                value = integerFormatter.format(diag.timesLaunched),
                            )
                        }
                    }
                }

                item(key = "db_counts") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        AdminSectionHeader(title = stringResource(R.string.admin_debug_counts_section))
                        AdminGroupCard {
                            AdminKeyValueRow(
                                label = stringResource(R.string.admin_debug_lite_apps_count),
                                value = integerFormatter.format(diag.liteAppCount),
                            )
                            LiteBoxInsetDivider(hasLeadingIcon = false)
                            AdminKeyValueRow(
                                label = stringResource(R.string.admin_debug_endpoints_count),
                                value = integerFormatter.format(diag.endpointCount),
                            )
                            LiteBoxInsetDivider(hasLeadingIcon = false)
                            AdminKeyValueRow(
                                label = stringResource(R.string.admin_debug_tags_count),
                                value = integerFormatter.format(diag.tagCount),
                            )
                            LiteBoxInsetDivider(hasLeadingIcon = false)
                            AdminKeyValueRow(
                                label = stringResource(R.string.admin_debug_unread_entries_count),
                                value = integerFormatter.format(diag.unacknowledgedEntryCount),
                            )
                            LiteBoxInsetDivider(hasLeadingIcon = false)
                            AdminKeyValueRow(
                                label = stringResource(R.string.admin_debug_blocklists_count),
                                value = integerFormatter.format(diag.blockListCount),
                            )
                            LiteBoxInsetDivider(hasLeadingIcon = false)
                            AdminKeyValueRow(
                                label = stringResource(R.string.admin_debug_blocked_hosts_count),
                                value = integerFormatter.format(diag.blockedHostCount),
                            )
                            LiteBoxInsetDivider(hasLeadingIcon = false)
                            AdminKeyValueRow(
                                label = stringResource(R.string.admin_debug_ua_presets_count),
                                value = integerFormatter.format(diag.userAgentPresetCount),
                            )
                        }
                    }
                }

                item(key = "storage_files") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        AdminSectionHeader(title = stringResource(R.string.admin_debug_storage_section))
                        AdminGroupCard {
                            AdminKeyValueRow(
                                label = stringResource(R.string.admin_debug_total_cache),
                                value = formatByteSize(diag.totalCacheBytes),
                            )
                            LiteBoxInsetDivider(hasLeadingIcon = false)
                            AdminKeyValueRow(
                                label = stringResource(R.string.admin_debug_icon_files),
                                value = integerFormatter.format(diag.iconFileCount),
                            )
                            if (sortedDbSizes.isEmpty()) {
                                LiteBoxInsetDivider(hasLeadingIcon = false)
                                Text(
                                    text = stringResource(R.string.admin_debug_db_sizes_empty),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 10.dp),
                                )
                            } else {
                                sortedDbSizes.forEach { (dbName, sizeBytes) ->
                                    LiteBoxInsetDivider(hasLeadingIcon = false)
                                    AdminKeyValueRow(
                                        label = dbName,
                                        value = formatByteSize(sizeBytes),
                                    )
                                }
                            }
                        }
                    }
                }

                item(key = "workmanager") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        AdminSectionHeader(title = stringResource(R.string.admin_debug_work_section))
                        AdminGroupCard {
                            if (diag.periodicWorkStatuses.isEmpty()) {
                                Text(
                                    text = stringResource(R.string.admin_debug_work_empty),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
                                )
                            } else {
                                diag.periodicWorkStatuses.forEachIndexed { index, status ->
                                    if (index > 0) LiteBoxInsetDivider(hasLeadingIcon = false)
                                    AdminKeyValueRow(
                                        label = status.workName,
                                        value = status.stateLabel,
                                    )
                                }
                            }
                        }
                    }
                }

                item(key = "tools_actions") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        AdminSectionHeader(title = stringResource(R.string.admin_debug_actions_section))
                        FlowRow(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            FilledTonalButton(
                                onClick = { onEvent(GlobalSettingsEvent.CompactDatabase) },
                                enabled = !diag.isVacuuming && !diag.isLoading,
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Icon(
                                    painter = painterResource(CoreUiR.drawable.ic_litebox_cleaning),
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = stringResource(
                                        if (diag.isVacuuming) {
                                            R.string.admin_debug_compacting_db
                                        } else {
                                            R.string.admin_debug_compact_db
                                        },
                                    ),
                                )
                            }

                            OutlinedButton(
                                onClick = { onEvent(GlobalSettingsEvent.RefreshDebugDiagnostics) },
                                enabled = !diag.isLoading && !diag.isVacuuming,
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Icon(
                                    painter = painterResource(CoreUiR.drawable.ic_litebox_refresh),
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(text = stringResource(R.string.admin_action_refresh))
                            }

                            OutlinedButton(
                                onClick = onOpenMaterialYouColors,
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Icon(
                                    painter = painterResource(CoreUiR.drawable.ic_litebox_palette),
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(text = stringResource(R.string.admin_debug_material_you_colors))
                            }
                        }
                    }
                }
            }
        }
    }
}
