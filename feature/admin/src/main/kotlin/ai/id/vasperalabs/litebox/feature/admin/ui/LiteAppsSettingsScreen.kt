package ai.id.vasperalabs.litebox.feature.admin.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import ai.id.vasperalabs.litebox.core.model.DayNightMode
import ai.id.vasperalabs.litebox.core.model.LiteAppsSortOrder
import ai.id.vasperalabs.litebox.core.model.ToolbarPosition
import ai.id.vasperalabs.litebox.core.ui.components.LiteBoxInsetDivider
import ai.id.vasperalabs.litebox.feature.admin.ManualFeedSyncResult
import ai.id.vasperalabs.litebox.feature.admin.R
import ai.id.vasperalabs.litebox.feature.admin.backup.BackupRestoreEvent
import ai.id.vasperalabs.litebox.feature.admin.backup.BackupRestoreUiState
import ai.id.vasperalabs.litebox.feature.admin.settings.GlobalSettingsEvent
import ai.id.vasperalabs.litebox.feature.admin.settings.GlobalSettingsUiState
import ai.id.vasperalabs.litebox.feature.admin.settings.SEARCH_ENGINE_PRESETS
import ai.id.vasperalabs.litebox.core.ui.R as CoreUiR

/** Global Lite-Apps preferences screen: appearance, toolbar, sorting, behavior, search engine, feed sync, and backups. */
@Composable
fun LiteAppsSettingsScreen(
    state: GlobalSettingsUiState,
    backupState: BackupRestoreUiState,
    onBack: () -> Unit,
    onEvent: (GlobalSettingsEvent) -> Unit,
    onBackupEvent: (BackupRestoreEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val searchSummary = remember(state.searchQueryUrl) {
        val preset = SEARCH_ENGINE_PRESETS.firstOrNull { it.queryUrlPrefix == state.searchQueryUrl }
        preset?.let { "${it.name} (${it.queryUrlPrefix})" }
    } ?: stringResource(R.string.admin_search_custom_summary, state.searchQueryUrl)

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            AdminTopBar(
                title = stringResource(R.string.admin_lite_apps_settings_title),
                onBack = onBack,
            )
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item(key = "appearance") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    AdminSectionHeader(title = stringResource(R.string.admin_section_appearance))
                    AdminGroupCard {
                        Column(modifier = Modifier.selectableGroup()) {
                            val modes = listOf(DayNightMode.SYSTEM, DayNightMode.DAY, DayNightMode.NIGHT)
                            modes.forEachIndexed { index, mode ->
                                if (index > 0) LiteBoxInsetDivider(hasLeadingIcon = true)
                                AdminRadioOptionRow(
                                    title = stringResource(
                                        when (mode) {
                                            DayNightMode.SYSTEM -> R.string.admin_dark_mode_system
                                            DayNightMode.DAY -> R.string.admin_dark_mode_day
                                            DayNightMode.NIGHT -> R.string.admin_dark_mode_night
                                        },
                                    ),
                                    selected = state.darkMode == mode,
                                    onClick = { onEvent(GlobalSettingsEvent.SetDarkMode(mode)) },
                                )
                            }
                        }
                    }
                }
            }

            item(key = "toolbar_position") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    AdminSectionHeader(title = stringResource(R.string.admin_section_toolbar_position))
                    AdminGroupCard {
                        Column(modifier = Modifier.selectableGroup()) {
                            val positions = listOf(ToolbarPosition.TOP, ToolbarPosition.BOTTOM)
                            positions.forEachIndexed { index, pos ->
                                if (index > 0) LiteBoxInsetDivider(hasLeadingIcon = true)
                                AdminRadioOptionRow(
                                    title = stringResource(
                                        when (pos) {
                                            ToolbarPosition.TOP -> R.string.admin_toolbar_top
                                            ToolbarPosition.BOTTOM -> R.string.admin_toolbar_bottom
                                        },
                                    ),
                                    selected = state.toolbarPosition == pos,
                                    onClick = { onEvent(GlobalSettingsEvent.SetToolbarPosition(pos)) },
                                )
                            }
                        }
                    }
                }
            }

            item(key = "default_sort") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    AdminSectionHeader(title = stringResource(R.string.admin_section_default_sort))
                    AdminGroupCard {
                        Column(modifier = Modifier.selectableGroup()) {
                            LiteAppsSortOrder.entries.forEachIndexed { index, order ->
                                if (index > 0) LiteBoxInsetDivider(hasLeadingIcon = true)
                                val titleRes = when (order) {
                                    LiteAppsSortOrder.MANUAL -> R.string.admin_home_sort_manual
                                    LiteAppsSortOrder.ALPHABETICAL -> R.string.admin_home_sort_alphabetical
                                    LiteAppsSortOrder.SANDBOX -> R.string.admin_home_sort_sandbox
                                }
                                val subtitleRes = when (order) {
                                    LiteAppsSortOrder.MANUAL -> R.string.admin_sort_manual_desc
                                    LiteAppsSortOrder.ALPHABETICAL -> R.string.admin_sort_alphabetical_desc
                                    LiteAppsSortOrder.SANDBOX -> R.string.admin_sort_sandbox_desc
                                }
                                AdminRadioOptionRow(
                                    title = stringResource(titleRes),
                                    subtitle = stringResource(subtitleRes),
                                    selected = state.defaultSortOrder == order,
                                    onClick = { onEvent(GlobalSettingsEvent.SetDefaultSortOrder(order)) },
                                )
                            }
                        }
                    }
                }
            }

            item(key = "behavior") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    AdminSectionHeader(title = stringResource(R.string.admin_section_behavior))
                    AdminGroupCard {
                        AdminSwitchRow(
                            title = stringResource(R.string.admin_pref_add_to_home),
                            subtitle = stringResource(R.string.admin_pref_add_to_home_desc),
                            iconRes = CoreUiR.drawable.ic_litebox_add_home,
                            checked = state.createHomeScreenIcons,
                            onCheckedChange = {
                                onEvent(GlobalSettingsEvent.SetCreateHomeScreenIcons(it))
                            },
                        )
                        LiteBoxInsetDivider(hasLeadingIcon = true)
                        AdminSwitchRow(
                            title = stringResource(R.string.admin_pref_swipe_gestures),
                            subtitle = stringResource(R.string.admin_pref_swipe_gestures_desc),
                            iconRes = CoreUiR.drawable.ic_litebox_tune,
                            checked = state.gesturesEnabled,
                            onCheckedChange = {
                                onEvent(GlobalSettingsEvent.SetGesturesEnabled(it))
                            },
                        )
                        LiteBoxInsetDivider(hasLeadingIcon = true)
                        AdminSwitchRow(
                            title = stringResource(R.string.admin_pref_open_downloads),
                            subtitle = stringResource(R.string.admin_pref_open_downloads_desc),
                            iconRes = CoreUiR.drawable.ic_litebox_download,
                            checked = state.openAfterDownloading,
                            onCheckedChange = {
                                onEvent(GlobalSettingsEvent.SetOpenAfterDownloading(it))
                            },
                        )
                    }
                }
            }

            item(key = "search") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    AdminSectionHeader(title = stringResource(R.string.admin_section_search))
                    AdminGroupCard {
                        AdminNavRow(
                            title = stringResource(R.string.admin_pref_default_search_engine),
                            summary = searchSummary,
                            iconRes = CoreUiR.drawable.ic_litebox_search,
                            onClick = { onEvent(GlobalSettingsEvent.OpenSearchEnginePicker) },
                        )
                    }
                }
            }

            item(key = "feed_notifications") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    AdminSectionHeader(title = stringResource(R.string.admin_section_notifications))
                    AdminGroupCard {
                        AdminSwitchRow(
                            title = stringResource(R.string.admin_pref_feed_notifications),
                            subtitle = stringResource(R.string.admin_pref_feed_notifications_desc),
                            iconRes = CoreUiR.drawable.ic_litebox_notifications,
                            checked = state.feedNotificationsEnabled,
                            onCheckedChange = {
                                onEvent(GlobalSettingsEvent.SetFeedNotificationsEnabled(it))
                            },
                        )
                        LiteBoxInsetDivider(hasLeadingIcon = true)
                        AdminNavRow(
                            title = stringResource(R.string.admin_pref_sync_frequency),
                            summary = stringResource(syncFrequencyLabelRes(state.notificationsSyncFrequencySec)),
                            iconRes = CoreUiR.drawable.ic_litebox_rss_feed,
                            enabled = state.feedNotificationsEnabled,
                            onClick = { onEvent(GlobalSettingsEvent.OpenSyncFrequencyPicker) },
                        )
                        LiteBoxInsetDivider(hasLeadingIcon = false)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            if (state.isSyncingFeeds) {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                            }
                            FilledTonalButton(
                                onClick = { onEvent(GlobalSettingsEvent.TriggerManualFeedSync) },
                                enabled = !state.isSyncingFeeds,
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp),
                            ) {
                                Icon(
                                    painter = painterResource(CoreUiR.drawable.ic_litebox_refresh),
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = stringResource(
                                        if (state.isSyncingFeeds) {
                                            R.string.admin_refreshing_notifications
                                        } else {
                                            R.string.admin_refresh_notifications_now
                                        },
                                    ),
                                )
                            }

                            state.lastFeedSyncSummary?.let { syncResult ->
                                FeedSyncStatusCard(result = syncResult)
                            }
                        }
                    }
                }
            }

            item(key = "backup_and_restore") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    AdminSectionHeader(title = stringResource(R.string.admin_section_backup_restore))
                    AdminGroupCard {
                        if (backupState.isBusy) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                Text(
                                    text = backupState.busyLabel?.takeIf { it.isNotBlank() }
                                        ?: stringResource(R.string.admin_backup_busy_default),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                )
                            }
                            LiteBoxInsetDivider(hasLeadingIcon = false)
                        }
                        AdminNavRow(
                            title = stringResource(R.string.admin_backup_all_title),
                            summary = stringResource(R.string.admin_backup_all_desc),
                            iconRes = CoreUiR.drawable.ic_litebox_backup,
                            enabled = !backupState.isBusy,
                            showChevron = false,
                            onClick = { onBackupEvent(BackupRestoreEvent.OpenBatchExport) },
                        )
                        LiteBoxInsetDivider(hasLeadingIcon = true)
                        AdminNavRow(
                            title = stringResource(R.string.admin_restore_title),
                            summary = stringResource(R.string.admin_restore_desc),
                            iconRes = CoreUiR.drawable.ic_litebox_restore,
                            enabled = !backupState.isBusy,
                            showChevron = false,
                            onClick = { onBackupEvent(BackupRestoreEvent.RequestStartRestore) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun FeedSyncStatusCard(result: ManualFeedSyncResult) {
    val isError = result is ManualFeedSyncResult.Failed
    val containerColor = if (isError) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        MaterialTheme.colorScheme.secondaryContainer
    }
    val contentColor = if (isError) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.onSecondaryContainer
    }
    val message = when (result) {
        is ManualFeedSyncResult.Completed -> stringResource(
            R.string.admin_sync_result_completed,
            result.insertedCount,
            result.notifiedCount,
        )
        ManualFeedSyncResult.AlreadyRunning -> stringResource(R.string.admin_sync_result_running)
        ManualFeedSyncResult.Disabled -> stringResource(R.string.admin_sync_result_disabled)
        is ManualFeedSyncResult.Failed -> {
            if (result.reason.isNotBlank()) {
                stringResource(R.string.admin_sync_result_failed, result.reason)
            } else {
                stringResource(R.string.admin_sync_result_failed_generic)
            }
        }
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = containerColor,
        contentColor = contentColor,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                painter = painterResource(
                    if (isError) CoreUiR.drawable.ic_litebox_warning else CoreUiR.drawable.ic_litebox_info,
                ),
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}
