package ai.id.vasperalabs.litebox.feature.admin.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import ai.id.vasperalabs.litebox.core.ui.blocker.BlockListCatalogSection
import ai.id.vasperalabs.litebox.feature.admin.R
import ai.id.vasperalabs.litebox.feature.admin.settings.GlobalSettingsEvent
import ai.id.vasperalabs.litebox.feature.admin.settings.GlobalSettingsUiState

/** Global Content Blocker catalog screen embedding `:core:ui`'s [BlockListCatalogSection] plus custom catalog settings. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ContentBlockerSettingsScreen(
    state: GlobalSettingsUiState,
    onBack: () -> Unit,
    onEvent: (GlobalSettingsEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            AdminTopBar(
                title = stringResource(R.string.admin_blocker_title),
                onBack = onBack,
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            AdminGroupCard {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Text(
                        text = stringResource(R.string.admin_blocker_catalog_card_title),
                        style = MaterialTheme.typography.titleMedium,
                    )
                    Text(
                        text = state.customContentBlockersUrl
                            ?.takeIf { it.isNotBlank() }
                            ?: stringResource(R.string.admin_blocker_catalog_bundled),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = { onEvent(GlobalSettingsEvent.OpenCustomBlockerCatalogModal) },
                            modifier = Modifier.heightIn(min = 48.dp),
                        ) {
                            Text(text = stringResource(R.string.admin_blocker_catalog_custom_button))
                        }
                        if (!state.customContentBlockersUrl.isNullOrBlank()) {
                            TextButton(
                                onClick = { onEvent(GlobalSettingsEvent.ResetCustomBlockerCatalogToBundled) },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Text(text = stringResource(R.string.admin_blocker_catalog_reset_button))
                            }
                        }
                    }
                }
            }

            BlockListCatalogSection(
                blockLists = state.blockLists,
                blockedHostCount = state.blockedHostCount,
                lastFetchedMs = state.contentBlockerLastFetchedMs,
                isSyncing = state.isSyncingBlockLists,
                errorMessage = state.blockListErrorMessage,
                onRefresh = { onEvent(GlobalSettingsEvent.RefreshBlockLists) },
                onToggleEnabled = { id, enabled ->
                    onEvent(GlobalSettingsEvent.ToggleBlockListEnabled(id, enabled))
                },
                onRequestAddList = { onEvent(GlobalSettingsEvent.OpenAddBlockListModal) },
                onRequestDeleteList = { list -> onEvent(GlobalSettingsEvent.RequestDeleteBlockList(list)) },
                onDismissError = { onEvent(GlobalSettingsEvent.DismissBlockListError) },
            )
        }
    }
}
