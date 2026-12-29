package com.galaane.litebox.feature.admin.ui

import androidx.annotation.StringRes
import androidx.compose.runtime.Immutable
import com.galaane.litebox.core.model.Sandbox
import com.galaane.litebox.core.model.SandboxId
import com.galaane.litebox.feature.admin.R
import com.galaane.litebox.feature.admin.backup.BackupRestoreModal
import com.galaane.litebox.feature.admin.backup.RestoreConflictPolicy
import com.galaane.litebox.feature.admin.create.CreateLiteAppModal
import com.galaane.litebox.feature.admin.create.LiteAppsLibraryModal
import com.galaane.litebox.feature.admin.home.AdminHomeModal
import com.galaane.litebox.feature.admin.sandbox.SandboxPolicyModal
import com.galaane.litebox.feature.admin.settings.GlobalSettingsModal
import com.galaane.litebox.feature.admin.useragent.UserAgentAdminModal
import com.galaane.litebox.feature.admin.userscripts.TextFileEditorModal
import com.galaane.litebox.feature.admin.userscripts.UserScriptLibraryModal
import com.galaane.litebox.feature.admin.userscripts.UserScriptLibraryUiState
import com.galaane.litebox.feature.admin.userscripts.UserScriptsSettingsModal
import com.galaane.litebox.feature.admin.userscripts.UserScriptsUiState

/** High-level modal rendering descriptor used by `AdminModalHost` and characterization tests. */
@Immutable
internal data class AdminModalBehavior(
    @StringRes val titleRes: Int? = null,
    val primaryActionEnabled: Boolean = true,
    val inputsEnabled: Boolean = true,
    val isBusy: Boolean = false,
    val destructive: Boolean = false,
    val usesPluralMessage: Boolean = false,
)

/** Summary derived from [BackupRestoreModal.RestorePreview.items] for UI banners and headers. */
@Immutable
internal data class RestorePreviewSummary(
    val conflictCount: Int,
    val allMissingScripts: List<String>,
)

/** Visibility and state flags for `SandboxPolicyModal.EditDomainRule`. */
@Immutable
internal data class SandboxDomainRuleModalUiState(
    val showReassignmentWarning: Boolean,
    val showDefaultSandboxUnsupported: Boolean,
    val inputsAndSaveEnabled: Boolean,
)

/** Pure-Kotlin modal branch policy helpers consumed across `feature/admin/ui/modals/`. */
internal object AdminModalPolicy {
    const val MAX_PREVIEW_SOURCE_CHARS: Int = 2_000

    fun describeHomeModal(modal: AdminHomeModal): AdminModalBehavior = when (modal) {
        is AdminHomeModal.LiteAppActions -> AdminModalBehavior(titleRes = null)
        is AdminHomeModal.ChangeSandbox -> AdminModalBehavior(titleRes = null)
        is AdminHomeModal.ConfirmDeleteLiteApp -> AdminModalBehavior(
            titleRes = R.string.admin_modal_delete_app_title,
            destructive = true,
        )
        is AdminHomeModal.IncognitoEditPrompt -> AdminModalBehavior(
            titleRes = R.string.admin_modal_incognito_edit_title,
            destructive = false,
        )
        is AdminHomeModal.CreateTag -> AdminModalBehavior(
            titleRes = R.string.admin_modal_create_tag_title,
        )
        is AdminHomeModal.RenameTag -> AdminModalBehavior(
            titleRes = R.string.admin_modal_rename_tag_title,
        )
        is AdminHomeModal.ConfirmDeleteTag -> AdminModalBehavior(
            titleRes = R.string.admin_modal_delete_tag_title,
            destructive = true,
            usesPluralMessage = modal.assignedCount > 0,
        )
        is AdminHomeModal.FolderContents -> AdminModalBehavior(titleRes = null)
        is AdminHomeModal.FolderActions -> AdminModalBehavior(titleRes = null)
        is AdminHomeModal.CreateFolder -> AdminModalBehavior(
            titleRes = R.string.admin_modal_create_folder_title,
        )
        is AdminHomeModal.ManageFolderApps -> AdminModalBehavior(
            titleRes = R.string.admin_modal_manage_folder_title,
        )
        is AdminHomeModal.RenameFolder -> AdminModalBehavior(
            titleRes = R.string.admin_modal_rename_folder_title,
        )
        is AdminHomeModal.ConfirmDeleteFolder -> AdminModalBehavior(
            titleRes = R.string.admin_modal_delete_folder_title,
            destructive = true,
            usesPluralMessage = modal.memberCount > 0,
        )
        is AdminHomeModal.MoveToFolder -> AdminModalBehavior(
            titleRes = R.string.admin_modal_move_to_folder_title,
        )
    }

    fun describeCreateLiteAppModal(modal: CreateLiteAppModal): AdminModalBehavior = when (modal) {
        is CreateLiteAppModal.ThemeColorPicker -> AdminModalBehavior(
            titleRes = R.string.admin_modal_theme_color_title,
        )
        CreateLiteAppModal.SandboxPicker -> AdminModalBehavior(titleRes = null)
        is CreateLiteAppModal.ConfirmDuplicateUrl -> AdminModalBehavior(
            titleRes = R.string.admin_modal_duplicate_title,
        )
    }

    fun describeLiteAppsLibraryModal(modal: LiteAppsLibraryModal): AdminModalBehavior = when (modal) {
        is LiteAppsLibraryModal.CustomCatalogUrl -> AdminModalBehavior(
            titleRes = R.string.admin_modal_custom_catalog_title,
            primaryActionEnabled = !modal.isValidating,
            inputsEnabled = !modal.isValidating,
            isBusy = modal.isValidating,
        )
    }

    fun describeGlobalSettingsModal(modal: GlobalSettingsModal): AdminModalBehavior = when (modal) {
        is GlobalSettingsModal.SearchEnginePicker -> AdminModalBehavior(
            titleRes = R.string.admin_modal_search_engine_title,
            primaryActionEnabled = canApplyCustomSearchEngine(modal),
        )
        is GlobalSettingsModal.SyncFrequencyPicker -> AdminModalBehavior(
            titleRes = R.string.admin_modal_sync_frequency_title,
        )
        is GlobalSettingsModal.RenameSandbox -> AdminModalBehavior(
            titleRes = R.string.admin_modal_rename_sandbox_title,
        )
        is GlobalSettingsModal.ConfirmClearSandbox -> AdminModalBehavior(
            titleRes = R.string.admin_modal_clear_sandbox_title,
            destructive = true,
            usesPluralMessage = modal.activeTaskCount > 0,
        )
        is GlobalSettingsModal.MaxSandboxProcessesPicker -> AdminModalBehavior(
            titleRes = R.string.admin_modal_max_sandbox_processes_title,
        )
        is GlobalSettingsModal.SandboxIdleTimeoutPicker -> AdminModalBehavior(
            titleRes = R.string.admin_modal_sandbox_idle_timeout_title,
        )
        GlobalSettingsModal.ConfirmClearCache -> AdminModalBehavior(
            titleRes = R.string.admin_modal_clear_cache_title,
            destructive = false,
        )
        is GlobalSettingsModal.ConfirmClearCookiesAndSiteData -> AdminModalBehavior(
            titleRes = R.string.admin_modal_clear_cookies_title,
            destructive = true,
            usesPluralMessage = modal.activeColoredSandboxTasks > 0,
        )
        GlobalSettingsModal.ConfirmClearSslOverrides -> AdminModalBehavior(
            titleRes = R.string.admin_modal_clear_ssl_title,
            destructive = true,
        )
        is GlobalSettingsModal.AddBlockList -> AdminModalBehavior(
            titleRes = null,
            primaryActionEnabled = !modal.isSubmitting,
            inputsEnabled = !modal.isSubmitting,
            isBusy = modal.isSubmitting,
        )
        is GlobalSettingsModal.ConfirmDeleteBlockList -> AdminModalBehavior(
            titleRes = R.string.admin_modal_delete_blocklist_title,
            destructive = true,
        )
        is GlobalSettingsModal.CustomBlockerCatalogUrl -> AdminModalBehavior(
            titleRes = R.string.admin_modal_custom_blocker_title,
        )
        GlobalSettingsModal.OpenSourceLicenses -> AdminModalBehavior(
            titleRes = R.string.admin_modal_licenses_title,
        )
        is GlobalSettingsModal.CreateOrEditCustomProfile -> AdminModalBehavior(
            titleRes = if (modal.editingProfileId == null) {
                R.string.admin_modal_custom_profile_create_title
            } else {
                R.string.admin_modal_custom_profile_edit_title
            },
        )
        is GlobalSettingsModal.ConfirmDeleteCustomProfile -> AdminModalBehavior(
            titleRes = R.string.admin_modal_custom_profile_delete_title,
            destructive = true,
            usesPluralMessage = modal.assignedLiteAppCount > 0 || modal.activeTaskCount > 0,
        )
        is GlobalSettingsModal.ConfirmClearCustomProfile -> AdminModalBehavior(
            titleRes = R.string.admin_modal_clear_sandbox_title,
            destructive = true,
            usesPluralMessage = modal.activeTaskCount > 0,
        )
    }

    fun describeUserAgentAdminModal(modal: UserAgentAdminModal): AdminModalBehavior = when (modal) {
        is UserAgentAdminModal.EditDomainRule -> AdminModalBehavior(
            titleRes = if (modal.editingHostPattern == null) {
                R.string.admin_modal_ua_rule_add_title
            } else {
                R.string.admin_modal_ua_rule_edit_title
            },
            primaryActionEnabled = !modal.isSaving,
            inputsEnabled = !modal.isSaving,
            isBusy = modal.isSaving,
        )
        is UserAgentAdminModal.ConfirmDeleteDomainRule -> AdminModalBehavior(
            titleRes = R.string.admin_modal_ua_rule_delete_title,
            destructive = true,
        )
        is UserAgentAdminModal.CustomCatalogUrl -> AdminModalBehavior(
            titleRes = R.string.admin_modal_ua_catalog_title,
        )
        is UserAgentAdminModal.EditUserAgentPreset -> AdminModalBehavior(
            titleRes = if (modal.editingId != null) {
                R.string.admin_modal_ua_preset_edit_title
            } else {
                R.string.admin_modal_ua_preset_add_title
            },
        )
        is UserAgentAdminModal.ConfirmDeleteUserAgentPreset -> AdminModalBehavior(
            titleRes = R.string.admin_modal_ua_preset_delete_title,
            destructive = true,
            usesPluralMessage = modal.affectedLiteAppCount > 0,
        )
    }

    fun describeUserScriptsSettingsModal(
        modal: UserScriptsSettingsModal,
        userScriptsState: UserScriptsUiState = UserScriptsUiState(),
    ): AdminModalBehavior = when (modal) {
        is UserScriptsSettingsModal.CreateScript -> AdminModalBehavior(
            titleRes = R.string.admin_modal_create_script_title,
            primaryActionEnabled = !modal.isSaving,
            inputsEnabled = !modal.isSaving,
            isBusy = modal.isSaving,
        )
        is UserScriptsSettingsModal.ManageLiteAppAssignments -> AdminModalBehavior(
            titleRes = R.string.admin_modal_assign_scripts_title,
            primaryActionEnabled = !modal.isSaving && resolveManageAssignmentsCompatible(modal, userScriptsState),
            inputsEnabled = !modal.isSaving,
            isBusy = modal.isSaving,
        )
        is UserScriptsSettingsModal.ConfirmDeleteScript -> AdminModalBehavior(
            titleRes = R.string.admin_modal_delete_script_title,
            destructive = true,
            usesPluralMessage = modal.attachedCount > 0,
        )
        is UserScriptsSettingsModal.InstallFromUrl -> AdminModalBehavior(
            titleRes = R.string.admin_modal_install_url_title,
            primaryActionEnabled = !modal.isFetching && modal.urlDraft.isNotBlank(),
            inputsEnabled = !modal.isFetching,
            isBusy = modal.isFetching,
        )
        is UserScriptsSettingsModal.ReviewExternalScript -> AdminModalBehavior(
            titleRes = R.string.admin_modal_review_script_title,
            primaryActionEnabled = modal.isCompatible && !modal.isSaving,
            inputsEnabled = !modal.isSaving,
            isBusy = modal.isSaving,
        )
    }

    fun describeTextFileEditorModal(modal: TextFileEditorModal): AdminModalBehavior = when (modal) {
        is TextFileEditorModal.ConfirmDiscardEditorChanges -> AdminModalBehavior(
            titleRes = R.string.admin_modal_discard_editor_title,
            destructive = true,
        )
    }

    fun describeUserScriptLibraryModal(
        modal: UserScriptLibraryModal,
        userScriptLibraryState: UserScriptLibraryUiState = UserScriptLibraryUiState(),
    ): AdminModalBehavior = when (modal) {
        is UserScriptLibraryModal.PreviewLibraryScript -> {
            resolvePreviewLibraryScriptInstalled(
                modal = modal,
                userScriptLibraryState = userScriptLibraryState,
            )
            AdminModalBehavior(
                titleRes = R.string.admin_modal_preview_library_title,
                primaryActionEnabled = modal.isCompatible && !modal.isInstalling,
                inputsEnabled = !modal.isInstalling,
                isBusy = modal.isInstalling,
            )
        }
        is UserScriptLibraryModal.CustomUserScriptCatalogUrl -> AdminModalBehavior(
            titleRes = R.string.admin_modal_custom_scripts_catalog_title,
            primaryActionEnabled = !modal.isValidating,
            inputsEnabled = !modal.isValidating,
            isBusy = modal.isValidating,
        )
    }

    fun describeBackupRestoreModal(modal: BackupRestoreModal): AdminModalBehavior = when (modal) {
        is BackupRestoreModal.ExportOptions -> AdminModalBehavior(
            titleRes = if (modal.targetKey != null) {
                R.string.admin_modal_export_single_title
            } else {
                R.string.admin_modal_export_batch_title
            },
            primaryActionEnabled = modal.totalCount > 0,
            usesPluralMessage = modal.targetKey == null,
        )
        is BackupRestoreModal.RestorePassphrasePrompt -> AdminModalBehavior(
            titleRes = R.string.admin_modal_restore_passphrase_title,
            primaryActionEnabled = !modal.isDecrypting,
            inputsEnabled = !modal.isDecrypting,
            isBusy = modal.isDecrypting,
            usesPluralMessage = true,
        )
        is BackupRestoreModal.RestorePreview -> AdminModalBehavior(
            titleRes = R.string.admin_modal_restore_preview_title,
            primaryActionEnabled = !modal.isApplying && modal.items.isNotEmpty(),
            inputsEnabled = !modal.isApplying,
            isBusy = modal.isApplying,
            usesPluralMessage = true,
        )
        is BackupRestoreModal.BackupResultSummary -> AdminModalBehavior(
            titleRes = if (modal.isRestore) {
                R.string.admin_modal_restore_result_title
            } else {
                R.string.admin_modal_backup_result_title
            },
            usesPluralMessage = true,
        )
    }

    fun describeSandboxPolicyModal(modal: SandboxPolicyModal): AdminModalBehavior = when (modal) {
        is SandboxPolicyModal.EditDomainRule -> AdminModalBehavior(
            titleRes = if (modal.editingHostPattern == null) {
                R.string.admin_modal_domain_rule_add_title
            } else {
                R.string.admin_modal_domain_rule_edit_title
            },
            primaryActionEnabled = !modal.isSaving,
            inputsEnabled = !modal.isSaving,
            isBusy = modal.isSaving,
        )
        is SandboxPolicyModal.ConfirmDeleteDomainRule -> AdminModalBehavior(
            titleRes = R.string.admin_modal_domain_rule_delete_title,
            destructive = true,
        )
    }

    fun canApplyCustomSearchEngine(modal: GlobalSettingsModal.SearchEnginePicker): Boolean =
        modal.customDraft.isNotBlank()

    fun truncateScriptPreviewSource(rawSource: String): String =
        if (rawSource.length > MAX_PREVIEW_SOURCE_CHARS) {
            rawSource.take(MAX_PREVIEW_SOURCE_CHARS) + "\n…"
        } else {
            rawSource
        }

    fun resolveManageAssignmentsCompatible(
        modal: UserScriptsSettingsModal.ManageLiteAppAssignments,
        userScriptsState: UserScriptsUiState,
    ): Boolean = userScriptsState.scripts
        .firstOrNull { it.fileName == modal.fileName }
        ?.isCompatible ?: true

    fun resolvePreviewLibraryScriptInstalled(
        modal: UserScriptLibraryModal.PreviewLibraryScript,
        userScriptLibraryState: UserScriptLibraryUiState,
    ): Boolean = userScriptLibraryState.items
        .firstOrNull { it.item.id == modal.item.id }
        ?.let(::isUserScriptLibraryInstalled)
        ?: modal.isInstalled

    fun resolveRestorePreviewSummary(modal: BackupRestoreModal.RestorePreview): RestorePreviewSummary =
        RestorePreviewSummary(
            conflictCount = modal.items.count { it.conflictsWithExisting },
            allMissingScripts = modal.items.flatMap { it.missingUserScripts }.distinct(),
        )

    fun restoreConflictPolicyStringRes(policy: RestoreConflictPolicy): Pair<Int, Int> = when (policy) {
        RestoreConflictPolicy.SKIP ->
            R.string.admin_modal_restore_policy_skip to R.string.admin_modal_restore_policy_skip_desc
        RestoreConflictPolicy.OVERWRITE ->
            R.string.admin_modal_restore_policy_overwrite to R.string.admin_modal_restore_policy_overwrite_desc
        RestoreConflictPolicy.IMPORT_AS_COPY ->
            R.string.admin_modal_restore_policy_copy to R.string.admin_modal_restore_policy_copy_desc
    }

    fun isBackupSummaryError(modal: BackupRestoreModal.BackupResultSummary): Boolean =
        modal.succeededCount == 0 && modal.failedNames.isNotEmpty()

    fun resolveSandboxDomainRuleModalUiState(
        modal: SandboxPolicyModal.EditDomainRule,
        sandboxId: SandboxId,
    ): SandboxDomainRuleModalUiState = SandboxDomainRuleModalUiState(
        showReassignmentWarning = modal.isReassigningFromOtherSandbox && !modal.existingOwnerLabel.isNullOrBlank(),
        showDefaultSandboxUnsupported = sandboxId == SandboxId.BuiltIn(Sandbox.DEFAULT),
        inputsAndSaveEnabled = !modal.isSaving,
    )
}
