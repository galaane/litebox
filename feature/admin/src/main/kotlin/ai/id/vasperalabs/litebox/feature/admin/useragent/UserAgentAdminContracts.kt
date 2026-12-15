package ai.id.vasperalabs.litebox.feature.admin.useragent

import androidx.compose.runtime.Immutable
import ai.id.vasperalabs.litebox.core.model.CoreWebViewSettings
import ai.id.vasperalabs.litebox.core.model.DomainUserAgentRule
import ai.id.vasperalabs.litebox.core.model.UserAgentCategoryFilter
import ai.id.vasperalabs.litebox.core.model.UserAgentPreset
import ai.id.vasperalabs.litebox.core.model.UserAgentPresetClassifier
import ai.id.vasperalabs.litebox.feature.admin.AdminToastKey

/** Live Rust-resolved User-Agent, Client Hints, and adaptive JS sync preview for global default settings. */
@Immutable
data class UserAgentAdminPreviewUi(
    val userAgent: String = "",
    val secChUa: String = "",
    val secChUaMobile: String = "",
    val secChUaPlatform: String = "",
    val sendClientHints: Boolean = true,
    val needsJsSync: Boolean = false,
    val jsPlatform: String = "",
    val hideUserAgentData: Boolean = false,
    val desktopModeOverride: Boolean = false,
)

/** Summary of the most recent JSON User-Agent configuration import. */
@Immutable
data class UserAgentBackupImportSummary(
    val importedPresetCount: Int,
    val importedRuleCount: Int,
    val skippedPresetCount: Int,
    val skippedRuleCount: Int,
)

/** Immutable UI state rendered by `AdminUserAgentSettingsScreen` and `AdminModalHost`. */
@Immutable
data class UserAgentAdminUiState(
    val isLoading: Boolean = true,
    val defaultUserAgent: String = CoreWebViewSettings.USER_AGENT_MOBILE,
    val defaultDesktopMode: Boolean = false,
    val preview: UserAgentAdminPreviewUi? = null,
    val chromeMajorVersion: String = DEFAULT_CHROME_MAJOR_VERSION,
    val oauthUaCompatEnabled: Boolean = true,
    val domainRules: List<DomainUserAgentRule> = emptyList(),
    val presets: List<UserAgentPreset> = emptyList(),
    val selectedCategory: UserAgentCategoryFilter = UserAgentCategoryFilter.ALL,
    val searchQuery: String = "",
    val customCatalogUrl: String? = null,
    val lastSyncedMs: Long = 0L,
    val isSyncingCatalog: Boolean = false,
    val catalogError: String? = null,
    val isBackingUp: Boolean = false,
    val lastImportSummary: UserAgentBackupImportSummary? = null,
    val activeModal: UserAgentAdminModal? = null,
) {
    /** Whether global default Desktop Mode is active via flag or legacy `"desktop"` setting. */
    val isDefaultDesktopModeActive: Boolean
        get() = defaultDesktopMode || defaultUserAgent == CoreWebViewSettings.USER_AGENT_DESKTOP

    /** Presets filtered deterministically by [selectedCategory] and [searchQuery]. */
    val filteredPresets: List<UserAgentPreset>
        get() = UserAgentPresetClassifier.filterPresets(
            presets = presets,
            category = selectedCategory,
            query = searchQuery,
        )

    companion object {
        const val DEFAULT_CHROME_MAJOR_VERSION: String = "131"
    }
}

/** In-window modal dialog states owned by `UserAgentAdminViewModel`. */
sealed interface UserAgentAdminModal {
    @Immutable
    data class EditDomainRule(
        val editingHostPattern: String? = null,
        val hostPattern: String = "",
        val userAgent: String = CoreWebViewSettings.USER_AGENT_MOBILE,
        val enabled: Boolean = true,
        val isSaving: Boolean = false,
        val error: String? = null,
    ) : UserAgentAdminModal

    @Immutable
    data class ConfirmDeleteDomainRule(
        val rule: DomainUserAgentRule,
    ) : UserAgentAdminModal

    @Immutable
    data class CustomCatalogUrl(
        val draftUrl: String = "",
        val error: String? = null,
    ) : UserAgentAdminModal

    @Immutable
    data class EditUserAgentPreset(
        val editingId: Long? = null,
        val title: String = "",
        val userAgent: String = "",
        val error: String? = null,
    ) : UserAgentAdminModal

    @Immutable
    data class ConfirmDeleteUserAgentPreset(
        val preset: UserAgentPreset,
        val affectedLiteAppCount: Int = 0,
    ) : UserAgentAdminModal
}

/** User and SAF-launcher events processed by `UserAgentAdminViewModel`. */
sealed interface UserAgentAdminEvent {
    data object DismissModal : UserAgentAdminEvent

    // Global Default Profile
    data class SelectDefaultUserAgent(val userAgent: String) : UserAgentAdminEvent
    data class SetDefaultDesktopMode(val enabled: Boolean) : UserAgentAdminEvent

    // OAuth & Domain Rules
    data class SetOAuthUaCompatEnabled(val enabled: Boolean) : UserAgentAdminEvent
    data object OpenAddDomainRuleModal : UserAgentAdminEvent
    data class OpenEditDomainRuleModal(val rule: DomainUserAgentRule) : UserAgentAdminEvent
    data class UpdateDomainRuleFields(
        val hostPattern: String,
        val userAgent: String,
        val enabled: Boolean = true,
    ) : UserAgentAdminEvent
    data object SubmitDomainRule : UserAgentAdminEvent
    data class ToggleDomainRuleEnabled(val hostPattern: String, val enabled: Boolean) : UserAgentAdminEvent
    data class RequestDeleteDomainRule(val rule: DomainUserAgentRule) : UserAgentAdminEvent
    data class ConfirmDeleteDomainRule(val rule: DomainUserAgentRule) : UserAgentAdminEvent

    // Preset Catalog Sync & Custom URL
    data object SyncCatalogNow : UserAgentAdminEvent
    data object OpenCustomCatalogUrlModal : UserAgentAdminEvent
    data class UpdateCustomCatalogUrlDraft(val url: String) : UserAgentAdminEvent
    data object SubmitCustomCatalogUrl : UserAgentAdminEvent
    data object ResetCustomCatalogToBundled : UserAgentAdminEvent

    // Presets Filter, Search & CRUD
    data class SelectCategory(val category: UserAgentCategoryFilter) : UserAgentAdminEvent
    data class UpdateSearchQuery(val query: String) : UserAgentAdminEvent
    data object OpenAddUserAgentPresetModal : UserAgentAdminEvent
    data class OpenEditUserAgentPresetModal(val preset: UserAgentPreset) : UserAgentAdminEvent
    data class UpdateUserAgentPresetFields(val title: String, val userAgent: String) : UserAgentAdminEvent
    data object SubmitUserAgentPreset : UserAgentAdminEvent
    data class RequestDeleteUserAgentPreset(val preset: UserAgentPreset) : UserAgentAdminEvent
    data class ConfirmDeleteUserAgentPreset(val preset: UserAgentPreset) : UserAgentAdminEvent

    // JSON Backup & Restore
    data object RequestExportConfig : UserAgentAdminEvent
    data class OnExportUriSelected(val uriString: String?) : UserAgentAdminEvent
    data object RequestImportConfig : UserAgentAdminEvent
    data class OnImportUriSelected(val uriString: String?) : UserAgentAdminEvent
}

/** One-shot side effects emitted by `UserAgentAdminViewModel` for SAF launchers and toasts. */
sealed interface UserAgentAdminEffect {
    data class LaunchExportJson(val suggestedFileName: String) : UserAgentAdminEffect
    data object LaunchImportJson : UserAgentAdminEffect
    data class ShowToast(val key: AdminToastKey, val arg: String? = null) : UserAgentAdminEffect
}
