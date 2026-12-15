package ai.id.vasperalabs.litebox.feature.admin.backup

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import ai.id.vasperalabs.litebox.core.database.LiteAppExportBundle
import ai.id.vasperalabs.litebox.core.database.LiteAppRepository
import ai.id.vasperalabs.litebox.core.domain.emitBuffered
import ai.id.vasperalabs.litebox.core.domain.runCancellableCatching
import ai.id.vasperalabs.litebox.core.domain.userscripts.UserScriptDiskStore
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.rustbridge.RustCoreBridge
import ai.id.vasperalabs.litebox.core.ui.icons.LiteAppIconStore
import ai.id.vasperalabs.litebox.feature.admin.AdminToastKey
import ai.id.vasperalabs.litebox.feature.admin.BackupArchiveGateway
import ai.id.vasperalabs.litebox.feature.admin.IconDecodeGateway
import ai.id.vasperalabs.litebox.feature.admin.NamedArchivePayload
import ai.id.vasperalabs.litebox.feature.admin.ReadArchiveEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.litebox_core.ExtractedLiteBoxArchive
import uniffi.litebox_core.LiteBoxCoreException
import java.io.File
import kotlin.coroutines.coroutineContext

/**
 * ViewModel owning single/batch `.litebox` backup export and mixed plain/encrypted restore flows.
 *
 * Keeps passphrases and raw binary archive/icon payloads strictly inside private ViewModel fields
 * (never in `StateFlow` or `SavedStateHandle`), wipes byte buffers on completion, dismissal,
 * cancellation, and [onCleared], executes Rust crypto & manifest codec work on [defaultDispatcher],
 * and executes SQLDelight, disk, SAF, and icon decoding work on [ioDispatcher].
 */
class BackupRestoreViewModel(
    private val liteAppRepository: LiteAppRepository,
    private val userScriptDiskStore: UserScriptDiskStore,
    private val backupArchiveGateway: BackupArchiveGateway,
    private val iconDecodeGateway: IconDecodeGateway,
    private val filesDir: File,
    private val createLiteboxArchiveFn: suspend (
        manifestJson: String,
        iconPngBytes: ByteArray?,
        passphrase: String?,
    ) -> ByteArray = RustCoreBridge::createLiteboxArchive,
    private val extractLiteboxArchiveFn: suspend (
        archiveBytes: ByteArray,
        passphrase: String?,
    ) -> ExtractedLiteBoxArchive = { bytes, passphrase ->
        RustCoreBridge.extractLiteboxArchive(
            archiveBytes = bytes,
            options = RustCoreBridge.defaultArchiveExtractOptions(passphrase = passphrase),
        )
    },
    private val generateLiteAppKeyFn: (String) -> String = RustCoreBridge::generateLiteAppKey,
    private val sanitizeFilenameFn: (String) -> String = RustCoreBridge::sanitizeFilename,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {
    private val _state = MutableStateFlow(BackupRestoreUiState())
    val state: StateFlow<BackupRestoreUiState> = _state.asStateFlow()

    private val _effects = Channel<BackupRestoreEffect>(Channel.BUFFERED)
    val effects: Flow<BackupRestoreEffect> = _effects.receiveAsFlow()

    private var activeJob: Job? = null

    private var pendingExportMode: PendingExportMode? = null
    private var pendingExportPassphrase: String? = null

    private val pendingDecodedCandidates = mutableListOf<PendingRestoreCandidate>()
    private val pendingEncryptedArchives = mutableListOf<PendingEncryptedArchive>()
    private val pendingRestoreFailedNames = mutableListOf<String>()
    private val pendingRestoreSkippedNames = mutableListOf<String>()

    /** Dismisses any active Backup/Restore modal, cancels in-flight work, and wipes sensitive memory. */
    fun dismissModal() {
        handleDismissModal()
    }

    /** Handles a typed user or SAF-launcher event for `.litebox` backup and restore workflows. */
    fun onEvent(event: BackupRestoreEvent) {
        when (event) {
            BackupRestoreEvent.DismissModal -> handleDismissModal()
            is BackupRestoreEvent.OpenSingleExport -> handleOpenSingleExport(event.liteAppKey, event.liteAppName)
            BackupRestoreEvent.OpenBatchExport -> handleOpenBatchExport()
            is BackupRestoreEvent.ToggleEncryptExport -> handleToggleEncryptExport(event.enabled)
            is BackupRestoreEvent.UpdateExportPassphrase -> handleUpdateExportPassphrase(event.passphrase)
            is BackupRestoreEvent.UpdateExportConfirmPassphrase -> handleUpdateExportConfirmPassphrase(event.passphrase)
            BackupRestoreEvent.ConfirmExportOptions -> handleConfirmExportOptions()
            is BackupRestoreEvent.OnSingleBackupUriSelected -> handleSingleBackupUriSelected(event.uriString)
            is BackupRestoreEvent.OnBackupDirectorySelected -> handleBackupDirectorySelected(event.treeUriString)
            BackupRestoreEvent.RequestStartRestore -> handleRequestStartRestore()
            is BackupRestoreEvent.OnRestoreArchivesPicked -> handleRestoreArchivesPicked(event.uriStrings)
            is BackupRestoreEvent.UpdateRestorePassphrase -> handleUpdateRestorePassphrase(event.passphrase)
            BackupRestoreEvent.SubmitRestorePassphrase -> handleSubmitRestorePassphrase()
            BackupRestoreEvent.SkipEncryptedAndContinue -> handleSkipEncryptedAndContinue()
            is BackupRestoreEvent.SelectConflictPolicy -> handleSelectConflictPolicy(event.policy)
            BackupRestoreEvent.ConfirmApplyRestore -> handleConfirmApplyRestore()
        }
    }

    public override fun onCleared() {
        super.onCleared()
        activeJob?.cancel()
        activeJob = null
        clearPendingExportState()
        clearPendingRestoreBuffers()
        _state.value = BackupRestoreUiState()
    }

    // --- Modal Dismissal ---

    private fun handleDismissModal() {
        activeJob?.cancel()
        activeJob = null
        clearPendingExportState()
        clearPendingRestoreBuffers()
        _state.value = BackupRestoreUiState()
    }

    // --- Single & Batch Export ---

    private fun handleOpenSingleExport(liteAppKey: String, liteAppName: String) {
        if (isOperationActive()) return
        if (liteAppKey.isBlank()) {
            emitEffect(BackupRestoreEffect.ShowToast(AdminToastKey.BACKUP_EXPORT_FAILED))
            return
        }
        clearPendingExportState()
        clearPendingRestoreBuffers()
        _state.update {
            it.copy(
                activeModal = BackupRestoreModal.ExportOptions(
                    targetKey = liteAppKey,
                    targetName = liteAppName,
                    totalCount = 1,
                ),
            )
        }
    }

    private fun handleOpenBatchExport() {
        if (isOperationActive()) return
        clearPendingExportState()
        clearPendingRestoreBuffers()
        launchManagedJob { currentJob ->
            val countResult = runCancellableCatching {
                withContext(ioDispatcher) {
                    liteAppRepository.countLiteApps()
                }
            }
            coroutineContext.ensureActive()
            if (activeJob !== currentJob) return@launchManagedJob

            val count = countResult.getOrElse {
                emitEffect(BackupRestoreEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                return@launchManagedJob
            }
            _state.update {
                it.copy(
                    activeModal = BackupRestoreModal.ExportOptions(
                        targetKey = null,
                        targetName = null,
                        totalCount = count,
                        error = if (count <= 0) NO_LITE_APPS_TO_EXPORT_ERROR else null,
                    ),
                )
            }
        }
    }

    private fun handleToggleEncryptExport(enabled: Boolean) {
        updateExportOptionsModal { modal ->
            if (enabled) {
                modal.copy(encryptWithPassphrase = true, error = null)
            } else {
                modal.copy(
                    encryptWithPassphrase = false,
                    passphraseDraft = "",
                    confirmPassphraseDraft = "",
                    error = null,
                )
            }
        }
    }

    private fun handleUpdateExportPassphrase(passphrase: String) {
        updateExportOptionsModal { modal ->
            modal.copy(passphraseDraft = passphrase, error = null)
        }
    }

    private fun handleUpdateExportConfirmPassphrase(passphrase: String) {
        updateExportOptionsModal { modal ->
            modal.copy(confirmPassphraseDraft = passphrase, error = null)
        }
    }

    private fun handleConfirmExportOptions() {
        if (isOperationActive()) return
        val modal = _state.value.activeModal as? BackupRestoreModal.ExportOptions ?: return

        if (modal.totalCount <= 0) {
            setModal(modal.copy(error = NO_LITE_APPS_TO_EXPORT_ERROR))
            return
        }

        val validatedPassphrase = if (modal.encryptWithPassphrase) {
            if (modal.passphraseDraft.isBlank()) {
                setModal(modal.copy(error = EMPTY_PASSPHRASE_ERROR))
                return
            }
            if (modal.passphraseDraft != modal.confirmPassphraseDraft) {
                setModal(modal.copy(error = PASSPHRASE_MISMATCH_ERROR))
                return
            }
            modal.passphraseDraft
        } else {
            null
        }

        // Clear UI passphrase drafts immediately before launching the SAF document/tree picker.
        setModal(null)
        pendingExportPassphrase = validatedPassphrase

        val targetKey = modal.targetKey
        if (targetKey != null) {
            val targetName = modal.targetName.orEmpty()
            pendingExportMode = PendingExportMode.Single(targetKey = targetKey, targetName = targetName)
            launchManagedJob { currentJob ->
                val suggestedName = withContext(defaultDispatcher) {
                    LiteBoxBackupCodec.buildExportFilename(
                        appName = targetName,
                        key = targetKey,
                        sanitizeFn = sanitizeFilenameFn,
                        existingNames = mutableSetOf(),
                    )
                }
                coroutineContext.ensureActive()
                if (activeJob !== currentJob) return@launchManagedJob
                emitEffect(BackupRestoreEffect.LaunchCreateSingleBackupDocument(suggestedName))
            }
        } else {
            pendingExportMode = PendingExportMode.Batch
            emitEffect(BackupRestoreEffect.LaunchSelectBackupDirectory)
        }
    }

    private fun handleSingleBackupUriSelected(uriString: String?) {
        val mode = pendingExportMode as? PendingExportMode.Single
        val passphrase = pendingExportPassphrase
        clearPendingExportState()

        if (uriString.isNullOrBlank() || mode == null) {
            return
        }

        launchManagedJob { currentJob ->
            _state.update { it.copy(isBusy = true, busyLabel = BUSY_EXPORTING) }
            var archiveBytes: ByteArray? = null
            try {
                val bundleResult = runCancellableCatching {
                    withContext(ioDispatcher) {
                        liteAppRepository.getLiteAppExportBundle(mode.targetKey)
                    }
                }
                coroutineContext.ensureActive()
                if (activeJob !== currentJob) return@launchManagedJob

                val bundle = bundleResult.getOrNull()
                if (bundleResult.isFailure || bundle == null) {
                    emitEffect(BackupRestoreEffect.ShowToast(AdminToastKey.BACKUP_EXPORT_FAILED))
                    return@launchManagedJob
                }

                archiveBytes = buildArchiveBytesForBundle(bundle = bundle, passphrase = passphrase)
                coroutineContext.ensureActive()
                if (activeJob !== currentJob) return@launchManagedJob

                val payload = archiveBytes
                if (payload == null) {
                    emitEffect(BackupRestoreEffect.ShowToast(AdminToastKey.BACKUP_EXPORT_FAILED))
                    return@launchManagedJob
                }

                val writeResult = withContext(ioDispatcher) {
                    try {
                        backupArchiveGateway.writeSingleArchiveToUri(uriString, payload)
                    } finally {
                        payload.fill(0)
                    }
                }
                archiveBytes = null

                coroutineContext.ensureActive()
                if (activeJob !== currentJob) return@launchManagedJob
                if (writeResult.isSuccess) {
                    emitEffect(
                        BackupRestoreEffect.ShowToast(
                            key = AdminToastKey.BACKUP_EXPORTED,
                            arg = bundle.liteApp.name,
                        ),
                    )
                } else {
                    emitEffect(BackupRestoreEffect.ShowToast(AdminToastKey.BACKUP_EXPORT_FAILED))
                }
            } finally {
                archiveBytes?.fill(0)
                if (activeJob === currentJob) {
                    _state.update { it.copy(isBusy = false, busyLabel = null) }
                }
            }
        }
    }

    private fun handleBackupDirectorySelected(treeUriString: String?) {
        val mode = pendingExportMode as? PendingExportMode.Batch
        val passphrase = pendingExportPassphrase
        clearPendingExportState()

        if (treeUriString.isNullOrBlank() || mode == null) {
            return
        }

        launchManagedJob { currentJob ->
            _state.update { it.copy(isBusy = true, busyLabel = BUSY_EXPORTING) }
            try {
                val treeValidationResult = runCancellableCatching {
                    withContext(ioDispatcher) {
                        backupArchiveGateway.validateBackupTreeUri(treeUriString).getOrThrow()
                    }
                }
                coroutineContext.ensureActive()
                if (activeJob !== currentJob) return@launchManagedJob

                if (treeValidationResult.isFailure) {
                    emitEffect(BackupRestoreEffect.ShowToast(AdminToastKey.BACKUP_EXPORT_FAILED))
                    return@launchManagedJob
                }

                val bundlesResult = runCancellableCatching {
                    withContext(ioDispatcher) {
                        liteAppRepository.getAllLiteAppExportBundles()
                    }
                }
                coroutineContext.ensureActive()
                if (activeJob !== currentJob) return@launchManagedJob

                val bundles = bundlesResult.getOrElse {
                    emitEffect(BackupRestoreEffect.ShowToast(AdminToastKey.BACKUP_EXPORT_FAILED))
                    return@launchManagedJob
                }

                if (bundles.isEmpty()) {
                    setModal(
                        BackupRestoreModal.BackupResultSummary(
                            isRestore = false,
                            succeededCount = 0,
                            skippedCount = 0,
                            failedNames = emptyList(),
                            missingUserScripts = emptyList(),
                        ),
                    )
                    emitEffect(BackupRestoreEffect.ShowToast(AdminToastKey.BACKUP_EXPORT_FAILED))
                    return@launchManagedJob
                }

                val usedFilenames = mutableSetOf<String>()
                val failedNames = mutableListOf<String>()
                var writtenCount = 0

                for (bundle in bundles) {
                    coroutineContext.ensureActive()
                    if (activeJob !== currentJob) return@launchManagedJob

                    val fileName = withContext(defaultDispatcher) {
                        LiteBoxBackupCodec.buildExportFilename(
                            appName = bundle.liteApp.name,
                            key = bundle.liteApp.key,
                            sanitizeFn = sanitizeFilenameFn,
                            existingNames = usedFilenames,
                        )
                    }
                    coroutineContext.ensureActive()
                    if (activeJob !== currentJob) return@launchManagedJob

                    var archiveBytes: ByteArray? = null
                    try {
                        archiveBytes = buildArchiveBytesForBundle(bundle = bundle, passphrase = passphrase)
                        coroutineContext.ensureActive()
                        if (activeJob !== currentJob) return@launchManagedJob

                        val payload = archiveBytes
                        if (payload == null) {
                            failedNames += bundle.liteApp.name
                            continue
                        }

                        val writeResult = runCancellableCatching {
                            withContext(ioDispatcher) {
                                backupArchiveGateway.writeSingleArchiveToTree(
                                    treeUriString = treeUriString,
                                    archive = NamedArchivePayload(
                                        suggestedFileName = fileName,
                                        bytes = payload,
                                    ),
                                ).getOrThrow()
                            }
                        }
                        coroutineContext.ensureActive()
                        if (activeJob !== currentJob) return@launchManagedJob

                        if (writeResult.isSuccess) {
                            writtenCount++
                        } else {
                            failedNames += fileName
                        }
                    } finally {
                        archiveBytes?.fill(0)
                        archiveBytes = null
                    }
                }

                setModal(
                    BackupRestoreModal.BackupResultSummary(
                        isRestore = false,
                        succeededCount = writtenCount,
                        skippedCount = 0,
                        failedNames = failedNames,
                        missingUserScripts = emptyList(),
                    ),
                )
                if (writtenCount > 0) {
                    emitEffect(
                        BackupRestoreEffect.ShowToast(
                            key = AdminToastKey.BACKUP_BATCH_EXPORTED,
                            arg = writtenCount.toString(),
                        ),
                    )
                } else {
                    emitEffect(BackupRestoreEffect.ShowToast(AdminToastKey.BACKUP_EXPORT_FAILED))
                }
            } finally {
                if (activeJob === currentJob) {
                    _state.update { it.copy(isBusy = false, busyLabel = null) }
                }
            }
        }
    }

    private suspend fun buildArchiveBytesForBundle(
        bundle: LiteAppExportBundle,
        passphrase: String?,
    ): ByteArray? {
        val iconBytes = runCancellableCatching {
            withContext(ioDispatcher) {
                LiteAppIconStore.existingIconFileOrNull(filesDir, bundle.liteApp.key)
                    ?.takeIf { it.length() <= LiteAppIconStore.MAX_ICON_BYTES }
                    ?.readBytes()
            }
        }.getOrNull()

        return withContext(defaultDispatcher) {
            var produced: ByteArray? = null
            try {
                val manifest = LiteBoxBackupCodec.buildExportManifest(bundle)
                val manifestJson = LiteBoxBackupCodec.encodeManifestJson(manifest)
                produced = createLiteboxArchiveFn(manifestJson, iconBytes, passphrase)
                coroutineContext.ensureActive()
                produced
            } catch (ce: CancellationException) {
                produced?.fill(0)
                throw ce
            } catch (_: Exception) {
                produced?.fill(0)
                null
            } finally {
                iconBytes?.fill(0)
            }
        }
    }

    // --- Mixed Plain + Encrypted Restore ---

    private fun handleRequestStartRestore() {
        if (isOperationActive()) return
        clearPendingExportState()
        emitEffect(BackupRestoreEffect.LaunchPickRestoreArchives)
    }

    private fun handleRestoreArchivesPicked(uriStrings: List<String>) {
        if (uriStrings.isEmpty() || isOperationActive()) return

        clearPendingExportState()
        clearPendingRestoreBuffers()

        if (uriStrings.size > MAX_BATCH_RESTORE_ARCHIVE_COUNT) {
            emitEffect(BackupRestoreEffect.ShowToast(AdminToastKey.BACKUP_RESTORE_FAILED))
            return
        }

        launchManagedJob { currentJob ->
            _state.update { it.copy(isBusy = true, busyLabel = BUSY_READING_BACKUPS, activeModal = null) }
            var currentEntry: ReadArchiveEntry? = null
            var readableCount = 0
            var cumulativeEncryptedBytes = 0L
            try {
                for ((index, uriString) in uriStrings.withIndex()) {
                    coroutineContext.ensureActive()
                    if (activeJob !== currentJob) return@launchManagedJob

                    val readResult = runCancellableCatching {
                        withContext(ioDispatcher) {
                            val read = backupArchiveGateway.readSingleArchiveFromUri(uriString).getOrThrow()
                            try {
                                coroutineContext.ensureActive()
                                read
                            } catch (ce: CancellationException) {
                                read.bytes.fill(0)
                                throw ce
                            }
                        }
                    }
                    val entry = readResult.getOrNull()
                    currentEntry = entry
                    coroutineContext.ensureActive()
                    if (activeJob !== currentJob) {
                        currentEntry?.bytes?.fill(0)
                        currentEntry = null
                        return@launchManagedJob
                    }

                    if (readResult.isFailure || entry == null) {
                        currentEntry = null
                        pendingRestoreFailedNames += fallbackNameForRestoreUri(uriString, index)
                        continue
                    }
                    if (entry.bytes.isEmpty()) {
                        currentEntry = null
                        pendingRestoreFailedNames += entry.displayName
                        continue
                    }

                    readableCount++

                    // Copy header slice on Main before entering defaultDispatcher.
                    val headerSlice = entry.bytes.copyOf(minOf(entry.bytes.size, ENCRYPTED_MAGIC_HEADER_LEN))
                    val isEncrypted = withContext(defaultDispatcher) {
                        try {
                            LiteBoxBackupCodec.isEncryptedLiteboxArchive(headerSlice)
                        } finally {
                            headerSlice.fill(0)
                        }
                    }
                    coroutineContext.ensureActive()
                    if (activeJob !== currentJob) {
                        entry.bytes.fill(0)
                        currentEntry = null
                        return@launchManagedJob
                    }

                    if (isEncrypted) {
                        val entrySize = entry.bytes.size.toLong()
                        if (cumulativeEncryptedBytes + entrySize > MAX_CUMULATIVE_RESTORE_BYTES) {
                            entry.bytes.fill(0)
                            currentEntry = null
                            clearPendingRestoreBuffers()
                            emitEffect(BackupRestoreEffect.ShowToast(AdminToastKey.BACKUP_RESTORE_FAILED))
                            return@launchManagedJob
                        }
                        cumulativeEncryptedBytes += entrySize
                        pendingEncryptedArchives += PendingEncryptedArchive(
                            displayName = entry.displayName,
                            bytes = entry.bytes,
                        )
                        currentEntry = null
                    } else {
                        val outcome = try {
                            decodeArchiveEntry(entry.displayName, entry.bytes, passphrase = null)
                        } finally {
                            // Immediately wipe plaintext ZIP input bytes after extraction.
                            entry.bytes.fill(0)
                            currentEntry = null
                        }
                        if (activeJob !== currentJob) {
                            if (outcome is DecodeArchiveOutcome.Success) {
                                outcome.candidate.wipeSensitiveBuffers()
                            }
                            return@launchManagedJob
                        }
                        when (outcome) {
                            is DecodeArchiveOutcome.Success -> pendingDecodedCandidates += outcome.candidate
                            DecodeArchiveOutcome.WrongPassphrase,
                            DecodeArchiveOutcome.Failed,
                            -> pendingRestoreFailedNames += entry.displayName
                        }
                    }
                }

                coroutineContext.ensureActive()
                if (activeJob !== currentJob) return@launchManagedJob

                if (readableCount == 0) {
                    clearPendingRestoreBuffers()
                    emitEffect(BackupRestoreEffect.ShowToast(AdminToastKey.BACKUP_RESTORE_FAILED))
                    return@launchManagedJob
                }

                advanceAfterDecodePass(currentJob)
            } catch (ce: CancellationException) {
                currentEntry?.bytes?.fill(0)
                currentEntry = null
                if (activeJob === currentJob) {
                    clearPendingRestoreBuffers()
                }
                throw ce
            } finally {
                currentEntry?.bytes?.fill(0)
                if (activeJob === currentJob) {
                    _state.update { it.copy(isBusy = false, busyLabel = null) }
                }
            }
        }
    }

    private fun fallbackNameForRestoreUri(uriString: String, index: Int): String =
        uriString.substringAfterLast('/')
            .substringBefore('?')
            .trim()
            .takeIf { it.isNotEmpty() }
            ?: "backup-${index + 1}.litebox"

    private fun handleUpdateRestorePassphrase(passphrase: String) {
        val current = _state.value.activeModal as? BackupRestoreModal.RestorePassphrasePrompt ?: return
        if (current.isDecrypting) return
        setModal(current.copy(passphraseDraft = passphrase, error = null))
    }

    private fun handleSubmitRestorePassphrase() {
        if (isOperationActive()) return
        val modal = _state.value.activeModal as? BackupRestoreModal.RestorePassphrasePrompt ?: return
        if (modal.isDecrypting) return

        val passphrase = modal.passphraseDraft
        if (passphrase.isBlank()) {
            setModal(modal.copy(passphraseDraft = "", error = EMPTY_PASSPHRASE_ERROR))
            return
        }

        // Clear UI passphrase draft immediately when starting Argon2id + AES-256-GCM decryption.
        setModal(modal.copy(passphraseDraft = "", isDecrypting = true, error = null))

        launchManagedJob { currentJob ->
            val stillLocked = mutableListOf<PendingEncryptedArchive>()
            var unlockedThisAttempt = 0
            val snapshotLocked = pendingEncryptedArchives.toList()

            try {
                for (locked in snapshotLocked) {
                    coroutineContext.ensureActive()
                    if (activeJob !== currentJob) return@launchManagedJob

                    val outcome = decodeArchiveEntry(locked.displayName, locked.bytes, passphrase)
                    if (activeJob !== currentJob) {
                        if (outcome is DecodeArchiveOutcome.Success) {
                            outcome.candidate.wipeSensitiveBuffers()
                        }
                        return@launchManagedJob
                    }

                    when (outcome) {
                        is DecodeArchiveOutcome.Success -> {
                            locked.wipeSensitiveBuffers()
                            pendingDecodedCandidates += outcome.candidate
                            unlockedThisAttempt++
                        }
                        DecodeArchiveOutcome.WrongPassphrase -> {
                            stillLocked += locked
                        }
                        DecodeArchiveOutcome.Failed -> {
                            locked.wipeSensitiveBuffers()
                            pendingRestoreFailedNames += locked.displayName
                        }
                    }
                }

                coroutineContext.ensureActive()
                if (activeJob !== currentJob) return@launchManagedJob

                pendingEncryptedArchives.clear()
                pendingEncryptedArchives.addAll(stillLocked)

                if (pendingEncryptedArchives.isNotEmpty()) {
                    setModal(
                        BackupRestoreModal.RestorePassphrasePrompt(
                            lockedCount = pendingEncryptedArchives.size,
                            decodedSoFarCount = pendingDecodedCandidates.size,
                            passphraseDraft = "",
                            isDecrypting = false,
                            error = if (unlockedThisAttempt == 0) WRONG_PASSPHRASE_ERROR else null,
                        ),
                    )
                } else {
                    advanceAfterDecodePass(currentJob)
                }
            } catch (ce: CancellationException) {
                snapshotLocked.forEach { it.wipeSensitiveBuffers() }
                if (activeJob === currentJob) {
                    clearPendingRestoreBuffers()
                }
                throw ce
            } finally {
                if (activeJob === currentJob) {
                    val activePrompt = _state.value.activeModal as? BackupRestoreModal.RestorePassphrasePrompt
                    if (activePrompt != null && activePrompt.isDecrypting) {
                        setModal(activePrompt.copy(isDecrypting = false))
                    }
                }
            }
        }
    }

    private fun handleSkipEncryptedAndContinue() {
        val modal = _state.value.activeModal as? BackupRestoreModal.RestorePassphrasePrompt ?: return
        if (modal.isDecrypting || isOperationActive()) return

        for (locked in pendingEncryptedArchives) {
            pendingRestoreSkippedNames += locked.displayName
            locked.wipeSensitiveBuffers()
        }
        pendingEncryptedArchives.clear()

        if (pendingDecodedCandidates.isEmpty()) {
            val failed = pendingRestoreFailedNames.toList()
            val skipped = pendingRestoreSkippedNames.size
            clearPendingRestoreBuffers()
            setModal(
                BackupRestoreModal.BackupResultSummary(
                    isRestore = true,
                    succeededCount = 0,
                    skippedCount = skipped,
                    failedNames = failed,
                    missingUserScripts = emptyList(),
                ),
            )
            if (failed.isNotEmpty() && skipped == 0) {
                emitEffect(BackupRestoreEffect.ShowToast(AdminToastKey.BACKUP_RESTORE_FAILED))
            }
            return
        }

        launchManagedJob { currentJob ->
            _state.update { it.copy(isBusy = true, busyLabel = BUSY_READING_BACKUPS) }
            try {
                openRestorePreview(currentJob)
            } finally {
                if (activeJob === currentJob) {
                    _state.update { it.copy(isBusy = false, busyLabel = null) }
                }
            }
        }
    }

    private fun handleSelectConflictPolicy(policy: RestoreConflictPolicy) {
        val modal = _state.value.activeModal as? BackupRestoreModal.RestorePreview ?: return
        if (modal.isApplying) return
        setModal(modal.copy(conflictPolicy = policy))
    }

    private fun handleConfirmApplyRestore() {
        if (isOperationActive()) return
        val modal = _state.value.activeModal as? BackupRestoreModal.RestorePreview ?: return
        if (modal.isApplying) return

        val policy = modal.conflictPolicy
        setModal(modal.copy(isApplying = true))

        launchManagedJob { currentJob ->
            _state.update { it.copy(isBusy = true, busyLabel = BUSY_RESTORING) }
            val candidates = pendingDecodedCandidates.toList()
            try {
                val skippedEncryptedCount = pendingRestoreSkippedNames.size
                val failedNames = pendingRestoreFailedNames.toMutableList()

                val (trackExistingKeys, installedScriptNames) = withContext(ioDispatcher) {
                    val existingKeys = liteAppRepository.getLiteAppsForHome().mapTo(mutableSetOf()) { it.key }
                    val scripts = userScriptDiskStore.listScripts().mapTo(hashSetOf()) { it.fileName }
                    existingKeys to scripts
                }
                coroutineContext.ensureActive()
                if (activeJob !== currentJob) return@launchManagedJob

                var succeededCount = 0
                var policySkippedCount = 0
                val missingScriptsAll = linkedSetOf<String>()

                for (candidate in candidates) {
                    coroutineContext.ensureActive()
                    if (activeJob !== currentJob) return@launchManagedJob

                    val baseBundle = candidate.parsed.bundle
                    val conflicts = baseBundle.liteApp.key in trackExistingKeys

                    val effectiveBundle = when (policy) {
                        RestoreConflictPolicy.SKIP -> {
                            if (conflicts) {
                                policySkippedCount++
                                continue
                            }
                            baseBundle
                        }
                        RestoreConflictPolicy.OVERWRITE -> baseBundle
                        RestoreConflictPolicy.IMPORT_AS_COPY -> {
                            if (conflicts) {
                                withContext(defaultDispatcher) {
                                    LiteBoxBackupCodec.allocateCopyBundle(
                                        source = baseBundle,
                                        existingKeys = trackExistingKeys.toMutableSet(),
                                        keyGenerator = generateLiteAppKeyFn,
                                    )
                                }
                            } else {
                                baseBundle
                            }
                        }
                    }
                    coroutineContext.ensureActive()
                    if (activeJob !== currentJob) return@launchManagedJob

                    val restoreResult = runCancellableCatching {
                        liteAppRepository.restoreLiteAppBundle(
                            bundle = effectiveBundle,
                            overwriteExisting = policy == RestoreConflictPolicy.OVERWRITE,
                        )
                    }
                    coroutineContext.ensureActive()
                    if (activeJob !== currentJob) return@launchManagedJob

                    if (restoreResult.isFailure) {
                        failedNames += candidate.sourceFileName
                        continue
                    }

                    if (!restoreResult.getOrThrow()) {
                        policySkippedCount++
                        continue
                    }

                    trackExistingKeys += effectiveBundle.liteApp.key
                    succeededCount++

                    for (scriptRef in effectiveBundle.userScripts) {
                        if (scriptRef.fileName !in installedScriptNames) {
                            missingScriptsAll += scriptRef.fileName
                        }
                    }

                    applyCandidateIcon(
                        effectiveKey = effectiveBundle.liteApp.key,
                        rawIconBytes = candidate.iconPngBytes,
                        overwritePolicy = policy == RestoreConflictPolicy.OVERWRITE,
                    )
                    coroutineContext.ensureActive()
                    if (activeJob !== currentJob) return@launchManagedJob
                }

                coroutineContext.ensureActive()
                if (activeJob !== currentJob) return@launchManagedJob

                if (succeededCount > 0) {
                    emitEffect(BackupRestoreEffect.NotifyLiteAppsRestored)
                    emitEffect(
                        BackupRestoreEffect.ShowToast(
                            key = AdminToastKey.BACKUP_RESTORED,
                            arg = succeededCount.toString(),
                        ),
                    )
                } else if (failedNames.isNotEmpty()) {
                    emitEffect(BackupRestoreEffect.ShowToast(AdminToastKey.BACKUP_RESTORE_FAILED))
                }

                val summaryModal = BackupRestoreModal.BackupResultSummary(
                    isRestore = true,
                    succeededCount = succeededCount,
                    skippedCount = skippedEncryptedCount + policySkippedCount,
                    failedNames = failedNames,
                    missingUserScripts = missingScriptsAll.toList(),
                )
                clearPendingRestoreBuffers()
                _state.update {
                    it.copy(
                        isBusy = false,
                        busyLabel = null,
                        activeModal = summaryModal,
                    )
                }
            } finally {
                candidates.forEach { it.wipeSensitiveBuffers() }
                if (activeJob === currentJob) {
                    clearPendingRestoreBuffers()
                    _state.update { it.copy(isBusy = false, busyLabel = null) }
                }
            }
        }
    }

    private suspend fun applyCandidateIcon(
        effectiveKey: String,
        rawIconBytes: ByteArray?,
        overwritePolicy: Boolean,
    ) {
        if (rawIconBytes != null && rawIconBytes.isNotEmpty()) {
            // Copy synchronously on Main before ioDispatcher so DismissModal cannot zero the array mid-decode.
            val workingIconBytes = rawIconBytes.copyOf()
            val wroteIcon = withContext(ioDispatcher) {
                var decodedPng: ByteArray? = null
                try {
                    decodedPng = runCancellableCatching {
                        iconDecodeGateway.decodeIconBytesToPng(workingIconBytes).getOrThrow()
                    }.getOrNull()
                    coroutineContext.ensureActive()
                    val png = decodedPng ?: return@withContext false
                    runCancellableCatching {
                        LiteAppIconStore.writeIconPng(
                            filesDir = filesDir,
                            liteAppKey = effectiveKey,
                            pngBytes = png,
                            ioDispatcher = ioDispatcher,
                        ).getOrThrow()
                    }.isSuccess
                } finally {
                    workingIconBytes.fill(0)
                    decodedPng?.fill(0)
                }
            }
            if (wroteIcon) return
        }

        if (overwritePolicy) {
            runCancellableCatching {
                LiteAppIconStore.deleteIcon(
                    filesDir = filesDir,
                    liteAppKey = effectiveKey,
                    ioDispatcher = ioDispatcher,
                )
            }
        }
    }

    private suspend fun advanceAfterDecodePass(currentJob: Job) {
        if (activeJob !== currentJob) return

        if (pendingEncryptedArchives.isNotEmpty()) {
            setModal(
                BackupRestoreModal.RestorePassphrasePrompt(
                    lockedCount = pendingEncryptedArchives.size,
                    decodedSoFarCount = pendingDecodedCandidates.size,
                ),
            )
            return
        }

        if (pendingDecodedCandidates.isNotEmpty()) {
            openRestorePreview(currentJob)
            return
        }

        val failed = pendingRestoreFailedNames.toList()
        val skipped = pendingRestoreSkippedNames.size
        clearPendingRestoreBuffers()
        setModal(
            BackupRestoreModal.BackupResultSummary(
                isRestore = true,
                succeededCount = 0,
                skippedCount = skipped,
                failedNames = failed,
                missingUserScripts = emptyList(),
            ),
        )
        emitEffect(BackupRestoreEffect.ShowToast(AdminToastKey.BACKUP_RESTORE_FAILED))
    }

    private suspend fun openRestorePreview(currentJob: Job) {
        val (existingKeys, installedScriptNames) = withContext(ioDispatcher) {
            val dbKeys = liteAppRepository.getLiteAppsForHome().mapTo(mutableSetOf()) { it.key }
            val scripts = userScriptDiskStore.listScripts().mapTo(hashSetOf()) { it.fileName }
            dbKeys to scripts
        }
        coroutineContext.ensureActive()
        if (activeJob !== currentJob) return

        val seenKeysTracker = existingKeys.toMutableSet()
        val previewItems = pendingDecodedCandidates.map { candidate ->
            val app = candidate.parsed.bundle.liteApp
            val conflicts = app.key in seenKeysTracker
            seenKeysTracker += app.key
            val missingScripts = candidate.parsed.bundle.userScripts
                .map { it.fileName }
                .filterNot { it in installedScriptNames }
                .distinct()
            val sandboxId = SandboxId.parseOrDefault(app.sandbox)
            val builtInSandbox = (sandboxId as? SandboxId.BuiltIn)?.sandbox ?: Sandbox.DEFAULT
            RestoredArchiveCandidateUi(
                sourceFileName = candidate.sourceFileName,
                key = app.key,
                name = app.name,
                startUrl = app.startUrl,
                sandbox = builtInSandbox,
                hasIcon = candidate.iconPngBytes != null,
                conflictsWithExisting = conflicts,
                missingUserScripts = missingScripts,
                sandboxId = sandboxId,
                customProfile = candidate.parsed.bundle.customSandboxProfile,
            )
        }

        setModal(
            BackupRestoreModal.RestorePreview(
                items = previewItems,
                skippedFileNames = (pendingRestoreFailedNames + pendingRestoreSkippedNames).distinct(),
                conflictPolicy = RestoreConflictPolicy.SKIP,
                isApplying = false,
            ),
        )
    }

    private suspend fun decodeArchiveEntry(
        displayName: String,
        archiveBytes: ByteArray,
        passphrase: String?,
    ): DecodeArchiveOutcome {
        // Copy synchronously on Main before defaultDispatcher so DismissModal/onCleared cannot zero the array mid-read.
        val workingBytes = archiveBytes.copyOf()
        return withContext(defaultDispatcher) {
            var extractedIconBytes: ByteArray? = null
            try {
                val extracted = try {
                    extractLiteboxArchiveFn(workingBytes, passphrase)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: LiteBoxCoreException.DecryptionFailed) {
                    return@withContext DecodeArchiveOutcome.WrongPassphrase
                } catch (_: Throwable) {
                    return@withContext DecodeArchiveOutcome.Failed
                }
                extractedIconBytes = extracted.iconPngBytes
                coroutineContext.ensureActive()

                val parsed = try {
                    LiteBoxBackupCodec.parseAndNormalizeRestoreManifest(extracted.manifestJson).getOrThrow()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    extractedIconBytes?.fill(0)
                    return@withContext DecodeArchiveOutcome.Failed
                }
                coroutineContext.ensureActive()

                DecodeArchiveOutcome.Success(
                    PendingRestoreCandidate(
                        sourceFileName = displayName,
                        parsed = parsed,
                        iconPngBytes = extractedIconBytes,
                    ),
                )
            } catch (ce: CancellationException) {
                extractedIconBytes?.fill(0)
                throw ce
            } finally {
                workingBytes.fill(0)
            }
        }
    }

    // --- State, Buffer & Effect Helpers ---

    private fun launchManagedJob(block: suspend CoroutineScope.(Job) -> Unit) {
        activeJob?.cancel()
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val currentJob = checkNotNull(coroutineContext[Job])
            try {
                block(currentJob)
            } finally {
                if (activeJob === currentJob) {
                    activeJob = null
                }
            }
        }
        activeJob = job
        job.start()
    }

    private fun isOperationActive(): Boolean = _state.value.isBusy || activeJob?.isActive == true

    private fun clearPendingExportState() {
        pendingExportMode = null
        pendingExportPassphrase = null
    }

    private fun clearPendingRestoreBuffers() {
        pendingDecodedCandidates.forEach { it.wipeSensitiveBuffers() }
        pendingDecodedCandidates.clear()
        pendingEncryptedArchives.forEach { it.wipeSensitiveBuffers() }
        pendingEncryptedArchives.clear()
        pendingRestoreFailedNames.clear()
        pendingRestoreSkippedNames.clear()
    }

    private fun setModal(modal: BackupRestoreModal?) {
        _state.update { it.copy(activeModal = modal) }
    }

    private inline fun updateExportOptionsModal(
        transform: (BackupRestoreModal.ExportOptions) -> BackupRestoreModal.ExportOptions,
    ) {
        _state.update { current ->
            val modal = current.activeModal as? BackupRestoreModal.ExportOptions ?: return@update current
            current.copy(activeModal = transform(modal))
        }
    }

    private fun emitEffect(effect: BackupRestoreEffect) {
        _effects.emitBuffered(viewModelScope, effect)
    }

    private sealed interface PendingExportMode {
        data class Single(val targetKey: String, val targetName: String) : PendingExportMode
        data object Batch : PendingExportMode
    }

    private class PendingRestoreCandidate(
        val sourceFileName: String,
        val parsed: ParsedRestoreManifest,
        var iconPngBytes: ByteArray?,
    ) {
        fun wipeSensitiveBuffers() {
            iconPngBytes?.fill(0)
            iconPngBytes = null
        }
    }

    private class PendingEncryptedArchive(
        val displayName: String,
        val bytes: ByteArray,
    ) {
        fun wipeSensitiveBuffers() {
            bytes.fill(0)
        }
    }

    private sealed interface DecodeArchiveOutcome {
        data class Success(val candidate: PendingRestoreCandidate) : DecodeArchiveOutcome
        data object WrongPassphrase : DecodeArchiveOutcome
        data object Failed : DecodeArchiveOutcome
    }

    companion object {
        const val MAX_CUMULATIVE_RESTORE_BYTES: Long = 48L * 1024L * 1024L
        const val MAX_BATCH_RESTORE_ARCHIVE_COUNT: Int = 64

        private const val ENCRYPTED_MAGIC_HEADER_LEN: Int = 8
        private const val BUSY_EXPORTING: String = "Exporting backups…"
        private const val BUSY_READING_BACKUPS: String = "Reading backup files…"
        private const val BUSY_RESTORING: String = "Restoring Lite Apps…"
        private const val NO_LITE_APPS_TO_EXPORT_ERROR: String = "No Lite Apps available to back up"
        private const val EMPTY_PASSPHRASE_ERROR: String = "Passphrase cannot be blank"
        private const val PASSPHRASE_MISMATCH_ERROR: String = "Passphrases do not match"
        private const val WRONG_PASSPHRASE_ERROR: String = "Incorrect passphrase for remaining archives"
    }
}
