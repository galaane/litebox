package com.galaane.litebox.feature.browser.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.selectAll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonColors
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.galaane.litebox.core.model.SandboxId
import com.galaane.litebox.core.ui.sandbox.SandboxBadge
import com.galaane.litebox.feature.browser.BrowserUiState
import com.galaane.litebox.feature.browser.R
import com.galaane.litebox.core.ui.R as CoreUiR

private const val ABOUT_BLANK: String = "about:blank"

/** Resolves the initial text pre-filled when the user taps the toolbar address pill to edit. */
internal fun resolveInitialUrlBarDraft(displayedUrl: String, startUrl: String?): String {
    val active = displayedUrl.trim()
    if (active.isNotEmpty() && !active.equals(ABOUT_BLANK, ignoreCase = true)) {
        return active
    }
    val fallback = startUrl?.trim().orEmpty()
    return if (fallback.isNotEmpty() && !fallback.equals(ABOUT_BLANK, ignoreCase = true)) {
        fallback
    } else {
        ""
    }
}

/** Returns `true` when [rawInput] contains non-whitespace characters eligible for submission. */
internal fun canSubmitUrlBarInput(rawInput: String): Boolean = rawInput.trim().isNotEmpty()

/**
 * Picks a translucent overlay that increases contrast behind [contentColor] on themed toolbars
 * (light veil under dark ink, dark veil under light ink) instead of reducing contrast.
 */
internal fun resolveAddressPillBackground(contentColor: Color): Color =
    if (contentColor.luminance() < 0.5f) {
        Color.White.copy(alpha = 0.18f)
    } else {
        Color.Black.copy(alpha = 0.18f)
    }

/**
 * Tappable read-mode middle pill showing the page title, host, and optional [SandboxBadge].
 * Maintains a `>= 48.dp` touch height and WCAG-preserving pill contrast on themed toolbars.
 */
@Composable
internal fun BrowserToolbarAddressPill(
    titleText: String,
    hostOrUrl: String,
    badgeSandboxId: SandboxId?,
    state: BrowserUiState,
    contentColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val pillShape = remember { RoundedCornerShape(14.dp) }
    val editLabel = stringResource(R.string.browser_url_bar_edit_cd)
    val pillBackground = remember(contentColor) { resolveAddressPillBackground(contentColor) }
    val pillBorderColor = contentColor.copy(alpha = 0.18f)

    Surface(
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(pillShape)
            .semantics(mergeDescendants = true) {}
            .clickable(onClickLabel = editLabel, onClick = onClick),
        shape = pillShape,
        color = pillBackground,
        contentColor = contentColor,
        border = BorderStroke(0.75.dp, pillBorderColor),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 4.dp),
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
    }
}

/**
 * Full-width inline URL/search edit row rendered inside `BrowserToolbar` while editing.
 * Uses Material surface tokens for guaranteed high contrast across Light, Dark, and Incognito themes.
 */
@Composable
internal fun BrowserToolbarUrlEditRow(
    initialDraft: String,
    iconColors: IconButtonColors,
    onClose: () -> Unit,
    onSubmit: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val textFieldState = rememberTextFieldState(initialText = initialDraft)
    val focusRequester = remember { FocusRequester() }
    val keyboardController = LocalSoftwareKeyboardController.current
    val hint = stringResource(R.string.browser_url_bar_hint)
    val inputShape = remember { RoundedCornerShape(12.dp) }
    val canSubmit = canSubmitUrlBarInput(textFieldState.text.toString())

    LaunchedEffect(Unit) {
        if (textFieldState.text.isNotEmpty()) {
            textFieldState.edit { selectAll() }
        }
        focusRequester.requestFocus()
        keyboardController?.show()
    }

    val submitCurrent: () -> Unit = {
        val raw = textFieldState.text.toString()
        if (canSubmitUrlBarInput(raw)) {
            keyboardController?.hide()
            onSubmit(raw)
        }
    }

    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = {
                keyboardController?.hide()
                onClose()
            },
            colors = iconColors,
            modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
        ) {
            Icon(
                painter = painterResource(CoreUiR.drawable.ic_litebox_arrow_back),
                contentDescription = stringResource(R.string.browser_url_bar_close_cd),
            )
        }

        Surface(
            modifier = Modifier
                .weight(1f)
                .heightIn(min = 48.dp),
            shape = inputShape,
            color = MaterialTheme.colorScheme.surface,
            contentColor = MaterialTheme.colorScheme.onSurface,
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                BasicTextField(
                    state = textFieldState,
                    lineLimits = TextFieldLineLimits.SingleLine,
                    textStyle = MaterialTheme.typography.bodyLarge.copy(
                        color = MaterialTheme.colorScheme.onSurface,
                    ),
                    cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        imeAction = ImeAction.Go,
                        autoCorrectEnabled = false,
                    ),
                    onKeyboardAction = { submitCurrent() },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .focusRequester(focusRequester)
                        .semantics { contentDescription = hint },
                    decorator = { innerTextField ->
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(start = 12.dp, end = 4.dp, top = 12.dp, bottom = 12.dp),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            if (textFieldState.text.isEmpty()) {
                                Text(
                                    text = hint,
                                    style = MaterialTheme.typography.bodyLarge,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.clearAndSetSemantics {},
                                )
                            }
                            innerTextField()
                        }
                    },
                )
                if (textFieldState.text.isNotEmpty()) {
                    IconButton(
                        onClick = { textFieldState.clearText() },
                        modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                    ) {
                        Icon(
                            painter = painterResource(CoreUiR.drawable.ic_litebox_close),
                            contentDescription = stringResource(R.string.browser_url_bar_clear_cd),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
            }
        }

        IconButton(
            onClick = submitCurrent,
            enabled = canSubmit,
            colors = iconColors,
            modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
        ) {
            Icon(
                painter = painterResource(CoreUiR.drawable.ic_litebox_arrow_forward),
                contentDescription = stringResource(R.string.browser_url_bar_go_cd),
            )
        }
    }
}
