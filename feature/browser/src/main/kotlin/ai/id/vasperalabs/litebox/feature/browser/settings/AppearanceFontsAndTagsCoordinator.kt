package ai.id.vasperalabs.litebox.feature.browser.settings

import ai.id.vasperalabs.litebox.core.database.LiteAppRepository
import ai.id.vasperalabs.litebox.core.model.CoreWebViewSettings
import ai.id.vasperalabs.litebox.core.model.PermissionCategory
import ai.id.vasperalabs.litebox.core.model.PermissionState
import ai.id.vasperalabs.litebox.core.model.Permissions
import ai.id.vasperalabs.litebox.core.model.Tag
import ai.id.vasperalabs.litebox.core.prefs.PrefsRepository
import ai.id.vasperalabs.litebox.core.ui.fonts.FontDiskStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.coroutineContext

/**
 * Coordinates per-Lite-App behavior/privacy settings toggles, permissions, theme colors,
 * Reader Mode font management, and tag assignments.
 */
internal class AppearanceFontsAndTagsCoordinator(
    private val scope: CoroutineScope,
    private val liteAppRepository: LiteAppRepository,
    private val prefsRepository: PrefsRepository,
    private val filesDir: File,
    private val downloadBundledFontsFn: suspend () -> Result<Unit>,
    private val ioDispatcher: CoroutineDispatcher,
    private val state: MutableStateFlow<LiteAppSettingsUiState>,
    private val writeSession: LiteAppSettingsWriteSession,
    private val emitEffect: (LiteAppSettingsEffect) -> Unit,
) {
    private var fontDownloadJob: Job? = null
    private var fontListJob: Job? = null
    private var fontSelectJob: Job? = null

    fun areFontJobsActive(): Boolean =
        fontDownloadJob?.isActive == true || fontSelectJob?.isActive == true

    fun cancelAll() {
        fontDownloadJob?.cancel()
        fontDownloadJob = null
        fontListJob?.cancel()
        fontListJob = null
        fontSelectJob?.cancel()
        fontSelectJob = null
    }

    fun updateWebSettings(
        reloadWebView: Boolean,
        transform: (CoreWebViewSettings) -> CoreWebViewSettings,
    ): CoreWebViewSettings? {
        if (!writeSession.guardMutable()) return null
        val key = state.value.liteAppKey ?: return null
        var updatedSettings: CoreWebViewSettings? = null
        writeSession.enqueueOptimisticWrite {
            val nextState = state.updateAndGet { current ->
                current.copy(settings = transform(current.settings))
            }
            writeSession.currentLiteApp = writeSession.currentLiteApp?.copy(settings = nextState.settings)
            updatedSettings = nextState.settings
            val expectedGeneration = writeSession.bindingGeneration
            expectedGeneration to suspend {
                val persisted = liteAppRepository.getSettings(key)
                liteAppRepository.updateSettings(key, transform(persisted))
                if (writeSession.bindingGeneration == expectedGeneration) {
                    emitEffect(LiteAppSettingsEffect.NotifyBrowserChanged(reloadWebView = reloadWebView))
                }
            }
        }
        return updatedSettings
    }

    fun handleSetPermission(category: PermissionCategory, permissionState: PermissionState) {
        updatePermissions { current ->
            when (category) {
                PermissionCategory.LOCATION -> current.copy(location = permissionState)
                PermissionCategory.FILES -> current.copy(files = permissionState)
                PermissionCategory.AUDIO_VIDEO -> current.copy(cameraMic = permissionState)
            }
        }
    }

    fun handleResetAllPermissions() {
        updatePermissions { Permissions() }
    }

    fun handleSelectThemeColorHex(hexColor: String?) {
        if (!writeSession.guardMutable()) return
        val normalized = if (hexColor == null) {
            null
        } else {
            when (val result = SettingsValidators.validateThemeHex(hexColor)) {
                is ValidationResult.Invalid -> {
                    state.update { it.copy(themeHexValidationError = result.error) }
                    return
                }
                is ValidationResult.Valid -> result.value
            }
        }
        persistThemeColorHex(normalized)
    }

    fun handleApplyCustomThemeColorHex(rawHex: String) {
        if (!writeSession.guardMutable()) return
        val normalized = when (val result = SettingsValidators.validateThemeHex(rawHex)) {
            is ValidationResult.Invalid -> {
                state.update { it.copy(themeHexValidationError = result.error) }
                return
            }
            is ValidationResult.Valid -> result.value
        }
        persistThemeColorHex(normalized)
    }

    fun handleOpenReaderFontPicker() {
        if (!writeSession.guardMutable()) return
        state.update {
            it.copy(
                activeModal = LiteAppSettingsModal.ReaderFontPicker,
                fontDownloadError = null,
            )
        }
        fontListJob?.cancel()
        val expectedGeneration = writeSession.bindingGeneration
        fontListJob = scope.launch {
            val fonts = FontDiskStore.listInstalledFonts(filesDir, ioDispatcher)
            coroutineContext.ensureActive()
            if (writeSession.bindingGeneration != expectedGeneration) return@launch
            state.update { it.copy(installedFonts = fonts) }
        }
    }

    fun handleSelectReaderFont(canonicalPath: String?) {
        if (!writeSession.guardMutable()) return
        fontSelectJob?.cancel()
        fontSelectJob = null
        val expectedGeneration = writeSession.bindingGeneration
        if (canonicalPath == null) {
            state.update {
                it.copy(
                    selectedReaderFontPath = null,
                    activeModal = closeReaderFontPickerIfOpen(it.activeModal),
                )
            }
            writeSession.enqueueGuardedPersistenceWrite(expectedGeneration) {
                prefsRepository.setReaderFontFile(null)
            }
            return
        }

        fontSelectJob = scope.launch {
            val validFile = FontDiskStore.resolveValidFontFileOrNull(filesDir, canonicalPath, ioDispatcher)
            coroutineContext.ensureActive()
            if (writeSession.bindingGeneration != expectedGeneration) return@launch
            val resolvedPath = validFile?.path
            state.update {
                it.copy(
                    selectedReaderFontPath = resolvedPath,
                    activeModal = closeReaderFontPickerIfOpen(it.activeModal),
                )
            }
            writeSession.enqueueGuardedPersistenceWrite(expectedGeneration) {
                prefsRepository.setReaderFontFile(resolvedPath)
            }
        }
    }

    fun handleDownloadReaderFonts() {
        if (!writeSession.guardMutable()) return
        if (state.value.isDownloadingFonts || fontDownloadJob?.isActive == true) return
        state.update { it.copy(isDownloadingFonts = true, fontDownloadError = null) }
        val expectedGeneration = writeSession.bindingGeneration
        fontDownloadJob = scope.launch {
            val result = try {
                withContext(ioDispatcher) { downloadBundledFontsFn() }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
            val fonts = FontDiskStore.listInstalledFonts(filesDir, ioDispatcher)
            coroutineContext.ensureActive()
            if (writeSession.bindingGeneration != expectedGeneration) return@launch
            state.update {
                it.copy(
                    installedFonts = fonts,
                    isDownloadingFonts = false,
                    fontDownloadError = result.exceptionOrNull()?.message
                        ?: if (result.isFailure) DEFAULT_FONT_DOWNLOAD_ERROR else null,
                )
            }
        }
    }

    fun handleToggleTag(tag: Tag, assigned: Boolean) {
        if (!writeSession.guardMutable()) return
        val key = state.value.liteAppKey ?: return
        state.update { current ->
            val nextAssigned = if (assigned) {
                current.assignedTagNames + tag.name
            } else {
                current.assignedTagNames - tag.name
            }
            current.copy(assignedTagNames = nextAssigned)
        }
        val expectedGeneration = writeSession.bindingGeneration
        writeSession.enqueueGuardedPersistenceWrite(expectedGeneration) {
            if (assigned) {
                liteAppRepository.addTagToLiteApp(key, tag.id)
            } else {
                liteAppRepository.removeTagFromLiteApp(key, tag.id)
            }
            if (writeSession.bindingGeneration == expectedGeneration) {
                refreshTagsLocked(key)
            }
        }
    }

    fun updateAddTagName(name: String) {
        if (!writeSession.guardMutable()) return
        state.update { current ->
            val modal = current.activeModal as? LiteAppSettingsModal.AddTag ?: return@update current
            current.copy(activeModal = modal.copy(name = name, validationError = null))
        }
    }

    fun handleCreateAndAssignTag(rawName: String) {
        if (!writeSession.guardMutable()) return
        val key = state.value.liteAppKey ?: return
        val tagName = when (val result = SettingsValidators.validateTagName(rawName)) {
            is ValidationResult.Invalid -> {
                state.update {
                    it.copy(activeModal = LiteAppSettingsModal.AddTag(name = rawName, validationError = result.error))
                }
                return
            }
            is ValidationResult.Valid -> result.value
        }

        state.update { it.copy(activeModal = null) }
        val expectedGeneration = writeSession.bindingGeneration
        writeSession.enqueueGuardedPersistenceWrite(expectedGeneration) {
            val currentTags = liteAppRepository.getAllTags()
            val existingMatch = findMatchingTag(currentTags, tagName)
            val targetTag = if (existingMatch != null) {
                existingMatch
            } else {
                liteAppRepository.insertTag(tagName)
                findMatchingTag(liteAppRepository.getAllTags(), tagName)
            }
            if (targetTag != null) {
                liteAppRepository.addTagToLiteApp(key, targetTag.id)
                if (writeSession.bindingGeneration == expectedGeneration) {
                    refreshTagsLocked(key)
                    emitEffect(LiteAppSettingsEffect.ShowToast(SettingsToastKey.TAG_ADDED, arg = targetTag.name))
                }
            }
        }
    }

    private fun updatePermissions(transform: (Permissions) -> Permissions) {
        if (!writeSession.guardMutable()) return
        val key = state.value.liteAppKey ?: return
        writeSession.enqueueOptimisticWrite {
            val nextState = state.updateAndGet { current ->
                current.copy(permissions = transform(current.permissions))
            }
            writeSession.currentLiteApp = writeSession.currentLiteApp?.copy(permissions = nextState.permissions)
            val expectedGeneration = writeSession.bindingGeneration
            expectedGeneration to suspend {
                val persisted = liteAppRepository.getPermissions(key)
                liteAppRepository.updatePermissions(key, transform(persisted))
                if (writeSession.bindingGeneration == expectedGeneration) {
                    emitEffect(LiteAppSettingsEffect.NotifyBrowserChanged(reloadWebView = false))
                }
            }
        }
    }

    private fun persistThemeColorHex(normalizedHex: String?) {
        val key = state.value.liteAppKey ?: return
        val baseApp = writeSession.currentLiteApp ?: return
        writeSession.currentLiteApp = baseApp.copy(themeColorHex = normalizedHex)
        state.update { it.copy(themeColorHex = normalizedHex, themeHexValidationError = null) }
        val expectedGeneration = writeSession.bindingGeneration
        writeSession.enqueueGuardedPersistenceWrite(expectedGeneration) {
            val latest = liteAppRepository.getByKey(key) ?: baseApp
            liteAppRepository.upsertLiteApp(latest.copy(themeColorHex = normalizedHex))
            if (writeSession.bindingGeneration == expectedGeneration) {
                emitEffect(LiteAppSettingsEffect.NotifyBrowserChanged(reloadWebView = false))
            }
        }
    }

    private fun closeReaderFontPickerIfOpen(modal: LiteAppSettingsModal?): LiteAppSettingsModal? =
        if (modal is LiteAppSettingsModal.ReaderFontPicker) null else modal

    private suspend fun refreshTagsLocked(liteAppKey: String) {
        val tags = liteAppRepository.getAllTags()
        val assigned = liteAppRepository.getTagNamesForLiteApp(liteAppKey).toSet()
        state.update { it.copy(allTags = tags, assignedTagNames = assigned) }
    }

    private fun findMatchingTag(tags: List<Tag>, trimmedName: String): Tag? =
        tags.firstOrNull { it.name == trimmedName }
            ?: tags.firstOrNull { it.name.equals(trimmedName, ignoreCase = true) }

    private companion object {
        private const val DEFAULT_FONT_DOWNLOAD_ERROR: String = "Unable to download bundled fonts."
    }
}
