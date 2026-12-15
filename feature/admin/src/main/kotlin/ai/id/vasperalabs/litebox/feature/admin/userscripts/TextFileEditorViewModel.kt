package ai.id.vasperalabs.litebox.feature.admin.userscripts

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import ai.id.vasperalabs.litebox.core.domain.SerializedWriteQueue
import ai.id.vasperalabs.litebox.core.domain.emitBuffered
import ai.id.vasperalabs.litebox.core.domain.runCancellableCatching
import ai.id.vasperalabs.litebox.core.domain.userscripts.UserScriptDiskStore
import ai.id.vasperalabs.litebox.core.rustbridge.RustCoreBridge
import ai.id.vasperalabs.litebox.feature.admin.AdminToastKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.litebox_core.UserScriptRecord
import uniffi.litebox_core.UserScriptRunAt
import kotlin.coroutines.coroutineContext

/**
 * Dedicated ViewModel for `TextFileEditor`: debounced Rust metadata validation, dirty-buffer guard,
 * and atomic in-place `.user.js` overwrites that notify sibling UserScripts ViewModels on save.
 */
class TextFileEditorViewModel(
    private val userScriptDiskStore: UserScriptDiskStore,
    private val parseUserscriptFn: suspend (String, String?) -> UserScriptRecord = RustCoreBridge::parseUserscript,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {
    // ioDispatcher is retained cleanly in the public signature even though UserScriptDiskStore owns file I/O.
    @Suppress("unused")
    private val _ioDispatcher: CoroutineDispatcher = ioDispatcher

    private val _state = MutableStateFlow(TextFileEditorUiState())
    val state: StateFlow<TextFileEditorUiState> = _state.asStateFlow()

    private val _effects = Channel<TextFileEditorEffect>(Channel.BUFFERED)
    val effects: Flow<TextFileEditorEffect> = _effects.receiveAsFlow()

    private val mutationQueue = SerializedWriteQueue(scope = viewModelScope)

    private var editorLoadJob: Job? = null
    private var validationJob: Job? = null
    private var saveEditorJob: Job? = null

    /** Dismisses the discard-changes confirmation modal if shown. */
    fun dismissModal() {
        _state.update { current ->
            if (current.activeModal != null) current.copy(activeModal = null) else current
        }
    }

    /** Handles a typed user event from `TextFileEditorScreen` or `TextFileEditorModalContent`. */
    fun onEvent(event: TextFileEditorEvent) {
        when (event) {
            TextFileEditorEvent.DismissModal -> dismissModal()
            is TextFileEditorEvent.LoadEditor -> handleLoadEditor(event.fileName)
            is TextFileEditorEvent.UpdateEditorContent -> handleUpdateEditorContent(event.content)
            TextFileEditorEvent.SaveEditor -> handleSaveEditor()
            TextFileEditorEvent.RequestCloseEditor -> handleRequestCloseEditor()
            TextFileEditorEvent.ConfirmDiscardEditor -> handleConfirmDiscardEditor()
        }
    }

    override fun onCleared() {
        super.onCleared()
        editorLoadJob?.cancel()
        editorLoadJob = null
        validationJob?.cancel()
        validationJob = null
        saveEditorJob?.cancel()
        saveEditorJob = null
        mutationQueue.cancelAndClear()
    }

    private fun handleLoadEditor(fileName: String) {
        editorLoadJob?.cancel()
        validationJob?.cancel()
        saveEditorJob?.cancel()

        if (!UserScriptDiskStore.isValidScriptFileName(fileName)) {
            _state.value = TextFileEditorUiState(
                fileName = fileName,
                displayName = fileName,
                isLoading = false,
                loadError = "Invalid UserScript filename",
            )
            return
        }

        _state.value = TextFileEditorUiState(
            fileName = fileName,
            displayName = fileName,
            isLoading = true,
        )

        editorLoadJob = viewModelScope.launch {
            val rawSource = userScriptDiskStore.readRawSource(fileName).getOrElse { err ->
                _state.value = TextFileEditorUiState(
                    fileName = fileName,
                    displayName = fileName,
                    isLoading = false,
                    loadError = err.message ?: "Unable to read UserScript",
                )
                return@launch
            }
            coroutineContext.ensureActive()

            val validation = validateEditorText(rawSource, fileName)
            coroutineContext.ensureActive()

            _state.value = TextFileEditorUiState(
                fileName = fileName,
                displayName = validation.displayName ?: fileName,
                content = rawSource,
                savedContent = rawSource,
                isLoading = false,
                isSaving = false,
                loadError = null,
                isCompatible = validation.isCompatible,
                parseError = validation.parseError,
                parsedRunAt = validation.parsedRunAt,
                matchCount = validation.matchCount,
            )
        }
    }

    private fun handleUpdateEditorContent(content: String) {
        val current = _state.value
        if (current.isLoading || current.loadError != null || current.isSaving) return

        val fileName = current.fileName
        _state.update { it.copy(content = content) }

        validationJob?.cancel()
        validationJob = viewModelScope.launch {
            delay(EDITOR_VALIDATION_DEBOUNCE_MS)
            val validation = validateEditorText(content, fileName)
            coroutineContext.ensureActive()
            _state.update { latest ->
                if (latest.fileName != fileName || latest.content != content || latest.loadError != null) {
                    return@update latest
                }
                latest.copy(
                    displayName = validation.displayName ?: latest.displayName,
                    isCompatible = validation.isCompatible,
                    parseError = validation.parseError,
                    parsedRunAt = validation.parsedRunAt,
                    matchCount = validation.matchCount,
                )
            }
        }
    }

    private fun handleSaveEditor() {
        val current = _state.value
        if (current.isLoading || current.isSaving || current.loadError != null || current.fileName.isBlank()) {
            return
        }

        validationJob?.cancel()
        validationJob = null
        saveEditorJob?.cancel()

        val targetFileName = current.fileName
        val draftContent = current.content
        _state.update { it.copy(isSaving = true) }

        saveEditorJob = viewModelScope.launch {
            val validation = validateEditorText(draftContent, targetFileName)
            coroutineContext.ensureActive()

            _state.update { latest ->
                if (latest.fileName != targetFileName) return@update latest
                latest.copy(
                    displayName = validation.displayName ?: latest.displayName,
                    isCompatible = validation.isCompatible,
                    parseError = validation.parseError,
                    parsedRunAt = validation.parsedRunAt,
                    matchCount = validation.matchCount,
                )
            }

            if (validation.parseError != null) {
                _state.update { it.copy(isSaving = false) }
                emitEffect(TextFileEditorEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                return@launch
            }
            if (!validation.isCompatible) {
                _state.update { it.copy(isSaving = false) }
                emitEffect(TextFileEditorEffect.ShowToast(AdminToastKey.USERSCRIPT_INCOMPATIBLE))
                return@launch
            }

            val done = CompletableDeferred<Unit>()
            mutationQueue.enqueue {
                try {
                    // Overwrite exact fileName in-place even if @name changed so LiteAppUserScript FK links stay intact.
                    val result = runCancellableCatching {
                        userScriptDiskStore.overwriteScript(targetFileName, draftContent).getOrThrow()
                    }
                    result.onSuccess { saved ->
                        _state.update { latest ->
                            if (latest.fileName != targetFileName) return@update latest
                            latest.copy(
                                displayName = saved.record.displayName,
                                savedContent = if (latest.content == draftContent) draftContent else latest.savedContent,
                                isSaving = false,
                                isCompatible = saved.record.isCompatible,
                                parseError = null,
                                parsedRunAt = saved.record.runAt,
                                matchCount = UserScriptHeaderExtractor.extractMatchPatterns(saved.record.headers).size,
                            )
                        }
                        emitEffect(TextFileEditorEffect.NotifyScriptsChanged)
                        emitEffect(
                            TextFileEditorEffect.ShowToast(
                                key = AdminToastKey.USERSCRIPT_SAVED,
                                arg = saved.record.displayName,
                            ),
                        )
                    }.onFailure {
                        _state.update { latest ->
                            if (latest.fileName == targetFileName) latest.copy(isSaving = false) else latest
                        }
                        emitEffect(TextFileEditorEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                    }
                } finally {
                    _state.update { latest ->
                        if (latest.fileName == targetFileName) latest.copy(isSaving = false) else latest
                    }
                    done.complete(Unit)
                }
            }
            done.await()
        }
    }

    private fun handleRequestCloseEditor() {
        val current = _state.value
        if (current.isDirty) {
            _state.update {
                it.copy(activeModal = TextFileEditorModal.ConfirmDiscardEditorChanges(fileName = current.fileName))
            }
        } else {
            validationJob?.cancel()
            validationJob = null
            editorLoadJob?.cancel()
            editorLoadJob = null
            emitEffect(TextFileEditorEffect.NavigateBackFromEditor)
        }
    }

    private fun handleConfirmDiscardEditor() {
        validationJob?.cancel()
        validationJob = null
        editorLoadJob?.cancel()
        editorLoadJob = null
        saveEditorJob?.cancel()
        saveEditorJob = null
        _state.value = TextFileEditorUiState()
        emitEffect(TextFileEditorEffect.NavigateBackFromEditor)
    }

    private suspend fun validateEditorText(
        rawSource: String,
        fileName: String,
    ): EditorValidationResult {
        if (rawSource.isBlank()) {
            return EditorValidationResult(
                displayName = null,
                isCompatible = false,
                parseError = "UserScript cannot be blank",
                parsedRunAt = null,
                matchCount = 0,
            )
        }
        val byteCount = rawSource.toByteArray(Charsets.UTF_8).size.toLong()
        if (byteCount > UserScriptDiskStore.MAX_USERSCRIPT_BYTES) {
            return EditorValidationResult(
                displayName = null,
                isCompatible = false,
                parseError = "UserScript exceeds ${UserScriptDiskStore.MAX_USERSCRIPT_BYTES} bytes",
                parsedRunAt = null,
                matchCount = 0,
            )
        }

        val parsed = runCancellableCatching {
            withContext(defaultDispatcher) {
                parseUserscriptFn(rawSource, fileName)
            }
        }.getOrElse { err ->
            return EditorValidationResult(
                displayName = null,
                isCompatible = false,
                parseError = err.message ?: RemoteUserScriptFetcher.INVALID_HEADER_ERROR,
                parsedRunAt = null,
                matchCount = 0,
            )
        }

        return EditorValidationResult(
            displayName = parsed.displayName,
            isCompatible = parsed.isCompatible,
            parseError = null,
            parsedRunAt = parsed.runAt,
            matchCount = UserScriptHeaderExtractor.extractMatchPatterns(parsed.headers).size,
        )
    }

    private fun emitEffect(effect: TextFileEditorEffect) {
        _effects.emitBuffered(viewModelScope, effect)
    }

    private data class EditorValidationResult(
        val displayName: String?,
        val isCompatible: Boolean,
        val parseError: String?,
        val parsedRunAt: UserScriptRunAt?,
        val matchCount: Int,
    )

    companion object {
        const val EDITOR_VALIDATION_DEBOUNCE_MS: Long = 180L
    }
}
