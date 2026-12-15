package ai.id.vasperalabs.litebox.feature.browser.settings.ui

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ai.id.vasperalabs.litebox.core.model.EndpointRole
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.ui.components.LiteBoxInsetDivider
import ai.id.vasperalabs.litebox.core.ui.icons.LiteAppIconAvatar
import ai.id.vasperalabs.litebox.core.ui.sandbox.SandboxBadge
import ai.id.vasperalabs.litebox.feature.browser.R
import ai.id.vasperalabs.litebox.feature.browser.navigation.BrowserRoute
import ai.id.vasperalabs.litebox.feature.browser.settings.LiteAppSettingsEvent
import ai.id.vasperalabs.litebox.feature.browser.settings.LiteAppSettingsUiState
import java.text.NumberFormat
import ai.id.vasperalabs.litebox.core.ui.R as CoreUiR

private val MAIN_ENDPOINT_ROLES = listOf(
    EndpointRole.BOOKMARK,
    EndpointRole.FEED,
    EndpointRole.MONITOR,
    EndpointRole.SEARCH,
    EndpointRole.SHARE,
)

/** Root per-Lite-App settings hub displaying identity, configuration categories, endpoints, and deletion. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MainSettingsScreen(
    state: LiteAppSettingsUiState,
    onBack: () -> Unit,
    onNavigateSettings: (BrowserRoute) -> Unit,
    onEvent: (LiteAppSettingsEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val displayName = state.liteAppName.trim().ifEmpty {
        stringResource(R.string.browser_default_lite_app)
    }
    val uaSummary = SettingsUiPolicy.userAgentSummaryLabel(
        userAgentSetting = state.settings.userAgent,
        presets = state.userAgentPresets,
        desktopMode = state.settings.desktopMode,
    ).asString()
    val tagsSummary = if (state.assignedTagNames.isEmpty()) {
        stringResource(R.string.settings_nav_tags_none)
    } else {
        stringResource(R.string.settings_nav_tags_count, state.assignedTagNames.size)
    }
    val integerFormatter = remember { NumberFormat.getIntegerInstance() }
    val blockerStateLabel = stringResource(
        if (state.settings.blockMalware) R.string.settings_on else R.string.settings_off,
    )
    val blockerHostCount = remember(state.blockedHostCount) {
        integerFormatter.format(state.blockedHostCount.coerceAtLeast(0L))
    }
    val blockerSummary = stringResource(
        R.string.settings_nav_content_blocker_summary,
        blockerStateLabel,
        blockerHostCount,
    )

    SettingsScaffold(
        title = stringResource(R.string.lite_app_settings),
        state = state,
        onBack = onBack,
        modifier = modifier,
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item(key = "identity_card") {
                IdentitySummaryCard(
                    displayName = displayName,
                    state = state,
                    onEvent = onEvent,
                )
            }

            item(key = "general_section") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SettingsSectionHeader(title = stringResource(R.string.settings_section_general))
                    SettingsGroupCard {
                        SettingsNavigationRow(
                            title = stringResource(R.string.settings_nav_behavior),
                            summary = stringResource(R.string.settings_nav_behavior_desc),
                            iconRes = CoreUiR.drawable.ic_litebox_tune,
                            onClick = { onNavigateSettings(BrowserRoute.BehaviorSettings) },
                        )
                        LiteBoxInsetDivider(hasLeadingIcon = true)
                        SettingsNavigationRow(
                            title = stringResource(R.string.settings_nav_privacy),
                            summary = stringResource(R.string.settings_nav_privacy_desc),
                            iconRes = CoreUiR.drawable.ic_litebox_lock,
                            onClick = { onNavigateSettings(BrowserRoute.PrivacySettings) },
                        )
                        LiteBoxInsetDivider(hasLeadingIcon = true)
                        SettingsNavigationRow(
                            title = stringResource(R.string.settings_nav_theme),
                            summary = stringResource(R.string.settings_nav_theme_desc),
                            iconRes = CoreUiR.drawable.ic_litebox_palette,
                            onClick = { onNavigateSettings(BrowserRoute.ThemeSettings) },
                        )
                        LiteBoxInsetDivider(hasLeadingIcon = true)
                        SettingsNavigationRow(
                            title = stringResource(R.string.settings_nav_user_agent),
                            summary = uaSummary,
                            iconRes = CoreUiR.drawable.ic_litebox_devices,
                            onClick = { onNavigateSettings(BrowserRoute.UserAgentSettings) },
                        )
                        LiteBoxInsetDivider(hasLeadingIcon = true)
                        SettingsNavigationRow(
                            title = stringResource(R.string.settings_nav_tags),
                            summary = tagsSummary,
                            iconRes = CoreUiR.drawable.ic_litebox_tag,
                            onClick = { onNavigateSettings(BrowserRoute.TagsSettings) },
                        )
                        LiteBoxInsetDivider(hasLeadingIcon = true)
                        SettingsNavigationRow(
                            title = stringResource(R.string.settings_nav_content_blocker),
                            summary = blockerSummary,
                            iconRes = CoreUiR.drawable.ic_litebox_shield,
                            onClick = { onNavigateSettings(BrowserRoute.ContentBlockerSettings) },
                        )
                    }
                }
            }

            item(key = "endpoints_section") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SettingsSectionHeader(title = stringResource(R.string.settings_section_endpoints))
                    SettingsGroupCard {
                        MAIN_ENDPOINT_ROLES.forEachIndexed { index, role ->
                            if (index > 0) {
                                LiteBoxInsetDivider(hasLeadingIcon = true)
                            }
                            val meta = SettingsUiPolicy.endpointRoleMetadata(role)
                            val count = state.endpointsByRole[role].orEmpty().size
                            SettingsNavigationRow(
                                title = stringResource(meta.titleRes),
                                summary = stringResource(R.string.settings_endpoint_count_summary, count),
                                iconRes = meta.iconRes,
                                onClick = { onNavigateSettings(BrowserRoute.EndpointsSettings(role)) },
                            )
                        }
                    }
                }
            }

            item(key = "danger_section") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SettingsSectionHeader(title = stringResource(R.string.settings_section_danger))
                    OutlinedButton(
                        onClick = { onEvent(LiteAppSettingsEvent.RequestDeleteLiteApp) },
                        shape = RoundedCornerShape(14.dp),
                        colors = ButtonDefaults.outlinedButtonColors(
                            contentColor = MaterialTheme.colorScheme.error,
                        ),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.error),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Icon(
                            painter = painterResource(CoreUiR.drawable.ic_litebox_delete),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(text = stringResource(R.string.settings_delete_lite_app))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun IdentitySummaryCard(
    displayName: String,
    state: LiteAppSettingsUiState,
    onEvent: (LiteAppSettingsEvent) -> Unit,
) {
    SettingsGroupCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                LiteAppIconAvatar(
                    name = displayName,
                    themeColorHex = state.themeColorHex,
                    iconFile = state.iconFile,
                    size = 64.dp,
                    iconVersion = state.iconVersion,
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    Text(
                        text = displayName,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    if (state.startUrl.isNotBlank()) {
                        Text(
                            text = state.startUrl,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    SandboxBadge(
                        sandboxId = state.sandboxId,
                        customProfile = state.customSandboxProfile,
                        customLabel = (state.sandboxId as? SandboxId.BuiltIn)?.let { state.sandboxLabels[it.sandbox] },
                    )
                }
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = { onEvent(LiteAppSettingsEvent.OpenEditIdentityModal) },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(
                        painter = painterResource(CoreUiR.drawable.ic_litebox_edit),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(text = stringResource(R.string.settings_main_edit_identity))
                }

                OutlinedButton(
                    onClick = { onEvent(LiteAppSettingsEvent.OpenIconActionsModal) },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(
                        painter = painterResource(CoreUiR.drawable.ic_litebox_image),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(text = stringResource(R.string.settings_main_change_icon))
                }

                OutlinedButton(
                    onClick = { onEvent(LiteAppSettingsEvent.OpenSandboxPicker) },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(
                        painter = painterResource(CoreUiR.drawable.ic_litebox_swap_sandbox),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(text = stringResource(R.string.settings_main_switch_sandbox))
                }
            }
        }
    }
}
