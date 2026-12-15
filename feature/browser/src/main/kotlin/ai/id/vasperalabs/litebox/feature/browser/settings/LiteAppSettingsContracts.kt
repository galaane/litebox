package ai.id.vasperalabs.litebox.feature.browser.settings

import androidx.compose.runtime.Immutable
import ai.id.vasperalabs.litebox.core.model.BlockList
import ai.id.vasperalabs.litebox.core.model.CoreWebViewSettings
import ai.id.vasperalabs.litebox.core.model.CustomSandboxProfile
import ai.id.vasperalabs.litebox.core.model.DayNightMode
import ai.id.vasperalabs.litebox.core.model.Endpoint
import ai.id.vasperalabs.litebox.core.model.EndpointRole
import ai.id.vasperalabs.litebox.core.model.LiteAppLaunchRequest
import ai.id.vasperalabs.litebox.core.model.OpenLinksMode
import ai.id.vasperalabs.litebox.core.model.PermissionCategory
import ai.id.vasperalabs.litebox.core.model.PermissionState
import ai.id.vasperalabs.litebox.core.model.Permissions
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.model.Tag
import ai.id.vasperalabs.litebox.core.model.UserAgentCategoryFilter
import ai.id.vasperalabs.litebox.core.model.UserAgentPreset
import ai.id.vasperalabs.litebox.core.ui.fonts.InstalledFont
import ai.id.vasperalabs.litebox.feature.browser.DiscoveredPageMetadata
import java.io.File

/** Live Rust-resolved User-Agent, Client Hints, and adaptive JS sync preview for User-Agent settings. */
@Immutable
data class UserAgentPreviewUi(
    val userAgent: String,
    val secChUa: String,
    val secChUaMobile: String,
    val secChUaPlatform: String,
    val sendClientHints: Boolean = true,
    val needsJsSync: Boolean = false,
    val jsPlatform: String = "",
    val hideUserAgentData: Boolean = false,
    val desktopModeOverride: Boolean = false,
)

/** Single entry returned by a live Feed or CSS Monitor test preview. */
@Immutable
data class EndpointTestPreviewItem(
    val title: String,
    val url: String,
    val publishedAtMs: Long,
)

/** Live test execution state and bounded preview results for `FEED` / `MONITOR` endpoints. */
@Immutable
data class EndpointTestState(
    val isTesting: Boolean = false,
    val testedUrl: String? = null,
    val matchedCount: Int? = null,
    val previewEntries: List<EndpointTestPreviewItem> = emptyList(),
    val errorMessage: String? = null,
)

/** Resource-free toast keys emitted by `LiteAppSettingsViewModel` and mapped to `R.string.*` by the host. */
enum class SettingsToastKey {
    IDENTITY_SAVED,
    ICON_UPDATED,
    ICON_RESET,
    ICON_PICK_FAILED,
    USER_AGENT_PRESET_SAVED,
    USER_AGENT_PRESET_DELETED,
    TAG_ADDED,
    ENDPOINT_SAVED,
    ENDPOINT_DELETED,
    BLOCKLIST_ADDED,
    BLOCKLIST_DELETED,
    BLOCKLIST_REFRESHED,
    HEX_COPIED,
    INCOGNITO_LOCKED,
    INVALID_INPUT,
    OPERATION_FAILED,
}

/** Typed validation error keys produced by [SettingsValidators] and modal form handlers. */
enum class SettingsValidationError {
    NAME_BLANK,
    NAME_TOO_LONG,
    URL_INVALID,
    URL_REQUIRES_HTTPS_OR_LOOPBACK,
    THEME_HEX_INVALID,
    SELECTOR_TOO_LONG,
    ENDPOINT_DUPLICATE,
    BLOCKLIST_DUPLICATE,
    BLOCKLIST_FETCH_FAILED,
    BLOCKLIST_EMPTY_HOSTS,
    USER_AGENT_TITLE_BLANK,
    USER_AGENT_TITLE_TOO_LONG,
    USER_AGENT_BLANK,
    USER_AGENT_TOO_LONG,
    USER_AGENT_DUPLICATE,
    TAG_BLANK,
    TAG_TOO_LONG,
    TAG_CONTROL_CHARS,
}

/** In-window modal dialog states hosted above the per-Lite-App settings navigation routes. */
sealed interface LiteAppSettingsModal {
    @Immutable
    data class EditIdentity(
        val name: String,
        val startUrl: String,
        val validationError: SettingsValidationError? = null,
    ) : LiteAppSettingsModal

    @Immutable
    data class IconActions(
        val discoveredFaviconUrl: String?,
        val hasCustomIcon: Boolean,
        val isUpdatingIcon: Boolean = false,
    ) : LiteAppSettingsModal

    data object SandboxPicker : LiteAppSettingsModal

    data object ReaderFontPicker : LiteAppSettingsModal

    @Immutable
    data class ConfirmDeleteLiteApp(
        val liteAppName: String,
    ) : LiteAppSettingsModal

    @Immutable
    data class EditUserAgentPreset(
        val editingId: Long? = null,
        val title: String = "",
        val userAgent: String = "",
        val validationError: SettingsValidationError? = null,
    ) : LiteAppSettingsModal

    @Immutable
    data class AddTag(
        val name: String = "",
        val validationError: SettingsValidationError? = null,
    ) : LiteAppSettingsModal

    @Immutable
    data class EditEndpoint(
        val role: EndpointRole,
        val editingId: Long? = null,
        val name: String = "",
        val url: String = "",
        val selector: String = "",
        val validationError: SettingsValidationError? = null,
    ) : LiteAppSettingsModal

    @Immutable
    data class ConfirmDeleteEndpoint(
        val endpoint: Endpoint,
    ) : LiteAppSettingsModal

    @Immutable
    data class AddBlockList(
        val name: String = "",
        val url: String = "",
        val isSubmitting: Boolean = false,
        val validationError: SettingsValidationError? = null,
        val errorMessage: String? = null,
    ) : LiteAppSettingsModal

    @Immutable
    data class ConfirmDeleteBlockList(
        val blockList: BlockList,
    ) : LiteAppSettingsModal
}

/** Immutable UI state rendered across all 9 per-Lite-App Settings screens and modal host. */
@Immutable
data class LiteAppSettingsUiState(
    val isIncognito: Boolean = false,
    val isLoading: Boolean = false,
    val liteAppKey: String? = null,
    val liteAppName: String = "",
    val startUrl: String = "",
    val sandbox: Sandbox = Sandbox.DEFAULT,
    val sandboxId: SandboxId = SandboxId.BuiltIn(sandbox),
    val customSandboxProfile: CustomSandboxProfile? = null,
    val customProfiles: List<CustomSandboxProfile> = emptyList(),
    val supportsMultiProfile: Boolean = true,
    val sandboxLabels: Map<Sandbox, String> = emptyMap(),
    val disabledSandboxes: Set<Sandbox> = emptySet(),
    val themeColorHex: String? = null,
    val themeHexValidationError: SettingsValidationError? = null,
    val iconFile: File? = null,
    val iconVersion: Long = 0L,
    val isUpdatingIcon: Boolean = false,
    val discoveredPageMetadata: DiscoveredPageMetadata? = null,
    val settings: CoreWebViewSettings = CoreWebViewSettings(),
    val permissions: Permissions = Permissions(),
    val globalDayNightMode: DayNightMode = DayNightMode.SYSTEM,
    val userAgentPresets: List<UserAgentPreset> = emptyList(),
    val userAgentCategory: UserAgentCategoryFilter = UserAgentCategoryFilter.ALL,
    val userAgentSearchQuery: String = "",
    val userAgentPreview: UserAgentPreviewUi? = null,
    val chromeMajorVersion: String = DEFAULT_CHROME_MAJOR_VERSION,
    val allTags: List<Tag> = emptyList(),
    val assignedTagNames: Set<String> = emptySet(),
    val endpointsByRole: Map<EndpointRole, List<Endpoint>> = emptyMap(),
    val endpointTestState: EndpointTestState = EndpointTestState(),
    val blockLists: List<BlockList> = emptyList(),
    val blockedHostCount: Long = 0L,
    val contentBlockerLastFetchedMs: Long = 0L,
    val isSyncingBlockLists: Boolean = false,
    val blockListError: String? = null,
    val installedFonts: List<InstalledFont> = emptyList(),
    val selectedReaderFontPath: String? = null,
    val isDownloadingFonts: Boolean = false,
    val fontDownloadError: String? = null,
    val activeModal: LiteAppSettingsModal? = null,
) {
    val canPersistSettings: Boolean
        get() = !isIncognito && !liteAppKey.isNullOrBlank()

    val effectiveDayNightMode: DayNightMode
        get() = if (settings.dayNightMode == DayNightMode.SYSTEM) globalDayNightMode else settings.dayNightMode

    companion object {
        const val DEFAULT_CHROME_MAJOR_VERSION: String = "131"
    }
}

/** Typed user actions emitted from the 9 per-Lite-App Settings screens and modals. */
sealed interface LiteAppSettingsEvent {
    data object DismissModal : LiteAppSettingsEvent

    // Identity, Icon, Sandbox & Deletion
    data object OpenEditIdentityModal : LiteAppSettingsEvent
    data class UpdateEditIdentityFields(val name: String, val startUrl: String) : LiteAppSettingsEvent
    data class SaveIdentity(val name: String, val startUrl: String) : LiteAppSettingsEvent
    data object OpenIconActionsModal : LiteAppSettingsEvent
    data object RequestPickIconFromDevice : LiteAppSettingsEvent
    data class SaveIconPngBytes(val pngBytes: ByteArray) : LiteAppSettingsEvent {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is SaveIconPngBytes) return false
            return pngBytes.contentEquals(other.pngBytes)
        }

        override fun hashCode(): Int = pngBytes.contentHashCode()
    }
    data object FetchDiscoveredFavicon : LiteAppSettingsEvent
    data object ResetIconToMonogram : LiteAppSettingsEvent
    data object OpenSandboxPicker : LiteAppSettingsEvent
    data class SelectSandbox(val sandbox: Sandbox) : LiteAppSettingsEvent
    data class SelectSandboxId(val sandboxId: SandboxId) : LiteAppSettingsEvent
    data object RequestDeleteLiteApp : LiteAppSettingsEvent
    data object ConfirmDeleteLiteApp : LiteAppSettingsEvent

    // Behavior Settings
    data class SetFullScreen(val enabled: Boolean) : LiteAppSettingsEvent
    data class SetFrameless(val enabled: Boolean) : LiteAppSettingsEvent
    data class SetPullToRefresh(val enabled: Boolean) : LiteAppSettingsEvent
    data class SetJavaScript(val enabled: Boolean) : LiteAppSettingsEvent
    data class SetLoadImages(val enabled: Boolean) : LiteAppSettingsEvent
    data class SetSaveData(val enabled: Boolean) : LiteAppSettingsEvent
    data class SetOpenLinksMode(val mode: OpenLinksMode) : LiteAppSettingsEvent
    data class SetAllowAppLaunches(val enabled: Boolean) : LiteAppSettingsEvent
    data class SetAllowAppInstalls(val enabled: Boolean) : LiteAppSettingsEvent

    // Privacy & Permissions Settings
    data class SetBlockMalware(val enabled: Boolean) : LiteAppSettingsEvent
    data class SetBlockPopups(val enabled: Boolean) : LiteAppSettingsEvent
    data class SetBlockThirdPartyCookies(val enabled: Boolean) : LiteAppSettingsEvent
    data class SetPermission(val category: PermissionCategory, val state: PermissionState) : LiteAppSettingsEvent
    data object ResetAllPermissions : LiteAppSettingsEvent

    // Theme & Appearance Settings
    data class SelectThemeColorHex(val hexColor: String?) : LiteAppSettingsEvent
    data class ApplyCustomThemeColorHex(val rawHex: String) : LiteAppSettingsEvent
    data class SetDayNightMode(val mode: DayNightMode) : LiteAppSettingsEvent
    data class SetAllowDarkening(val enabled: Boolean) : LiteAppSettingsEvent
    data class SetTextZoom(val zoomPercent: Int) : LiteAppSettingsEvent
    data object OpenReaderFontPicker : LiteAppSettingsEvent
    data class SelectReaderFont(val canonicalPath: String?) : LiteAppSettingsEvent
    data object DownloadReaderFonts : LiteAppSettingsEvent
    data class CopyColorHex(val hexColor: String) : LiteAppSettingsEvent

    // User-Agent Settings
    data class SelectUserAgent(val userAgentValue: String) : LiteAppSettingsEvent
    data class SelectUserAgentCategory(val category: UserAgentCategoryFilter) : LiteAppSettingsEvent
    data class UpdateUserAgentSearchQuery(val query: String) : LiteAppSettingsEvent
    data object OpenAddUserAgentPresetModal : LiteAppSettingsEvent
    data class OpenEditUserAgentPresetModal(val preset: UserAgentPreset) : LiteAppSettingsEvent
    data class UpdateEditUserAgentPresetFields(val title: String, val userAgent: String) : LiteAppSettingsEvent
    data class SaveUserAgentPreset(val editingId: Long?, val title: String, val userAgent: String) : LiteAppSettingsEvent
    data class DeleteUserAgentPreset(val preset: UserAgentPreset) : LiteAppSettingsEvent

    // Tags Settings
    data class ToggleTag(val tag: Tag, val assigned: Boolean) : LiteAppSettingsEvent
    data object OpenAddTagModal : LiteAppSettingsEvent
    data class UpdateAddTagName(val name: String) : LiteAppSettingsEvent
    data class CreateAndAssignTag(val rawName: String) : LiteAppSettingsEvent

    // Endpoints Settings
    data class OpenAddEndpointModal(
        val role: EndpointRole,
        val prefillUrl: String = "",
        val prefillName: String = "",
    ) : LiteAppSettingsEvent
    data class OpenEditEndpointModal(val endpoint: Endpoint) : LiteAppSettingsEvent
    data class UpdateEditEndpointFields(val name: String, val url: String, val selector: String) : LiteAppSettingsEvent
    data class SaveEndpoint(
        val role: EndpointRole,
        val editingId: Long?,
        val name: String,
        val url: String,
        val selector: String?,
    ) : LiteAppSettingsEvent
    data class ToggleEndpointEnabled(val endpointId: Long, val enabled: Boolean) : LiteAppSettingsEvent
    data class RequestDeleteEndpoint(val endpoint: Endpoint) : LiteAppSettingsEvent
    data class ConfirmDeleteEndpoint(val endpoint: Endpoint) : LiteAppSettingsEvent
    data class TestEndpoint(val role: EndpointRole, val url: String, val selector: String? = null) : LiteAppSettingsEvent
    data object ClearEndpointTest : LiteAppSettingsEvent
    data class AddDiscoveredFeed(val feedUrl: String) : LiteAppSettingsEvent

    // Content Blocker Catalog Settings
    data object RefreshBlockLists : LiteAppSettingsEvent
    data class ToggleBlockListEnabled(val id: Long, val enabled: Boolean) : LiteAppSettingsEvent
    data object OpenAddBlockListModal : LiteAppSettingsEvent
    data class UpdateAddBlockListFields(val name: String, val url: String) : LiteAppSettingsEvent
    data object SubmitAddBlockList : LiteAppSettingsEvent
    data class RequestDeleteBlockList(val blockList: BlockList) : LiteAppSettingsEvent
    data class ConfirmDeleteBlockList(val blockList: BlockList) : LiteAppSettingsEvent
    data object DismissBlockListError : LiteAppSettingsEvent
}

/** One-shot side effects emitted by `LiteAppSettingsViewModel` for `BrowserActivity` coordination. */
sealed interface LiteAppSettingsEffect {
    data class NotifyBrowserChanged(val reloadWebView: Boolean) : LiteAppSettingsEffect
    data class RelaunchInSandbox(val request: LiteAppLaunchRequest) : LiteAppSettingsEffect
    data object LiteAppDeleted : LiteAppSettingsEffect
    data object LaunchIconPicker : LiteAppSettingsEffect
    data class CopyToClipboard(val text: String) : LiteAppSettingsEffect
    data class ShowToast(val key: SettingsToastKey, val arg: String? = null) : LiteAppSettingsEffect
}
