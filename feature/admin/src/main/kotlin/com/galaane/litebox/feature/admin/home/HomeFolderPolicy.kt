package com.galaane.litebox.feature.admin.home

import com.galaane.litebox.core.model.Folder
import com.galaane.litebox.core.model.LiteAppsSortOrder
import com.galaane.litebox.core.model.Sandbox
import com.galaane.litebox.core.model.SandboxId
import java.util.Locale

/** Pure-Kotlin sorting, filtering, grouping, and reorder-eligibility policy for Home folders and Lite-Apps. */
internal object HomeFolderPolicy {
    const val MAX_SANDBOX_DOTS: Int = 4

    /** Sorts [items] for Home display according to [sortOrder]. */
    fun sortLiteApps(
        items: List<HomeLiteAppItemUi>,
        sortOrder: LiteAppsSortOrder,
    ): List<HomeLiteAppItemUi> = when (sortOrder) {
        LiteAppsSortOrder.MANUAL -> items.sortedWith(
            compareBy<HomeLiteAppItemUi>(
                { it.liteApp.displayOrder ?: Long.MAX_VALUE },
                { it.liteApp.name.lowercase(Locale.ROOT) },
                { it.liteApp.key },
            ),
        )
        LiteAppsSortOrder.ALPHABETICAL -> items.sortedWith(
            compareBy<HomeLiteAppItemUi>(
                { it.liteApp.name.lowercase(Locale.ROOT) },
                { it.liteApp.key },
            ),
        )
        LiteAppsSortOrder.SANDBOX -> items.sortedWith(
            compareBy<HomeLiteAppItemUi>(
                { sandboxRank(it) },
                { sandboxTieKey(it) },
                { it.liteApp.displayOrder ?: Long.MAX_VALUE },
                { it.liteApp.name.lowercase(Locale.ROOT) },
                { it.liteApp.key },
            ),
        )
    }

    /** Sorts member Lite-Apps inside a folder popup according to [sortOrder]. */
    fun sortFolderMembers(
        items: List<HomeLiteAppItemUi>,
        sortOrder: LiteAppsSortOrder,
    ): List<HomeLiteAppItemUi> = when (sortOrder) {
        LiteAppsSortOrder.MANUAL -> items.sortedWith(
            compareBy<HomeLiteAppItemUi>(
                { it.folderDisplayOrder ?: Long.MAX_VALUE },
                { it.liteApp.name.lowercase(Locale.ROOT) },
                { it.liteApp.key },
            ),
        )
        LiteAppsSortOrder.ALPHABETICAL -> items.sortedWith(
            compareBy<HomeLiteAppItemUi>(
                { it.liteApp.name.lowercase(Locale.ROOT) },
                { it.liteApp.key },
            ),
        )
        LiteAppsSortOrder.SANDBOX -> items.sortedWith(
            compareBy<HomeLiteAppItemUi>(
                { sandboxRank(it) },
                { sandboxTieKey(it) },
                { it.folderDisplayOrder ?: Long.MAX_VALUE },
                { it.liteApp.name.lowercase(Locale.ROOT) },
                { it.liteApp.key },
            ),
        )
    }

    /** Projects persisted [folders] into [HomeFolderItemUi] rows with sorted members and up to [MAX_SANDBOX_DOTS] distinct sandbox dots. */
    fun buildFolderItems(
        folders: List<Folder>,
        items: List<HomeLiteAppItemUi>,
        sortOrder: LiteAppsSortOrder,
    ): List<HomeFolderItemUi> {
        val grouped = items.filter { it.folderId != null }.groupBy { it.folderId!! }
        return folders.map { folder ->
            val members = sortFolderMembers(grouped[folder.id].orEmpty(), sortOrder)
            val dots = members.asSequence()
                .distinctBy { it.sandboxId.storageKey }
                .take(MAX_SANDBOX_DOTS)
                .map { HomeFolderSandboxDot(sandboxId = it.sandboxId, customProfile = it.customProfile) }
                .toList()
            HomeFolderItemUi(
                folder = folder,
                items = members,
                distinctSandboxes = dots,
            )
        }
    }

    /** Computes visible root [HomeEntryUi] cards (collapsed folders + loose apps when unfiltered; flat apps + matching empty folders when filtered). */
    fun computeVisibleEntries(
        allItems: List<HomeLiteAppItemUi>,
        folderItems: List<HomeFolderItemUi>,
        selectedTagId: Long?,
        searchQuery: String,
        sortOrder: LiteAppsSortOrder,
    ): List<HomeEntryUi> {
        val trimmedQuery = searchQuery.trim()
        if (selectedTagId == null && trimmedQuery.isEmpty()) {
            return computeUnfilteredRootEntries(allItems, folderItems, sortOrder)
        }
        val filteredApps = sortLiteApps(
            allItems.filter { item ->
                val matchesTag = selectedTagId == null || selectedTagId in item.tagIds
                val matchesSearch = trimmedQuery.isEmpty() ||
                    item.liteApp.name.contains(trimmedQuery, ignoreCase = true) ||
                    item.liteApp.startUrl.contains(trimmedQuery, ignoreCase = true) ||
                    item.folderName?.contains(trimmedQuery, ignoreCase = true) == true
                matchesTag && matchesSearch
            },
            sortOrder,
        ).map { HomeEntryUi.LiteApp(it) }

        if (selectedTagId != null || trimmedQuery.isEmpty()) {
            return filteredApps
        }
        val matchingEmptyFolders = folderItems
            .filter { it.items.isEmpty() && it.folder.name.contains(trimmedQuery, ignoreCase = true) }
            .sortedWith(compareBy<HomeFolderItemUi>({ it.folder.name.lowercase(Locale.ROOT) }, { it.folder.id }))
            .map { HomeEntryUi.Folder(it) }
        return filteredApps + matchingEmptyFolders
    }

    /** Picks the initial `displayOrder` for a newly created folder: minimum selected app order, or appended after the global max. */
    fun computeInitialFolderDisplayOrder(
        selectedAppKeys: Set<String>,
        allItems: List<HomeLiteAppItemUi>,
        existingFolders: List<Folder>,
    ): Long {
        val minSelectedOrder = allItems.asSequence()
            .filter { it.liteApp.key in selectedAppKeys }
            .mapNotNull { it.liteApp.displayOrder }
            .minOrNull()
        if (minSelectedOrder != null) return minSelectedOrder

        val maxAppOrder = allItems.mapNotNull { it.liteApp.displayOrder }.maxOrNull() ?: -1L
        val maxFolderOrder = existingFolders.mapNotNull { it.displayOrder }.maxOrNull() ?: -1L
        return maxOf(maxAppOrder, maxFolderOrder) + 1L
    }

    /** Returns `true` only when unfiltered root entries are in [LiteAppsSortOrder.MANUAL] mode with more than one visible entry. */
    fun canReorderHome(
        sortOrder: LiteAppsSortOrder,
        searchQuery: String,
        selectedTagId: Long?,
        visibleEntries: List<HomeEntryUi>,
    ): Boolean = sortOrder == LiteAppsSortOrder.MANUAL &&
        searchQuery.isBlank() &&
        selectedTagId == null &&
        visibleEntries.size > 1

    private fun computeUnfilteredRootEntries(
        allItems: List<HomeLiteAppItemUi>,
        folderItems: List<HomeFolderItemUi>,
        sortOrder: LiteAppsSortOrder,
    ): List<HomeEntryUi> {
        val looseApps = allItems.filter { it.folderId == null }
        return when (sortOrder) {
            LiteAppsSortOrder.MANUAL -> {
                val combined = folderItems.map { HomeEntryUi.Folder(it) } +
                    looseApps.map { HomeEntryUi.LiteApp(it) }
                combined.sortedWith(
                    compareBy<HomeEntryUi>(
                        { entryDisplayOrder(it) },
                        { entryDisplayName(it) },
                        { it.entryKey.stableKey },
                    ),
                )
            }
            LiteAppsSortOrder.ALPHABETICAL -> {
                val sortedFolders = folderItems
                    .sortedWith(compareBy({ it.folder.name.lowercase(Locale.ROOT) }, { it.folder.id }))
                    .map { HomeEntryUi.Folder(it) }
                val sortedApps = sortLiteApps(looseApps, LiteAppsSortOrder.ALPHABETICAL)
                    .map { HomeEntryUi.LiteApp(it) }
                sortedFolders + sortedApps
            }
            LiteAppsSortOrder.SANDBOX -> {
                val sortedFolders = folderItems
                    .sortedWith(
                        compareBy(
                            { it.folder.displayOrder ?: Long.MAX_VALUE },
                            { it.folder.name.lowercase(Locale.ROOT) },
                            { it.folder.id },
                        ),
                    )
                    .map { HomeEntryUi.Folder(it) }
                val sortedApps = sortLiteApps(looseApps, LiteAppsSortOrder.SANDBOX)
                    .map { HomeEntryUi.LiteApp(it) }
                sortedFolders + sortedApps
            }
        }
    }

    private fun entryDisplayOrder(entry: HomeEntryUi): Long = when (entry) {
        is HomeEntryUi.Folder -> entry.folderItem.folder.displayOrder ?: Long.MAX_VALUE
        is HomeEntryUi.LiteApp -> entry.item.liteApp.displayOrder ?: Long.MAX_VALUE
    }

    private fun entryDisplayName(entry: HomeEntryUi): String = when (entry) {
        is HomeEntryUi.Folder -> entry.folderItem.folder.name.lowercase(Locale.ROOT)
        is HomeEntryUi.LiteApp -> entry.item.liteApp.name.lowercase(Locale.ROOT)
    }

    private fun sandboxRank(item: HomeLiteAppItemUi): Int =
        if (item.sandboxId is SandboxId.BuiltIn) Sandbox.entries.indexOf(item.sandbox) else Sandbox.entries.size

    private fun sandboxTieKey(item: HomeLiteAppItemUi): String =
        (item.customProfile?.displayName ?: item.sandboxId.storageKey).lowercase(Locale.ROOT)
}
