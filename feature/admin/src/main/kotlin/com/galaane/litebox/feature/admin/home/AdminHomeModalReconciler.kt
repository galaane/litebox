package com.galaane.litebox.feature.admin.home

import com.galaane.litebox.core.model.LiteAppsSortOrder
import com.galaane.litebox.core.model.Sandbox

/** Reconciles open `AdminHomeModal` states against freshly loaded items, tags, and folders. */
internal object AdminHomeModalReconciler {
    fun reconcile(
        modal: AdminHomeModal?,
        items: List<HomeLiteAppItemUi>,
        tags: List<TagSummaryUi>,
        folders: List<HomeFolderItemUi>,
        sortOrder: LiteAppsSortOrder,
    ): AdminHomeModal? = when (modal) {
        null -> null
        is AdminHomeModal.CreateTag -> modal
        is AdminHomeModal.LiteAppActions -> {
            val validReturnId = modal.returnToFolderId?.takeIf { id -> folders.any { it.folder.id == id } }
            items.firstOrNull { it.liteApp.key == modal.item.liteApp.key }
                ?.let { AdminHomeModal.LiteAppActions(item = it, returnToFolderId = validReturnId) }
        }
        is AdminHomeModal.ChangeSandbox -> {
            items.firstOrNull { it.liteApp.key == modal.liteAppKey }?.let { refreshed ->
                modal.copy(
                    liteAppName = refreshed.liteApp.name,
                    currentSandbox = refreshed.sandbox,
                    currentSandboxId = refreshed.sandboxId,
                )
            }
        }
        is AdminHomeModal.ConfirmDeleteLiteApp -> {
            items.firstOrNull { it.liteApp.key == modal.liteAppKey }?.let { refreshed ->
                modal.copy(liteAppName = refreshed.liteApp.name)
            }
        }
        is AdminHomeModal.IncognitoEditPrompt -> {
            items.firstOrNull { it.liteApp.key == modal.liteAppKey }
                ?.takeIf { it.sandbox == Sandbox.INCOGNITO }
                ?.let { refreshed -> modal.copy(liteAppName = refreshed.liteApp.name) }
        }
        is AdminHomeModal.RenameTag -> {
            tags.firstOrNull { it.tag.id == modal.tagId }?.let { refreshed ->
                modal.copy(originalName = refreshed.tag.name)
            }
        }
        is AdminHomeModal.ConfirmDeleteTag -> {
            tags.firstOrNull { it.tag.id == modal.tagId }?.let { refreshed ->
                modal.copy(
                    tagName = refreshed.tag.name,
                    assignedCount = refreshed.liteAppCount,
                )
            }
        }
        is AdminHomeModal.FolderContents -> {
            folders.firstOrNull { it.folder.id == modal.folderId }?.let { refreshed ->
                val allowReorder = sortOrder == LiteAppsSortOrder.MANUAL && refreshed.items.size > 1
                modal.copy(isReorderMode = modal.isReorderMode && allowReorder)
            }
        }
        is AdminHomeModal.FolderActions -> {
            folders.firstOrNull { it.folder.id == modal.folderId }?.let { modal }
        }
        is AdminHomeModal.CreateFolder -> {
            val validKeys = items.map { it.liteApp.key }.toSet()
            val validReturnId = modal.returnToFolderId?.takeIf { id -> folders.any { it.folder.id == id } }
            modal.copy(
                selectedAppKeys = modal.selectedAppKeys.intersect(validKeys),
                returnToFolderId = validReturnId,
            )
        }
        is AdminHomeModal.ManageFolderApps -> {
            folders.firstOrNull { it.folder.id == modal.folderId }?.let {
                val validKeys = items.map { item -> item.liteApp.key }.toSet()
                modal.copy(selectedAppKeys = modal.selectedAppKeys.intersect(validKeys))
            }
        }
        is AdminHomeModal.RenameFolder -> {
            folders.firstOrNull { it.folder.id == modal.folderId }?.let { refreshed ->
                modal.copy(originalName = refreshed.folder.name)
            }
        }
        is AdminHomeModal.ConfirmDeleteFolder -> {
            folders.firstOrNull { it.folder.id == modal.folderId }?.let { refreshed ->
                modal.copy(
                    folderName = refreshed.folder.name,
                    memberCount = refreshed.items.size,
                )
            }
        }
        is AdminHomeModal.MoveToFolder -> {
            val validReturnId = modal.returnToFolderId?.takeIf { id -> folders.any { it.folder.id == id } }
            items.firstOrNull { it.liteApp.key == modal.liteAppKey }?.let { refreshed ->
                modal.copy(
                    liteAppName = refreshed.liteApp.name,
                    currentFolderId = refreshed.folderId,
                    returnToFolderId = validReturnId,
                )
            }
        }
    }
}
