package ai.id.vasperalabs.litebox.feature.admin.ui

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import ai.id.vasperalabs.litebox.core.ui.brand.LiteBoxBrandMark
import ai.id.vasperalabs.litebox.core.ui.brand.LiteBoxBrandMarkStyle
import ai.id.vasperalabs.litebox.core.ui.components.liteBoxPressScale
import ai.id.vasperalabs.litebox.feature.admin.R
import ai.id.vasperalabs.litebox.feature.admin.settings.GlobalSettingsEvent
import ai.id.vasperalabs.litebox.feature.admin.settings.GlobalSettingsUiState
import ai.id.vasperalabs.litebox.core.ui.R as CoreUiR

/** About LiteBox screen with 7-tap / long-press Diagnostics unlock, zero-telemetry overview, and licenses. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
fun AboutSettingsScreen(
    state: GlobalSettingsUiState,
    onBack: () -> Unit,
    onEvent: (GlobalSettingsEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val tapHintCount = remainingDebugTapsHint(state.debugTapCount)
    val versionDisplay = state.appVersionName.ifBlank { "1.0" }

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            AdminTopBar(
                title = stringResource(R.string.admin_about_title),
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
            item(key = "header_identity") {
                AdminGroupCard {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        LiteBoxBrandMark(
                            size = 52.dp,
                            style = LiteBoxBrandMarkStyle.GradientTile,
                        )
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = stringResource(R.string.admin_home_title),
                                style = MaterialTheme.typography.titleLarge,
                                modifier = Modifier.semantics { heading() },
                            )
                            Text(
                                text = stringResource(R.string.admin_about_tagline),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            item(key = "version_unlock_card") {
                val versionCardInteraction = remember { MutableInteractionSource() }
                AdminGroupCard(
                    modifier = Modifier.liteBoxPressScale(versionCardInteraction),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp)
                            .combinedClickable(
                                interactionSource = versionCardInteraction,
                                indication = ripple(),
                                role = Role.Button,
                                onClickLabel = stringResource(R.string.admin_about_version_tap_label),
                                onLongClickLabel = stringResource(R.string.admin_about_version_long_press_label),
                                onClick = { onEvent(GlobalSettingsEvent.TapAboutVersion) },
                                onLongClick = { onEvent(GlobalSettingsEvent.LongPressAboutVersion) },
                            )
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.admin_about_version_title),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            text = stringResource(
                                R.string.admin_about_app_version,
                                versionDisplay,
                                state.appVersionCode,
                            ),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        if (state.rustCoreVersion.isNotBlank()) {
                            Text(
                                text = stringResource(
                                    R.string.admin_about_rust_version,
                                    state.rustCoreVersion,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                        if (tapHintCount != null) {
                            Text(
                                text = pluralStringResource(
                                    R.plurals.admin_about_debug_taps_remaining,
                                    tapHintCount,
                                    tapHintCount,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            )
                        }
                    }
                }
            }

            item(key = "privacy_overview") {
                AdminGroupCard {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.admin_about_privacy_title),
                            style = MaterialTheme.typography.titleMedium,
                        )
                        Text(
                            text = stringResource(R.string.admin_about_privacy_body),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }

            item(key = "open_source_licenses") {
                OutlinedButton(
                    onClick = { onEvent(GlobalSettingsEvent.OpenOpenSourceLicenses) },
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) {
                    Icon(
                        painter = painterResource(CoreUiR.drawable.ic_litebox_info),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(text = stringResource(R.string.admin_about_licenses_button))
                }
            }
        }
    }
}
