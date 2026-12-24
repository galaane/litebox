package com.galaane.litebox.feature.shortcuts.share

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.galaane.litebox.core.ui.components.AnimatedInWindowModalHost
import com.galaane.litebox.core.ui.components.LiteBoxBottomSheetFrame
import com.galaane.litebox.core.ui.components.LiteBoxInsetDivider
import com.galaane.litebox.core.ui.icons.LiteAppIconAvatar
import com.galaane.litebox.feature.shortcuts.R
import com.galaane.litebox.core.ui.R as CoreUiR

internal val SHARE_TARGET_AVATAR_SIZE_DP: Dp = 40.dp
internal val SHARE_TARGET_DIVIDER_START_DP: Dp = 16.dp + SHARE_TARGET_AVATAR_SIZE_DP + 14.dp

/**
 * Animated in-window Material 3 bottom sheet for routing shared text/URLs to Lite-Apps,
 * Browser, Reader, or the system share chooser.
 */
@Composable
fun ShareSheetScreen(
    state: ShareUiState,
    onEvent: (ShareEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val preview = (state.extractedUrl ?: state.rawText).trim()

    AnimatedInWindowModalHost(
        modal = Unit,
        modifier = modifier,
    ) { _, isLive ->
        LiteBoxBottomSheetFrame(
            title = stringResource(R.string.share_to_lite_app),
            onDismiss = { onEvent(ShareEvent.Dismiss) },
            subtitle = preview.takeIf { it.isNotEmpty() },
            backHandlerEnabled = isLive,
        ) {
            if (state.extractedUrl != null) {
                ShareActionRow(
                    label = stringResource(R.string.open_in_browser),
                    onClick = { onEvent(ShareEvent.OpenInBrowser) },
                    leadingIcon = {
                        Icon(
                            painter = painterResource(CoreUiR.drawable.ic_litebox_open_in_browser),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(22.dp),
                        )
                    },
                )
                LiteBoxInsetDivider(hasLeadingIcon = true)
                ShareActionRow(
                    label = stringResource(R.string.reader_mode),
                    onClick = { onEvent(ShareEvent.OpenInReader) },
                    leadingIcon = {
                        Icon(
                            painter = painterResource(CoreUiR.drawable.ic_litebox_reader),
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(22.dp),
                        )
                    },
                )
                LiteBoxInsetDivider(hasLeadingIcon = false)
            }

            when {
                state.isLoading -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 24.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator()
                    }
                }

                state.targets.isEmpty() -> {
                    Text(
                        text = stringResource(R.string.no_share_endpoints_configured),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 20.dp, vertical = 16.dp),
                    )
                }

                else -> {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .heightIn(max = 320.dp),
                    ) {
                        itemsIndexed(
                            items = state.targets,
                            key = { _, target -> target.endpointId },
                        ) { index, target ->
                            if (index > 0) {
                                LiteBoxInsetDivider(startInset = SHARE_TARGET_DIVIDER_START_DP)
                            }
                            ShareTargetRow(
                                target = target,
                                onClick = { onEvent(ShareEvent.SelectTarget(target)) },
                            )
                        }
                    }
                }
            }

            LiteBoxInsetDivider(hasLeadingIcon = false)
            ShareActionRow(
                label = stringResource(R.string.share_with_other_app),
                onClick = { onEvent(ShareEvent.OpenSystemShare) },
                leadingIcon = {
                    Icon(
                        painter = painterResource(CoreUiR.drawable.ic_litebox_share),
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.size(22.dp),
                    )
                },
            )
        }
    }
}

@Composable
private fun ShareActionRow(
    label: String,
    onClick: () -> Unit,
    leadingIcon: @Composable () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        leadingIcon()
        Spacer(modifier = Modifier.width(14.dp))
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ShareTargetRow(
    target: ShareTargetUiModel,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 56.dp)
            .clickable(role = Role.Button, onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LiteAppIconAvatar(
            name = target.liteAppName,
            themeColorHex = target.themeColorHex,
            iconFile = target.iconFile,
            size = SHARE_TARGET_AVATAR_SIZE_DP,
        )
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = target.liteAppName,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (target.endpointName.isNotBlank() && target.endpointName != target.liteAppName) {
                Text(
                    text = target.endpointName,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
