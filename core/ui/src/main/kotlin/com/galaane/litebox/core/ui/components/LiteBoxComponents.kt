package com.galaane.litebox.core.ui.components

import androidx.annotation.DrawableRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.rememberTextFieldState
import androidx.compose.foundation.text.input.setTextAndPlaceCursorAtEnd
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.material3.ripple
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
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import com.galaane.litebox.core.ui.R
import com.galaane.litebox.core.ui.brand.LiteBoxBrandMark
import com.galaane.litebox.core.ui.brand.liteBoxLCornerAccent
import com.galaane.litebox.core.ui.motion.LiteBoxMotion
import com.galaane.litebox.core.ui.theme.liteBoxColors
import kotlinx.coroutines.flow.distinctUntilChanged

private const val ROW_DISABLED_ALPHA = 0.38f
private val GROUP_CARD_CORNER = 20.dp
private val SEARCH_BAR_CORNER = 16.dp
private val SEGMENTED_TRACK_CORNER = 14.dp
private val SEGMENTED_PILL_CORNER = 10.dp

/** Computes the start padding in dp for [LiteBoxInsetDivider] so rules align with row text starts. */
internal fun resolveInsetDividerStartDp(hasLeadingIcon: Boolean): Float =
    if (hasLeadingIcon) 52f else 16f

/** Resolves divider start padding, honoring finite [customStartDp] clamped to `>= 0`. */
internal fun resolveInsetDividerStartDp(
    hasLeadingIcon: Boolean,
    customStartDp: Float?,
): Float = if (customStartDp != null && customStartDp.isFinite()) {
    customStartDp.coerceAtLeast(0f)
} else {
    resolveInsetDividerStartDp(hasLeadingIcon)
}

/** Resolves divider end padding, honoring finite [customEndDp] clamped to `>= 0` or defaulting to `16f`. */
internal fun resolveInsetDividerEndDp(customEndDp: Float?): Float =
    if (customEndDp != null && customEndDp.isFinite()) {
        customEndDp.coerceAtLeast(0f)
    } else {
        16f
    }

/** Resolves the selected segment index or `-1` when [options] is empty or [selected] is absent. */
internal fun <T> resolveSegmentedSelectedIndex(options: List<T>, selected: T): Int =
    options.indexOf(selected)

/**
 * Flat background-colored top app bar with optional [leadingContent] (such as [LiteBoxBrandMark]),
 * `heading()` title, `48.dp` Back icon button, trailing [actions], and optional hairline divider.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LiteBoxTopBar(
    title: String,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    leadingContent: (@Composable () -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    showBottomDivider: Boolean = false,
) {
    Column(modifier = modifier.fillMaxWidth()) {
        TopAppBar(
            title = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    if (leadingContent != null) {
                        leadingContent()
                    }
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.semantics { heading() },
                    )
                }
            },
            navigationIcon = {
                if (onBack != null) {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_litebox_arrow_back),
                            contentDescription = stringResource(R.string.back),
                        )
                    }
                }
            },
            actions = actions,
            colors = TopAppBarDefaults.topAppBarColors(
                containerColor = MaterialTheme.colorScheme.background,
                scrolledContainerColor = MaterialTheme.colorScheme.background,
                navigationIconContentColor = MaterialTheme.colorScheme.onBackground,
                titleContentColor = MaterialTheme.colorScheme.onBackground,
                actionIconContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
            ),
        )
        if (showBottomDivider) {
            HorizontalDivider(
                thickness = 0.75.dp,
                color = MaterialTheme.liteBoxColors.insetDivider,
            )
        }
    }
}

/** Accessible section header marked with TalkBack heading semantics. */
@Composable
fun LiteBoxSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
) {
    Text(
        text = title,
        style = MaterialTheme.typography.titleSmall,
        color = MaterialTheme.colorScheme.primary,
        modifier = modifier
            .fillMaxWidth()
            .padding(start = 4.dp, top = 6.dp, end = 4.dp, bottom = 2.dp)
            .semantics { heading() },
    )
}

/**
 * Elevated tonal group card (`20.dp` rounded-square, `0.75.dp` frosted hairline border) clipped
 * so child row ripples respect rounded corners, with optional bottom-left brand L-corner accent.
 */
@Composable
fun LiteBoxGroupCard(
    modifier: Modifier = Modifier,
    showLAccent: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    val cardShape = remember { RoundedCornerShape(GROUP_CARD_CORNER) }
    val accentModifier = if (showLAccent) {
        Modifier.liteBoxLCornerAccent(
            color = MaterialTheme.colorScheme.primary,
            cornerRadius = GROUP_CARD_CORNER,
        )
    } else {
        Modifier
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .clip(cardShape)
            .then(accentModifier),
        shape = cardShape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(0.75.dp, MaterialTheme.liteBoxColors.frostedBorder),
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            content = content,
        )
    }
}

/** Hairline inset divider aligned with row text starts (`52.dp` when [hasLeadingIcon], `16.dp` otherwise) unless overridden. */
@Composable
fun LiteBoxInsetDivider(
    modifier: Modifier = Modifier,
    hasLeadingIcon: Boolean = false,
    startInset: Dp = Dp.Unspecified,
    endInset: Dp = 16.dp,
) {
    val startDp = resolveInsetDividerStartDp(
        hasLeadingIcon = hasLeadingIcon,
        customStartDp = if (startInset.isSpecified) startInset.value else null,
    ).dp
    val endDp = resolveInsetDividerEndDp(
        customEndDp = if (endInset.isSpecified) endInset.value else null,
    ).dp
    HorizontalDivider(
        modifier = modifier.padding(start = startDp, end = endDp),
        thickness = 0.75.dp,
        color = MaterialTheme.liteBoxColors.insetDivider,
    )
}

/** WCAG 2.2 AA navigation/action row with `>= 48.dp` target height and optional icon, summary, and chevron. */
@Composable
fun LiteBoxNavRow(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    summary: String? = null,
    @DrawableRes iconRes: Int? = null,
    enabled: Boolean = true,
    showChevron: Boolean = true,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .graphicsLayer { alpha = if (enabled) 1f else ROW_DISABLED_ALPHA }
            .clickable(
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LiteBoxRowBody(
            title = title,
            subtitle = summary,
            iconRes = iconRes,
        )
        if (showChevron) {
            Spacer(modifier = Modifier.width(8.dp))
            Icon(
                painter = painterResource(R.drawable.ic_litebox_chevron_right),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
        }
    }
}

/** WCAG 2.2 AA switch row using merged `Role.Switch` `toggleable` semantics and `>= 48.dp` touch target. */
@Composable
fun LiteBoxSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    @DrawableRes iconRes: Int? = null,
    enabled: Boolean = true,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .graphicsLayer { alpha = if (enabled) 1f else ROW_DISABLED_ALPHA }
            .toggleable(
                value = checked,
                enabled = enabled,
                role = Role.Switch,
                onValueChange = onCheckedChange,
            )
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LiteBoxRowBody(
            title = title,
            subtitle = subtitle,
            iconRes = iconRes,
        )
        Spacer(modifier = Modifier.width(12.dp))
        Switch(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
        )
    }
}

/** WCAG 2.2 AA radio option row using merged `Role.RadioButton` `selectable` semantics. */
@Composable
fun LiteBoxRadioOptionRow(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    enabled: Boolean = true,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .graphicsLayer { alpha = if (enabled) 1f else ROW_DISABLED_ALPHA }
            .selectable(
                selected = selected,
                enabled = enabled,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .semantics { this.selected = selected }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        RadioButton(
            selected = selected,
            onClick = null,
            enabled = enabled,
        )
        Spacer(modifier = Modifier.width(12.dp))
        LiteBoxRowBody(
            title = title,
            subtitle = subtitle,
        )
    }
}

/** Label/value diagnostic or status row with merged descendant semantics for TalkBack. */
@Composable
fun LiteBoxKeyValueRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .semantics(mergeDescendants = true) {}
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        Spacer(modifier = Modifier.width(12.dp))
        Text(
            text = value,
            style = MaterialTheme.typography.bodyMedium,
            textAlign = TextAlign.End,
        )
    }
}

/** Empty-state card displaying either [LiteBoxBrandMark] or a tonal `52.dp` icon tile above copy and [actions]. */
@Composable
fun LiteBoxEmptyStateCard(
    @DrawableRes iconRes: Int,
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    useBrandMark: Boolean = false,
    actions: @Composable () -> Unit = {},
) {
    LiteBoxGroupCard(modifier = modifier) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(24.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (useBrandMark) {
                LiteBoxBrandMark(size = 48.dp)
            } else {
                Surface(
                    modifier = Modifier.size(52.dp),
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Icon(
                            painter = painterResource(iconRes),
                            contentDescription = null,
                            modifier = Modifier.size(26.dp),
                        )
                    }
                }
            }
            Text(
                text = title,
                style = MaterialTheme.typography.titleMedium,
                textAlign = TextAlign.Center,
                modifier = Modifier.semantics { heading() },
            )
            Text(
                text = body,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                textAlign = TextAlign.Center,
            )
            actions()
        }
    }
}

/**
 * Tonal rounded search input with animated focus border, leading search icon, `onSurface` cursor/text,
 * accessible TalkBack label, and a `48.dp` clear button when [query] is non-empty.
 */
@Composable
fun LiteBoxSearchBar(
    query: String,
    onQueryChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier,
    label: String? = null,
    clearContentDescription: String? = null,
) {
    var isFocused by remember { mutableStateOf(false) }
    val borderColor by animateColorAsState(
        targetValue = if (isFocused) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.liteBoxColors.frostedBorder
        },
        animationSpec = tween(
            durationMillis = LiteBoxMotion.FastMs,
            easing = LiteBoxMotion.StandardEasing,
        ),
        label = "liteBoxSearchBarBorder",
    )
    val searchShape = remember { RoundedCornerShape(SEARCH_BAR_CORNER) }
    val keyboardController = LocalSoftwareKeyboardController.current
    val accessibleLabel = label?.takeIf { it.isNotBlank() } ?: placeholder
    val resolvedClearCd = clearContentDescription ?: stringResource(R.string.clear_search)
    val textFieldState = rememberTextFieldState(initialText = query)
    val currentQuery by rememberUpdatedState(query)
    val currentOnQueryChange by rememberUpdatedState(onQueryChange)
    LaunchedEffect(query) {
        if (textFieldState.text.toString() != query) {
            textFieldState.setTextAndPlaceCursorAtEnd(query)
        }
    }
    LaunchedEffect(textFieldState) {
        snapshotFlow { textFieldState.text.toString() }
            .distinctUntilChanged()
            .collect { updated ->
                if (updated != currentQuery) {
                    currentOnQueryChange(updated)
                }
            }
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp),
        shape = searchShape,
        color = MaterialTheme.colorScheme.surfaceContainer,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(1.dp, borderColor),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_litebox_search),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .padding(start = 14.dp, end = 10.dp)
                    .size(20.dp),
            )
            BasicTextField(
                state = textFieldState,
                lineLimits = TextFieldLineLimits.SingleLine,
                textStyle = MaterialTheme.typography.bodyLarge.copy(
                    color = MaterialTheme.colorScheme.onSurface,
                ),
                cursorBrush = SolidColor(MaterialTheme.colorScheme.onSurface),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                onKeyboardAction = { keyboardController?.hide() },
                modifier = Modifier
                    .weight(1f)
                    .heightIn(min = 48.dp)
                    .onFocusChanged { isFocused = it.isFocused }
                    .semantics { contentDescription = accessibleLabel },
                decorator = { innerTextField ->
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        if (textFieldState.text.isEmpty()) {
                            Text(
                                text = placeholder,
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
            if (query.isNotEmpty()) {
                IconButton(
                    onClick = { onQueryChange("") },
                    modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                ) {
                    Icon(
                        painter = painterResource(R.drawable.ic_litebox_close),
                        contentDescription = resolvedClearCd,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                }
            } else {
                Spacer(modifier = Modifier.width(14.dp))
            }
        }
    }
}

/**
 * Tonal segmented radio group (`14.dp` track, `>= 48.dp` touch targets) with evenly weighted options,
 * animated active pill fill and hairline border, and full `selectableGroup()` / `Role.RadioButton` semantics.
 */
@Composable
fun <T> LiteBoxSegmentedControl(
    options: List<T>,
    selected: T,
    optionLabel: @Composable (T) -> String,
    onSelect: (T) -> Unit,
    contentDescription: String,
    modifier: Modifier = Modifier,
) {
    if (options.isEmpty()) return

    val selectedIndex = resolveSegmentedSelectedIndex(options, selected)
    val trackShape = remember { RoundedCornerShape(SEGMENTED_TRACK_CORNER) }
    val pillShape = remember { RoundedCornerShape(SEGMENTED_PILL_CORNER) }
    val isDarkTheme = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val activeFillColor = if (isDarkTheme) {
        MaterialTheme.colorScheme.surfaceContainerHigh
    } else {
        MaterialTheme.colorScheme.surfaceContainerLowest
    }
    val activeBorderColor = MaterialTheme.liteBoxColors.frostedBorder

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .semantics { this.contentDescription = contentDescription }
            .selectableGroup(),
        shape = trackShape,
        color = MaterialTheme.colorScheme.surfaceContainer,
        border = BorderStroke(0.75.dp, activeBorderColor),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            options.forEachIndexed { index, option ->
                val isSelected = index == selectedIndex
                val interactionSource = remember { MutableInteractionSource() }
                val containerColor by animateColorAsState(
                    targetValue = if (isSelected) activeFillColor else Color.Transparent,
                    animationSpec = tween(
                        durationMillis = LiteBoxMotion.FastMs,
                        easing = LiteBoxMotion.StandardEasing,
                    ),
                    label = "segmentedOptionContainer",
                )
                val borderColor by animateColorAsState(
                    targetValue = if (isSelected) activeBorderColor else Color.Transparent,
                    animationSpec = tween(
                        durationMillis = LiteBoxMotion.FastMs,
                        easing = LiteBoxMotion.StandardEasing,
                    ),
                    label = "segmentedOptionBorder",
                )
                val labelColor by animateColorAsState(
                    targetValue = if (isSelected) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    animationSpec = tween(
                        durationMillis = LiteBoxMotion.FastMs,
                        easing = LiteBoxMotion.StandardEasing,
                    ),
                    label = "segmentedOptionLabel",
                )

                Box(
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 48.dp)
                        .selectable(
                            selected = isSelected,
                            interactionSource = interactionSource,
                            indication = null,
                            role = Role.RadioButton,
                            onClick = { onSelect(option) },
                        )
                        .semantics { this.selected = isSelected }
                        .padding(vertical = 4.dp)
                        .clip(pillShape)
                        .indication(interactionSource, ripple())
                        .background(color = containerColor, shape = pillShape)
                        .border(width = 0.75.dp, color = borderColor, shape = pillShape)
                        .padding(horizontal = 8.dp, vertical = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = optionLabel(option),
                        style = MaterialTheme.typography.labelLarge,
                        color = labelColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        textAlign = TextAlign.Center,
                    )
                }
            }
        }
    }
}

/** Tactile non-bouncy spring press-scale modifier driven by [interactionSource]. */
fun Modifier.liteBoxPressScale(
    interactionSource: InteractionSource,
    enabled: Boolean = true,
    pressedScale: Float = 0.97f,
): Modifier = composed {
    val isPressed by interactionSource.collectIsPressedAsState()
    val scale by animateFloatAsState(
        targetValue = if (enabled && isPressed) pressedScale else 1f,
        animationSpec = LiteBoxMotion.SnappySpring,
        label = "liteBoxPressScale",
    )
    graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

@Composable
private fun RowScope.LiteBoxRowBody(
    title: String,
    subtitle: String?,
    @DrawableRes iconRes: Int? = null,
) {
    if (iconRes != null) {
        Icon(
            painter = painterResource(iconRes),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(22.dp),
        )
        Spacer(modifier = Modifier.width(14.dp))
    }
    Column(
        modifier = Modifier.weight(1f),
        verticalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
        )
        if (!subtitle.isNullOrBlank()) {
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}
