package ai.id.vasperalabs.litebox.feature.browser.settings

import ai.id.vasperalabs.litebox.core.database.LiteAppRepository
import ai.id.vasperalabs.litebox.core.domain.runCancellableCatching
import ai.id.vasperalabs.litebox.core.model.BrowserDestination
import ai.id.vasperalabs.litebox.core.model.CustomSandboxProfile
import ai.id.vasperalabs.litebox.core.model.LiteAppLaunchRequest
import ai.id.vasperalabs.litebox.core.model.LiteAppValidators
import ai.id.vasperalabs.litebox.core.model.PendingUrlAction
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.ui.icons.LiteAppIconStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.coroutineContext

/**
 * Coordinates Lite-App identity editing, device/favicon/monogram icon mutations,
 * built-in and custom-container sandbox switching, and fail-safe Lite-App deletion.
 */
internal class LiteAppIdentityIconAndSandboxCoordinator(
    private val scope: CoroutineScope,
    private val liteAppRepository: LiteAppRepository,
    private val filesDir: File,
    private val isIncognitoProcess: Boolean,
    private val fetchFaviconPngFn: suspend (String) -> Result<ByteArray>,
    private val supportsMultiProfileFn: () -> Boolean,
    private val resolveChromeMajorVersionSafe: () -> String,
    private val ioDispatcher: CoroutineDispatcher,
    private val clock: () -> Long,
    private val state: MutableStateFlow<LiteAppSettingsUiState>,
    private val writeSession: LiteAppSettingsWriteSession,
    private val emitEffect: (LiteAppSettingsEffect) -> Unit,
    private val cancelSiblingTransientJobsForDelete: () -> Unit,
) {
    private var iconFetchJob: Job? = null
    private var sandboxSwitchJob: Job? = null
    private var deleteJob: Job? = null

    var iconMutationCounter: Long = 0L
        private set

    fun isIconFetchActive(): Boolean = iconFetchJob?.isActive == true

    suspend fun awaitActiveDeleteJob() {
        deleteJob?.join()
    }

    fun cancelAll(cancelDelete: Boolean = false) {
        if (cancelDelete) {
            deleteJob?.cancel()
            deleteJob = null
        }
        sandboxSwitchJob?.cancel()
        sandboxSwitchJob = null
        iconFetchJob?.cancel()
        iconFetchJob = null
    }

    fun updateEditIdentityFields(name: String, startUrl: String) {
        if (!writeSession.guardMutable()) return
        state.update { current ->
            val modal = current.activeModal as? LiteAppSettingsModal.EditIdentity ?: return@update current
            current.copy(activeModal = modal.copy(name = name, startUrl = startUrl, validationError = null))
        }
    }

    fun handleSaveIdentity(name: String, startUrl: String) {
        if (!writeSession.guardMutable()) return
        val key = state.value.liteAppKey ?: return
        val baseApp = writeSession.currentLiteApp ?: return

        val validated = when (val result = SettingsValidators.validateIdentity(name, startUrl)) {
            is ValidationResult.Invalid -> {
                state.update {
                    it.copy(
                        activeModal = LiteAppSettingsModal.EditIdentity(
                            name = name,
                            startUrl = startUrl,
                            validationError = result.error,
                        ),
                    )
                }
                return
            }
            is ValidationResult.Valid -> result.value
        }

        writeSession.currentLiteApp = baseApp.copy(name = validated.name, startUrl = validated.startUrl)
        state.update {
            it.copy(
                liteAppName = validated.name,
                startUrl = validated.startUrl,
                activeModal = null,
            )
        }
        val expectedGeneration = writeSession.bindingGeneration
        writeSession.enqueueGuardedPersistenceWrite(expectedGeneration) {
            val latest = liteAppRepository.getByKey(key) ?: baseApp
            liteAppRepository.upsertLiteApp(
                latest.copy(name = validated.name, startUrl = validated.startUrl),
            )
            if (writeSession.bindingGeneration == expectedGeneration) {
                emitEffect(LiteAppSettingsEffect.NotifyBrowserChanged(reloadWebView = false))
                emitEffect(LiteAppSettingsEffect.ShowToast(SettingsToastKey.IDENTITY_SAVED))
            }
        }
    }

    fun saveIconPngBytesInternal(pngBytes: ByteArray) {
        if (!writeSession.guardMutable()) return
        val key = state.value.liteAppKey ?: return
        if (state.value.isUpdatingIcon || iconFetchJob?.isActive == true) return

        val expectedGeneration = writeSession.bindingGeneration
        val payloadCopy = pngBytes.copyOf()
        iconMutationCounter++
        setIconUpdating(true)
        iconFetchJob = scope.launch {
            writeIconPngAndUpdateState(key = key, pngBytes = payloadCopy, expectedGeneration = expectedGeneration)
        }
    }

    fun onIconPickFailed() {
        if (!writeSession.guardMutable()) return
        state.update {
            it.copy(
                isUpdatingIcon = false,
                activeModal = updateIconActionsModalUpdating(it.activeModal, isUpdating = false),
            )
        }
        emitEffect(LiteAppSettingsEffect.ShowToast(SettingsToastKey.ICON_PICK_FAILED))
    }

    fun handleFetchDiscoveredFavicon() {
        if (!writeSession.guardMutable()) return
        val key = state.value.liteAppKey ?: return
        if (state.value.isUpdatingIcon || iconFetchJob?.isActive == true) return

        val faviconUrl = state.value.discoveredPageMetadata?.faviconUrl?.trim()?.takeIf { it.isNotEmpty() }
        if (faviconUrl == null || !SettingsValidators.isAllowedHttpsOrLoopbackUrl(faviconUrl)) {
            emitEffect(LiteAppSettingsEffect.ShowToast(SettingsToastKey.INVALID_INPUT))
            return
        }

        val expectedGeneration = writeSession.bindingGeneration
        iconMutationCounter++
        setIconUpdating(true)
        iconFetchJob = scope.launch {
            val fetchedBytes = try {
                withContext(ioDispatcher) { fetchFaviconPngFn(faviconUrl) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
            coroutineContext.ensureActive()
            if (writeSession.bindingGeneration != expectedGeneration) return@launch
            val pngBytes = fetchedBytes.getOrElse {
                finishIconUpdateFailed()
                return@launch
            }
            writeIconPngAndUpdateState(key = key, pngBytes = pngBytes, expectedGeneration = expectedGeneration)
        }
    }

    fun handleResetIconToMonogram() {
        if (!writeSession.guardMutable()) return
        val key = state.value.liteAppKey ?: return
        if (state.value.isUpdatingIcon || iconFetchJob?.isActive == true) return

        val expectedGeneration = writeSession.bindingGeneration
        iconMutationCounter++
        setIconUpdating(true)
        iconFetchJob = scope.launch {
            val deleted = LiteAppIconStore.deleteIcon(filesDir, key, ioDispatcher)
            coroutineContext.ensureActive()
            if (writeSession.bindingGeneration != expectedGeneration) return@launch
            if (deleted.isFailure) {
                finishIconUpdateFailed()
                return@launch
            }
            iconMutationCounter++
            state.update { current ->
                current.copy(
                    iconFile = null,
                    iconVersion = maxOf(clock(), current.iconVersion + 1L),
                    isUpdatingIcon = false,
                    activeModal = if (current.activeModal is LiteAppSettingsModal.IconActions) {
                        null
                    } else {
                        current.activeModal
                    },
                )
            }
            emitEffect(LiteAppSettingsEffect.NotifyBrowserChanged(reloadWebView = false))
            emitEffect(LiteAppSettingsEffect.ShowToast(SettingsToastKey.ICON_RESET))
        }
    }

    fun handleSelectSandboxId(targetSandboxId: SandboxId) {
        if (!writeSession.guardMutable()) return
        val current = state.value
        val key = current.liteAppKey ?: return
        if (targetSandboxId == current.sandboxId) {
            state.update { it.copy(activeModal = null) }
            return
        }
        if (targetSandboxId is SandboxId.CustomProfile && !supportsMultiProfileFn()) {
            state.update { it.copy(activeModal = null) }
            emitEffect(LiteAppSettingsEffect.ShowToast(SettingsToastKey.INVALID_INPUT))
            return
        }

        val relaunchUrl = writeSession.boundActivePageUrl
            ?.takeIf { LiteAppValidators.isNavigableStartUrl(it) }
            ?: current.startUrl.trim().takeIf { LiteAppValidators.isNavigableStartUrl(it) }

        val targetSandbox = (targetSandboxId as? SandboxId.BuiltIn)?.sandbox ?: Sandbox.DEFAULT
        val targetStorageKey = targetSandboxId.storageKey.ifEmpty { null }
        val targetCustomProfile = (targetSandboxId as? SandboxId.CustomProfile)?.let { customId ->
            current.customProfiles.firstOrNull { it.profileId == customId.profileId }
        }

        sandboxSwitchJob?.cancel()
        val expectedGeneration = writeSession.bindingGeneration
        writeSession.currentLiteApp = writeSession.currentLiteApp?.copy(sandbox = targetStorageKey)
        state.update {
            it.copy(
                sandbox = targetSandbox,
                sandboxId = targetSandboxId,
                customSandboxProfile = targetCustomProfile,
                activeModal = null,
            )
        }

        val switchOutcome = CompletableDeferred<Boolean>()
        writeSession.enqueuePersistenceWrite {
            var switched = false
            try {
                runCancellableCatching {
                    if (writeSession.bindingGeneration != expectedGeneration ||
                        writeSession.currentLiteApp?.key != key
                    ) {
                        return@runCancellableCatching false
                    }
                    val existingApp = liteAppRepository.getByKey(key) ?: return@runCancellableCatching false
                    when (targetSandboxId) {
                        is SandboxId.BuiltIn -> liteAppRepository.updateSandbox(existingApp.key, targetSandboxId.sandbox)
                        is SandboxId.CustomProfile -> {
                            liteAppRepository.upsertLiteApp(existingApp.copy(sandbox = targetSandboxId.storageKey))
                        }
                    }
                    liteAppRepository.putPendingUrl(
                        PendingUrlAction(
                            liteAppKey = existingApp.key,
                            url = relaunchUrl,
                            navigateToSettings = false,
                        ),
                    )
                    writeSession.bindingGeneration == expectedGeneration && writeSession.currentLiteApp?.key == key
                }.onSuccess {
                    switched = it
                }.onFailure {
                    writeSession.handlePersistenceWriteFailure(expectedGeneration)
                }
            } finally {
                switchOutcome.complete(switched)
            }
        }

        sandboxSwitchJob = scope.launch {
            val switched = switchOutcome.await()
            coroutineContext.ensureActive()
            if (!switched || writeSession.bindingGeneration != expectedGeneration ||
                writeSession.currentLiteApp?.key != key
            ) {
                return@launch
            }
            emitEffect(
                LiteAppSettingsEffect.RelaunchInSandbox(
                    LiteAppLaunchRequest(
                        liteAppKey = key,
                        url = relaunchUrl,
                        destination = BrowserDestination.WEB,
                        forceIncognito = false,
                        sandboxIdOverride = (targetSandboxId as? SandboxId.CustomProfile)?.profileId,
                    ),
                ),
            )
        }
    }

    fun handleConfirmDeleteLiteApp() {
        if (!writeSession.guardMutable()) return
        val key = state.value.liteAppKey ?: return
        val preDeleteState = state.value.copy(
            activeModal = null,
            isUpdatingIcon = false,
            isSyncingBlockLists = false,
            isDownloadingFonts = false,
            endpointTestState = EndpointTestState(),
        )
        val preDeleteLiteApp = writeSession.currentLiteApp
        val preDeleteActivePageUrl = writeSession.boundActivePageUrl

        val deleteGeneration = writeSession.incrementBindingGeneration()
        val previousSandboxJob = sandboxSwitchJob
        val activeIconJob = iconFetchJob
        cancelSiblingTransientJobsForDelete()
        writeSession.currentLiteApp = null
        writeSession.boundActivePageUrl = null
        state.value = LiteAppSettingsUiState(
            isIncognito = isIncognitoProcess,
            isLoading = false,
            chromeMajorVersion = resolveChromeMajorVersionSafe(),
        )

        deleteJob = scope.launch {
            previousSandboxJob?.cancelAndJoin()
            activeIconJob?.cancelAndJoin()
            val deleted = CompletableDeferred<Boolean>()
            writeSession.enqueuePersistenceWrite {
                var didDelete = false
                var deleteSucceeded = false
                try {
                    runCancellableCatching {
                        liteAppRepository.deleteLiteAppByKey(key)
                        deleteSucceeded = true
                        liteAppRepository.consumePendingUrl(key)
                        LiteAppIconStore.deleteIcon(filesDir, key, ioDispatcher)
                    }.onSuccess {
                        didDelete = true
                    }.onFailure {
                        if (!deleteSucceeded) {
                            state.update { current ->
                                if (writeSession.bindingGeneration == deleteGeneration && current.liteAppKey == null) {
                                    writeSession.currentLiteApp = preDeleteLiteApp
                                    writeSession.boundActivePageUrl = preDeleteActivePageUrl
                                    preDeleteState
                                } else {
                                    current
                                }
                            }
                            writeSession.handlePersistenceWriteFailure(deleteGeneration)
                        } else {
                            // DB row was already deleted; complete deletion lifecycle instead of restoring stale UI.
                            didDelete = true
                        }
                    }
                } finally {
                    deleted.complete(didDelete)
                }
            }
            val didDelete = deleted.await()
            coroutineContext.ensureActive()
            if (didDelete && writeSession.bindingGeneration == deleteGeneration) {
                emitEffect(LiteAppSettingsEffect.LiteAppDeleted)
            }
        }
    }

    fun resolveSandboxSelection(
        rawSandbox: String?,
        customProfiles: List<CustomSandboxProfile>,
    ): Triple<Sandbox, SandboxId, CustomSandboxProfile?> {
        val sandboxId = SandboxId.parseOrDefault(rawSandbox)
        val sandbox = (sandboxId as? SandboxId.BuiltIn)?.sandbox ?: Sandbox.DEFAULT
        val customProfile = (sandboxId as? SandboxId.CustomProfile)?.let { customId ->
            customProfiles.firstOrNull { it.profileId == customId.profileId }
        }
        return Triple(sandbox, sandboxId, customProfile)
    }

    private suspend fun writeIconPngAndUpdateState(
        key: String,
        pngBytes: ByteArray,
        expectedGeneration: Long,
    ) {
        val result = LiteAppIconStore.writeIconPng(filesDir, key, pngBytes, ioDispatcher)
        coroutineContext.ensureActive()
        if (writeSession.bindingGeneration != expectedGeneration) return
        val info = result.getOrElse {
            finishIconUpdateFailed()
            return
        }
        iconMutationCounter++
        state.update { current ->
            current.copy(
                iconFile = info.file,
                iconVersion = maxOf(info.lastModifiedMs, current.iconVersion + 1L),
                isUpdatingIcon = false,
                activeModal = if (current.activeModal is LiteAppSettingsModal.IconActions) {
                    null
                } else {
                    current.activeModal
                },
            )
        }
        emitEffect(LiteAppSettingsEffect.NotifyBrowserChanged(reloadWebView = false))
        emitEffect(LiteAppSettingsEffect.ShowToast(SettingsToastKey.ICON_UPDATED))
    }

    private fun setIconUpdating(updating: Boolean) {
        state.update {
            it.copy(
                isUpdatingIcon = updating,
                activeModal = updateIconActionsModalUpdating(it.activeModal, updating),
            )
        }
    }

    private fun finishIconUpdateFailed() {
        setIconUpdating(false)
        emitEffect(LiteAppSettingsEffect.ShowToast(SettingsToastKey.ICON_PICK_FAILED))
    }

    private fun updateIconActionsModalUpdating(
        modal: LiteAppSettingsModal?,
        isUpdating: Boolean,
    ): LiteAppSettingsModal? = when (modal) {
        is LiteAppSettingsModal.IconActions -> modal.copy(isUpdatingIcon = isUpdating)
        else -> modal
    }
}
