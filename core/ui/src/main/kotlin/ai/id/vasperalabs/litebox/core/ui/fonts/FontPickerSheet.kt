package ai.id.vasperalabs.litebox.core.ui.fonts

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ai.id.vasperalabs.litebox.core.ui.R
import ai.id.vasperalabs.litebox.core.ui.components.LiteBoxModalFrame
import ai.id.vasperalabs.litebox.core.ui.motion.LiteBoxMotion
import ai.id.vasperalabs.litebox.core.ui.theme.liteBoxColors

/** In-window modal picker for selecting a custom Reader font or triggering bundled font downloads. */
@Composable
fun FontPickerSheet(
    fonts: List<InstalledFont>,
    selectedFontPath: String?,
    isDownloading: Boolean,
    allowDownloads: Boolean,
    errorMessage: String?,
    onSelectFont: (String?) -> Unit,
    onDownloadBundledFonts: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    backHandlerEnabled: Boolean = true,
) {
    LiteBoxModalFrame(
        title = stringResource(R.string.choose_font),
        onDismiss = onDismiss,
        modifier = modifier,
        backHandlerEnabled = backHandlerEnabled,
        actions = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(text = stringResource(R.string.cancel))
            }
        },
    ) {
        if (isDownloading) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }

        if (!errorMessage.isNullOrBlank()) {
            Text(
                text = errorMessage,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp)
                    .semantics { liveRegion = LiveRegionMode.Polite },
            )
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .heightIn(max = 360.dp),
            contentPadding = PaddingValues(vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(key = "system_default") {
                FontPickerRow(
                    label = stringResource(R.string.system_default_font),
                    previewFontFamily = FontFamily.Default,
                    isSelected = selectedFontPath == null,
                    onClick = { onSelectFont(null) },
                )
            }

            if (fonts.isEmpty()) {
                item(key = "empty_notice") {
                    Text(
                        text = stringResource(R.string.no_fonts_installed),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 4.dp, vertical = 8.dp),
                    )
                }
            } else {
                items(
                    items = fonts,
                    key = { it.canonicalPath },
                ) { font ->
                    val previewFamily = rememberAsyncFontFamily(font.canonicalPath)
                    FontPickerRow(
                        label = font.displayName,
                        previewFontFamily = previewFamily,
                        isSelected = selectedFontPath == font.canonicalPath,
                        onClick = { onSelectFont(font.canonicalPath) },
                    )
                }
            }
        }

        if (allowDownloads) {
            FilledTonalButton(
                onClick = onDownloadBundledFonts,
                enabled = !isDownloading,
                shape = RoundedCornerShape(14.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp),
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_litebox_download),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = if (isDownloading) {
                        stringResource(R.string.downloading)
                    } else {
                        stringResource(R.string.download_bundled_fonts)
                    },
                )
            }
        } else {
            Text(
                text = stringResource(R.string.fonts_incognito_disabled),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp, vertical = 4.dp),
            )
        }
    }
}

@Composable
private fun FontPickerRow(
    label: String,
    previewFontFamily: FontFamily,
    isSelected: Boolean,
    onClick: () -> Unit,
) {
    val rowShape = remember { RoundedCornerShape(14.dp) }
    val borderColor by animateColorAsState(
        targetValue = if (isSelected) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.liteBoxColors.frostedBorder
        },
        animationSpec = tween(
            durationMillis = LiteBoxMotion.FastMs,
            easing = LiteBoxMotion.StandardEasing,
        ),
        label = "fontRowBorder",
    )
    val containerColor by animateColorAsState(
        targetValue = if (isSelected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        animationSpec = tween(
            durationMillis = LiteBoxMotion.FastMs,
            easing = LiteBoxMotion.StandardEasing,
        ),
        label = "fontRowContainer",
    )
    val borderStroke = BorderStroke(if (isSelected) 2.dp else 0.75.dp, borderColor)

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(rowShape)
            .selectable(
                selected = isSelected,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .semantics { selected = isSelected },
        shape = rowShape,
        color = containerColor,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = borderStroke,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painter = painterResource(R.drawable.ic_litebox_font),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
            Spacer(modifier = Modifier.width(12.dp))
            Text(
                text = label,
                fontFamily = previewFontFamily,
                style = MaterialTheme.typography.bodyLarge,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (isSelected) {
                Spacer(modifier = Modifier.width(8.dp))
                Icon(
                    painter = painterResource(R.drawable.ic_litebox_check),
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}
