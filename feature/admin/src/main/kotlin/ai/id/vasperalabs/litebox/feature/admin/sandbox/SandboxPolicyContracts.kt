package ai.id.vasperalabs.litebox.feature.admin.sandbox

import androidx.compose.runtime.Immutable
import ai.id.vasperalabs.litebox.core.model.CustomSandboxProfile
import ai.id.vasperalabs.litebox.core.model.OutboundContainmentMode
import ai.id.vasperalabs.litebox.core.model.ProxyScheme
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxAuthTimeout
import ai.id.vasperalabs.litebox.core.model.SandboxDomainRule
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.feature.admin.AdminToastKey

/** Live connection probe result rendered inside `SandboxPolicyEditorScreen`. */
sealed interface ProxyTestStatusUi {
    @Immutable
    data class Reachable(val latencyMs: Long) : ProxyTestStatusUi

    @Immutable
    data class Unreachable(val reason: String) : ProxyTestStatusUi

    @Immutable
    data class InvalidConfig(val reason: String) : ProxyTestStatusUi
}

/** Immutable UI state rendered by `SandboxPolicyEditorScreen` and its modals. */
@Immutable
data class SandboxPolicyUiState(
    val isLoading: Boolean = true,
    val sandboxId: SandboxId = SandboxId.BuiltIn(Sandbox.DEFAULT),
    val displayName: String = "",
    val customProfile: CustomSandboxProfile? = null,
    val customLabel: String? = null,
    val supportsProxy: Boolean = false,
    val isIncognito: Boolean = false,
    val canOwnDomainRules: Boolean = false,
    val supportsBiometricOrDeviceCredential: Boolean = false,
    val supportsMultiProfile: Boolean = true,
    val proxyEnabled: Boolean = false,
    val proxyScheme: ProxyScheme = ProxyScheme.SOCKS5,
    val proxyHostDraft: String = "",
    val proxyPortDraft: String = "",
    val proxyBypassRulesDraft: String = "",
    val proxyReverseBypass: Boolean = false,
    val proxyValidationError: String? = null,
    val isTestingProxy: Boolean = false,
    val proxyTestStatus: ProxyTestStatusUi? = null,
    val ephemeral: Boolean = false,
    val flagSecure: Boolean = false,
    val requireAuth: Boolean = false,
    val authTimeout: SandboxAuthTimeout = SandboxAuthTimeout.FIVE_MINUTES,
    val outboundMode: OutboundContainmentMode = OutboundContainmentMode.ALLOW_ALL,
    val domainRules: List<SandboxDomainRule> = emptyList(),
    val allDomainRulesCount: Int = 0,
    val isSavingPolicy: Boolean = false,
    val activeModal: SandboxPolicyModal? = null,
)

/** In-window modal dialogs owned by `SandboxPolicyViewModel`. */
sealed interface SandboxPolicyModal {
    @Immutable
    data class EditDomainRule(
        val editingHostPattern: String? = null,
        val hostPatternDraft: String = "",
        val enabled: Boolean = true,
        val existingOwnerLabel: String? = null,
        val isReassigningFromOtherSandbox: Boolean = false,
        val isSaving: Boolean = false,
        val error: String? = null,
    ) : SandboxPolicyModal

    @Immutable
    data class ConfirmDeleteDomainRule(
        val rule: SandboxDomainRule,
    ) : SandboxPolicyModal
}

/** User events dispatched from `SandboxPolicyEditorScreen` and `AdminModalHost`. */
sealed interface SandboxPolicyEvent {
    data class LoadSandbox(val rawSandboxId: String) : SandboxPolicyEvent
    data object Refresh : SandboxPolicyEvent
    data class SetProxyEnabled(val enabled: Boolean) : SandboxPolicyEvent
    data class SelectProxyScheme(val scheme: ProxyScheme) : SandboxPolicyEvent
    data class UpdateProxyHost(val host: String) : SandboxPolicyEvent
    data class UpdateProxyPort(val port: String) : SandboxPolicyEvent
    data class UpdateProxyBypassRules(val rawRules: String) : SandboxPolicyEvent
    data class SetProxyReverseBypass(val reverse: Boolean) : SandboxPolicyEvent
    data object TestProxyConnection : SandboxPolicyEvent
    data class SetEphemeral(val enabled: Boolean) : SandboxPolicyEvent
    data class SetFlagSecure(val enabled: Boolean) : SandboxPolicyEvent
    data class SetRequireAuth(val enabled: Boolean) : SandboxPolicyEvent
    data class SelectAuthTimeout(val timeout: SandboxAuthTimeout) : SandboxPolicyEvent
    data class SelectOutboundMode(val mode: OutboundContainmentMode) : SandboxPolicyEvent
    data object SavePolicy : SandboxPolicyEvent
    data object OpenAddDomainRuleModal : SandboxPolicyEvent
    data class OpenEditDomainRuleModal(val rule: SandboxDomainRule) : SandboxPolicyEvent
    data class UpdateDomainRuleFields(val hostPattern: String, val enabled: Boolean) : SandboxPolicyEvent
    data object SubmitDomainRule : SandboxPolicyEvent
    data class ToggleDomainRuleEnabled(val hostPattern: String, val enabled: Boolean) : SandboxPolicyEvent
    data class RequestDeleteDomainRule(val rule: SandboxDomainRule) : SandboxPolicyEvent
    data class ConfirmDeleteDomainRule(val rule: SandboxDomainRule) : SandboxPolicyEvent
    data object DismissModal : SandboxPolicyEvent
}

/** One-shot side effects emitted by `SandboxPolicyViewModel` for `AdminActivity`. */
sealed interface SandboxPolicyEffect {
    data object NotifySandboxDataChanged : SandboxPolicyEffect
    data class ShowToast(val key: AdminToastKey, val arg: String? = null) : SandboxPolicyEffect
}
