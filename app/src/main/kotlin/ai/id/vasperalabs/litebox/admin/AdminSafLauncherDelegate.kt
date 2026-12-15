package ai.id.vasperalabs.litebox.admin

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.ComponentActivity
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import ai.id.vasperalabs.litebox.feature.admin.AdminToastKey
import ai.id.vasperalabs.litebox.feature.admin.backup.BackupRestoreEvent
import ai.id.vasperalabs.litebox.feature.admin.create.CreateLiteAppEvent
import ai.id.vasperalabs.litebox.feature.admin.settings.GlobalSettingsEvent
import ai.id.vasperalabs.litebox.feature.admin.useragent.UserAgentAdminEvent
import ai.id.vasperalabs.litebox.feature.admin.userscripts.UserScriptsSettingsEvent
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * Coordinates the 11 SAF document, icon picker, default-browser role, and notification permission
 * launchers for [ai.id.vasperalabs.litebox.AdminActivity] behind pure-Kotlin seams so `:phoenix` / pre-init guards,
 * cancel/null-forwarding invariants, and failure toasts are directly testable on the JVM.
 */
internal class AdminSafLauncherDelegate(
    private val isHostInitialized: () -> Boolean,
    private val sdkInt: Int,
    private val hasNotificationPermission: () -> Boolean,
    private val decodeIconPng: suspend (String) -> ByteArray?,
    private val scope: CoroutineScope,
    private val launchIconPickerFn: (String) -> Unit,
    private val launchUserScriptPickerFn: (Array<String>) -> Unit,
    private val launchSingleBackupCreatorFn: (String) -> Unit,
    private val launchBackupDirectoryPickerFn: () -> Unit,
    private val launchRestoreArchivesPickerFn: (Array<String>) -> Unit,
    private val launchUserAgentExportCreatorFn: (String) -> Unit,
    private val launchUserAgentImportPickerFn: (Array<String>) -> Unit,
    private val launchSandboxConfigExportCreatorFn: (String) -> Unit,
    private val launchSandboxConfigImportPickerFn: (Array<String>) -> Unit,
    private val launchBrowserRoleIntentFn: (Intent) -> Unit,
    private val launchNotificationPermissionFn: (String) -> Unit,
    private val onCreateLiteAppEvent: (CreateLiteAppEvent) -> Unit,
    private val onUserScriptsSettingsEvent: (UserScriptsSettingsEvent) -> Unit,
    private val onBackupRestoreEvent: (BackupRestoreEvent) -> Unit,
    private val onUserAgentAdminEvent: (UserAgentAdminEvent) -> Unit,
    private val onGlobalSettingsEvent: (GlobalSettingsEvent) -> Unit,
    private val onRefreshGlobalSettingsOnHostStart: () -> Unit,
    private val onShowToast: (AdminToastKey) -> Unit,
) {
    private var iconDecodeJob: Job? = null

    fun onIconPickedResult(uriString: String?) {
        if (uriString == null || !isHostInitialized()) return
        iconDecodeJob?.cancel()
        iconDecodeJob = scope.launch {
            val pngBytes = try {
                decodeIconPng(uriString)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                null
            }
            if (pngBytes != null) {
                onCreateLiteAppEvent(CreateLiteAppEvent.OnLocalIconPicked(pngBytes))
            } else {
                onCreateLiteAppEvent(CreateLiteAppEvent.OnLocalIconPickFailed)
            }
        }
    }

    fun onUserScriptFileResult(uriString: String?) {
        if (uriString == null || !isHostInitialized()) return
        onUserScriptsSettingsEvent(UserScriptsSettingsEvent.ImportExternalUri(uriString))
    }

    fun onSingleBackupResult(uriString: String?) {
        if (!isHostInitialized()) return
        onBackupRestoreEvent(BackupRestoreEvent.OnSingleBackupUriSelected(uriString))
    }

    fun onBackupTreeResult(uriString: String?) {
        if (!isHostInitialized()) return
        onBackupRestoreEvent(BackupRestoreEvent.OnBackupDirectorySelected(uriString))
    }

    fun onRestoreArchivesResult(uriStrings: List<String>) {
        if (uriStrings.isEmpty() || !isHostInitialized()) return
        onBackupRestoreEvent(BackupRestoreEvent.OnRestoreArchivesPicked(uriStrings))
    }

    fun onUserAgentExportResult(uriString: String?) {
        if (!isHostInitialized()) return
        onUserAgentAdminEvent(UserAgentAdminEvent.OnExportUriSelected(uriString))
    }

    fun onUserAgentImportResult(uriString: String?) {
        if (!isHostInitialized()) return
        onUserAgentAdminEvent(UserAgentAdminEvent.OnImportUriSelected(uriString))
    }

    fun onSandboxConfigExportResult(uriString: String?) {
        if (!isHostInitialized()) return
        onGlobalSettingsEvent(GlobalSettingsEvent.OnExportSandboxConfigUriSelected(uriString))
    }

    fun onSandboxConfigImportResult(uriString: String?) {
        if (!isHostInitialized()) return
        onGlobalSettingsEvent(GlobalSettingsEvent.OnImportSandboxConfigUriSelected(uriString))
    }

    fun onBrowserRoleResult() {
        if (isHostInitialized()) {
            onRefreshGlobalSettingsOnHostStart()
        }
    }

    fun onNotificationPermissionResult(granted: Boolean) {
        if (isHostInitialized()) {
            onGlobalSettingsEvent(GlobalSettingsEvent.OnNotificationPermissionResult(granted))
        }
    }

    fun launchIconPicker() {
        try {
            launchIconPickerFn(ICON_PICKER_MIME_TYPE)
        } catch (_: Throwable) {
            onCreateLiteAppEvent(CreateLiteAppEvent.OnLocalIconPickFailed)
        }
    }

    fun launchUserScriptPicker() {
        try {
            launchUserScriptPickerFn(USERSCRIPT_PICKER_MIME_TYPES)
        } catch (_: Throwable) {
            onShowToast(AdminToastKey.USERSCRIPT_READ_FAILED)
        }
    }

    fun launchSingleBackupCreator(suggestedFileName: String) {
        try {
            launchSingleBackupCreatorFn(suggestedFileName)
        } catch (_: Throwable) {
            onBackupRestoreEvent(BackupRestoreEvent.OnSingleBackupUriSelected(null))
            onShowToast(AdminToastKey.BACKUP_EXPORT_FAILED)
        }
    }

    fun launchBackupDirectoryPicker() {
        try {
            launchBackupDirectoryPickerFn()
        } catch (_: Throwable) {
            onBackupRestoreEvent(BackupRestoreEvent.OnBackupDirectorySelected(null))
            onShowToast(AdminToastKey.BACKUP_EXPORT_FAILED)
        }
    }

    fun launchRestoreArchivesPicker() {
        try {
            launchRestoreArchivesPickerFn(RESTORE_PICKER_MIME_TYPES)
        } catch (_: Throwable) {
            onShowToast(AdminToastKey.BACKUP_RESTORE_FAILED)
        }
    }

    fun launchUserAgentExportCreator(suggestedFileName: String) {
        try {
            launchUserAgentExportCreatorFn(suggestedFileName)
        } catch (_: Throwable) {
            onUserAgentAdminEvent(UserAgentAdminEvent.OnExportUriSelected(null))
            onShowToast(AdminToastKey.UA_BACKUP_FAILED)
        }
    }

    fun launchUserAgentImportPicker() {
        try {
            launchUserAgentImportPickerFn(USER_AGENT_IMPORT_MIME_TYPES)
        } catch (_: Throwable) {
            onUserAgentAdminEvent(UserAgentAdminEvent.OnImportUriSelected(null))
            onShowToast(AdminToastKey.UA_BACKUP_FAILED)
        }
    }

    fun launchSandboxConfigExportCreator(suggestedFileName: String) {
        try {
            launchSandboxConfigExportCreatorFn(suggestedFileName)
        } catch (_: Throwable) {
            onGlobalSettingsEvent(GlobalSettingsEvent.OnExportSandboxConfigUriSelected(null))
            onShowToast(AdminToastKey.SANDBOX_BACKUP_FAILED)
        }
    }

    fun launchSandboxConfigImportPicker() {
        try {
            launchSandboxConfigImportPickerFn(SANDBOX_CONFIG_IMPORT_MIME_TYPES)
        } catch (_: Throwable) {
            onGlobalSettingsEvent(GlobalSettingsEvent.OnImportSandboxConfigUriSelected(null))
            onShowToast(AdminToastKey.SANDBOX_BACKUP_FAILED)
        }
    }

    fun launchBrowserRoleIntent(intent: Intent): Boolean = try {
        launchBrowserRoleIntentFn(intent)
        true
    } catch (_: Throwable) {
        false
    }

    fun requestNotificationPermissionIfNeeded() {
        if (sdkInt < Build.VERSION_CODES.TIRAMISU || hasNotificationPermission()) {
            onGlobalSettingsEvent(GlobalSettingsEvent.OnNotificationPermissionResult(true))
            return
        }
        try {
            launchNotificationPermissionFn(Manifest.permission.POST_NOTIFICATIONS)
        } catch (_: Throwable) {
            onGlobalSettingsEvent(GlobalSettingsEvent.OnNotificationPermissionResult(false))
        }
    }

    fun cancelJobs() {
        iconDecodeJob?.cancel()
        iconDecodeJob = null
    }

    internal companion object {
        const val ICON_PICKER_MIME_TYPE: String = "image/*"
        const val BACKUP_ARCHIVE_MIME_TYPE: String = "application/octet-stream"
        const val USER_AGENT_BACKUP_MIME_TYPE: String = "application/json"
        const val SANDBOX_CONFIG_MIME_TYPE: String = "application/json"
        val USERSCRIPT_PICKER_MIME_TYPES: Array<String> = arrayOf(
            "application/javascript",
            "text/javascript",
            "text/plain",
            "*/*",
        )
        val RESTORE_PICKER_MIME_TYPES: Array<String> = arrayOf(
            BACKUP_ARCHIVE_MIME_TYPE,
            "*/*",
        )
        val USER_AGENT_IMPORT_MIME_TYPES: Array<String> = arrayOf(
            USER_AGENT_BACKUP_MIME_TYPE,
            "text/plain",
            "*/*",
        )
        val SANDBOX_CONFIG_IMPORT_MIME_TYPES: Array<String> = arrayOf(
            SANDBOX_CONFIG_MIME_TYPE,
            "text/plain",
            "*/*",
        )
    }
}

/** Registers all 11 AndroidX `ActivityResultLauncher` contracts on [ComponentActivity] prior to `STARTED`. */
internal fun ComponentActivity.registerAdminSafLauncherDelegate(
    isHostInitialized: () -> Boolean,
    decodeIconPng: suspend (String) -> ByteArray?,
    scope: CoroutineScope,
    onCreateLiteAppEvent: (CreateLiteAppEvent) -> Unit,
    onUserScriptsSettingsEvent: (UserScriptsSettingsEvent) -> Unit,
    onBackupRestoreEvent: (BackupRestoreEvent) -> Unit,
    onUserAgentAdminEvent: (UserAgentAdminEvent) -> Unit,
    onGlobalSettingsEvent: (GlobalSettingsEvent) -> Unit,
    onRefreshGlobalSettingsOnHostStart: () -> Unit,
    onShowToast: (AdminToastKey) -> Unit,
): AdminSafLauncherDelegate {
    lateinit var delegate: AdminSafLauncherDelegate

    val pickIconImageLauncher =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            delegate.onIconPickedResult(uri?.toString())
        }
    val pickUserScriptFileLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            delegate.onUserScriptFileResult(uri?.toString())
        }
    val createSingleBackupLauncher =
        registerForActivityResult(
            ActivityResultContracts.CreateDocument(AdminSafLauncherDelegate.BACKUP_ARCHIVE_MIME_TYPE),
        ) { uri ->
            delegate.onSingleBackupResult(uri?.toString())
        }
    val selectBackupTreeLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
            delegate.onBackupTreeResult(uri?.toString())
        }
    val pickRestoreArchivesLauncher =
        registerForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            delegate.onRestoreArchivesResult(uris.map { it.toString() })
        }
    val exportUserAgentConfigLauncher =
        registerForActivityResult(
            ActivityResultContracts.CreateDocument(AdminSafLauncherDelegate.USER_AGENT_BACKUP_MIME_TYPE),
        ) { uri ->
            delegate.onUserAgentExportResult(uri?.toString())
        }
    val importUserAgentConfigLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            delegate.onUserAgentImportResult(uri?.toString())
        }
    val exportSandboxConfigLauncher =
        registerForActivityResult(
            ActivityResultContracts.CreateDocument(AdminSafLauncherDelegate.SANDBOX_CONFIG_MIME_TYPE),
        ) { uri ->
            delegate.onSandboxConfigExportResult(uri?.toString())
        }
    val importSandboxConfigLauncher =
        registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            delegate.onSandboxConfigImportResult(uri?.toString())
        }
    val requestBrowserRoleLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { _ ->
            delegate.onBrowserRoleResult()
        }
    val requestNotificationPermissionLauncher =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            delegate.onNotificationPermissionResult(granted)
        }

    delegate = AdminSafLauncherDelegate(
        isHostInitialized = isHostInitialized,
        sdkInt = Build.VERSION.SDK_INT,
        hasNotificationPermission = {
            ContextCompat.checkSelfPermission(
                this,
                Manifest.permission.POST_NOTIFICATIONS,
            ) == PackageManager.PERMISSION_GRANTED
        },
        decodeIconPng = decodeIconPng,
        scope = scope,
        launchIconPickerFn = { mimeType -> pickIconImageLauncher.launch(mimeType) },
        launchUserScriptPickerFn = { mimeTypes -> pickUserScriptFileLauncher.launch(mimeTypes) },
        launchSingleBackupCreatorFn = { name -> createSingleBackupLauncher.launch(name) },
        launchBackupDirectoryPickerFn = { selectBackupTreeLauncher.launch(null) },
        launchRestoreArchivesPickerFn = { mimeTypes -> pickRestoreArchivesLauncher.launch(mimeTypes) },
        launchUserAgentExportCreatorFn = { name -> exportUserAgentConfigLauncher.launch(name) },
        launchUserAgentImportPickerFn = { mimeTypes -> importUserAgentConfigLauncher.launch(mimeTypes) },
        launchSandboxConfigExportCreatorFn = { name -> exportSandboxConfigLauncher.launch(name) },
        launchSandboxConfigImportPickerFn = { mimeTypes -> importSandboxConfigLauncher.launch(mimeTypes) },
        launchBrowserRoleIntentFn = { intent -> requestBrowserRoleLauncher.launch(intent) },
        launchNotificationPermissionFn = { perm -> requestNotificationPermissionLauncher.launch(perm) },
        onCreateLiteAppEvent = onCreateLiteAppEvent,
        onUserScriptsSettingsEvent = onUserScriptsSettingsEvent,
        onBackupRestoreEvent = onBackupRestoreEvent,
        onUserAgentAdminEvent = onUserAgentAdminEvent,
        onGlobalSettingsEvent = onGlobalSettingsEvent,
        onRefreshGlobalSettingsOnHostStart = onRefreshGlobalSettingsOnHostStart,
        onShowToast = onShowToast,
    )
    return delegate
}
