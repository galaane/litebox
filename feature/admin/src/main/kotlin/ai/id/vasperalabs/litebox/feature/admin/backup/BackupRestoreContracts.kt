package ai.id.vasperalabs.litebox.feature.admin.backup

import androidx.compose.runtime.Immutable
import ai.id.vasperalabs.litebox.core.model.CustomSandboxProfile
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.feature.admin.AdminToastKey

/** Policy applied when restoring a `.litebox` archive whose storage key already exists in `litebox.db`. */
enum class RestoreConflictPolicy {
    SKIP,
    OVERWRITE,
    IMPORT_AS_COPY,
}

/** UI projection of a validated `.litebox` archive candidate awaiting restore confirmation. */
@Immutable
data class RestoredArchiveCandidateUi(
    val sourceFileName: String,
    val key: String,
    val name: String,
    val startUrl: String,
    val sandbox: Sandbox,
    val hasIcon: Boolean,
    val conflictsWithExisting: Boolean,
    val missingUserScripts: List<String>,
    val sandboxId: SandboxId = SandboxId.BuiltIn(sandbox),
    val customProfile: CustomSandboxProfile? = null,
)

/** Immutable UI state rendered by Backup & Restore modal hosts and progress indicators. */
@Immutable
data class BackupRestoreUiState(
    val isBusy: Boolean = false,
    val busyLabel: String? = null,
    val activeModal: BackupRestoreModal? = null,
)

/** In-window modal dialog states owned by `BackupRestoreViewModel`. */
sealed interface BackupRestoreModal {
    @Immutable
    data class ExportOptions(
        val targetKey: String?,
        val targetName: String?,
        val totalCount: Int,
        val encryptWithPassphrase: Boolean = false,
        val passphraseDraft: String = "",
        val confirmPassphraseDraft: String = "",
        val error: String? = null,
    ) : BackupRestoreModal

    @Immutable
    data class RestorePassphrasePrompt(
        val lockedCount: Int,
        val decodedSoFarCount: Int,
        val passphraseDraft: String = "",
        val isDecrypting: Boolean = false,
        val error: String? = null,
    ) : BackupRestoreModal

    @Immutable
    data class RestorePreview(
        val items: List<RestoredArchiveCandidateUi>,
        val skippedFileNames: List<String>,
        val conflictPolicy: RestoreConflictPolicy = RestoreConflictPolicy.SKIP,
        val isApplying: Boolean = false,
    ) : BackupRestoreModal

    @Immutable
    data class BackupResultSummary(
        val isRestore: Boolean,
        val succeededCount: Int,
        val skippedCount: Int,
        val failedNames: List<String>,
        val missingUserScripts: List<String>,
    ) : BackupRestoreModal
}

/** User and SAF-launcher events processed by `BackupRestoreViewModel`. */
sealed interface BackupRestoreEvent {
    data object DismissModal : BackupRestoreEvent
    data class OpenSingleExport(val liteAppKey: String, val liteAppName: String) : BackupRestoreEvent
    data object OpenBatchExport : BackupRestoreEvent
    data class ToggleEncryptExport(val enabled: Boolean) : BackupRestoreEvent
    data class UpdateExportPassphrase(val passphrase: String) : BackupRestoreEvent
    data class UpdateExportConfirmPassphrase(val passphrase: String) : BackupRestoreEvent
    data object ConfirmExportOptions : BackupRestoreEvent
    data class OnSingleBackupUriSelected(val uriString: String?) : BackupRestoreEvent
    data class OnBackupDirectorySelected(val treeUriString: String?) : BackupRestoreEvent
    data object RequestStartRestore : BackupRestoreEvent
    data class OnRestoreArchivesPicked(val uriStrings: List<String>) : BackupRestoreEvent
    data class UpdateRestorePassphrase(val passphrase: String) : BackupRestoreEvent
    data object SubmitRestorePassphrase : BackupRestoreEvent
    data object SkipEncryptedAndContinue : BackupRestoreEvent
    data class SelectConflictPolicy(val policy: RestoreConflictPolicy) : BackupRestoreEvent
    data object ConfirmApplyRestore : BackupRestoreEvent
}

/** One-shot side effects emitted by `BackupRestoreViewModel` for SAF launchers, toasts, and sibling VM reloads. */
sealed interface BackupRestoreEffect {
    data class LaunchCreateSingleBackupDocument(val suggestedFileName: String) : BackupRestoreEffect
    data object LaunchSelectBackupDirectory : BackupRestoreEffect
    data object LaunchPickRestoreArchives : BackupRestoreEffect
    data object NotifyLiteAppsRestored : BackupRestoreEffect
    data class ShowToast(val key: AdminToastKey, val arg: String? = null) : BackupRestoreEffect
}
