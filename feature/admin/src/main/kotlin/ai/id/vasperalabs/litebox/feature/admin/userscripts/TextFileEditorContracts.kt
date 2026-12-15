package ai.id.vasperalabs.litebox.feature.admin.userscripts

import androidx.compose.runtime.Immutable
import ai.id.vasperalabs.litebox.feature.admin.AdminToastKey
import uniffi.litebox_core.UserScriptRunAt

/** In-window confirmation dialog owned by `TextFileEditorViewModel` and rendered by `AdminModalHost`. */
sealed interface TextFileEditorModal {
    @Immutable
    data class ConfirmDiscardEditorChanges(
        val fileName: String,
    ) : TextFileEditorModal
}

/** Immutable UI state rendered by `TextFileEditorScreen`, tracking dirty state and Rust validation results. */
@Immutable
data class TextFileEditorUiState(
    val fileName: String = "",
    val displayName: String = "",
    val content: String = "",
    val savedContent: String = "",
    val isLoading: Boolean = false,
    val isSaving: Boolean = false,
    val loadError: String? = null,
    val isCompatible: Boolean = true,
    val parseError: String? = null,
    val parsedRunAt: UserScriptRunAt? = null,
    val matchCount: Int = 0,
    val activeModal: TextFileEditorModal? = null,
) {
    /** `true` when editor buffer differs from disk-backed [savedContent] and no [loadError] occurred. */
    val isDirty: Boolean
        get() = content != savedContent && loadError == null
}

/** User events dispatched from `TextFileEditorScreen` and its discard confirmation modal. */
sealed interface TextFileEditorEvent {
    data object DismissModal : TextFileEditorEvent
    data class LoadEditor(val fileName: String) : TextFileEditorEvent
    data class UpdateEditorContent(val content: String) : TextFileEditorEvent
    data object SaveEditor : TextFileEditorEvent
    data object RequestCloseEditor : TextFileEditorEvent
    data object ConfirmDiscardEditor : TextFileEditorEvent
}

/** One-shot side effects emitted by `TextFileEditorViewModel` for `AdminActivity` coordination. */
sealed interface TextFileEditorEffect {
    data object NavigateBackFromEditor : TextFileEditorEffect
    data object NotifyScriptsChanged : TextFileEditorEffect
    data class ShowToast(val key: AdminToastKey, val arg: String? = null) : TextFileEditorEffect
}
