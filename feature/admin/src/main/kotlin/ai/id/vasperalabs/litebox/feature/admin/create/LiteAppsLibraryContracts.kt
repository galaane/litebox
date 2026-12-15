package ai.id.vasperalabs.litebox.feature.admin.create

import androidx.compose.runtime.Immutable
import ai.id.vasperalabs.litebox.core.model.LiteAppLaunchRequest
import ai.id.vasperalabs.litebox.core.model.LiteAppsLibraryItem
import ai.id.vasperalabs.litebox.feature.admin.AdminRoute
import ai.id.vasperalabs.litebox.feature.admin.AdminToastKey

/** Curated Lite-Apps library recipe paired with its installed Lite-App key if already persisted. */
@Immutable
data class LibraryRecipeUi(
    val item: LiteAppsLibraryItem,
    val installedLiteAppKey: String? = null,
)

/** In-window modal dialogs owned by [LiteAppsLibraryViewModel]. */
sealed interface LiteAppsLibraryModal {
    @Immutable
    data class CustomCatalogUrl(
        val draftUrl: String = "",
        val error: String? = null,
        val isValidating: Boolean = false,
    ) : LiteAppsLibraryModal
}

/** Immutable UI state rendered by `LiteAppsLibraryScreen` and `LiteAppsLibraryModalContent`. */
@Immutable
data class LibraryUiState(
    val isLoading: Boolean = false,
    val recipes: List<LibraryRecipeUi> = emptyList(),
    val visibleRecipes: List<LibraryRecipeUi> = emptyList(),
    val categories: List<String> = emptyList(),
    val selectedCategory: String? = null,
    val searchQuery: String = "",
    val customCatalogUrl: String? = null,
    val usingCustomCatalog: Boolean = false,
    val bannerMessage: String? = null,
    val installingUrl: String? = null,
    val activeModal: LiteAppsLibraryModal? = null,
)

/** User events dispatched from `LiteAppsLibraryScreen` and `LiteAppsLibraryModalContent`. */
sealed interface LiteAppsLibraryEvent {
    data class LoadLibrary(val forceNetwork: Boolean = false) : LiteAppsLibraryEvent
    data class UpdateLibrarySearch(val query: String) : LiteAppsLibraryEvent
    data class SelectLibraryCategory(val category: String?) : LiteAppsLibraryEvent
    data class InstallRecipe(val item: LiteAppsLibraryItem) : LiteAppsLibraryEvent
    data class CustomizeRecipe(val item: LiteAppsLibraryItem) : LiteAppsLibraryEvent
    data class OpenInstalledRecipe(val liteAppKey: String) : LiteAppsLibraryEvent
    data object OpenCustomCatalogModal : LiteAppsLibraryEvent
    data class UpdateCustomCatalogDraft(val url: String) : LiteAppsLibraryEvent
    data object SubmitCustomCatalogUrl : LiteAppsLibraryEvent
    data object ResetCustomCatalogToBundled : LiteAppsLibraryEvent
    data object DismissModal : LiteAppsLibraryEvent
}

/** One-shot side effects emitted by [LiteAppsLibraryViewModel] for `AdminActivity` coordination. */
sealed interface LiteAppsLibraryEffect {
    data class NavigateToCreateWithPrefill(val route: AdminRoute.CreateLiteApp) : LiteAppsLibraryEffect
    data class LaunchLiteApp(val request: LiteAppLaunchRequest) : LiteAppsLibraryEffect
    data object NotifyHomeChanged : LiteAppsLibraryEffect
    data class ShowToast(val key: AdminToastKey, val arg: String? = null) : LiteAppsLibraryEffect
}
