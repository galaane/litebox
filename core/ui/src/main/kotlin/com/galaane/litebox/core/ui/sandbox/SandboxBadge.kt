package com.galaane.litebox.core.ui.sandbox

import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.galaane.litebox.core.model.ColorContrast
import com.galaane.litebox.core.model.CustomSandboxProfile
import com.galaane.litebox.core.model.Sandbox
import com.galaane.litebox.core.model.SandboxId
import com.galaane.litebox.core.model.SandboxPalette
import com.galaane.litebox.core.ui.R
import com.galaane.litebox.core.ui.theme.toComposeColor

internal const val PURE_BLACK_INK_ARGB: Int = 0xFF000000.toInt()
internal const val SANDBOX_BADGE_CORNER_DP: Int = 8

/** Pure-Kotlin presentation model for [SandboxBadge] and [SandboxPickerSheet] tiles. */
internal data class SandboxBadgePresentation(
    val explicitLabel: String?,
    @StringRes val labelRes: Int?,
    @DrawableRes val iconRes: Int,
    val containerArgb: Int?,
    val contentArgb: Int?,
    val isIncognito: Boolean,
    val showLockIndicator: Boolean,
    val showEphemeralIndicator: Boolean,
    val showProxyIndicator: Boolean,
)

/** Selects pure-white or pure-black foreground ink so all 20 colored sandboxes and custom hexes meet WCAG AA >= 4.5:1. */
internal fun pickBadgeContentColorArgb(backgroundArgb: Int): Int =
    ColorContrast.pickHigherContrastForeground(
        backgroundArgb = backgroundArgb,
        lightCandidateArgb = ColorContrast.LIGHT_INK_ARGB,
        darkCandidateArgb = PURE_BLACK_INK_ARGB,
    )

/** Resolves label, swatch color, WCAG foreground ink, and indicator flags for any [SandboxId]. */
internal fun resolveSandboxBadgePresentation(
    sandboxId: SandboxId,
    customProfile: CustomSandboxProfile? = null,
    customLabel: String? = null,
    isLocked: Boolean = false,
    isEphemeral: Boolean = false,
    hasProxy: Boolean = false,
): SandboxBadgePresentation {
    val cleanOverride = customLabel?.takeIf { it.isNotBlank() }
    return when (sandboxId) {
        is SandboxId.BuiltIn -> {
            val info = SandboxUiMeta.infoFor(sandboxId.sandbox)
            val containerArgb = info.colorArgb
            SandboxBadgePresentation(
                explicitLabel = cleanOverride,
                labelRes = if (cleanOverride == null) info.labelRes else null,
                iconRes = info.iconRes,
                containerArgb = containerArgb,
                contentArgb = containerArgb?.let(::pickBadgeContentColorArgb),
                isIncognito = sandboxId.sandbox == Sandbox.INCOGNITO,
                showLockIndicator = isLocked,
                showEphemeralIndicator = isEphemeral,
                showProxyIndicator = hasProxy,
            )
        }

        is SandboxId.CustomProfile -> {
            val resolvedLabel = cleanOverride
                ?: customProfile?.displayName?.takeIf { it.isNotBlank() }
                ?: sandboxId.profileId.removePrefix(SandboxId.CUSTOM_PROFILE_PREFIX)
            val containerArgb = SandboxPalette.parseThemeColorOrDefault(customProfile?.colorHex)
            SandboxBadgePresentation(
                explicitLabel = resolvedLabel,
                labelRes = null,
                iconRes = R.drawable.ic_litebox_sandbox_circle,
                containerArgb = containerArgb,
                contentArgb = pickBadgeContentColorArgb(containerArgb),
                isIncognito = false,
                showLockIndicator = isLocked,
                showEphemeralIndicator = isEphemeral,
                showProxyIndicator = hasProxy,
            )
        }
    }
}

/** Resolves Compose container & WCAG-contrasted content colors from [presentation]. */
@Composable
internal fun resolveSandboxColors(presentation: SandboxBadgePresentation): Pair<Color, Color> {
    val containerColor = when {
        presentation.containerArgb != null -> presentation.containerArgb.toComposeColor()
        presentation.isIncognito -> MaterialTheme.colorScheme.inverseSurface
        else -> MaterialTheme.colorScheme.secondaryContainer
    }
    val contentColor = (
        presentation.contentArgb ?: pickBadgeContentColorArgb(containerColor.toArgb())
        ).toComposeColor()
    return containerColor to contentColor
}

/** Concentric rounded-square badge pairing a built-in [Sandbox] icon and text label with WCAG-contrasted foreground ink. */
@Composable
fun SandboxBadge(
    sandbox: Sandbox,
    modifier: Modifier = Modifier,
    customLabel: String? = null,
    compact: Boolean = false,
) {
    SandboxBadge(
        sandboxId = SandboxId.BuiltIn(sandbox),
        customProfile = null,
        customLabel = customLabel,
        modifier = modifier,
        compact = compact,
    )
}

/** Concentric rounded-square badge for any built-in or custom [SandboxId] with optional lock/ephemeral/proxy indicators. */
@Composable
fun SandboxBadge(
    sandboxId: SandboxId,
    modifier: Modifier = Modifier,
    customProfile: CustomSandboxProfile? = null,
    customLabel: String? = null,
    isLocked: Boolean = false,
    isEphemeral: Boolean = false,
    hasProxy: Boolean = false,
    compact: Boolean = false,
) {
    val presentation = resolveSandboxBadgePresentation(
        sandboxId = sandboxId,
        customProfile = customProfile,
        customLabel = customLabel,
        isLocked = isLocked,
        isEphemeral = isEphemeral,
        hasProxy = hasProxy,
    )
    val label = presentation.explicitLabel
        ?: presentation.labelRes?.let { stringResource(it) }
        ?: sandboxId.storageKey
    val (containerColor, contentColor) = resolveSandboxColors(presentation)
    val minHeight = if (compact) 20.dp else 24.dp
    val horizontalPadding = if (compact) 6.dp else 8.dp
    val verticalPadding = if (compact) 2.dp else 3.dp
    val leadingIconSize = if (compact) 12.dp else 14.dp
    val leadingGap = if (compact) 4.dp else 6.dp
    val labelStyle = if (compact) MaterialTheme.typography.labelSmall else MaterialTheme.typography.labelMedium

    Surface(
        modifier = modifier
            .heightIn(min = minHeight)
            .semantics(mergeDescendants = true) {},
        shape = RoundedCornerShape(SANDBOX_BADGE_CORNER_DP.dp),
        color = containerColor,
        contentColor = contentColor,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = horizontalPadding, vertical = verticalPadding),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painter = painterResource(presentation.iconRes),
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(leadingIconSize),
            )
            Spacer(modifier = Modifier.width(leadingGap))
            Text(
                text = label,
                style = labelStyle,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (presentation.showLockIndicator) {
                Spacer(modifier = Modifier.width(4.dp))
                Icon(
                    painter = painterResource(R.drawable.ic_litebox_lock),
                    contentDescription = stringResource(R.string.sandbox_badge_locked_cd),
                    tint = contentColor,
                    modifier = Modifier.size(12.dp),
                )
            }
            if (presentation.showEphemeralIndicator) {
                Spacer(modifier = Modifier.width(4.dp))
                Icon(
                    painter = painterResource(R.drawable.ic_litebox_cleaning),
                    contentDescription = stringResource(R.string.sandbox_badge_ephemeral_cd),
                    tint = contentColor,
                    modifier = Modifier.size(12.dp),
                )
            }
            if (presentation.showProxyIndicator) {
                Spacer(modifier = Modifier.width(4.dp))
                Icon(
                    painter = painterResource(R.drawable.ic_litebox_shield),
                    contentDescription = stringResource(R.string.sandbox_badge_proxy_cd),
                    tint = contentColor,
                    modifier = Modifier.size(12.dp),
                )
            }
        }
    }
}

/** Compact circular sandbox indicator dot reusing [SandboxBadge] palette resolution for Home folder previews. */
@Composable
fun SandboxColorDot(
    sandboxId: SandboxId,
    modifier: Modifier = Modifier,
    customProfile: CustomSandboxProfile? = null,
    size: Dp = 8.dp,
) {
    val presentation = resolveSandboxBadgePresentation(
        sandboxId = sandboxId,
        customProfile = customProfile,
    )
    val (containerColor, _) = resolveSandboxColors(presentation)
    Box(
        modifier = modifier
            .size(size)
            .background(color = containerColor, shape = CircleShape)
            .border(
                width = 0.5.dp,
                color = MaterialTheme.colorScheme.outlineVariant,
                shape = CircleShape,
            ),
    )
}
