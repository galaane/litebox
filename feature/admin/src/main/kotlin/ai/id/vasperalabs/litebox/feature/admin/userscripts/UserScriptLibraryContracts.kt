package ai.id.vasperalabs.litebox.feature.admin.userscripts

import androidx.compose.runtime.Immutable
import ai.id.vasperalabs.litebox.core.model.UserScriptLibraryItem
import ai.id.vasperalabs.litebox.feature.admin.AdminToastKey

/** Curated UserScript library item paired with its matching on-disk `.user.js` filename if installed. */
@Immutable
data class UserScriptLibraryItemUi(
    val item: UserScriptLibraryItem,
    val installedFileName: String? = null,
)

/** In-window modal dialogs owned by `UserScriptLibraryViewModel` and rendered by `AdminModalHost`. */
sealed interface UserScriptLibraryModal {
    @Immutable
    data class PreviewLibraryScript(
        val item: UserScriptLibraryItem,
        val rawSource: String,
        val isCompatible: Boolean,
        val isInstalled: Boolean = false,
        val isInstalling: Boolean = false,
        val error: String? = null,
    ) : UserScriptLibraryModal

    @Immutable
    data class CustomUserScriptCatalogUrl(
        val draftUrl: String = "",
        val error: String? = null,
        val isValidating: Boolean = false,
    ) : UserScriptLibraryModal
}

/** Immutable UI state rendered by `UserScriptLibraryScreen`. */
@Immutable
data class UserScriptLibraryUiState(
    val isLoading: Boolean = false,
    val items: List<UserScriptLibraryItemUi> = emptyList(),
    val visibleItems: List<UserScriptLibraryItemUi> = emptyList(),
    val categories: List<String> = emptyList(),
    val selectedCategory: String? = null,
    val searchQuery: String = "",
    val customCatalogUrl: String? = null,
    val usingCustomCatalog: Boolean = false,
    val bannerMessage: String? = null,
    val activeInstallId: String? = null,
    val activeModal: UserScriptLibraryModal? = null,
)

/** User events dispatched from `UserScriptLibraryScreen` and its library modals. */
sealed interface UserScriptLibraryEvent {
    data object DismissModal : UserScriptLibraryEvent
    data class LoadLibrary(val forceNetwork: Boolean = false) : UserScriptLibraryEvent
    data class SelectLibraryCategory(val category: String?) : UserScriptLibraryEvent
    data class UpdateLibrarySearchQuery(val query: String) : UserScriptLibraryEvent
    data class PreviewLibraryScript(val itemId: String) : UserScriptLibraryEvent
    data object ConfirmInstallLibraryScript : UserScriptLibraryEvent
    data object OpenCustomCatalogModal : UserScriptLibraryEvent
    data class UpdateCustomCatalogUrlDraft(val url: String) : UserScriptLibraryEvent
    data object SaveCustomCatalogUrl : UserScriptLibraryEvent
    data object ResetCustomCatalogUrl : UserScriptLibraryEvent
}

/** One-shot side effects emitted by `UserScriptLibraryViewModel` for `AdminActivity` coordination. */
sealed interface UserScriptLibraryEffect {
    data object NotifyScriptsChanged : UserScriptLibraryEffect
    data class ShowToast(val key: AdminToastKey, val arg: String? = null) : UserScriptLibraryEffect
}
