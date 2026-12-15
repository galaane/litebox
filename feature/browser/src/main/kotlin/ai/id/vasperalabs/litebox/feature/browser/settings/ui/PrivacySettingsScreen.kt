package ai.id.vasperalabs.litebox.feature.browser.settings.ui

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
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import ai.id.vasperalabs.litebox.core.model.PermissionCategory
import ai.id.vasperalabs.litebox.core.model.PermissionState
import ai.id.vasperalabs.litebox.core.ui.components.LiteBoxInsetDivider
import ai.id.vasperalabs.litebox.core.ui.motion.LiteBoxMotion
import ai.id.vasperalabs.litebox.core.ui.theme.liteBoxColors
import ai.id.vasperalabs.litebox.feature.browser.R
import ai.id.vasperalabs.litebox.feature.browser.navigation.BrowserRoute
import ai.id.vasperalabs.litebox.feature.browser.settings.LiteAppSettingsEvent
import ai.id.vasperalabs.litebox.feature.browser.settings.LiteAppSettingsUiState
import java.text.NumberFormat
import ai.id.vasperalabs.litebox.core.ui.R as CoreUiR

/** Per-Lite-App privacy, blocking, and tri-state runtime site permissions settings screen. */
@Composable
fun PrivacySettingsScreen(
    state: LiteAppSettingsUiState,
    onBack: () -> Unit,
    onNavigateSettings: (BrowserRoute) -> Unit,
    onEvent: (LiteAppSettingsEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val integerFormatter = remember { NumberFormat.getIntegerInstance() }
    val hostCountFormatted = remember(state.blockedHostCount) {
        integerFormatter.format(state.blockedHostCount.coerceAtLeast(0L))
    }
    val blockerStateLabel = stringResource(
        if (state.settings.blockMalware) R.string.settings_on else R.string.settings_off,
    )
    val blockerSummary = stringResource(
        R.string.settings_nav_content_blocker_summary,
        blockerStateLabel,
        hostCountFormatted,
    )
    val hasNonDefaultPermission = state.permissions.location != PermissionState.UNKNOWN ||
        state.permissions.files != PermissionState.UNKNOWN ||
        state.permissions.cameraMic != PermissionState.UNKNOWN

    SettingsScaffold(
        title = stringResource(R.string.settings_privacy_title),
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
            item(key = "security_blocking") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SettingsSectionHeader(title = stringResource(R.string.settings_privacy_blocking_section))
                    SettingsGroupCard {
                        SettingsSwitchRow(
                            title = stringResource(R.string.settings_privacy_block_malware),
                            subtitle = stringResource(R.string.settings_privacy_block_malware_desc),
                            iconRes = CoreUiR.drawable.ic_litebox_shield,
                            checked = state.settings.blockMalware,
                            onCheckedChange = { onEvent(LiteAppSettingsEvent.SetBlockMalware(it)) },
                        )
                        LiteBoxInsetDivider(hasLeadingIcon = true)
                        SettingsSwitchRow(
                            title = stringResource(R.string.settings_privacy_block_popups),
                            subtitle = stringResource(R.string.settings_privacy_block_popups_desc),
                            iconRes = CoreUiR.drawable.ic_litebox_lock,
                            checked = state.settings.blockPopups,
                            onCheckedChange = { onEvent(LiteAppSettingsEvent.SetBlockPopups(it)) },
                        )
                        LiteBoxInsetDivider(hasLeadingIcon = true)
                        SettingsSwitchRow(
                            title = stringResource(R.string.settings_privacy_block_third_party_cookies),
                            subtitle = stringResource(R.string.settings_privacy_block_third_party_cookies_desc),
                            iconRes = CoreUiR.drawable.ic_litebox_lock,
                            checked = state.settings.blockThirdPartyCookies,
                            onCheckedChange = { onEvent(LiteAppSettingsEvent.SetBlockThirdPartyCookies(it)) },
                        )
                        LiteBoxInsetDivider(hasLeadingIcon = true)
                        SettingsNavigationRow(
                            title = stringResource(R.string.settings_privacy_manage_blocklists),
                            summary = blockerSummary,
                            iconRes = CoreUiR.drawable.ic_litebox_shield,
                            onClick = { onNavigateSettings(BrowserRoute.ContentBlockerSettings) },
                        )
                    }
                }
            }

            item(key = "site_permissions") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    SettingsSectionHeader(title = stringResource(R.string.settings_privacy_permissions_section))

                    SettingsGroupCard {
                        PermissionCategoryBlock(
                            labelRes = R.string.permission_category_location,
                            selectedState = state.permissions.location,
                            onSelect = { onEvent(LiteAppSettingsEvent.SetPermission(PermissionCategory.LOCATION, it)) },
                        )
                        LiteBoxInsetDivider(hasLeadingIcon = false)
                        PermissionCategoryBlock(
                            labelRes = R.string.permission_category_files,
                            selectedState = state.permissions.files,
                            onSelect = { onEvent(LiteAppSettingsEvent.SetPermission(PermissionCategory.FILES, it)) },
                        )
                        LiteBoxInsetDivider(hasLeadingIcon = false)
                        PermissionCategoryBlock(
                            labelRes = R.string.permission_category_audio_video,
                            selectedState = state.permissions.cameraMic,
                            onSelect = {
                                onEvent(LiteAppSettingsEvent.SetPermission(PermissionCategory.AUDIO_VIDEO, it))
                            },
                        )
                    }

                    OutlinedButton(
                        onClick = { onEvent(LiteAppSettingsEvent.ResetAllPermissions) },
                        enabled = hasNonDefaultPermission,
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
                        Text(text = stringResource(R.string.settings_privacy_reset_all_permissions))
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun PermissionCategoryBlock(
    @StringRes labelRes: Int,
    selectedState: PermissionState,
    onSelect: (PermissionState) -> Unit,
) {
    val categoryTitle = stringResource(labelRes)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = categoryTitle,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
        )

        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            val chipShape = remember { RoundedCornerShape(12.dp) }
            for (option in PermissionState.entries) {
                val isSelected = option == selectedState
                val containerColor by animateColorAsState(
                    targetValue = if (isSelected) {
                        MaterialTheme.colorScheme.secondaryContainer
                    } else {
                        MaterialTheme.colorScheme.surfaceContainer
                    },
                    animationSpec = tween(
                        durationMillis = LiteBoxMotion.FastMs,
                        easing = LiteBoxMotion.StandardEasing,
                    ),
                    label = "permissionChipContainer",
                )
                val contentColor by animateColorAsState(
                    targetValue = if (isSelected) {
                        MaterialTheme.colorScheme.onSecondaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurface
                    },
                    animationSpec = tween(
                        durationMillis = LiteBoxMotion.FastMs,
                        easing = LiteBoxMotion.StandardEasing,
                    ),
                    label = "permissionChipContent",
                )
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
                    label = "permissionChipBorder",
                )
                Surface(
                    modifier = Modifier
                        .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                        .clip(chipShape)
                        .selectable(
                            selected = isSelected,
                            role = Role.RadioButton,
                            onClick = { onSelect(option) },
                        )
                        .semantics { selected = isSelected },
                    shape = chipShape,
                    color = containerColor,
                    contentColor = contentColor,
                    border = BorderStroke(
                        width = if (isSelected) 2.dp else 0.75.dp,
                        color = borderColor,
                    ),
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        if (isSelected) {
                            Icon(
                                painter = painterResource(CoreUiR.drawable.ic_litebox_check),
                                contentDescription = null,
                                modifier = Modifier.size(16.dp),
                            )
                        }
                        Text(
                            text = stringResource(SettingsUiPolicy.permissionStateLabelRes(option)),
                            style = MaterialTheme.typography.labelLarge,
                        )
                    }
                }
            }
        }
    }
}
