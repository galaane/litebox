package com.galaane.litebox.feature.admin.home

import androidx.compose.runtime.Immutable
import com.galaane.litebox.core.model.CustomSandboxProfile
import com.galaane.litebox.core.model.Folder
import com.galaane.litebox.core.model.LiteAppLaunchRequest
import com.galaane.litebox.core.model.LiteAppSummary
import com.galaane.litebox.core.model.LiteAppsSortOrder
import com.galaane.litebox.core.model.LiteAppsViewMode
import com.galaane.litebox.core.model.Sandbox
import com.galaane.litebox.core.model.SandboxId
import com.galaane.litebox.core.model.Tag
import com.galaane.litebox.feature.admin.AdminToastKey
import java.io.File

/** UI item projecting a persisted [LiteAppSummary] together with resolved sandbox, icon snapshot, tags, and folder membership. */
@Immutable
data class HomeLiteAppItemUi(
    val liteApp: LiteAppSummary,
    val sandbox: Sandbox,
    val sandboxLabel: String? = null,
    val iconFile: File? = null,
    val iconVersion: Long = 0L,
    val tagIds: Set<Long> = emptySet(),
    val sandboxId: SandboxId = SandboxId.BuiltIn(sandbox),
    val customProfile: CustomSandboxProfile? = null,
    val folderId: Long? = null,
    val folderName: String? = null,
    val folderDisplayOrder: Long? = null,
)

/** Tag row with the number of saved Lite-Apps currently assigned to it. */
@Immutable
data class TagSummaryUi(
    val tag: Tag,
    val liteAppCount: Int,
)

/** Distinct sandbox indicator dot rendered on Home folder cards. */
@Immutable
data class HomeFolderSandboxDot(
    val sandboxId: SandboxId,
    val customProfile: CustomSandboxProfile? = null,
)

/** UI item projecting a Home [Folder] together with its ordered member Lite-Apps and sandbox dots. */
@Immutable
data class HomeFolderItemUi(
    val folder: Folder,
    val items: List<HomeLiteAppItemUi>,
    val distinctSandboxes: List<HomeFolderSandboxDot> = emptyList(),
)

/** Stable identity key distinguishing loose Lite-Apps and Folders in the Home list/grid. */
sealed interface HomeEntryKey {
    /** Globally unique key suitable for Compose lazy item keys and deterministic sorting tie-breaks. */
    val stableKey: String

    /** Loose Lite-App identified by storage [key]. */
    data class LiteApp(val key: String) : HomeEntryKey {
        override val stableKey: String get() = "app:$key"
    }

    /** Home folder identified by database [folderId]. */
    data class Folder(val folderId: Long) : HomeEntryKey {
        override val stableKey: String get() = "folder:$folderId"
    }
}

/** Unified Home grid/list entry representing either a loose Lite-App or a Home folder card. */
sealed interface HomeEntryUi {
    /** Stable key uniquely identifying this entry. */
    val entryKey: HomeEntryKey

    /** Loose (or filtered-flat) Lite-App card. */
    @Immutable
    data class LiteApp(val item: HomeLiteAppItemUi) : HomeEntryUi {
        override val entryKey: HomeEntryKey get() = HomeEntryKey.LiteApp(item.liteApp.key)
    }

    /** Collapsed Home folder card. */
    @Immutable
    data class Folder(val folderItem: HomeFolderItemUi) : HomeEntryUi {
        override val entryKey: HomeEntryKey get() = HomeEntryKey.Folder(folderItem.folder.id)
    }
}

/** Immutable UI state rendered by `HomeScreen` and `TagsSettingsScreen`. */
@Immutable
data class AdminHomeUiState(
    val isLoading: Boolean = true,
    val allItems: List<HomeLiteAppItemUi> = emptyList(),
    val visibleItems: List<HomeLiteAppItemUi> = emptyList(),
    val folders: List<HomeFolderItemUi> = emptyList(),
    val visibleEntries: List<HomeEntryUi> = emptyList(),
    val tags: List<TagSummaryUi> = emptyList(),
    val selectedTagId: Long? = null,
    val searchQuery: String = "",
    val viewMode: LiteAppsViewMode = LiteAppsViewMode.LIST,
    val sortOrder: LiteAppsSortOrder = LiteAppsSortOrder.MANUAL,
    val isReorderMode: Boolean = false,
    val canReorder: Boolean = false,
    val sandboxLabels: Map<Sandbox, String> = emptyMap(),
    val disabledSandboxes: Set<Sandbox> = emptySet(),
    val customProfiles: List<CustomSandboxProfile> = emptyList(),
    val supportsMultiProfile: Boolean = true,
    val activeBrowserTaskCount: Int = 0,
    val activeModal: AdminHomeModal? = null,
)

/** In-window modal dialog states owned by `AdminHomeViewModel`. */
sealed interface AdminHomeModal {
    @Immutable
    data class LiteAppActions(
        val item: HomeLiteAppItemUi,
        val returnToFolderId: Long? = null,
    ) : AdminHomeModal

    @Immutable
    data class ChangeSandbox(
        val liteAppKey: String,
        val liteAppName: String,
        val currentSandbox: Sandbox,
        val currentSandboxId: SandboxId = SandboxId.BuiltIn(currentSandbox),
    ) : AdminHomeModal

    @Immutable
    data class ConfirmDeleteLiteApp(
        val liteAppKey: String,
        val liteAppName: String,
    ) : AdminHomeModal

    @Immutable
    data class IncognitoEditPrompt(
        val liteAppKey: String,
        val liteAppName: String,
    ) : AdminHomeModal

    @Immutable
    data class CreateTag(
        val draftName: String = "",
        val error: String? = null,
    ) : AdminHomeModal

    @Immutable
    data class RenameTag(
        val tagId: Long,
        val originalName: String,
        val draftName: String,
        val error: String? = null,
    ) : AdminHomeModal

    @Immutable
    data class ConfirmDeleteTag(
        val tagId: Long,
        val tagName: String,
        val assignedCount: Int,
    ) : AdminHomeModal

    @Immutable
    data class FolderContents(
        val folderId: Long,
        val isReorderMode: Boolean = false,
    ) : AdminHomeModal

    @Immutable
    data class FolderActions(
        val folderId: Long,
    ) : AdminHomeModal

    @Immutable
    data class CreateFolder(
        val draftName: String = "",
        val selectedAppKeys: Set<String> = emptySet(),
        val error: String? = null,
        val returnToFolderId: Long? = null,
    ) : AdminHomeModal

    @Immutable
    data class ManageFolderApps(
        val folderId: Long,
        val selectedAppKeys: Set<String>,
        val returnToFolder: Boolean = true,
    ) : AdminHomeModal

    @Immutable
    data class RenameFolder(
        val folderId: Long,
        val originalName: String,
        val draftName: String,
        val error: String? = null,
        val returnToFolder: Boolean = false,
    ) : AdminHomeModal

    @Immutable
    data class ConfirmDeleteFolder(
        val folderId: Long,
        val folderName: String,
        val memberCount: Int,
    ) : AdminHomeModal

    @Immutable
    data class MoveToFolder(
        val liteAppKey: String,
        val liteAppName: String,
        val currentFolderId: Long?,
        val returnToFolderId: Long? = null,
    ) : AdminHomeModal
}

/** User events dispatched from `HomeScreen` and `TagsSettingsScreen`. */
sealed interface AdminHomeEvent {
    data class UpdateSearchQuery(val query: String) : AdminHomeEvent
    data class SelectTagFilter(val tagId: Long?) : AdminHomeEvent
    data object ToggleViewMode : AdminHomeEvent
    data class SelectSortOrder(val sortOrder: LiteAppsSortOrder) : AdminHomeEvent
    data object ToggleReorderMode : AdminHomeEvent
    data class MoveLiteApp(val key: String, val moveUp: Boolean) : AdminHomeEvent
    data class MoveHomeEntry(val entryKey: HomeEntryKey, val moveUp: Boolean) : AdminHomeEvent
    data class OpenLiteApp(val key: String) : AdminHomeEvent
    data class OpenLiteAppActions(val key: String, val fromFolderId: Long? = null) : AdminHomeEvent
    data class OpenFolder(val folderId: Long) : AdminHomeEvent
    data class OpenFolderActions(val folderId: Long) : AdminHomeEvent
    data object ToggleFolderReorderMode : AdminHomeEvent
    data class MoveFolderMember(val folderId: Long, val liteAppKey: String, val moveUp: Boolean) : AdminHomeEvent
    data class OpenCreateFolder(
        val preselectedAppKeys: Set<String> = emptySet(),
        val returnToFolderId: Long? = null,
    ) : AdminHomeEvent
    data class UpdateFolderDraftName(val name: String) : AdminHomeEvent
    data class ToggleFolderDraftAppSelection(val liteAppKey: String) : AdminHomeEvent
    data object SubmitCreateFolder : AdminHomeEvent
    data class OpenManageFolderApps(val folderId: Long, val returnToFolder: Boolean = true) : AdminHomeEvent
    data object SubmitManageFolderApps : AdminHomeEvent
    data class OpenRenameFolder(val folderId: Long, val returnToFolder: Boolean = false) : AdminHomeEvent
    data object SubmitRenameFolder : AdminHomeEvent
    data class RequestDeleteFolder(val folderId: Long) : AdminHomeEvent
    data class ConfirmDeleteFolder(val folderId: Long) : AdminHomeEvent
    data class RequestMoveToFolder(val liteAppKey: String, val returnToFolderId: Long? = null) : AdminHomeEvent
    data class ConfirmMoveToFolder(val liteAppKey: String, val targetFolderId: Long?) : AdminHomeEvent
    data class RequestEditLiteApp(val key: String) : AdminHomeEvent
    data class RequestPinShortcut(val key: String) : AdminHomeEvent
    data class RequestChangeSandbox(val key: String) : AdminHomeEvent
    data class ConfirmSandboxChange(val key: String, val sandbox: Sandbox) : AdminHomeEvent
    data class ConfirmSandboxIdChange(val key: String, val sandboxId: SandboxId) : AdminHomeEvent
    data class RequestDeleteLiteApp(val key: String) : AdminHomeEvent
    data class ConfirmDeleteLiteApp(val key: String) : AdminHomeEvent
    data object CloseAllActiveTasks : AdminHomeEvent
    data object OpenCreateTag : AdminHomeEvent
    data class UpdateTagDraft(val name: String) : AdminHomeEvent
    data object SubmitCreateTag : AdminHomeEvent
    data class OpenRenameTag(val tagId: Long) : AdminHomeEvent
    data object SubmitRenameTag : AdminHomeEvent
    data class MoveTag(val tagId: Long, val moveUp: Boolean) : AdminHomeEvent
    data class RequestDeleteTag(val tagId: Long) : AdminHomeEvent
    data class ConfirmDeleteTag(val tagId: Long) : AdminHomeEvent
    data object DismissModal : AdminHomeEvent
    data object CloseAllModals : AdminHomeEvent
}

/** One-shot side effects emitted by `AdminHomeViewModel` for `AdminActivity` coordination. */
sealed interface AdminHomeEffect {
    data class LaunchLiteApp(val request: LiteAppLaunchRequest) : AdminHomeEffect
    data object NotifyOtherViewModelsChanged : AdminHomeEffect
    data class ShowToast(val key: AdminToastKey, val arg: String? = null) : AdminHomeEffect
}
