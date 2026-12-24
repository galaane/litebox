package com.galaane.litebox.feature.browser.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonColors
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.galaane.litebox.core.model.ColorContrast
import com.galaane.litebox.core.model.Sandbox
import com.galaane.litebox.core.model.SandboxId
import com.galaane.litebox.core.model.SandboxPalette
import com.galaane.litebox.core.model.ToolbarPosition
import com.galaane.litebox.core.ui.components.LiteBoxInsetDivider
import com.galaane.litebox.core.ui.motion.LiteBoxMotion
import com.galaane.litebox.core.ui.sandbox.SandboxBadge
import com.galaane.litebox.core.ui.theme.toComposeColor
import com.galaane.litebox.feature.browser.BrowserEvent
import com.galaane.litebox.feature.browser.BrowserUiState
import com.galaane.litebox.feature.browser.R
import java.net.URI
import com.galaane.litebox.core.ui.R as CoreUiR

private const val INCOGNITO_TOOLBAR_ARGB: Int = 0xFF202124.toInt()
private const val PURE_BLACK_INK_ARGB: Int = 0xFF000000.toInt()
internal val COMPACT_TOOLBAR_MAX_WIDTH: Dp = 410.dp

internal enum class BrowserToolbarOverflowEntry {
    FORWARD,
    BOOKMARKS,
    DIVIDER,
    MINIMIZE_TO_HOME,
    CLOSE_LITE_APP,
}

internal fun isCompactToolbarWidth(maxWidth: Dp): Boolean = maxWidth < COMPACT_TOOLBAR_MAX_WIDTH

internal fun resolveToolbarOverflowEntries(
    isCompactWidth: Boolean,
    hasSavedLiteApp: Boolean,
): List<BrowserToolbarOverflowEntry> = buildList {
    if (isCompactWidth) {
        add(BrowserToolbarOverflowEntry.FORWARD)
        if (hasSavedLiteApp) {
            add(BrowserToolbarOverflowEntry.BOOKMARKS)
        }
        add(BrowserToolbarOverflowEntry.DIVIDER)
    }
    add(BrowserToolbarOverflowEntry.MINIMIZE_TO_HOME)
    add(BrowserToolbarOverflowEntry.CLOSE_LITE_APP)
}

internal fun resolveToolbarBackgroundArgb(
    isIncognito: Boolean,
    hasSavedLiteApp: Boolean,
    themeColorHex: String?,
    defaultSurfaceArgb: Int,
): Int = when {
    isIncognito -> INCOGNITO_TOOLBAR_ARGB
    hasSavedLiteApp || !themeColorHex.isNullOrBlank() ->
        SandboxPalette.parseThemeColorOrDefault(themeColorHex)
    else -> defaultSurfaceArgb
}

/**
 * Top or bottom browser navigation bar themed with per-Lite-App color or dark Incognito surface,
 * pure-black WCAG ink selection (`>= 4.5:1`), `>= 48.dp` targets, safe system bar insets,
 * and an always-visible overflow menu (compact-width Forward/Bookmarks plus Minimize to Home and
 * Close Lite App across all widths).
 */
@Composable
fun BrowserToolbar(
    state: BrowserUiState,
    position: ToolbarPosition,
    onEvent: (BrowserEvent) -> Unit,
    modifier: Modifier = Modifier,
    onOpenQuickSettings: () -> Unit = {},
) {
    val toolbarArgb = resolveToolbarBackgroundArgb(
        isIncognito = state.isIncognito,
        hasSavedLiteApp = state.hasSavedLiteApp,
        themeColorHex = state.themeColorHex,
        defaultSurfaceArgb = MaterialTheme.colorScheme.surfaceContainerHigh.toArgb(),
    )
    val containerColor = toolbarArgb.toComposeColor()
    val contentColor = ColorContrast.pickHigherContrastForeground(
        backgroundArgb = toolbarArgb,
        darkCandidateArgb = PURE_BLACK_INK_ARGB,
    ).toComposeColor()
    val iconColors = IconButtonDefaults.iconButtonColors(
        contentColor = contentColor,
        disabledContentColor = contentColor.copy(alpha = 0.38f),
    )
    val edgeDividerColor = contentColor.copy(alpha = 0.12f)

    val insetModifier = when (position) {
        ToolbarPosition.TOP -> Modifier.statusBarsPadding()
        ToolbarPosition.BOTTOM -> Modifier.navigationBarsPadding()
    }

    val titleText = state.displayedTitle.trim()
        .ifEmpty { state.liteAppName.trim() }
        .ifEmpty { stringResource(R.string.browser_untitled_page) }
    val hostOrUrl = remember(state.displayedUrl, state.startUrl) {
        extractDisplayHost(state.displayedUrl.ifBlank { state.startUrl.orEmpty() })
    }
    val badgeSandboxId = when {
        state.isIncognito -> SandboxId.BuiltIn(Sandbox.INCOGNITO)
        state.sandboxId != SandboxId.BuiltIn(Sandbox.DEFAULT) -> state.sandboxId
        else -> null
    }
    val showReaderAction = state.isReaderArticleReady || state.isCurrentUrlReaderEligible
    val isReaderReady = state.isReaderArticleReady
    val readerShape = remember { RoundedCornerShape(12.dp) }
    val readerHighlightColor by animateColorAsState(
        targetValue = if (isReaderReady) contentColor.copy(alpha = 0.16f) else Color.Transparent,
        animationSpec = tween(
            durationMillis = LiteBoxMotion.FastMs,
            easing = LiteBoxMotion.StandardEasing,
        ),
        label = "browserToolbarReaderHighlight",
    )
    var overflowExpanded by remember { mutableStateOf(false) }

    Surface(
        modifier = modifier.fillMaxWidth(),
        color = containerColor,
        contentColor = contentColor,
        shadowElevation = 0.dp,
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            if (position == ToolbarPosition.BOTTOM) {
                HorizontalDivider(thickness = 0.5.dp, color = edgeDividerColor)
            }
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                val isCompactWidth = isCompactToolbarWidth(maxWidth)
                val overflowEntries = remember(isCompactWidth, state.hasSavedLiteApp) {
                    resolveToolbarOverflowEntries(
                        isCompactWidth = isCompactWidth,
                        hasSavedLiteApp = state.hasSavedLiteApp,
                    )
                }

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .then(insetModifier)
                        .heightIn(min = 56.dp)
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    IconButton(
                        onClick = { onEvent(BrowserEvent.GoBack) },
                        enabled = state.displayedCanGoBack,
                        colors = iconColors,
                        modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                    ) {
                        Icon(
                            painter = painterResource(CoreUiR.drawable.ic_litebox_arrow_back),
                            contentDescription = stringResource(R.string.browser_back),
                        )
                    }

                    if (!isCompactWidth) {
                        IconButton(
                            onClick = { onEvent(BrowserEvent.GoForward) },
                            enabled = state.displayedCanGoForward,
                            colors = iconColors,
                            modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                        ) {
                            Icon(
                                painter = painterResource(CoreUiR.drawable.ic_litebox_arrow_forward),
                                contentDescription = stringResource(R.string.browser_forward),
                            )
                        }
                    }

                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .padding(horizontal = 4.dp),
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Text(
                            text = titleText,
                            style = MaterialTheme.typography.titleSmall,
                            color = contentColor,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        if (hostOrUrl.isNotEmpty() || badgeSandboxId != null) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                            ) {
                                if (hostOrUrl.isNotEmpty()) {
                                    Text(
                                        text = hostOrUrl,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = contentColor,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false),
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
                                        compact = true,
                                    )
                                }
                            }
                        }
                    }

                    if (showReaderAction) {
                        IconButton(
                            onClick = { onEvent(BrowserEvent.OpenReaderMode) },
                            colors = iconColors,
                            modifier = Modifier
                                .sizeIn(minWidth = 48.dp, minHeight = 48.dp)
                                .clip(readerShape)
                                .background(readerHighlightColor),
                        ) {
                            Icon(
                                painter = painterResource(CoreUiR.drawable.ic_litebox_reader),
                                contentDescription = stringResource(
                                    if (isReaderReady) R.string.browser_reader_available else R.string.browser_reader_mode,
                                ),
                            )
                        }
                    }

                    if (state.displayedIsLoading) {
                        IconButton(
                            onClick = { onEvent(BrowserEvent.StopLoading) },
                            colors = iconColors,
                            modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                        ) {
                            Icon(
                                painter = painterResource(CoreUiR.drawable.ic_litebox_close),
                                contentDescription = stringResource(R.string.browser_stop),
                            )
                        }
                    } else {
                        IconButton(
                            onClick = { onEvent(BrowserEvent.Reload) },
                            colors = iconColors,
                            modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                        ) {
                            Icon(
                                painter = painterResource(CoreUiR.drawable.ic_litebox_refresh),
                                contentDescription = stringResource(R.string.browser_refresh),
                            )
                        }
                    }

                    if (!isCompactWidth && state.hasSavedLiteApp) {
                        IconButton(
                            onClick = { onEvent(BrowserEvent.OpenBookmarksDrawer) },
                            colors = iconColors,
                            modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                        ) {
                            Icon(
                                painter = painterResource(CoreUiR.drawable.ic_litebox_bookmarks),
                                contentDescription = stringResource(R.string.browser_bookmarks),
                            )
                        }
                    }

                    IconButton(
                        onClick = onOpenQuickSettings,
                        colors = iconColors,
                        modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                    ) {
                        Icon(
                            painter = painterResource(CoreUiR.drawable.ic_litebox_tune),
                            contentDescription = stringResource(R.string.browser_quick_settings),
                        )
                    }

                    BrowserToolbarOverflowMenu(
                        expanded = overflowExpanded,
                        onExpandedChange = { overflowExpanded = it },
                        entries = overflowEntries,
                        canGoForward = state.displayedCanGoForward,
                        iconColors = iconColors,
                        onEvent = onEvent,
                    )
                }
            }
            if (position == ToolbarPosition.TOP) {
                HorizontalDivider(thickness = 0.5.dp, color = edgeDividerColor)
            }
        }
    }
}

@Composable
private fun BrowserToolbarOverflowMenu(
    expanded: Boolean,
    onExpandedChange: (Boolean) -> Unit,
    entries: List<BrowserToolbarOverflowEntry>,
    canGoForward: Boolean,
    iconColors: IconButtonColors,
    onEvent: (BrowserEvent) -> Unit,
) {
    Box {
        IconButton(
            onClick = { onExpandedChange(true) },
            colors = iconColors,
            modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
        ) {
            Icon(
                painter = painterResource(CoreUiR.drawable.ic_litebox_more_vert),
                contentDescription = stringResource(R.string.browser_more_options),
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { onExpandedChange(false) },
            shape = RoundedCornerShape(16.dp),
        ) {
            for (entry in entries) {
                when (entry) {
                    BrowserToolbarOverflowEntry.FORWARD -> DropdownMenuItem(
                        text = { Text(text = stringResource(R.string.browser_forward)) },
                        leadingIcon = {
                            Icon(
                                painter = painterResource(CoreUiR.drawable.ic_litebox_arrow_forward),
                                contentDescription = null,
                            )
                        },
                        enabled = canGoForward,
                        onClick = {
                            onExpandedChange(false)
                            onEvent(BrowserEvent.GoForward)
                        },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                    BrowserToolbarOverflowEntry.BOOKMARKS -> DropdownMenuItem(
                        text = { Text(text = stringResource(R.string.browser_bookmarks)) },
                        leadingIcon = {
                            Icon(
                                painter = painterResource(CoreUiR.drawable.ic_litebox_bookmarks),
                                contentDescription = null,
                            )
                        },
                        onClick = {
                            onExpandedChange(false)
                            onEvent(BrowserEvent.OpenBookmarksDrawer)
                        },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                    BrowserToolbarOverflowEntry.DIVIDER -> LiteBoxInsetDivider(
                        startInset = 0.dp,
                        endInset = 0.dp,
                    )
                    BrowserToolbarOverflowEntry.MINIMIZE_TO_HOME -> DropdownMenuItem(
                        text = { Text(text = stringResource(R.string.browser_minimize_to_home)) },
                        leadingIcon = {
                            Icon(
                                painter = painterResource(CoreUiR.drawable.ic_litebox_home),
                                contentDescription = null,
                            )
                        },
                        onClick = {
                            onExpandedChange(false)
                            onEvent(BrowserEvent.MinimizeToHome)
                        },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                    BrowserToolbarOverflowEntry.CLOSE_LITE_APP -> DropdownMenuItem(
                        text = { Text(text = stringResource(R.string.browser_close_lite_app)) },
                        leadingIcon = {
                            Icon(
                                painter = painterResource(CoreUiR.drawable.ic_litebox_close),
                                contentDescription = null,
                            )
                        },
                        onClick = {
                            onExpandedChange(false)
                            onEvent(BrowserEvent.CloseLiteApp)
                        },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                }
            }
        }
    }
}

private fun extractDisplayHost(rawUrl: String): String {
    val trimmed = rawUrl.trim()
    if (trimmed.isEmpty()) return ""
    return runCatching {
        URI(trimmed).host?.takeIf { it.isNotBlank() }
    }.getOrNull() ?: trimmed
}
