package com.galaane.litebox.feature.admin.ui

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
import androidx.compose.foundation.lazy.itemsIndexed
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.galaane.litebox.core.ui.icons.LiteAppIconAvatar
import com.galaane.litebox.feature.admin.R
import com.galaane.litebox.feature.admin.create.LibraryRecipeUi
import com.galaane.litebox.feature.admin.create.LibraryUiState
import com.galaane.litebox.feature.admin.create.LiteAppsLibraryEvent
import com.galaane.litebox.core.ui.R as CoreUiR

/** Curated and custom-catalog Lite-Apps Library screen with category chips, search, and 1-tap Install / Customize. */
@Composable
fun LiteAppsLibraryScreen(
    state: LibraryUiState,
    onBack: () -> Unit,
    onEvent: (LiteAppsLibraryEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            AdminTopBar(
                title = stringResource(R.string.admin_library_title),
                onBack = onBack,
                actions = {
                    IconButton(
                        onClick = { onEvent(LiteAppsLibraryEvent.LoadLibrary(forceNetwork = true)) },
                        enabled = !state.isLoading,
                        modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                    ) {
                        Icon(
                            painter = painterResource(CoreUiR.drawable.ic_litebox_refresh),
                            contentDescription = stringResource(R.string.admin_library_refresh_cd),
                        )
                    }
                    IconButton(
                        onClick = { onEvent(LiteAppsLibraryEvent.OpenCustomCatalogModal) },
                        modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                    ) {
                        Icon(
                            painter = painterResource(CoreUiR.drawable.ic_litebox_tune),
                            contentDescription = stringResource(R.string.admin_library_custom_catalog_cd),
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
                    LibraryNoticeBanner(
                        message = state.bannerMessage,
                        showReset = state.customCatalogUrl != null,
                        onReset = { onEvent(LiteAppsLibraryEvent.ResetCustomCatalogToBundled) },
                    )
                } else if (state.usingCustomCatalog && !state.customCatalogUrl.isNullOrBlank()) {
                    LibraryNoticeBanner(
                        message = stringResource(R.string.admin_library_custom_active, state.customCatalogUrl),
                        showReset = true,
                        onReset = { onEvent(LiteAppsLibraryEvent.ResetCustomCatalogToBundled) },
                    )
                }

                AdminSearchField(
                    query = state.searchQuery,
                    onQueryChange = { onEvent(LiteAppsLibraryEvent.UpdateLibrarySearch(it)) },
                    label = stringResource(R.string.admin_library_search_label),
                    placeholder = stringResource(R.string.admin_library_search_placeholder),
                )

                if (state.categories.isNotEmpty()) {
                    LazyRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        item(key = "cat_all") {
                            FilterChip(
                                selected = state.selectedCategory == null,
                                onClick = { onEvent(LiteAppsLibraryEvent.SelectLibraryCategory(null)) },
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
                                        LiteAppsLibraryEvent.SelectLibraryCategory(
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

            if (!state.isLoading && state.visibleRecipes.isEmpty()) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxWidth()
                        .padding(16.dp),
                ) {
                    AdminEmptyStateCard(
                        iconRes = CoreUiR.drawable.ic_litebox_library,
                        title = stringResource(R.string.admin_library_empty_title),
                        body = stringResource(R.string.admin_library_empty_body),
                        actions = {
                            if (state.searchQuery.isNotBlank() || state.selectedCategory != null) {
                                OutlinedButton(
                                    onClick = {
                                        onEvent(LiteAppsLibraryEvent.UpdateLibrarySearch(""))
                                        onEvent(LiteAppsLibraryEvent.SelectLibraryCategory(null))
                                    },
                                    shape = RoundedCornerShape(12.dp),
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
                    itemsIndexed(
                        items = state.visibleRecipes,
                        key = { index, recipe -> "${index}_${recipe.item.startUrl}" },
                    ) { _, recipe ->
                        LibraryRecipeCard(
                            recipe = recipe,
                            installingUrl = state.installingUrl,
                            onInstall = { onEvent(LiteAppsLibraryEvent.InstallRecipe(recipe.item)) },
                            onCustomize = { onEvent(LiteAppsLibraryEvent.CustomizeRecipe(recipe.item)) },
                            onOpenInstalled = { key ->
                                onEvent(LiteAppsLibraryEvent.OpenInstalledRecipe(key))
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun LibraryNoticeBanner(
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
                    shape = RoundedCornerShape(12.dp),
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
private fun LibraryRecipeCard(
    recipe: LibraryRecipeUi,
    installingUrl: String?,
    onInstall: () -> Unit,
    onCustomize: () -> Unit,
    onOpenInstalled: (String) -> Unit,
) {
    val item = recipe.item
    val isThisInstalling = installingUrl == item.startUrl
    val anyInstalling = installingUrl != null

    AdminGroupCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                LiteAppIconAvatar(
                    name = item.name,
                    themeColorHex = item.themeColorHex,
                    iconFile = null,
                    size = 48.dp,
                )
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = item.name,
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f, fill = false),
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
                    }
                    Text(
                        text = item.startUrl,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }

            if (!item.description.isNullOrBlank()) {
                Text(
                    text = item.description.orEmpty(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    onClick = onCustomize,
                    enabled = !anyInstalling,
                    shape = RoundedCornerShape(12.dp),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(text = stringResource(R.string.admin_library_customize))
                }

                val installedKey = recipe.installedLiteAppKey
                if (installedKey != null) {
                    FilledTonalButton(
                        onClick = { onOpenInstalled(installedKey) },
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(text = stringResource(R.string.admin_library_open))
                    }
                } else {
                    Button(
                        onClick = onInstall,
                        enabled = !anyInstalling,
                        shape = RoundedCornerShape(12.dp),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(
                            text = stringResource(
                                if (isThisInstalling) {
                                    R.string.admin_library_installing
                                } else {
                                    R.string.admin_library_install
                                },
                            ),
                        )
                    }
                }
            }
        }
    }
}
