package com.galaane.litebox.feature.browser.ui

import android.net.http.SslError
import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedSecureTextField
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.galaane.litebox.core.model.CoreWebViewSettings
import com.galaane.litebox.core.model.DomainUserAgentRuleValidator
import com.galaane.litebox.core.model.PermissionCategory
import com.galaane.litebox.core.model.Sandbox
import com.galaane.litebox.core.model.SandboxId
import com.galaane.litebox.core.model.SandboxPolicyValidator
import com.galaane.litebox.core.model.UserAgentCategoryFilter
import com.galaane.litebox.core.model.UserAgentPresetClassifier
import com.galaane.litebox.core.ui.LocalInWindowModalBackEnabled
import com.galaane.litebox.core.ui.components.AnimatedInWindowModalHost
import com.galaane.litebox.core.ui.components.LiteBoxInsetDivider
import com.galaane.litebox.core.ui.components.LiteBoxModalFrame
import com.galaane.litebox.core.ui.motion.LiteBoxMotion
import com.galaane.litebox.core.ui.sandbox.SandboxBadge
import com.galaane.litebox.core.ui.sandbox.SandboxPickerSheet
import com.galaane.litebox.core.ui.theme.liteBoxColors
import com.galaane.litebox.core.webview.DownloadScheme
import com.galaane.litebox.core.webview.ExternalIntentSanitizer
import com.galaane.litebox.core.webview.WebHitTestKind
import com.galaane.litebox.feature.browser.BrowserDialogState
import com.galaane.litebox.feature.browser.BrowserEvent
import com.galaane.litebox.feature.browser.R
import com.galaane.litebox.feature.browser.settings.ui.UserAgentBuiltInProfilesCard
import com.galaane.litebox.feature.browser.settings.ui.UserAgentFilterBar
import com.galaane.litebox.feature.browser.settings.ui.UserAgentNoMatchesState
import com.galaane.litebox.feature.browser.settings.ui.UserAgentPresetRow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import com.galaane.litebox.core.ui.R as CoreUiR

/** Pure formatting and bounded-TTL policy helpers for TLS certificate warning modals. */
object SslWarningFormatter {
    const val UNAVAILABLE_FINGERPRINT: String = "Unavailable"

    /** Finite TLS override durations referenced directly from [BrowserDialogState.SslWarning.ALLOWED_TTL_SECONDS]. */
    val ALLOWED_TTL_SECONDS: List<Long> = BrowserDialogState.SslWarning.ALLOWED_TTL_SECONDS

    /** Maps an Android `SslError` primary error integer (`0..5`) or unknown code to a distinct reason key. */
    fun primaryErrorTitleKey(primaryError: Int): String = when (primaryError) {
        SslError.SSL_NOTYETVALID -> KEY_NOT_YET_VALID
        SslError.SSL_EXPIRED -> KEY_EXPIRED
        SslError.SSL_IDMISMATCH -> KEY_ID_MISMATCH
        SslError.SSL_UNTRUSTED -> KEY_UNTRUSTED
        SslError.SSL_DATE_INVALID -> KEY_DATE_INVALID
        SslError.SSL_INVALID -> KEY_INVALID
        else -> KEY_UNKNOWN
    }

    /** Formats a 64-character SHA-256 hex digest as colon-separated uppercase pairs, or [UNAVAILABLE_FINGERPRINT]. */
    fun formatSpkiFingerprint(hex: String?): String {
        val normalized = hex?.trim()?.uppercase(Locale.ROOT) ?: return UNAVAILABLE_FINGERPRINT
        if (normalized.length != 64 || !normalized.all { it in '0'..'9' || it in 'A'..'F' }) {
            return UNAVAILABLE_FINGERPRINT
        }
        return normalized.chunked(2).joinToString(":")
    }

    internal const val KEY_NOT_YET_VALID: String = "ssl_not_yet_valid"
    internal const val KEY_EXPIRED: String = "ssl_expired"
    internal const val KEY_ID_MISMATCH: String = "ssl_id_mismatch"
    internal const val KEY_UNTRUSTED: String = "ssl_untrusted"
    internal const val KEY_DATE_INVALID: String = "ssl_date_invalid"
    internal const val KEY_INVALID: String = "ssl_invalid"
    internal const val KEY_UNKNOWN: String = "ssl_unknown"
}

/**
 * Renders all 13 [BrowserDialogState] modals and sheets strictly as animated in-window Compose overlays
 * (zero Android `Dialog` windows), delegating hardware Back presses via [onBackPressed] so Tier #8
 * double-tap exit works seamlessly and releasing Back immediately when dismissing or locked.
 */
@Composable
fun BrowserDialogHost(
    dialog: BrowserDialogState?,
    onEvent: (BrowserEvent) -> Unit,
    onBackPressed: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // SandboxPickerSheet registers its own BackHandler; all other dialogs route Back through the 8-tier evaluator.
    // Strictly tie enabled to the live dialog (never the exit snapshot) and host lock-shield policy.
    BackHandler(
        enabled = dialog != null &&
            dialog !is BrowserDialogState.SandboxPicker &&
            LocalInWindowModalBackEnabled.current,
    ) {
        onBackPressed()
    }

    AnimatedInWindowModalHost(
        modal = dialog,
        modifier = modifier,
    ) { activeDialog, isLive ->
        when (activeDialog) {
            is BrowserDialogState.HttpAuth -> HttpAuthModal(activeDialog, onEvent)
            is BrowserDialogState.SslWarning -> SslWarningModal(activeDialog, onEvent)
            is BrowserDialogState.SitePermission -> SitePermissionModal(activeDialog, onEvent)
            is BrowserDialogState.DownloadConfirm -> DownloadConfirmModal(activeDialog, onEvent)
            is BrowserDialogState.IncognitoDownloadReady -> IncognitoDownloadReadyModal(activeDialog, onEvent)
            is BrowserDialogState.WebContextMenu -> WebContextMenuModal(activeDialog, onEvent)
            is BrowserDialogState.SandboxPicker -> SandboxPickerSheet(
                selectedSandboxId = activeDialog.currentSandboxId,
                sandboxLabels = activeDialog.customLabels,
                disabledSandboxes = activeDialog.disabledSandboxes,
                customProfiles = activeDialog.customProfiles,
                supportsMultiProfile = activeDialog.supportsMultiProfile,
                onSelectSandboxId = { onEvent(BrowserEvent.SelectSandboxId(it)) },
                onDismiss = { onEvent(BrowserEvent.DismissDialog) },
                backHandlerEnabled = isLive,
            )
            is BrowserDialogState.ContainSitePrompt -> ContainSiteModal(activeDialog, onEvent)
            is BrowserDialogState.ExitConfirm -> ExitConfirmModal(activeDialog, onEvent)
            is BrowserDialogState.SearchEndpoint -> SearchEndpointModal(activeDialog, onEvent)
            is BrowserDialogState.AddBookmark -> AddBookmarkModal(activeDialog, onEvent)
            is BrowserDialogState.InstallUserScript -> InstallUserScriptModal(activeDialog, onEvent)
            is BrowserDialogState.UserAgentPicker -> UserAgentPickerModal(activeDialog, onEvent)
        }
    }
}

@Composable
private fun HttpAuthModal(
    dialog: BrowserDialogState.HttpAuth,
    onEvent: (BrowserEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    var username by remember(dialog.requestId) { mutableStateOf("") }
    val passwordState = remember(dialog.requestId) { TextFieldState() }
    val focusManager = LocalFocusManager.current
    val canSubmit = username.isNotBlank() || passwordState.text.isNotBlank()
    val dismissAction = { onEvent(BrowserEvent.CancelHttpAuth(dialog.requestId)) }

    InWindowModalContainer(
        title = stringResource(R.string.http_auth_title),
        onDismiss = dismissAction,
        modifier = modifier,
        actions = {
            TextButton(
                onClick = dismissAction,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(text = stringResource(CoreUiR.string.cancel))
            }
            Button(
                onClick = { onEvent(BrowserEvent.SubmitHttpAuth(dialog.requestId, username, passwordState.text.toString())) },
                enabled = canSubmit,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(text = stringResource(R.string.dialog_sign_in))
            }
        },
    ) {
        Text(
            text = stringResource(R.string.http_auth_subtitle, dialog.host, dialog.realm),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedTextField(
            value = username,
            onValueChange = { username = it },
            label = { Text(text = stringResource(R.string.http_auth_username)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
            keyboardActions = KeyboardActions(
                onNext = { focusManager.moveFocus(FocusDirection.Down) },
            ),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedSecureTextField(
            state = passwordState,
            label = { Text(text = stringResource(R.string.http_auth_password)) },
            textObfuscationMode = TextObfuscationMode.Hidden,
            keyboardOptions = KeyboardOptions(
                keyboardType = KeyboardType.Password,
                imeAction = ImeAction.Done,
            ),
            onKeyboardAction = {
                if (canSubmit) {
                    onEvent(BrowserEvent.SubmitHttpAuth(dialog.requestId, username, passwordState.text.toString()))
                }
            },
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun SslWarningModal(
    dialog: BrowserDialogState.SslWarning,
    onEvent: (BrowserEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val canRemember = dialog.canRememberOverride && !dialog.info.spkiSha256Hex.isNullOrBlank()
    var selectedTtlSeconds by remember(dialog.requestId) {
        mutableLongStateOf(BrowserDialogState.SslWarning.DEFAULT_TTL_SECONDS)
    }
    var durationExpanded by remember(dialog.requestId) { mutableStateOf(false) }

    val primaryReasonText = stringResource(sslErrorReasonRes(dialog.info.primaryError))
    val unavailableLabel = stringResource(R.string.ssl_warning_unavailable)
    val issuedTo = dialog.info.issuedToCn?.takeIf { it.isNotBlank() } ?: unavailableLabel
    val issuedBy = dialog.info.issuedByCn?.takeIf { it.isNotBlank() } ?: unavailableLabel
    val formattedFingerprint = remember(dialog.info.spkiSha256Hex) {
        SslWarningFormatter.formatSpkiFingerprint(dialog.info.spkiSha256Hex)
    }
    val fingerprintText = if (formattedFingerprint == SslWarningFormatter.UNAVAILABLE_FINGERPRINT) {
        unavailableLabel
    } else {
        formattedFingerprint
    }
    val validityRange = remember(dialog.info.validNotBeforeMs, dialog.info.validNotAfterMs) {
        formatValidityWindow(dialog.info.validNotBeforeMs, dialog.info.validNotAfterMs)
    }
    val dismissAction = { onEvent(BrowserEvent.CancelSslWarning(dialog.requestId)) }

    InWindowModalContainer(
        title = stringResource(R.string.ssl_warning_title),
        onDismiss = dismissAction,
        modifier = modifier,
        actions = {
            Button(
                onClick = dismissAction,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(text = stringResource(R.string.ssl_warning_cancel_go_back))
            }
            OutlinedButton(
                onClick = { onEvent(BrowserEvent.SubmitSslDecision(dialog.requestId, remember = false)) },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(text = stringResource(R.string.ssl_warning_proceed_once))
            }
            if (canRemember) {
                FilledTonalButton(
                    onClick = {
                        onEvent(
                            BrowserEvent.SubmitSslDecision(
                                requestId = dialog.requestId,
                                remember = true,
                                ttlSeconds = selectedTtlSeconds,
                            ),
                        )
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(text = stringResource(R.string.ssl_warning_proceed_remember))
                }
            }
        },
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                painter = painterResource(CoreUiR.drawable.ic_litebox_warning),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.error,
                modifier = Modifier.size(22.dp),
            )
            Text(
                text = primaryReasonText,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.error,
            )
        }

        Text(
            text = stringResource(
                R.string.ssl_warning_description,
                dialog.info.host.ifBlank { dialog.info.failingUrl },
            ),
            style = MaterialTheme.typography.bodyMedium,
        )

        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(14.dp),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            border = BorderStroke(0.75.dp, MaterialTheme.liteBoxColors.frostedBorder),
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(12.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Text(
                    text = stringResource(R.string.ssl_warning_issued_to, issuedTo),
                    style = MaterialTheme.typography.bodySmall,
                )
                Text(
                    text = stringResource(R.string.ssl_warning_issued_by, issuedBy),
                    style = MaterialTheme.typography.bodySmall,
                )
                if (validityRange != null) {
                    Text(
                        text = stringResource(
                            R.string.ssl_warning_valid_dates,
                            validityRange.first ?: unavailableLabel,
                            validityRange.second ?: unavailableLabel,
                        ),
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                Text(
                    text = stringResource(R.string.ssl_warning_fingerprint, fingerprintText),
                    style = MaterialTheme.typography.bodySmall,
                    fontFamily = FontFamily.Monospace,
                )
            }
        }

        if (canRemember) {
            val selectedLabel = stringResource(ttlLabelRes(selectedTtlSeconds))
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .clickable { durationExpanded = !durationExpanded },
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    border = BorderStroke(0.75.dp, MaterialTheme.liteBoxColors.frostedBorder),
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = stringResource(R.string.ssl_warning_duration),
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.weight(1f),
                        )
                        Text(
                            text = selectedLabel,
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.primary,
                        )
                        Spacer(modifier = Modifier.width(6.dp))
                        Icon(
                            painter = painterResource(
                                if (durationExpanded) {
                                    CoreUiR.drawable.ic_litebox_chevron_up
                                } else {
                                    CoreUiR.drawable.ic_litebox_chevron_down
                                },
                            ),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                    }
                }

                if (durationExpanded) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectableGroup(),
                        verticalArrangement = Arrangement.spacedBy(4.dp),
                    ) {
                        for (ttl in SslWarningFormatter.ALLOWED_TTL_SECONDS) {
                            val isSelected = ttl == selectedTtlSeconds
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(min = 48.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .selectable(
                                        selected = isSelected,
                                        role = Role.RadioButton,
                                        onClick = {
                                            selectedTtlSeconds = ttl
                                            durationExpanded = false
                                        },
                                    )
                                    .semantics { selected = isSelected }
                                    .padding(horizontal = 10.dp, vertical = 6.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                RadioButton(
                                    selected = isSelected,
                                    onClick = null,
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = stringResource(ttlLabelRes(ttl)),
                                    style = MaterialTheme.typography.bodyMedium,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SitePermissionModal(
    dialog: BrowserDialogState.SitePermission,
    onEvent: (BrowserEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    var rememberDecision by remember(dialog.requestId) { mutableStateOf(false) }
    val categoryLabel = stringResource(permissionCategoryRes(dialog.category))
    val effectiveRemember = rememberDecision && dialog.canRememberForLiteApp
    val scrimDismissAction = {
        onEvent(
            BrowserEvent.RespondSitePermission(
                requestId = dialog.requestId,
                granted = false,
                remember = false,
            ),
        )
    }
    val denyAction = {
        onEvent(
            BrowserEvent.RespondSitePermission(
                requestId = dialog.requestId,
                granted = false,
                remember = effectiveRemember,
            ),
        )
    }

    InWindowModalContainer(
        title = stringResource(R.string.permission_title),
        onDismiss = scrimDismissAction,
        modifier = modifier,
        actions = {
            OutlinedButton(
                onClick = denyAction,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(text = stringResource(R.string.dialog_deny))
            }
            Button(
                onClick = {
                    onEvent(
                        BrowserEvent.RespondSitePermission(
                            requestId = dialog.requestId,
                            granted = true,
                            remember = effectiveRemember,
                        ),
                    )
                },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(text = stringResource(R.string.dialog_allow))
            }
        },
    ) {
        Text(
            text = stringResource(R.string.permission_message, dialog.originOrLabel, categoryLabel),
            style = MaterialTheme.typography.bodyMedium,
        )
        if (dialog.canRememberForLiteApp) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 48.dp)
                    .clip(RoundedCornerShape(10.dp))
                    .toggleable(
                        value = rememberDecision,
                        role = Role.Checkbox,
                        onValueChange = { rememberDecision = it },
                    )
                    .padding(horizontal = 4.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Checkbox(
                    checked = rememberDecision,
                    onCheckedChange = null,
                )
                Spacer(modifier = Modifier.width(8.dp))
                Text(
                    text = stringResource(R.string.permission_remember),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

@Composable
private fun DownloadConfirmModal(
    dialog: BrowserDialogState.DownloadConfirm,
    onEvent: (BrowserEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    var filename by remember(dialog.requestId) { mutableStateOf(dialog.request.suggestedFilename) }
    var mimeType by remember(dialog.requestId) { mutableStateOf(dialog.request.mimeType) }
    var showValidationError by remember(dialog.requestId) { mutableStateOf(false) }

    val isHttp = dialog.request.scheme == DownloadScheme.HTTP ||
        dialog.request.scheme == DownloadScheme.HTTPS
    val dismissAction = { onEvent(BrowserEvent.CancelDownload(dialog.requestId)) }
    val submitDownload = {
        val trimmedName = filename.trim()
        val trimmedMime = mimeType.trim()
        if (trimmedName.isEmpty() || trimmedMime.isEmpty()) {
            showValidationError = true
        } else {
            onEvent(BrowserEvent.ConfirmDownload(dialog.requestId, trimmedName, trimmedMime))
        }
    }

    InWindowModalContainer(
        title = stringResource(R.string.download_confirm_title),
        onDismiss = dismissAction,
        modifier = modifier,
        actions = {
            TextButton(
                onClick = dismissAction,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(text = stringResource(CoreUiR.string.cancel))
            }
            if (isHttp) {
                OutlinedButton(
                    onClick = {
                        onEvent(
                            BrowserEvent.OpenDownloadInExternalBrowser(
                                requestId = dialog.requestId,
                                url = dialog.request.url,
                            ),
                        )
                    },
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Text(text = stringResource(R.string.download_open_external))
                }
            }
            Button(
                onClick = submitDownload,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(text = stringResource(R.string.dialog_download))
            }
        },
    ) {
        if (dialog.request.isEphemeralIncognito) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            ) {
                Text(
                    text = stringResource(R.string.download_ephemeral_incognito_note),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }
        Text(
            text = dialog.request.url,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        OutlinedTextField(
            value = filename,
            onValueChange = {
                filename = it
                if (showValidationError) showValidationError = false
            },
            label = { Text(text = stringResource(R.string.download_filename)) },
            isError = showValidationError && filename.isBlank(),
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = mimeType,
            onValueChange = {
                mimeType = it
                if (showValidationError) showValidationError = false
            },
            label = { Text(text = stringResource(R.string.download_mime_type)) },
            isError = showValidationError && mimeType.isBlank(),
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        if (showValidationError && (filename.isBlank() || mimeType.isBlank())) {
            Text(
                text = stringResource(R.string.download_validation_error),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

@Composable
private fun IncognitoDownloadReadyModal(
    dialog: BrowserDialogState.IncognitoDownloadReady,
    onEvent: (BrowserEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val dismissAction = { onEvent(BrowserEvent.DismissDialog) }
    val displayName = dialog.filename.ifBlank { stringResource(R.string.incognito_download_unnamed_file) }
    val displayMime = dialog.mimeType.ifBlank { "*/*" }

    InWindowModalContainer(
        title = stringResource(R.string.incognito_download_ready_title),
        onDismiss = dismissAction,
        modifier = modifier,
        actions = {
            TextButton(
                onClick = dismissAction,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(text = stringResource(CoreUiR.string.close))
            }
            OutlinedButton(
                onClick = {
                    onEvent(
                        BrowserEvent.ShareIncognitoDownload(
                            contentUriString = dialog.contentUriString,
                            mimeType = dialog.mimeType,
                            filename = dialog.filename,
                        ),
                    )
                },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(text = stringResource(R.string.incognito_download_share))
            }
            Button(
                onClick = {
                    onEvent(
                        BrowserEvent.OpenIncognitoDownload(
                            contentUriString = dialog.contentUriString,
                            mimeType = dialog.mimeType,
                        ),
                    )
                },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(text = stringResource(R.string.incognito_download_open))
            }
        },
    ) {
        Text(
            text = displayName,
            style = MaterialTheme.typography.titleSmall,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = stringResource(R.string.incognito_download_ready_mime_type, displayMime),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(12.dp),
            color = MaterialTheme.colorScheme.secondaryContainer,
            contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
        ) {
            Text(
                text = stringResource(R.string.incognito_download_ready_cleanup_note),
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.padding(12.dp),
            )
        }
    }
}

@Composable
private fun WebContextMenuModal(
    dialog: BrowserDialogState.WebContextMenu,
    onEvent: (BrowserEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val titleRes = when (dialog.target.kind) {
        WebHitTestKind.IMAGE -> R.string.context_menu_image_title
        WebHitTestKind.LINK -> R.string.context_menu_link_title
    }
    val dismissAction = { onEvent(BrowserEvent.DismissDialog) }

    InWindowModalContainer(
        title = stringResource(titleRes),
        onDismiss = dismissAction,
        modifier = modifier,
        actions = {
            TextButton(
                onClick = dismissAction,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(text = stringResource(CoreUiR.string.cancel))
            }
        },
    ) {
        Text(
            text = dialog.target.url,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
        LiteBoxInsetDivider(hasLeadingIcon = false)
        if (dialog.canOpenInApp) {
            ContextMenuActionRow(
                label = stringResource(R.string.context_menu_open_in_app),
                onClick = { onEvent(BrowserEvent.ContextMenuOpenInApp(dialog.target.url)) },
            )
        }
        if (dialog.canOpenExternalOrReaderOrShare) {
            ContextMenuActionRow(
                label = stringResource(R.string.context_menu_open_in_browser),
                onClick = { onEvent(BrowserEvent.ContextMenuOpenInBrowser(dialog.target.url)) },
            )
            ContextMenuActionRow(
                label = stringResource(R.string.context_menu_reader_mode),
                onClick = { onEvent(BrowserEvent.ContextMenuOpenReader(dialog.target.url)) },
            )
            ContextMenuActionRow(
                label = stringResource(R.string.context_menu_share),
                onClick = { onEvent(BrowserEvent.ContextMenuShareUrl(dialog.target.url)) },
            )
        }
        if (dialog.canSaveImage) {
            ContextMenuActionRow(
                label = stringResource(R.string.context_menu_save_image),
                onClick = { onEvent(BrowserEvent.ContextMenuSaveImage(dialog.target.url)) },
            )
        }
        ContextMenuActionRow(
            label = stringResource(R.string.context_menu_copy_url),
            onClick = { onEvent(BrowserEvent.ContextMenuCopyUrl(dialog.target.url)) },
        )
    }
}

@Composable
private fun ContextMenuActionRow(
    label: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(RoundedCornerShape(10.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodyLarge,
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun ExitConfirmModal(
    dialog: BrowserDialogState.ExitConfirm,
    onEvent: (BrowserEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val appLabel = dialog.liteAppName.trim().ifEmpty {
        stringResource(R.string.browser_default_lite_app)
    }
    val stayAction = { onEvent(BrowserEvent.DismissDialog) }

    InWindowModalContainer(
        title = stringResource(R.string.exit_confirm_title, appLabel),
        onDismiss = stayAction,
        modifier = modifier,
        actions = {
            OutlinedButton(
                onClick = stayAction,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(text = stringResource(R.string.dialog_stay))
            }
            Button(
                onClick = { onEvent(BrowserEvent.ConfirmExitTask) },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(text = stringResource(R.string.dialog_exit))
            }
        },
    ) {
        Text(
            text = stringResource(R.string.exit_confirm_message),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun SearchEndpointModal(
    dialog: BrowserDialogState.SearchEndpoint,
    onEvent: (BrowserEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    var query by remember(dialog.endpointName, dialog.templateUrl) { mutableStateOf("") }
    val dismissAction = { onEvent(BrowserEvent.DismissDialog) }
    val canSearch = query.isNotBlank()

    InWindowModalContainer(
        title = stringResource(
            R.string.search_dialog_title,
            dialog.endpointName.ifBlank { stringResource(R.string.action_search) },
        ),
        onDismiss = dismissAction,
        modifier = modifier,
        actions = {
            TextButton(
                onClick = dismissAction,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(text = stringResource(CoreUiR.string.cancel))
            }
            Button(
                onClick = { onEvent(BrowserEvent.SubmitSearchQuery(query)) },
                enabled = canSearch,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(text = stringResource(R.string.action_search))
            }
        },
    ) {
        OutlinedTextField(
            value = query,
            onValueChange = { query = it },
            label = { Text(text = stringResource(R.string.search_query_hint)) },
            singleLine = true,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
            keyboardActions = KeyboardActions(
                onSearch = {
                    if (canSearch) {
                        onEvent(BrowserEvent.SubmitSearchQuery(query))
                    }
                },
            ),
            modifier = Modifier.fillMaxWidth(),
        )
    }
}

@Composable
private fun AddBookmarkModal(
    dialog: BrowserDialogState.AddBookmark,
    onEvent: (BrowserEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    var title by remember(dialog) { mutableStateOf(dialog.defaultTitle) }
    var url by remember(dialog) { mutableStateOf(dialog.url) }
    var showValidationError by remember(dialog) { mutableStateOf(false) }

    val dismissAction = { onEvent(BrowserEvent.DismissDialog) }
    val isUrlValid = ExternalIntentSanitizer.isAllowedHttpRedirectFallback(url.trim())
    val submitBookmark = {
        val trimmedTitle = title.trim()
        val trimmedUrl = url.trim()
        if (trimmedTitle.isEmpty() || !ExternalIntentSanitizer.isAllowedHttpRedirectFallback(trimmedUrl)) {
            showValidationError = true
        } else {
            onEvent(BrowserEvent.ConfirmAddBookmark(trimmedTitle, trimmedUrl))
        }
    }

    InWindowModalContainer(
        title = stringResource(R.string.add_bookmark_title),
        onDismiss = dismissAction,
        modifier = modifier,
        actions = {
            TextButton(
                onClick = dismissAction,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(text = stringResource(CoreUiR.string.cancel))
            }
            Button(
                onClick = submitBookmark,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(text = stringResource(R.string.dialog_save))
            }
        },
    ) {
        OutlinedTextField(
            value = title,
            onValueChange = {
                title = it
                if (showValidationError) showValidationError = false
            },
            label = { Text(text = stringResource(R.string.bookmark_title_label)) },
            isError = showValidationError && title.isBlank(),
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = url,
            onValueChange = {
                url = it
                if (showValidationError) showValidationError = false
            },
            label = { Text(text = stringResource(R.string.bookmark_url_label)) },
            isError = showValidationError && !isUrlValid,
            singleLine = true,
            modifier = Modifier.fillMaxWidth(),
        )
        if (showValidationError && (title.isBlank() || !isUrlValid)) {
            Text(
                text = stringResource(R.string.bookmark_validation_error),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }
    }
}

@Composable
private fun InstallUserScriptModal(
    dialog: BrowserDialogState.InstallUserScript,
    onEvent: (BrowserEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val dismissAction = { onEvent(BrowserEvent.DismissDialog) }

    InWindowModalContainer(
        title = stringResource(R.string.install_userscript_title),
        onDismiss = dismissAction,
        modifier = modifier,
        actions = {
            TextButton(
                onClick = dismissAction,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(text = stringResource(CoreUiR.string.cancel))
            }
            Button(
                onClick = { onEvent(BrowserEvent.ConfirmInstallUserScript(dialog.url)) },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(text = stringResource(R.string.dialog_install))
            }
        },
    ) {
        Text(
            text = stringResource(R.string.install_userscript_message, dialog.url),
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}

@Composable
private fun UserAgentPickerModal(
    dialog: BrowserDialogState.UserAgentPicker,
    onEvent: (BrowserEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val activeUa = dialog.selectedUserAgent
    val isMobileBase = activeUa.isBlank() || activeUa == CoreWebViewSettings.USER_AGENT_MOBILE
    val isMobileSelected = isMobileBase && !dialog.desktopMode
    val isDesktopSelected = activeUa == CoreWebViewSettings.USER_AGENT_DESKTOP ||
        (isMobileBase && dialog.desktopMode)
    val filteredPresets = remember(dialog.presets, dialog.selectedCategory, dialog.searchQuery) {
        UserAgentPresetClassifier.filterPresets(
            presets = dialog.presets,
            category = dialog.selectedCategory,
            query = dialog.searchQuery,
        )
    }
    val dismissAction = { onEvent(BrowserEvent.DismissDialog) }

    InWindowModalContainer(
        title = stringResource(R.string.quick_user_agent_picker_title),
        onDismiss = dismissAction,
        modifier = modifier,
        actions = {
            TextButton(
                onClick = dismissAction,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(text = stringResource(CoreUiR.string.close))
            }
        },
    ) {
        if (dialog.desktopMode && !isMobileBase && activeUa != CoreWebViewSettings.USER_AGENT_DESKTOP) {
            Text(
                text = stringResource(R.string.settings_ua_desktop_override_note),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.secondary,
            )
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            UserAgentBuiltInProfilesCard(
                isMobileSelected = isMobileSelected,
                isDesktopSelected = isDesktopSelected,
                onSelectMobile = {
                    onEvent(BrowserEvent.SelectQuickUserAgent(CoreWebViewSettings.USER_AGENT_MOBILE))
                },
                onSelectDesktop = {
                    onEvent(BrowserEvent.SelectQuickUserAgent(CoreWebViewSettings.USER_AGENT_DESKTOP))
                },
            )

            LiteBoxInsetDivider(hasLeadingIcon = false)

            UserAgentFilterBar(
                query = dialog.searchQuery,
                selectedCategory = dialog.selectedCategory,
                onQueryChange = { onEvent(BrowserEvent.UpdateQuickUserAgentSearch(it)) },
                onCategorySelect = { onEvent(BrowserEvent.SelectQuickUserAgentCategory(it)) },
            )

            when {
                dialog.presets.isEmpty() -> {
                    Text(
                        text = stringResource(R.string.settings_ua_presets_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                filteredPresets.isEmpty() -> {
                    UserAgentNoMatchesState(
                        hasActiveFilter = dialog.searchQuery.isNotBlank() ||
                            dialog.selectedCategory != UserAgentCategoryFilter.ALL,
                        onClearFilters = {
                            onEvent(BrowserEvent.UpdateQuickUserAgentSearch(""))
                            onEvent(BrowserEvent.SelectQuickUserAgentCategory(UserAgentCategoryFilter.ALL))
                        },
                    )
                }
                else -> {
                    for (preset in filteredPresets) {
                        UserAgentPresetRow(
                            preset = preset,
                            isSelected = activeUa == preset.userAgent,
                            onSelect = { onEvent(BrowserEvent.SelectQuickUserAgent(preset.userAgent)) },
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ContainSiteModal(
    dialog: BrowserDialogState.ContainSitePrompt,
    onEvent: (BrowserEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val defaultTarget = remember(dialog.currentSandboxId) {
        if (SandboxPolicyValidator.isAllowedDomainRuleTarget(dialog.currentSandboxId)) {
            dialog.currentSandboxId
        } else {
            SandboxId.BuiltIn(Sandbox.RED)
        }
    }
    var hostPattern by remember(dialog) { mutableStateOf(dialog.hostPattern) }
    var selectedTarget by remember(dialog) { mutableStateOf(defaultTarget) }
    var showValidationError by remember(dialog) { mutableStateOf(false) }

    val dismissAction = { onEvent(BrowserEvent.DismissDialog) }
    val isHostValid = DomainUserAgentRuleValidator.normalizeAndValidateHostPattern(hostPattern).isSuccess
    val canSubmit = isHostValid &&
        SandboxPolicyValidator.isAllowedDomainRuleTarget(selectedTarget) &&
        (selectedTarget !is SandboxId.CustomProfile || dialog.supportsMultiProfile)

    val builtInTargets = remember(dialog.disabledSandboxes, dialog.currentSandboxId) {
        Sandbox.entries.filter { sandbox ->
            sandbox != Sandbox.DEFAULT && (
                sandbox.colorName == null ||
                    sandbox !in dialog.disabledSandboxes ||
                    SandboxId.BuiltIn(sandbox) == dialog.currentSandboxId
                )
        }
    }
    val customTargets = remember(dialog.customProfiles, dialog.currentSandboxId) {
        dialog.customProfiles.filter { profile ->
            profile.enabled || SandboxId.CustomProfile(profile.profileId) == dialog.currentSandboxId
        }
    }

    val submit = {
        if (!canSubmit) {
            showValidationError = true
        } else {
            onEvent(
                BrowserEvent.ConfirmContainCurrentSite(
                    hostPattern = hostPattern,
                    targetSandboxId = selectedTarget,
                ),
            )
        }
    }

    InWindowModalContainer(
        title = stringResource(R.string.contain_site_title),
        onDismiss = dismissAction,
        modifier = modifier,
        actions = {
            TextButton(
                onClick = dismissAction,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(text = stringResource(CoreUiR.string.cancel))
            }
            Button(
                onClick = submit,
                enabled = canSubmit,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(text = stringResource(R.string.contain_site_confirm))
            }
        },
    ) {
        OutlinedTextField(
            value = hostPattern,
            onValueChange = {
                hostPattern = it
                if (showValidationError) showValidationError = false
            },
            label = { Text(text = stringResource(R.string.contain_site_host_label)) },
            isError = showValidationError && !isHostValid,
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, imeAction = ImeAction.Done),
            keyboardActions = KeyboardActions(onDone = { submit() }),
            modifier = Modifier.fillMaxWidth(),
        )

        val wildcard = dialog.wildcardPattern?.takeIf { it.isNotBlank() && it != dialog.hostPattern }
        if (wildcard != null) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                ContainPatternChip(
                    label = stringResource(R.string.contain_site_exact_chip, dialog.hostPattern),
                    selected = hostPattern.trim().equals(dialog.hostPattern, ignoreCase = true),
                    onClick = { hostPattern = dialog.hostPattern },
                )
                ContainPatternChip(
                    label = stringResource(R.string.contain_site_wildcard_chip, wildcard),
                    selected = hostPattern.trim().equals(wildcard, ignoreCase = true),
                    onClick = { hostPattern = wildcard },
                )
            }
        }

        if (showValidationError && !isHostValid) {
            Text(
                text = stringResource(R.string.contain_site_validation_error),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
            )
        }

        if (dialog.canContainLiteAppTogether) {
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp),
                color = MaterialTheme.colorScheme.secondaryContainer,
                contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
            ) {
                Text(
                    text = stringResource(R.string.contain_site_lite_app_together_note),
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.padding(12.dp),
                )
            }
        }

        Text(
            text = stringResource(R.string.contain_site_target_heading),
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.semantics { heading() },
        )

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            for (sandbox in builtInTargets) {
                val targetId = SandboxId.BuiltIn(sandbox)
                ContainTargetRow(
                    sandboxId = targetId,
                    customProfile = null,
                    customLabel = dialog.customLabels[sandbox],
                    selected = selectedTarget == targetId,
                    enabled = true,
                    onClick = { selectedTarget = targetId },
                )
            }

            if (customTargets.isNotEmpty()) {
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = stringResource(R.string.contain_site_custom_containers_heading),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                if (!dialog.supportsMultiProfile) {
                    Text(
                        text = stringResource(R.string.contain_site_multi_profile_unsupported),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                for (profile in customTargets) {
                    val targetId = SandboxId.CustomProfile(profile.profileId)
                    ContainTargetRow(
                        sandboxId = targetId,
                        customProfile = profile,
                        customLabel = null,
                        selected = selectedTarget == targetId,
                        enabled = dialog.supportsMultiProfile,
                        onClick = { selectedTarget = targetId },
                    )
                }
            }
        }
    }
}

@Composable
private fun ContainPatternChip(
    label: String,
    selected: Boolean,
    onClick: () -> Unit,
) {
    val shape = remember { RoundedCornerShape(10.dp) }
    val containerColor by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.secondaryContainer
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        animationSpec = tween(
            durationMillis = LiteBoxMotion.FastMs,
            easing = LiteBoxMotion.StandardEasing,
        ),
        label = "containPatternChipContainer",
    )
    val borderColor by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.liteBoxColors.frostedBorder
        },
        animationSpec = tween(
            durationMillis = LiteBoxMotion.FastMs,
            easing = LiteBoxMotion.StandardEasing,
        ),
        label = "containPatternChipBorder",
    )
    val contentColor by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.onSecondaryContainer
        } else {
            MaterialTheme.colorScheme.onSurface
        },
        animationSpec = tween(
            durationMillis = LiteBoxMotion.FastMs,
            easing = LiteBoxMotion.StandardEasing,
        ),
        label = "containPatternChipContent",
    )
    Surface(
        modifier = Modifier
            .heightIn(min = 48.dp)
            .clip(shape)
            .clickable(onClick = onClick),
        shape = shape,
        color = containerColor,
        contentColor = contentColor,
        border = BorderStroke(
            width = if (selected) 2.dp else 0.75.dp,
            color = borderColor,
        ),
    ) {
        Box(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
            )
        }
    }
}

@Composable
private fun ContainTargetRow(
    sandboxId: SandboxId,
    customProfile: com.galaane.litebox.core.model.CustomSandboxProfile?,
    customLabel: String?,
    selected: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
) {
    val shape = remember { RoundedCornerShape(14.dp) }
    val containerColor by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow
        },
        animationSpec = tween(
            durationMillis = LiteBoxMotion.FastMs,
            easing = LiteBoxMotion.StandardEasing,
        ),
        label = "containTargetContainer",
    )
    val borderColor by animateColorAsState(
        targetValue = if (selected) {
            MaterialTheme.colorScheme.primary
        } else {
            MaterialTheme.liteBoxColors.frostedBorder
        },
        animationSpec = tween(
            durationMillis = LiteBoxMotion.FastMs,
            easing = LiteBoxMotion.StandardEasing,
        ),
        label = "containTargetBorder",
    )
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 48.dp)
            .clip(shape)
            .selectable(
                selected = selected,
                enabled = enabled,
                role = Role.RadioButton,
                onClick = onClick,
            )
            .semantics { this.selected = selected },
        shape = shape,
        color = containerColor,
        border = BorderStroke(
            width = if (selected) 2.dp else 0.75.dp,
            color = borderColor,
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            RadioButton(
                selected = selected,
                onClick = null,
                enabled = enabled,
            )
            SandboxBadge(
                sandboxId = sandboxId,
                customProfile = customProfile,
                customLabel = customLabel,
            )
        }
    }
}

@Composable
private fun InWindowModalContainer(
    title: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    actions: @Composable () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    LiteBoxModalFrame(
        title = title,
        onDismiss = onDismiss,
        modifier = modifier,
        // BrowserDialogHost's outer BackHandler handles hardware Back via Tier-#8 onBackPressed.
        backHandlerEnabled = false,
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

private fun sslErrorReasonRes(primaryError: Int): Int = when (SslWarningFormatter.primaryErrorTitleKey(primaryError)) {
    SslWarningFormatter.KEY_NOT_YET_VALID -> R.string.ssl_error_not_yet_valid
    SslWarningFormatter.KEY_EXPIRED -> R.string.ssl_error_expired
    SslWarningFormatter.KEY_ID_MISMATCH -> R.string.ssl_error_id_mismatch
    SslWarningFormatter.KEY_UNTRUSTED -> R.string.ssl_error_untrusted
    SslWarningFormatter.KEY_DATE_INVALID -> R.string.ssl_error_date_invalid
    SslWarningFormatter.KEY_INVALID -> R.string.ssl_error_invalid
    else -> R.string.ssl_error_unknown
}

private fun ttlLabelRes(ttlSeconds: Long): Int = when (ttlSeconds) {
    900L -> R.string.ssl_ttl_15m
    1_800L -> R.string.ssl_ttl_30m
    3_600L -> R.string.ssl_ttl_1h
    10_800L -> R.string.ssl_ttl_3h
    21_600L -> R.string.ssl_ttl_6h
    86_400L -> R.string.ssl_ttl_1d
    604_800L -> R.string.ssl_ttl_7d
    else -> R.string.ssl_ttl_3h
}

private fun permissionCategoryRes(category: PermissionCategory): Int = when (category) {
    PermissionCategory.LOCATION -> R.string.permission_category_location
    PermissionCategory.FILES -> R.string.permission_category_files
    PermissionCategory.AUDIO_VIDEO -> R.string.permission_category_audio_video
}

private fun formatValidityWindow(notBeforeMs: Long?, notAfterMs: Long?): Pair<String?, String?>? {
    if (notBeforeMs == null && notAfterMs == null) return null
    val formatter = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply {
        timeZone = TimeZone.getTimeZone("UTC")
    }
    val start = notBeforeMs?.let { formatter.format(Date(it)) }
    val end = notAfterMs?.let { formatter.format(Date(it)) }
    return start to end
}
