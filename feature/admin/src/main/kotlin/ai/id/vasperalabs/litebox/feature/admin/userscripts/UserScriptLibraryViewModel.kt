package ai.id.vasperalabs.litebox.feature.admin.userscripts

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import ai.id.vasperalabs.litebox.core.domain.SerializedWriteQueue
import ai.id.vasperalabs.litebox.core.domain.emitBuffered
import ai.id.vasperalabs.litebox.core.domain.runCancellableCatching
import ai.id.vasperalabs.litebox.core.domain.userscripts.StoredUserScript
import ai.id.vasperalabs.litebox.core.domain.userscripts.UserScriptDiskStore
import ai.id.vasperalabs.litebox.core.model.UserScriptLibraryItem
import ai.id.vasperalabs.litebox.core.network.HttpFetcher
import ai.id.vasperalabs.litebox.core.prefs.PrefsRepository
import ai.id.vasperalabs.litebox.core.rustbridge.RustCoreBridge
import ai.id.vasperalabs.litebox.feature.admin.AdminToastKey
import ai.id.vasperalabs.litebox.feature.admin.create.AdminUrlValidators
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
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
import uniffi.litebox_core.UserScriptRecord
import kotlin.coroutines.coroutineContext

/**
 * Dedicated ViewModel for `UserScriptLibrary`: bundled + custom catalog loading, SHA-256/MD5
 * checksum verification via [RemoteUserScriptFetcher], preview-before-install, and disk-authoritative
 * install/reinstall status tracking.
 */
class UserScriptLibraryViewModel(
    private val userScriptDiskStore: UserScriptDiskStore,
    private val prefsRepository: PrefsRepository,
    private val httpFetcher: HttpFetcher,
    private val bundledLibraryJsonProvider: () -> String,
    private val parseUserscriptFn: suspend (String, String?) -> UserScriptRecord = RustCoreBridge::parseUserscript,
    verifyChecksumsFn: (ByteArray, String?, String?) -> Boolean = RustCoreBridge::verifyChecksums,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {
    private val _state = MutableStateFlow(UserScriptLibraryUiState())
    val state: StateFlow<UserScriptLibraryUiState> = _state.asStateFlow()

    private val _effects = Channel<UserScriptLibraryEffect>(Channel.BUFFERED)
    val effects: Flow<UserScriptLibraryEffect> = _effects.receiveAsFlow()

    private val remoteFetcher = RemoteUserScriptFetcher(
        httpFetcher = httpFetcher,
        parseUserscriptFn = parseUserscriptFn,
        verifyChecksumsFn = verifyChecksumsFn,
        ioDispatcher = ioDispatcher,
        defaultDispatcher = defaultDispatcher,
    )

    private val mutationQueue = SerializedWriteQueue(scope = viewModelScope)

    private var loadLibraryJob: Job? = null
    private var previewLibraryJob: Job? = null
    private var customCatalogJob: Job? = null
    private var refreshInstalledJob: Job? = null
    private var isStale: Boolean = false
    private var lastLoadedRevision: Long = userScriptDiskStore.mutationRevision.value

    /** Marks installed-status snapshot stale after sibling ViewModel disk mutations. */
    fun markStale() {
        isStale = true
    }

    /** Refreshes installed script status if marked stale or if [UserScriptDiskStore.mutationRevision] changed. */
    fun refreshIfStale() {
        if (isStale || lastLoadedRevision != userScriptDiskStore.mutationRevision.value) {
            isStale = false
            refreshFromPersistence()
        }
    }

    /** Refreshes installed status of loaded catalog items on host resume without resetting filters or modals. */
    fun refreshOnHostStart() {
        isStale = false
        refreshInstalledStatusIfLoaded()
    }

    /** Refreshes installed status of loaded catalog items after sibling persistence mutations. */
    fun refreshFromPersistence() {
        isStale = false
        refreshInstalledStatusIfLoaded()
    }

    /** Dismisses any active library modal and cancels in-flight preview/custom-catalog work cleanly. */
    fun dismissModal() {
        handleDismissModal()
    }

    /** Handles a typed user event from `UserScriptLibraryScreen` or `UserScriptLibraryModalContent`. */
    fun onEvent(event: UserScriptLibraryEvent) {
        when (event) {
            UserScriptLibraryEvent.DismissModal -> handleDismissModal()
            is UserScriptLibraryEvent.LoadLibrary -> handleLoadLibrary(forceNetwork = event.forceNetwork)
            is UserScriptLibraryEvent.SelectLibraryCategory -> handleSelectLibraryCategory(event.category)
            is UserScriptLibraryEvent.UpdateLibrarySearchQuery -> handleUpdateLibrarySearchQuery(event.query)
            is UserScriptLibraryEvent.PreviewLibraryScript -> handlePreviewLibraryScript(event.itemId)
            UserScriptLibraryEvent.ConfirmInstallLibraryScript -> handleConfirmInstallLibraryScript()
            UserScriptLibraryEvent.OpenCustomCatalogModal -> handleOpenCustomCatalogModal()
            is UserScriptLibraryEvent.UpdateCustomCatalogUrlDraft -> handleUpdateCustomCatalogUrlDraft(event.url)
            UserScriptLibraryEvent.SaveCustomCatalogUrl -> handleSaveCustomCatalogUrl()
            UserScriptLibraryEvent.ResetCustomCatalogUrl -> handleResetCustomCatalogUrl()
        }
    }

    override fun onCleared() {
        super.onCleared()
        loadLibraryJob?.cancel()
        loadLibraryJob = null
        previewLibraryJob?.cancel()
        previewLibraryJob = null
        customCatalogJob?.cancel()
        customCatalogJob = null
        refreshInstalledJob?.cancel()
        refreshInstalledJob = null
        mutationQueue.cancelAndClear()
    }

    private fun handleDismissModal() {
        customCatalogJob?.cancel()
        customCatalogJob = null
        previewLibraryJob?.cancel()
        previewLibraryJob = null
        _state.update { current ->
            current.copy(
                activeInstallId = null,
                activeModal = null,
            )
        }
    }

    private fun handleLoadLibrary(forceNetwork: Boolean) {
        loadLibraryJob?.cancel()
        _state.update { it.copy(isLoading = true) }

        loadLibraryJob = viewModelScope.launch {
            val configuredUrlRaw = runCancellableCatching {
                prefsRepository.getCustomUserScriptsLibraryUrl()?.trim()?.takeIf { it.isNotEmpty() }
            }.getOrNull()

            val validCustomUrl = configuredUrlRaw?.let { raw ->
                AdminUrlValidators.normalizeStartUrl(raw)
                    .getOrNull()
                    ?.takeIf { AdminUrlValidators.isAllowedHttpsOrLoopbackUrl(it) }
            }

            var usedCustomCatalog = false
            var bannerMessage: String? = null
            var resolvedItems: List<UserScriptLibraryItem>? = null

            if (configuredUrlRaw != null) {
                if (validCustomUrl == null) {
                    bannerMessage = "Custom catalog URL is invalid; showing bundled catalog."
                } else {
                    fetchAndParseCustomCatalog(
                        catalogUrl = validCustomUrl,
                        forceNetwork = forceNetwork,
                    ).onSuccess { fetchedItems ->
                        resolvedItems = fetchedItems
                        usedCustomCatalog = true
                    }.onFailure { err ->
                        val reason = err.message?.takeIf { it.isNotBlank() } ?: "Network error"
                        bannerMessage = "Could not load custom catalog ($reason); showing bundled catalog."
                    }
                }
            }

            if (resolvedItems == null) {
                resolvedItems = runCancellableCatching {
                    val rawBundled = withContext(ioDispatcher) { bundledLibraryJsonProvider() }
                    withContext(defaultDispatcher) {
                        UserScriptsCatalogParser.parseCatalogJson(rawBundled, isBundled = true)
                    }
                }.getOrElse {
                    _state.update { current ->
                        current.copy(
                            isLoading = false,
                            bannerMessage = "Unable to load UserScripts catalog.",
                        )
                    }
                    emitEffect(UserScriptLibraryEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                    return@launch
                }
            }

            mutationQueue.awaitIdle()
            val revisionSnapshot = userScriptDiskStore.mutationRevision.value
            val diskScripts = runCancellableCatching {
                userScriptDiskStore.listScripts()
            }.getOrDefault(emptyList())
            coroutineContext.ensureActive()

            lastLoadedRevision = revisionSnapshot
            val items = resolvedItems.orEmpty()
            val categories = items.map { it.category }.distinct()
            val mappedItems = items.map { item ->
                UserScriptLibraryItemUi(
                    item = item,
                    installedFileName = findInstalledFileName(item, diskScripts),
                )
            }

            _state.update { current ->
                val validCategory = current.selectedCategory?.takeIf { selected ->
                    categories.any { it.equals(selected, ignoreCase = true) }
                }
                val updatedModal = syncPreviewModalInstalledState(current.activeModal, mappedItems)
                current.copy(
                    isLoading = false,
                    items = mappedItems,
                    visibleItems = filterLibraryItems(mappedItems, validCategory, current.searchQuery),
                    categories = categories,
                    selectedCategory = validCategory,
                    customCatalogUrl = validCustomUrl ?: configuredUrlRaw,
                    usingCustomCatalog = usedCustomCatalog,
                    bannerMessage = bannerMessage,
                    activeModal = updatedModal,
                )
            }
        }
    }

    private fun refreshInstalledStatusIfLoaded() {
        if (_state.value.items.isEmpty()) return
        refreshInstalledJob?.cancel()
        refreshInstalledJob = viewModelScope.launch {
            mutationQueue.awaitIdle()
            val revisionSnapshot = userScriptDiskStore.mutationRevision.value
            val diskScripts = runCancellableCatching {
                userScriptDiskStore.listScripts()
            }.getOrDefault(emptyList())
            coroutineContext.ensureActive()
            applyInstalledDiskScripts(diskScripts, revisionSnapshot)
        }
    }

    private fun applyInstalledDiskScripts(
        diskScripts: List<StoredUserScript>,
        revisionSnapshot: Long,
    ) {
        lastLoadedRevision = revisionSnapshot
        _state.update { current ->
            if (current.items.isEmpty()) return@update current
            val refreshedItems = current.items.map { itemUi ->
                itemUi.copy(
                    installedFileName = findInstalledFileName(itemUi.item, diskScripts),
                )
            }
            val updatedModal = syncPreviewModalInstalledState(current.activeModal, refreshedItems)
            current.copy(
                items = refreshedItems,
                visibleItems = filterLibraryItems(
                    items = refreshedItems,
                    selectedCategory = current.selectedCategory,
                    searchQuery = current.searchQuery,
                ),
                activeModal = updatedModal,
            )
        }
    }

    private fun syncPreviewModalInstalledState(
        activeModal: UserScriptLibraryModal?,
        mappedItems: List<UserScriptLibraryItemUi>,
    ): UserScriptLibraryModal? {
        val preview = activeModal as? UserScriptLibraryModal.PreviewLibraryScript ?: return activeModal
        val matched = mappedItems.firstOrNull { it.item.id == preview.item.id } ?: return activeModal
        val nowInstalled = matched.installedFileName != null
        return if (nowInstalled != preview.isInstalled) {
            preview.copy(isInstalled = nowInstalled)
        } else {
            preview
        }
    }

    private suspend fun fetchAndParseCustomCatalog(
        catalogUrl: String,
        forceNetwork: Boolean,
    ): Result<List<UserScriptLibraryItem>> {
        val responseResult = withContext(ioDispatcher) {
            httpFetcher.fetchBytes(
                url = catalogUrl,
                forceNetwork = forceNetwork,
                userAgent = null,
                maxBytes = UserScriptsCatalogParser.MAX_USERSCRIPTS_CATALOG_BYTES,
            )
        }
        responseResult.exceptionOrNull()?.let { err ->
            if (err is CancellationException) throw err
            return Result.failure(err)
        }

        val response = responseResult.getOrThrow()
        if (response.statusCode !in 200..299) {
            return Result.failure(IllegalStateException("HTTP ${response.statusCode}"))
        }
        if (!AdminUrlValidators.isAllowedHttpsOrLoopbackUrl(response.finalUrl)) {
            return Result.failure(SecurityException("Redirected to disallowed URL scheme"))
        }
        if (response.bodyBytes.isEmpty()) {
            return Result.failure(IllegalStateException("Empty catalog response"))
        }
        if (response.bodyBytes.size.toLong() > UserScriptsCatalogParser.MAX_USERSCRIPTS_CATALOG_BYTES) {
            return Result.failure(
                IllegalStateException(
                    "Catalog exceeds ${UserScriptsCatalogParser.MAX_USERSCRIPTS_CATALOG_BYTES} bytes",
                ),
            )
        }

        return runCancellableCatching {
            withContext(defaultDispatcher) {
                val rawJson = RemoteUserScriptFetcher.decodeStrictUtf8(response.bodyBytes).getOrThrow()
                UserScriptsCatalogParser.parseCatalogJson(rawJson, isBundled = false)
            }
        }
    }

    private fun handleSelectLibraryCategory(category: String?) {
        _state.update { current ->
            current.copy(
                selectedCategory = category,
                visibleItems = filterLibraryItems(current.items, category, current.searchQuery),
            )
        }
    }

    private fun handleUpdateLibrarySearchQuery(query: String) {
        _state.update { current ->
            current.copy(
                searchQuery = query,
                visibleItems = filterLibraryItems(current.items, current.selectedCategory, query),
            )
        }
    }

    private fun handlePreviewLibraryScript(itemId: String) {
        if (_state.value.activeInstallId != null) return
        val itemUi = _state.value.items.firstOrNull { it.item.id == itemId } ?: return
        val item = itemUi.item

        val inlineSource = item.source
        if (inlineSource != null) {
            previewLibraryJob?.cancel()
            val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
                val currentJob = checkNotNull(coroutineContext[Job])
                try {
                    val byteSize = inlineSource.toByteArray(Charsets.UTF_8).size.toLong()
                    if (inlineSource.isBlank() || byteSize > UserScriptDiskStore.MAX_USERSCRIPT_BYTES) {
                        emitEffect(UserScriptLibraryEffect.ShowToast(AdminToastKey.USERSCRIPT_READ_FAILED))
                        return@launch
                    }
                    val parsed = runCancellableCatching {
                        withContext(defaultDispatcher) {
                            parseUserscriptFn(inlineSource, item.fileName)
                        }
                    }.getOrElse {
                        emitEffect(UserScriptLibraryEffect.ShowToast(AdminToastKey.USERSCRIPT_READ_FAILED))
                        return@launch
                    }
                    val installed = resolveAuthoritativeInstalled(itemUi)
                    coroutineContext.ensureActive()
                    if (previewLibraryJob !== currentJob) return@launch
                    setActiveModal(
                        UserScriptLibraryModal.PreviewLibraryScript(
                            item = item,
                            rawSource = inlineSource,
                            isCompatible = parsed.isCompatible,
                            isInstalled = installed,
                            isInstalling = false,
                            error = if (parsed.isCompatible) null else INCOMPATIBLE_SCRIPT_ERROR,
                        ),
                    )
                } finally {
                    if (previewLibraryJob === currentJob) {
                        previewLibraryJob = null
                    }
                }
            }
            previewLibraryJob = job
            job.start()
            return
        }

        val remoteUrl = item.url?.trim()?.takeIf { AdminUrlValidators.isAllowedHttpsOrLoopbackUrl(it) }
        if (remoteUrl == null) {
            emitEffect(UserScriptLibraryEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
            return
        }

        _state.update { it.copy(activeInstallId = item.id) }
        previewLibraryJob?.cancel()
        val job = viewModelScope.launch(start = CoroutineStart.LAZY) {
            val currentJob = checkNotNull(coroutineContext[Job])
            try {
                val outcome = remoteFetcher.fetchAndDecode(
                    url = remoteUrl,
                    forceNetwork = false,
                    suggestedFileName = item.fileName,
                    sha256 = item.sha256,
                    md5 = item.md5,
                )
                val installed = resolveAuthoritativeInstalled(itemUi)
                coroutineContext.ensureActive()
                if (previewLibraryJob !== currentJob) return@launch
                when (outcome) {
                    is RemoteScriptFetchOutcome.Success -> {
                        setActiveModal(
                            UserScriptLibraryModal.PreviewLibraryScript(
                                item = item,
                                rawSource = outcome.rawSource,
                                isCompatible = outcome.parsed.isCompatible,
                                isInstalled = installed,
                                isInstalling = false,
                                error = if (outcome.parsed.isCompatible) null else INCOMPATIBLE_SCRIPT_ERROR,
                            ),
                        )
                    }
                    is RemoteScriptFetchOutcome.Failure -> {
                        emitEffect(UserScriptLibraryEffect.ShowToast(outcome.toastKey))
                    }
                }
            } finally {
                if (previewLibraryJob === currentJob) {
                    previewLibraryJob = null
                    _state.update { current ->
                        if (current.activeInstallId == item.id) current.copy(activeInstallId = null) else current
                    }
                }
            }
        }
        previewLibraryJob = job
        job.start()
    }

    private suspend fun resolveAuthoritativeInstalled(itemUi: UserScriptLibraryItemUi): Boolean {
        val currentRevision = userScriptDiskStore.mutationRevision.value
        if (currentRevision == lastLoadedRevision) {
            return itemUi.installedFileName != null
        }
        val diskScripts = runCancellableCatching { userScriptDiskStore.listScripts() }.getOrDefault(emptyList())
        return findInstalledFileName(itemUi.item, diskScripts) != null
    }

    private fun handleConfirmInstallLibraryScript() {
        val modal = _state.value.activeModal as? UserScriptLibraryModal.PreviewLibraryScript ?: return
        if (modal.isInstalling) return
        if (!modal.isCompatible) {
            setActiveModal(modal.copy(error = modal.error ?: INCOMPATIBLE_SCRIPT_ERROR))
            emitEffect(UserScriptLibraryEffect.ShowToast(AdminToastKey.USERSCRIPT_INCOMPATIBLE))
            return
        }

        setActiveModal(modal.copy(isInstalling = true, error = null))
        _state.update { it.copy(activeInstallId = modal.item.id) }

        mutationQueue.enqueue {
            try {
                val outcome = runCancellableCatching {
                    val parsedCheck = withContext(defaultDispatcher) {
                        parseUserscriptFn(modal.rawSource, modal.item.fileName)
                    }
                    if (!parsedCheck.isCompatible) {
                        return@runCancellableCatching InstallSaveOutcome.Incompatible
                    }

                    val diskScripts = userScriptDiskStore.listScripts()
                    val existingFileName = findInstalledFileName(modal.item, diskScripts)
                    val saved = if (existingFileName != null) {
                        // Reinstall preserves the on-disk filename and existing LiteAppUserScript attachments.
                        userScriptDiskStore.overwriteScript(
                            fileName = existingFileName,
                            rawSource = modal.rawSource,
                        ).getOrThrow()
                    } else {
                        // Fresh library install preserves the curated catalog slug filename.
                        userScriptDiskStore.saveScript(
                            rawSource = modal.rawSource,
                            suggestedFileName = modal.item.fileName,
                            overwriteExisting = false,
                            preferSuggestedFileName = true,
                        ).getOrThrow()
                    }
                    val updatedRevision = userScriptDiskStore.mutationRevision.value
                    val updatedDiskScripts = userScriptDiskStore.listScripts()
                    InstallSaveOutcome.Saved(saved, updatedDiskScripts, updatedRevision)
                }

                outcome.onSuccess { result ->
                    when (result) {
                        is InstallSaveOutcome.Saved -> {
                            applyInstalledDiskScripts(result.diskScripts, result.revision)
                            if (_state.value.activeModal is UserScriptLibraryModal.PreviewLibraryScript) {
                                setActiveModal(null)
                            }
                            emitEffect(UserScriptLibraryEffect.NotifyScriptsChanged)
                            emitEffect(
                                UserScriptLibraryEffect.ShowToast(
                                    key = AdminToastKey.USERSCRIPT_INSTALLED,
                                    arg = modal.item.name,
                                ),
                            )
                        }
                        InstallSaveOutcome.Incompatible -> {
                            updateActiveModal { current ->
                                (current as? UserScriptLibraryModal.PreviewLibraryScript)?.copy(
                                    isCompatible = false,
                                    isInstalling = false,
                                    error = INCOMPATIBLE_SCRIPT_ERROR,
                                ) ?: current
                            }
                            emitEffect(UserScriptLibraryEffect.ShowToast(AdminToastKey.USERSCRIPT_INCOMPATIBLE))
                        }
                    }
                }.onFailure { err ->
                    updateActiveModal { current ->
                        (current as? UserScriptLibraryModal.PreviewLibraryScript)?.copy(
                            isInstalling = false,
                            error = err.message ?: DEFAULT_SAVE_ERROR,
                        ) ?: current
                    }
                    emitEffect(UserScriptLibraryEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                }
            } finally {
                _state.update { current ->
                    if (current.activeInstallId == modal.item.id) {
                        current.copy(activeInstallId = null)
                    } else {
                        current
                    }
                }
            }
        }
    }

    private fun handleOpenCustomCatalogModal() {
        setActiveModal(
            UserScriptLibraryModal.CustomUserScriptCatalogUrl(
                draftUrl = _state.value.customCatalogUrl.orEmpty(),
                error = null,
                isValidating = false,
            ),
        )
    }

    private fun handleUpdateCustomCatalogUrlDraft(url: String) {
        updateActiveModal { modal ->
            val current = modal as? UserScriptLibraryModal.CustomUserScriptCatalogUrl
                ?: return@updateActiveModal modal
            current.copy(draftUrl = url, error = null)
        }
    }

    private fun handleSaveCustomCatalogUrl() {
        val modal = _state.value.activeModal as? UserScriptLibraryModal.CustomUserScriptCatalogUrl ?: return
        if (modal.isValidating) return

        val normalized = AdminUrlValidators.normalizeStartUrl(modal.draftUrl).getOrElse { err ->
            setActiveModal(modal.copy(error = err.message ?: INVALID_URL_ERROR))
            return
        }
        if (!AdminUrlValidators.isAllowedHttpsOrLoopbackUrl(normalized)) {
            setActiveModal(modal.copy(error = RemoteUserScriptFetcher.HTTPS_OR_LOOPBACK_ERROR))
            return
        }

        setActiveModal(modal.copy(error = null, isValidating = true))
        customCatalogJob?.cancel()
        customCatalogJob = viewModelScope.launch {
            val saved = runCancellableCatching {
                prefsRepository.setCustomUserScriptsLibraryUrl(normalized)
            }
            coroutineContext.ensureActive()
            val latestModal = _state.value.activeModal as? UserScriptLibraryModal.CustomUserScriptCatalogUrl
                ?: return@launch
            saved.onSuccess {
                setActiveModal(null)
                emitEffect(UserScriptLibraryEffect.ShowToast(AdminToastKey.CATALOG_UPDATED))
                handleLoadLibrary(forceNetwork = true)
            }.onFailure {
                setActiveModal(
                    latestModal.copy(
                        error = "Unable to save catalog URL.",
                        isValidating = false,
                    ),
                )
            }
        }
    }

    private fun handleResetCustomCatalogUrl() {
        customCatalogJob?.cancel()
        customCatalogJob = viewModelScope.launch {
            val cleared = runCancellableCatching {
                prefsRepository.setCustomUserScriptsLibraryUrl(null)
            }
            coroutineContext.ensureActive()
            cleared.onSuccess {
                if (_state.value.activeModal is UserScriptLibraryModal.CustomUserScriptCatalogUrl) {
                    setActiveModal(null)
                }
                emitEffect(UserScriptLibraryEffect.ShowToast(AdminToastKey.CATALOG_RESET))
                handleLoadLibrary(forceNetwork = false)
            }.onFailure {
                emitEffect(UserScriptLibraryEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
            }
        }
    }

    private fun findInstalledFileName(
        item: UserScriptLibraryItem,
        diskScripts: List<StoredUserScript>,
    ): String? {
        val byFileName = diskScripts.firstOrNull {
            it.fileName.equals(item.fileName, ignoreCase = true)
        }?.fileName
        if (byFileName != null) return byFileName

        val trimmedName = item.name.trim()
        if (trimmedName.isEmpty()) return null
        return diskScripts.firstOrNull {
            it.record.displayName.trim().equals(trimmedName, ignoreCase = true)
        }?.fileName
    }

    private fun filterLibraryItems(
        items: List<UserScriptLibraryItemUi>,
        selectedCategory: String?,
        searchQuery: String,
    ): List<UserScriptLibraryItemUi> {
        val trimmedQuery = searchQuery.trim()
        if (selectedCategory == null && trimmedQuery.isEmpty()) {
            return items
        }
        return items.filter { entry ->
            val matchesCategory = selectedCategory == null ||
                entry.item.category.equals(selectedCategory, ignoreCase = true)
            val matchesQuery = trimmedQuery.isEmpty() ||
                entry.item.name.contains(trimmedQuery, ignoreCase = true) ||
                entry.item.description.contains(trimmedQuery, ignoreCase = true) ||
                entry.item.fileName.contains(trimmedQuery, ignoreCase = true) ||
                entry.item.author?.contains(trimmedQuery, ignoreCase = true) == true ||
                entry.item.matchSummary.contains(trimmedQuery, ignoreCase = true)
            matchesCategory && matchesQuery
        }
    }

    private fun setActiveModal(modal: UserScriptLibraryModal?) {
        _state.update { current ->
            if (current.activeModal == modal) current else current.copy(activeModal = modal)
        }
    }

    private inline fun updateActiveModal(
        crossinline transform: (UserScriptLibraryModal?) -> UserScriptLibraryModal?,
    ) {
        _state.update { current ->
            val next = transform(current.activeModal)
            if (next == current.activeModal) current else current.copy(activeModal = next)
        }
    }

    private fun emitEffect(effect: UserScriptLibraryEffect) {
        _effects.emitBuffered(viewModelScope, effect)
    }

    private sealed interface InstallSaveOutcome {
        data class Saved(
            val saved: StoredUserScript,
            val diskScripts: List<StoredUserScript>,
            val revision: Long,
        ) : InstallSaveOutcome

        data object Incompatible : InstallSaveOutcome
    }

    companion object {
        private const val INVALID_URL_ERROR: String = "Enter a valid URL"
        private const val INCOMPATIBLE_SCRIPT_ERROR: String =
            "Incompatible UserScript: @require and non-'none' @grant are unsupported"
        private const val DEFAULT_SAVE_ERROR: String = "Unable to save UserScript"
    }
}
