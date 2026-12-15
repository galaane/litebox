package ai.id.vasperalabs.litebox.feature.admin.ui

import androidx.compose.foundation.BorderStroke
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ai.id.vasperalabs.litebox.core.model.OutboundContainmentMode
import ai.id.vasperalabs.litebox.core.model.ProxyScheme
import ai.id.vasperalabs.litebox.core.model.SandboxAuthTimeout
import ai.id.vasperalabs.litebox.core.model.SandboxDomainRule
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.ui.components.LiteBoxInsetDivider
import ai.id.vasperalabs.litebox.core.ui.sandbox.SandboxBadge
import ai.id.vasperalabs.litebox.core.ui.theme.liteBoxColors
import ai.id.vasperalabs.litebox.feature.admin.R
import ai.id.vasperalabs.litebox.feature.admin.sandbox.ProxyTestStatusUi
import ai.id.vasperalabs.litebox.feature.admin.sandbox.SandboxPolicyEvent
import ai.id.vasperalabs.litebox.feature.admin.sandbox.SandboxPolicyUiState
import ai.id.vasperalabs.litebox.core.ui.R as CoreUiR

/** Policy editor screen for per-sandbox proxy, ephemeral auto-wipe, `FLAG_SECURE`, lock, and domain containment. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SandboxPolicyEditorScreen(
    state: SandboxPolicyUiState,
    onBack: () -> Unit,
    onEvent: (SandboxPolicyEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            AdminTopBar(
                title = state.displayName.ifBlank { stringResource(R.string.admin_policy_title) },
                onBack = onBack,
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            if (state.isLoading || state.isSavingPolicy || state.isTestingProxy) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                item(key = "header_banner") {
                    PolicyHeaderBannerCard(state = state)
                }

                item(key = "proxy_section") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        AdminSectionHeader(title = stringResource(R.string.admin_policy_section_proxy))
                        ProxyPolicyCard(state = state, onEvent = onEvent)
                    }
                }

                item(key = "ephemeral_privacy_section") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        AdminSectionHeader(title = stringResource(R.string.admin_policy_section_privacy))
                        AdminGroupCard {
                            AdminSwitchRow(
                                title = stringResource(R.string.admin_policy_ephemeral_title),
                                subtitle = stringResource(
                                    if (state.isIncognito) {
                                        R.string.admin_policy_ephemeral_incognito_note
                                    } else {
                                        R.string.admin_policy_ephemeral_desc
                                    },
                                ),
                                checked = state.ephemeral,
                                enabled = !state.isIncognito && !state.isLoading && !state.isSavingPolicy,
                                onCheckedChange = { onEvent(SandboxPolicyEvent.SetEphemeral(it)) },
                            )
                            LiteBoxInsetDivider(hasLeadingIcon = false)
                            AdminSwitchRow(
                                title = stringResource(R.string.admin_policy_flag_secure_title),
                                subtitle = stringResource(R.string.admin_policy_flag_secure_desc),
                                checked = state.flagSecure,
                                enabled = !state.isLoading && !state.isSavingPolicy,
                                onCheckedChange = { onEvent(SandboxPolicyEvent.SetFlagSecure(it)) },
                            )
                        }
                    }
                }

                item(key = "lock_section") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        AdminSectionHeader(title = stringResource(R.string.admin_policy_section_lock))
                        LockPolicyCard(state = state, onEvent = onEvent)
                    }
                }

                item(key = "containment_section") {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        AdminSectionHeader(title = stringResource(R.string.admin_policy_section_containment))
                        AdminGroupCard {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(16.dp),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Text(
                                    text = stringResource(R.string.admin_policy_outbound_label),
                                    style = MaterialTheme.typography.titleSmall,
                                )
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    OutboundContainmentMode.entries.forEach { mode ->
                                        FilterChip(
                                            selected = state.outboundMode == mode,
                                            enabled = !state.isLoading && !state.isSavingPolicy,
                                            onClick = { onEvent(SandboxPolicyEvent.SelectOutboundMode(mode)) },
                                            label = { Text(text = stringResource(outboundModeLabelRes(mode))) },
                                            modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                item(key = "save_policy_button") {
                    Button(
                        onClick = { onEvent(SandboxPolicyEvent.SavePolicy) },
                        enabled = !state.isLoading && !state.isSavingPolicy,
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Text(
                            text = stringResource(
                                if (state.isSavingPolicy) R.string.admin_policy_saving else R.string.admin_policy_save,
                            ),
                        )
                    }
                }

                item(key = "domain_rules_header") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                    ) {
                        AdminSectionHeader(
                            title = stringResource(R.string.admin_policy_rules_heading, state.domainRules.size),
                            modifier = Modifier.weight(1f),
                        )
                        if (state.canOwnDomainRules) {
                            FilledTonalButton(
                                onClick = { onEvent(SandboxPolicyEvent.OpenAddDomainRuleModal) },
                                enabled = !state.isLoading,
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Icon(
                                    painter = painterResource(CoreUiR.drawable.ic_litebox_add),
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(text = stringResource(R.string.admin_policy_rules_add))
                            }
                        }
                    }
                }

                if (!state.canOwnDomainRules) {
                    item(key = "domain_rules_default_note") {
                        PolicyInfoBanner(
                            text = stringResource(R.string.admin_policy_rules_default_unsupported),
                            isError = false,
                        )
                    }
                } else if (state.domainRules.isEmpty()) {
                    item(key = "domain_rules_empty") {
                        AdminEmptyStateCard(
                            iconRes = CoreUiR.drawable.ic_litebox_shield,
                            title = stringResource(R.string.admin_policy_rules_heading, 0),
                            body = stringResource(R.string.admin_policy_rules_empty),
                        )
                    }
                } else {
                    items(
                        items = state.domainRules,
                        key = { it.hostPattern },
                    ) { rule ->
                        SandboxDomainRuleRow(
                            rule = rule,
                            onToggle = { enabled ->
                                onEvent(SandboxPolicyEvent.ToggleDomainRuleEnabled(rule.hostPattern, enabled))
                            },
                            onEdit = { onEvent(SandboxPolicyEvent.OpenEditDomainRuleModal(rule)) },
                            onDelete = { onEvent(SandboxPolicyEvent.RequestDeleteDomainRule(rule)) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PolicyHeaderBannerCard(state: SandboxPolicyUiState) {
    val bannerTextRes = when {
        state.supportsProxy -> R.string.admin_policy_banner_os_proxy
        state.sandboxId is SandboxId.CustomProfile -> R.string.admin_policy_banner_shared_network
        else -> R.string.admin_policy_banner_default_network
    }
    AdminGroupCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SandboxBadge(
                sandboxId = state.sandboxId,
                customProfile = state.customProfile,
                customLabel = state.customLabel,
                isLocked = state.requireAuth,
                isEphemeral = state.ephemeral,
                hasProxy = state.supportsProxy && state.proxyEnabled,
            )
            Text(
                text = stringResource(bannerTextRes),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProxyPolicyCard(
    state: SandboxPolicyUiState,
    onEvent: (SandboxPolicyEvent) -> Unit,
) {
    AdminGroupCard {
        Column(modifier = Modifier.fillMaxWidth()) {
            AdminSwitchRow(
                title = stringResource(R.string.admin_policy_proxy_enable),
                subtitle = stringResource(
                    if (state.supportsProxy) {
                        R.string.admin_policy_proxy_enable_desc
                    } else {
                        R.string.admin_policy_proxy_disabled_note
                    },
                ),
                checked = state.proxyEnabled,
                enabled = state.supportsProxy && !state.isLoading && !state.isSavingPolicy,
                onCheckedChange = { onEvent(SandboxPolicyEvent.SetProxyEnabled(it)) },
            )

            if (state.supportsProxy && state.proxyEnabled) {
                LiteBoxInsetDivider(hasLeadingIcon = false)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    Text(
                        text = stringResource(R.string.admin_policy_proxy_scheme),
                        style = MaterialTheme.typography.labelLarge,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        ProxyScheme.entries.forEach { scheme ->
                            FilterChip(
                                selected = state.proxyScheme == scheme,
                                enabled = !state.isSavingPolicy,
                                onClick = { onEvent(SandboxPolicyEvent.SelectProxyScheme(scheme)) },
                                label = { Text(text = scheme.name) },
                                modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                            )
                        }
                    }

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                    ) {
                        OutlinedTextField(
                            value = state.proxyHostDraft,
                            onValueChange = { onEvent(SandboxPolicyEvent.UpdateProxyHost(it)) },
                            enabled = !state.isSavingPolicy,
                            singleLine = true,
                            isError = state.proxyValidationError != null,
                            label = { Text(text = stringResource(R.string.admin_policy_proxy_host_label)) },
                            placeholder = { Text(text = stringResource(R.string.admin_policy_proxy_host_placeholder)) },
                            keyboardOptions = KeyboardOptions(
                                autoCorrectEnabled = false,
                                keyboardType = KeyboardType.Uri,
                                imeAction = ImeAction.Next,
                            ),
                            modifier = Modifier.weight(2f),
                        )
                        OutlinedTextField(
                            value = state.proxyPortDraft,
                            onValueChange = { onEvent(SandboxPolicyEvent.UpdateProxyPort(it)) },
                            enabled = !state.isSavingPolicy,
                            singleLine = true,
                            isError = state.proxyValidationError != null,
                            label = { Text(text = stringResource(R.string.admin_policy_proxy_port_label)) },
                            placeholder = { Text(text = stringResource(R.string.admin_policy_proxy_port_placeholder)) },
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Number,
                                imeAction = ImeAction.Next,
                            ),
                            modifier = Modifier.weight(1f),
                        )
                    }

                    OutlinedTextField(
                        value = state.proxyBypassRulesDraft,
                        onValueChange = { onEvent(SandboxPolicyEvent.UpdateProxyBypassRules(it)) },
                        enabled = !state.isSavingPolicy,
                        minLines = 2,
                        maxLines = 4,
                        label = { Text(text = stringResource(R.string.admin_policy_proxy_bypass_label)) },
                        placeholder = { Text(text = stringResource(R.string.admin_policy_proxy_bypass_placeholder)) },
                        keyboardOptions = KeyboardOptions(
                            autoCorrectEnabled = false,
                            imeAction = ImeAction.Done,
                        ),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                LiteBoxInsetDivider(hasLeadingIcon = false)
                AdminSwitchRow(
                    title = stringResource(R.string.admin_policy_proxy_reverse_bypass),
                    subtitle = stringResource(R.string.admin_policy_proxy_reverse_bypass_desc),
                    checked = state.proxyReverseBypass,
                    enabled = !state.isSavingPolicy,
                    onCheckedChange = { onEvent(SandboxPolicyEvent.SetProxyReverseBypass(it)) },
                )

                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (state.proxyValidationError != null) {
                        PolicyInfoBanner(text = state.proxyValidationError, isError = true)
                    }

                    OutlinedButton(
                        onClick = { onEvent(SandboxPolicyEvent.TestProxyConnection) },
                        enabled = !state.isTestingProxy && !state.isSavingPolicy,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(
                            text = stringResource(
                                if (state.isTestingProxy) {
                                    R.string.admin_policy_proxy_testing
                                } else {
                                    R.string.admin_policy_proxy_test
                                },
                            ),
                        )
                    }

                    when (val status = state.proxyTestStatus) {
                        is ProxyTestStatusUi.Reachable -> PolicyInfoBanner(
                            text = stringResource(R.string.admin_policy_proxy_reachable, status.latencyMs),
                            isError = false,
                        )
                        is ProxyTestStatusUi.Unreachable -> PolicyInfoBanner(
                            text = stringResource(R.string.admin_policy_proxy_unreachable, status.reason),
                            isError = true,
                        )
                        is ProxyTestStatusUi.InvalidConfig -> PolicyInfoBanner(
                            text = stringResource(R.string.admin_policy_proxy_invalid, status.reason),
                            isError = true,
                        )
                        null -> Unit
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun LockPolicyCard(
    state: SandboxPolicyUiState,
    onEvent: (SandboxPolicyEvent) -> Unit,
) {
    AdminGroupCard {
        Column(modifier = Modifier.fillMaxWidth()) {
            AdminSwitchRow(
                title = stringResource(R.string.admin_policy_require_auth_title),
                subtitle = stringResource(R.string.admin_policy_require_auth_desc),
                checked = state.requireAuth,
                enabled = (state.supportsBiometricOrDeviceCredential || state.requireAuth) &&
                    !state.isLoading &&
                    !state.isSavingPolicy,
                onCheckedChange = { onEvent(SandboxPolicyEvent.SetRequireAuth(it)) },
            )

            if (!state.supportsBiometricOrDeviceCredential) {
                Column(modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    PolicyInfoBanner(
                        text = stringResource(R.string.admin_policy_require_auth_unavailable),
                        isError = false,
                    )
                }
            }

            if (state.requireAuth) {
                LiteBoxInsetDivider(hasLeadingIcon = false)
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Text(
                        text = stringResource(R.string.admin_policy_auth_timeout_label),
                        style = MaterialTheme.typography.labelLarge,
                    )
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        SandboxAuthTimeout.entries.forEach { timeout ->
                            FilterChip(
                                selected = state.authTimeout == timeout,
                                enabled = !state.isSavingPolicy,
                                onClick = { onEvent(SandboxPolicyEvent.SelectAuthTimeout(timeout)) },
                                label = { Text(text = stringResource(authTimeoutLabelRes(timeout))) },
                                modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SandboxDomainRuleRow(
    rule: SandboxDomainRule,
    onToggle: (Boolean) -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit,
) {
    AdminGroupCard {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = rule.hostPattern,
                    style = MaterialTheme.typography.bodyLarge.copy(fontFamily = FontFamily.Monospace),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!rule.enabled) {
                    Text(
                        text = stringResource(R.string.admin_ua_rule_disabled_badge),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
            val toggleCd = stringResource(R.string.admin_modal_domain_rule_enabled)
            Switch(
                checked = rule.enabled,
                onCheckedChange = onToggle,
                modifier = Modifier.semantics { contentDescription = "$toggleCd: ${rule.hostPattern}" },
            )
            IconButton(
                onClick = onEdit,
                modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
            ) {
                Icon(
                    painter = painterResource(CoreUiR.drawable.ic_litebox_edit),
                    contentDescription = stringResource(R.string.admin_ua_rule_edit_cd, rule.hostPattern),
                )
            }
            IconButton(
                onClick = onDelete,
                modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
            ) {
                Icon(
                    painter = painterResource(CoreUiR.drawable.ic_litebox_delete),
                    contentDescription = stringResource(R.string.admin_ua_rule_delete_cd, rule.hostPattern),
                    tint = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

@Composable
private fun PolicyInfoBanner(
    text: String,
    isError: Boolean,
) {
    val containerColor = if (isError) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        MaterialTheme.colorScheme.secondaryContainer
    }
    val contentColor = if (isError) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.onSecondaryContainer
    }
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .semantics { liveRegion = LiveRegionMode.Polite },
        shape = RoundedCornerShape(12.dp),
        color = containerColor,
        contentColor = contentColor,
        border = BorderStroke(0.75.dp, MaterialTheme.liteBoxColors.frostedBorder),
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
        )
    }
}

private fun authTimeoutLabelRes(timeout: SandboxAuthTimeout): Int = when (timeout) {
    SandboxAuthTimeout.IMMEDIATE -> R.string.admin_policy_auth_timeout_immediate
    SandboxAuthTimeout.ONE_MINUTE -> R.string.admin_policy_auth_timeout_1m
    SandboxAuthTimeout.FIVE_MINUTES -> R.string.admin_policy_auth_timeout_5m
    SandboxAuthTimeout.FIFTEEN_MINUTES -> R.string.admin_policy_auth_timeout_15m
    SandboxAuthTimeout.SESSION -> R.string.admin_policy_auth_timeout_session
}

private fun outboundModeLabelRes(mode: OutboundContainmentMode): Int = when (mode) {
    OutboundContainmentMode.ALLOW_ALL -> R.string.admin_policy_outbound_allow_all
    OutboundContainmentMode.ROUTE_TO_INCOGNITO -> R.string.admin_policy_outbound_incognito
    OutboundContainmentMode.ROUTE_EXTERNAL_BROWSER -> R.string.admin_policy_outbound_external
    OutboundContainmentMode.BLOCK -> R.string.admin_policy_outbound_block
}
