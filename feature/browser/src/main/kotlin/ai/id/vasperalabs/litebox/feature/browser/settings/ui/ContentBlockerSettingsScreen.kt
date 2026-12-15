package ai.id.vasperalabs.litebox.feature.browser.settings.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import ai.id.vasperalabs.litebox.core.ui.blocker.BlockListCatalogSection
import ai.id.vasperalabs.litebox.core.ui.components.LiteBoxInsetDivider
import ai.id.vasperalabs.litebox.feature.browser.R
import ai.id.vasperalabs.litebox.feature.browser.settings.LiteAppSettingsEvent
import ai.id.vasperalabs.litebox.feature.browser.settings.LiteAppSettingsUiState
import ai.id.vasperalabs.litebox.core.ui.R as CoreUiR

/**
 * Per-Lite-App Content Blocker screen pairing the per-app enable switch (`settings.blockMalware`)
 * with the reusable global [BlockListCatalogSection] from `:core:ui`.
 */
@Composable
fun ContentBlockerSettingsScreen(
    state: LiteAppSettingsUiState,
    onBack: () -> Unit,
    onEvent: (LiteAppSettingsEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    SettingsScaffold(
        title = stringResource(R.string.settings_blocker_title),
        state = state,
        onBack = onBack,
        modifier = modifier,
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            SettingsGroupCard {
                SettingsSwitchRow(
                    title = stringResource(R.string.settings_blocker_enable_for_app),
                    subtitle = stringResource(R.string.settings_blocker_enable_for_app_desc),
                    iconRes = CoreUiR.drawable.ic_litebox_shield,
                    checked = state.settings.blockMalware,
                    onCheckedChange = { onEvent(LiteAppSettingsEvent.SetBlockMalware(it)) },
                )
            }

            LiteBoxInsetDivider(hasLeadingIcon = false)

            SettingsSectionHeader(title = stringResource(R.string.settings_blocker_catalog_heading))

            BlockListCatalogSection(
                blockLists = state.blockLists,
                blockedHostCount = state.blockedHostCount,
                lastFetchedMs = state.contentBlockerLastFetchedMs,
                isSyncing = state.isSyncingBlockLists,
                errorMessage = state.blockListError,
                onRefresh = { onEvent(LiteAppSettingsEvent.RefreshBlockLists) },
                onToggleEnabled = { id, enabled ->
                    onEvent(LiteAppSettingsEvent.ToggleBlockListEnabled(id, enabled))
                },
                onRequestAddList = { onEvent(LiteAppSettingsEvent.OpenAddBlockListModal) },
                onRequestDeleteList = { list -> onEvent(LiteAppSettingsEvent.RequestDeleteBlockList(list)) },
                onDismissError = { onEvent(LiteAppSettingsEvent.DismissBlockListError) },
            )
        }
    }
}
