package ai.id.vasperalabs.litebox.feature.shortcuts.widget

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.ui.components.AnimatedInWindowModalHost
import ai.id.vasperalabs.litebox.core.ui.components.LiteBoxModalFrame
import ai.id.vasperalabs.litebox.core.ui.components.liteBoxPressScale
import ai.id.vasperalabs.litebox.core.ui.icons.LiteAppIconAvatar
import ai.id.vasperalabs.litebox.core.ui.sandbox.SandboxBadge
import ai.id.vasperalabs.litebox.core.ui.theme.liteBoxColors
import ai.id.vasperalabs.litebox.feature.shortcuts.R
import ai.id.vasperalabs.litebox.core.ui.R as CoreUiR

private const val SHORTCUT_TILE_DISABLED_ALPHA = 0.5f

/**
 * Animated in-window Material 3 modal card displaying a 3-column Lite-App grid for
 * launcher shortcut creation inside [LiteBoxModalFrame].
 */
@Composable
fun WidgetShortcutPickerScreen(
    state: WidgetConfigUiState,
    onEvent: (WidgetConfigEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    AnimatedInWindowModalHost(
        modal = Unit,
        modifier = modifier,
    ) { _, isLive ->
        LiteBoxModalFrame(
            title = stringResource(R.string.choose_lite_app),
            onDismiss = { onEvent(WidgetConfigEvent.Dismiss) },
            backHandlerEnabled = isLive,
            actions = {
                TextButton(
                    onClick = { onEvent(WidgetConfigEvent.Dismiss) },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(text = stringResource(R.string.cancel))
                }
            },
        ) {
            if (state.isCreatingShortcut) {
                LinearProgressIndicator(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                )
            }

            when {
                state.isLoading -> {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 180.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        CircularProgressIndicator()
                    }
                }

                state.items.isEmpty() -> {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 180.dp)
                            .padding(16.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center,
                    ) {
                        Surface(
                            modifier = Modifier.size(52.dp),
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceContainerHigh,
                            contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                        ) {
                            Box(contentAlignment = Alignment.Center) {
                                Icon(
                                    painter = painterResource(CoreUiR.drawable.ic_litebox_empty_app),
                                    contentDescription = null,
                                    modifier = Modifier.size(26.dp),
                                )
                            }
                        }
                        Spacer(modifier = Modifier.height(12.dp))
                        Text(
                            text = stringResource(R.string.no_lite_apps_found),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                        )
                    }
                }

                else -> {
                    LazyVerticalGrid(
                        columns = GridCells.Fixed(3),
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false)
                            .heightIn(max = 360.dp),
                        contentPadding = PaddingValues(vertical = 4.dp),
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        items(
                            items = state.items,
                            key = { it.key },
                        ) { item ->
                            ShortcutPickerGridItem(
                                item = item,
                                enabled = !state.isCreatingShortcut,
                                onClick = { onEvent(WidgetConfigEvent.SelectLiteApp(item.key)) },
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ShortcutPickerGridItem(
    item: ShortcutPickerItemUiModel,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val tileShape = remember { RoundedCornerShape(16.dp) }
    val interactionSource = remember { MutableInteractionSource() }

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 96.dp)
            .liteBoxPressScale(interactionSource = interactionSource, enabled = enabled)
            .graphicsLayer { alpha = if (enabled) 1f else SHORTCUT_TILE_DISABLED_ALPHA }
            .clip(tileShape)
            .clickable(
                interactionSource = interactionSource,
                indication = ripple(),
                enabled = enabled,
                role = Role.Button,
                onClick = onClick,
            ),
        shape = tileShape,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = BorderStroke(0.75.dp, MaterialTheme.liteBoxColors.frostedBorder),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 8.dp, vertical = 10.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            LiteAppIconAvatar(
                name = item.name,
                themeColorHex = item.themeColorHex,
                iconFile = item.iconFile,
                size = 52.dp,
            )
            Spacer(modifier = Modifier.height(8.dp))
            Text(
                text = item.name,
                style = MaterialTheme.typography.bodySmall,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.heightIn(min = 18.dp),
            )
            if (item.sandboxId != SandboxId.BuiltIn(Sandbox.DEFAULT)) {
                Spacer(modifier = Modifier.height(4.dp))
                SandboxBadge(
                    sandboxId = item.sandboxId,
                    customProfile = item.customProfile,
                    compact = true,
                )
            }
        }
    }
}
