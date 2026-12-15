package ai.id.vasperalabs.litebox.feature.admin.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import ai.id.vasperalabs.litebox.core.model.OutboundContainmentMode
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.ui.components.LiteBoxInsetDivider
import ai.id.vasperalabs.litebox.core.ui.sandbox.SandboxBadge
import ai.id.vasperalabs.litebox.feature.admin.R
import ai.id.vasperalabs.litebox.feature.admin.settings.CustomSandboxProfileUi
import ai.id.vasperalabs.litebox.feature.admin.settings.GlobalSettingsEvent
import ai.id.vasperalabs.litebox.feature.admin.settings.GlobalSettingsUiState
import ai.id.vasperalabs.litebox.feature.admin.settings.SandboxItemUi
import ai.id.vasperalabs.litebox.feature.admin.settings.SandboxPolicySummaryUi
import ai.id.vasperalabs.litebox.core.ui.R as CoreUiR

/** Lists isolation sandboxes, custom containers, SAF JSON backup, governance controls, and policies. */
@Composable
fun SandboxSettingsScreen(
    state: GlobalSettingsUiState,
    onBack: () -> Unit,
    onEvent: (GlobalSettingsEvent) -> Unit,
    modifier: Modifier = Modifier,
    onOpenSandboxPolicy: (SandboxId) -> Unit = {},
) {
    val hasBackgroundColoredProcess = state.sandboxes.any { item ->
        item.sandbox.colorName != null && item.isProcessRunning && !item.isProcessForeground
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            AdminTopBar(
                title = stringResource(R.string.admin_sandboxes_title),
                onBack = onBack,
                actions = {
                    IconButton(
                        onClick = { onEvent(GlobalSettingsEvent.RefreshSandboxes) },
                        enabled = !state.isLoadingSandboxes && !state.isReapingIdleSandboxes,
                        modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                    ) {
                        Icon(
                            painter = painterResource(CoreUiR.drawable.ic_litebox_refresh),
                            contentDescription = stringResource(R.string.admin_sandboxes_refresh_cd),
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
            if (state.isLoadingSandboxes || state.isReapingIdleSandboxes || state.isTransferringSandboxConfig) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item(key = "active_tasks_summary") {
                    GovernanceSummaryCard(
                        totalActiveTasks = state.totalActiveBrowserTasks,
                        totalRunningProcesses = state.totalRunningSandboxProcesses,
                        totalRunningRssBytes = state.totalRunningRssBytes,
                        maxConcurrentProcesses = state.sandboxMaxConcurrentProcesses,
                        idleTimeoutMinutes = state.sandboxIdleTimeoutMinutes,
                        isReapingIdle = state.isReapingIdleSandboxes,
                        canReapIdle = hasBackgroundColoredProcess && !state.isReapingIdleSandboxes,
                        onOpenMaxProcessesPicker = {
                            onEvent(GlobalSettingsEvent.OpenMaxSandboxProcessesPicker)
                        },
                        onOpenIdleTimeoutPicker = {
                            onEvent(GlobalSettingsEvent.OpenSandboxIdleTimeoutPicker)
                        },
                        onReapIdle = { onEvent(GlobalSettingsEvent.ReapIdleSandboxProcesses) },
                        onCloseAll = { onEvent(GlobalSettingsEvent.CloseAllBrowserTasks) },
                    )
                }

                item(key = "sandbox_config_backup") {
                    SandboxConfigTransferCard(
                        isTransferring = state.isTransferringSandboxConfig,
                        onExport = { onEvent(GlobalSettingsEvent.RequestExportSandboxConfig) },
                        onImport = { onEvent(GlobalSettingsEvent.RequestImportSandboxConfig) },
                    )
                }

                item(key = "custom_containers_header") {
                    CustomContainersHeader(
                        supportsMultiProfile = state.supportsMultiProfile,
                        canCreate = state.customProfiles.size < SandboxId.MAX_CUSTOM_PROFILES,
                        onCreate = { onEvent(GlobalSettingsEvent.OpenCreateCustomProfileModal) },
                    )
                }

                if (state.customProfiles.isEmpty()) {
                    item(key = "custom_containers_empty") {
                        AdminEmptyStateCard(
                            iconRes = CoreUiR.drawable.ic_litebox_sandbox_circle,
                            title = stringResource(R.string.admin_sandboxes_custom_section),
                            body = stringResource(R.string.admin_sandboxes_custom_empty),
                        )
                    }
                } else {
                    items(
                        items = state.customProfiles,
                        key = { "custom_${it.profile.profileId}" },
                    ) { customItem ->
                        CustomProfileRowCard(
                            item = customItem,
                            onToggleEnabled = { enabled ->
                                onEvent(
                                    GlobalSettingsEvent.SetCustomProfileEnabled(
                                        customItem.profile.profileId,
                                        enabled,
                                    ),
                                )
                            },
                            onOpenPolicies = {
                                onOpenSandboxPolicy(SandboxId.CustomProfile(customItem.profile.profileId))
                            },
                            onEdit = {
                                onEvent(GlobalSettingsEvent.OpenEditCustomProfileModal(customItem.profile))
                            },
                            onClearStorage = {
                                onEvent(GlobalSettingsEvent.RequestClearCustomProfileStorage(customItem.profile))
                            },
                            onDelete = {
                                onEvent(GlobalSettingsEvent.RequestDeleteCustomProfile(customItem.profile))
                            },
                        )
                    }
                }

                item(key = "os_sandboxes_header") {
                    AdminSectionHeader(title = stringResource(R.string.admin_sandboxes_os_section))
                }

                items(
                    items = state.sandboxes,
                    key = { it.sandbox.name },
                ) { item ->
                    SandboxRowCard(
                        item = item,
                        onToggleEnabled = { enabled ->
                            onEvent(GlobalSettingsEvent.SetSandboxEnabled(item.sandbox, enabled))
                        },
                        onOpenPolicies = { onOpenSandboxPolicy(SandboxId.BuiltIn(item.sandbox)) },
                        onRename = { onEvent(GlobalSettingsEvent.OpenRenameSandbox(item.sandbox)) },
                        onStopProcess = { onEvent(GlobalSettingsEvent.StopSandboxProcess(item.sandbox)) },
                        onCloseTasks = { onEvent(GlobalSettingsEvent.CloseSandboxTasks(item.sandbox)) },
                        onClearStorage = { onEvent(GlobalSettingsEvent.RequestClearSandboxStorage(item.sandbox)) },
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GovernanceSummaryCard(
    totalActiveTasks: Int,
    totalRunningProcesses: Int,
    totalRunningRssBytes: Long,
    maxConcurrentProcesses: Int,
    idleTimeoutMinutes: Int,
    isReapingIdle: Boolean,
    canReapIdle: Boolean,
    onOpenMaxProcessesPicker: () -> Unit,
    onOpenIdleTimeoutPicker: () -> Unit,
    onReapIdle: () -> Unit,
    onCloseAll: () -> Unit,
) {
    AdminGroupCard {
        Column(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Text(
                    text = stringResource(R.string.admin_sandboxes_summary_heading),
                    style = MaterialTheme.typography.titleMedium,
                )
                Text(
                    text = if (totalActiveTasks > 0) {
                        pluralStringResource(R.plurals.admin_active_tasks_count, totalActiveTasks, totalActiveTasks)
                    } else {
                        stringResource(R.string.admin_sandboxes_no_active_tasks)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
                Text(
                    text = if (totalRunningProcesses > 0) {
                        pluralStringResource(
                            R.plurals.admin_sandboxes_running_processes_summary,
                            totalRunningProcesses,
                            totalRunningProcesses,
                            formatByteSize(totalRunningRssBytes),
                        )
                    } else {
                        stringResource(R.string.admin_sandboxes_no_running_processes)
                    },
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }

            LiteBoxInsetDivider(hasLeadingIcon = false)
            AdminNavRow(
                title = stringResource(R.string.admin_sandboxes_max_processes_title),
                summary = formatMaxConcurrentProcessesLabel(maxConcurrentProcesses),
                onClick = onOpenMaxProcessesPicker,
            )
            LiteBoxInsetDivider(hasLeadingIcon = false)
            AdminNavRow(
                title = stringResource(R.string.admin_sandboxes_idle_timeout_title),
                summary = formatIdleTimeoutMinutesLabel(idleTimeoutMinutes),
                onClick = onOpenIdleTimeoutPicker,
            )
            LiteBoxInsetDivider(hasLeadingIcon = false)

            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(16.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onReapIdle,
                    enabled = canReapIdle,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        text = stringResource(
                            if (isReapingIdle) {
                                R.string.admin_sandboxes_reaping_idle
                            } else {
                                R.string.admin_sandboxes_reap_idle
                            },
                        ),
                    )
                }
                FilledTonalButton(
                    onClick = onCloseAll,
                    enabled = totalActiveTasks > 0,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(text = stringResource(R.string.admin_sandboxes_close_all_tasks))
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SandboxRowCard(
    item: SandboxItemUi,
    onToggleEnabled: (Boolean) -> Unit,
    onOpenPolicies: () -> Unit,
    onRename: () -> Unit,
    onStopProcess: () -> Unit,
    onCloseTasks: () -> Unit,
    onClearStorage: () -> Unit,
) {
    val processSuffix = if (item.sandbox.suffix.isEmpty()) ":main" else ":${item.sandbox.suffix}"
    val isIncognito = item.sandbox == Sandbox.INCOGNITO
    val isColored = item.sandbox.colorName != null
    val displayName = item.customLabel ?: item.sandbox.colorName ?: item.sandbox.name
    val processBadgeText = when {
        item.isProcessRunning && item.isProcessForeground -> item.processRssBytes?.let { rss ->
            stringResource(R.string.admin_sandboxes_process_foreground_ram, formatByteSize(rss))
        } ?: stringResource(R.string.admin_sandboxes_process_foreground)
        item.isProcessRunning -> item.processRssBytes?.let { rss ->
            stringResource(R.string.admin_sandboxes_process_running_ram, formatByteSize(rss))
        } ?: stringResource(R.string.admin_sandboxes_process_running)
        else -> stringResource(R.string.admin_sandboxes_process_stopped)
    }
    val canStopProcess = item.isProcessRunning && !item.isProcessForeground && item.sandbox != Sandbox.DEFAULT
    val canClearIncognito = (item.storageBytes ?: 0L) > 0L || item.activeTaskCount > 0 || item.isProcessRunning
    val showClearStorage = !isIncognito || canClearIncognito

    AdminGroupCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SandboxBadge(
                    sandboxId = SandboxId.BuiltIn(item.sandbox),
                    customLabel = item.customLabel,
                    isLocked = item.policySummary.requireAuth,
                    isEphemeral = item.policySummary.ephemeral,
                    hasProxy = item.policySummary.proxyScheme != null,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = stringResource(R.string.admin_sandboxes_process_suffix, processSuffix),
                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (isColored) {
                    val toggleCd = stringResource(R.string.admin_sandboxes_enable_switch_cd, displayName)
                    Switch(
                        checked = item.enabled,
                        onCheckedChange = onToggleEnabled,
                        modifier = Modifier.semantics { contentDescription = toggleCd },
                    )
                }
            }

            if (isColored && !item.enabled) {
                Text(
                    text = stringResource(R.string.admin_sandboxes_hidden_caption),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = pluralStringResource(
                        R.plurals.admin_sandbox_assigned_apps,
                        item.assignedLiteAppCount,
                        item.assignedLiteAppCount,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = pluralStringResource(
                        R.plurals.admin_active_tasks_count,
                        item.activeTaskCount,
                        item.activeTaskCount,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (item.activeTaskCount > 0) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
                Text(
                    text = processBadgeText,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (item.isProcessRunning) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
            }

            if (isIncognito) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            painter = painterResource(CoreUiR.drawable.ic_litebox_incognito),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = stringResource(R.string.admin_sandboxes_incognito_note),
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
                val residualText = when (val bytes = item.storageBytes) {
                    null -> stringResource(R.string.admin_sandboxes_storage_calculating)
                    0L -> stringResource(R.string.admin_sandboxes_incognito_clean)
                    else -> stringResource(R.string.admin_sandboxes_incognito_residual, formatByteSize(bytes))
                }
                Text(
                    text = residualText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                val storageText = item.storageBytes?.let { bytes ->
                    stringResource(R.string.admin_sandboxes_storage_size, formatByteSize(bytes))
                } ?: stringResource(R.string.admin_sandboxes_storage_calculating)
                Text(
                    text = storageText,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            PolicySummaryChipsRow(
                summary = item.policySummary,
                isIncognito = isIncognito,
            )

            if (item.isClearing) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onOpenPolicies,
                    enabled = !item.isClearing,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(text = stringResource(R.string.admin_sandboxes_policies_action))
                }

                if (isColored) {
                    OutlinedButton(
                        onClick = onRename,
                        enabled = !item.isClearing,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Icon(
                            painter = painterResource(CoreUiR.drawable.ic_litebox_edit),
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(text = stringResource(R.string.admin_action_rename))
                    }
                }

                if (canStopProcess) {
                    OutlinedButton(
                        onClick = onStopProcess,
                        enabled = !item.isClearing,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(text = stringResource(R.string.admin_sandboxes_stop_process))
                    }
                }

                if (item.activeTaskCount > 0) {
                    OutlinedButton(
                        onClick = onCloseTasks,
                        enabled = !item.isClearing,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(text = stringResource(R.string.admin_sandboxes_close_tasks))
                    }
                }

                if (showClearStorage) {
                    OutlinedButton(
                        onClick = onClearStorage,
                        enabled = !item.isClearing,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Icon(
                            painter = painterResource(CoreUiR.drawable.ic_litebox_cleaning),
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(
                                if (item.isClearing) {
                                    R.string.admin_sandboxes_clearing
                                } else {
                                    R.string.admin_sandboxes_clear_storage
                                },
                            ),
                        )
                    }
                }
            }
        }
    }
}

@Composable
internal fun formatMaxConcurrentProcessesLabel(limit: Int): String = when {
    limit <= 0 -> stringResource(R.string.admin_sandboxes_max_processes_unlimited)
    else -> pluralStringResource(R.plurals.admin_sandboxes_max_processes_count, limit, limit)
}

@Composable
internal fun formatIdleTimeoutMinutesLabel(minutes: Int): String = when {
    minutes <= 0 -> stringResource(R.string.admin_sandboxes_idle_timeout_disabled)
    minutes == 60 -> stringResource(R.string.admin_sandboxes_idle_timeout_1h)
    minutes == 120 -> stringResource(R.string.admin_sandboxes_idle_timeout_2h)
    else -> pluralStringResource(R.plurals.admin_sandboxes_idle_timeout_minutes, minutes, minutes)
}

@Composable
private fun SandboxConfigTransferCard(
    isTransferring: Boolean,
    onExport: () -> Unit,
    onImport: () -> Unit,
) {
    AdminGroupCard {
        Column(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = stringResource(R.string.admin_sandboxes_backup_heading),
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    text = stringResource(R.string.admin_sandboxes_backup_desc),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            LiteBoxInsetDivider(hasLeadingIcon = false)
            AdminNavRow(
                title = stringResource(R.string.admin_sandboxes_export_config),
                iconRes = CoreUiR.drawable.ic_litebox_backup,
                enabled = !isTransferring,
                onClick = onExport,
            )
            LiteBoxInsetDivider(hasLeadingIcon = true)
            AdminNavRow(
                title = stringResource(R.string.admin_sandboxes_import_config),
                iconRes = CoreUiR.drawable.ic_litebox_restore,
                enabled = !isTransferring,
                onClick = onImport,
            )
        }
    }
}

@Composable
private fun CustomContainersHeader(
    supportsMultiProfile: Boolean,
    canCreate: Boolean,
    onCreate: () -> Unit,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Column(modifier = Modifier.weight(1f)) {
                AdminSectionHeader(title = stringResource(R.string.admin_sandboxes_custom_section))
                Text(
                    text = stringResource(R.string.admin_sandboxes_custom_caption),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 4.dp),
                )
            }
            FilledTonalButton(
                onClick = onCreate,
                enabled = canCreate && supportsMultiProfile,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Icon(
                    painter = painterResource(CoreUiR.drawable.ic_litebox_add),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(text = stringResource(R.string.admin_sandboxes_custom_create))
            }
        }
        if (!supportsMultiProfile) {
            Text(
                text = stringResource(R.string.admin_sandboxes_custom_unsupported),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = 4.dp),
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CustomProfileRowCard(
    item: CustomSandboxProfileUi,
    onToggleEnabled: (Boolean) -> Unit,
    onOpenPolicies: () -> Unit,
    onEdit: () -> Unit,
    onClearStorage: () -> Unit,
    onDelete: () -> Unit,
) {
    val profile = item.profile
    AdminGroupCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                SandboxBadge(
                    sandboxId = SandboxId.CustomProfile(profile.profileId),
                    customProfile = profile,
                    isLocked = item.policySummary.requireAuth,
                    isEphemeral = item.policySummary.ephemeral,
                    hasProxy = false,
                    modifier = Modifier.weight(1f),
                )
                Text(
                    text = profile.colorHex,
                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                val toggleCd = stringResource(R.string.admin_sandboxes_enable_switch_cd, profile.displayName)
                Switch(
                    checked = profile.enabled,
                    onCheckedChange = onToggleEnabled,
                    modifier = Modifier.semantics { contentDescription = toggleCd },
                )
            }

            if (!profile.enabled) {
                Text(
                    text = stringResource(R.string.admin_sandboxes_hidden_caption),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = pluralStringResource(
                        R.plurals.admin_sandbox_assigned_apps,
                        item.assignedLiteAppCount,
                        item.assignedLiteAppCount,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    text = pluralStringResource(
                        R.plurals.admin_active_tasks_count,
                        item.activeTaskCount,
                        item.activeTaskCount,
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = if (item.activeTaskCount > 0) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
                Text(
                    text = item.storageBytes?.let { bytes ->
                        stringResource(R.string.admin_sandboxes_storage_size, formatByteSize(bytes))
                    } ?: stringResource(R.string.admin_sandboxes_storage_calculating),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            PolicySummaryChipsRow(
                summary = item.policySummary,
                isIncognito = false,
            )

            if (item.isClearing) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onOpenPolicies,
                    enabled = !item.isClearing,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(text = stringResource(R.string.admin_sandboxes_policies_action))
                }
                OutlinedButton(
                    onClick = onEdit,
                    enabled = !item.isClearing,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(text = stringResource(R.string.admin_action_edit))
                }
                OutlinedButton(
                    onClick = onClearStorage,
                    enabled = !item.isClearing,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        text = stringResource(
                            if (item.isClearing) {
                                R.string.admin_sandboxes_clearing
                            } else {
                                R.string.admin_sandboxes_clear_storage
                            },
                        ),
                    )
                }
                OutlinedButton(
                    onClick = onDelete,
                    enabled = !item.isClearing,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(
                        text = stringResource(R.string.admin_action_delete),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PolicySummaryChipsRow(
    summary: SandboxPolicySummaryUi,
    isIncognito: Boolean,
) {
    val chips = buildList {
        summary.proxyScheme?.let { add(stringResource(R.string.admin_sandboxes_policy_chip_proxy, it.name)) }
        if (summary.ephemeral && !isIncognito) {
            add(stringResource(R.string.admin_sandboxes_policy_chip_ephemeral))
        }
        if (summary.flagSecure) {
            add(stringResource(R.string.admin_sandboxes_policy_chip_flag_secure))
        }
        if (summary.requireAuth) {
            add(stringResource(R.string.admin_sandboxes_policy_chip_locked))
        }
        when (summary.outboundMode) {
            OutboundContainmentMode.ALLOW_ALL -> Unit
            OutboundContainmentMode.ROUTE_TO_INCOGNITO ->
                add(stringResource(R.string.admin_sandboxes_policy_chip_outbound_incognito))
            OutboundContainmentMode.ROUTE_EXTERNAL_BROWSER ->
                add(stringResource(R.string.admin_sandboxes_policy_chip_outbound_external))
            OutboundContainmentMode.BLOCK ->
                add(stringResource(R.string.admin_sandboxes_policy_chip_outbound_block))
        }
        if (summary.domainRuleCount > 0) {
            add(
                pluralStringResource(
                    R.plurals.admin_sandbox_domain_rules_count,
                    summary.domainRuleCount,
                    summary.domainRuleCount,
                ),
            )
        }
    }
    if (chips.isEmpty()) return

    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        chips.forEach { label ->
            Surface(
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            ) {
                Text(
                    text = label,
                    style = MaterialTheme.typography.labelSmall,
                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                )
            }
        }
    }
}
