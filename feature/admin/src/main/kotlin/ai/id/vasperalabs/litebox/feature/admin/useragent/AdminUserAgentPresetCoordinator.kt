package ai.id.vasperalabs.litebox.feature.admin.useragent

import ai.id.vasperalabs.litebox.core.database.DomainUserAgentRuleRepository
import ai.id.vasperalabs.litebox.core.database.LiteAppRepository
import ai.id.vasperalabs.litebox.core.database.UserAgentPresetRepository
import ai.id.vasperalabs.litebox.core.domain.runCancellableCatching
import ai.id.vasperalabs.litebox.core.domain.useragent.PresetValidationFailure
import ai.id.vasperalabs.litebox.core.domain.useragent.PresetValidationResult
import ai.id.vasperalabs.litebox.core.domain.useragent.UserAgentPresetCoordinator
import ai.id.vasperalabs.litebox.core.model.CoreWebViewSettings
import ai.id.vasperalabs.litebox.core.model.DEFAULT_LITE_APP_KEY
import ai.id.vasperalabs.litebox.core.model.DomainUserAgentRule
import ai.id.vasperalabs.litebox.core.model.UserAgentPreset
import ai.id.vasperalabs.litebox.core.model.UserAgentSource
import ai.id.vasperalabs.litebox.feature.admin.AdminToastKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.litebox_core.UserAgentResolution
import kotlin.coroutines.coroutineContext

/**
 * Coordinates global default UA / Desktop Mode settings, custom `USER` preset validation and atomic
 * CRUD propagation via `:core:domain`'s [UserAgentPresetCoordinator], delete impact counting,
 * and Rust Client-Hints preview updates.
 */
internal class AdminUserAgentPresetCoordinator(
    private val scope: CoroutineScope,
    private val liteAppRepository: LiteAppRepository,
    private val userAgentPresetRepository: UserAgentPresetRepository,
    domainUserAgentRuleRepository: DomainUserAgentRuleRepository?,
    ensureMigratedFn: (suspend () -> Unit)?,
    private val chromeMajorVersionProvider: () -> String,
    private val resolveUserAgentFn: (String, String?, Boolean) -> UserAgentResolution,
    private val defaultDispatcher: CoroutineDispatcher,
    private val state: MutableStateFlow<UserAgentAdminUiState>,
    private val emitEffect: (UserAgentAdminEffect) -> Unit,
    private val bumpMutation: () -> Unit,
    private val enqueuePersistenceWrite: (suspend () -> Unit) -> Unit,
    private val getAllDomainRulesFromSource: suspend () -> List<DomainUserAgentRule>,
    private val reloadLatestSnapshotIntoState: suspend () -> Unit,
) {
    private data class PresetMutationSnapshot(
        val presets: List<UserAgentPreset>,
        val domainRules: List<DomainUserAgentRule>,
        val defaultSettings: CoreWebViewSettings,
        val deletedTitle: String? = null,
    )

    private val presetCoordinator = UserAgentPresetCoordinator(
        userAgentPresetRepository = userAgentPresetRepository,
        liteAppRepository = liteAppRepository,
        ensureMigratedFn = ensureMigratedFn,
        propagateToV2DomainRules = domainUserAgentRuleRepository != null,
    )

    @Volatile
    var defaultBaseSettings: CoreWebViewSettings = CoreWebViewSettings()

    private var previewJob: Job? = null
    private var deleteCountJob: Job? = null

    fun cancelDeleteCountJob() {
        deleteCountJob?.cancel()
        deleteCountJob = null
    }

    fun cancelAll() {
        previewJob?.cancel()
        previewJob = null
        cancelDeleteCountJob()
    }

    suspend fun runMigrationSafely() {
        presetCoordinator.runMigrationSafely()
    }

    fun handleSelectDefaultUserAgent(userAgent: String) {
        updateDefaultSettings(transform = { it.withSelectedUserAgent(userAgent) })
    }

    fun handleSetDefaultDesktopMode(enabled: Boolean) {
        updateDefaultSettings(transform = { it.withDesktopMode(enabled) })
    }

    fun handleOpenAddUserAgentPresetModal() {
        state.update {
            it.copy(
                activeModal = UserAgentAdminModal.EditUserAgentPreset(
                    editingId = null,
                    title = "",
                    userAgent = "",
                    error = null,
                ),
            )
        }
    }

    fun handleOpenEditUserAgentPresetModal(preset: UserAgentPreset) {
        val authoritative = state.value.presets.firstOrNull { it.id == preset.id } ?: preset
        if (authoritative.source != UserAgentSource.USER) return
        state.update {
            it.copy(
                activeModal = UserAgentAdminModal.EditUserAgentPreset(
                    editingId = authoritative.id,
                    title = authoritative.title,
                    userAgent = authoritative.userAgent,
                    error = null,
                ),
            )
        }
    }

    fun handleUpdateUserAgentPresetFields(title: String, userAgent: String) {
        state.update { current ->
            val modal = current.activeModal as? UserAgentAdminModal.EditUserAgentPreset ?: return@update current
            current.copy(activeModal = modal.copy(title = title, userAgent = userAgent, error = null))
        }
    }

    fun handleSubmitUserAgentPreset() {
        val modal = state.value.activeModal as? UserAgentAdminModal.EditUserAgentPreset ?: return
        val presets = state.value.presets
        val editingId = modal.editingId
        if (editingId != null) {
            val existing = presets.firstOrNull { it.id == editingId }
            if (existing == null || existing.source != UserAgentSource.USER) return
        }

        val validated = when (
            val validation = presetCoordinator.validatePreset(
                rawTitle = modal.title,
                rawUserAgent = modal.userAgent,
                existingPresets = presets,
                editingId = editingId,
                maxTitleLength = MAX_PRESET_TITLE_LENGTH,
                rejectTitleControlChars = true,
            )
        ) {
            is PresetValidationResult.Invalid -> {
                state.update {
                    it.copy(
                        activeModal = modal.copy(
                            error = mapPresetValidationError(validation),
                        ),
                    )
                }
                return
            }
            is PresetValidationResult.Valid -> validation
        }

        bumpMutation()
        state.update { it.copy(activeModal = null) }

        if (editingId == null) {
            enqueuePersistenceWrite {
                runCancellableCatching {
                    presetCoordinator.addUserPreset(validated.title, validated.userAgent)
                }.onSuccess { updatedPresets ->
                    state.update { it.copy(presets = updatedPresets) }
                    emitEffect(
                        UserAgentAdminEffect.ShowToast(AdminToastKey.UA_PRESET_SAVED, arg = validated.title),
                    )
                }.onFailure {
                    emitEffect(UserAgentAdminEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                    reloadLatestSnapshotIntoState()
                }
            }
            return
        }

        enqueuePersistenceWrite {
            runCancellableCatching {
                val result = presetCoordinator.updateUserPresetAtomically(
                    id = editingId,
                    title = validated.title,
                    newUserAgent = validated.userAgent,
                    propagateToLiteApps = true,
                )
                val updatedRules = getAllDomainRulesFromSource()
                val updatedDefault = liteAppRepository.getSettings(DEFAULT_LITE_APP_KEY)
                result.applied to PresetMutationSnapshot(
                    presets = result.presets,
                    domainRules = updatedRules,
                    defaultSettings = updatedDefault,
                )
            }.onSuccess { (updated, snapshot) ->
                applyPresetMutationSnapshot(snapshot)
                if (updated) {
                    emitEffect(
                        UserAgentAdminEffect.ShowToast(AdminToastKey.UA_PRESET_SAVED, arg = validated.title),
                    )
                } else {
                    emitEffect(UserAgentAdminEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                }
            }.onFailure {
                emitEffect(UserAgentAdminEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                reloadLatestSnapshotIntoState()
            }
        }
    }

    fun handleRequestDeleteUserAgentPreset(preset: UserAgentPreset) {
        val authoritative = state.value.presets.firstOrNull { it.id == preset.id } ?: preset
        if (authoritative.source != UserAgentSource.USER) return

        state.update {
            it.copy(
                activeModal = UserAgentAdminModal.ConfirmDeleteUserAgentPreset(
                    preset = authoritative,
                    affectedLiteAppCount = 0,
                ),
            )
        }
        deleteCountJob?.cancel()
        deleteCountJob = scope.launch {
            val count = presetCoordinator.countAffectedLiteApps(authoritative.userAgent)
            coroutineContext.ensureActive()
            state.update { current ->
                val active = current.activeModal as? UserAgentAdminModal.ConfirmDeleteUserAgentPreset
                    ?: return@update current
                if (active.preset.id != authoritative.id) return@update current
                current.copy(activeModal = active.copy(affectedLiteAppCount = count))
            }
        }
    }

    fun handleConfirmDeleteUserAgentPreset(preset: UserAgentPreset) {
        val authoritative = state.value.presets.firstOrNull { it.id == preset.id } ?: preset
        cancelDeleteCountJob()
        state.update { it.copy(activeModal = null) }
        if (authoritative.source != UserAgentSource.USER) return

        bumpMutation()
        enqueuePersistenceWrite {
            runCancellableCatching {
                val result = presetCoordinator.deleteUserPresetAtomically(
                    id = authoritative.id,
                    resetLiteApps = true,
                )
                val updatedRules = getAllDomainRulesFromSource()
                val updatedDefault = liteAppRepository.getSettings(DEFAULT_LITE_APP_KEY)
                result.applied to PresetMutationSnapshot(
                    presets = result.presets,
                    domainRules = updatedRules,
                    defaultSettings = updatedDefault,
                    deletedTitle = authoritative.title,
                )
            }.onSuccess { (deleted, snapshot) ->
                applyPresetMutationSnapshot(snapshot)
                if (deleted) {
                    emitEffect(
                        UserAgentAdminEffect.ShowToast(
                            AdminToastKey.UA_PRESET_DELETED,
                            arg = snapshot.deletedTitle,
                        ),
                    )
                } else {
                    emitEffect(UserAgentAdminEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                }
            }.onFailure {
                emitEffect(UserAgentAdminEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                reloadLatestSnapshotIntoState()
            }
        }
    }

    fun resolveChromeMajorVersionSafe(): String =
        runCatching { chromeMajorVersionProvider() }
            .getOrNull()
            ?.trim()
            ?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
            ?: UserAgentAdminUiState.DEFAULT_CHROME_MAJOR_VERSION

    fun launchPreviewUpdate(userAgentSetting: String, desktopMode: Boolean) {
        val chromeMajor = state.value.chromeMajorVersion
        previewJob?.cancel()
        previewJob = scope.launch {
            val resolved = resolveUserAgentPreviewSafe(
                chromeMajor = chromeMajor,
                userAgentSetting = userAgentSetting,
                desktopMode = desktopMode,
            ) ?: return@launch
            val current = state.value
            if (current.defaultUserAgent == userAgentSetting && current.defaultDesktopMode == desktopMode) {
                state.update { it.copy(preview = resolved) }
            }
        }
    }

    suspend fun resolveUserAgentPreviewSafe(
        chromeMajor: String,
        userAgentSetting: String,
        desktopMode: Boolean,
    ): UserAgentAdminPreviewUi? = withContext(defaultDispatcher) {
        try {
            val resolved = resolveUserAgentFn(chromeMajor, userAgentSetting, desktopMode)
            val desktopModeOverride = desktopMode &&
                userAgentSetting != CoreWebViewSettings.USER_AGENT_DESKTOP &&
                resolved.userAgent != resolveUserAgentFn(chromeMajor, userAgentSetting, false).userAgent
            UserAgentAdminPreviewUi(
                userAgent = resolved.userAgent,
                secChUa = resolved.secChUa,
                secChUaMobile = resolved.secChUaMobile,
                secChUaPlatform = resolved.secChUaPlatform,
                sendClientHints = resolved.sendClientHints,
                needsJsSync = resolved.needsJsSync,
                jsPlatform = resolved.jsPlatform,
                hideUserAgentData = resolved.hideUserAgentData,
                desktopModeOverride = desktopModeOverride,
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Exception) {
            null
        }
    }

    private fun updateDefaultSettings(transform: (CoreWebViewSettings) -> CoreWebViewSettings) {
        bumpMutation()
        val optimistic = transform(defaultBaseSettings)
        defaultBaseSettings = optimistic
        state.update {
            it.copy(
                defaultUserAgent = optimistic.userAgent,
                defaultDesktopMode = optimistic.desktopMode,
            )
        }
        launchPreviewUpdate(
            userAgentSetting = optimistic.userAgent,
            desktopMode = optimistic.desktopMode,
        )
        enqueuePersistenceWrite {
            runCancellableCatching {
                val latest = liteAppRepository.getSettings(DEFAULT_LITE_APP_KEY)
                val persisted = transform(latest)
                liteAppRepository.updateSettings(DEFAULT_LITE_APP_KEY, persisted)
                defaultBaseSettings = persisted
            }.onFailure {
                emitEffect(UserAgentAdminEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                reloadLatestSnapshotIntoState()
            }
        }
    }

    private fun applyPresetMutationSnapshot(snapshot: PresetMutationSnapshot) {
        val defaultChanged = defaultBaseSettings.userAgent != snapshot.defaultSettings.userAgent ||
            defaultBaseSettings.desktopMode != snapshot.defaultSettings.desktopMode
        defaultBaseSettings = snapshot.defaultSettings
        state.update {
            it.copy(
                presets = snapshot.presets,
                domainRules = snapshot.domainRules,
                defaultUserAgent = snapshot.defaultSettings.userAgent,
                defaultDesktopMode = snapshot.defaultSettings.desktopMode,
            )
        }
        if (defaultChanged) {
            launchPreviewUpdate(
                userAgentSetting = snapshot.defaultSettings.userAgent,
                desktopMode = snapshot.defaultSettings.desktopMode,
            )
        }
    }

    private fun mapPresetValidationError(invalid: PresetValidationResult.Invalid): String =
        when (invalid.failure) {
            PresetValidationFailure.TITLE_BLANK -> PRESET_TITLE_BLANK_ERROR
            PresetValidationFailure.TITLE_TOO_LONG -> PRESET_TITLE_TOO_LONG_ERROR
            PresetValidationFailure.TITLE_CONTROL_CHARS -> PRESET_TITLE_CONTROL_CHARS_ERROR
            PresetValidationFailure.USER_AGENT_DUPLICATE -> PRESET_DUPLICATE_UA_ERROR
            PresetValidationFailure.USER_AGENT_BLANK,
            PresetValidationFailure.USER_AGENT_TOO_LONG,
            PresetValidationFailure.USER_AGENT_INVALID,
            -> invalid.cause?.message ?: DEFAULT_PRESET_VALIDATION_ERROR
        }

    private companion object {
        private const val MAX_PRESET_TITLE_LENGTH: Int = UserAgentPresetCoordinator.DEFAULT_ADMIN_MAX_TITLE_LENGTH
        private const val DEFAULT_PRESET_VALIDATION_ERROR: String = "Invalid User-Agent preset"
        private const val PRESET_TITLE_BLANK_ERROR: String = "Preset title must not be blank"
        private const val PRESET_TITLE_TOO_LONG_ERROR: String =
            "Preset title exceeds $MAX_PRESET_TITLE_LENGTH characters"
        private const val PRESET_TITLE_CONTROL_CHARS_ERROR: String = "Preset title must not contain control characters"
        private const val PRESET_DUPLICATE_UA_ERROR: String = "A preset with this User-Agent already exists"
    }
}
