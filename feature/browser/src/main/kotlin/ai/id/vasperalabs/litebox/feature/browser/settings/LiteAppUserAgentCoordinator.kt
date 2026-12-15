package ai.id.vasperalabs.litebox.feature.browser.settings

import ai.id.vasperalabs.litebox.core.database.DomainUserAgentRuleRepository
import ai.id.vasperalabs.litebox.core.database.LiteAppRepository
import ai.id.vasperalabs.litebox.core.database.UserAgentPresetRepository
import ai.id.vasperalabs.litebox.core.domain.runCancellableCatching
import ai.id.vasperalabs.litebox.core.domain.useragent.PresetValidationFailure
import ai.id.vasperalabs.litebox.core.domain.useragent.PresetValidationResult
import ai.id.vasperalabs.litebox.core.domain.useragent.UserAgentPresetCoordinator
import ai.id.vasperalabs.litebox.core.model.CoreWebViewSettings
import ai.id.vasperalabs.litebox.core.model.UserAgentPreset
import ai.id.vasperalabs.litebox.core.model.UserAgentSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.litebox_core.UserAgentResolution

/**
 * Coordinates User-Agent preset selection, search/category filtering, atomic custom preset CRUD,
 * rollback on collision/failure, and debounced Client-Hints preview resolution.
 */
internal class LiteAppUserAgentCoordinator(
    private val scope: CoroutineScope,
    private val liteAppRepository: LiteAppRepository,
    userAgentPresetRepository: UserAgentPresetRepository,
    domainUserAgentRuleRepository: DomainUserAgentRuleRepository?,
    ensureMigratedFn: (suspend () -> Unit)?,
    private val chromeMajorVersionProvider: () -> String,
    private val resolveUserAgentFn: (String, String?, Boolean) -> UserAgentResolution,
    private val defaultDispatcher: CoroutineDispatcher,
    private val state: MutableStateFlow<LiteAppSettingsUiState>,
    private val writeSession: LiteAppSettingsWriteSession,
    private val emitEffect: (LiteAppSettingsEffect) -> Unit,
    private val updateWebSettings: (
        reloadWebView: Boolean,
        transform: (CoreWebViewSettings) -> CoreWebViewSettings,
    ) -> CoreWebViewSettings?,
) {
    private val presetCoordinator = UserAgentPresetCoordinator(
        userAgentPresetRepository = userAgentPresetRepository,
        liteAppRepository = liteAppRepository,
        ensureMigratedFn = ensureMigratedFn,
        propagateToV2DomainRules = domainUserAgentRuleRepository != null,
    )

    private var uaPreviewJob: Job? = null

    fun isPreviewActive(): Boolean = uaPreviewJob?.isActive == true

    fun cancelAll() {
        uaPreviewJob?.cancel()
        uaPreviewJob = null
    }

    suspend fun runMigrationSafely() {
        presetCoordinator.runMigrationSafely()
    }

    fun handleSelectUserAgent(userAgentValue: String) {
        val updatedSettings = updateWebSettings(true) {
            it.withSelectedUserAgent(userAgentValue)
        } ?: return
        launchUserAgentPreviewUpdate(
            userAgentSetting = updatedSettings.userAgent,
            desktopMode = updatedSettings.desktopMode,
        )
    }

    fun handleOpenEditUserAgentPresetModal(preset: UserAgentPreset) {
        if (!writeSession.guardMutable()) return
        val authoritative = state.value.userAgentPresets.firstOrNull { it.id == preset.id } ?: preset
        if (authoritative.source != UserAgentSource.USER) return
        state.update {
            it.copy(
                activeModal = LiteAppSettingsModal.EditUserAgentPreset(
                    editingId = authoritative.id,
                    title = authoritative.title,
                    userAgent = authoritative.userAgent,
                ),
            )
        }
    }

    fun updateEditUserAgentPresetFields(title: String, userAgent: String) {
        if (!writeSession.guardMutable()) return
        state.update { current ->
            val modal = current.activeModal as? LiteAppSettingsModal.EditUserAgentPreset ?: return@update current
            current.copy(activeModal = modal.copy(title = title, userAgent = userAgent, validationError = null))
        }
    }

    fun handleSaveUserAgentPreset(editingId: Long?, title: String, userAgent: String) {
        if (!writeSession.guardMutable()) return
        val key = state.value.liteAppKey ?: return
        val presets = state.value.userAgentPresets
        val existing = if (editingId != null) presets.firstOrNull { it.id == editingId } else null
        if (editingId != null && (existing == null || existing.source != UserAgentSource.USER)) {
            return
        }

        val validated = when (
            val validation = presetCoordinator.validatePreset(
                rawTitle = title,
                rawUserAgent = userAgent,
                existingPresets = presets,
                editingId = editingId,
                maxTitleLength = SettingsValidators.MAX_NAME_LENGTH,
                rejectTitleControlChars = false,
                maxUserAgentLength = SettingsValidators.MAX_USER_AGENT_LENGTH,
            )
        ) {
            is PresetValidationResult.Invalid -> {
                state.update {
                    it.copy(
                        activeModal = LiteAppSettingsModal.EditUserAgentPreset(
                            editingId = editingId,
                            title = title,
                            userAgent = userAgent,
                            validationError = mapValidationFailure(validation.failure),
                        ),
                    )
                }
                return
            }
            is PresetValidationResult.Valid -> validation
        }

        state.update { it.copy(activeModal = null) }
        val expectedGeneration = writeSession.bindingGeneration

        if (editingId == null) {
            writeSession.enqueuePersistenceWrite {
                runCancellableCatching {
                    presetCoordinator.addUserPreset(validated.title, validated.userAgent)
                }.onSuccess { updated ->
                    if (writeSession.bindingGeneration == expectedGeneration) {
                        state.update { it.copy(userAgentPresets = updated) }
                        emitEffect(LiteAppSettingsEffect.ShowToast(SettingsToastKey.USER_AGENT_PRESET_SAVED))
                    }
                }.onFailure {
                    if (writeSession.bindingGeneration == expectedGeneration) {
                        emitEffect(LiteAppSettingsEffect.ShowToast(SettingsToastKey.INVALID_INPUT))
                    }
                }
            }
            return
        }

        val previousSettings = state.value.settings
        val wasActive = existing!!.userAgent == previousSettings.userAgent
        if (wasActive) {
            applyActiveUserAgentInMemory(validated.userAgent)
        }

        writeSession.enqueuePersistenceWrite {
            runCancellableCatching {
                presetCoordinator.updateUserPresetAtomically(
                    id = editingId,
                    title = validated.title,
                    newUserAgent = validated.userAgent,
                    propagateToLiteApps = true,
                )
            }.onSuccess { result ->
                if (!result.applied) {
                    rollbackFailedPresetMutation(
                        liteAppKey = key,
                        wasActive = wasActive,
                        previousSettings = previousSettings,
                        refreshedPresets = result.presets,
                        expectedGeneration = expectedGeneration,
                    )
                } else if (writeSession.bindingGeneration == expectedGeneration) {
                    state.update { it.copy(userAgentPresets = result.presets) }
                    if (wasActive) {
                        emitEffect(LiteAppSettingsEffect.NotifyBrowserChanged(reloadWebView = true))
                    }
                    emitEffect(LiteAppSettingsEffect.ShowToast(SettingsToastKey.USER_AGENT_PRESET_SAVED))
                }
            }.onFailure {
                val refreshedPresets = presetCoordinator.safeGetAllPresets(state.value.userAgentPresets)
                rollbackFailedPresetMutation(
                    liteAppKey = key,
                    wasActive = wasActive,
                    previousSettings = previousSettings,
                    refreshedPresets = refreshedPresets,
                    expectedGeneration = expectedGeneration,
                )
            }
        }
    }

    fun handleDeleteUserAgentPreset(preset: UserAgentPreset) {
        if (!writeSession.guardMutable()) return
        val key = state.value.liteAppKey ?: return
        val authoritative = state.value.userAgentPresets.firstOrNull { it.id == preset.id } ?: preset
        if (authoritative.source != UserAgentSource.USER) return

        val previousSettings = state.value.settings
        val wasActive = authoritative.userAgent == previousSettings.userAgent
        if (wasActive) {
            applyActiveUserAgentInMemory(
                userAgent = CoreWebViewSettings.USER_AGENT_MOBILE,
                clearDesktopMode = true,
            )
        }
        val expectedGeneration = writeSession.bindingGeneration

        writeSession.enqueuePersistenceWrite {
            runCancellableCatching {
                presetCoordinator.deleteUserPresetAtomically(
                    id = authoritative.id,
                    resetLiteApps = true,
                )
            }.onSuccess { result ->
                if (!result.applied) {
                    rollbackFailedPresetMutation(
                        liteAppKey = key,
                        wasActive = wasActive,
                        previousSettings = previousSettings,
                        refreshedPresets = result.presets,
                        expectedGeneration = expectedGeneration,
                    )
                } else if (writeSession.bindingGeneration == expectedGeneration) {
                    state.update { it.copy(userAgentPresets = result.presets) }
                    if (wasActive) {
                        emitEffect(LiteAppSettingsEffect.NotifyBrowserChanged(reloadWebView = true))
                    }
                    emitEffect(LiteAppSettingsEffect.ShowToast(SettingsToastKey.USER_AGENT_PRESET_DELETED))
                }
            }.onFailure {
                val refreshedPresets = presetCoordinator.safeGetAllPresets(state.value.userAgentPresets)
                rollbackFailedPresetMutation(
                    liteAppKey = key,
                    wasActive = wasActive,
                    previousSettings = previousSettings,
                    refreshedPresets = refreshedPresets,
                    expectedGeneration = expectedGeneration,
                )
            }
        }
    }

    fun resolveChromeMajorVersionSafe(): String =
        runCatching { chromeMajorVersionProvider() }
            .getOrNull()
            ?.trim()
            ?.takeIf { it.isNotEmpty() && it.all(Char::isDigit) }
            ?: LiteAppSettingsUiState.DEFAULT_CHROME_MAJOR_VERSION

    suspend fun resolveUserAgentPreviewSafe(
        chromeMajor: String,
        userAgentSetting: String,
        desktopMode: Boolean,
    ): UserAgentPreviewUi? = withContext(defaultDispatcher) {
        try {
            val resolved = resolveUserAgentFn(chromeMajor, userAgentSetting, desktopMode)
            val desktopModeOverride = desktopMode &&
                userAgentSetting != CoreWebViewSettings.USER_AGENT_DESKTOP &&
                resolved.userAgent != resolveUserAgentFn(chromeMajor, userAgentSetting, false).userAgent
            UserAgentPreviewUi(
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
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }
    }

    private fun applyActiveUserAgentInMemory(
        userAgent: String,
        clearDesktopMode: Boolean = false,
    ): CoreWebViewSettings {
        val nextState = state.updateAndGet { current ->
            val nextSettings = if (clearDesktopMode) {
                current.settings.withSelectedUserAgent(userAgent)
            } else {
                current.settings.copy(userAgent = userAgent)
            }
            current.copy(settings = nextSettings)
        }
        writeSession.currentLiteApp = writeSession.currentLiteApp?.copy(settings = nextState.settings)
        launchUserAgentPreviewUpdate(
            userAgentSetting = nextState.settings.userAgent,
            desktopMode = nextState.settings.desktopMode,
        )
        return nextState.settings
    }

    private suspend fun rollbackFailedPresetMutation(
        liteAppKey: String,
        wasActive: Boolean,
        previousSettings: CoreWebViewSettings,
        refreshedPresets: List<UserAgentPreset>,
        expectedGeneration: Long,
    ) {
        val refreshedApp = if (wasActive) {
            runCancellableCatching { liteAppRepository.getByKey(liteAppKey) }.getOrNull()
        } else {
            null
        }
        if (writeSession.bindingGeneration != expectedGeneration) return
        if (wasActive) {
            val rollbackSettings = refreshedApp?.settings ?: previousSettings
            writeSession.currentLiteApp = refreshedApp
                ?: writeSession.currentLiteApp?.copy(settings = rollbackSettings)
            state.update {
                it.copy(
                    settings = rollbackSettings,
                    userAgentPresets = refreshedPresets,
                )
            }
            launchUserAgentPreviewUpdate(
                userAgentSetting = rollbackSettings.userAgent,
                desktopMode = rollbackSettings.desktopMode,
            )
        } else {
            state.update { it.copy(userAgentPresets = refreshedPresets) }
        }
        emitEffect(LiteAppSettingsEffect.ShowToast(SettingsToastKey.INVALID_INPUT))
    }

    private fun launchUserAgentPreviewUpdate(
        userAgentSetting: String,
        desktopMode: Boolean,
    ) {
        val chromeMajor = state.value.chromeMajorVersion
        uaPreviewJob?.cancel()
        uaPreviewJob = scope.launch {
            val preview = resolveUserAgentPreviewSafe(
                chromeMajor = chromeMajor,
                userAgentSetting = userAgentSetting,
                desktopMode = desktopMode,
            )
            val currentSettings = state.value.settings
            if (currentSettings.userAgent == userAgentSetting && currentSettings.desktopMode == desktopMode) {
                state.update { it.copy(userAgentPreview = preview) }
            }
        }
    }

    private fun mapValidationFailure(failure: PresetValidationFailure): SettingsValidationError = when (failure) {
        PresetValidationFailure.TITLE_BLANK -> SettingsValidationError.USER_AGENT_TITLE_BLANK
        PresetValidationFailure.TITLE_TOO_LONG,
        PresetValidationFailure.TITLE_CONTROL_CHARS,
        -> SettingsValidationError.USER_AGENT_TITLE_TOO_LONG
        PresetValidationFailure.USER_AGENT_BLANK,
        PresetValidationFailure.USER_AGENT_INVALID,
        -> SettingsValidationError.USER_AGENT_BLANK
        PresetValidationFailure.USER_AGENT_TOO_LONG -> SettingsValidationError.USER_AGENT_TOO_LONG
        PresetValidationFailure.USER_AGENT_DUPLICATE -> SettingsValidationError.USER_AGENT_DUPLICATE
    }
}
