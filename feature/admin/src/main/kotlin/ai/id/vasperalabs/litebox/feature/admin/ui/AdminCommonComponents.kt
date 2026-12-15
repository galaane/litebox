package ai.id.vasperalabs.litebox.feature.admin.ui

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import ai.id.vasperalabs.litebox.core.ui.components.LiteBoxEmptyStateCard
import ai.id.vasperalabs.litebox.core.ui.components.LiteBoxGroupCard
import ai.id.vasperalabs.litebox.core.ui.components.LiteBoxKeyValueRow
import ai.id.vasperalabs.litebox.core.ui.components.LiteBoxModalFrame
import ai.id.vasperalabs.litebox.core.ui.components.LiteBoxNavRow
import ai.id.vasperalabs.litebox.core.ui.components.LiteBoxRadioOptionRow
import ai.id.vasperalabs.litebox.core.ui.components.LiteBoxSearchBar
import ai.id.vasperalabs.litebox.core.ui.components.LiteBoxSectionHeader
import ai.id.vasperalabs.litebox.core.ui.components.LiteBoxSwitchRow
import ai.id.vasperalabs.litebox.core.ui.components.LiteBoxTopBar
import ai.id.vasperalabs.litebox.feature.admin.R
import java.util.Locale
import ai.id.vasperalabs.litebox.core.ui.R as CoreUiR

private const val BYTES_PER_KIB: Long = 1_024L
private const val BYTES_PER_MIB: Long = 1_048_576L
private const val BYTES_PER_GIB: Long = 1_073_741_824L
private const val DEBUG_UNLOCK_TAPS: Int = 7
private const val DEBUG_HINT_MIN_TAPS: Int = 4
private const val DEBUG_HINT_MAX_TAPS: Int = 6

/** Formats [bytes] into human-readable B / KB / MB / GB using US decimals, clamping negatives to `0 B`. */
internal fun formatByteSize(bytes: Long): String {
    val safeBytes = bytes.coerceAtLeast(0L)
    return when {
        safeBytes < BYTES_PER_KIB -> "$safeBytes B"
        safeBytes < BYTES_PER_MIB -> String.format(Locale.US, "%.1f KB", safeBytes / BYTES_PER_KIB.toDouble())
        safeBytes < BYTES_PER_GIB -> String.format(Locale.US, "%.1f MB", safeBytes / BYTES_PER_MIB.toDouble())
        else -> String.format(Locale.US, "%.1f GB", safeBytes / BYTES_PER_GIB.toDouble())
    }
}

/** Maps a periodic feed sync [frequencySec] interval to a localized string resource ID. */
@StringRes
internal fun syncFrequencyLabelRes(frequencySec: Long): Int = when (frequencySec) {
    900L -> R.string.admin_sync_freq_15m
    1_800L -> R.string.admin_sync_freq_30m
    3_600L -> R.string.admin_sync_freq_1h
    10_800L -> R.string.admin_sync_freq_3h
    21_600L -> R.string.admin_sync_freq_6h
    86_400L -> R.string.admin_sync_freq_24h
    604_800L -> R.string.admin_sync_freq_7d
    -1L -> R.string.admin_sync_freq_never
    else -> R.string.admin_sync_freq_3h
}

/** Returns remaining taps before unlocking Diagnostics for taps 4..6, or `null` outside that window. */
internal fun remainingDebugTapsHint(tapCount: Int): Int? =
    if (tapCount in DEBUG_HINT_MIN_TAPS..DEBUG_HINT_MAX_TAPS) {
        DEBUG_UNLOCK_TAPS - tapCount
    } else {
        null
    }

/** Shared accessible top app bar delegating to [LiteBoxTopBar] with optional [leadingContent] and bottom divider. */
@Composable
fun AdminTopBar(
    title: String,
    modifier: Modifier = Modifier,
    onBack: (() -> Unit)? = null,
    actions: @Composable RowScope.() -> Unit = {},
    leadingContent: (@Composable () -> Unit)? = null,
    showBottomDivider: Boolean = false,
) {
    LiteBoxTopBar(
        title = title,
        modifier = modifier,
        onBack = onBack,
        leadingContent = leadingContent,
        actions = actions,
        showBottomDivider = showBottomDivider,
    )
}

/** Accessible section header delegating to [LiteBoxSectionHeader] with TalkBack heading semantics. */
@Composable
fun AdminSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
) {
    LiteBoxSectionHeader(
        title = title,
        modifier = modifier,
    )
}

/** Rounded surface card delegating to [LiteBoxGroupCard] for grouping related Admin settings rows or content. */
@Composable
fun AdminGroupCard(
    modifier: Modifier = Modifier,
    showLAccent: Boolean = false,
    content: @Composable ColumnScope.() -> Unit,
) {
    LiteBoxGroupCard(
        modifier = modifier,
        showLAccent = showLAccent,
        content = content,
    )
}

/** WCAG 2.2 AA navigation/action row delegating to [LiteBoxNavRow]. */
@Composable
fun AdminNavRow(
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    summary: String? = null,
    @DrawableRes iconRes: Int? = null,
    enabled: Boolean = true,
    showChevron: Boolean = true,
) {
    LiteBoxNavRow(
        title = title,
        onClick = onClick,
        modifier = modifier,
        summary = summary,
        iconRes = iconRes,
        enabled = enabled,
        showChevron = showChevron,
    )
}

/** WCAG 2.2 AA switch row delegating to [LiteBoxSwitchRow]. */
@Composable
fun AdminSwitchRow(
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    @DrawableRes iconRes: Int? = null,
    enabled: Boolean = true,
) {
    LiteBoxSwitchRow(
        title = title,
        checked = checked,
        onCheckedChange = onCheckedChange,
        modifier = modifier,
        subtitle = subtitle,
        iconRes = iconRes,
        enabled = enabled,
    )
}

/** WCAG 2.2 AA radio option row delegating to [LiteBoxRadioOptionRow]. */
@Composable
fun AdminRadioOptionRow(
    title: String,
    selected: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    enabled: Boolean = true,
) {
    LiteBoxRadioOptionRow(
        title = title,
        selected = selected,
        onClick = onClick,
        modifier = modifier,
        subtitle = subtitle,
        enabled = enabled,
    )
}

/** Accessible single-pointer `48.dp` Move Up and Move Down reorder icon buttons. */
@Composable
fun AdminReorderButtons(
    itemLabel: String,
    isAtFirst: Boolean,
    isAtLast: Boolean,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier,
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(
            onClick = onMoveUp,
            enabled = !isAtFirst,
            modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
        ) {
            Icon(
                painter = painterResource(CoreUiR.drawable.ic_litebox_chevron_up),
                contentDescription = stringResource(R.string.admin_move_up_cd, itemLabel),
            )
        }
        IconButton(
            onClick = onMoveDown,
            enabled = !isAtLast,
            modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
        ) {
            Icon(
                painter = painterResource(CoreUiR.drawable.ic_litebox_chevron_down),
                contentDescription = stringResource(R.string.admin_move_down_cd, itemLabel),
            )
        }
    }
}

/** Shared tonal search bar delegating to [LiteBoxSearchBar] with localized clear button description. */
@Composable
fun AdminSearchField(
    query: String,
    onQueryChange: (String) -> Unit,
    label: String,
    placeholder: String,
    modifier: Modifier = Modifier,
) {
    LiteBoxSearchBar(
        query = query,
        onQueryChange = onQueryChange,
        placeholder = placeholder,
        modifier = modifier,
        label = label,
        clearContentDescription = stringResource(R.string.admin_action_clear_search),
    )
}

/** Shared empty-state card delegating to [LiteBoxEmptyStateCard]. */
@Composable
fun AdminEmptyStateCard(
    @DrawableRes iconRes: Int,
    title: String,
    body: String,
    modifier: Modifier = Modifier,
    useBrandMark: Boolean = false,
    actions: @Composable () -> Unit = {},
) {
    LiteBoxEmptyStateCard(
        iconRes = iconRes,
        title = title,
        body = body,
        modifier = modifier,
        useBrandMark = useBrandMark,
        actions = actions,
    )
}

/** Simple label/value diagnostic row delegating to [LiteBoxKeyValueRow]. */
@Composable
fun AdminKeyValueRow(
    label: String,
    value: String,
    modifier: Modifier = Modifier,
) {
    LiteBoxKeyValueRow(
        label = label,
        value = value,
        modifier = modifier,
    )
}

/**
 * In-window modal container delegating to [LiteBoxModalFrame] with vertically scrollable body
 * and configurable [backHandlerEnabled] (which should be `false` while animating out).
 */
@Composable
fun AdminModalFrame(
    title: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    backHandlerEnabled: Boolean = true,
    actions: @Composable () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    LiteBoxModalFrame(
        title = title,
        onDismiss = onDismiss,
        modifier = modifier,
        backHandlerEnabled = backHandlerEnabled,
        actions = actions,
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            content = content,
        )
    }
}
