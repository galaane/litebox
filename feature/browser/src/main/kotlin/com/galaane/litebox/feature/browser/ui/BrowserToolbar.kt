package com.galaane.litebox.feature.browser.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.galaane.litebox.core.model.ColorContrast
import com.galaane.litebox.core.model.Sandbox
import com.galaane.litebox.core.model.SandboxId
import com.galaane.litebox.core.model.SandboxPalette
import com.galaane.litebox.core.model.ToolbarPosition
import com.galaane.litebox.core.ui.components.LiteBoxInsetDivider
import com.galaane.litebox.core.ui.theme.toComposeColor
import com.galaane.litebox.feature.browser.BrowserEvent
import com.galaane.litebox.feature.browser.BrowserUiState
import com.galaane.litebox.feature.browser.R
import java.net.URI
import com.galaane.litebox.core.ui.R as CoreUiR

private const val INCOGNITO_TOOLBAR_ARGB: Int = 0xFF202124.toInt()
private const val PURE_BLACK_INK_ARGB: Int = 0xFF000000.toInt()
internal val COMPACT_TOOLBAR_MAX_WIDTH: Dp = 600.dp

internal enum class BrowserToolbarInlineAction {
    BACK,
    FORWARD,
    ADDRESS_BAR,
    BOOKMARKS,
    QUICK_SETTINGS,
    OVERFLOW,
}

internal enum class BrowserToolbarOverflowEntry {
    FORWARD,
    REFRESH,
    STOP_LOADING,
    BOOKMARKS,
    DIVIDER,
    MINIMIZE_TO_HOME,
    CLOSE_LITE_APP,
}

internal fun isCompactToolbarWidth(maxWidth: Dp): Boolean = maxWidth < COMPACT_TOOLBAR_MAX_WIDTH

internal fun resolveToolbarInlineActions(
    isCompactWidth: Boolean,
    hasSavedLiteApp: Boolean,
): List<BrowserToolbarInlineAction> = buildList {
    add(BrowserToolbarInlineAction.BACK)
    if (!isCompactWidth) {
        add(BrowserToolbarInlineAction.FORWARD)
    }
    add(BrowserToolbarInlineAction.ADDRESS_BAR)
    if (!isCompactWidth && hasSavedLiteApp) {
        add(BrowserToolbarInlineAction.BOOKMARKS)
    }
    add(BrowserToolbarInlineAction.QUICK_SETTINGS)
    add(BrowserToolbarInlineAction.OVERFLOW)
}

internal fun resolveToolbarOverflowEntries(
    isCompactWidth: Boolean,
    hasSavedLiteApp: Boolean,
    isLoading: Boolean,
): List<BrowserToolbarOverflowEntry> = buildList {
    if (isCompactWidth) {
        add(BrowserToolbarOverflowEntry.FORWARD)
    }
    add(if (isLoading) BrowserToolbarOverflowEntry.STOP_LOADING else BrowserToolbarOverflowEntry.REFRESH)
    if (isCompactWidth && hasSavedLiteApp) {
        add(BrowserToolbarOverflowEntry.BOOKMARKS)
    }
    add(BrowserToolbarOverflowEntry.DIVIDER)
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
 * a tap-to-edit inline URL box, compact `< 600.dp` 4-item inline layout (Back, URL box,
 * Quick Settings, overflow), and an always-visible overflow menu (Refresh/Stop loading,
 * compact-width Forward/Bookmarks, plus Minimize to Home and Close Lite App across all widths).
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

    val insetModifier = when {
        position == ToolbarPosition.TOP -> Modifier.statusBarsPadding()
        state.isUrlBarEditing -> Modifier.windowInsetsPadding(WindowInsets.navigationBars.union(WindowInsets.ime))
        else -> Modifier.navigationBarsPadding()
    }

    var overflowExpanded by remember { mutableStateOf(false) }
    LaunchedEffect(state.isUrlBarEditing) {
        if (state.isUrlBarEditing) {
            overflowExpanded = false
        }
    }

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
                val rowModifier = Modifier
                    .fillMaxWidth()
                    .then(insetModifier)
                    .heightIn(min = 56.dp)
                    .padding(horizontal = 4.dp, vertical = 2.dp)

                if (state.isUrlBarEditing) {
                    val initialDraft = remember(state.displayedUrl, state.startUrl) {
                        resolveInitialUrlBarDraft(state.displayedUrl, state.startUrl)
                    }
                    BrowserToolbarUrlEditRow(
                        initialDraft = initialDraft,
                        iconColors = iconColors,
                        onClose = { onEvent(BrowserEvent.CloseUrlBarEdit) },
                        onSubmit = { input -> onEvent(BrowserEvent.SubmitUrlBarInput(input)) },
                        modifier = rowModifier,
                    )
                } else {
                    BrowserToolbarReadRow(
                        state = state,
                        isCompactWidth = isCompactWidth,
                        contentColor = contentColor,
                        iconColors = iconColors,
                        overflowExpanded = overflowExpanded,
                        onOverflowExpandedChange = { overflowExpanded = it },
                        onOpenQuickSettings = onOpenQuickSettings,
                        onEvent = onEvent,
                        modifier = rowModifier,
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
private fun BrowserToolbarReadRow(
    state: BrowserUiState,
    isCompactWidth: Boolean,
    contentColor: Color,
    iconColors: IconButtonColors,
    overflowExpanded: Boolean,
    onOverflowExpandedChange: (Boolean) -> Unit,
    onOpenQuickSettings: () -> Unit,
    onEvent: (BrowserEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val inlineActions = remember(isCompactWidth, state.hasSavedLiteApp) {
        resolveToolbarInlineActions(
            isCompactWidth = isCompactWidth,
            hasSavedLiteApp = state.hasSavedLiteApp,
        )
    }
    val overflowEntries = remember(isCompactWidth, state.hasSavedLiteApp, state.displayedIsLoading) {
        resolveToolbarOverflowEntries(
            isCompactWidth = isCompactWidth,
            hasSavedLiteApp = state.hasSavedLiteApp,
            isLoading = state.displayedIsLoading,
        )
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

    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        for (action in inlineActions) {
            when (action) {
                BrowserToolbarInlineAction.BACK -> IconButton(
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
                BrowserToolbarInlineAction.FORWARD -> IconButton(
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
                BrowserToolbarInlineAction.ADDRESS_BAR -> BrowserToolbarAddressPill(
                    titleText = titleText,
                    hostOrUrl = hostOrUrl,
                    badgeSandboxId = badgeSandboxId,
                    state = state,
                    contentColor = contentColor,
                    onClick = { onEvent(BrowserEvent.OpenUrlBarEdit) },
                    modifier = Modifier
                        .weight(1f)
                        .padding(horizontal = 4.dp),
                )
                BrowserToolbarInlineAction.BOOKMARKS -> IconButton(
                    onClick = { onEvent(BrowserEvent.OpenBookmarksDrawer) },
                    colors = iconColors,
                    modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                ) {
                    Icon(
                        painter = painterResource(CoreUiR.drawable.ic_litebox_bookmarks),
                        contentDescription = stringResource(R.string.browser_bookmarks),
                    )
                }
                BrowserToolbarInlineAction.QUICK_SETTINGS -> IconButton(
                    onClick = onOpenQuickSettings,
                    colors = iconColors,
                    modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                ) {
                    Icon(
                        painter = painterResource(CoreUiR.drawable.ic_litebox_tune),
                        contentDescription = stringResource(R.string.browser_quick_settings),
                    )
                }
                BrowserToolbarInlineAction.OVERFLOW -> BrowserToolbarOverflowMenu(
                    expanded = overflowExpanded,
                    onExpandedChange = onOverflowExpandedChange,
                    entries = overflowEntries,
                    canGoForward = state.displayedCanGoForward,
                    iconColors = iconColors,
                    onEvent = onEvent,
                )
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
                    BrowserToolbarOverflowEntry.REFRESH -> DropdownMenuItem(
                        text = { Text(text = stringResource(R.string.browser_refresh)) },
                        leadingIcon = {
                            Icon(
                                painter = painterResource(CoreUiR.drawable.ic_litebox_refresh),
                                contentDescription = null,
                            )
                        },
                        onClick = {
                            onExpandedChange(false)
                            onEvent(BrowserEvent.Reload)
                        },
                        modifier = Modifier.heightIn(min = 48.dp),
                    )
                    BrowserToolbarOverflowEntry.STOP_LOADING -> DropdownMenuItem(
                        text = { Text(text = stringResource(R.string.browser_stop)) },
                        leadingIcon = {
                            Icon(
                                painter = painterResource(CoreUiR.drawable.ic_litebox_close),
                                contentDescription = null,
                            )
                        },
                        onClick = {
                            onExpandedChange(false)
                            onEvent(BrowserEvent.StopLoading)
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
