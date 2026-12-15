package ai.id.vasperalabs.litebox.feature.admin.ui.modals

import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import ai.id.vasperalabs.litebox.core.ui.components.LiteBoxConfirmModal
import ai.id.vasperalabs.litebox.feature.admin.R
import ai.id.vasperalabs.litebox.feature.admin.sandbox.SandboxPolicyEvent
import ai.id.vasperalabs.litebox.feature.admin.sandbox.SandboxPolicyModal
import ai.id.vasperalabs.litebox.feature.admin.sandbox.SandboxPolicyUiState
import ai.id.vasperalabs.litebox.feature.admin.ui.AdminModalFrame
import ai.id.vasperalabs.litebox.feature.admin.ui.AdminModalPolicy

@Composable
internal fun SandboxPolicyModalContent(
    modal: SandboxPolicyModal,
    sandboxPolicyState: SandboxPolicyUiState,
    onEvent: (SandboxPolicyEvent) -> Unit,
    backHandlerEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val dismiss = { onEvent(SandboxPolicyEvent.DismissModal) }
    val behavior = AdminModalPolicy.describeSandboxPolicyModal(modal)

    when (modal) {
        is SandboxPolicyModal.EditDomainRule -> {
            val domainRuleUi = AdminModalPolicy.resolveSandboxDomainRuleModalUiState(
                modal = modal,
                sandboxId = sandboxPolicyState.sandboxId,
            )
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
                        onClick = { onEvent(SandboxPolicyEvent.SubmitDomainRule) },
                        enabled = domainRuleUi.inputsAndSaveEnabled,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(text = stringResource(R.string.admin_action_save))
                    }
                },
            ) {
                OutlinedTextField(
                    value = modal.hostPatternDraft,
                    onValueChange = {
                        onEvent(SandboxPolicyEvent.UpdateDomainRuleFields(it, modal.enabled))
                    },
                    enabled = domainRuleUi.inputsAndSaveEnabled,
                    label = { Text(text = stringResource(R.string.admin_modal_domain_rule_host_label)) },
                    placeholder = { Text(text = stringResource(R.string.admin_modal_domain_rule_host_placeholder)) },
                    singleLine = true,
                    isError = modal.error != null,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Uri,
                        autoCorrectEnabled = false,
                        imeAction = ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = { if (domainRuleUi.inputsAndSaveEnabled) onEvent(SandboxPolicyEvent.SubmitDomainRule) },
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )
                Text(
                    text = stringResource(R.string.admin_modal_domain_rule_host_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                ModalCheckboxRow(
                    title = stringResource(R.string.admin_modal_domain_rule_enabled),
                    checked = modal.enabled,
                    enabled = domainRuleUi.inputsAndSaveEnabled,
                    onCheckedChange = {
                        onEvent(SandboxPolicyEvent.UpdateDomainRuleFields(modal.hostPatternDraft, it))
                    },
                )
                if (domainRuleUi.showReassignmentWarning && !modal.existingOwnerLabel.isNullOrBlank()) {
                    ModalStatusBanner(
                        text = stringResource(
                            R.string.admin_modal_domain_rule_reassign_warning,
                            modal.hostPatternDraft.trim(),
                            modal.existingOwnerLabel,
                        ),
                        isError = false,
                        isLiveRegion = true,
                    )
                }
                if (modal.isSaving) {
                    LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                }
                ModalErrorText(error = modal.error)
                if (domainRuleUi.showDefaultSandboxUnsupported) {
                    ModalStatusBanner(
                        text = stringResource(R.string.admin_policy_rules_default_unsupported),
                        isError = true,
                    )
                }
            }
        }

        is SandboxPolicyModal.ConfirmDeleteDomainRule -> {
            LiteBoxConfirmModal(
                title = stringResource(requireNotNull(behavior.titleRes)),
                message = stringResource(
                    R.string.admin_modal_domain_rule_delete_message,
                    modal.rule.hostPattern,
                ),
                confirmLabel = stringResource(R.string.admin_action_delete),
                onConfirm = { onEvent(SandboxPolicyEvent.ConfirmDeleteDomainRule(modal.rule)) },
                onDismiss = dismiss,
                modifier = modifier,
                cancelLabel = stringResource(R.string.admin_action_cancel),
                destructive = behavior.destructive,
                backHandlerEnabled = backHandlerEnabled,
            )
        }
    }
}
