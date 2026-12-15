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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import ai.id.vasperalabs.litebox.core.ui.components.LiteBoxInsetDivider
import ai.id.vasperalabs.litebox.feature.admin.AdminRoute
import ai.id.vasperalabs.litebox.feature.admin.R
import ai.id.vasperalabs.litebox.feature.admin.settings.GlobalSettingsEvent
import ai.id.vasperalabs.litebox.feature.admin.settings.GlobalSettingsUiState
import ai.id.vasperalabs.litebox.core.ui.R as CoreUiR

/** Global Settings hub with Default Browser status card and 7 active configuration destinations. */
@Composable
fun MainSettingsScreen(
    state: GlobalSettingsUiState,
    onBack: () -> Unit,
    onNavigate: (AdminRoute) -> Unit,
    onEvent: (GlobalSettingsEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            AdminTopBar(
                title = stringResource(R.string.admin_settings_title),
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
            item(key = "default_browser_card") {
                DefaultBrowserCard(
                    isDefaultBrowser = state.isDefaultBrowser,
                    canRequestDefaultBrowserRole = state.canRequestDefaultBrowserRole,
                    onRequestDefault = { onEvent(GlobalSettingsEvent.RequestDefaultBrowserRole) },
                )
            }

            item(key = "settings_categories") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    AdminSectionHeader(title = stringResource(R.string.admin_settings_categories_section))
                    AdminGroupCard {
                        AdminNavRow(
                            title = stringResource(R.string.admin_settings_nav_lite_apps),
                            summary = stringResource(R.string.admin_settings_nav_lite_apps_desc),
                            iconRes = CoreUiR.drawable.ic_litebox_tune,
                            onClick = { onNavigate(AdminRoute.LiteAppsSettings) },
                        )
                        LiteBoxInsetDivider(hasLeadingIcon = true)
                        AdminNavRow(
                            title = stringResource(R.string.admin_settings_nav_sandboxes),
                            summary = stringResource(R.string.admin_settings_nav_sandboxes_desc),
                            iconRes = CoreUiR.drawable.ic_litebox_sandbox_circle,
                            onClick = { onNavigate(AdminRoute.SandboxSettings) },
                        )
                        LiteBoxInsetDivider(hasLeadingIcon = true)
                        AdminNavRow(
                            title = stringResource(R.string.admin_settings_nav_privacy),
                            summary = stringResource(R.string.admin_settings_nav_privacy_desc),
                            iconRes = CoreUiR.drawable.ic_litebox_lock,
                            onClick = { onNavigate(AdminRoute.PrivacySettings) },
                        )
                        LiteBoxInsetDivider(hasLeadingIcon = true)
                        AdminNavRow(
                            title = stringResource(R.string.admin_settings_nav_user_agent),
                            summary = stringResource(R.string.admin_settings_nav_user_agent_desc),
                            iconRes = CoreUiR.drawable.ic_litebox_devices,
                            onClick = { onNavigate(AdminRoute.UserAgentSettings) },
                        )
                        LiteBoxInsetDivider(hasLeadingIcon = true)
                        AdminNavRow(
                            title = stringResource(R.string.admin_settings_nav_userscripts),
                            summary = stringResource(R.string.admin_settings_nav_userscripts_desc),
                            iconRes = CoreUiR.drawable.ic_litebox_code,
                            onClick = { onNavigate(AdminRoute.UserScriptsSettings) },
                        )
                        LiteBoxInsetDivider(hasLeadingIcon = true)
                        AdminNavRow(
                            title = stringResource(R.string.admin_settings_nav_tags),
                            summary = stringResource(R.string.admin_settings_nav_tags_desc),
                            iconRes = CoreUiR.drawable.ic_litebox_tag,
                            onClick = { onNavigate(AdminRoute.TagsSettings) },
                        )
                        LiteBoxInsetDivider(hasLeadingIcon = true)
                        AdminNavRow(
                            title = stringResource(R.string.admin_settings_nav_content_blocker),
                            summary = stringResource(R.string.admin_settings_nav_content_blocker_desc),
                            iconRes = CoreUiR.drawable.ic_litebox_shield,
                            onClick = { onNavigate(AdminRoute.ContentBlockerSettings) },
                        )
                        LiteBoxInsetDivider(hasLeadingIcon = true)
                        AdminNavRow(
                            title = stringResource(R.string.admin_settings_nav_about),
                            summary = stringResource(R.string.admin_settings_nav_about_desc),
                            iconRes = CoreUiR.drawable.ic_litebox_info,
                            onClick = { onNavigate(AdminRoute.AboutSettings) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DefaultBrowserCard(
    isDefaultBrowser: Boolean,
    canRequestDefaultBrowserRole: Boolean,
    onRequestDefault: () -> Unit,
) {
    AdminGroupCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                Icon(
                    painter = painterResource(
                        if (isDefaultBrowser) {
                            CoreUiR.drawable.ic_litebox_check
                        } else {
                            CoreUiR.drawable.ic_litebox_open_in_browser
                        },
                    ),
                    contentDescription = null,
                    tint = if (isDefaultBrowser) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    modifier = Modifier.size(22.dp),
                )
                Text(
                    text = stringResource(R.string.admin_settings_default_browser_title),
                    style = MaterialTheme.typography.titleMedium,
                )
            }

            val bodyText = when {
                isDefaultBrowser -> stringResource(R.string.admin_settings_default_browser_active)
                canRequestDefaultBrowserRole -> stringResource(R.string.admin_settings_default_browser_prompt)
                else -> stringResource(R.string.admin_settings_default_browser_unavailable)
            }
            Text(
                text = bodyText,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            if (!isDefaultBrowser && canRequestDefaultBrowserRole) {
                FilledTonalButton(
                    onClick = onRequestDefault,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(
                        painter = painterResource(CoreUiR.drawable.ic_litebox_open_in_browser),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(text = stringResource(R.string.admin_settings_default_browser_button))
                }
            }
        }
    }
}
