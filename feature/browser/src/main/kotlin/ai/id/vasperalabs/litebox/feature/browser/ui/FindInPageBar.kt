package ai.id.vasperalabs.litebox.feature.browser.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.gestures.detectTapGestures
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
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ai.id.vasperalabs.litebox.core.ui.motion.LiteBoxMotion
import ai.id.vasperalabs.litebox.core.ui.theme.liteBoxColors
import ai.id.vasperalabs.litebox.feature.browser.BrowserEvent
import ai.id.vasperalabs.litebox.feature.browser.BrowserUiState
import ai.id.vasperalabs.litebox.feature.browser.R
import kotlinx.coroutines.flow.distinctUntilChanged
import ai.id.vasperalabs.litebox.core.ui.R as CoreUiR

/**
 * Floating GPU-animated in-page search overlay with polite live-region match-count pill
 * and `>= 48.dp` navigation controls; measures `0.dp` when dismissed.
 */
@Composable
fun FindInPageBar(
    state: BrowserUiState,
    onEvent: (BrowserEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = state.findInPageVisible,
        modifier = modifier.fillMaxWidth(),
        enter = slideInVertically(
            animationSpec = tween(
                durationMillis = LiteBoxMotion.StandardMs,
                easing = LiteBoxMotion.EmphasizedDecelerate,
            ),
        ) { -it } + fadeIn(
            animationSpec = tween(
                durationMillis = LiteBoxMotion.StandardMs,
                easing = LiteBoxMotion.EmphasizedDecelerate,
            ),
        ),
        exit = slideOutVertically(
            animationSpec = tween(
                durationMillis = LiteBoxMotion.ExitMs,
                easing = LiteBoxMotion.EmphasizedAccelerate,
            ),
        ) { -it } + fadeOut(
            animationSpec = tween(
                durationMillis = LiteBoxMotion.ExitMs,
                easing = LiteBoxMotion.EmphasizedAccelerate,
            ),
        ),
    ) {
        val matchSummary = stringResource(
            R.string.find_in_page_match_count,
            state.findActiveOrdinal,
            state.findMatchCount,
        )
        val findHint = stringResource(R.string.find_in_page_hint)
        var isFocused by remember { mutableStateOf(false) }
        val inputBorderColor by animateColorAsState(
            targetValue = if (isFocused) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.liteBoxColors.frostedBorder
            },
            animationSpec = tween(
                durationMillis = LiteBoxMotion.FastMs,
                easing = LiteBoxMotion.StandardEasing,
            ),
            label = "findInPageInputBorder",
        )
        val inputShape = remember { RoundedCornerShape(12.dp) }
        val pillShape = remember { RoundedCornerShape(8.dp) }
        val textFieldState = rememberTextFieldState(initialText = state.findQuery)
        val currentQuery by rememberUpdatedState(state.findQuery)
        val currentOnEvent by rememberUpdatedState(onEvent)
        LaunchedEffect(state.findQuery) {
            if (textFieldState.text.toString() != state.findQuery) {
                textFieldState.setTextAndPlaceCursorAtEnd(state.findQuery)
            }
        }
        LaunchedEffect(textFieldState) {
            snapshotFlow { textFieldState.text.toString() }
                .distinctUntilChanged()
                .collect { updated ->
                    if (updated != currentQuery) {
                        currentOnEvent(BrowserEvent.UpdateFindQuery(updated))
                    }
                }
        }

        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .pointerInput(Unit) { detectTapGestures { } },
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            contentColor = MaterialTheme.colorScheme.onSurface,
            shadowElevation = 4.dp,
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .padding(start = 8.dp, end = 4.dp, top = 4.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 48.dp),
                        shape = inputShape,
                        color = MaterialTheme.colorScheme.surface,
                        contentColor = MaterialTheme.colorScheme.onSurface,
                        border = BorderStroke(1.dp, inputBorderColor),
                    ) {
                        BasicTextField(
                            state = textFieldState,
                            lineLimits = TextFieldLineLimits.SingleLine,
                            textStyle = MaterialTheme.typography.bodyLarge.copy(
                                color = MaterialTheme.colorScheme.onSurface,
                            ),
                            cursorBrush = SolidColor(MaterialTheme.colorScheme.onSurface),
                            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                            onKeyboardAction = {
                                if (textFieldState.text.isNotEmpty()) {
                                    onEvent(BrowserEvent.FindNext(forward = true))
                                }
                            },
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .onFocusChanged { isFocused = it.isFocused }
                                .semantics { contentDescription = findHint },
                            decorator = { innerTextField ->
                                Box(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 12.dp, vertical = 12.dp),
                                    contentAlignment = Alignment.CenterStart,
                                ) {
                                    if (textFieldState.text.isEmpty()) {
                                        Text(
                                            text = findHint,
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
                    }

                    Surface(
                        shape = pillShape,
                        color = MaterialTheme.colorScheme.surfaceContainerHighest,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    ) {
                        Text(
                            text = matchSummary,
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            modifier = Modifier
                                .padding(horizontal = 8.dp, vertical = 4.dp)
                                .semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }

                    IconButton(
                        onClick = { onEvent(BrowserEvent.FindNext(forward = false)) },
                        enabled = state.findMatchCount > 0,
                        modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                    ) {
                        Icon(
                            painter = painterResource(CoreUiR.drawable.ic_litebox_chevron_up),
                            contentDescription = stringResource(R.string.find_in_page_previous),
                        )
                    }

                    IconButton(
                        onClick = { onEvent(BrowserEvent.FindNext(forward = true)) },
                        enabled = state.findMatchCount > 0,
                        modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                    ) {
                        Icon(
                            painter = painterResource(CoreUiR.drawable.ic_litebox_chevron_down),
                            contentDescription = stringResource(R.string.find_in_page_next),
                        )
                    }

                    IconButton(
                        onClick = { onEvent(BrowserEvent.CloseFindInPage) },
                        modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                    ) {
                        Icon(
                            painter = painterResource(CoreUiR.drawable.ic_litebox_close),
                            contentDescription = stringResource(R.string.find_in_page_close),
                        )
                    }
                }
                HorizontalDivider(
                    thickness = 0.75.dp,
                    color = MaterialTheme.liteBoxColors.frostedBorder,
                )
            }
        }
    }
}
