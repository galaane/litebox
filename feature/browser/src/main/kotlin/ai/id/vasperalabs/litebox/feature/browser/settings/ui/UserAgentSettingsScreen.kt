package ai.id.vasperalabs.litebox.feature.browser.settings.ui

import androidx.annotation.StringRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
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
import ai.id.vasperalabs.litebox.core.model.UserAgentCategoryFilter
import ai.id.vasperalabs.litebox.core.model.UserAgentPreset
import ai.id.vasperalabs.litebox.core.model.UserAgentPresetClassifier
import ai.id.vasperalabs.litebox.core.model.UserAgentSource
import ai.id.vasperalabs.litebox.core.ui.components.LiteBoxInsetDivider
import ai.id.vasperalabs.litebox.core.ui.components.LiteBoxSearchBar
import ai.id.vasperalabs.litebox.core.ui.motion.LiteBoxMotion
import ai.id.vasperalabs.litebox.core.ui.theme.liteBoxColors
import ai.id.vasperalabs.litebox.feature.browser.R
import ai.id.vasperalabs.litebox.feature.browser.settings.LiteAppSettingsEvent
import ai.id.vasperalabs.litebox.feature.browser.settings.LiteAppSettingsUiState
import ai.id.vasperalabs.litebox.feature.browser.settings.UserAgentPreviewUi
import ai.id.vasperalabs.litebox.core.ui.R as CoreUiR

/** User-Agent configuration screen featuring live Rust Client Hints resolution, built-ins, and preset CRUD. */
@Composable
fun UserAgentSettingsScreen(
    state: LiteAppSettingsUiState,
    onBack: () -> Unit,
    onEvent: (LiteAppSettingsEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val activeUa = state.settings.userAgent
    val isMobileSelected = activeUa.isBlank() || activeUa == CoreWebViewSettings.USER_AGENT_MOBILE
    val isDesktopSelected = activeUa == CoreWebViewSettings.USER_AGENT_DESKTOP
    val activeProfileSummary = SettingsUiPolicy.userAgentSummaryLabel(
        userAgentSetting = activeUa,
        presets = state.userAgentPresets,
        desktopMode = state.settings.desktopMode,
    ).asString()
    val filteredPresets = remember(
        state.userAgentPresets,
        state.userAgentCategory,
        state.userAgentSearchQuery,
    ) {
        UserAgentPresetClassifier.filterPresets(
            presets = state.userAgentPresets,
            category = state.userAgentCategory,
            query = state.userAgentSearchQuery,
        )
    }

    SettingsScaffold(
        title = stringResource(R.string.settings_ua_title),
        state = state,
        onBack = onBack,
        modifier = modifier,
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .selectableGroup(),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item(key = "ua_resolution_card") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SettingsSectionHeader(title = stringResource(R.string.settings_ua_resolution_heading))
                    UserAgentResolutionCard(
                        activeProfileLabel = activeProfileSummary,
                        rawSettingValue = activeUa,
                        preview = state.userAgentPreview,
                    )
                }
            }

            item(key = "ua_builtin_profiles") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SettingsSectionHeader(title = stringResource(R.string.settings_ua_builtin_section))
                    UserAgentBuiltInProfilesCard(
                        isMobileSelected = isMobileSelected,
                        isDesktopSelected = isDesktopSelected,
                        onSelectMobile = {
                            onEvent(
                                LiteAppSettingsEvent.SelectUserAgent(CoreWebViewSettings.USER_AGENT_MOBILE),
                            )
                        },
                        onSelectDesktop = {
                            onEvent(
                                LiteAppSettingsEvent.SelectUserAgent(CoreWebViewSettings.USER_AGENT_DESKTOP),
                            )
                        },
                    )
                }
            }

            item(key = "ua_presets_header") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SettingsSectionHeader(title = stringResource(R.string.settings_ua_presets_section))
                    UserAgentFilterBar(
                        query = state.userAgentSearchQuery,
                        selectedCategory = state.userAgentCategory,
                        onQueryChange = { onEvent(LiteAppSettingsEvent.UpdateUserAgentSearchQuery(it)) },
                        onCategorySelect = { onEvent(LiteAppSettingsEvent.SelectUserAgentCategory(it)) },
                    )
                    FilledTonalButton(
                        onClick = { onEvent(LiteAppSettingsEvent.OpenAddUserAgentPresetModal) },
                        shape = RoundedCornerShape(14.dp),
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
                        Text(text = stringResource(R.string.settings_ua_add_custom))
                    }
                }
            }

            if (state.userAgentPresets.isEmpty()) {
                item(key = "ua_presets_empty") {
                    Text(
                        text = stringResource(R.string.settings_ua_presets_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
            } else if (filteredPresets.isEmpty()) {
                item(key = "ua_presets_no_matches") {
                    UserAgentNoMatchesState(
                        hasActiveFilter = state.userAgentSearchQuery.isNotBlank() ||
                            state.userAgentCategory != UserAgentCategoryFilter.ALL,
                        onClearFilters = {
                            onEvent(LiteAppSettingsEvent.UpdateUserAgentSearchQuery(""))
                            onEvent(LiteAppSettingsEvent.SelectUserAgentCategory(UserAgentCategoryFilter.ALL))
                        },
                        modifier = Modifier.padding(horizontal = 4.dp, vertical = 4.dp),
                    )
                }
            } else {
                items(
                    items = filteredPresets,
                    key = { it.id },
                ) { preset ->
                    UserAgentPresetRow(
                        preset = preset,
                        isSelected = activeUa == preset.userAgent,
                        onSelect = { onEvent(LiteAppSettingsEvent.SelectUserAgent(preset.userAgent)) },
                        onEdit = { onEvent(LiteAppSettingsEvent.OpenEditUserAgentPresetModal(preset)) },
                        onDelete = { onEvent(LiteAppSettingsEvent.DeleteUserAgentPreset(preset)) },
                    )
                }
            }
        }
    }
}

@Composable
private fun UserAgentResolutionCard(
    activeProfileLabel: String,
    rawSettingValue: String,
    preview: UserAgentPreviewUi?,
) {
    val emptyDash = stringResource(R.string.settings_ua_header_empty)

    SettingsGroupCard(
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Text(
                text = stringResource(R.string.settings_ua_active_profile, activeProfileLabel),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold,
            )
            if (preview != null) {
                if (preview.desktopModeOverride) {
                    Text(
                        text = stringResource(R.string.settings_ua_desktop_override_note),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.secondary,
                    )
                }
                ResolutionHeaderField(
                    label = stringResource(R.string.settings_ua_header_user_agent),
                    value = preview.userAgent.ifBlank { emptyDash },
                )
                if (preview.sendClientHints) {
                    ResolutionHeaderField(
                        label = stringResource(R.string.settings_ua_header_sec_ch_ua),
                        value = preview.secChUa.ifBlank { emptyDash },
                    )
                    ResolutionHeaderField(
                        label = stringResource(R.string.settings_ua_header_sec_ch_ua_mobile),
                        value = preview.secChUaMobile.ifBlank { emptyDash },
                    )
                    ResolutionHeaderField(
                        label = stringResource(R.string.settings_ua_header_sec_ch_ua_platform),
                        value = preview.secChUaPlatform.ifBlank { emptyDash },
                    )
                } else {
                    ResolutionHeaderField(
                        label = stringResource(R.string.settings_ua_header_sec_ch_ua),
                        value = stringResource(R.string.settings_ua_client_hints_not_overridden),
                        monospace = false,
                    )
                }
                val jsSyncValue = when {
                    !preview.needsJsSync -> stringResource(R.string.settings_ua_js_sync_native)
                    preview.hideUserAgentData -> stringResource(
                        R.string.settings_ua_js_sync_active_uadata_hidden,
                        preview.jsPlatform.ifBlank { emptyDash },
                    )
                    else -> stringResource(
                        R.string.settings_ua_js_sync_active,
                        preview.jsPlatform.ifBlank { emptyDash },
                    )
                }
                ResolutionHeaderField(
                    label = stringResource(R.string.settings_ua_js_sync_label),
                    value = jsSyncValue,
                    monospace = false,
                )
            } else {
                ResolutionHeaderField(
                    label = stringResource(R.string.settings_ua_header_user_agent),
                    value = rawSettingValue.ifBlank { CoreWebViewSettings.USER_AGENT_MOBILE },
                )
            }
        }
    }
}

@Composable
private fun ResolutionHeaderField(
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
internal fun UserAgentBuiltInProfilesCard(
    isMobileSelected: Boolean,
    isDesktopSelected: Boolean,
    onSelectMobile: () -> Unit,
    onSelectDesktop: () -> Unit,
    modifier: Modifier = Modifier,
) {
    SettingsGroupCard(modifier = modifier) {
        SettingsRadioOptionRow(
            title = stringResource(R.string.settings_ua_mobile_default),
            subtitle = stringResource(R.string.settings_ua_mobile_default_desc),
            selected = isMobileSelected,
            onClick = onSelectMobile,
        )
        LiteBoxInsetDivider(hasLeadingIcon = true)
        SettingsRadioOptionRow(
            title = stringResource(R.string.settings_ua_desktop_mode),
            subtitle = stringResource(R.string.settings_ua_desktop_mode_desc),
            selected = isDesktopSelected,
            onClick = onSelectDesktop,
        )
    }
}

@Composable
internal fun UserAgentFilterBar(
    query: String,
    selectedCategory: UserAgentCategoryFilter,
    onQueryChange: (String) -> Unit,
    onCategorySelect: (UserAgentCategoryFilter) -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        LiteBoxSearchBar(
            query = query,
            onQueryChange = onQueryChange,
            placeholder = stringResource(R.string.settings_ua_search_placeholder),
            label = stringResource(R.string.settings_ua_search_label),
            clearContentDescription = stringResource(R.string.settings_ua_search_clear_cd),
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
                    selected = selectedCategory == category,
                    onClick = { onCategorySelect(category) },
                    label = { Text(text = stringResource(userAgentCategoryLabelRes(category))) },
                    modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                )
            }
        }
    }
}

@StringRes
internal fun userAgentCategoryLabelRes(category: UserAgentCategoryFilter): Int = when (category) {
    UserAgentCategoryFilter.ALL -> R.string.settings_ua_filter_all
    UserAgentCategoryFilter.MOBILE -> R.string.settings_ua_filter_mobile
    UserAgentCategoryFilter.DESKTOP -> R.string.settings_ua_filter_desktop
    UserAgentCategoryFilter.CUSTOM -> R.string.settings_ua_filter_custom
}

@Composable
internal fun UserAgentNoMatchesState(
    hasActiveFilter: Boolean,
    onClearFilters: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            text = stringResource(R.string.settings_ua_presets_no_matches),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        if (hasActiveFilter) {
            OutlinedButton(
                onClick = onClearFilters,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(text = stringResource(R.string.settings_ua_clear_filters))
            }
        }
    }
}

@Composable
internal fun UserAgentPresetRow(
    preset: UserAgentPreset,
    isSelected: Boolean,
    onSelect: () -> Unit,
    onEdit: (() -> Unit)? = null,
    onDelete: (() -> Unit)? = null,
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
        label = "browserUaPresetBorder",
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
        label = "browserUaPresetContainer",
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
                        UserAgentSourceBadge(isUserPreset = isUserPreset)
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

            if (isUserPreset && onEdit != null && onDelete != null) {
                IconButton(
                    onClick = onEdit,
                    modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                ) {
                    Icon(
                        painter = painterResource(CoreUiR.drawable.ic_litebox_edit),
                        contentDescription = stringResource(R.string.settings_ua_edit_cd, preset.title),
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
                        contentDescription = stringResource(R.string.settings_ua_delete_cd, preset.title),
                        tint = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
    }
}

@Composable
private fun UserAgentSourceBadge(isUserPreset: Boolean) {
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
                if (isUserPreset) R.string.settings_ua_source_custom else R.string.settings_ua_source_bundled,
            ),
            style = MaterialTheme.typography.labelSmall,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
        )
    }
}
