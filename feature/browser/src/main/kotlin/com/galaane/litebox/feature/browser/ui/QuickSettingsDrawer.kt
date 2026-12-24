package com.galaane.litebox.feature.browser.ui

import androidx.annotation.DrawableRes
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.rememberSliderState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.galaane.litebox.core.model.DayNightMode
import com.galaane.litebox.core.model.EffectiveUserAgentSource
import com.galaane.litebox.core.model.OutboundContainmentMode
import com.galaane.litebox.core.model.SandboxId
import com.galaane.litebox.core.model.UserAgentRuleMatcher
import com.galaane.litebox.core.ui.components.LiteBoxGroupCard
import com.galaane.litebox.core.ui.components.LiteBoxInsetDivider
import com.galaane.litebox.core.ui.components.LiteBoxNavRow
import com.galaane.litebox.core.ui.components.LiteBoxSectionHeader
import com.galaane.litebox.core.ui.components.LiteBoxSegmentedControl
import com.galaane.litebox.core.ui.components.LiteBoxSwitchRow
import com.galaane.litebox.core.ui.motion.LiteBoxMotion
import com.galaane.litebox.core.ui.sandbox.SandboxBadge
import com.galaane.litebox.feature.browser.BrowserEvent
import com.galaane.litebox.feature.browser.BrowserUiState
import com.galaane.litebox.feature.browser.BrowserViewModel
import com.galaane.litebox.feature.browser.R
import com.galaane.litebox.feature.browser.settings.ui.SettingsUiPolicy
import com.galaane.litebox.feature.browser.settings.ui.asString
import kotlin.math.roundToInt
import com.galaane.litebox.core.ui.R as CoreUiR

private const val TEXT_ZOOM_SLIDER_STEPS: Int = 19

internal fun resolveUserScriptRowAlpha(canPersistSettings: Boolean): Float =
    if (canPersistSettings) 1f else 0.38f

internal data class QuickSettingsHeaderActionAvailability(
    val liteAppSettingsEnabled: Boolean,
    val moreSettingsEnabled: Boolean,
    val minimizeToHomeEnabled: Boolean,
    val closeLiteAppEnabled: Boolean,
)

internal fun resolveQuickSettingsHeaderActions(
    canPersistSettings: Boolean,
): QuickSettingsHeaderActionAvailability = QuickSettingsHeaderActionAvailability(
    liteAppSettingsEnabled = canPersistSettings,
    moreSettingsEnabled = true,
    minimizeToHomeEnabled = true,
    closeLiteAppEnabled = true,
)

/**
 * End-drawer Quick Settings panel organizing live page toggles, 3-way Dark Mode segmented control,
 * 50%..250% text zoom slider, Sandbox isolation policies, browser actions, and collapsible UserScripts
 * (non-Incognito only) into tonal [LiteBoxGroupCard] sections.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun QuickSettingsDrawer(
    state: BrowserUiState,
    onEvent: (BrowserEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    var userscriptsExpanded by rememberSaveable { mutableStateOf(true) }
    val isDesktopMode = state.settings.isDesktopModeActive
    val showReaderAction = state.isReaderArticleReady || state.isCurrentUrlReaderEligible
    val showInstallUserScript = !state.isIncognito && state.pendingInstallUserScriptUrl != null
    val showUserScriptsSection = !state.isIncognito && state.userscriptsVisible
    val canContainCurrentSite = remember(state.displayedUrl) {
        UserAgentRuleMatcher.extractNormalizedHttpHost(state.displayedUrl) != null
    }
    val showWipeSessionAction = state.sandboxPolicy.ephemeral || state.isIncognito
    val showLockSandboxAction = state.sandboxPolicy.requireAuth
    val policyChipSpecs = remember(state.sandboxPolicy, state.isIncognito, state.domainRuleCount) {
        buildPolicyChipSpecs(
            sandboxPolicy = state.sandboxPolicy,
            isIncognito = state.isIncognito,
            domainRuleCount = state.domainRuleCount,
        )
    }
    val activePolicyChips = resolvePolicyChipLabels(policyChipSpecs)
    val showIsolationSection = state.hasSavedLiteApp ||
        activePolicyChips.isNotEmpty() ||
        canContainCurrentSite ||
        showWipeSessionAction ||
        showLockSandboxAction

    Surface(
        modifier = modifier.fillMaxSize(),
        color = MaterialTheme.colorScheme.background,
        contentColor = MaterialTheme.colorScheme.onBackground,
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding()
                .navigationBarsPadding(),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "header") {
                QuickSettingsHeader(
                    state = state,
                    onEvent = onEvent,
                )
            }

            item(key = "display_section") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    LiteBoxSectionHeader(title = stringResource(R.string.quick_settings_display_section))
                    LiteBoxGroupCard {
                        QuickSwitchRow(
                            label = stringResource(R.string.quick_toggle_frameless),
                            iconRes = CoreUiR.drawable.ic_litebox_fullscreen,
                            checked = state.settings.frameless,
                            onCheckedChange = { onEvent(BrowserEvent.SetFrameless(it)) },
                        )
                        LiteBoxInsetDivider(hasLeadingIcon = true)
                        QuickSwitchRow(
                            label = stringResource(R.string.quick_toggle_fullscreen),
                            iconRes = CoreUiR.drawable.ic_litebox_fullscreen,
                            checked = state.settings.fullScreen,
                            onCheckedChange = { onEvent(BrowserEvent.SetFullScreen(it)) },
                        )
                        LiteBoxInsetDivider(hasLeadingIcon = true)
                        DarkModeThreeWayRow(
                            selectedMode = state.settings.dayNightMode,
                            onCycle = { onEvent(BrowserEvent.CycleDayNightMode) },
                            onSelectMode = { onEvent(BrowserEvent.SetDayNightMode(it)) },
                        )
                        LiteBoxInsetDivider(hasLeadingIcon = true)
                        QuickSwitchRow(
                            label = stringResource(R.string.quick_toggle_content_blocker),
                            iconRes = CoreUiR.drawable.ic_litebox_shield,
                            checked = state.settings.blockMalware,
                            onCheckedChange = { onEvent(BrowserEvent.SetBlockMalware(it)) },
                        )
                        LiteBoxInsetDivider(hasLeadingIcon = true)
                        QuickSwitchRow(
                            label = stringResource(R.string.quick_toggle_block_popups),
                            iconRes = CoreUiR.drawable.ic_litebox_lock,
                            checked = state.settings.blockPopups,
                            onCheckedChange = { onEvent(BrowserEvent.SetBlockPopups(it)) },
                        )
                        LiteBoxInsetDivider(hasLeadingIcon = true)
                        QuickSwitchRow(
                            label = stringResource(R.string.quick_toggle_desktop_mode),
                            iconRes = CoreUiR.drawable.ic_litebox_open_in_browser,
                            checked = isDesktopMode,
                            onCheckedChange = { onEvent(BrowserEvent.SetDesktopMode(it)) },
                        )
                        LiteBoxInsetDivider(hasLeadingIcon = true)
                        UserAgentQuickRow(state = state, onEvent = onEvent)
                        LiteBoxInsetDivider(hasLeadingIcon = true)
                        TextZoomSliderRow(
                            textZoom = state.settings.textZoom,
                            onSetTextZoom = { onEvent(BrowserEvent.SetTextZoom(it)) },
                        )
                    }
                }
            }

            if (showIsolationSection) {
                item(key = "isolation_section") {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        LiteBoxSectionHeader(title = stringResource(R.string.quick_settings_sandbox_section))
                        LiteBoxGroupCard {
                            var hasRowAbove = false
                            if (state.hasSavedLiteApp) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp)
                                        .clickable(role = Role.Button) {
                                            onEvent(BrowserEvent.OpenSandboxPicker)
                                        }
                                        .padding(horizontal = 16.dp, vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Icon(
                                        painter = painterResource(CoreUiR.drawable.ic_litebox_swap_sandbox),
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier.size(22.dp),
                                    )
                                    Spacer(modifier = Modifier.width(14.dp))
                                    Text(
                                        text = stringResource(R.string.quick_sandbox_label),
                                        style = MaterialTheme.typography.bodyLarge,
                                        modifier = Modifier.weight(1f),
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    SandboxBadge(
                                        sandboxId = state.sandboxId,
                                        customProfile = state.customSandboxProfile,
                                        customLabel = (state.sandboxId as? SandboxId.BuiltIn)?.let {
                                            state.sandboxLabels[it.sandbox]
                                        },
                                        isLocked = state.sandboxPolicy.requireAuth,
                                        isEphemeral = state.sandboxPolicy.ephemeral,
                                        hasProxy = state.sandboxPolicy.proxy != null,
                                    )
                                }
                                hasRowAbove = true
                            }

                            if (activePolicyChips.isNotEmpty()) {
                                if (hasRowAbove) {
                                    LiteBoxInsetDivider(hasLeadingIcon = true)
                                }
                                FlowRow(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 16.dp, vertical = 10.dp),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    for (chipLabel in activePolicyChips) {
                                        PolicySummaryChip(label = chipLabel)
                                    }
                                }
                                hasRowAbove = true
                            }

                            if (canContainCurrentSite) {
                                if (hasRowAbove) {
                                    LiteBoxInsetDivider(hasLeadingIcon = true)
                                }
                                QuickActionRow(
                                    label = stringResource(R.string.quick_action_contain_site),
                                    iconRes = CoreUiR.drawable.ic_litebox_shield,
                                    onClick = { onEvent(BrowserEvent.RequestContainCurrentSite) },
                                )
                                hasRowAbove = true
                            }

                            if (showWipeSessionAction) {
                                if (hasRowAbove) {
                                    LiteBoxInsetDivider(hasLeadingIcon = true)
                                }
                                QuickActionRow(
                                    label = stringResource(R.string.quick_action_wipe_session_now),
                                    iconRes = CoreUiR.drawable.ic_litebox_cleaning,
                                    onClick = { onEvent(BrowserEvent.WipeEphemeralSessionNow) },
                                )
                                hasRowAbove = true
                            }

                            if (showLockSandboxAction) {
                                if (hasRowAbove) {
                                    LiteBoxInsetDivider(hasLeadingIcon = true)
                                }
                                QuickActionRow(
                                    label = stringResource(R.string.quick_action_lock_now),
                                    iconRes = CoreUiR.drawable.ic_litebox_lock,
                                    onClick = { onEvent(BrowserEvent.LockSandboxNow) },
                                )
                            }
                        }
                    }
                }
            }

            item(key = "actions_section") {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    LiteBoxSectionHeader(title = stringResource(R.string.quick_settings_actions_section))
                    LiteBoxGroupCard {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clickable(role = Role.Button) { onEvent(BrowserEvent.ShareCurrentPage) }
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                painter = painterResource(CoreUiR.drawable.ic_litebox_share),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(22.dp),
                            )
                            Spacer(modifier = Modifier.width(14.dp))
                            Text(
                                text = stringResource(R.string.action_share),
                                style = MaterialTheme.typography.bodyLarge,
                                modifier = Modifier.weight(1f),
                            )
                        }
                        LiteBoxInsetDivider(hasLeadingIcon = true)
                        QuickActionRow(
                            label = stringResource(R.string.action_copy_url),
                            iconRes = CoreUiR.drawable.ic_litebox_copy,
                            onClick = { onEvent(BrowserEvent.CopyCurrentUrl) },
                        )
                        if (state.hasSavedLiteApp && !state.isIncognito) {
                            LiteBoxInsetDivider(hasLeadingIcon = true)
                            QuickActionRow(
                                label = stringResource(R.string.action_add_to_home_screen),
                                iconRes = CoreUiR.drawable.ic_litebox_add_home,
                                onClick = { onEvent(BrowserEvent.AddToHomeScreen) },
                            )
                        }
                        LiteBoxInsetDivider(hasLeadingIcon = true)
                        QuickActionRow(
                            label = stringResource(R.string.find_in_page),
                            iconRes = CoreUiR.drawable.ic_litebox_find_in_page,
                            onClick = { onEvent(BrowserEvent.OpenFindInPage) },
                        )
                        if (state.searchEndpoint != null) {
                            LiteBoxInsetDivider(hasLeadingIcon = true)
                            QuickActionRow(
                                label = stringResource(R.string.action_search),
                                iconRes = CoreUiR.drawable.ic_litebox_search,
                                onClick = { onEvent(BrowserEvent.OpenSearchPrompt) },
                            )
                        }
                        if (showReaderAction) {
                            LiteBoxInsetDivider(hasLeadingIcon = true)
                            QuickActionRow(
                                label = stringResource(R.string.browser_reader_mode),
                                iconRes = CoreUiR.drawable.ic_litebox_reader,
                                onClick = { onEvent(BrowserEvent.OpenReaderMode) },
                            )
                        }
                        LiteBoxInsetDivider(hasLeadingIcon = true)
                        QuickActionRow(
                            label = stringResource(R.string.action_open_in_browser),
                            iconRes = CoreUiR.drawable.ic_litebox_open_in_browser,
                            onClick = { onEvent(BrowserEvent.OpenCurrentInBrowser) },
                        )
                        LiteBoxInsetDivider(hasLeadingIcon = true)
                        QuickActionRow(
                            label = stringResource(R.string.action_print),
                            iconRes = CoreUiR.drawable.ic_litebox_print,
                            onClick = { onEvent(BrowserEvent.PrintCurrentPage) },
                        )
                        if (showInstallUserScript) {
                            LiteBoxInsetDivider(hasLeadingIcon = true)
                            QuickActionRow(
                                label = stringResource(R.string.action_install_userscript),
                                iconRes = CoreUiR.drawable.ic_litebox_code,
                                onClick = { onEvent(BrowserEvent.PromptInstallPendingUserScript) },
                            )
                        }
                    }
                }
            }

            if (showUserScriptsSection) {
                item(key = "userscripts_section") {
                    val toggleDesc = stringResource(
                        if (userscriptsExpanded) R.string.userscripts_collapse else R.string.userscripts_expand,
                    )
                    val chevronRotation by animateFloatAsState(
                        targetValue = if (userscriptsExpanded) 180f else 0f,
                        animationSpec = tween(
                            durationMillis = LiteBoxMotion.FastMs,
                            easing = LiteBoxMotion.StandardEasing,
                        ),
                        label = "userscriptsChevronRotation",
                    )

                    LiteBoxGroupCard {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 48.dp)
                                .clickable(
                                    onClickLabel = toggleDesc,
                                    onClick = { userscriptsExpanded = !userscriptsExpanded },
                                )
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Text(
                                text = stringResource(R.string.userscripts_section_title),
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.primary,
                                modifier = Modifier
                                    .weight(1f)
                                    .semantics { heading() },
                            )
                            Icon(
                                painter = painterResource(CoreUiR.drawable.ic_litebox_chevron_down),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier
                                    .size(20.dp)
                                    .graphicsLayer { rotationZ = chevronRotation },
                            )
                        }

                        AnimatedVisibility(
                            visible = userscriptsExpanded,
                            enter = expandVertically(
                                animationSpec = tween(
                                    durationMillis = LiteBoxMotion.StandardMs,
                                    easing = LiteBoxMotion.EmphasizedDecelerate,
                                ),
                            ) + fadeIn(
                                animationSpec = tween(
                                    durationMillis = LiteBoxMotion.StandardMs,
                                    easing = LiteBoxMotion.EmphasizedDecelerate,
                                ),
                            ),
                            exit = shrinkVertically(
                                animationSpec = tween(
                                    durationMillis = LiteBoxMotion.ExitMs,
                                    easing = LiteBoxMotion.EmphasizedAccelerate,
                                ),
                            ) + fadeOut(
                                animationSpec = tween(
                                    durationMillis = LiteBoxMotion.ExitMs,
                                    easing = LiteBoxMotion.EmphasizedAccelerate,
                                ),
                            ),
                        ) {
                            Column(modifier = Modifier.fillMaxWidth()) {
                                LiteBoxInsetDivider(hasLeadingIcon = false)
                                if (state.matchingPageScripts.isEmpty()) {
                                    Text(
                                        text = stringResource(R.string.userscripts_empty),
                                        style = MaterialTheme.typography.bodyMedium,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 16.dp, vertical = 12.dp),
                                    )
                                } else {
                                    state.matchingPageScripts.forEachIndexed { index, stored ->
                                        if (index > 0) {
                                            LiteBoxInsetDivider(hasLeadingIcon = true)
                                        }
                                        val isAttached = stored.fileName in state.attachedScriptFiles
                                        Row(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .heightIn(min = 48.dp)
                                                .graphicsLayer {
                                                    alpha = resolveUserScriptRowAlpha(state.canPersistSettings)
                                                }
                                                .toggleable(
                                                    value = isAttached,
                                                    enabled = state.canPersistSettings,
                                                    role = Role.Switch,
                                                    onValueChange = { attach ->
                                                        onEvent(
                                                            BrowserEvent.ToggleUserScriptAttached(
                                                                stored.fileName,
                                                                attach,
                                                            ),
                                                        )
                                                    },
                                                )
                                                .padding(horizontal = 16.dp, vertical = 10.dp),
                                            verticalAlignment = Alignment.CenterVertically,
                                        ) {
                                            Icon(
                                                painter = painterResource(CoreUiR.drawable.ic_litebox_code),
                                                contentDescription = null,
                                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                                modifier = Modifier.size(22.dp),
                                            )
                                            Spacer(modifier = Modifier.width(14.dp))
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = stored.record.displayName.ifBlank { stored.fileName },
                                                    style = MaterialTheme.typography.bodyLarge,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                                Text(
                                                    text = stored.fileName,
                                                    style = MaterialTheme.typography.bodySmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis,
                                                )
                                            }
                                            Spacer(modifier = Modifier.width(12.dp))
                                            Switch(
                                                checked = isAttached,
                                                onCheckedChange = null,
                                                enabled = state.canPersistSettings,
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun QuickSettingsHeader(
    state: BrowserUiState,
    onEvent: (BrowserEvent) -> Unit,
) {
    val headerActions = resolveQuickSettingsHeaderActions(
        canPersistSettings = state.canPersistSettings,
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 4.dp, vertical = 4.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        Text(
            text = stringResource(R.string.quick_settings_title),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.semantics { heading() },
        )
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilledTonalButton(
                onClick = { onEvent(BrowserEvent.OpenLiteAppSettings) },
                enabled = headerActions.liteAppSettingsEnabled,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(
                    text = stringResource(R.string.lite_app_settings),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            OutlinedButton(
                onClick = { onEvent(BrowserEvent.OpenMoreSettings) },
                enabled = headerActions.moreSettingsEnabled,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(
                    text = stringResource(R.string.more_settings),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        FlowRow(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            OutlinedButton(
                onClick = { onEvent(BrowserEvent.MinimizeToHome) },
                enabled = headerActions.minimizeToHomeEnabled,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Icon(
                    painter = painterResource(CoreUiR.drawable.ic_litebox_home),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.browser_minimize_to_home),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            OutlinedButton(
                onClick = { onEvent(BrowserEvent.CloseLiteApp) },
                enabled = headerActions.closeLiteAppEnabled,
                shape = RoundedCornerShape(12.dp),
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Icon(
                    painter = painterResource(CoreUiR.drawable.ic_litebox_close),
                    contentDescription = null,
                    modifier = Modifier.size(18.dp),
                )
                Spacer(modifier = Modifier.width(6.dp))
                Text(
                    text = stringResource(R.string.browser_close_lite_app),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun UserAgentQuickRow(
    state: BrowserUiState,
    onEvent: (BrowserEvent) -> Unit,
) {
    val activeProfileLabel = SettingsUiPolicy.userAgentSummaryLabel(
        userAgentSetting = state.settings.userAgent,
        presets = state.userAgentPresets,
        desktopMode = state.settings.desktopMode,
    ).asString()
    val overrideSubtitle = when (val source = state.activeEffectiveUserAgentSource) {
        EffectiveUserAgentSource.BaseProfile -> null
        EffectiveUserAgentSource.OAuthAutoFallback ->
            stringResource(R.string.quick_user_agent_oauth_override)
        is EffectiveUserAgentSource.DomainRule ->
            stringResource(R.string.quick_user_agent_domain_rule_override, source.rule.hostPattern)
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clickable(role = Role.Button) { onEvent(BrowserEvent.OpenUserAgentPicker) }
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            painter = painterResource(CoreUiR.drawable.ic_litebox_devices),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(22.dp),
        )
        Spacer(modifier = Modifier.width(14.dp))
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Text(
                text = stringResource(R.string.quick_user_agent_label),
                style = MaterialTheme.typography.bodyLarge,
            )
            if (!overrideSubtitle.isNullOrBlank()) {
                Text(
                    text = overrideSubtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.secondary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Spacer(modifier = Modifier.width(8.dp))
        Text(
            text = activeProfileLabel,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.widthIn(max = 150.dp),
        )
        Spacer(modifier = Modifier.width(4.dp))
        Icon(
            painter = painterResource(CoreUiR.drawable.ic_litebox_chevron_right),
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
    }
}

@Composable
private fun TextZoomSliderRow(
    textZoom: Int,
    onSetTextZoom: (Int) -> Unit,
) {
    val zoomLabel = stringResource(R.string.quick_text_zoom)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 10.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            Text(
                text = zoomLabel,
                style = MaterialTheme.typography.bodyLarge,
            )
            Text(
                text = stringResource(R.string.reader_text_zoom_percent, textZoom),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
        val clampedZoom = textZoom.toFloat()
            .coerceIn(BrowserViewModel.MIN_TEXT_ZOOM.toFloat(), BrowserViewModel.MAX_TEXT_ZOOM.toFloat())
        val sliderState = rememberSliderState(
            value = clampedZoom,
            steps = TEXT_ZOOM_SLIDER_STEPS,
            trackRange = BrowserViewModel.MIN_TEXT_ZOOM.toFloat()..BrowserViewModel.MAX_TEXT_ZOOM.toFloat(),
        )
        LaunchedEffect(clampedZoom) {
            if (sliderState.value != clampedZoom) {
                sliderState.value = clampedZoom
            }
        }
        Slider(
            state = sliderState,
            onValueChange = { rawValue ->
                sliderState.value = rawValue
                val snapped = ((rawValue / 10f).roundToInt() * 10)
                    .coerceIn(BrowserViewModel.MIN_TEXT_ZOOM, BrowserViewModel.MAX_TEXT_ZOOM)
                if (snapped != textZoom) {
                    onSetTextZoom(snapped)
                }
            },
            modifier = Modifier.semantics { contentDescription = zoomLabel },
        )
    }
}

@Composable
private fun QuickSwitchRow(
    label: String,
    @DrawableRes iconRes: Int,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    LiteBoxSwitchRow(
        title = label,
        checked = checked,
        onCheckedChange = onCheckedChange,
        iconRes = iconRes,
    )
}

@Composable
private fun DarkModeThreeWayRow(
    selectedMode: DayNightMode,
    onCycle: () -> Unit,
    onSelectMode: (DayNightMode) -> Unit,
) {
    val groupLabel = stringResource(R.string.quick_toggle_dark_mode)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .clickable(role = Role.Button, onClick = onCycle)
                .padding(vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painter = painterResource(CoreUiR.drawable.ic_litebox_dark_mode),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(22.dp),
            )
            Spacer(modifier = Modifier.width(14.dp))
            Text(
                text = groupLabel,
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f),
            )
            Text(
                text = stringResource(modeLabelRes(selectedMode)),
                style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.primary,
            )
        }

        LiteBoxSegmentedControl(
            options = DayNightMode.entries,
            selected = selectedMode,
            optionLabel = { mode -> stringResource(modeLabelRes(mode)) },
            onSelect = onSelectMode,
            contentDescription = groupLabel,
        )
    }
}

@Composable
private fun QuickActionRow(
    label: String,
    @DrawableRes iconRes: Int,
    onClick: () -> Unit,
) {
    LiteBoxNavRow(
        title = label,
        onClick = onClick,
        iconRes = iconRes,
        showChevron = false,
    )
}

private fun modeLabelRes(mode: DayNightMode): Int = when (mode) {
    DayNightMode.DAY -> R.string.day_night_mode_day
    DayNightMode.NIGHT -> R.string.day_night_mode_night
    DayNightMode.SYSTEM -> R.string.day_night_mode_system
}

@Immutable
private sealed interface PolicyChipSpec {
    @Immutable
    data class StringResChip(val resId: Int) : PolicyChipSpec

    @Immutable
    data class ProxyChip(val schemeName: String) : PolicyChipSpec

    @Immutable
    data class DomainRuleCountChip(val count: Int) : PolicyChipSpec
}

private fun buildPolicyChipSpecs(
    sandboxPolicy: com.galaane.litebox.core.model.SandboxPolicy,
    isIncognito: Boolean,
    domainRuleCount: Int,
): List<PolicyChipSpec> = buildList {
    sandboxPolicy.proxy?.let { proxy ->
        add(PolicyChipSpec.ProxyChip(proxy.scheme.name))
    }
    if (sandboxPolicy.ephemeral || isIncognito) {
        add(PolicyChipSpec.StringResChip(R.string.quick_policy_chip_ephemeral))
    }
    if (sandboxPolicy.flagSecure) {
        add(PolicyChipSpec.StringResChip(R.string.quick_policy_chip_flag_secure))
    }
    if (sandboxPolicy.requireAuth) {
        add(PolicyChipSpec.StringResChip(R.string.quick_policy_chip_locked))
    }
    when (sandboxPolicy.outboundMode) {
        OutboundContainmentMode.ALLOW_ALL -> Unit
        OutboundContainmentMode.ROUTE_TO_INCOGNITO ->
            add(PolicyChipSpec.StringResChip(R.string.quick_policy_chip_outbound_incognito))
        OutboundContainmentMode.ROUTE_EXTERNAL_BROWSER ->
            add(PolicyChipSpec.StringResChip(R.string.quick_policy_chip_outbound_external))
        OutboundContainmentMode.BLOCK ->
            add(PolicyChipSpec.StringResChip(R.string.quick_policy_chip_outbound_blocked))
    }
    if (domainRuleCount > 0) {
        add(PolicyChipSpec.DomainRuleCountChip(domainRuleCount))
    }
}

@Composable
private fun resolvePolicyChipLabels(specs: List<PolicyChipSpec>): List<String> = specs.map { spec ->
    when (spec) {
        is PolicyChipSpec.StringResChip -> stringResource(spec.resId)
        is PolicyChipSpec.ProxyChip -> stringResource(R.string.quick_policy_chip_proxy, spec.schemeName)
        is PolicyChipSpec.DomainRuleCountChip -> pluralStringResource(
            R.plurals.quick_policy_chip_domain_rules,
            spec.count,
            spec.count,
        )
    }
}

@Composable
private fun PolicySummaryChip(label: String) {
    Surface(
        shape = RoundedCornerShape(8.dp),
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
        )
    }
}
