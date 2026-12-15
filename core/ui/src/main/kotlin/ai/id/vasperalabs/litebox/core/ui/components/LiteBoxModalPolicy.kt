package ai.id.vasperalabs.litebox.core.ui.components

import androidx.compose.runtime.Immutable
import ai.id.vasperalabs.litebox.core.ui.resolveModalBackHandlerEnabled

/** Resolved button/tone behavior for [LiteBoxConfirmModal]. */
@Immutable
data class LiteBoxConfirmModalBehavior(
    val destructive: Boolean,
    val confirmEnabled: Boolean,
    val dismissEnabled: Boolean,
    val effectiveBackHandlerEnabled: Boolean,
)

/** Resolved field/error/note state for [EditUserAgentPresetModal]. */
@Immutable
data class EditUserAgentPresetModalState(
    val isEditingNoteVisible: Boolean,
    val showError: Boolean,
    val isTitleFieldError: Boolean,
    val isUserAgentFieldError: Boolean,
)

/** Pure-Kotlin policy helpers governing `:core:ui` shared modal primitives and back handling. */
object LiteBoxModalPolicy {
    /** Resolves destructive button styling, confirm gating, and effective back-handler state for confirm modals. */
    fun resolveConfirmModalBehavior(
        destructive: Boolean,
        confirmEnabled: Boolean,
        backHandlerEnabled: Boolean,
        hostIsLive: Boolean,
        hostAllowsModalBack: Boolean,
    ): LiteBoxConfirmModalBehavior = LiteBoxConfirmModalBehavior(
        destructive = destructive,
        confirmEnabled = confirmEnabled,
        dismissEnabled = hostIsLive,
        effectiveBackHandlerEnabled = resolveModalBackHandlerEnabled(
            explicitEnabled = backHandlerEnabled && hostIsLive,
            hostAllowsModalBack = hostAllowsModalBack,
        ),
    )

    /** Resolves banner/error flags for [EditUserAgentPresetModal] preserving granular vs shared error modes. */
    fun resolveEditUserAgentPresetState(
        errorMessage: String?,
        isTitleError: Boolean,
        isUserAgentError: Boolean,
        editNote: String?,
    ): EditUserAgentPresetModalState {
        val hasError = !errorMessage.isNullOrBlank()
        return EditUserAgentPresetModalState(
            isEditingNoteVisible = !editNote.isNullOrBlank(),
            showError = hasError,
            isTitleFieldError = hasError && isTitleError,
            isUserAgentFieldError = hasError && isUserAgentError,
        )
    }
}
