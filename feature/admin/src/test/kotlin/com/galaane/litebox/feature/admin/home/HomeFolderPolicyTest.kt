package com.galaane.litebox.feature.admin.home

import com.galaane.litebox.core.model.CustomSandboxProfile
import com.galaane.litebox.core.model.Folder
import com.galaane.litebox.core.model.LiteAppSummary
import com.galaane.litebox.core.model.LiteAppsSortOrder
import com.galaane.litebox.core.model.Sandbox
import com.galaane.litebox.core.model.SandboxId
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HomeFolderPolicyTest {
    private fun app(
        key: String,
        name: String,
        url: String = "https://$key.example/",
        sandbox: Sandbox = Sandbox.DEFAULT,
        sandboxId: SandboxId = SandboxId.BuiltIn(sandbox),
        customProfile: CustomSandboxProfile? = null,
        displayOrder: Long? = null,
        tagIds: Set<Long> = emptySet(),
        folderId: Long? = null,
        folderName: String? = null,
        folderDisplayOrder: Long? = null,
    ): HomeLiteAppItemUi = HomeLiteAppItemUi(
        liteApp = LiteAppSummary(
            key = key,
            name = name,
            startUrl = url,
            sandbox = sandboxId.storageKey,
            displayOrder = displayOrder,
        ),
        sandbox = sandbox,
        sandboxId = sandboxId,
        customProfile = customProfile,
        tagIds = tagIds,
        folderId = folderId,
        folderName = folderName,
        folderDisplayOrder = folderDisplayOrder,
    )

    @Test
    fun unfilteredRoot_hidesFolderedAppsAndSortsMixedManualOrFoldersFirstAlphabeticalAndSandbox() {
        val socialFolder = Folder(id = 1L, name = "Social", displayOrder = 1L)
        val alphaFolder = Folder(id = 2L, name = "Alpha", displayOrder = 3L)
        val items = listOf(
            app("loose-z", "Zebra", sandbox = Sandbox.RED, displayOrder = 0L),
            app("loose-a", "Apple", sandbox = Sandbox.BLUE, displayOrder = 2L),
            app("ig-1", "IG Work", sandbox = Sandbox.BLUE, displayOrder = 1L, folderId = 1L, folderName = "Social", folderDisplayOrder = 1L),
            app("ig-2", "IG Main", sandbox = Sandbox.DEFAULT, displayOrder = 4L, folderId = 1L, folderName = "Social", folderDisplayOrder = 0L),
        )
        val folderItems = HomeFolderPolicy.buildFolderItems(
            folders = listOf(socialFolder, alphaFolder),
            items = items,
            sortOrder = LiteAppsSortOrder.MANUAL,
        )

        val manual = HomeFolderPolicy.computeVisibleEntries(items, folderItems, selectedTagId = null, searchQuery = "", sortOrder = LiteAppsSortOrder.MANUAL)
        assertEquals(
            listOf("app:loose-z", "folder:1", "app:loose-a", "folder:2"),
            manual.map { it.entryKey.stableKey },
        )

        val alphabetical = HomeFolderPolicy.computeVisibleEntries(items, folderItems, selectedTagId = null, searchQuery = "", sortOrder = LiteAppsSortOrder.ALPHABETICAL)
        assertEquals(
            listOf("folder:2", "folder:1", "app:loose-a", "app:loose-z"),
            alphabetical.map { it.entryKey.stableKey },
        )

        val sandboxOrder = HomeFolderPolicy.computeVisibleEntries(items, folderItems, selectedTagId = null, searchQuery = "", sortOrder = LiteAppsSortOrder.SANDBOX)
        assertEquals(
            listOf("folder:1", "folder:2", "app:loose-z", "app:loose-a"),
            sandboxOrder.map { it.entryKey.stableKey },
        )
    }

    @Test
    fun searchFilter_matchesAppNameUrlAndFolderNameAndSurfacesMatchingEmptyFolders() {
        val social = Folder(id = 1L, name = "Social", displayOrder = 0L)
        val emptyReading = Folder(id = 2L, name = "Reading List", displayOrder = 1L)
        val items = listOf(
            app("ig-1", "IG Main", url = "https://instagram.com/main", folderId = 1L, folderName = "Social"),
            app("gh-1", "GitHub", url = "https://github.com/"),
        )
        val folderItems = HomeFolderPolicy.buildFolderItems(listOf(social, emptyReading), items, LiteAppsSortOrder.MANUAL)

        val byFolderName = HomeFolderPolicy.computeVisibleEntries(items, folderItems, selectedTagId = null, searchQuery = "soc", sortOrder = LiteAppsSortOrder.MANUAL)
        assertEquals(listOf("app:ig-1"), byFolderName.map { it.entryKey.stableKey })

        val byUrl = HomeFolderPolicy.computeVisibleEntries(items, folderItems, selectedTagId = null, searchQuery = "github.com", sortOrder = LiteAppsSortOrder.MANUAL)
        assertEquals(listOf("app:gh-1"), byUrl.map { it.entryKey.stableKey })

        val byEmptyFolderName = HomeFolderPolicy.computeVisibleEntries(items, folderItems, selectedTagId = null, searchQuery = "reading", sortOrder = LiteAppsSortOrder.MANUAL)
        assertEquals(listOf("folder:2"), byEmptyFolderName.map { it.entryKey.stableKey })
    }

    @Test
    fun tagFilter_flattensMatchingFolderedAppsAndExcludesEmptyFolders() {
        val reading = Folder(id = 2L, name = "Reading", displayOrder = 0L)
        val social = Folder(id = 1L, name = "Social", displayOrder = 1L)
        val items = listOf(
            app("ig-1", "IG Main", tagIds = setOf(10L), folderId = 1L, folderName = "Social"),
            app("gh-1", "GitHub", tagIds = setOf(10L)),
            app("shop-1", "Shop", tagIds = setOf(20L)),
        )
        val folderItems = HomeFolderPolicy.buildFolderItems(listOf(reading, social), items, LiteAppsSortOrder.MANUAL)

        val filtered = HomeFolderPolicy.computeVisibleEntries(items, folderItems, selectedTagId = 10L, searchQuery = "", sortOrder = LiteAppsSortOrder.ALPHABETICAL)
        assertEquals(listOf("app:gh-1", "app:ig-1"), filtered.map { it.entryKey.stableKey })

        val taggedSearchForEmpty = HomeFolderPolicy.computeVisibleEntries(items, folderItems, selectedTagId = 10L, searchQuery = "reading", sortOrder = LiteAppsSortOrder.MANUAL)
        assertTrue(taggedSearchForEmpty.isEmpty())
    }

    @Test
    fun computeInitialFolderDisplayOrder_usesMinimumSelectedAppOrderOrAppendsAfterMax() {
        val items = listOf(
            app("a", "A", displayOrder = 4L),
            app("b", "B", displayOrder = 1L),
            app("c", "C", displayOrder = 7L),
        )
        val existingFolders = listOf(Folder(id = 1L, name = "Old", displayOrder = 9L))

        assertEquals(1L, HomeFolderPolicy.computeInitialFolderDisplayOrder(setOf("a", "b"), items, existingFolders))
        assertEquals(10L, HomeFolderPolicy.computeInitialFolderDisplayOrder(emptySet(), items, existingFolders))
        assertEquals(0L, HomeFolderPolicy.computeInitialFolderDisplayOrder(emptySet(), emptyList(), emptyList()))
    }

    @Test
    fun canReorderHome_requiresManualSortUnfilteredAndMoreThanOneVisibleEntry() {
        val twoEntries = listOf(
            HomeEntryUi.LiteApp(app("a", "A")),
            HomeEntryUi.Folder(HomeFolderItemUi(Folder(1L, "F"), emptyList())),
        )
        assertTrue(HomeFolderPolicy.canReorderHome(LiteAppsSortOrder.MANUAL, "", null, twoEntries))
        assertFalse(HomeFolderPolicy.canReorderHome(LiteAppsSortOrder.ALPHABETICAL, "", null, twoEntries))
        assertFalse(HomeFolderPolicy.canReorderHome(LiteAppsSortOrder.SANDBOX, "", null, twoEntries))
        assertFalse(HomeFolderPolicy.canReorderHome(LiteAppsSortOrder.MANUAL, "a", null, twoEntries))
        assertFalse(HomeFolderPolicy.canReorderHome(LiteAppsSortOrder.MANUAL, "", 1L, twoEntries))
        assertFalse(HomeFolderPolicy.canReorderHome(LiteAppsSortOrder.MANUAL, "", null, twoEntries.take(1)))
    }

    @Test
    fun buildFolderItems_sortsMembersPerSortOrderAndCapsDistinctSandboxesAtFour() {
        val folder = Folder(id = 1L, name = "Multi", displayOrder = 0L)
        val workProfile = CustomSandboxProfile("profile.work", "Work", "#112233")
        val items = listOf(
            app("a", "Alpha", sandbox = Sandbox.RED, folderId = 1L, folderDisplayOrder = 4L),
            app("b", "Bravo", sandbox = Sandbox.RED, folderId = 1L, folderDisplayOrder = 3L),
            app("c", "Charlie", sandbox = Sandbox.BLUE, folderId = 1L, folderDisplayOrder = 2L),
            app("d", "Delta", sandbox = Sandbox.GREEN, folderId = 1L, folderDisplayOrder = 1L),
            app("e", "Echo", sandbox = Sandbox.YELLOW, folderId = 1L, folderDisplayOrder = 0L),
            app("f", "Foxtrot", sandboxId = SandboxId.CustomProfile("profile.work"), customProfile = workProfile, folderId = 1L, folderDisplayOrder = 5L),
        )

        val manual = HomeFolderPolicy.buildFolderItems(listOf(folder), items, LiteAppsSortOrder.MANUAL).single()
        assertEquals(listOf("e", "d", "c", "b", "a", "f"), manual.items.map { it.liteApp.key })
        assertEquals(4, manual.distinctSandboxes.size)
        assertEquals(
            listOf(
                SandboxId.BuiltIn(Sandbox.YELLOW),
                SandboxId.BuiltIn(Sandbox.GREEN),
                SandboxId.BuiltIn(Sandbox.BLUE),
                SandboxId.BuiltIn(Sandbox.RED),
            ),
            manual.distinctSandboxes.map { it.sandboxId },
        )

        val alpha = HomeFolderPolicy.buildFolderItems(listOf(folder), items, LiteAppsSortOrder.ALPHABETICAL).single()
        assertEquals(listOf("a", "b", "c", "d", "e", "f"), alpha.items.map { it.liteApp.key })

        val sandbox = HomeFolderPolicy.buildFolderItems(listOf(folder), items, LiteAppsSortOrder.SANDBOX).single()
        assertEquals("f", sandbox.items.last().liteApp.key)
    }
}
