package ai.id.vasperalabs.litebox.feature.admin.ui

import androidx.annotation.StringRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ai.id.vasperalabs.litebox.core.model.CoreWebViewSettings
import ai.id.vasperalabs.litebox.core.model.DomainUserAgentRule
import ai.id.vasperalabs.litebox.core.model.UserAgentCategoryFilter
import ai.id.vasperalabs.litebox.core.model.UserAgentPreset
import ai.id.vasperalabs.litebox.core.model.UserAgentSource
import ai.id.vasperalabs.litebox.core.ui.components.LiteBoxInsetDivider
import ai.id.vasperalabs.litebox.core.ui.motion.LiteBoxMotion
import ai.id.vasperalabs.litebox.core.ui.theme.liteBoxColors
import ai.id.vasperalabs.litebox.feature.admin.R
import ai.id.vasperalabs.litebox.feature.admin.useragent.UserAgentAdminEvent
import ai.id.vasperalabs.litebox.feature.admin.useragent.UserAgentAdminPreviewUi
import ai.id.vasperalabs.litebox.feature.admin.useragent.UserAgentAdminUiState
import ai.id.vasperalabs.litebox.feature.admin.useragent.UserAgentBackupImportSummary
import java.text.DateFormat
import java.util.Date
import ai.id.vasperalabs.litebox.core.ui.R as CoreUiR

/**
 * Admin User-Agent & Domain Rules Hub screen:
 * 1. Global Default Profile + live Rust Client Hints preview + Desktop Mode toggle
 * 2. OAuth Compatibility toggle + Per-Domain Rules CRUD
 * 3. Remote Preset Catalog URL + Sync Now + Search/Category filters + Built-ins & Presets CRUD
 * 4. JSON Backup Export & Import
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun AdminUserAgentSettingsScreen(
    state: UserAgentAdminUiState,
    onBack: () -> Unit,
    onEvent: (UserAgentAdminEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val activeUa = state.defaultUserAgent
    val isMobileBase = activeUa.isBlank() || activeUa == CoreWebViewSettings.USER_AGENT_MOBILE
    val isMobileSelected = isMobileBase && !state.defaultDesktopMode
    val isDesktopSelected = activeUa == CoreWebViewSettings.USER_AGENT_DESKTOP ||
        (isMobileBase && state.defaultDesktopMode)
    val activeProfileLabel = resolveProfileDisplayLabel(
        userAgentSetting = activeUa,
        desktopMode = state.defaultDesktopMode,
        presets = state.presets,
    )
    val filteredPresets = remember(state.presets, state.selectedCategory, state.searchQuery) {
        state.filteredPresets
    }
    val bundledCount = remember(state.presets) {
        state.presets.count { it.source == UserAgentSource.BUNDLED }
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            AdminTopBar(
                title = stringResource(R.string.admin_ua_title),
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
            if (state.isLoading) {
                item(key = "ua_loading_indicator") {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
            }

            // Section 1: Global Default Profile + Live Rust Preview + Desktop Mode Fallback
            item(key = "global_default_section") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    AdminSectionHeader(title = stringResource(R.string.admin_ua_section_global_default))
                    GlobalDefaultProfileCard(
                        activeProfileLabel = activeProfileLabel,
                        rawSettingValue = activeUa,
                        preview = state.preview,
                        isDesktopFallbackEnabled = state.isDefaultDesktopModeActive,
                        onDesktopFallbackChanged = { enabled ->
                            onEvent(UserAgentAdminEvent.SetDefaultDesktopMode(enabled))
                        },
                    )
                }
            }

            // Section 2: OAuth Compatibility + Per-Domain Rules Header & Add Button
            item(key = "oauth_and_rules_header") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    AdminSectionHeader(title = stringResource(R.string.admin_ua_section_rules))
                    AdminGroupCard {
                        AdminSwitchRow(
                            title = stringResource(R.string.admin_ua_oauth_compat_title),
                            subtitle = stringResource(R.string.admin_ua_oauth_compat_desc),
                            iconRes = CoreUiR.drawable.ic_litebox_shield,
                            checked = state.oauthUaCompatEnabled,
                            onCheckedChange = { enabled ->
                                onEvent(UserAgentAdminEvent.SetOAuthUaCompatEnabled(enabled))
                            },
                        )
                    }
                    FilledTonalButton(
                        onClick = { onEvent(UserAgentAdminEvent.OpenAddDomainRuleModal) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Icon(
                            painter = painterResource(CoreUiR.drawable.ic_litebox_add),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(text = stringResource(R.string.admin_ua_add_rule))
                    }
                }
            }

            if (state.domainRules.isEmpty()) {
                item(key = "domain_rules_empty") {
                    Text(
                        text = stringResource(R.string.admin_ua_rules_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
            } else {
                items(
                    items = state.domainRules,
                    key = { "rule_${it.hostPattern}" },
                ) { rule ->
                    DomainRuleRowCard(
                        rule = rule,
                        targetLabel = resolveProfileDisplayLabel(
                            userAgentSetting = rule.userAgent,
                            desktopMode = false,
                            presets = state.presets,
                        ),
                        onToggleEnabled = { enabled ->
                            onEvent(UserAgentAdminEvent.ToggleDomainRuleEnabled(rule.hostPattern, enabled))
                        },
                        onEdit = { onEvent(UserAgentAdminEvent.OpenEditDomainRuleModal(rule)) },
                        onDelete = { onEvent(UserAgentAdminEvent.RequestDeleteDomainRule(rule)) },
                    )
                }
            }

            // Section 3: Remote Catalog URL + Sync Now + Search & Category Filters + Built-ins & Presets
            item(key = "catalog_and_filters") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    AdminSectionHeader(title = stringResource(R.string.admin_ua_section_catalog))
                    CatalogSyncCard(
                        customCatalogUrl = state.customCatalogUrl,
                        bundledCount = bundledCount,
                        lastSyncedMs = state.lastSyncedMs,
                        isSyncing = state.isSyncingCatalog,
                        catalogError = state.catalogError,
                        onOpenCustomUrl = { onEvent(UserAgentAdminEvent.OpenCustomCatalogUrlModal) },
                        onResetToBundled = { onEvent(UserAgentAdminEvent.ResetCustomCatalogToBundled) },
                        onSyncNow = { onEvent(UserAgentAdminEvent.SyncCatalogNow) },
                    )
                    AdminSearchField(
                        query = state.searchQuery,
                        onQueryChange = { onEvent(UserAgentAdminEvent.UpdateSearchQuery(it)) },
                        label = stringResource(R.string.admin_ua_search_label),
                        placeholder = stringResource(R.string.admin_ua_search_placeholder),
                    )
                    LazyRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(
                            items = UserAgentCategoryFilter.entries,
                            key = { it.name },
                        ) { category ->
                            FilterChip(
                                selected = state.selectedCategory == category,
                                onClick = { onEvent(UserAgentAdminEvent.SelectCategory(category)) },
                                label = { Text(text = stringResource(categoryLabelRes(category))) },
                                modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                            )
                        }
                    }
                    FilledTonalButton(
                        onClick = { onEvent(UserAgentAdminEvent.OpenAddUserAgentPresetModal) },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Icon(
                            painter = painterResource(CoreUiR.drawable.ic_litebox_add),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(text = stringResource(R.string.admin_ua_add_custom_preset))
                    }
                }
            }

            item(key = "builtin_profiles") {
                AdminGroupCard(modifier = Modifier.selectableGroup()) {
                    AdminRadioOptionRow(
                        title = stringResource(R.string.admin_ua_mobile_default),
                        subtitle = stringResource(R.string.admin_ua_mobile_default_desc),
                        selected = isMobileSelected,
                        onClick = {
                            onEvent(
                                UserAgentAdminEvent.SelectDefaultUserAgent(CoreWebViewSettings.USER_AGENT_MOBILE),
                            )
                        },
                    )
                    LiteBoxInsetDivider(hasLeadingIcon = true)
                    AdminRadioOptionRow(
                        title = stringResource(R.string.admin_ua_desktop_mode),
                        subtitle = stringResource(R.string.admin_ua_desktop_mode_desc),
                        selected = isDesktopSelected,
                        onClick = {
                            onEvent(
                                UserAgentAdminEvent.SelectDefaultUserAgent(CoreWebViewSettings.USER_AGENT_DESKTOP),
                            )
                        },
                    )
                }
            }

            if (state.presets.isEmpty()) {
                item(key = "presets_empty") {
                    Text(
                        text = stringResource(R.string.admin_ua_presets_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
            } else if (filteredPresets.isEmpty()) {
                item(key = "presets_no_matches") {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp, vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.admin_ua_presets_no_matches),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (state.searchQuery.isNotBlank() || state.selectedCategory != UserAgentCategoryFilter.ALL) {
                            OutlinedButton(
                                onClick = {
                                    onEvent(UserAgentAdminEvent.UpdateSearchQuery(""))
                                    onEvent(UserAgentAdminEvent.SelectCategory(UserAgentCategoryFilter.ALL))
                                },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text(text = stringResource(R.string.admin_action_clear_filters))
                            }
                        }
                    }
                }
            } else {
                items(
                    items = filteredPresets,
                    key = { "preset_${it.id}" },
                ) { preset ->
                    AdminUserAgentPresetRow(
                        preset = preset,
                        isSelected = activeUa == preset.userAgent,
                        onSelect = { onEvent(UserAgentAdminEvent.SelectDefaultUserAgent(preset.userAgent)) },
                        onEdit = { onEvent(UserAgentAdminEvent.OpenEditUserAgentPresetModal(preset)) },
                        onDelete = { onEvent(UserAgentAdminEvent.RequestDeleteUserAgentPreset(preset)) },
                    )
                }
            }

            // Section 4: Backup & Restore
            item(key = "backup_and_restore_section") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    AdminSectionHeader(title = stringResource(R.string.admin_ua_section_backup))
                    AdminGroupCard {
                        if (state.isBackingUp) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                                Text(
                                    text = stringResource(R.string.admin_ua_backup_busy),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                )
                            }
                            LiteBoxInsetDivider(hasLeadingIcon = false)
                        }
                        AdminNavRow(
                            title = stringResource(R.string.admin_ua_export_title),
                            summary = stringResource(R.string.admin_ua_export_desc),
                            iconRes = CoreUiR.drawable.ic_litebox_backup,
                            enabled = !state.isBackingUp,
                            showChevron = false,
                            onClick = { onEvent(UserAgentAdminEvent.RequestExportConfig) },
                        )
                        LiteBoxInsetDivider(hasLeadingIcon = true)
                        AdminNavRow(
                            title = stringResource(R.string.admin_ua_import_title),
                            summary = stringResource(R.string.admin_ua_import_desc),
                            iconRes = CoreUiR.drawable.ic_litebox_restore,
                            enabled = !state.isBackingUp,
                            showChevron = false,
                            onClick = { onEvent(UserAgentAdminEvent.RequestImportConfig) },
                        )
                        state.lastImportSummary?.let { summary ->
                            LiteBoxInsetDivider(hasLeadingIcon = true)
                            ImportSummaryBanner(summary = summary)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun GlobalDefaultProfileCard(
    activeProfileLabel: String,
    rawSettingValue: String,
    preview: UserAgentAdminPreviewUi?,
    isDesktopFallbackEnabled: Boolean,
    onDesktopFallbackChanged: (Boolean) -> Unit,
) {
    val emptyDash = stringResource(R.string.admin_ua_header_empty)

    AdminGroupCard(
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.admin_ua_active_profile, activeProfileLabel),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold,
            )
            if (preview != null) {
                if (preview.desktopModeOverride) {
                    Text(
                        text = stringResource(R.string.admin_ua_desktop_override_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.secondary,
                    )
                }
                PreviewHeaderField(
                    label = stringResource(R.string.admin_ua_header_user_agent),
                    value = preview.userAgent.ifBlank { emptyDash },
                )
                if (preview.sendClientHints) {
                    PreviewHeaderField(
                        label = stringResource(R.string.admin_ua_header_sec_ch_ua),
                        value = preview.secChUa.ifBlank { emptyDash },
                    )
                    PreviewHeaderField(
                        label = stringResource(R.string.admin_ua_header_sec_ch_ua_mobile),
                        value = preview.secChUaMobile.ifBlank { emptyDash },
                    )
                    PreviewHeaderField(
                        label = stringResource(R.string.admin_ua_header_sec_ch_ua_platform),
                        value = preview.secChUaPlatform.ifBlank { emptyDash },
                    )
                } else {
                    PreviewHeaderField(
                        label = stringResource(R.string.admin_ua_header_sec_ch_ua),
                        value = stringResource(R.string.admin_ua_client_hints_not_overridden),
                        monospace = false,
                    )
                }
                val jsSyncValue = when {
                    !preview.needsJsSync -> stringResource(R.string.admin_ua_js_sync_native)
                    preview.hideUserAgentData -> stringResource(
                        R.string.admin_ua_js_sync_active_uadata_hidden,
                        preview.jsPlatform.ifBlank { emptyDash },
                    )
                    else -> stringResource(
                        R.string.admin_ua_js_sync_active,
                        preview.jsPlatform.ifBlank { emptyDash },
                    )
                }
                PreviewHeaderField(
                    label = stringResource(R.string.admin_ua_js_sync_label),
                    value = jsSyncValue,
                    monospace = false,
                )
            } else {
                PreviewHeaderField(
                    label = stringResource(R.string.admin_ua_header_user_agent),
                    value = rawSettingValue.ifBlank { CoreWebViewSettings.USER_AGENT_MOBILE },
                )
            }
            Text(
                text = stringResource(R.string.admin_ua_default_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        LiteBoxInsetDivider(hasLeadingIcon = false)
        AdminSwitchRow(
            title = stringResource(R.string.admin_ua_desktop_mode_title),
            subtitle = stringResource(R.string.admin_ua_desktop_fallback_desc),
            iconRes = CoreUiR.drawable.ic_litebox_devices,
            checked = isDesktopFallbackEnabled,
            onCheckedChange = onDesktopFallbackChanged,
        )
    }
}

@Composable
private fun PreviewHeaderField(
    label: String,
    value: String,
    monospace: Boolean = true,
) {
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            text = value,
            style = if (monospace) {
                MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace)
            } else {
                MaterialTheme.typography.bodySmall
            },
        )
    }
}

@Composable
private fun DomainRuleRowCard(
    rule: DomainUserAgentRule,
    targetLabel: String,
    onToggleEnabled: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    AdminGroupCard {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .toggleable(
                        value = rule.enabled,
                        role = Role.Switch,
                        onValueChange = onToggleEnabled,
                    )
                    .padding(start = 14.dp, top = 12.dp, end = 8.dp, bottom = 12.dp),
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
                            text = rule.hostPattern,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        if (!rule.enabled) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.surfaceContainerHighest,
                                contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                            ) {
                                Text(
                                    text = stringResource(R.string.admin_ua_rule_disabled_badge),
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                                )
                            }
                        }
                    }
                    Text(
                        text = targetLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (targetLabel != rule.userAgent) {
                        Text(
                            text = rule.userAgent,
                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Spacer(modifier = Modifier.width(8.dp))
                Switch(
                    checked = rule.enabled,
                    onCheckedChange = null,
                )
            }

            IconButton(
                onClick = onEdit,
                modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
            ) {
                Icon(
                    painter = painterResource(CoreUiR.drawable.ic_litebox_edit),
                    contentDescription = stringResource(R.string.admin_ua_rule_edit_cd, rule.hostPattern),
                )
            }
            IconButton(
                onClick = onDelete,
                modifier = Modifier
                    .padding(end = 4.dp)
                    .sizeIn(minWidth = 48.dp, minHeight = 48.dp),
            ) {
                Icon(
                    painter = painterResource(CoreUiR.drawable.ic_litebox_delete),
                    contentDescription = stringResource(R.string.admin_ua_rule_delete_cd, rule.hostPattern),
                    tint = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CatalogSyncCard(
    customCatalogUrl: String?,
    bundledCount: Int,
    lastSyncedMs: Long,
    isSyncing: Boolean,
    catalogError: String?,
    onOpenCustomUrl: () -> Unit,
    onResetToBundled: () -> Unit,
    onSyncNow: () -> Unit,
) {
    val dateFormatter = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
    val formattedLastSynced = remember(lastSyncedMs) {
        if (lastSyncedMs > 0L) dateFormatter.format(Date(lastSyncedMs)) else null
    }
    val hasCustomUrl = !customCatalogUrl.isNullOrBlank()

    AdminGroupCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = if (hasCustomUrl) {
                    stringResource(R.string.admin_ua_catalog_source_custom, customCatalogUrl.orEmpty())
                } else {
                    pluralStringResource(R.plurals.admin_ua_catalog_source_bundled, bundledCount, bundledCount)
                },
                style = MaterialTheme.typography.titleSmall,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            Text(
                text = stringResource(
                    R.string.admin_ua_catalog_last_synced,
                    formattedLastSynced ?: stringResource(R.string.admin_ua_catalog_never_synced),
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (isSyncing) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
            if (!catalogError.isNullOrBlank()) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            painter = painterResource(CoreUiR.drawable.ic_litebox_warning),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = catalogError,
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                }
            }
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onOpenCustomUrl,
                    enabled = !isSyncing,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(text = stringResource(R.string.admin_ua_catalog_custom_button))
                }
                if (hasCustomUrl) {
                    TextButton(
                        onClick = onResetToBundled,
                        enabled = !isSyncing,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(text = stringResource(R.string.admin_ua_catalog_reset_button))
                    }
                }
                FilledTonalButton(
                    onClick = onSyncNow,
                    enabled = !isSyncing,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(
                        painter = painterResource(CoreUiR.drawable.ic_litebox_refresh),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(
                            if (isSyncing) {
                                R.string.admin_ua_catalog_syncing_button
                            } else {
                                R.string.admin_ua_catalog_sync_button
                            },
                        ),
                    )
                }
            }
        }
    }
}

@Composable
private fun AdminUserAgentPresetRow(
    preset: UserAgentPreset,
    isSelected: Boolean,
    onSelect: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    val isUserPreset = preset.source == UserAgentSource.USER
    val shape = remember { RoundedCornerShape(20.dp) }
    val borderColor by animateColorAsState(
        targetValue = if (isSelected) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.liteBoxColors.frostedBorder
        },
        animationSpec = tween(
            durationMillis = LiteBoxMotion.FastMs,
            easing = LiteBoxMotion.StandardEasing,
        ),
        label = "uaPresetBorder",
    )
    val containerColor by animateColorAsState(
        targetValue = if (isSelected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        animationSpec = tween(
            durationMillis = LiteBoxMotion.FastMs,
            easing = LiteBoxMotion.StandardEasing,
        ),
        label = "uaPresetContainer",
    )
    val borderStroke = BorderStroke(if (isSelected) 2.dp else 0.75.dp, borderColor)

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape),
        shape = shape,
        color = containerColor,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = borderStroke,
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .clip(shape)
                    .selectable(
                        selected = isSelected,
                        role = Role.RadioButton,
                        onClick = onSelect,
                    )
                    .semantics { selected = isSelected }
                    .padding(horizontal = 12.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                RadioButton(
                    selected = isSelected,
                    onClick = null,
                )
                Spacer(modifier = Modifier.width(10.dp))
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = preset.title,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
                        )
                        PresetSourceBadge(isUserPreset = isUserPreset)
                    }
                    Text(
                        text = preset.userAgent,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (isUserPreset) {
                IconButton(
                    onClick = onEdit,
                    modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                ) {
                    Icon(
                        painter = painterResource(CoreUiR.drawable.ic_litebox_edit),
                        contentDescription = stringResource(R.string.admin_ua_preset_edit_cd, preset.title),
                    )
                }
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier
                        .padding(end = 4.dp)
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                ) {
                    Icon(
                        painter = painterResource(CoreUiR.drawable.ic_litebox_delete),
                        contentDescription = stringResource(R.string.admin_ua_preset_delete_cd, preset.title),
                        tint = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
    }
}

@Composable
private fun PresetSourceBadge(isUserPreset: Boolean) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = if (isUserPreset) {
            MaterialTheme.colorScheme.tertiaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerHighest
        },
        contentColor = if (isUserPreset) {
            MaterialTheme.colorScheme.onTertiaryContainer
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        },
    ) {
        Text(
            text = stringResource(
                if (isUserPreset) R.string.admin_ua_source_custom else R.string.admin_ua_source_bundled,
            ),
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}

@Composable
private fun ImportSummaryBanner(summary: UserAgentBackupImportSummary) {
    val skippedTotal = summary.skippedPresetCount + summary.skippedRuleCount
    val message = if (skippedTotal > 0) {
        stringResource(
            R.string.admin_ua_import_summary_with_skipped,
            summary.importedPresetCount,
            summary.importedRuleCount,
            skippedTotal,
        )
    } else {
        stringResource(
            R.string.admin_ua_import_summary,
            summary.importedPresetCount,
            summary.importedRuleCount,
        )
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painter = painterResource(CoreUiR.drawable.ic_litebox_info),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(22.dp),
        )
        Spacer(modifier = Modifier.width(14.dp))
        Text(
            text = message,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

@Composable
private fun resolveProfileDisplayLabel(
    userAgentSetting: String,
    desktopMode: Boolean,
    presets: List<UserAgentPreset>,
): String {
    val trimmed = userAgentSetting.trim()
    if (trimmed == CoreWebViewSettings.USER_AGENT_DESKTOP) {
        return stringResource(R.string.admin_ua_desktop_mode)
    }
    if (trimmed.isEmpty() || trimmed == CoreWebViewSettings.USER_AGENT_MOBILE) {
        return if (desktopMode) {
            stringResource(R.string.admin_ua_desktop_mode)
        } else {
            stringResource(R.string.admin_ua_mobile_default)
        }
    }
    return presets.firstOrNull { it.userAgent == trimmed }?.title ?: trimmed
}

@StringRes
private fun categoryLabelRes(category: UserAgentCategoryFilter): Int = when (category) {
    UserAgentCategoryFilter.ALL -> R.string.admin_ua_filter_all
    UserAgentCategoryFilter.MOBILE -> R.string.admin_ua_filter_mobile
    UserAgentCategoryFilter.DESKTOP -> R.string.admin_ua_filter_desktop
    UserAgentCategoryFilter.CUSTOM -> R.string.admin_ua_filter_custom
}
