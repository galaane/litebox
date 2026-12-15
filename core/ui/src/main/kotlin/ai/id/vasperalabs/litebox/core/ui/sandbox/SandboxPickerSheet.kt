package ai.id.vasperalabs.litebox.core.ui.sandbox

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ai.id.vasperalabs.litebox.core.model.CustomSandboxProfile
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.ui.R
import ai.id.vasperalabs.litebox.core.ui.components.LiteBoxModalFrame
import ai.id.vasperalabs.litebox.core.ui.components.LiteBoxSectionHeader
import ai.id.vasperalabs.litebox.core.ui.motion.LiteBoxMotion
import ai.id.vasperalabs.litebox.core.ui.theme.liteBoxColors

/** Pure visibility policy for the two-section [SandboxPickerSheet]. */
object SandboxPickerPolicy {
    /** Ordered picker sections separating built-in OS-process sandboxes from `MULTI_PROFILE` custom containers. */
    data class PickerSections(
        val builtIn: List<Sandbox>,
        val custom: List<CustomSandboxProfile>,
    )

    /**
     * Returns the ordered list of [Sandbox] entries visible in the picker.
     *
     * `DEFAULT` and `INCOGNITO` are always kept. Disabled colored sandboxes are hidden unless
     * they are currently [selectedSandbox], so existing assignments remain visible when editing.
     */
    fun visibleSandboxes(
        selectedSandbox: Sandbox,
        disabledSandboxes: Set<Sandbox>,
    ): List<Sandbox> = buildSections(
        selectedSandboxId = SandboxId.BuiltIn(selectedSandbox),
        disabledSandboxes = disabledSandboxes,
        customProfiles = emptyList(),
    ).builtIn

    /**
     * Computes visible [PickerSections] for [selectedSandboxId], hiding disabled colored sandboxes
     * and disabled [customProfiles] unless currently selected.
     */
    fun buildSections(
        selectedSandboxId: SandboxId,
        disabledSandboxes: Set<Sandbox>,
        customProfiles: List<CustomSandboxProfile>,
    ): PickerSections {
        val selectedBuiltIn = (selectedSandboxId as? SandboxId.BuiltIn)?.sandbox
        val builtIn = Sandbox.entries.filter { sandbox ->
            sandbox.colorName == null ||
                sandbox !in disabledSandboxes ||
                sandbox == selectedBuiltIn
        }
        val selectedProfileId = (selectedSandboxId as? SandboxId.CustomProfile)?.profileId
        val custom = customProfiles.filter { profile ->
            profile.enabled || profile.profileId == selectedProfileId
        }
        return PickerSections(
            builtIn = builtIn,
            custom = custom,
        )
    }

    /** Returns `true` when disabled [profile] is shown solely because it matches [selectedSandboxId]. */
    fun isHiddenSelectedCustomProfile(
        profile: CustomSandboxProfile,
        selectedSandboxId: SandboxId,
    ): Boolean = !profile.enabled &&
        selectedSandboxId is SandboxId.CustomProfile &&
        selectedSandboxId.profileId == profile.profileId
}

/** Legacy-compatible in-window modal picker presenting built-in [Sandbox] options. */
@Composable
fun SandboxPickerSheet(
    selectedSandbox: Sandbox,
    onSelectSandbox: (Sandbox) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    sandboxLabels: Map<Sandbox, String> = emptyMap(),
    disabledSandboxes: Set<Sandbox> = emptySet(),
    backHandlerEnabled: Boolean = true,
) {
    SandboxPickerSheet(
        selectedSandboxId = SandboxId.BuiltIn(selectedSandbox),
        sandboxLabels = sandboxLabels,
        disabledSandboxes = disabledSandboxes,
        customProfiles = emptyList(),
        supportsMultiProfile = false,
        onSelectSandboxId = { sandboxId ->
            if (sandboxId is SandboxId.BuiltIn) {
                onSelectSandbox(sandboxId.sandbox)
            }
        },
        onDismiss = onDismiss,
        modifier = modifier,
        backHandlerEnabled = backHandlerEnabled,
    )
}

/**
 * Two-section in-window modal picker presenting OS-process [Sandbox] slots and `MULTI_PROFILE`
 * [customProfiles] in a 2-column grid.
 */
@Composable
fun SandboxPickerSheet(
    selectedSandboxId: SandboxId,
    onSelectSandboxId: (SandboxId) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    sandboxLabels: Map<Sandbox, String> = emptyMap(),
    disabledSandboxes: Set<Sandbox> = emptySet(),
    customProfiles: List<CustomSandboxProfile> = emptyList(),
    supportsMultiProfile: Boolean = true,
    backHandlerEnabled: Boolean = true,
) {
    val sections = remember(selectedSandboxId, disabledSandboxes, customProfiles) {
        SandboxPickerPolicy.buildSections(
            selectedSandboxId = selectedSandboxId,
            disabledSandboxes = disabledSandboxes,
            customProfiles = customProfiles,
        )
    }

    LiteBoxModalFrame(
        title = stringResource(R.string.sandbox_picker_title),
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
        LazyVerticalGrid(
            columns = GridCells.Fixed(2),
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f, fill = false)
                .heightIn(max = 460.dp),
            contentPadding = PaddingValues(vertical = 4.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            item(
                key = "section_os_process",
                span = { GridItemSpan(maxLineSpan) },
            ) {
                LiteBoxSectionHeader(
                    title = stringResource(R.string.sandbox_picker_os_section_title),
                )
            }

            items(
                items = sections.builtIn,
                key = { "builtin_${it.name}" },
            ) { sandbox ->
                val itemId = SandboxId.BuiltIn(sandbox)
                val isSelected = selectedSandboxId == itemId
                val customLabel = sandboxLabels[sandbox]?.takeIf { it.isNotBlank() }
                val isHiddenSelected =
                    sandbox.colorName != null && isSelected && sandbox in disabledSandboxes
                SandboxPickerTile(
                    sandboxId = itemId,
                    customProfile = null,
                    customLabel = customLabel,
                    isSelected = isSelected,
                    isHiddenSelected = isHiddenSelected,
                    enabled = true,
                    onClick = { onSelectSandboxId(itemId) },
                )
            }

            if (sections.custom.isNotEmpty()) {
                item(
                    key = "section_custom_containers",
                    span = { GridItemSpan(maxLineSpan) },
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 8.dp, start = 4.dp, end = 4.dp, bottom = 2.dp),
                    ) {
                        Text(
                            text = stringResource(R.string.sandbox_picker_custom_section_title),
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.semantics { heading() },
                        )
                        Text(
                            text = stringResource(R.string.sandbox_picker_custom_section_caption),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (!supportsMultiProfile) {
                            Text(
                                text = stringResource(R.string.sandbox_picker_multi_profile_unsupported),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(top = 4.dp),
                            )
                        }
                    }
                }

                items(
                    items = sections.custom,
                    key = { "custom_${it.profileId}" },
                ) { profile ->
                    val itemId = SandboxId.CustomProfile(profile.profileId)
                    val isSelected = selectedSandboxId == itemId
                    val isHiddenSelected =
                        SandboxPickerPolicy.isHiddenSelectedCustomProfile(profile, selectedSandboxId)
                    SandboxPickerTile(
                        sandboxId = itemId,
                        customProfile = profile,
                        customLabel = null,
                        isSelected = isSelected,
                        isHiddenSelected = isHiddenSelected,
                        enabled = supportsMultiProfile,
                        onClick = { onSelectSandboxId(itemId) },
                    )
                }
            }
        }
    }
}

@Composable
private fun SandboxPickerTile(
    sandboxId: SandboxId,
    customProfile: CustomSandboxProfile?,
    customLabel: String?,
    isSelected: Boolean,
    isHiddenSelected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val presentation = resolveSandboxBadgePresentation(
        sandboxId = sandboxId,
        customProfile = customProfile,
        customLabel = customLabel,
    )
    val baseLabel = presentation.explicitLabel
        ?: presentation.labelRes?.let { stringResource(it) }
        ?: sandboxId.storageKey
    val label = if (isHiddenSelected) {
        "$baseLabel (${stringResource(R.string.sandbox_picker_hidden_suffix)})"
    } else {
        baseLabel
    }
    val (swatchContainerColor, swatchIconColor) = resolveSandboxColors(presentation)
    val tileShape = remember { RoundedCornerShape(14.dp) }
    val swatchShape = remember { RoundedCornerShape(SANDBOX_BADGE_CORNER_DP.dp) }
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
        label = "sandboxTileBorder",
    )
    val tileContainerColor by animateColorAsState(
        targetValue = if (isSelected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        animationSpec = tween(
            durationMillis = LiteBoxMotion.FastMs,
            easing = LiteBoxMotion.StandardEasing,
        ),
        label = "sandboxTileContainer",
    )
    val borderStroke = BorderStroke(if (isSelected) 2.dp else 0.75.dp, borderColor)

    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .alpha(if (enabled) 1f else 0.5f)
            .clip(tileShape)
            .selectable(
                selected = isSelected,
                enabled = enabled,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .semantics { selected = isSelected },
        shape = tileShape,
        color = tileContainerColor,
        contentColor = MaterialTheme.colorScheme.onSurface,
        border = borderStroke,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(swatchShape)
                    .background(swatchContainerColor),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(presentation.iconRes),
                    contentDescription = null,
                    tint = swatchIconColor,
                    modifier = Modifier.size(16.dp),
                )
            }
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = label,
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
            if (isSelected) {
                Spacer(modifier = Modifier.width(6.dp))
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
