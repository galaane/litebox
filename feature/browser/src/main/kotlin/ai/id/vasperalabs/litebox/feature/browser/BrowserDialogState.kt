package ai.id.vasperalabs.litebox.feature.browser

import androidx.compose.runtime.Immutable
import ai.id.vasperalabs.litebox.core.model.CustomSandboxProfile
import ai.id.vasperalabs.litebox.core.model.PermissionCategory
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.model.UserAgentCategoryFilter
import ai.id.vasperalabs.litebox.core.model.UserAgentPreset
import ai.id.vasperalabs.litebox.core.webview.DownloadRequest
import ai.id.vasperalabs.litebox.core.webview.SslCertificateInfo
import ai.id.vasperalabs.litebox.core.webview.WebHitTestTarget

/** Sealed state model for all in-window browser modal dialogs and bottom sheets. */
@Immutable
sealed interface BrowserDialogState {
    /** HTTP Basic/Digest authentication challenge keyed by [requestId]. */
    @Immutable
    data class HttpAuth(
        val requestId: Long,
        val host: String,
        val realm: String,
    ) : BrowserDialogState

    /** Untrusted TLS certificate warning keyed by [requestId]; never permits permanent overrides. */
    @Immutable
    data class SslWarning(
        val requestId: Long,
        val info: SslCertificateInfo,
        val canRememberOverride: Boolean,
    ) : BrowserDialogState {
        companion object {
            /** Finite TLS override durations in seconds (`15m`, `30m`, `1h`, `3h`, `6h`, `1d`, `7d`). */
            val ALLOWED_TTL_SECONDS: List<Long> = listOf(
                900L,
                1_800L,
                3_600L,
                10_800L,
                21_600L,
                86_400L,
                604_800L,
            )

            /** Default finite TLS override TTL (`3h` = `10_800` seconds). */
            const val DEFAULT_TTL_SECONDS: Long = 10_800L
        }
    }

    /** Runtime site permission prompt (`LOCATION`, `FILES`, or `AUDIO_VIDEO`) keyed by [requestId]. */
    @Immutable
    data class SitePermission(
        val requestId: Long,
        val category: PermissionCategory,
        val resources: List<String>,
        val originOrLabel: String,
        val canRememberForLiteApp: Boolean,
    ) : BrowserDialogState

    /** HTTP(S) download confirmation sheet keyed by [requestId]. */
    @Immutable
    data class DownloadConfirm(
        val requestId: Long,
        val request: DownloadRequest,
    ) : BrowserDialogState

    /** Completion modal for ephemeral `:incognito` downloads exposed strictly via `AppFileProvider`. */
    @Immutable
    data class IncognitoDownloadReady(
        val filename: String,
        val mimeType: String,
        val contentUriString: String,
    ) : BrowserDialogState

    /** Long-press hit-test context menu for images and links. */
    @Immutable
    data class WebContextMenu(
        val target: WebHitTestTarget,
        val canOpenInApp: Boolean,
        val canOpenExternalOrReaderOrShare: Boolean,
        val canSaveImage: Boolean,
    ) : BrowserDialogState

    /** Two-tier sandbox and custom container isolation picker sheet. */
    @Immutable
    data class SandboxPicker(
        val currentSandbox: Sandbox,
        val customLabels: Map<Sandbox, String>,
        val disabledSandboxes: Set<Sandbox> = emptySet(),
        val currentSandboxId: SandboxId = SandboxId.BuiltIn(currentSandbox),
        val customProfiles: List<CustomSandboxProfile> = emptyList(),
        val supportsMultiProfile: Boolean = true,
    ) : BrowserDialogState

    /** In-window prompt binding the active site's host/domain pattern to a container. */
    @Immutable
    data class ContainSitePrompt(
        val hostPattern: String,
        val currentSandboxId: SandboxId,
        val canContainLiteAppTogether: Boolean,
        val customLabels: Map<Sandbox, String> = emptyMap(),
        val disabledSandboxes: Set<Sandbox> = emptySet(),
        val customProfiles: List<CustomSandboxProfile> = emptyList(),
        val supportsMultiProfile: Boolean = true,
        val wildcardPattern: String? = null,
    ) : BrowserDialogState

    /** Two-tap exit confirmation overlay rendered in-window so hardware Back hits Tier #8 cleanly. */
    @Immutable
    data class ExitConfirm(
        val liteAppName: String,
    ) : BrowserDialogState

    /** Quick Search endpoint prompt expanding `%s` with UTF-8 RFC 3986 percent-encoding. */
    @Immutable
    data class SearchEndpoint(
        val endpointName: String,
        val templateUrl: String,
    ) : BrowserDialogState

    /** Add Bookmark dialog for saved non-Incognito Lite-Apps. */
    @Immutable
    data class AddBookmark(
        val defaultTitle: String,
        val url: String,
    ) : BrowserDialogState

    /** Confirmation dialog before downloading and validating a `.user.js` file. */
    @Immutable
    data class InstallUserScript(
        val url: String,
    ) : BrowserDialogState

    /** In-window session User-Agent preset picker modal (ephemeral in `:incognito` / unsaved tabs). */
    @Immutable
    data class UserAgentPicker(
        val selectedUserAgent: String,
        val desktopMode: Boolean,
        val presets: List<UserAgentPreset>,
        val searchQuery: String = "",
        val selectedCategory: UserAgentCategoryFilter = UserAgentCategoryFilter.ALL,
    ) : BrowserDialogState
}
