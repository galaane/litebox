package com.galaane.litebox.feature.admin.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.compose.LocalPlatformContext
import coil3.request.ImageRequest
import com.galaane.litebox.core.model.SandboxId
import com.galaane.litebox.core.model.SandboxPalette
import com.galaane.litebox.core.ui.components.LiteBoxInsetDivider
import com.galaane.litebox.core.ui.icons.LiteAppIconAvatar
import com.galaane.litebox.core.ui.sandbox.SandboxBadge
import com.galaane.litebox.core.ui.theme.liteBoxColors
import com.galaane.litebox.core.ui.theme.toComposeColor
import com.galaane.litebox.feature.admin.R
import com.galaane.litebox.feature.admin.create.CreateLiteAppEvent
import com.galaane.litebox.feature.admin.create.CreateLiteAppUiState
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import com.galaane.litebox.core.ui.R as CoreUiR

internal val CREATE_THEME_SWATCH_SIZE_DP: Dp = 22.dp

/** Form screen for creating a Lite-App with off-Main page discovery, icon selection, theme color, sandbox, and feeds. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CreateLiteAppScreen(
    state: CreateLiteAppUiState,
    onBack: () -> Unit,
    onEvent: (CreateLiteAppEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val focusManager = LocalFocusManager.current

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            AdminTopBar(
                title = stringResource(R.string.admin_create_title),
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
            item(key = "url_and_name") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.Top,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedTextField(
                            value = state.urlInput,
                            onValueChange = { onEvent(CreateLiteAppEvent.UpdateUrlInput(it)) },
                            enabled = !state.isSaving,
                            singleLine = true,
                            isError = state.urlError != null,
                            label = { Text(text = stringResource(R.string.admin_create_url_label)) },
                            placeholder = { Text(text = stringResource(R.string.admin_create_url_placeholder)) },
                            supportingText = state.urlError?.let { errorText ->
                                {
                                    Text(
                                        text = errorText,
                                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                    )
                                }
                            },
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Uri,
                                imeAction = ImeAction.Search,
                            ),
                            keyboardActions = KeyboardActions(
                                onSearch = { onEvent(CreateLiteAppEvent.DiscoverPageMetadata) },
                            ),
                            modifier = Modifier.weight(1f),
                        )

                        FilledTonalButton(
                            onClick = { onEvent(CreateLiteAppEvent.DiscoverPageMetadata) },
                            enabled = !state.isSaving && !state.isDiscovering && state.urlInput.isNotBlank(),
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier
                                .padding(top = 8.dp)
                                .heightIn(min = 48.dp),
                        ) {
                            Text(
                                text = stringResource(
                                    if (state.isDiscovering) {
                                        R.string.admin_create_fetching_info
                                    } else {
                                        R.string.admin_create_fetch_info
                                    },
                                ),
                            )
                        }
                    }

                    if (state.isDiscovering) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }

                    if (!state.discoveryNotice.isNullOrBlank()) {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            color = MaterialTheme.colorScheme.secondaryContainer,
                            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 14.dp, vertical = 10.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Icon(
                                    painter = painterResource(CoreUiR.drawable.ic_litebox_info),
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Text(
                                    text = state.discoveryNotice,
                                    style = MaterialTheme.typography.bodySmall,
                                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                )
                            }
                        }
                    }

                    OutlinedTextField(
                        value = state.nameInput,
                        onValueChange = { onEvent(CreateLiteAppEvent.UpdateNameInput(it)) },
                        enabled = !state.isSaving,
                        singleLine = true,
                        isError = state.nameError != null,
                        label = { Text(text = stringResource(R.string.admin_create_name_label)) },
                        placeholder = { Text(text = stringResource(R.string.admin_create_name_placeholder)) },
                        supportingText = state.nameError?.let { errorText ->
                            {
                                Text(
                                    text = errorText,
                                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                )
                            }
                        },
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { focusManager.clearFocus() }),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }

            item(key = "icon_section") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    AdminSectionHeader(title = stringResource(R.string.admin_create_icon_section))
                    CreateIconPreviewCard(
                        state = state,
                        onEvent = onEvent,
                    )
                }
            }

            item(key = "appearance_and_isolation") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    AdminSectionHeader(title = stringResource(R.string.admin_create_appearance_section))
                    AdminGroupCard {
                        CreateThemeColorRow(
                            themeColorHex = state.themeColorHex,
                            enabled = !state.isSaving,
                            onClick = { onEvent(CreateLiteAppEvent.OpenThemeColorPicker) },
                        )
                        LiteBoxInsetDivider(hasLeadingIcon = true)
                        CreateSandboxRow(
                            state = state,
                            enabled = !state.isSaving,
                            onClick = { onEvent(CreateLiteAppEvent.OpenSandboxPicker) },
                        )
                        LiteBoxInsetDivider(hasLeadingIcon = true)
                        AdminSwitchRow(
                            title = stringResource(R.string.admin_create_add_to_home),
                            subtitle = stringResource(R.string.admin_create_add_to_home_desc),
                            iconRes = CoreUiR.drawable.ic_litebox_add_home,
                            checked = state.addToHomeScreen,
                            enabled = !state.isSaving,
                            onCheckedChange = { onEvent(CreateLiteAppEvent.ToggleAddToHomeScreen) },
                        )
                    }
                }
            }

            if (state.discoveredFeeds.isNotEmpty()) {
                item(key = "discovered_feeds") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        AdminSectionHeader(title = stringResource(R.string.admin_create_feeds_section))
                        AdminGroupCard {
                            state.discoveredFeeds.forEachIndexed { index, feed ->
                                if (index > 0) {
                                    LiteBoxInsetDivider(hasLeadingIcon = true)
                                }
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .toggleable(
                                            value = feed.selected,
                                            enabled = !state.isSaving,
                                            role = Role.Checkbox,
                                            onValueChange = {
                                                onEvent(CreateLiteAppEvent.ToggleDiscoveredFeed(feed.url))
                                            },
                                        )
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    Checkbox(
                                        checked = feed.selected,
                                        onCheckedChange = null,
                                        enabled = !state.isSaving,
                                    )
                                    Text(
                                        text = feed.url,
                                        style = MaterialTheme.typography.bodyMedium,
                                        modifier = Modifier.weight(1f),
                                    )
                                }
                            }
                        }
                    }
                }
            }

            if (!state.prefilledSearchUrl.isNullOrBlank()) {
                item(key = "prefilled_search_note") {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerLow,
                        border = BorderStroke(0.75.dp, MaterialTheme.liteBoxColors.frostedBorder),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 10.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Icon(
                                painter = painterResource(CoreUiR.drawable.ic_litebox_search),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                            Text(
                                text = stringResource(
                                    R.string.admin_create_search_prefill_note,
                                    state.prefilledSearchUrl,
                                ),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }

            item(key = "submit_actions") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (state.isSaving) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp, Alignment.End),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        OutlinedButton(
                            onClick = { onEvent(CreateLiteAppEvent.SubmitCreate(openAfterCreate = false)) },
                            enabled = !state.isSaving,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                        ) {
                            Text(
                                text = stringResource(
                                    if (state.isSaving) R.string.admin_create_saving else R.string.admin_create_submit,
                                ),
                            )
                        }
                        Button(
                            onClick = { onEvent(CreateLiteAppEvent.SubmitCreate(openAfterCreate = true)) },
                            enabled = !state.isSaving,
                            shape = RoundedCornerShape(14.dp),
                            modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                        ) {
                            Text(
                                text = stringResource(
                                    if (state.isSaving) {
                                        R.string.admin_create_saving
                                    } else {
                                        R.string.admin_create_submit_and_open
                                    },
                                ),
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CreateIconPreviewCard(
    state: CreateLiteAppUiState,
    onEvent: (CreateLiteAppEvent) -> Unit,
) {
    val pngBytes = state.pendingIconPngBytes
    var bytePreviewFailed by remember(pngBytes) { mutableStateOf(false) }

    AdminGroupCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(14.dp),
            ) {
                if (pngBytes != null && !bytePreviewFailed) {
                    val platformContext = LocalPlatformContext.current
                    val bytesHash = remember(pngBytes) { pngBytes.contentHashCode() }
                    val request = remember(platformContext, bytesHash, pngBytes) {
                        ImageRequest.Builder(platformContext)
                            .data(pngBytes)
                            .memoryCacheKey("create-preview:${pngBytes.size}:$bytesHash")
                            .build()
                    }
                    val borderColor = MaterialTheme.liteBoxColors.frostedBorder
                    val outerShape = remember { RoundedCornerShape(percent = 26) }
                    val innerShape = remember { RoundedCornerShape(percent = 25) }
                    Box(
                        modifier = Modifier
                            .clip(outerShape)
                            .background(MaterialTheme.colorScheme.surfaceContainer)
                            .border(width = 0.75.dp, color = borderColor, shape = outerShape)
                            .padding(7.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        AsyncImage(
                            model = request,
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            onError = { bytePreviewFailed = true },
                            modifier = Modifier
                                .size(56.dp)
                                .clip(innerShape)
                                .border(width = 0.75.dp, color = borderColor, shape = innerShape),
                        )
                    }
                } else {
                    LiteAppIconAvatar(
                        name = state.nameInput.ifBlank { state.urlInput },
                        themeColorHex = state.themeColorHex,
                        iconFile = null,
                        size = 56.dp,
                        framed = true,
                    )
                }

                FlowRow(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = { onEvent(CreateLiteAppEvent.RequestPickLocalIcon) },
                        enabled = !state.isSaving,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Icon(
                            painter = painterResource(CoreUiR.drawable.ic_litebox_image),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(text = stringResource(R.string.admin_create_pick_image))
                    }

                    OutlinedButton(
                        onClick = { onEvent(CreateLiteAppEvent.ResetIconToMonogram) },
                        enabled = !state.isSaving && (pngBytes != null || state.selectedIconUrl != null),
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Icon(
                            painter = painterResource(CoreUiR.drawable.ic_litebox_refresh),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Text(text = stringResource(R.string.admin_create_use_monogram))
                    }
                }
            }

            if (state.iconCandidates.isNotEmpty()) {
                Text(
                    text = stringResource(R.string.admin_create_icon_candidates_label),
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                LazyRow(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    itemsIndexed(
                        items = state.iconCandidates,
                        key = { index, url -> "${index}_$url" },
                    ) { index, url ->
                        val labelHost = remember(url) {
                            val parsed = url.toHttpUrlOrNull()
                            val segment = parsed?.pathSegments?.lastOrNull()?.takeIf { it.isNotBlank() }
                            segment ?: parsed?.host ?: url
                        }
                        FilterChip(
                            selected = state.selectedIconUrl == url,
                            enabled = !state.isSaving,
                            onClick = { onEvent(CreateLiteAppEvent.SelectDiscoveredIcon(url)) },
                            label = {
                                Text(
                                    text = stringResource(
                                        R.string.admin_create_icon_candidate_item,
                                        index + 1,
                                        labelHost,
                                    ),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            },
                            modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun CreateThemeColorRow(
    themeColorHex: String?,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val swatchColor = remember(themeColorHex) {
        SandboxPalette.parseThemeColorOrDefault(themeColorHex).toComposeColor()
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .graphicsLayer { alpha = if (enabled) 1f else 0.38f }
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val swatchShape = remember { RoundedCornerShape(8.dp) }
        Box(
            modifier = Modifier
                .size(CREATE_THEME_SWATCH_SIZE_DP)
                .clip(swatchShape)
                .background(swatchColor)
                .border(0.75.dp, MaterialTheme.liteBoxColors.frostedBorder, swatchShape),
        )
        Spacer(modifier = Modifier.width(14.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = stringResource(R.string.admin_create_theme_color_title),
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                text = themeColorHex ?: stringResource(R.string.admin_create_theme_color_default),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Icon(
            painter = painterResource(CoreUiR.drawable.ic_litebox_chevron_right),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun CreateSandboxRow(
    state: CreateLiteAppUiState,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .graphicsLayer { alpha = if (enabled) 1f else 0.38f }
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painter = painterResource(CoreUiR.drawable.ic_litebox_sandbox_circle),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(22.dp),
        )
        Spacer(modifier = Modifier.width(14.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Text(
                text = stringResource(R.string.admin_create_sandbox_title),
                style = MaterialTheme.typography.bodyLarge,
            )
            val customProfile = (state.selectedSandboxId as? SandboxId.CustomProfile)?.let { id ->
                state.customProfiles.firstOrNull { it.profileId == id.profileId }
            }
            val builtInLabel = (state.selectedSandboxId as? SandboxId.BuiltIn)?.let { id ->
                state.sandboxLabels[id.sandbox]
            }
            SandboxBadge(
                sandboxId = state.selectedSandboxId,
                customProfile = customProfile,
                customLabel = builtInLabel,
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Icon(
            painter = painterResource(CoreUiR.drawable.ic_litebox_chevron_right),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
    }
}
