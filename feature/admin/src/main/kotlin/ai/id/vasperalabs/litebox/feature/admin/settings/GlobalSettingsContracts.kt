package ai.id.vasperalabs.litebox.feature.admin.settings

import androidx.compose.runtime.Immutable
import ai.id.vasperalabs.litebox.core.model.BlockList
import ai.id.vasperalabs.litebox.core.model.CustomSandboxProfile
import ai.id.vasperalabs.litebox.core.model.DayNightMode
import ai.id.vasperalabs.litebox.core.model.LiteAppsSortOrder
import ai.id.vasperalabs.litebox.core.model.OutboundContainmentMode
import ai.id.vasperalabs.litebox.core.model.ProxyScheme
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.ToolbarPosition
import ai.id.vasperalabs.litebox.core.prefs.PrefsKeys
import ai.id.vasperalabs.litebox.feature.admin.AdminToastKey
import ai.id.vasperalabs.litebox.feature.admin.ManualFeedSyncResult
import ai.id.vasperalabs.litebox.feature.admin.PeriodicWorkStatusUi

/** Preset web search engine displayed in the global Search Engine picker modal. */
@Immutable
data class SearchEnginePreset(
    val id: String,
    val name: String,
    val queryUrlPrefix: String,
)

/** Exact 5 built-in search engine presets offered in `LiteAppsSettings`. */
val SEARCH_ENGINE_PRESETS: List<SearchEnginePreset> = listOf(
    SearchEnginePreset(
        id = "duckduckgo",
        name = "DuckDuckGo",
        queryUrlPrefix = "https://duckduckgo.com/?q=",
    ),
    SearchEnginePreset(
        id = "startpage",
        name = "Startpage",
        queryUrlPrefix = "https://www.startpage.com/do/search?q=",
    ),
    SearchEnginePreset(
        id = "ecosia",
        name = "Ecosia",
        queryUrlPrefix = "https://www.ecosia.org/search?q=",
    ),
    SearchEnginePreset(
        id = "kagi",
        name = "Kagi",
        queryUrlPrefix = "https://kagi.com/search?q=",
    ),
    SearchEnginePreset(
        id = "google",
        name = "Google",
        queryUrlPrefix = "https://google.com/search?q=",
    ),
)

/** Compact summary of configured security, proxy, ephemeral, and domain rules for a sandbox row. */
@Immutable
data class SandboxPolicySummaryUi(
    val proxyScheme: ProxyScheme? = null,
    val ephemeral: Boolean = false,
    val flagSecure: Boolean = false,
    val requireAuth: Boolean = false,
    val outboundMode: OutboundContainmentMode = OutboundContainmentMode.ALLOW_ALL,
    val domainRuleCount: Int = 0,
)

/** Per-sandbox row state rendered across all 22 `Sandbox` entries on `SandboxSettingsScreen`. */
@Immutable
data class SandboxItemUi(
    val sandbox: Sandbox,
    val customLabel: String? = null,
    val enabled: Boolean = true,
    val assignedLiteAppCount: Int = 0,
    val activeTaskCount: Int = 0,
    val isProcessRunning: Boolean = false,
    val isProcessForeground: Boolean = false,
    val processRssBytes: Long? = null,
    val lastActiveMs: Long? = null,
    val storageBytes: Long? = null,
    val isClearing: Boolean = false,
    val policySummary: SandboxPolicySummaryUi = SandboxPolicySummaryUi(),
)

/** Custom WebView Multi-Profile container row rendered on `SandboxSettingsScreen`. */
@Immutable
data class CustomSandboxProfileUi(
    val profile: CustomSandboxProfile,
    val assignedLiteAppCount: Int = 0,
    val activeTaskCount: Int = 0,
    val storageBytes: Long? = null,
    val isClearing: Boolean = false,
    val policySummary: SandboxPolicySummaryUi = SandboxPolicySummaryUi(),
)

/** Local-only diagnostic counters, versions, storage sizes, and WorkManager states for `DebugScreen`. */
@Immutable
data class DebugDiagnosticsUi(
    val isLoading: Boolean = false,
    val appVersionName: String = "",
    val appVersionCode: Int = 0,
    val rustCoreVersion: String = "",
    val pslSampleResult: String = "",
    val timesLaunched: Long = 0L,
    val liteAppCount: Int = 0,
    val endpointCount: Int = 0,
    val tagCount: Int = 0,
    val unacknowledgedEntryCount: Int = 0,
    val blockListCount: Int = 0,
    val blockedHostCount: Long = 0L,
    val userAgentPresetCount: Int = 0,
    val dbFileSizesBytes: Map<String, Long> = emptyMap(),
    val totalCacheBytes: Long = 0L,
    val iconFileCount: Int = 0,
    val periodicWorkStatuses: List<PeriodicWorkStatusUi> = emptyList(),
    val isVacuuming: Boolean = false,
)

/** Immutable UI state covering all 7 global settings & diagnostics screens and modals. */
@Immutable
data class GlobalSettingsUiState(
    // MainSettings
    val isDefaultBrowser: Boolean = false,
    val canRequestDefaultBrowserRole: Boolean = false,
    // LiteAppsSettings
    val darkMode: DayNightMode = DayNightMode.SYSTEM,
    val toolbarPosition: ToolbarPosition = ToolbarPosition.TOP,
    val defaultSortOrder: LiteAppsSortOrder = LiteAppsSortOrder.MANUAL,
    val createHomeScreenIcons: Boolean = true,
    val gesturesEnabled: Boolean = false,
    val openAfterDownloading: Boolean = true,
    val searchQueryUrl: String = PrefsKeys.DEFAULT_SEARCH_QUERY_URL,
    val feedNotificationsEnabled: Boolean = true,
    val notificationsSyncFrequencySec: Long = PrefsKeys.DEFAULT_NOTIFICATIONS_SYNC_FREQUENCY_SEC,
    val isSyncingFeeds: Boolean = false,
    val lastFeedSyncSummary: ManualFeedSyncResult? = null,
    // SandboxSettings
    val sandboxes: List<SandboxItemUi> = emptyList(),
    val customProfiles: List<CustomSandboxProfileUi> = emptyList(),
    val supportsMultiProfile: Boolean = true,
    val isTransferringSandboxConfig: Boolean = false,
    val totalActiveBrowserTasks: Int = 0,
    val totalRunningSandboxProcesses: Int = 0,
    val totalRunningRssBytes: Long = 0L,
    val sandboxMaxConcurrentProcesses: Int = PrefsKeys.DEFAULT_SANDBOX_MAX_CONCURRENT_PROCESSES,
    val sandboxIdleTimeoutMinutes: Int = PrefsKeys.DEFAULT_SANDBOX_IDLE_TIMEOUT_MINUTES,
    val isLoadingSandboxes: Boolean = false,
    val isReapingIdleSandboxes: Boolean = false,
    // PrivacySettings
    val isAutofillSupported: Boolean = false,
    val trackingProtectionEnabled: Boolean = false,
    val trackingUrlsRemovedCount: Long = 0L,
    val isClearingData: Boolean = false,
    // ContentBlockerSettings
    val blockLists: List<BlockList> = emptyList(),
    val blockedHostCount: Long = 0L,
    val contentBlockerLastFetchedMs: Long = 0L,
    val customContentBlockersUrl: String? = null,
    val isSyncingBlockLists: Boolean = false,
    val blockListErrorMessage: String? = null,
    // AboutSettings
    val appVersionName: String = "",
    val appVersionCode: Int = 0,
    val rustCoreVersion: String = "",
    val debugTapCount: Int = 0,
    // Debug
    val diagnostics: DebugDiagnosticsUi = DebugDiagnosticsUi(),
    // In-window modal
    val activeModal: GlobalSettingsModal? = null,
)

/** In-window modal dialog states owned by `GlobalSettingsViewModel`. */
sealed interface GlobalSettingsModal {
    @Immutable
    data class SearchEnginePicker(
        val selectedOrCustomUrl: String,
        val customDraft: String = "",
        val error: String? = null,
    ) : GlobalSettingsModal

    @Immutable
    data class SyncFrequencyPicker(
        val selectedSec: Long,
    ) : GlobalSettingsModal

    @Immutable
    data class RenameSandbox(
        val sandbox: Sandbox,
        val draftLabel: String = "",
        val error: String? = null,
    ) : GlobalSettingsModal

    @Immutable
    data class ConfirmClearSandbox(
        val sandbox: Sandbox,
        val displayName: String,
        val activeTaskCount: Int,
    ) : GlobalSettingsModal

    @Immutable
    data class MaxSandboxProcessesPicker(
        val selectedLimit: Int,
    ) : GlobalSettingsModal

    @Immutable
    data class SandboxIdleTimeoutPicker(
        val selectedMinutes: Int,
    ) : GlobalSettingsModal

    @Immutable
    data class CreateOrEditCustomProfile(
        val editingProfileId: String? = null,
        val displayNameDraft: String = "",
        val colorHexDraft: String = DEFAULT_CUSTOM_PROFILE_COLOR_HEX,
        val error: String? = null,
    ) : GlobalSettingsModal {
        companion object {
            const val DEFAULT_CUSTOM_PROFILE_COLOR_HEX: String = "#007FEF"
        }
    }

    @Immutable
    data class ConfirmDeleteCustomProfile(
        val profile: CustomSandboxProfile,
        val assignedLiteAppCount: Int,
        val activeTaskCount: Int,
    ) : GlobalSettingsModal

    @Immutable
    data class ConfirmClearCustomProfile(
        val profile: CustomSandboxProfile,
        val activeTaskCount: Int,
    ) : GlobalSettingsModal

    data object ConfirmClearCache : GlobalSettingsModal

    @Immutable
    data class ConfirmClearCookiesAndSiteData(
        val activeColoredSandboxTasks: Int,
    ) : GlobalSettingsModal

    data object ConfirmClearSslOverrides : GlobalSettingsModal

    @Immutable
    data class AddBlockList(
        val name: String = "",
        val url: String = "",
        val error: String? = null,
        val isSubmitting: Boolean = false,
    ) : GlobalSettingsModal

    @Immutable
    data class ConfirmDeleteBlockList(
        val blockList: BlockList,
    ) : GlobalSettingsModal

    @Immutable
    data class CustomBlockerCatalogUrl(
        val draftUrl: String = "",
        val error: String? = null,
    ) : GlobalSettingsModal

    data object OpenSourceLicenses : GlobalSettingsModal
}

/** User events dispatched from the 7 global settings/diagnostics screens and `AdminModalHost`. */
sealed interface GlobalSettingsEvent {
    data object DismissModal : GlobalSettingsEvent

    // MainSettings
    data object RequestDefaultBrowserRole : GlobalSettingsEvent

    // LiteAppsSettings
    data class SetDarkMode(val mode: DayNightMode) : GlobalSettingsEvent
    data class SetToolbarPosition(val position: ToolbarPosition) : GlobalSettingsEvent
    data class SetDefaultSortOrder(val sortOrder: LiteAppsSortOrder) : GlobalSettingsEvent
    data class SetCreateHomeScreenIcons(val enabled: Boolean) : GlobalSettingsEvent
    data class SetGesturesEnabled(val enabled: Boolean) : GlobalSettingsEvent
    data class SetOpenAfterDownloading(val enabled: Boolean) : GlobalSettingsEvent
    data object OpenSearchEnginePicker : GlobalSettingsEvent
    data class SelectSearchEnginePreset(val queryUrlPrefix: String) : GlobalSettingsEvent
    data class UpdateCustomSearchUrlDraft(val url: String) : GlobalSettingsEvent
    data object SubmitCustomSearchUrl : GlobalSettingsEvent
    data class SetFeedNotificationsEnabled(val enabled: Boolean) : GlobalSettingsEvent
    data class OnNotificationPermissionResult(val granted: Boolean) : GlobalSettingsEvent
    data object OpenSyncFrequencyPicker : GlobalSettingsEvent
    data class SelectNotificationsSyncFrequency(val frequencySec: Long) : GlobalSettingsEvent
    data object TriggerManualFeedSync : GlobalSettingsEvent

    // SandboxSettings
    data object CloseAllBrowserTasks : GlobalSettingsEvent
    data class CloseSandboxTasks(val sandbox: Sandbox) : GlobalSettingsEvent
    data class OpenRenameSandbox(val sandbox: Sandbox) : GlobalSettingsEvent
    data class UpdateRenameSandboxDraft(val label: String) : GlobalSettingsEvent
    data object SubmitRenameSandbox : GlobalSettingsEvent
    data class RequestClearSandboxStorage(val sandbox: Sandbox) : GlobalSettingsEvent
    data class ConfirmClearSandboxStorage(val sandbox: Sandbox) : GlobalSettingsEvent
    data class SetSandboxEnabled(val sandbox: Sandbox, val enabled: Boolean) : GlobalSettingsEvent
    data class StopSandboxProcess(val sandbox: Sandbox) : GlobalSettingsEvent
    data object ReapIdleSandboxProcesses : GlobalSettingsEvent
    data object RefreshSandboxes : GlobalSettingsEvent
    data object OpenMaxSandboxProcessesPicker : GlobalSettingsEvent
    data class SelectMaxSandboxProcesses(val limit: Int) : GlobalSettingsEvent
    data object OpenSandboxIdleTimeoutPicker : GlobalSettingsEvent
    data class SelectSandboxIdleTimeout(val minutes: Int) : GlobalSettingsEvent
    data object OpenCreateCustomProfileModal : GlobalSettingsEvent
    data class OpenEditCustomProfileModal(val profile: CustomSandboxProfile) : GlobalSettingsEvent
    data class UpdateCustomProfileFields(val displayName: String, val colorHex: String) : GlobalSettingsEvent
    data object SubmitCustomProfile : GlobalSettingsEvent
    data class SetCustomProfileEnabled(val profileId: String, val enabled: Boolean) : GlobalSettingsEvent
    data class RequestDeleteCustomProfile(val profile: CustomSandboxProfile) : GlobalSettingsEvent
    data class ConfirmDeleteCustomProfile(val profileId: String) : GlobalSettingsEvent
    data class RequestClearCustomProfileStorage(val profile: CustomSandboxProfile) : GlobalSettingsEvent
    data class ConfirmClearCustomProfileStorage(val profileId: String) : GlobalSettingsEvent
    data object RequestExportSandboxConfig : GlobalSettingsEvent
    data class OnExportSandboxConfigUriSelected(val uriString: String?) : GlobalSettingsEvent
    data object RequestImportSandboxConfig : GlobalSettingsEvent
    data class OnImportSandboxConfigUriSelected(val uriString: String?) : GlobalSettingsEvent

    // PrivacySettings
    data object OpenAutofillSettings : GlobalSettingsEvent
    data class SetTrackingProtectionEnabled(val enabled: Boolean) : GlobalSettingsEvent
    data object RequestClearCache : GlobalSettingsEvent
    data object ConfirmClearCache : GlobalSettingsEvent
    data object RequestClearCookiesAndSiteData : GlobalSettingsEvent
    data object ConfirmClearCookiesAndSiteData : GlobalSettingsEvent
    data object RequestClearSslOverrides : GlobalSettingsEvent
    data object ConfirmClearSslOverrides : GlobalSettingsEvent
    data object ResetTooltips : GlobalSettingsEvent
    data object ResetWarnings : GlobalSettingsEvent

    // ContentBlockerSettings
    data object RefreshBlockLists : GlobalSettingsEvent
    data class ToggleBlockListEnabled(val id: Long, val enabled: Boolean) : GlobalSettingsEvent
    data object OpenAddBlockListModal : GlobalSettingsEvent
    data class UpdateAddBlockListFields(val name: String, val url: String) : GlobalSettingsEvent
    data object SubmitAddBlockList : GlobalSettingsEvent
    data class RequestDeleteBlockList(val blockList: BlockList) : GlobalSettingsEvent
    data class ConfirmDeleteBlockList(val blockList: BlockList) : GlobalSettingsEvent
    data object DismissBlockListError : GlobalSettingsEvent
    data object OpenCustomBlockerCatalogModal : GlobalSettingsEvent
    data class UpdateCustomBlockerCatalogDraft(val url: String) : GlobalSettingsEvent
    data object SubmitCustomBlockerCatalogUrl : GlobalSettingsEvent
    data object ResetCustomBlockerCatalogToBundled : GlobalSettingsEvent

    // AboutSettings
    data object TapAboutVersion : GlobalSettingsEvent
    data object LongPressAboutVersion : GlobalSettingsEvent
    data object OpenOpenSourceLicenses : GlobalSettingsEvent

    // Debug & MaterialYouColors
    data object RefreshDebugDiagnostics : GlobalSettingsEvent
    data object CompactDatabase : GlobalSettingsEvent
    data class CopyColorHex(val hexColor: String) : GlobalSettingsEvent
}

/** One-shot side effects emitted by `GlobalSettingsViewModel` for `AdminActivity` coordination. */
sealed interface GlobalSettingsEffect {
    data object RequestNotificationPermission : GlobalSettingsEffect
    data object NavigateToDebug : GlobalSettingsEffect
    data class CopyToClipboard(val text: String) : GlobalSettingsEffect
    data object NotifyHomeChanged : GlobalSettingsEffect
    data class LaunchExportSandboxConfigJson(val suggestedFileName: String) : GlobalSettingsEffect
    data object LaunchImportSandboxConfigJson : GlobalSettingsEffect
    data class ShowToast(val key: AdminToastKey, val arg: String? = null) : GlobalSettingsEffect
}
