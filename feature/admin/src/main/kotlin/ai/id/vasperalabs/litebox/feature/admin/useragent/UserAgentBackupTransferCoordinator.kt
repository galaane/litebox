package ai.id.vasperalabs.litebox.feature.admin.useragent

import ai.id.vasperalabs.litebox.core.database.LiteAppRepository
import ai.id.vasperalabs.litebox.core.database.UserAgentPresetRepository
import ai.id.vasperalabs.litebox.core.domain.runCancellableCatching
import ai.id.vasperalabs.litebox.core.model.BundledUserAgentItem
import ai.id.vasperalabs.litebox.core.model.CoreWebViewSettings
import ai.id.vasperalabs.litebox.core.model.DEFAULT_LITE_APP_KEY
import ai.id.vasperalabs.litebox.core.model.DomainUserAgentRule
import ai.id.vasperalabs.litebox.core.model.MergeDomainRulesResult
import ai.id.vasperalabs.litebox.core.model.UserAgentConfigBackup
import ai.id.vasperalabs.litebox.core.model.UserAgentConfigBackupCodec
import ai.id.vasperalabs.litebox.core.model.UserAgentPreset
import ai.id.vasperalabs.litebox.core.model.UserAgentSource
import ai.id.vasperalabs.litebox.core.prefs.PrefsRepository
import ai.id.vasperalabs.litebox.feature.admin.AdminToastKey
import ai.id.vasperalabs.litebox.feature.admin.UserAgentConfigTransferGateway
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

/**
 * Coordinates SAF JSON export and import/restore of User-Agent defaults, OAuth compat,
 * custom presets, and v2 per-domain rules through [UserAgentConfigBackupCodec].
 */
internal class UserAgentBackupTransferCoordinator(
    private val scope: CoroutineScope,
    private val liteAppRepository: LiteAppRepository,
    private val userAgentPresetRepository: UserAgentPresetRepository,
    private val prefsRepository: PrefsRepository,
    private val backupTransferGateway: UserAgentConfigTransferGateway,
    private val ioDispatcher: CoroutineDispatcher,
    private val defaultDispatcher: CoroutineDispatcher,
    private val clock: () -> Long,
    private val state: MutableStateFlow<UserAgentAdminUiState>,
    private val emitEffect: (UserAgentAdminEffect) -> Unit,
    private val awaitPendingPersistenceWrites: suspend () -> Unit,
    private val awaitQueuedWrite: suspend (suspend () -> RestoredImportSnapshot) -> Result<RestoredImportSnapshot>,
    private val runMigrationSafely: suspend () -> Unit,
    private val getAllDomainRulesFromSource: suspend () -> List<DomainUserAgentRule>,
    private val mergeImportedDomainRulesInSource: suspend (List<DomainUserAgentRule>) -> MergeDomainRulesResult,
    private val resolveChromeMajorVersionSafe: () -> String,
    private val resolveUserAgentPreviewSafe: suspend (String, String, Boolean) -> UserAgentAdminPreviewUi?,
    private val onRestoredStateCommitted: (CoreWebViewSettings, Boolean) -> Unit,
) {
    data class RestoredImportSnapshot(
        val defaultSettings: CoreWebViewSettings,
        val oauthUaCompatEnabled: Boolean,
        val presets: List<UserAgentPreset>,
        val domainRules: List<DomainUserAgentRule>,
        val summary: UserAgentBackupImportSummary,
    )

    private var backupJob: Job? = null

    fun cancelAll() {
        backupJob?.cancel()
        backupJob = null
    }

    fun handleRequestExportConfig() {
        emitEffect(
            UserAgentAdminEffect.LaunchExportJson(suggestedFileName = UserAgentAdminViewModel.DEFAULT_BACKUP_FILE_NAME),
        )
    }

    fun handleExportUriSelected(uriString: String?) {
        if (uriString.isNullOrBlank()) return
        if (state.value.isBackingUp || backupJob?.isActive == true) return

        state.update { it.copy(isBackingUp = true) }
        backupJob = scope.launch {
            val exportResult = runCancellableCatching {
                awaitPendingPersistenceWrites()
                val backup = withContext(ioDispatcher) {
                    runMigrationSafely()
                    val defaultSettings = liteAppRepository.getSettings(DEFAULT_LITE_APP_KEY)
                    val oauthCompat = prefsRepository.isOAuthUaCompatEnabled()
                    val customPresets = userAgentPresetRepository.getAllPresets()
                        .filter { it.source == UserAgentSource.USER }
                        .map { BundledUserAgentItem(title = it.title, userAgent = it.userAgent) }
                    val domainRules = getAllDomainRulesFromSource()
                    UserAgentConfigBackup(
                        schemaVersion = UserAgentConfigBackup.CURRENT_SCHEMA_VERSION,
                        exportedAtMs = clock(),
                        defaultUserAgent = defaultSettings.userAgent,
                        defaultDesktopMode = defaultSettings.desktopMode,
                        oauthUaCompatEnabled = oauthCompat,
                        customPresets = customPresets,
                        domainRules = domainRules,
                    )
                }
                val jsonPayload = withContext(defaultDispatcher) {
                    UserAgentConfigBackupCodec.encode(backup)
                }
                withContext(ioDispatcher) {
                    backupTransferGateway.writeJsonToUri(uriString, jsonPayload).getOrThrow()
                }
            }
            coroutineContext.ensureActive()

            state.update { it.copy(isBackingUp = false) }
            exportResult.onSuccess {
                emitEffect(UserAgentAdminEffect.ShowToast(AdminToastKey.UA_BACKUP_EXPORTED))
            }.onFailure {
                emitEffect(UserAgentAdminEffect.ShowToast(AdminToastKey.UA_BACKUP_FAILED))
            }
        }
    }

    fun handleRequestImportConfig() {
        emitEffect(UserAgentAdminEffect.LaunchImportJson)
    }

    fun handleImportUriSelected(uriString: String?) {
        if (uriString.isNullOrBlank()) return
        if (state.value.isBackingUp || backupJob?.isActive == true) return

        state.update { it.copy(isBackingUp = true) }
        backupJob = scope.launch {
            val importResult = runCancellableCatching {
                awaitPendingPersistenceWrites()
                val rawJson = withContext(ioDispatcher) {
                    backupTransferGateway.readJsonFromUri(uriString).getOrThrow()
                }
                val parsed = withContext(defaultDispatcher) {
                    UserAgentConfigBackupCodec.decodeAndNormalize(rawJson).getOrThrow()
                }
                val backup = parsed.backup

                val restoredState = awaitQueuedWrite {
                    runMigrationSafely()
                    prefsRepository.setOAuthUaCompatEnabled(backup.oauthUaCompatEnabled)
                    val currentDefault = liteAppRepository.getSettings(DEFAULT_LITE_APP_KEY)
                    val updatedDefault = currentDefault.copy(
                        userAgent = backup.defaultUserAgent,
                        desktopMode = backup.defaultDesktopMode,
                    )
                    liteAppRepository.updateSettings(DEFAULT_LITE_APP_KEY, updatedDefault)

                    for (item in backup.customPresets) {
                        userAgentPresetRepository.addUserPreset(item.title, item.userAgent)
                    }
                    val mergeRulesResult = mergeImportedDomainRulesInSource(backup.domainRules)

                    val presets = userAgentPresetRepository.getAllPresets()
                    val domainRules = getAllDomainRulesFromSource()
                    val finalDefault = liteAppRepository.getSettings(DEFAULT_LITE_APP_KEY)
                    val finalOAuthCompat = prefsRepository.isOAuthUaCompatEnabled()
                    val summary = UserAgentBackupImportSummary(
                        importedPresetCount = backup.customPresets.size,
                        importedRuleCount = mergeRulesResult.addedCount + mergeRulesResult.updatedCount,
                        skippedPresetCount = parsed.skippedPresets,
                        skippedRuleCount = parsed.skippedRules + mergeRulesResult.droppedDueToLimitCount,
                    )
                    RestoredImportSnapshot(
                        defaultSettings = finalDefault,
                        oauthUaCompatEnabled = finalOAuthCompat,
                        presets = presets,
                        domainRules = domainRules,
                        summary = summary,
                    )
                }.getOrThrow()

                val preview = resolveUserAgentPreviewSafe(
                    resolveChromeMajorVersionSafe(),
                    restoredState.defaultSettings.userAgent,
                    restoredState.defaultSettings.desktopMode,
                )
                restoredState to preview
            }
            coroutineContext.ensureActive()

            importResult.onSuccess { (restored, preview) ->
                onRestoredStateCommitted(restored.defaultSettings, restored.oauthUaCompatEnabled)
                state.update {
                    it.copy(
                        isBackingUp = false,
                        defaultUserAgent = restored.defaultSettings.userAgent,
                        defaultDesktopMode = restored.defaultSettings.desktopMode,
                        preview = preview ?: it.preview,
                        oauthUaCompatEnabled = restored.oauthUaCompatEnabled,
                        presets = restored.presets,
                        domainRules = restored.domainRules,
                        lastImportSummary = restored.summary,
                    )
                }
                emitEffect(
                    UserAgentAdminEffect.ShowToast(
                        key = AdminToastKey.UA_BACKUP_RESTORED,
                        arg = formatImportSummaryArg(restored.summary),
                    ),
                )
            }.onFailure {
                state.update { it.copy(isBackingUp = false) }
                emitEffect(UserAgentAdminEffect.ShowToast(AdminToastKey.UA_BACKUP_FAILED))
            }
        }
    }

    private fun formatImportSummaryArg(summary: UserAgentBackupImportSummary): String {
        val skipped = summary.skippedPresetCount + summary.skippedRuleCount
        val base = "${summary.importedPresetCount} presets, ${summary.importedRuleCount} rules"
        return if (skipped > 0) "$base ($skipped skipped)" else base
    }
}
