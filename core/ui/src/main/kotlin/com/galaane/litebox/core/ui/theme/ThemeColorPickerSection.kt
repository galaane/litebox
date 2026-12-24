package com.galaane.litebox.core.ui.theme

import androidx.annotation.StringRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.galaane.litebox.core.model.ColorContrast
import com.galaane.litebox.core.model.Sandbox
import com.galaane.litebox.core.model.SandboxPalette
import com.galaane.litebox.core.ui.R
import com.galaane.litebox.core.ui.motion.LiteBoxMotion
import com.galaane.litebox.core.ui.sandbox.SandboxUiMeta
import com.galaane.litebox.core.ui.sandbox.pickBadgeContentColorArgb

/** Curated theme swatch option with localized label and uppercase `#RRGGBB` hex string. */
@Immutable
data class PresetThemeSwatch(
    @StringRes val labelRes: Int,
    val hexColor: String,
)

/** Curated 22-color palette and WCAG toolbar contrast helpers shared across Lite-App and Admin UI. */
object ThemeColorPresets {
    val swatches: List<PresetThemeSwatch> = buildList {
        add(
            PresetThemeSwatch(
                labelRes = R.string.theme_color_default_blue,
                hexColor = formatColorHexArgb(SandboxPalette.DEFAULT_LITE_APP_COLOR_ARGB),
            ),
        )
        add(
            PresetThemeSwatch(
                labelRes = R.string.theme_color_accent_coral,
                hexColor = formatColorHexArgb(SandboxPalette.APP_THEME_ACCENT_ARGB),
            ),
        )
        for (sandbox in Sandbox.entries) {
            val argb = SandboxPalette.colorArgb(sandbox) ?: continue
            add(
                PresetThemeSwatch(
                    labelRes = SandboxUiMeta.infoFor(sandbox).labelRes,
                    hexColor = formatColorHexArgb(argb),
                ),
            )
        }
    }

    /** Selects pure white or pure black toolbar ink for [backgroundArgb]. */
    fun pickToolbarInkArgb(backgroundArgb: Int): Int = pickBadgeContentColorArgb(backgroundArgb)

    /** Computes the WCAG 2.x contrast ratio between [pickToolbarInkArgb] and [backgroundArgb]. */
    fun contrastRatioForBackground(backgroundArgb: Int): Double =
        ColorContrast.contrastRatio(pickToolbarInkArgb(backgroundArgb), backgroundArgb)
}

/**
 * Reusable theme color selector combining a live WCAG toolbar contrast card, reset/page-color
 * quick actions, 22 accessible radio swatches, and custom `#RRGGBB` input.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ThemeColorPickerSection(
    selectedThemeColorHex: String?,
    sampleAppName: String,
    onSelectPresetHex: (String?) -> Unit,
    onApplyCustomHex: (String) -> Unit,
    modifier: Modifier = Modifier,
    discoveredPageColorHex: String? = null,
    hexInputError: String? = null,
) {
    val activeBackgroundArgb = remember(selectedThemeColorHex) {
        SandboxPalette.parseThemeColorOrDefault(selectedThemeColorHex) or OPAQUE_ALPHA_MASK
    }
    val activeInkArgb = remember(activeBackgroundArgb) {
        ThemeColorPresets.pickToolbarInkArgb(activeBackgroundArgb)
    }
    val contrastRatio = remember(activeBackgroundArgb) {
        ThemeColorPresets.contrastRatioForBackground(activeBackgroundArgb)
    }
    val activeHexLabel = remember(activeBackgroundArgb) {
        formatColorHexArgb(activeBackgroundArgb or OPAQUE_ALPHA_MASK)
    }
    val discoveredOpaqueHex = remember(discoveredPageColorHex) {
        parseOpaqueHexOrNull(discoveredPageColorHex)
    }
    val displayTitle = sampleAppName.trim().ifBlank { "LiteBox" }

    var customHexInput by remember(selectedThemeColorHex) {
        mutableStateOf(selectedThemeColorHex.orEmpty())
    }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        ToolbarContrastPreviewCard(
            appName = displayTitle,
            activeHexLabel = activeHexLabel,
            backgroundArgb = activeBackgroundArgb,
            inkArgb = activeInkArgb,
            contrastRatio = contrastRatio,
        )

        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = { onSelectPresetHex(null) },
                enabled = selectedThemeColorHex != null,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(text = stringResource(R.string.theme_color_use_default_blue))
            }

            if (discoveredOpaqueHex != null && !discoveredOpaqueHex.equals(activeHexLabel, ignoreCase = true)) {
                OutlinedButton(
                    onClick = { onSelectPresetHex(discoveredOpaqueHex) },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(text = stringResource(R.string.theme_color_use_page_color, discoveredOpaqueHex))
                }
            }
        }

        Text(
            text = stringResource(R.string.theme_color_presets_heading),
            style = MaterialTheme.typography.titleSmall,
            modifier = Modifier.semantics { heading() },
        )

        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            for (swatch in ThemeColorPresets.swatches) {
                val isSelected = activeHexLabel.equals(swatch.hexColor, ignoreCase = true)
                PresetColorSwatchButton(
                    swatch = swatch,
                    isSelected = isSelected,
                    onClick = { onSelectPresetHex(swatch.hexColor) },
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Top,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedTextField(
                value = customHexInput,
                onValueChange = { customHexInput = it },
                label = { Text(text = stringResource(R.string.theme_color_custom_hex_label)) },
                placeholder = { Text(text = stringResource(R.string.theme_color_custom_hex_placeholder)) },
                singleLine = true,
                isError = hexInputError != null,
                supportingText = hexInputError?.let { error ->
                    {
                        Text(
                            text = error,
                            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                        )
                    }
                },
                keyboardOptions = KeyboardOptions(
                    capitalization = KeyboardCapitalization.Characters,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(
                    onDone = { onApplyCustomHex(customHexInput) },
                ),
                modifier = Modifier.weight(1f),
            )

            FilledTonalButton(
                onClick = { onApplyCustomHex(customHexInput) },
                modifier = Modifier
                    .padding(top = 8.dp)
                    .heightIn(min = 48.dp),
            ) {
                Text(text = stringResource(R.string.theme_color_apply))
            }
        }
    }
}

@Composable
private fun ToolbarContrastPreviewCard(
    appName: String,
    activeHexLabel: String,
    backgroundArgb: Int,
    inkArgb: Int,
    contrastRatio: Double,
) {
    val bgColor = backgroundArgb.toComposeColor()
    val inkColor = inkArgb.toComposeColor()
    val isLowContrast = contrastRatio < 4.5
    val contrastSummary = when {
        contrastRatio >= 7.0 -> stringResource(R.string.theme_color_wcag_aaa, contrastRatio)
        contrastRatio >= 4.5 -> stringResource(R.string.theme_color_wcag_aa, contrastRatio)
        else -> stringResource(R.string.theme_color_low_contrast_warning, contrastRatio)
    }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(20.dp),
        color = bgColor,
        contentColor = inkColor,
        border = BorderStroke(0.75.dp, MaterialTheme.liteBoxColors.frostedBorder),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = appName,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f),
                )
                Spacer(modifier = Modifier.width(12.dp))
                Text(
                    text = activeHexLabel,
                    style = MaterialTheme.typography.labelLarge.copy(fontFamily = FontFamily.Monospace),
                )
            }

            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            ) {
                if (isLowContrast) {
                    Icon(
                        painter = painterResource(R.drawable.ic_litebox_warning),
                        contentDescription = null,
                        tint = inkColor,
                        modifier = Modifier.size(16.dp),
                    )
                }
                Text(
                    text = contrastSummary,
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        }
    }
}

@Composable
private fun PresetColorSwatchButton(
    swatch: PresetThemeSwatch,
    isSelected: Boolean,
    onClick: () -> Unit,
) {
    val swatchArgb = remember(swatch.hexColor) {
        SandboxPalette.parseThemeColorOrDefault(swatch.hexColor)
    }
    val inkColor = remember(swatchArgb) {
        ThemeColorPresets.pickToolbarInkArgb(swatchArgb).toComposeColor()
    }
    val colorName = stringResource(swatch.labelRes)
    val swatchCd = stringResource(R.string.theme_color_swatch_cd, colorName, swatch.hexColor)
    val swatchShape = remember { RoundedCornerShape(12.dp) }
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
        label = "presetSwatchBorderColor",
    )
    val borderWidth by animateDpAsState(
        targetValue = if (isSelected) 2.dp else 0.75.dp,
        animationSpec = tween(
            durationMillis = LiteBoxMotion.FastMs,
            easing = LiteBoxMotion.StandardEasing,
        ),
        label = "presetSwatchBorderWidth",
    )

    Box(
        modifier = Modifier
            .size(48.dp)
            .clip(swatchShape)
            .background(swatchArgb.toComposeColor())
            .border(width = borderWidth, color = borderColor, shape = swatchShape)
            .selectable(
                selected = isSelected,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .semantics {
                selected = isSelected
                contentDescription = swatchCd
            },
        contentAlignment = Alignment.Center,
    ) {
        if (isSelected) {
            Icon(
                painter = painterResource(R.drawable.ic_litebox_check),
                contentDescription = null,
                tint = inkColor,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

private const val OPAQUE_ALPHA_MASK: Int = 0xFF000000.toInt()

private fun parseOpaqueHexOrNull(rawHex: String?): String? {
    val candidate = rawHex?.trim()?.takeIf { it.isNotEmpty() } ?: return null
    val sentinelA = 0x01020304
    val sentinelB = 0x05060708
    val parsedA = SandboxPalette.parseThemeColorOrDefault(candidate, sentinelA)
    val parsedB = SandboxPalette.parseThemeColorOrDefault(candidate, sentinelB)
    if (parsedA != parsedB) return null
    return formatColorHexArgb(parsedA or OPAQUE_ALPHA_MASK)
}
