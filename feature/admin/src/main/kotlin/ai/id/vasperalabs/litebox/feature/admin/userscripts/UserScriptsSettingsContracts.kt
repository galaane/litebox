package ai.id.vasperalabs.litebox.feature.admin.userscripts

import androidx.compose.runtime.Immutable
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.feature.admin.AdminToastKey
import uniffi.litebox_core.UserScriptRunAt

/** UI projection of one installed `.user.js` file paired with its parsed header metadata and Lite-App attachments. */
@Immutable
data class UserScriptItemUi(
    val fileName: String,
    val displayName: String,
    val version: String?,
    val runAt: UserScriptRunAt,
    val matchPatterns: List<String>,
    val isCompatible: Boolean,
    val assignedLiteAppKeys: Set<String>,
)

/** Selectable Lite-App target shown inside UserScript attachment modals. */
@Immutable
data class LiteAppOptionUi(
    val key: String,
    val name: String,
    val sandbox: Sandbox,
)

/** Immutable UI state rendered by `UserScriptsSettingsScreen`. */
@Immutable
data class UserScriptsUiState(
    val isLoading: Boolean = true,
    val userscriptsVisible: Boolean = true,
    val scripts: List<UserScriptItemUi> = emptyList(),
    val allLiteApps: List<LiteAppOptionUi> = emptyList(),
    val activeModal: UserScriptsSettingsModal? = null,
)

/** In-window modal dialogs owned by `UserScriptsSettingsViewModel` and rendered by `AdminModalHost`. */
sealed interface UserScriptsSettingsModal {
    @Immutable
    data class CreateScript(
        val nameDraft: String = "",
        val matchDraft: String = "https://*/*",
        val openEditorAfterCreate: Boolean = true,
        val error: String? = null,
        val isSaving: Boolean = false,
    ) : UserScriptsSettingsModal

    @Immutable
    data class ManageLiteAppAssignments(
        val fileName: String,
        val displayName: String,
        val selectedKeys: Set<String>,
        val isSaving: Boolean = false,
    ) : UserScriptsSettingsModal

    @Immutable
    data class ConfirmDeleteScript(
        val fileName: String,
        val displayName: String,
        val attachedCount: Int,
    ) : UserScriptsSettingsModal

    @Immutable
    data class InstallFromUrl(
        val urlDraft: String = "",
        val isFetching: Boolean = false,
        val error: String? = null,
    ) : UserScriptsSettingsModal

    @Immutable
    data class ReviewExternalScript(
        val suggestedFileName: String?,
        val rawSource: String,
        val parsedDisplayName: String,
        val parsedVersion: String?,
        val runAt: UserScriptRunAt,
        val matchPatterns: List<String>,
        val isCompatible: Boolean,
        val attachTargets: List<LiteAppOptionUi>,
        val selectedAttachKeys: Set<String>,
        val isSaving: Boolean = false,
        val error: String? = null,
    ) : UserScriptsSettingsModal
}

/** User events dispatched from `UserScriptsSettingsScreen`, its modals, and `AdminActivity` external intake. */
sealed interface UserScriptsSettingsEvent {
    data object DismissModal : UserScriptsSettingsEvent
    data class ToggleUserscriptsVisible(val visible: Boolean) : UserScriptsSettingsEvent

    data object OpenCreateScript : UserScriptsSettingsEvent
    data class UpdateCreateScriptDraft(
        val name: String? = null,
        val matchPattern: String? = null,
        val openEditorAfterCreate: Boolean? = null,
    ) : UserScriptsSettingsEvent
    data object ConfirmCreateScript : UserScriptsSettingsEvent

    data class OpenManageAssignments(val fileName: String) : UserScriptsSettingsEvent
    data class ToggleAssignmentTarget(val liteAppKey: String) : UserScriptsSettingsEvent
    data object SaveAssignments : UserScriptsSettingsEvent

    data class RequestDeleteScript(val fileName: String) : UserScriptsSettingsEvent
    data object ConfirmDeleteScript : UserScriptsSettingsEvent

    data object RequestImportLocalScript : UserScriptsSettingsEvent
    data class ImportExternalUri(val uriString: String) : UserScriptsSettingsEvent

    data object OpenInstallFromUrl : UserScriptsSettingsEvent
    data class UpdateInstallUrlDraft(val url: String) : UserScriptsSettingsEvent
    data object ConfirmFetchInstallFromUrl : UserScriptsSettingsEvent

    data class PresentExternalScriptReview(
        val suggestedFileName: String?,
        val rawSource: String,
    ) : UserScriptsSettingsEvent
    data class ToggleExternalReviewTarget(val liteAppKey: String) : UserScriptsSettingsEvent
    data object ConfirmReviewInstall : UserScriptsSettingsEvent

    data object OpenLibrary : UserScriptsSettingsEvent
}

/** One-shot side effects emitted by `UserScriptsSettingsViewModel` for `AdminActivity` coordination. */
sealed interface UserScriptsSettingsEffect {
    data object OpenLocalScriptPicker : UserScriptsSettingsEffect
    data class NavigateToEditor(val fileName: String) : UserScriptsSettingsEffect
    data object NavigateToLibrary : UserScriptsSettingsEffect
    data object NotifyScriptsChanged : UserScriptsSettingsEffect
    data class ShowToast(val key: AdminToastKey, val arg: String? = null) : UserScriptsSettingsEffect
}
