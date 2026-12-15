package ai.id.vasperalabs.litebox.feature.admin.create

import androidx.compose.runtime.Immutable
import ai.id.vasperalabs.litebox.core.model.CustomSandboxProfile
import ai.id.vasperalabs.litebox.core.model.LiteAppLaunchRequest
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.feature.admin.AdminToastKey

/** Discovered RSS/Atom feed option presented on `CreateLiteAppScreen`. */
@Immutable
data class DiscoveredFeedChoiceUi(
    val url: String,
    val selected: Boolean = true,
)

/** In-window modal dialogs owned by [CreateLiteAppViewModel]. */
sealed interface CreateLiteAppModal {
    @Immutable
    data class ThemeColorPicker(val hexInputError: String? = null) : CreateLiteAppModal

    data object SandboxPicker : CreateLiteAppModal

    @Immutable
    data class ConfirmDuplicateUrl(
        val existingLiteAppKey: String,
        val existingName: String,
        val normalizedUrl: String,
    ) : CreateLiteAppModal
}

/** Immutable UI state rendered by `CreateLiteAppScreen` and `CreateLiteAppModalContent`. */
@Immutable
data class CreateLiteAppUiState(
    val urlInput: String = "",
    val nameInput: String = "",
    val themeColorHex: String? = null,
    val discoveredPageColorHex: String? = null,
    val selectedSandbox: Sandbox = Sandbox.DEFAULT,
    val sandboxLabels: Map<Sandbox, String> = emptyMap(),
    val disabledSandboxes: Set<Sandbox> = emptySet(),
    val selectedSandboxId: SandboxId = SandboxId.BuiltIn(selectedSandbox),
    val customProfiles: List<CustomSandboxProfile> = emptyList(),
    val supportsMultiProfile: Boolean = true,
    val addToHomeScreen: Boolean = true,
    val iconCandidates: List<String> = emptyList(),
    val selectedIconUrl: String? = null,
    val pendingIconPngBytes: ByteArray? = null,
    val discoveredFeeds: List<DiscoveredFeedChoiceUi> = emptyList(),
    val prefilledSearchUrl: String? = null,
    val isDiscovering: Boolean = false,
    val isSaving: Boolean = false,
    val discoveryNotice: String? = null,
    val urlError: String? = null,
    val nameError: String? = null,
    val activeModal: CreateLiteAppModal? = null,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is CreateLiteAppUiState) return false
        return urlInput == other.urlInput &&
            nameInput == other.nameInput &&
            themeColorHex == other.themeColorHex &&
            discoveredPageColorHex == other.discoveredPageColorHex &&
            selectedSandbox == other.selectedSandbox &&
            sandboxLabels == other.sandboxLabels &&
            disabledSandboxes == other.disabledSandboxes &&
            selectedSandboxId == other.selectedSandboxId &&
            customProfiles == other.customProfiles &&
            supportsMultiProfile == other.supportsMultiProfile &&
            addToHomeScreen == other.addToHomeScreen &&
            iconCandidates == other.iconCandidates &&
            selectedIconUrl == other.selectedIconUrl &&
            pendingIconPngBytes.contentEquals(other.pendingIconPngBytes) &&
            discoveredFeeds == other.discoveredFeeds &&
            prefilledSearchUrl == other.prefilledSearchUrl &&
            isDiscovering == other.isDiscovering &&
            isSaving == other.isSaving &&
            discoveryNotice == other.discoveryNotice &&
            urlError == other.urlError &&
            nameError == other.nameError &&
            activeModal == other.activeModal
    }

    override fun hashCode(): Int {
        var result = urlInput.hashCode()
        result = 31 * result + nameInput.hashCode()
        result = 31 * result + (themeColorHex?.hashCode() ?: 0)
        result = 31 * result + (discoveredPageColorHex?.hashCode() ?: 0)
        result = 31 * result + selectedSandbox.hashCode()
        result = 31 * result + sandboxLabels.hashCode()
        result = 31 * result + disabledSandboxes.hashCode()
        result = 31 * result + selectedSandboxId.hashCode()
        result = 31 * result + customProfiles.hashCode()
        result = 31 * result + supportsMultiProfile.hashCode()
        result = 31 * result + addToHomeScreen.hashCode()
        result = 31 * result + iconCandidates.hashCode()
        result = 31 * result + (selectedIconUrl?.hashCode() ?: 0)
        result = 31 * result + (pendingIconPngBytes?.contentHashCode() ?: 0)
        result = 31 * result + discoveredFeeds.hashCode()
        result = 31 * result + (prefilledSearchUrl?.hashCode() ?: 0)
        result = 31 * result + isDiscovering.hashCode()
        result = 31 * result + isSaving.hashCode()
        result = 31 * result + (discoveryNotice?.hashCode() ?: 0)
        result = 31 * result + (urlError?.hashCode() ?: 0)
        result = 31 * result + (nameError?.hashCode() ?: 0)
        result = 31 * result + (activeModal?.hashCode() ?: 0)
        return result
    }
}

/** User events dispatched from `CreateLiteAppScreen` and `CreateLiteAppModalContent`. */
sealed interface CreateLiteAppEvent {
    data class PrepareCreateForm(
        val prefillName: String? = null,
        val prefillUrl: String? = null,
        val prefillThemeColorHex: String? = null,
        val prefillSearchUrl: String? = null,
        val prefillFeedUrl: String? = null,
    ) : CreateLiteAppEvent

    data class UpdateUrlInput(val url: String) : CreateLiteAppEvent
    data object DiscoverPageMetadata : CreateLiteAppEvent
    data class UpdateNameInput(val name: String) : CreateLiteAppEvent
    data object OpenThemeColorPicker : CreateLiteAppEvent
    data class SelectThemeColorHex(val hex: String?) : CreateLiteAppEvent
    data class ApplyCustomThemeColorHex(val rawHex: String) : CreateLiteAppEvent
    data object OpenSandboxPicker : CreateLiteAppEvent
    data class SelectSandbox(val sandbox: Sandbox) : CreateLiteAppEvent
    data class SelectSandboxId(val sandboxId: SandboxId) : CreateLiteAppEvent
    data object ToggleAddToHomeScreen : CreateLiteAppEvent
    data class SelectDiscoveredIcon(val url: String) : CreateLiteAppEvent
    data object RequestPickLocalIcon : CreateLiteAppEvent

    data class OnLocalIconPicked(val pngBytes: ByteArray) : CreateLiteAppEvent {
        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is OnLocalIconPicked) return false
            return pngBytes.contentEquals(other.pngBytes)
        }

        override fun hashCode(): Int = pngBytes.contentHashCode()
    }

    data object OnLocalIconPickFailed : CreateLiteAppEvent
    data object ResetIconToMonogram : CreateLiteAppEvent
    data class ToggleDiscoveredFeed(val url: String) : CreateLiteAppEvent
    data class SubmitCreate(val openAfterCreate: Boolean = false) : CreateLiteAppEvent
    data class ConfirmDuplicateCreateAnyway(val openAfterCreate: Boolean = false) : CreateLiteAppEvent
    data class OpenExistingDuplicate(val liteAppKey: String) : CreateLiteAppEvent
    data object DismissModal : CreateLiteAppEvent
}

/** One-shot side effects emitted by [CreateLiteAppViewModel] for `AdminActivity` coordination. */
sealed interface CreateLiteAppEffect {
    data object LaunchLocalIconPicker : CreateLiteAppEffect
    data object NavigateBackToHome : CreateLiteAppEffect
    data class LaunchLiteApp(val request: LiteAppLaunchRequest) : CreateLiteAppEffect
    data object NotifyHomeChanged : CreateLiteAppEffect
    data class ShowToast(val key: AdminToastKey, val arg: String? = null) : CreateLiteAppEffect
}
