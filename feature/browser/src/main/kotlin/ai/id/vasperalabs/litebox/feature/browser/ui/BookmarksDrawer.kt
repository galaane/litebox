package ai.id.vasperalabs.litebox.feature.browser.ui

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ai.id.vasperalabs.litebox.core.model.Endpoint
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.ui.components.LiteBoxGroupCard
import ai.id.vasperalabs.litebox.core.ui.components.LiteBoxInsetDivider
import ai.id.vasperalabs.litebox.core.ui.components.LiteBoxSectionHeader
import ai.id.vasperalabs.litebox.core.ui.icons.LiteAppIconAvatar
import ai.id.vasperalabs.litebox.core.ui.sandbox.SandboxBadge
import ai.id.vasperalabs.litebox.core.ui.theme.liteBoxColors
import ai.id.vasperalabs.litebox.feature.browser.BrowserEvent
import ai.id.vasperalabs.litebox.feature.browser.BrowserUiState
import ai.id.vasperalabs.litebox.feature.browser.R
import java.net.URI
import ai.id.vasperalabs.litebox.core.ui.R as CoreUiR

/**
 * Start-drawer UI displaying a framed [LiteAppIconAvatar] hero header, Bookmark CTA, and persisted
 * bookmarks grouped inside a [LiteBoxGroupCard] with [LiteBoxInsetDivider] rules.
 */
@Composable
fun BookmarksDrawer(
    state: BrowserUiState,
    onEvent: (BrowserEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val startHost = remember(state.startUrl) {
        extractStartHost(state.startUrl.orEmpty())
    }
    val canBookmarkCurrentPage = !state.isIncognito &&
        state.hasSavedLiteApp &&
        isHttpOrHttpsUrl(state.displayedUrl)
    val canEditBookmarks = !state.isIncognito && state.hasSavedLiteApp
    val displayAppName = state.liteAppName.trim().ifEmpty {
        stringResource(R.string.browser_default_lite_app)
    }
    val badgeSandboxId = when {
        state.isIncognito -> SandboxId.BuiltIn(Sandbox.INCOGNITO)
        state.sandboxId != SandboxId.BuiltIn(Sandbox.DEFAULT) -> state.sandboxId
        else -> null
    }

    Surface(
        modifier = modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
        ) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.surfaceContainerLow,
                contentColor = MaterialTheme.colorScheme.onSurface,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    LiteAppIconAvatar(
                        name = displayAppName,
                        themeColorHex = state.themeColorHex,
                        iconFile = state.iconFile,
                        size = 76.dp,
                        iconVersion = state.iconVersion,
                        framed = true,
                    )
                    Text(
                        text = displayAppName,
                        style = MaterialTheme.typography.titleMedium,
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.semantics { heading() },
                    )
                    if (startHost.isNotEmpty()) {
                        Text(
                            text = startHost,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (badgeSandboxId != null) {
                        SandboxBadge(
                            sandboxId = badgeSandboxId,
                            customProfile = state.customSandboxProfile,
                            customLabel = (badgeSandboxId as? SandboxId.BuiltIn)?.let {
                                state.sandboxLabels[it.sandbox]
                            },
                            isLocked = state.sandboxPolicy.requireAuth,
                            isEphemeral = state.sandboxPolicy.ephemeral,
                            hasProxy = state.sandboxPolicy.proxy != null,
                        )
                    }
                }
            }

            HorizontalDivider(
                thickness = 0.75.dp,
                color = MaterialTheme.liteBoxColors.insetDivider,
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                FilledTonalButton(
                    onClick = { onEvent(BrowserEvent.PromptAddBookmark) },
                    enabled = canBookmarkCurrentPage,
                    shape = RoundedCornerShape(14.dp),
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp),
                ) {
                    Icon(
                        painter = painterResource(CoreUiR.drawable.ic_litebox_bookmark_add),
                        contentDescription = null,
                        modifier = Modifier.size(18.dp),
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Text(
                        text = stringResource(R.string.bookmark_this_page),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                if (state.isIncognito && state.hasSavedLiteApp) {
                    Text(
                        text = stringResource(R.string.toast_bookmark_incognito_disabled),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
            }

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 16.dp),
                verticalArrangement = Arrangement.Top,
            ) {
                item(
                    key = "bookmarks_heading",
                    contentType = "header",
                ) {
                    LiteBoxSectionHeader(
                        title = stringResource(R.string.bookmarks_drawer_title),
                        modifier = Modifier.padding(bottom = 6.dp),
                    )
                }

                if (state.bookmarks.isEmpty()) {
                    item(
                        key = "bookmarks_empty",
                        contentType = "empty",
                    ) {
                        LiteBoxGroupCard {
                            Text(
                                text = stringResource(R.string.bookmarks_empty),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 16.dp, vertical = 16.dp),
                            )
                        }
                    }
                } else {
                    itemsIndexed(
                        items = state.bookmarks,
                        key = { _, endpoint -> endpoint.id },
                        contentType = { _, _ -> "bookmark" },
                    ) { index, endpoint ->
                        val isFirst = index == 0
                        val isLast = index == state.bookmarks.lastIndex
                        val rowShape = remember(isFirst, isLast) {
                            when {
                                isFirst && isLast -> RoundedCornerShape(16.dp)
                                isFirst -> RoundedCornerShape(topStart = 16.dp, topEnd = 16.dp)
                                isLast -> RoundedCornerShape(bottomStart = 16.dp, bottomEnd = 16.dp)
                                else -> RoundedCornerShape(0.dp)
                            }
                        }
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = rowShape,
                            color = MaterialTheme.colorScheme.surfaceContainerLow,
                            contentColor = MaterialTheme.colorScheme.onSurface,
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                if (!isFirst) {
                                    LiteBoxInsetDivider(hasLeadingIcon = true)
                                }
                                BookmarkItemRow(
                                    endpoint = endpoint,
                                    canDelete = canEditBookmarks,
                                    onOpen = { onEvent(BrowserEvent.OpenBookmark(endpoint.url)) },
                                    onDelete = { onEvent(BrowserEvent.DeleteBookmark(endpoint.id)) },
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun BookmarkItemRow(
    endpoint: Endpoint,
    canDelete: Boolean,
    onOpen: () -> Unit,
    onDelete: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClick = onOpen)
            .padding(start = 16.dp, end = 4.dp, top = 10.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painter = painterResource(CoreUiR.drawable.ic_litebox_bookmarks),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(22.dp),
        )
        Spacer(modifier = Modifier.width(14.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.Center,
        ) {
            Text(
                text = endpoint.name.ifBlank { endpoint.url },
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = endpoint.url,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
        if (canDelete) {
            IconButton(
                onClick = onDelete,
                modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
            ) {
                Icon(
                    painter = painterResource(CoreUiR.drawable.ic_litebox_delete),
                    contentDescription = stringResource(R.string.bookmark_delete),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        } else {
            Spacer(modifier = Modifier.width(12.dp))
        }
    }
}

private fun extractStartHost(rawUrl: String): String {
    val trimmed = rawUrl.trim()
    if (trimmed.isEmpty()) return ""
    return runCatching {
        URI(trimmed).host?.takeIf { it.isNotBlank() }
    }.getOrNull() ?: trimmed
}

private fun isHttpOrHttpsUrl(url: String): Boolean {
    val trimmed = url.trim()
    return trimmed.startsWith("http://", ignoreCase = true) ||
        trimmed.startsWith("https://", ignoreCase = true)
}
