package ai.id.vasperalabs.litebox.feature.admin.ui.modals

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import ai.id.vasperalabs.litebox.core.model.SandboxPalette
import ai.id.vasperalabs.litebox.core.model.SandboxReaperConfig
import ai.id.vasperalabs.litebox.core.prefs.PrefsKeys
import ai.id.vasperalabs.litebox.core.ui.blocker.AddBlockListModal
import ai.id.vasperalabs.litebox.core.ui.components.LiteBoxConfirmModal
import ai.id.vasperalabs.litebox.core.ui.components.LiteBoxInsetDivider
import ai.id.vasperalabs.litebox.core.ui.motion.LiteBoxMotion
import ai.id.vasperalabs.litebox.core.ui.sandbox.SandboxBadge
import ai.id.vasperalabs.litebox.core.ui.theme.ThemeColorPresets
import ai.id.vasperalabs.litebox.core.ui.theme.liteBoxColors
import ai.id.vasperalabs.litebox.core.ui.theme.toComposeColor
import ai.id.vasperalabs.litebox.feature.admin.R
import ai.id.vasperalabs.litebox.feature.admin.settings.GlobalSettingsEvent
import ai.id.vasperalabs.litebox.feature.admin.settings.GlobalSettingsModal
import ai.id.vasperalabs.litebox.feature.admin.settings.SEARCH_ENGINE_PRESETS
import ai.id.vasperalabs.litebox.feature.admin.ui.AdminModalFrame
import ai.id.vasperalabs.litebox.feature.admin.ui.AdminModalPolicy
import ai.id.vasperalabs.litebox.feature.admin.ui.AdminRadioOptionRow
import ai.id.vasperalabs.litebox.feature.admin.ui.formatIdleTimeoutMinutesLabel
import ai.id.vasperalabs.litebox.feature.admin.ui.formatMaxConcurrentProcessesLabel
import ai.id.vasperalabs.litebox.feature.admin.ui.syncFrequencyLabelRes
import ai.id.vasperalabs.litebox.core.ui.R as CoreUiR

@Composable
internal fun GlobalSettingsModalContent(
    modal: GlobalSettingsModal,
    onEvent: (GlobalSettingsEvent) -> Unit,
    backHandlerEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val dismiss = { onEvent(GlobalSettingsEvent.DismissModal) }
    val behavior = AdminModalPolicy.describeGlobalSettingsModal(modal)

    when (modal) {
        is GlobalSettingsModal.SearchEnginePicker -> {
            AdminModalFrame(
                title = stringResource(requireNotNull(behavior.titleRes)),
                onDismiss = dismiss,
                modifier = modifier,
                backHandlerEnabled = backHandlerEnabled,
                actions = {
                    TextButton(
                        onClick = dismiss,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(text = stringResource(R.string.admin_action_cancel))
                    }
                    Button(
                        onClick = { onEvent(GlobalSettingsEvent.SubmitCustomSearchUrl) },
                        enabled = behavior.primaryActionEnabled,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(text = stringResource(R.string.admin_modal_custom_search_apply))
                    }
                },
            ) {
                Column(modifier = Modifier.selectableGroup()) {
                    SEARCH_ENGINE_PRESETS.forEachIndexed { index, preset ->
                        if (index > 0) LiteBoxInsetDivider(hasLeadingIcon = true)
                        AdminRadioOptionRow(
                            title = preset.name,
                            subtitle = preset.queryUrlPrefix,
                            selected = modal.selectedOrCustomUrl == preset.queryUrlPrefix,
                            onClick = {
                                onEvent(GlobalSettingsEvent.SelectSearchEnginePreset(preset.queryUrlPrefix))
                            },
                        )
                    }
                }
                LiteBoxInsetDivider(hasLeadingIcon = false)
                OutlinedTextField(
                    value = modal.customDraft,
                    onValueChange = { onEvent(GlobalSettingsEvent.UpdateCustomSearchUrlDraft(it)) },
                    label = { Text(text = stringResource(R.string.admin_modal_custom_search_label)) },
                    placeholder = { Text(text = stringResource(R.string.admin_modal_custom_search_placeholder)) },
                    singleLine = true,
                    isError = modal.error != null,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = {
                            if (behavior.primaryActionEnabled) {
                                onEvent(GlobalSettingsEvent.SubmitCustomSearchUrl)
                            }
                        },
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                ModalErrorText(error = modal.error)
            }
        }

        is GlobalSettingsModal.SyncFrequencyPicker -> {
            AdminModalFrame(
                title = stringResource(requireNotNull(behavior.titleRes)),
                onDismiss = dismiss,
                modifier = modifier,
                backHandlerEnabled = backHandlerEnabled,
                actions = {
                    TextButton(
                        onClick = dismiss,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(text = stringResource(R.string.admin_action_cancel))
                    }
                },
            ) {
                Column(modifier = Modifier.selectableGroup()) {
                    PrefsKeys.VALID_SYNC_FREQUENCIES_SEC.forEachIndexed { index, frequencySec ->
                        if (index > 0) LiteBoxInsetDivider(hasLeadingIcon = true)
                        AdminRadioOptionRow(
                            title = stringResource(syncFrequencyLabelRes(frequencySec)),
                            selected = modal.selectedSec == frequencySec,
                            onClick = {
                                onEvent(GlobalSettingsEvent.SelectNotificationsSyncFrequency(frequencySec))
                            },
                        )
                    }
                }
            }
        }

        is GlobalSettingsModal.RenameSandbox -> {
            AdminSingleInputModal(
                title = stringResource(requireNotNull(behavior.titleRes)),
                label = stringResource(R.string.admin_modal_rename_sandbox_label),
                value = modal.draftLabel,
                error = modal.error,
                confirmLabel = stringResource(R.string.admin_action_save),
                onValueChange = { onEvent(GlobalSettingsEvent.UpdateRenameSandboxDraft(it)) },
                onConfirm = { onEvent(GlobalSettingsEvent.SubmitRenameSandbox) },
                onDismiss = dismiss,
                backHandlerEnabled = backHandlerEnabled,
                modifier = modifier,
                helperText = stringResource(R.string.admin_modal_rename_sandbox_hint),
                headerContent = {
                    SandboxBadge(sandbox = modal.sandbox, customLabel = null)
                },
            )
        }

        is GlobalSettingsModal.ConfirmClearSandbox -> {
            val message = if (behavior.usesPluralMessage) {
                pluralStringResource(
                    R.plurals.admin_modal_clear_sandbox_message_active,
                    modal.activeTaskCount,
                    modal.displayName,
                    modal.activeTaskCount,
                )
            } else {
                stringResource(R.string.admin_modal_clear_sandbox_message, modal.displayName)
            }
            LiteBoxConfirmModal(
                title = stringResource(requireNotNull(behavior.titleRes)),
                message = message,
                confirmLabel = stringResource(R.string.admin_sandboxes_clear_storage),
                onConfirm = { onEvent(GlobalSettingsEvent.ConfirmClearSandboxStorage(modal.sandbox)) },
                onDismiss = dismiss,
                modifier = modifier,
                cancelLabel = stringResource(R.string.admin_action_cancel),
                destructive = behavior.destructive,
                backHandlerEnabled = backHandlerEnabled,
            )
        }

        is GlobalSettingsModal.MaxSandboxProcessesPicker -> {
            AdminModalFrame(
                title = stringResource(requireNotNull(behavior.titleRes)),
                onDismiss = dismiss,
                modifier = modifier,
                backHandlerEnabled = backHandlerEnabled,
                actions = {
                    TextButton(
                        onClick = dismiss,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(text = stringResource(R.string.admin_action_cancel))
                    }
                },
            ) {
                Column(modifier = Modifier.selectableGroup()) {
                    SandboxReaperConfig.VALID_MAX_CONCURRENT_PROCESSES.forEachIndexed { index, limit ->
                        if (index > 0) LiteBoxInsetDivider(hasLeadingIcon = true)
                        AdminRadioOptionRow(
                            title = formatMaxConcurrentProcessesLabel(limit),
                            selected = modal.selectedLimit == limit,
                            onClick = {
                                onEvent(GlobalSettingsEvent.SelectMaxSandboxProcesses(limit))
                            },
                        )
                    }
                }
            }
        }

        is GlobalSettingsModal.SandboxIdleTimeoutPicker -> {
            AdminModalFrame(
                title = stringResource(requireNotNull(behavior.titleRes)),
                onDismiss = dismiss,
                modifier = modifier,
                backHandlerEnabled = backHandlerEnabled,
                actions = {
                    TextButton(
                        onClick = dismiss,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(text = stringResource(R.string.admin_action_cancel))
                    }
                },
            ) {
                Column(modifier = Modifier.selectableGroup()) {
                    SandboxReaperConfig.VALID_IDLE_TIMEOUT_MINUTES.forEachIndexed { index, minutes ->
                        if (index > 0) LiteBoxInsetDivider(hasLeadingIcon = true)
                        AdminRadioOptionRow(
                            title = formatIdleTimeoutMinutesLabel(minutes),
                            selected = modal.selectedMinutes == minutes,
                            onClick = {
                                onEvent(GlobalSettingsEvent.SelectSandboxIdleTimeout(minutes))
                            },
                        )
                    }
                }
            }
        }

        GlobalSettingsModal.ConfirmClearCache -> {
            LiteBoxConfirmModal(
                title = stringResource(requireNotNull(behavior.titleRes)),
                message = stringResource(R.string.admin_modal_clear_cache_message),
                confirmLabel = stringResource(R.string.admin_privacy_clear_cache),
                onConfirm = { onEvent(GlobalSettingsEvent.ConfirmClearCache) },
                onDismiss = dismiss,
                modifier = modifier,
                cancelLabel = stringResource(R.string.admin_action_cancel),
                destructive = behavior.destructive,
                backHandlerEnabled = backHandlerEnabled,
            )
        }

        is GlobalSettingsModal.ConfirmClearCookiesAndSiteData -> {
            val message = if (behavior.usesPluralMessage) {
                pluralStringResource(
                    R.plurals.admin_modal_clear_cookies_active_warning,
                    modal.activeColoredSandboxTasks,
                    modal.activeColoredSandboxTasks,
                )
            } else {
                stringResource(R.string.admin_modal_clear_cookies_message)
            }
            LiteBoxConfirmModal(
                title = stringResource(requireNotNull(behavior.titleRes)),
                message = message,
                confirmLabel = stringResource(R.string.admin_privacy_clear_cookies),
                onConfirm = { onEvent(GlobalSettingsEvent.ConfirmClearCookiesAndSiteData) },
                onDismiss = dismiss,
                modifier = modifier,
                cancelLabel = stringResource(R.string.admin_action_cancel),
                destructive = behavior.destructive,
                backHandlerEnabled = backHandlerEnabled,
            )
        }

        GlobalSettingsModal.ConfirmClearSslOverrides -> {
            LiteBoxConfirmModal(
                title = stringResource(requireNotNull(behavior.titleRes)),
                message = stringResource(R.string.admin_modal_clear_ssl_message),
                confirmLabel = stringResource(R.string.admin_privacy_clear_ssl),
                onConfirm = { onEvent(GlobalSettingsEvent.ConfirmClearSslOverrides) },
                onDismiss = dismiss,
                modifier = modifier,
                cancelLabel = stringResource(R.string.admin_action_cancel),
                destructive = behavior.destructive,
                backHandlerEnabled = backHandlerEnabled,
            )
        }

        is GlobalSettingsModal.AddBlockList -> {
            AddBlockListModal(
                name = modal.name,
                url = modal.url,
                validationError = modal.error,
                isSubmitting = behavior.isBusy,
                onNameChange = { onEvent(GlobalSettingsEvent.UpdateAddBlockListFields(it, modal.url)) },
                onUrlChange = { onEvent(GlobalSettingsEvent.UpdateAddBlockListFields(modal.name, it)) },
                onConfirm = { onEvent(GlobalSettingsEvent.SubmitAddBlockList) },
                onDismiss = dismiss,
                modifier = modifier,
                backHandlerEnabled = backHandlerEnabled,
            )
        }

        is GlobalSettingsModal.ConfirmDeleteBlockList -> {
            LiteBoxConfirmModal(
                title = stringResource(requireNotNull(behavior.titleRes)),
                message = stringResource(
                    R.string.admin_modal_delete_blocklist_message,
                    modal.blockList.name,
                    modal.blockList.sourceUrl,
                ),
                confirmLabel = stringResource(R.string.admin_action_delete),
                onConfirm = { onEvent(GlobalSettingsEvent.ConfirmDeleteBlockList(modal.blockList)) },
                onDismiss = dismiss,
                modifier = modifier,
                cancelLabel = stringResource(R.string.admin_action_cancel),
                destructive = behavior.destructive,
                backHandlerEnabled = backHandlerEnabled,
            )
        }

        is GlobalSettingsModal.CustomBlockerCatalogUrl -> {
            CustomCatalogUrlModal(
                title = stringResource(requireNotNull(behavior.titleRes)),
                label = stringResource(R.string.admin_modal_custom_blocker_label),
                placeholder = stringResource(R.string.admin_modal_custom_blocker_placeholder),
                draftUrl = modal.draftUrl,
                error = modal.error,
                isSubmitting = behavior.isBusy,
                onDraftChange = { onEvent(GlobalSettingsEvent.UpdateCustomBlockerCatalogDraft(it)) },
                onUseBundled = { onEvent(GlobalSettingsEvent.ResetCustomBlockerCatalogToBundled) },
                onSave = { onEvent(GlobalSettingsEvent.SubmitCustomBlockerCatalogUrl) },
                onDismiss = dismiss,
                backHandlerEnabled = backHandlerEnabled,
                modifier = modifier,
            )
        }

        GlobalSettingsModal.OpenSourceLicenses -> {
            OpenSourceLicensesModal(
                onDismiss = dismiss,
                backHandlerEnabled = backHandlerEnabled,
                modifier = modifier,
            )
        }

        is GlobalSettingsModal.CreateOrEditCustomProfile -> {
            CreateOrEditCustomProfileModalContent(
                modal = modal,
                onEvent = onEvent,
                onDismiss = dismiss,
                backHandlerEnabled = backHandlerEnabled,
                modifier = modifier,
            )
        }

        is GlobalSettingsModal.ConfirmDeleteCustomProfile -> {
            val message = buildString {
                append(
                    stringResource(
                        R.string.admin_modal_custom_profile_delete_message,
                        modal.profile.displayName,
                    ),
                )
                if (modal.assignedLiteAppCount > 0) {
                    append(' ')
                    append(
                        pluralStringResource(
                            R.plurals.admin_sandbox_delete_assigned_apps,
                            modal.assignedLiteAppCount,
                            modal.profile.displayName,
                            modal.assignedLiteAppCount,
                        ),
                    )
                }
                if (modal.activeTaskCount > 0) {
                    append(' ')
                    append(
                        pluralStringResource(
                            R.plurals.admin_sandbox_active_tasks_warning,
                            modal.activeTaskCount,
                            modal.activeTaskCount,
                        ),
                    )
                }
            }
            LiteBoxConfirmModal(
                title = stringResource(requireNotNull(behavior.titleRes)),
                message = message,
                confirmLabel = stringResource(R.string.admin_action_delete),
                onConfirm = { onEvent(GlobalSettingsEvent.ConfirmDeleteCustomProfile(modal.profile.profileId)) },
                onDismiss = dismiss,
                modifier = modifier,
                cancelLabel = stringResource(R.string.admin_action_cancel),
                destructive = behavior.destructive,
                backHandlerEnabled = backHandlerEnabled,
            )
        }

        is GlobalSettingsModal.ConfirmClearCustomProfile -> {
            val message = if (behavior.usesPluralMessage) {
                pluralStringResource(
                    R.plurals.admin_modal_clear_sandbox_message_active,
                    modal.activeTaskCount,
                    modal.profile.displayName,
                    modal.activeTaskCount,
                )
            } else {
                stringResource(R.string.admin_modal_clear_sandbox_message, modal.profile.displayName)
            }
            LiteBoxConfirmModal(
                title = stringResource(requireNotNull(behavior.titleRes)),
                message = message,
                confirmLabel = stringResource(R.string.admin_sandboxes_clear_storage),
                onConfirm = {
                    onEvent(GlobalSettingsEvent.ConfirmClearCustomProfileStorage(modal.profile.profileId))
                },
                onDismiss = dismiss,
                modifier = modifier,
                cancelLabel = stringResource(R.string.admin_action_cancel),
                destructive = behavior.destructive,
                backHandlerEnabled = backHandlerEnabled,
            )
        }
    }
}

@Composable
private fun OpenSourceLicensesModal(
    onDismiss: () -> Unit,
    backHandlerEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    AdminModalFrame(
        title = stringResource(R.string.admin_modal_licenses_title),
        onDismiss = onDismiss,
        modifier = modifier,
        backHandlerEnabled = backHandlerEnabled,
        actions = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(text = stringResource(R.string.admin_action_close))
            }
        },
    ) {
        Text(
            text = stringResource(R.string.admin_modal_licenses_intro),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OPEN_SOURCE_NOTICES.forEachIndexed { index, notice ->
            if (index > 0) LiteBoxInsetDivider(hasLeadingIcon = false)
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 4.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = notice.name,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Medium,
                )
                Text(
                    text = notice.license,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun CreateOrEditCustomProfileModalContent(
    modal: GlobalSettingsModal.CreateOrEditCustomProfile,
    onEvent: (GlobalSettingsEvent) -> Unit,
    onDismiss: () -> Unit,
    backHandlerEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val isCreate = modal.editingProfileId == null
    AdminModalFrame(
        title = stringResource(
            if (isCreate) {
                R.string.admin_modal_custom_profile_create_title
            } else {
                R.string.admin_modal_custom_profile_edit_title
            },
        ),
        onDismiss = onDismiss,
        modifier = modifier,
        backHandlerEnabled = backHandlerEnabled,
        actions = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(text = stringResource(R.string.admin_action_cancel))
            }
            Button(
                onClick = { onEvent(GlobalSettingsEvent.SubmitCustomProfile) },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(
                    text = stringResource(
                        if (isCreate) R.string.admin_action_create else R.string.admin_action_save,
                    ),
                )
            }
        },
    ) {
        OutlinedTextField(
            value = modal.displayNameDraft,
            onValueChange = {
                onEvent(GlobalSettingsEvent.UpdateCustomProfileFields(it, modal.colorHexDraft))
            },
            label = { Text(text = stringResource(R.string.admin_modal_custom_profile_name_label)) },
            placeholder = { Text(text = stringResource(R.string.admin_modal_custom_profile_name_placeholder)) },
            singleLine = true,
            isError = modal.error != null,
            keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
            modifier = Modifier.fillMaxWidth(),
        )
        OutlinedTextField(
            value = modal.colorHexDraft,
            onValueChange = {
                onEvent(GlobalSettingsEvent.UpdateCustomProfileFields(modal.displayNameDraft, it))
            },
            label = { Text(text = stringResource(R.string.admin_modal_custom_profile_color_label)) },
            singleLine = true,
            isError = modal.error != null,
            keyboardOptions = KeyboardOptions(
                autoCorrectEnabled = false,
                imeAction = ImeAction.Done,
            ),
            keyboardActions = KeyboardActions(
                onDone = { onEvent(GlobalSettingsEvent.SubmitCustomProfile) },
            ),
            modifier = Modifier.fillMaxWidth(),
        )
        val swatchShape = remember { RoundedCornerShape(12.dp) }
        FlowRow(
            modifier = Modifier
                .fillMaxWidth()
                .selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            ThemeColorPresets.swatches.forEach { swatch ->
                val isSelected = modal.colorHexDraft.equals(swatch.hexColor, ignoreCase = true)
                val swatchArgb = remember(swatch.hexColor) {
                    SandboxPalette.parseThemeColorOrDefault(swatch.hexColor)
                }
                val swatchColor = swatchArgb.toComposeColor()
                val inkColor = remember(swatchArgb) {
                    ThemeColorPresets.pickToolbarInkArgb(swatchArgb).toComposeColor()
                }
                val label = stringResource(swatch.labelRes)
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
                    label = "customProfileSwatchBorder",
                )
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(swatchShape)
                        .background(swatchColor)
                        .border(
                            width = if (isSelected) 2.dp else 0.75.dp,
                            color = borderColor,
                            shape = swatchShape,
                        )
                        .selectable(
                            selected = isSelected,
                            role = Role.RadioButton,
                            onClick = {
                                onEvent(
                                    GlobalSettingsEvent.UpdateCustomProfileFields(
                                        modal.displayNameDraft,
                                        swatch.hexColor,
                                    ),
                                )
                            },
                        )
                        .semantics {
                            selected = isSelected
                            contentDescription = label
                        },
                ) {
                    if (isSelected) {
                        Icon(
                            painter = painterResource(CoreUiR.drawable.ic_litebox_check),
                            contentDescription = null,
                            tint = inkColor,
                            modifier = Modifier
                                .align(Alignment.Center)
                                .size(22.dp),
                        )
                    }
                }
            }
        }
        ModalErrorText(error = modal.error)
    }
}

private data class OpenSourceNotice(
    val name: String,
    val license: String,
)

private val OPEN_SOURCE_NOTICES: List<OpenSourceNotice> = listOf(
    OpenSourceNotice("AndroidX & Jetpack Compose / Material 3 / Navigation", "Apache License 2.0"),
    OpenSourceNotice("AndroidX WorkManager, WebKit & Core KTX", "Apache License 2.0"),
    OpenSourceNotice("Kotlin, Coroutines & kotlinx.serialization", "Apache License 2.0"),
    OpenSourceNotice("SQLDelight", "Apache License 2.0"),
    OpenSourceNotice("OkHttp & Okio", "Apache License 2.0"),
    OpenSourceNotice("Coil 3", "Apache License 2.0"),
    OpenSourceNotice("AndroidSVG", "Apache License 2.0"),
    OpenSourceNotice("Java Native Access (JNA)", "Apache License 2.0 / LGPL-2.1-or-later"),
    OpenSourceNotice("UniFFI (uniffi-rs)", "Mozilla Public License 2.0"),
    OpenSourceNotice("Public Suffix List (publicsuffix.org)", "Mozilla Public License 2.0"),
    OpenSourceNotice("scraper (Rust HTML parser)", "ISC License"),
    OpenSourceNotice("Rust Crates (aes-gcm, argon2, feed-rs, libc, md-5, rand, regex, serde, serde_json, sha2, thiserror, url, zip)", "MIT / Apache License 2.0"),
)
