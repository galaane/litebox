package com.galaane.litebox.feature.admin.ui

import com.galaane.litebox.core.model.BlockList
import com.galaane.litebox.core.model.CustomSandboxProfile
import com.galaane.litebox.core.model.DomainUserAgentRule
import com.galaane.litebox.core.model.LiteAppSummary
import com.galaane.litebox.core.model.Sandbox
import com.galaane.litebox.core.model.SandboxDomainRule
import com.galaane.litebox.core.model.SandboxId
import com.galaane.litebox.core.model.UserAgentPreset
import com.galaane.litebox.core.model.UserAgentSource
import com.galaane.litebox.core.model.UserScriptLibraryItem
import com.galaane.litebox.core.ui.components.resolveAnimatedModalBackEnabled
import com.galaane.litebox.feature.admin.R
import com.galaane.litebox.feature.admin.backup.BackupRestoreModal
import com.galaane.litebox.feature.admin.backup.RestoreConflictPolicy
import com.galaane.litebox.feature.admin.backup.RestoredArchiveCandidateUi
import com.galaane.litebox.feature.admin.create.CreateLiteAppModal
import com.galaane.litebox.feature.admin.create.LiteAppsLibraryModal
import com.galaane.litebox.feature.admin.home.AdminHomeModal
import com.galaane.litebox.feature.admin.home.AdminHomeUiState
import com.galaane.litebox.feature.admin.home.HomeLiteAppItemUi
import com.galaane.litebox.feature.admin.sandbox.SandboxPolicyModal
import com.galaane.litebox.feature.admin.settings.GlobalSettingsModal
import com.galaane.litebox.feature.admin.useragent.UserAgentAdminModal
import com.galaane.litebox.feature.admin.userscripts.TextFileEditorModal
import com.galaane.litebox.feature.admin.userscripts.UserScriptLibraryItemUi
import com.galaane.litebox.feature.admin.userscripts.UserScriptLibraryModal
import com.galaane.litebox.feature.admin.userscripts.UserScriptLibraryUiState
import com.galaane.litebox.feature.admin.userscripts.UserScriptsSettingsModal
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import uniffi.litebox_core.UserScriptRunAt

class AdminModalHostCharacterizationTest {
    @Test
    fun all46AdminModalVariants_resolveExpectedTitlesDestructiveAndBusyGating() {
        val sampleSummary = LiteAppSummary(
            key = "news-1",
            name = "News",
            startUrl = "https://news.example/",
        )
        val homeItem = HomeLiteAppItemUi(liteApp = sampleSummary, sandbox = Sandbox.BLUE)
        val customProfile = CustomSandboxProfile("profile.work", "Work", "#007FEF")
        val blockList = BlockList(1L, "Ads", "https://ads.example/hosts.txt")
        val uaPreset = UserAgentPreset(1L, "UA/1.0", "Custom", UserAgentSource.USER)
        val uaRule = DomainUserAgentRule("example.com", "UA/1.0", enabled = true)
        val sandboxRule = SandboxDomainRule("bank.example", SandboxId.BuiltIn(Sandbox.BLUE))
        val libraryScript = UserScriptLibraryItem(
            id = "dark-mode",
            name = "Dark Mode",
            fileName = "dark_mode.user.js",
        )
        val restoreCandidate = RestoredArchiveCandidateUi(
            sourceFileName = "app.litebox",
            key = "app-1",
            name = "App",
            startUrl = "https://app.example/",
            sandbox = Sandbox.DEFAULT,
            hasIcon = false,
            conflictsWithExisting = true,
            missingUserScripts = listOf("missing.user.js", "helper.user.js"),
        )

        // 1. AdminHomeModal (14 variants)
        val homeModals: List<AdminHomeModal> = listOf(
            AdminHomeModal.LiteAppActions(homeItem),
            AdminHomeModal.ChangeSandbox("news-1", "News", Sandbox.BLUE),
            AdminHomeModal.ConfirmDeleteLiteApp("news-1", "News"),
            AdminHomeModal.IncognitoEditPrompt("news-1", "News"),
            AdminHomeModal.CreateTag(),
            AdminHomeModal.RenameTag(1L, "Old", "New"),
            AdminHomeModal.ConfirmDeleteTag(1L, "News", assignedCount = 2),
            AdminHomeModal.FolderContents(1L),
            AdminHomeModal.FolderActions(1L),
            AdminHomeModal.CreateFolder(),
            AdminHomeModal.ManageFolderApps(1L, emptySet()),
            AdminHomeModal.RenameFolder(1L, "Old", "New"),
            AdminHomeModal.ConfirmDeleteFolder(1L, "Social", memberCount = 2),
            AdminHomeModal.MoveToFolder("news-1", "News", currentFolderId = null),
        )
        assertEquals(14, homeModals.size)
        homeModals.forEach { modal ->
            val desc = AdminModalPolicy.describeHomeModal(modal)
            if (modal is AdminHomeModal.ConfirmDeleteLiteApp ||
                modal is AdminHomeModal.ConfirmDeleteTag ||
                modal is AdminHomeModal.ConfirmDeleteFolder
            ) {
                assertTrue(desc.destructive)
            }
        }
        assertFalse(AdminModalPolicy.describeHomeModal(AdminHomeModal.ConfirmDeleteTag(1L, "Empty", 0)).usesPluralMessage)
        assertTrue(AdminModalPolicy.describeHomeModal(AdminHomeModal.ConfirmDeleteTag(1L, "Used", 2)).usesPluralMessage)
        assertFalse(AdminModalPolicy.describeHomeModal(AdminHomeModal.ConfirmDeleteFolder(1L, "Empty", 0)).usesPluralMessage)
        assertTrue(AdminModalPolicy.describeHomeModal(AdminHomeModal.ConfirmDeleteFolder(1L, "Used", 2)).usesPluralMessage)

        // 2. CreateLiteAppModal (3 variants) + LiteAppsLibraryModal (1 variant)
        val createModals: List<CreateLiteAppModal> = listOf(
            CreateLiteAppModal.ThemeColorPicker(),
            CreateLiteAppModal.SandboxPicker,
            CreateLiteAppModal.ConfirmDuplicateUrl("news-1", "News", "https://news.example/"),
        )
        val libraryModals: List<LiteAppsLibraryModal> = listOf(
            LiteAppsLibraryModal.CustomCatalogUrl(draftUrl = "https://cat.example/lib.json", isValidating = true),
        )
        assertEquals(3, createModals.size)
        assertEquals(1, libraryModals.size)
        createModals.forEach { AdminModalPolicy.describeCreateLiteAppModal(it) }
        val validatingCatalog = AdminModalPolicy.describeLiteAppsLibraryModal(libraryModals[0])
        assertTrue(validatingCatalog.isBusy)
        assertFalse(validatingCatalog.primaryActionEnabled)
        assertFalse(validatingCatalog.inputsEnabled)

        // 3. GlobalSettingsModal (16 variants)
        val settingsModals: List<GlobalSettingsModal> = listOf(
            GlobalSettingsModal.SearchEnginePicker("https://duckduckgo.com/?q=%s", customDraft = " "),
            GlobalSettingsModal.SyncFrequencyPicker(3600L),
            GlobalSettingsModal.RenameSandbox(Sandbox.RED, "Work"),
            GlobalSettingsModal.ConfirmClearSandbox(Sandbox.RED, "Red", activeTaskCount = 1),
            GlobalSettingsModal.MaxSandboxProcessesPicker(4),
            GlobalSettingsModal.SandboxIdleTimeoutPicker(30),
            GlobalSettingsModal.ConfirmClearCache,
            GlobalSettingsModal.ConfirmClearCookiesAndSiteData(activeColoredSandboxTasks = 2),
            GlobalSettingsModal.ConfirmClearSslOverrides,
            GlobalSettingsModal.AddBlockList(isSubmitting = true),
            GlobalSettingsModal.ConfirmDeleteBlockList(blockList),
            GlobalSettingsModal.CustomBlockerCatalogUrl(),
            GlobalSettingsModal.OpenSourceLicenses,
            GlobalSettingsModal.CreateOrEditCustomProfile(editingProfileId = null),
            GlobalSettingsModal.ConfirmDeleteCustomProfile(customProfile, assignedLiteAppCount = 1, activeTaskCount = 0),
            GlobalSettingsModal.ConfirmClearCustomProfile(customProfile, activeTaskCount = 0),
        )
        assertEquals(16, settingsModals.size)
        settingsModals.forEach { AdminModalPolicy.describeGlobalSettingsModal(it) }
        assertFalse(AdminModalPolicy.describeGlobalSettingsModal(settingsModals[0]).primaryActionEnabled)
        assertTrue(
            AdminModalPolicy.describeGlobalSettingsModal(
                GlobalSettingsModal.SearchEnginePicker("x", customDraft = "https://kagi.com/search?q=%s"),
            ).primaryActionEnabled,
        )
        assertTrue(AdminModalPolicy.describeGlobalSettingsModal(settingsModals[9]).isBusy)
        assertEquals(
            R.string.admin_modal_custom_profile_create_title,
            AdminModalPolicy.describeGlobalSettingsModal(GlobalSettingsModal.CreateOrEditCustomProfile(editingProfileId = null)).titleRes,
        )
        assertEquals(
            R.string.admin_modal_custom_profile_edit_title,
            AdminModalPolicy.describeGlobalSettingsModal(GlobalSettingsModal.CreateOrEditCustomProfile(editingProfileId = "profile.work")).titleRes,
        )

        // 4. UserAgentAdminModal (5 variants)
        val uaModals: List<UserAgentAdminModal> = listOf(
            UserAgentAdminModal.EditDomainRule(editingHostPattern = null, isSaving = true),
            UserAgentAdminModal.ConfirmDeleteDomainRule(uaRule),
            UserAgentAdminModal.CustomCatalogUrl(),
            UserAgentAdminModal.EditUserAgentPreset(editingId = 5L),
            UserAgentAdminModal.ConfirmDeleteUserAgentPreset(uaPreset, affectedLiteAppCount = 3),
        )
        assertEquals(5, uaModals.size)
        uaModals.forEach { AdminModalPolicy.describeUserAgentAdminModal(it) }
        assertFalse(AdminModalPolicy.describeUserAgentAdminModal(uaModals[0]).inputsEnabled)
        assertEquals(
            R.string.admin_modal_ua_preset_edit_title,
            AdminModalPolicy.describeUserAgentAdminModal(uaModals[3]).titleRes,
        )
        assertEquals(
            R.string.admin_modal_ua_preset_add_title,
            AdminModalPolicy.describeUserAgentAdminModal(UserAgentAdminModal.EditUserAgentPreset(editingId = null)).titleRes,
        )

        // 5. UserScriptsSettingsModal (5) + UserScriptLibraryModal (2) + TextFileEditorModal (1) = 8 variants
        val settingsScriptModals: List<UserScriptsSettingsModal> = listOf(
            UserScriptsSettingsModal.CreateScript(isSaving = true),
            UserScriptsSettingsModal.ManageLiteAppAssignments("s.user.js", "Script", setOf("k1"), isSaving = true),
            UserScriptsSettingsModal.ConfirmDeleteScript("s.user.js", "Script", attachedCount = 1),
            UserScriptsSettingsModal.InstallFromUrl(urlDraft = "   ", isFetching = false),
            UserScriptsSettingsModal.ReviewExternalScript(
                suggestedFileName = "s.user.js",
                rawSource = "// src",
                parsedDisplayName = "Script",
                parsedVersion = "1.0",
                runAt = UserScriptRunAt.DOCUMENT_IDLE,
                matchPatterns = emptyList(),
                isCompatible = false,
                attachTargets = emptyList(),
                selectedAttachKeys = emptySet(),
            ),
        )
        val libraryScriptModals: List<UserScriptLibraryModal> = listOf(
            UserScriptLibraryModal.PreviewLibraryScript(
                item = libraryScript,
                rawSource = "// body",
                isCompatible = true,
                isInstalling = true,
            ),
            UserScriptLibraryModal.CustomUserScriptCatalogUrl(isValidating = true),
        )
        val editorModals: List<TextFileEditorModal> = listOf(
            TextFileEditorModal.ConfirmDiscardEditorChanges("s.user.js"),
        )
        assertEquals(8, settingsScriptModals.size + libraryScriptModals.size + editorModals.size)
        settingsScriptModals.forEach { AdminModalPolicy.describeUserScriptsSettingsModal(it) }
        libraryScriptModals.forEach { AdminModalPolicy.describeUserScriptLibraryModal(it) }
        editorModals.forEach { AdminModalPolicy.describeTextFileEditorModal(it) }
        assertFalse(AdminModalPolicy.describeUserScriptsSettingsModal(settingsScriptModals[3]).primaryActionEnabled)
        assertTrue(
            AdminModalPolicy.describeUserScriptsSettingsModal(
                UserScriptsSettingsModal.InstallFromUrl("https://ex.com/a.user.js", isFetching = false),
            ).primaryActionEnabled,
        )
        assertFalse(AdminModalPolicy.describeUserScriptsSettingsModal(settingsScriptModals[4]).primaryActionEnabled) // !isCompatible
        assertTrue(AdminModalPolicy.describeUserScriptLibraryModal(libraryScriptModals[0]).isBusy) // isInstalling

        // 6. BackupRestoreModal (4 variants)
        val backupModals: List<BackupRestoreModal> = listOf(
            BackupRestoreModal.ExportOptions(null, null, totalCount = 0),
            BackupRestoreModal.RestorePassphrasePrompt(2, 1, isDecrypting = true),
            BackupRestoreModal.RestorePreview(listOf(restoreCandidate), emptyList(), isApplying = true),
            BackupRestoreModal.BackupResultSummary(isRestore = true, succeededCount = 0, skippedCount = 1, failedNames = listOf("a.litebox"), missingUserScripts = emptyList()),
        )
        assertEquals(4, backupModals.size)
        backupModals.forEach { AdminModalPolicy.describeBackupRestoreModal(it) }
        assertFalse(AdminModalPolicy.describeBackupRestoreModal(backupModals[0]).primaryActionEnabled)
        assertFalse(AdminModalPolicy.describeBackupRestoreModal(backupModals[2]).primaryActionEnabled)
        assertTrue(AdminModalPolicy.isBackupSummaryError(backupModals[3] as BackupRestoreModal.BackupResultSummary))
        assertFalse(
            AdminModalPolicy.isBackupSummaryError(
                BackupRestoreModal.BackupResultSummary(true, succeededCount = 1, skippedCount = 0, failedNames = listOf("b.litebox"), missingUserScripts = emptyList()),
            ),
        )

        // 7. SandboxPolicyModal (2 variants)
        val sandboxModals: List<SandboxPolicyModal> = listOf(
            SandboxPolicyModal.EditDomainRule(
                hostPatternDraft = "bank.example",
                existingOwnerLabel = "Red",
                isReassigningFromOtherSandbox = true,
                isSaving = true,
            ),
            SandboxPolicyModal.ConfirmDeleteDomainRule(sandboxRule),
        )
        assertEquals(2, sandboxModals.size)
        sandboxModals.forEach { AdminModalPolicy.describeSandboxPolicyModal(it) }
        val domainRuleUi = AdminModalPolicy.resolveSandboxDomainRuleModalUiState(
            modal = sandboxModals[0] as SandboxPolicyModal.EditDomainRule,
            sandboxId = SandboxId.BuiltIn(Sandbox.DEFAULT),
        )
        assertTrue(domainRuleUi.showReassignmentWarning)
        assertTrue(domainRuleUi.showDefaultSandboxUnsupported)
        assertFalse(domainRuleUi.inputsAndSaveEnabled)

        // Total = 53 variants verified
        assertEquals(
            53,
            homeModals.size + createModals.size + libraryModals.size + settingsModals.size +
                uaModals.size + settingsScriptModals.size + libraryScriptModals.size + editorModals.size +
                backupModals.size + sandboxModals.size,
        )
    }

    @Test
    fun derivedHelpers_handleTruncationPreviewInstallFallbackConflictSummaryAndPolicyPairs() {
        val exactMax = "x".repeat(AdminModalPolicy.MAX_PREVIEW_SOURCE_CHARS)
        assertEquals(exactMax, AdminModalPolicy.truncateScriptPreviewSource(exactMax))
        val overMax = "x".repeat(AdminModalPolicy.MAX_PREVIEW_SOURCE_CHARS + 50)
        assertEquals(exactMax + "\n…", AdminModalPolicy.truncateScriptPreviewSource(overMax))

        val item = UserScriptLibraryItem(id = "id1", name = "Dark Mode", fileName = "dark_mode.user.js")
        val previewModal = UserScriptLibraryModal.PreviewLibraryScript(item, "// code", isCompatible = true)
        assertFalse(
            AdminModalPolicy.resolvePreviewLibraryScriptInstalled(
                modal = previewModal,
                userScriptLibraryState = UserScriptLibraryUiState(),
            ),
        )
        assertTrue(
            AdminModalPolicy.resolvePreviewLibraryScriptInstalled(
                modal = previewModal.copy(isInstalled = true),
                userScriptLibraryState = UserScriptLibraryUiState(),
            ),
        )
        assertTrue(
            AdminModalPolicy.resolvePreviewLibraryScriptInstalled(
                modal = previewModal,
                userScriptLibraryState = UserScriptLibraryUiState(
                    items = listOf(UserScriptLibraryItemUi(item = item, installedFileName = "dark_mode.user.js")),
                ),
            ),
        )

        val preview = BackupRestoreModal.RestorePreview(
            items = listOf(
                RestoredArchiveCandidateUi("1.litebox", "k1", "App1", "https://1.example/", Sandbox.RED, false, true, listOf("a.js", "b.js")),
                RestoredArchiveCandidateUi("2.litebox", "k2", "App2", "https://2.example/", Sandbox.BLUE, true, false, listOf("b.js", "c.js")),
            ),
            skippedFileNames = emptyList(),
        )
        val summary = AdminModalPolicy.resolveRestorePreviewSummary(preview)
        assertEquals(1, summary.conflictCount)
        assertEquals(listOf("a.js", "b.js", "c.js"), summary.allMissingScripts)

        RestoreConflictPolicy.entries.forEach { policy ->
            val (titleRes, descRes) = AdminModalPolicy.restoreConflictPolicyStringRes(policy)
            assertTrue(titleRes != 0 && descRes != 0)
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun flowSliceAndCrossOverlayBackHandoff_suppressUnrelatedEmissionsAndReleaseBackImmediately() =
        runTest(UnconfinedTestDispatcher()) {
            val modal = AdminHomeModal.CreateTag(draftName = "News")
            val stateFlow = MutableStateFlow(AdminHomeUiState(activeModal = null, searchQuery = ""))
            val slice = stateFlow.prepareSlice { it.activeModal }
            assertEquals(null, slice.initial)

            val emissions = mutableListOf<AdminHomeModal?>()
            val collectJob = launch {
                slice.flow.take(3).toList(emissions)
            }

            // Unrelated screen field mutation must NOT trigger modal slice emission
            stateFlow.value = stateFlow.value.copy(searchQuery = "unrelated")
            // Modal transition emits cleanly
            stateFlow.value = stateFlow.value.copy(activeModal = modal)
            // Handoff: dismiss Home modal so BackupRestore overlay on top becomes sole active back handler
            stateFlow.value = stateFlow.value.copy(activeModal = null)
            collectJob.join()

            assertEquals(listOf(null, modal, null), emissions)

            // Cross-overlay back handoff check
            assertFalse(resolveAnimatedModalBackEnabled(isLiveModalPresent = false, hostAllowsModalBack = true))
            assertTrue(resolveAnimatedModalBackEnabled(isLiveModalPresent = true, hostAllowsModalBack = true))
        }
}
