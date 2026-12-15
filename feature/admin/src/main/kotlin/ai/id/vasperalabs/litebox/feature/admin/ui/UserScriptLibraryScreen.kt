package ai.id.vasperalabs.litebox.feature.admin.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ai.id.vasperalabs.litebox.feature.admin.R
import ai.id.vasperalabs.litebox.feature.admin.userscripts.UserScriptLibraryEvent
import ai.id.vasperalabs.litebox.feature.admin.userscripts.UserScriptLibraryItemUi
import ai.id.vasperalabs.litebox.feature.admin.userscripts.UserScriptLibraryUiState
import ai.id.vasperalabs.litebox.core.ui.R as CoreUiR

/** Pure UI policy determining whether a curated [UserScriptLibraryItemUi] already has a matching installed file. */
internal fun isUserScriptLibraryInstalled(item: UserScriptLibraryItemUi): Boolean =
    item.installedFileName != null

/** Curated and custom-catalog UserScripts Library screen with search, category chips, and preview-before-install. */
@Composable
fun UserScriptLibraryScreen(
    state: UserScriptLibraryUiState,
    onBack: () -> Unit,
    onEvent: (UserScriptLibraryEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            AdminTopBar(
                title = stringResource(R.string.admin_userscripts_library_title),
                onBack = onBack,
                actions = {
                    IconButton(
                        onClick = { onEvent(UserScriptLibraryEvent.LoadLibrary(forceNetwork = true)) },
                        enabled = !state.isLoading,
                        modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                    ) {
                        Icon(
                            painter = painterResource(CoreUiR.drawable.ic_litebox_refresh),
                            contentDescription = stringResource(R.string.admin_userscripts_library_refresh_cd),
                        )
                    }
                    IconButton(
                        onClick = { onEvent(UserScriptLibraryEvent.OpenCustomCatalogModal) },
                        modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                    ) {
                        Icon(
                            painter = painterResource(CoreUiR.drawable.ic_litebox_tune),
                            contentDescription = stringResource(R.string.admin_userscripts_library_custom_catalog_cd),
                        )
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            if (state.isLoading) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                if (!state.bannerMessage.isNullOrBlank()) {
                    UserScriptLibraryNoticeBanner(
                        message = state.bannerMessage,
                        showReset = state.customCatalogUrl != null,
                        onReset = { onEvent(UserScriptLibraryEvent.ResetCustomCatalogUrl) },
                    )
                } else if (state.usingCustomCatalog && !state.customCatalogUrl.isNullOrBlank()) {
                    UserScriptLibraryNoticeBanner(
                        message = stringResource(R.string.admin_library_custom_active, state.customCatalogUrl),
                        showReset = true,
                        onReset = { onEvent(UserScriptLibraryEvent.ResetCustomCatalogUrl) },
                    )
                }

                AdminSearchField(
                    query = state.searchQuery,
                    onQueryChange = { onEvent(UserScriptLibraryEvent.UpdateLibrarySearchQuery(it)) },
                    label = stringResource(R.string.admin_userscripts_library_search_label),
                    placeholder = stringResource(R.string.admin_userscripts_library_search_placeholder),
                )

                if (state.categories.isNotEmpty()) {
                    LazyRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        item(key = "cat_all") {
                            FilterChip(
                                selected = state.selectedCategory == null,
                                onClick = { onEvent(UserScriptLibraryEvent.SelectLibraryCategory(null)) },
                                label = { Text(text = stringResource(R.string.admin_library_category_all)) },
                                modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                            )
                        }
                        items(
                            items = state.categories,
                            key = { it },
                        ) { category ->
                            val isSelected = state.selectedCategory.equals(category, ignoreCase = true)
                            FilterChip(
                                selected = isSelected,
                                onClick = {
                                    onEvent(
                                        UserScriptLibraryEvent.SelectLibraryCategory(
                                            if (isSelected) null else category,
                                        ),
                                    )
                                },
                                label = { Text(text = category) },
                                modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                            )
                        }
                    }
                }
            }

            if (!state.isLoading && state.visibleItems.isEmpty()) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(16.dp),
                ) {
                    AdminEmptyStateCard(
                        iconRes = CoreUiR.drawable.ic_litebox_library,
                        title = stringResource(R.string.admin_userscripts_library_empty_title),
                        body = stringResource(R.string.admin_userscripts_library_empty_body),
                        actions = {
                            if (state.searchQuery.isNotBlank() || state.selectedCategory != null) {
                                OutlinedButton(
                                    onClick = {
                                        onEvent(UserScriptLibraryEvent.UpdateLibrarySearchQuery(""))
                                        onEvent(UserScriptLibraryEvent.SelectLibraryCategory(null))
                                    },
                                    modifier = Modifier.heightIn(min = 48.dp),
                                ) {
                                    Text(text = stringResource(R.string.admin_action_clear_filters))
                                }
                            }
                        },
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth(),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    items(
                        items = state.visibleItems,
                        key = { it.item.id },
                    ) { entry ->
                        UserScriptLibraryCard(
                            entry = entry,
                            activeInstallId = state.activeInstallId,
                            onPreviewInstall = {
                                onEvent(UserScriptLibraryEvent.PreviewLibraryScript(entry.item.id))
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun UserScriptLibraryNoticeBanner(
    message: String,
    showReset: Boolean,
    onReset: () -> Unit,
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, top = 6.dp, end = 6.dp, bottom = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painter = painterResource(CoreUiR.drawable.ic_litebox_info),
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Spacer(modifier = Modifier.width(10.dp))
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier
                    .weight(1f)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
            if (showReset) {
                TextButton(
                    onClick = onReset,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(text = stringResource(R.string.admin_library_reset_catalog))
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun UserScriptLibraryCard(
    entry: UserScriptLibraryItemUi,
    activeInstallId: String?,
    onPreviewInstall: () -> Unit,
) {
    val item = entry.item
    val isInstalled = isUserScriptLibraryInstalled(entry)
    val isThisLoading = activeInstallId == item.id
    val anyLoading = activeInstallId != null

    AdminGroupCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.Top,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Surface(
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primaryContainer,
                    contentColor = MaterialTheme.colorScheme.onPrimaryContainer,
                    modifier = Modifier.size(48.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            painter = painterResource(CoreUiR.drawable.ic_litebox_code),
                            contentDescription = null,
                            modifier = Modifier.size(24.dp),
                        )
                    }
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        Text(
                            text = item.name,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        ) {
                            Text(
                                text = item.category,
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            )
                        }
                        Surface(
                            shape = RoundedCornerShape(8.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHighest,
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        ) {
                            Text(
                                text = stringResource(R.string.admin_userscripts_version_prefix, item.version),
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                            )
                        }
                        if (isInstalled) {
                            Surface(
                                shape = RoundedCornerShape(8.dp),
                                color = MaterialTheme.colorScheme.tertiaryContainer,
                                contentColor = MaterialTheme.colorScheme.onTertiaryContainer,
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                ) {
                                    Icon(
                                        painter = painterResource(CoreUiR.drawable.ic_litebox_check),
                                        contentDescription = null,
                                        modifier = Modifier.size(12.dp),
                                    )
                                    Text(
                                        text = stringResource(R.string.admin_userscripts_library_installed_badge),
                                        style = MaterialTheme.typography.labelSmall,
                                    )
                                }
                            }
                        }
                    }

                    val authorSuffix = item.author?.takeIf { it.isNotBlank() }?.let { author ->
                        " · ${stringResource(R.string.admin_userscripts_library_author, author)}"
                    }.orEmpty()
                    Text(
                        text = "${item.fileName}$authorSuffix",
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = item.matchSummary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (item.description.isNotBlank()) {
                Text(
                    text = item.description,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                val actionLabel = stringResource(
                    when {
                        isThisLoading -> R.string.admin_userscripts_library_loading
                        isInstalled -> R.string.admin_userscripts_library_reinstall
                        else -> R.string.admin_userscripts_library_install
                    },
                )
                if (isInstalled) {
                    FilledTonalButton(
                        onClick = onPreviewInstall,
                        enabled = !anyLoading,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(text = actionLabel)
                    }
                } else {
                    Button(
                        onClick = onPreviewInstall,
                        enabled = !anyLoading,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(text = actionLabel)
                    }
                }
            }
        }
    }
}
