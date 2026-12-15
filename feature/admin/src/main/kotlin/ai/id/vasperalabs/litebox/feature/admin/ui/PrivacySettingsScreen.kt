package ai.id.vasperalabs.litebox.feature.admin.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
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
import ai.id.vasperalabs.litebox.core.ui.components.LiteBoxInsetDivider
import ai.id.vasperalabs.litebox.feature.admin.R
import ai.id.vasperalabs.litebox.feature.admin.settings.GlobalSettingsEvent
import ai.id.vasperalabs.litebox.feature.admin.settings.GlobalSettingsUiState
import java.text.NumberFormat
import ai.id.vasperalabs.litebox.core.ui.R as CoreUiR

/** Global Privacy screen: Autofill, Tracking Protection with live counter, site-data cleanup, and prompt resets. */
@Composable
fun PrivacySettingsScreen(
    state: GlobalSettingsUiState,
    onBack: () -> Unit,
    onEvent: (GlobalSettingsEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val integerFormatter = remember { NumberFormat.getIntegerInstance() }
    val strippedCountText = remember(state.trackingUrlsRemovedCount) {
        integerFormatter.format(state.trackingUrlsRemovedCount.coerceAtLeast(0L))
    }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            AdminTopBar(
                title = stringResource(R.string.admin_privacy_title),
                onBack = onBack,
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            if (state.isClearingData) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                item(key = "autofill_and_tracking") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        AdminSectionHeader(title = stringResource(R.string.admin_privacy_autofill_section))
                        AdminGroupCard {
                            AdminNavRow(
                                title = stringResource(R.string.admin_privacy_autofill_title),
                                summary = stringResource(
                                    if (state.isAutofillSupported) {
                                        R.string.admin_privacy_autofill_supported
                                    } else {
                                        R.string.admin_privacy_autofill_unsupported
                                    },
                                ),
                                iconRes = CoreUiR.drawable.ic_litebox_lock,
                                onClick = { onEvent(GlobalSettingsEvent.OpenAutofillSettings) },
                            )
                            LiteBoxInsetDivider(hasLeadingIcon = true)
                            AdminSwitchRow(
                                title = stringResource(R.string.admin_privacy_tracking_title),
                                subtitle = stringResource(R.string.admin_privacy_tracking_desc),
                                iconRes = CoreUiR.drawable.ic_litebox_shield,
                                checked = state.trackingProtectionEnabled,
                                onCheckedChange = {
                                    onEvent(GlobalSettingsEvent.SetTrackingProtectionEnabled(it))
                                },
                            )
                            LiteBoxInsetDivider(hasLeadingIcon = true)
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
                                    text = stringResource(
                                        R.string.admin_privacy_tracking_counter,
                                        strippedCountText,
                                    ),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                )
                            }
                        }
                    }
                }

                item(key = "clear_data") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        AdminSectionHeader(title = stringResource(R.string.admin_privacy_data_section))
                        AdminGroupCard {
                            AdminNavRow(
                                title = stringResource(R.string.admin_privacy_clear_cache),
                                summary = stringResource(R.string.admin_privacy_clear_cache_desc),
                                iconRes = CoreUiR.drawable.ic_litebox_cleaning,
                                enabled = !state.isClearingData,
                                showChevron = false,
                                onClick = { onEvent(GlobalSettingsEvent.RequestClearCache) },
                            )
                            LiteBoxInsetDivider(hasLeadingIcon = true)
                            AdminNavRow(
                                title = stringResource(R.string.admin_privacy_clear_cookies),
                                summary = stringResource(R.string.admin_privacy_clear_cookies_desc),
                                iconRes = CoreUiR.drawable.ic_litebox_delete,
                                enabled = !state.isClearingData,
                                showChevron = false,
                                onClick = { onEvent(GlobalSettingsEvent.RequestClearCookiesAndSiteData) },
                            )
                            LiteBoxInsetDivider(hasLeadingIcon = true)
                            AdminNavRow(
                                title = stringResource(R.string.admin_privacy_clear_ssl),
                                summary = stringResource(R.string.admin_privacy_clear_ssl_desc),
                                iconRes = CoreUiR.drawable.ic_litebox_warning,
                                enabled = !state.isClearingData,
                                showChevron = false,
                                onClick = { onEvent(GlobalSettingsEvent.RequestClearSslOverrides) },
                            )
                        }
                    }
                }

                item(key = "reset_prompts") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        AdminSectionHeader(title = stringResource(R.string.admin_privacy_prompts_section))
                        AdminGroupCard {
                            AdminNavRow(
                                title = stringResource(R.string.admin_privacy_reset_tooltips),
                                summary = stringResource(R.string.admin_privacy_reset_tooltips_desc),
                                iconRes = CoreUiR.drawable.ic_litebox_refresh,
                                showChevron = false,
                                onClick = { onEvent(GlobalSettingsEvent.ResetTooltips) },
                            )
                            LiteBoxInsetDivider(hasLeadingIcon = true)
                            AdminNavRow(
                                title = stringResource(R.string.admin_privacy_reset_warnings),
                                summary = stringResource(R.string.admin_privacy_reset_warnings_desc),
                                iconRes = CoreUiR.drawable.ic_litebox_refresh,
                                showChevron = false,
                                onClick = { onEvent(GlobalSettingsEvent.ResetWarnings) },
                            )
                        }
                    }
                }
            }
        }
    }
}
