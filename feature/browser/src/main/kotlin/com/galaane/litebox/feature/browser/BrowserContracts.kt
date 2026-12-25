package com.galaane.litebox.feature.browser

import androidx.compose.runtime.Immutable
import com.galaane.litebox.core.domain.userscripts.StoredUserScript
import com.galaane.litebox.core.model.CoreWebViewSettings
import com.galaane.litebox.core.model.CustomSandboxProfile
import com.galaane.litebox.core.model.DayNightMode
import com.galaane.litebox.core.model.EffectiveUserAgentSource
import com.galaane.litebox.core.model.Endpoint
import com.galaane.litebox.core.model.LiteApp
import com.galaane.litebox.core.model.LiteAppLaunchRequest
import com.galaane.litebox.core.model.Permissions
import com.galaane.litebox.core.model.Sandbox
import com.galaane.litebox.core.model.SandboxId
import com.galaane.litebox.core.model.SandboxPolicy
import com.galaane.litebox.core.model.ToolbarPosition
import com.galaane.litebox.core.model.UserAgentCategoryFilter
import com.galaane.litebox.core.model.UserAgentPreset
import com.galaane.litebox.core.webview.PageBlockReason
import com.galaane.litebox.core.webview.WebNavigationError
import com.galaane.litebox.feature.browser.navigation.BrowserRoute
import uniffi.litebox_core.UserScriptRecord
import uniffi.litebox_core.UserScriptRunAt
import java.io.File

/** Identifies whether a WebView callback or command targets the primary or popup `CoreWebView`. */
enum class WebViewTarget {
    MAIN,
    POPUP,
}

/** Renderer process crash state prompting user recovery (`Reload Page` or `Restart Window`). */
@Immutable
data class RendererCrashUiState(
    val failingUrl: String?,
    val target: WebViewTarget,
)

/** Unified UI slice for either the primary or secondary popup `CoreWebView` surface. */
@Immutable
data class WebSurfaceUiState(
    val url: String = "",
    val title: String = "",
    val canGoBack: Boolean = false,
    val canGoForward: Boolean = false,
    val isLoading: Boolean = false,
    val progress: Int = 0,
    val lastFailedUrl: String? = null,
    val errorOverlay: WebNavigationError? = null,
    val blockedReason: PageBlockReason? = null,
    val rendererCrash: RendererCrashUiState? = null,
    val hasLoadedAnyPage: Boolean = false,
)

/** Resource-free toast message identifiers mapped to localized `R.string.*` by the host Activity. */
enum class BrowserToastKey {
    URL_COPIED,
    BOOKMARK_ADDED,
    BOOKMARK_ALREADY_EXISTS,
    BOOKMARK_INVALID,
    BOOKMARK_INCOGNITO_DISABLED,
    USERSCRIPT_INCOGNITO_DISABLED,
    USERSCRIPT_INSTALLED,
    USERSCRIPT_INSTALL_FAILED,
    USERSCRIPT_INVALID_URL,
    PERMISSION_DENIED_LOCATION,
    PERMISSION_DENIED_FILES,
    PERMISSION_DENIED_AUDIO_VIDEO,
    DOWNLOAD_COMPLETED,
    DOWNLOAD_FAILED,
    EXTERNAL_BROWSER_UNAVAILABLE,
    INVALID_URL,
    SEARCH_INVALID,
    MULTI_PROFILE_UNSUPPORTED_INCOGNITO,
    SITE_CONTAINED,
    SESSION_WIPED,
    BIOMETRIC_LOCK_REQUIRED,
    OPERATION_FAILED,
}

/** Passive page metadata captured on main-frame loads to power 1-tap Settings suggestions. */
@Immutable
data class DiscoveredPageMetadata(
    val pageUrl: String,
    val faviconUrl: String?,
    val themeColorHex: String?,
    val feedUrls: List<String>,
)

/** Immutable single source of truth rendered by `BrowserActivity`, drawers, toolbar, and dialogs. */
@Immutable
data class BrowserUiState(
    val isInitialized: Boolean = false,
    val hasSavedLiteApp: Boolean = false,
    val isIncognito: Boolean = false,
    val canPersistSettings: Boolean = hasSavedLiteApp && !isIncognito,
    val liteAppKey: String? = null,
    val liteAppName: String = "",
    val startUrl: String? = null,
    val themeColorHex: String? = null,
    val sandbox: Sandbox = Sandbox.DEFAULT,
    val primaryHostEtldPlusOne: String? = null,
    val settings: CoreWebViewSettings = CoreWebViewSettings(),
    val permissions: Permissions = Permissions(),
    val globalDayNightMode: DayNightMode = DayNightMode.SYSTEM,
    val effectiveDayNightMode: DayNightMode = DayNightMode.SYSTEM,
    val toolbarPosition: ToolbarPosition = ToolbarPosition.TOP,
    val gesturesEnabled: Boolean = false,
    val main: WebSurfaceUiState = WebSurfaceUiState(),
    val popup: WebSurfaceUiState? = null,
    val blockedResourceCount: Int = 0,
    val html5Fullscreen: Boolean = false,
    val isUrlBarEditing: Boolean = false,
    val findInPageVisible: Boolean = false,
    val findTarget: WebViewTarget = WebViewTarget.MAIN,
    val findQuery: String = "",
    val findActiveOrdinal: Int = 0,
    val findMatchCount: Int = 0,
    val findDoneCounting: Boolean = true,
    val bookmarks: List<Endpoint> = emptyList(),
    val searchEndpoint: Endpoint? = null,
    val userscriptsVisible: Boolean = true,
    val compatibleScripts: List<StoredUserScript> = emptyList(),
    val attachedScriptFiles: Set<String> = emptySet(),
    val matchingPageScripts: List<StoredUserScript> = emptyList(),
    val pendingInstallUserScriptUrl: String? = null,
    val isReaderArticleReady: Boolean = false,
    val activeDialog: BrowserDialogState? = null,
    val iconFile: File? = null,
    val iconVersion: Long = 0L,
    val discoveredPageMetadata: DiscoveredPageMetadata? = null,
    val currentRoute: BrowserRoute = BrowserRoute.Web,
    val sandboxLabels: Map<Sandbox, String> = emptyMap(),
    val disabledSandboxes: Set<Sandbox> = emptySet(),
    val isCurrentUrlReaderEligible: Boolean = false,
    val userAgentPresets: List<UserAgentPreset> = emptyList(),
    val activeEffectiveUserAgentSource: EffectiveUserAgentSource = EffectiveUserAgentSource.BaseProfile,
    val sandboxId: SandboxId = SandboxId.BuiltIn(sandbox),
    val customSandboxProfile: CustomSandboxProfile? = null,
    val sandboxPolicy: SandboxPolicy = SandboxPolicy(sandboxId = sandboxId),
    val isSandboxLocked: Boolean = false,
    val isBiometricHardwareUnavailable: Boolean = false,
    val customProfiles: List<CustomSandboxProfile> = emptyList(),
    val domainRuleCount: Int = 0,
    val supportsMultiProfile: Boolean = true,
    val launchedExplicitlyByKey: Boolean = false,
) {
    val popupVisible: Boolean get() = popup != null
    val displayedUrl: String get() = popup?.url ?: main.url
    val displayedTitle: String get() = popup?.title ?: main.title
    val displayedCanGoBack: Boolean get() = popup?.canGoBack ?: main.canGoBack
    val displayedCanGoForward: Boolean get() = popup?.canGoForward ?: main.canGoForward
    val displayedProgress: Int get() = popup?.progress ?: main.progress
    val displayedIsLoading: Boolean get() = popup?.isLoading ?: main.isLoading
    val activeTarget: WebViewTarget get() = if (popup != null) WebViewTarget.POPUP else WebViewTarget.MAIN
    val canSwitchSandbox: Boolean get() = hasSavedLiteApp
    val activeErrorOverlay: WebNavigationError? get() = if (popup != null) popup.errorOverlay else main.errorOverlay
    val activeBlockedReason: PageBlockReason? get() = if (popup != null) popup.blockedReason else main.blockedReason
    val activeBlockedUrl: String?
        get() = if (popup != null) {
            popup.lastFailedUrl ?: popup.url.takeIf { it.isNotBlank() }
        } else {
            main.lastFailedUrl ?: main.url.takeIf { it.isNotBlank() }
        }
    val activeRendererCrash: RendererCrashUiState? get() = if (popup != null) popup.rendererCrash else main.rendererCrash
}

/** One-shot side effects consumed by `BrowserActivity` and `NavHost`. */
sealed interface BrowserEffect {
    data class LoadWebUrl(val target: WebViewTarget, val url: String) : BrowserEffect
    data class LoadOmniboxInput(val rawInput: String) : BrowserEffect
    data class WebGoBack(val target: WebViewTarget) : BrowserEffect
    data class WebGoForward(val target: WebViewTarget) : BrowserEffect
    data class WebReload(val target: WebViewTarget) : BrowserEffect
    data class WebStopLoading(val target: WebViewTarget) : BrowserEffect
    data object ClosePopupWindow : BrowserEffect
    data class ApplyWebSettings(val settings: CoreWebViewSettings, val reload: Boolean = false) : BrowserEffect
    data class UpdateWebPermissions(val permissions: Permissions) : BrowserEffect
    data class UpdateWebUserScripts(val records: List<UserScriptRecord>) : BrowserEffect
    data class RunMatchingUserScripts(val runAt: UserScriptRunAt, val url: String) : BrowserEffect
    data class StartFindInPage(val target: WebViewTarget, val query: String) : BrowserEffect
    data class FindNext(val target: WebViewTarget, val forward: Boolean) : BrowserEffect
    data class ClearFindMatches(val target: WebViewTarget) : BrowserEffect
    data class RetryFailedNavigation(val target: WebViewTarget) : BrowserEffect
    data object ExitHtml5FullScreen : BrowserEffect
    data class NavigateTo(val route: BrowserRoute) : BrowserEffect
    data object PopNavBackStack : BrowserEffect
    data object PopToWebRoute : BrowserEffect
    data object CloseDrawers : BrowserEffect
    data object OpenStartDrawer : BrowserEffect
    data class CopyToClipboard(val url: String) : BrowserEffect
    data class ShareUrl(val url: String, val title: String?) : BrowserEffect
    data class OpenExternalBrowser(val url: String) : BrowserEffect
    data class PinShortcut(val liteApp: LiteApp) : BrowserEffect
    data object OpenMoreSettings : BrowserEffect
    data object MinimizeToHome : BrowserEffect
    data class PrintPage(val target: WebViewTarget) : BrowserEffect
    data class RelaunchInSandbox(val launchRequest: LiteAppLaunchRequest) : BrowserEffect
    data class RelaunchUrlInIncognito(val url: String) : BrowserEffect
    data class RerouteToIncognitoAndFinish(val url: String?) : BrowserEffect
    data class OpenAdminSandboxPolicy(val sandboxRouteKey: String) : BrowserEffect
    data object WipeActiveEphemeralSession : BrowserEffect
    data object TriggerBiometricUnlock : BrowserEffect
    data class RestartWindow(val url: String? = null) : BrowserEffect
    data object FinishTask : BrowserEffect
    data class TriggerDownload(val target: WebViewTarget, val url: String, val mimeType: String? = null) : BrowserEffect
    data class OpenContentUri(val contentUriString: String, val mimeType: String) : BrowserEffect
    data class ShareContentUri(val contentUriString: String, val mimeType: String, val filename: String) : BrowserEffect
    data class ShowToastMessageRes(val key: BrowserToastKey, val formatArg: String? = null) : BrowserEffect
}

/** Typed user actions emitted by browser toolbars, drawers, error overlay, and modal dialogs. */
sealed interface BrowserEvent {
    // Navigation & Page Controls
    data object GoBack : BrowserEvent
    data object GoForward : BrowserEvent
    data object Reload : BrowserEvent
    data object StopLoading : BrowserEvent
    data object ClosePopup : BrowserEvent
    data object RetryFailedNavigation : BrowserEvent
    data object ReloadCrashedRenderer : BrowserEvent
    data object RestartWindow : BrowserEvent

    // Inline URL Bar
    data object OpenUrlBarEdit : BrowserEvent
    data object CloseUrlBarEdit : BrowserEvent
    data class SubmitUrlBarInput(val rawInput: String) : BrowserEvent

    // Find in Page
    data object OpenFindInPage : BrowserEvent
    data class UpdateFindQuery(val query: String) : BrowserEvent
    data class FindNext(val forward: Boolean) : BrowserEvent
    data object CloseFindInPage : BrowserEvent

    // Bookmarks Drawer
    data object OpenBookmarksDrawer : BrowserEvent
    data class OpenBookmark(val url: String) : BrowserEvent
    data object PromptAddBookmark : BrowserEvent
    data class ConfirmAddBookmark(val title: String, val url: String) : BrowserEvent
    data class DeleteBookmark(val endpointId: Long) : BrowserEvent

    // Quick Settings Toggles & Zoom
    data class SetFrameless(val enabled: Boolean) : BrowserEvent
    data class SetFullScreen(val enabled: Boolean) : BrowserEvent
    data object CycleDayNightMode : BrowserEvent
    data class SetDayNightMode(val mode: DayNightMode) : BrowserEvent
    data class SetBlockMalware(val enabled: Boolean) : BrowserEvent
    data class SetBlockPopups(val enabled: Boolean) : BrowserEvent
    data class SetDesktopMode(val enabled: Boolean) : BrowserEvent
    data class SetTextZoom(val zoomPercent: Int) : BrowserEvent

    // Quick Settings Navigation & Actions
    data object OpenLiteAppSettings : BrowserEvent
    data object OpenMoreSettings : BrowserEvent
    data object MinimizeToHome : BrowserEvent
    data object CloseLiteApp : BrowserEvent
    data object ShareCurrentPage : BrowserEvent
    data object CopyCurrentUrl : BrowserEvent
    data object AddToHomeScreen : BrowserEvent
    data object OpenCurrentInBrowser : BrowserEvent
    data object OpenSearchPrompt : BrowserEvent
    data class SubmitSearchQuery(val query: String) : BrowserEvent
    data object OpenReaderMode : BrowserEvent
    data object PrintCurrentPage : BrowserEvent
    data object OpenSandboxPicker : BrowserEvent
    data class SelectSandbox(val sandbox: Sandbox) : BrowserEvent
    data class SelectSandboxId(val sandboxId: SandboxId) : BrowserEvent
    data object OpenBlockedUrlInIncognito : BrowserEvent
    data object OpenSandboxPolicySettings : BrowserEvent
    data object RequestContainCurrentSite : BrowserEvent
    data class ConfirmContainCurrentSite(val hostPattern: String, val targetSandboxId: SandboxId) : BrowserEvent
    data object WipeEphemeralSessionNow : BrowserEvent
    data object LockSandboxNow : BrowserEvent
    data object RequestUnlockSandbox : BrowserEvent
    data object OpenUserAgentPicker : BrowserEvent
    data class SelectQuickUserAgent(val userAgent: String) : BrowserEvent
    data class UpdateQuickUserAgentSearch(val query: String) : BrowserEvent
    data class SelectQuickUserAgentCategory(val category: UserAgentCategoryFilter) : BrowserEvent

    // UserScripts
    data class ToggleUserScriptAttached(val fileName: String, val attached: Boolean) : BrowserEvent
    data object PromptInstallPendingUserScript : BrowserEvent
    data class ConfirmInstallUserScript(val url: String) : BrowserEvent

    // Context Menu Actions
    data class ContextMenuOpenInApp(val url: String) : BrowserEvent
    data class ContextMenuOpenInBrowser(val url: String) : BrowserEvent
    data class ContextMenuOpenReader(val url: String) : BrowserEvent
    data class ContextMenuCopyUrl(val url: String) : BrowserEvent
    data class ContextMenuShareUrl(val url: String) : BrowserEvent
    data class ContextMenuSaveImage(val url: String) : BrowserEvent

    // Modal Submit & Dismiss Actions
    data class SubmitHttpAuth(val requestId: Long, val username: String, val password: String) : BrowserEvent
    data class CancelHttpAuth(val requestId: Long) : BrowserEvent
    data class SubmitSslDecision(
        val requestId: Long,
        val remember: Boolean,
        val ttlSeconds: Long = BrowserDialogState.SslWarning.DEFAULT_TTL_SECONDS,
    ) : BrowserEvent
    data class CancelSslWarning(val requestId: Long) : BrowserEvent
    data class RespondSitePermission(val requestId: Long, val granted: Boolean, val remember: Boolean) : BrowserEvent
    data class ConfirmDownload(val requestId: Long, val filename: String, val mimeType: String) : BrowserEvent
    data class OpenDownloadInExternalBrowser(val requestId: Long, val url: String) : BrowserEvent
    data class CancelDownload(val requestId: Long) : BrowserEvent
    data class OpenIncognitoDownload(val contentUriString: String, val mimeType: String) : BrowserEvent
    data class ShareIncognitoDownload(val contentUriString: String, val mimeType: String, val filename: String) : BrowserEvent
    data object ConfirmExitTask : BrowserEvent
    data object DismissDialog : BrowserEvent

    // Reader inline link navigation
    data class OpenReaderLinkInWeb(val url: String) : BrowserEvent
}
