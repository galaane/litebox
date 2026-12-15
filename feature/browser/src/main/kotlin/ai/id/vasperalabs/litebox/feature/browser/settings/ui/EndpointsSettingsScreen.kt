package ai.id.vasperalabs.litebox.feature.browser.settings.ui

import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ai.id.vasperalabs.litebox.core.model.Endpoint
import ai.id.vasperalabs.litebox.core.model.EndpointRole
import ai.id.vasperalabs.litebox.core.ui.components.LiteBoxInsetDivider
import ai.id.vasperalabs.litebox.core.ui.components.liteBoxPressScale
import ai.id.vasperalabs.litebox.feature.browser.R
import ai.id.vasperalabs.litebox.feature.browser.settings.EndpointTestState
import ai.id.vasperalabs.litebox.feature.browser.settings.LiteAppSettingsEvent
import ai.id.vasperalabs.litebox.feature.browser.settings.LiteAppSettingsUiState
import java.text.DateFormat
import java.util.Date
import ai.id.vasperalabs.litebox.core.ui.R as CoreUiR

/** Role-aware endpoint management screen with discovered feed suggestions and live Rust feed/monitor testing. */
@Composable
fun EndpointsSettingsScreen(
    role: EndpointRole,
    state: LiteAppSettingsUiState,
    onBack: () -> Unit,
    onEvent: (LiteAppSettingsEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val meta = SettingsUiPolicy.endpointRoleMetadata(role)
    val endpoints = state.endpointsByRole[role].orEmpty()
    val discoveredFeeds = if (role == EndpointRole.FEED) {
        state.discoveredPageMetadata?.feedUrls.orEmpty()
    } else {
        emptyList()
    }
    val existingFeedUrls = remember(endpoints) { endpoints.map { it.url }.toSet() }
    val hasActiveTestResult = meta.supportsTest && (
        state.endpointTestState.isTesting ||
            state.endpointTestState.testedUrl != null ||
            state.endpointTestState.matchedCount != null ||
            state.endpointTestState.errorMessage != null
        )

    val fabInteraction = remember { MutableInteractionSource() }

    SettingsScaffold(
        title = stringResource(meta.titleRes),
        state = state,
        onBack = onBack,
        modifier = modifier,
        floatingActionButton = {
            if (!state.isIncognito && !state.liteAppKey.isNullOrBlank()) {
                FloatingActionButton(
                    onClick = { onEvent(LiteAppSettingsEvent.OpenAddEndpointModal(role = role)) },
                    interactionSource = fabInteraction,
                    shape = RoundedCornerShape(16.dp),
                    containerColor = MaterialTheme.colorScheme.primary,
                    contentColor = MaterialTheme.colorScheme.onPrimary,
                    modifier = Modifier.liteBoxPressScale(fabInteraction),
                ) {
                    Icon(
                        painter = painterResource(CoreUiR.drawable.ic_litebox_add),
                        contentDescription = stringResource(meta.addActionRes),
                    )
                }
            }
        },
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(start = 16.dp, top = 16.dp, end = 16.dp, bottom = 88.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "endpoint_role_info") {
                RoleExplanationCard(meta = meta)
            }

            if (discoveredFeeds.isNotEmpty()) {
                item(key = "discovered_feeds_section") {
                    DiscoveredFeedsSection(
                        feedUrls = discoveredFeeds,
                        existingUrls = existingFeedUrls,
                        onAddFeed = { url -> onEvent(LiteAppSettingsEvent.AddDiscoveredFeed(url)) },
                    )
                }
            }

            if (hasActiveTestResult) {
                item(key = "endpoint_test_result") {
                    EndpointTestResultCard(
                        testState = state.endpointTestState,
                        onClear = { onEvent(LiteAppSettingsEvent.ClearEndpointTest) },
                    )
                }
            }

            if (endpoints.isEmpty()) {
                item(key = "endpoints_empty") {
                    SettingsGroupCard {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp),
                        ) {
                            Text(
                                text = stringResource(meta.emptyStateRes),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            FilledTonalButton(
                                onClick = { onEvent(LiteAppSettingsEvent.OpenAddEndpointModal(role = role)) },
                                shape = RoundedCornerShape(14.dp),
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Icon(
                                    painter = painterResource(CoreUiR.drawable.ic_litebox_add),
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(text = stringResource(meta.addActionRes))
                            }
                        }
                    }
                }
            } else {
                items(
                    items = endpoints,
                    key = { it.id },
                ) { endpoint ->
                    EndpointCardRow(
                        endpoint = endpoint,
                        supportsTest = meta.supportsTest,
                        supportsSelector = meta.supportsSelector,
                        isTesting = state.endpointTestState.isTesting &&
                            state.endpointTestState.testedUrl == endpoint.url,
                        onToggleEnabled = { enabled ->
                            onEvent(LiteAppSettingsEvent.ToggleEndpointEnabled(endpoint.id, enabled))
                        },
                        onTest = {
                            onEvent(LiteAppSettingsEvent.TestEndpoint(role, endpoint.url, endpoint.selector))
                        },
                        onEdit = { onEvent(LiteAppSettingsEvent.OpenEditEndpointModal(endpoint)) },
                        onDelete = { onEvent(LiteAppSettingsEvent.RequestDeleteEndpoint(endpoint)) },
                    )
                }
            }
        }
    }
}

@Composable
private fun RoleExplanationCard(meta: EndpointRoleUiMeta) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = stringResource(meta.descriptionRes),
                style = MaterialTheme.typography.bodySmall,
            )
            if (meta.placeholderTokens.isNotEmpty()) {
                Text(
                    text = stringResource(
                        R.string.settings_endpoints_placeholder_guide,
                        meta.placeholderTokens.joinToString(", "),
                    ),
                    style = MaterialTheme.typography.labelMedium.copy(fontFamily = FontFamily.Monospace),
                )
            }
            if (meta.supportsSelector) {
                Text(
                    text = stringResource(R.string.settings_endpoints_monitor_selector_hint),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun DiscoveredFeedsSection(
    feedUrls: List<String>,
    existingUrls: Set<String>,
    onAddFeed: (String) -> Unit,
) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        SettingsSectionHeader(title = stringResource(R.string.settings_endpoints_discovered_feeds_heading))
        SettingsGroupCard {
            feedUrls.forEachIndexed { index, url ->
                if (index > 0) {
                    LiteBoxInsetDivider(hasLeadingIcon = true)
                }
                val alreadyAdded = url in existingUrls
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    Icon(
                        painter = painterResource(CoreUiR.drawable.ic_litebox_rss_feed),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp),
                    )
                    Text(
                        text = url,
                        style = MaterialTheme.typography.bodySmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f),
                    )
                    FilledTonalButton(
                        onClick = { onAddFeed(url) },
                        enabled = !alreadyAdded,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(
                            text = stringResource(
                                if (alreadyAdded) R.string.settings_endpoints_feed_added else R.string.settings_add,
                            ),
                        )
                    }
                }
            }
        }
    }
}

/** Shared live Feed/Monitor test result card used both on [EndpointsSettingsScreen] and inside `EditEndpoint` modal. */
@Composable
fun EndpointTestResultCard(
    testState: EndpointTestState,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val dateFormatter = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }

    SettingsGroupCard(
        modifier = modifier.semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = stringResource(R.string.settings_endpoints_test_result_heading),
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier
                        .weight(1f)
                        .semantics { heading() },
                )
                IconButton(
                    onClick = onClear,
                    modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                ) {
                    Icon(
                        painter = painterResource(CoreUiR.drawable.ic_litebox_close),
                        contentDescription = stringResource(CoreUiR.string.dismiss),
                    )
                }
            }

            if (testState.isTesting) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text(
                    text = stringResource(
                        R.string.settings_endpoints_test_running,
                        testState.testedUrl.orEmpty(),
                    ),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            } else if (testState.errorMessage != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(
                        painter = painterResource(CoreUiR.drawable.ic_litebox_warning),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.error,
                        modifier = Modifier.size(18.dp),
                    )
                    Text(
                        text = testState.errorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            } else if (testState.matchedCount != null) {
                Text(
                    text = pluralStringResource(
                        R.plurals.settings_endpoints_test_matched_count,
                        testState.matchedCount,
                        testState.matchedCount,
                    ),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )

                if (testState.previewEntries.isEmpty()) {
                    Text(
                        text = stringResource(R.string.settings_endpoints_test_no_entries),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    testState.previewEntries.forEachIndexed { index, entry ->
                        if (index > 0) {
                            LiteBoxInsetDivider(hasLeadingIcon = false)
                        }
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            Text(
                                text = entry.title.ifBlank { entry.url },
                                style = MaterialTheme.typography.bodyMedium,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = entry.url,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (entry.publishedAtMs > 0L) {
                                Text(
                                    text = dateFormatter.format(Date(entry.publishedAtMs)),
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun EndpointCardRow(
    endpoint: Endpoint,
    supportsTest: Boolean,
    supportsSelector: Boolean,
    isTesting: Boolean,
    onToggleEnabled: (Boolean) -> Unit,
    onTest: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    SettingsGroupCard {
        Column(modifier = Modifier.fillMaxWidth()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .toggleable(
                        value = endpoint.enabled,
                        role = Role.Switch,
                        onValueChange = onToggleEnabled,
                    )
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Text(
                        text = endpoint.name,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = endpoint.url,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                    val selectorText = endpoint.selector?.trim()?.takeIf { it.isNotEmpty() }
                    if (supportsSelector && selectorText != null) {
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHighest,
                        ) {
                            Text(
                                text = stringResource(R.string.settings_endpoints_selector_badge, selectorText),
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = FontFamily.Monospace),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp),
                            )
                        }
                    }
                }
                Spacer(modifier = Modifier.width(12.dp))
                Switch(
                    checked = endpoint.enabled,
                    onCheckedChange = null,
                )
            }

            LiteBoxInsetDivider(hasLeadingIcon = false)

            FlowRow(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 12.dp, vertical = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (supportsTest) {
                    OutlinedButton(
                        onClick = onTest,
                        enabled = !isTesting,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Icon(
                            painter = painterResource(CoreUiR.drawable.ic_litebox_play_test),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(
                            text = stringResource(
                                if (isTesting) R.string.settings_testing else R.string.settings_test,
                            ),
                        )
                    }
                }

                OutlinedButton(
                    onClick = onEdit,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(
                        painter = painterResource(CoreUiR.drawable.ic_litebox_edit),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(text = stringResource(R.string.settings_edit))
                }

                IconButton(
                    onClick = onDelete,
                    modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                ) {
                    Icon(
                        painter = painterResource(CoreUiR.drawable.ic_litebox_delete),
                        contentDescription = stringResource(R.string.settings_endpoints_delete_cd, endpoint.name),
                        tint = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
    }
}
