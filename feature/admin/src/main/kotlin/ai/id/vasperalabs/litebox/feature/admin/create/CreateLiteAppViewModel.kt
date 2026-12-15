package ai.id.vasperalabs.litebox.feature.admin.create

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import ai.id.vasperalabs.litebox.core.database.LiteAppRepository
import ai.id.vasperalabs.litebox.core.database.SandboxPolicyRepository
import ai.id.vasperalabs.litebox.core.domain.emitBuffered
import ai.id.vasperalabs.litebox.core.domain.runCancellableCatching
import ai.id.vasperalabs.litebox.core.domain.sandbox.SandboxUiSnapshot
import ai.id.vasperalabs.litebox.core.domain.sandbox.SandboxUiSnapshotLoader
import ai.id.vasperalabs.litebox.core.model.BrowserDestination
import ai.id.vasperalabs.litebox.core.model.LiteAppLaunchRequest
import ai.id.vasperalabs.litebox.core.model.LiteAppValidators
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.prefs.PrefsRepository
import ai.id.vasperalabs.litebox.core.rustbridge.RustCoreBridge
import ai.id.vasperalabs.litebox.core.ui.icons.LiteAppIconStore
import ai.id.vasperalabs.litebox.feature.admin.AdminToastKey
import ai.id.vasperalabs.litebox.feature.admin.BiometricCapabilityGateway
import ai.id.vasperalabs.litebox.feature.admin.IconDecodeGateway
import ai.id.vasperalabs.litebox.feature.admin.ShortcutPinGateway
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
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
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import kotlin.coroutines.coroutineContext

/**
 * Dedicated ViewModel for `CreateLiteApp`: cancellable HTTP-first Rust metadata discovery,
 * icon/theme/sandbox/feed selection, duplicate-URL guard, and collision-free Lite-App creation.
 */
class CreateLiteAppViewModel(
    private val liteAppRepository: LiteAppRepository,
    private val prefsRepository: PrefsRepository,
    private val metadataDiscoverer: LiteAppMetadataDiscoverer,
    private val iconDecodeGateway: IconDecodeGateway,
    shortcutPinGateway: ShortcutPinGateway,
    filesDir: File,
    generateLiteAppKeyFn: (String) -> String = RustCoreBridge::generateLiteAppKey,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
    sandboxPolicyRepository: SandboxPolicyRepository? = null,
    private val biometricCapabilityGateway: BiometricCapabilityGateway? = null,
) : ViewModel() {
    private val _state = MutableStateFlow(CreateLiteAppUiState())
    val state: StateFlow<CreateLiteAppUiState> = _state.asStateFlow()

    private val _effects = Channel<CreateLiteAppEffect>(Channel.BUFFERED)
    val effects: Flow<CreateLiteAppEffect> = _effects.receiveAsFlow()

    private val persister = LiteAppCreationPersister(
        liteAppRepository = liteAppRepository,
        shortcutPinGateway = shortcutPinGateway,
        filesDir = filesDir,
        generateLiteAppKeyFn = generateLiteAppKeyFn,
        ioDispatcher = ioDispatcher,
        defaultDispatcher = defaultDispatcher,
    )
    private val sandboxSnapshotLoader = SandboxUiSnapshotLoader(
        liteAppRepository = liteAppRepository,
        sandboxPolicyRepository = sandboxPolicyRepository,
        ioDispatcher = ioDispatcher,
    )

    private var prepareMetadataJob: Job? = null
    private var discoverJob: Job? = null
    private var iconFetchJob: Job? = null
    private var saveJob: Job? = null
    private var refreshPersistenceJob: Job? = null

    private var formGeneration: Long = 0L
    private var userEditedName: Boolean = false
    private var userSelectedThemeColor: Boolean = false
    private var userPickedCustomIcon: Boolean = false
    private var userEditedHomePinInCurrentForm: Boolean = false
    private var pendingOpenAfterDuplicateConfirm: Boolean = false
    private var prefilledFeedUrl: String? = null
    private var prefilledCanonicalStartUrl: String? = null
    private var isStale: Boolean = false

    init {
        loadFormMetadataAsync(expectedGeneration = formGeneration)
    }

    /** Handles a typed user event from `CreateLiteAppScreen` or `CreateLiteAppModalContent`. */
    fun onEvent(event: CreateLiteAppEvent) {
        when (event) {
            is CreateLiteAppEvent.PrepareCreateForm -> handlePrepareCreateForm(event)
            is CreateLiteAppEvent.UpdateUrlInput -> handleUpdateUrlInput(event.url)
            CreateLiteAppEvent.DiscoverPageMetadata -> handleDiscoverPageMetadata()
            is CreateLiteAppEvent.UpdateNameInput -> handleUpdateNameInput(event.name)
            CreateLiteAppEvent.OpenThemeColorPicker ->
                _state.update { it.copy(activeModal = CreateLiteAppModal.ThemeColorPicker(hexInputError = null)) }
            is CreateLiteAppEvent.SelectThemeColorHex -> handleSelectThemeColorHex(event.hex)
            is CreateLiteAppEvent.ApplyCustomThemeColorHex -> handleApplyCustomThemeColorHex(event.rawHex)
            CreateLiteAppEvent.OpenSandboxPicker ->
                _state.update { it.copy(activeModal = CreateLiteAppModal.SandboxPicker) }
            is CreateLiteAppEvent.SelectSandbox -> handleSelectSandboxId(SandboxId.BuiltIn(event.sandbox))
            is CreateLiteAppEvent.SelectSandboxId -> handleSelectSandboxId(event.sandboxId)
            CreateLiteAppEvent.ToggleAddToHomeScreen -> handleToggleAddToHomeScreen()
            is CreateLiteAppEvent.SelectDiscoveredIcon -> handleSelectDiscoveredIcon(event.url)
            CreateLiteAppEvent.RequestPickLocalIcon -> emitEffect(CreateLiteAppEffect.LaunchLocalIconPicker)
            is CreateLiteAppEvent.OnLocalIconPicked -> handleOnLocalIconPicked(event.pngBytes)
            CreateLiteAppEvent.OnLocalIconPickFailed ->
                emitEffect(CreateLiteAppEffect.ShowToast(AdminToastKey.ICON_PICK_FAILED))
            CreateLiteAppEvent.ResetIconToMonogram -> handleResetIconToMonogram()
            is CreateLiteAppEvent.ToggleDiscoveredFeed -> handleToggleDiscoveredFeed(event.url)
            is CreateLiteAppEvent.SubmitCreate ->
                handleSubmitCreate(allowDuplicate = false, openAfterCreate = event.openAfterCreate)
            is CreateLiteAppEvent.ConfirmDuplicateCreateAnyway ->
                handleConfirmDuplicateCreateAnyway(openAfterCreate = event.openAfterCreate)
            is CreateLiteAppEvent.OpenExistingDuplicate -> handleOpenExistingDuplicate(event.liteAppKey)
            CreateLiteAppEvent.DismissModal -> handleDismissModal()
        }
    }

    /** Marks Create form sandbox metadata stale until the Create route becomes active again. */
    fun markStale() {
        isStale = true
    }

    /** Reloads sandbox metadata if previously marked stale while Create route was inactive. */
    fun refreshIfStale() {
        if (isStale) {
            isStale = false
            refreshFromPersistence()
        }
    }

    /** Refreshes sandbox labels and Multi-Profile containers on host `onStart()`, preserving draft inputs. */
    fun refreshOnHostStart() {
        isStale = false
        refreshFromPersistence()
    }

    /** Reloads sandbox labels and custom container profiles after sibling ViewModel changes. */
    fun refreshFromPersistence() {
        isStale = false
        refreshPersistenceJob?.cancel()
        val generationAtStart = formGeneration
        refreshPersistenceJob = viewModelScope.launch {
            val metadata = loadSandboxUiMetadataSafe()
            if (formGeneration == generationAtStart) {
                _state.update {
                    it.copy(
                        sandboxLabels = metadata.labelsBySandbox,
                        disabledSandboxes = metadata.disabledSandboxes,
                        customProfiles = metadata.customProfiles,
                        supportsMultiProfile = metadata.supportsMultiProfile,
                    )
                }
            }
        }
    }

    override fun onCleared() {
        super.onCleared()
        prepareMetadataJob?.cancel()
        discoverJob?.cancel()
        iconFetchJob?.cancel()
        saveJob?.cancel()
        refreshPersistenceJob?.cancel()
    }

    private fun handlePrepareCreateForm(event: CreateLiteAppEvent.PrepareCreateForm) {
        if (_state.value.isSaving) return
        formGeneration++
        prepareMetadataJob?.cancel()
        discoverJob?.cancel()
        discoverJob = null
        iconFetchJob?.cancel()
        iconFetchJob = null
        pendingOpenAfterDuplicateConfirm = false

        val prefilledName = event.prefillName?.trim().orEmpty()
        val prefilledUrl = event.prefillUrl?.trim().orEmpty()
        val prefilledColor = AdminUrlValidators.normalizeThemeColorHex(event.prefillThemeColorHex)
        val prefilledSearchUrl = persister.sanitizeOptionalSearchUrl(event.prefillSearchUrl)
        val sanitizedPrefillFeedUrl = persister.sanitizeOptionalFeedUrl(event.prefillFeedUrl)

        userEditedName = prefilledName.isNotEmpty()
        userSelectedThemeColor = prefilledColor != null
        userPickedCustomIcon = false
        userEditedHomePinInCurrentForm = false
        prefilledFeedUrl = sanitizedPrefillFeedUrl
        prefilledCanonicalStartUrl = prefilledUrl
            .takeIf { it.isNotEmpty() }
            ?.let { AdminUrlValidators.normalizeStartUrl(it).getOrNull() }
            ?.let { AdminUrlValidators.canonicalCompareUrl(it) }

        val current = _state.value
        _state.value = CreateLiteAppUiState(
            urlInput = prefilledUrl,
            nameInput = prefilledName,
            themeColorHex = prefilledColor,
            discoveredPageColorHex = null,
            selectedSandbox = Sandbox.DEFAULT,
            sandboxLabels = current.sandboxLabels,
            disabledSandboxes = current.disabledSandboxes,
            selectedSandboxId = SandboxId.BuiltIn(Sandbox.DEFAULT),
            customProfiles = current.customProfiles,
            supportsMultiProfile = current.supportsMultiProfile,
            addToHomeScreen = true,
            iconCandidates = emptyList(),
            selectedIconUrl = null,
            pendingIconPngBytes = null,
            discoveredFeeds = if (sanitizedPrefillFeedUrl != null) {
                listOf(DiscoveredFeedChoiceUi(url = sanitizedPrefillFeedUrl, selected = true))
            } else {
                emptyList()
            },
            prefilledSearchUrl = prefilledSearchUrl,
            isDiscovering = false,
            isSaving = false,
            discoveryNotice = null,
            urlError = null,
            nameError = null,
            activeModal = null,
        )

        loadFormMetadataAsync(expectedGeneration = formGeneration)
    }

    private fun loadFormMetadataAsync(expectedGeneration: Long) {
        prepareMetadataJob?.cancel()
        prepareMetadataJob = viewModelScope.launch {
            val metadata = loadSandboxUiMetadataSafe()
            val defaultPinEnabled = runCancellableCatching {
                prefsRepository.isCreateHomeScreenIcons()
            }.getOrDefault(true)
            if (formGeneration != expectedGeneration) return@launch
            _state.update { current ->
                current.copy(
                    sandboxLabels = metadata.labelsBySandbox,
                    disabledSandboxes = metadata.disabledSandboxes,
                    customProfiles = metadata.customProfiles,
                    supportsMultiProfile = metadata.supportsMultiProfile,
                    addToHomeScreen = if (userEditedHomePinInCurrentForm) {
                        current.addToHomeScreen
                    } else {
                        defaultPinEnabled
                    },
                )
            }
        }
    }

    private fun handleUpdateUrlInput(url: String) {
        discoverJob?.cancel()
        discoverJob = null
        iconFetchJob?.cancel()
        iconFetchJob = null
        pendingOpenAfterDuplicateConfirm = false
        _state.update { current ->
            current.copy(
                urlInput = url,
                isDiscovering = false,
                urlError = null,
                discoveryNotice = null,
                activeModal = if (current.activeModal is CreateLiteAppModal.ConfirmDuplicateUrl) {
                    null
                } else {
                    current.activeModal
                },
            )
        }
    }

    private fun handleDiscoverPageMetadata() {
        val current = _state.value
        if (current.isSaving) return

        discoverJob?.cancel()
        discoverJob = null
        iconFetchJob?.cancel()
        iconFetchJob = null

        val rawInput = current.urlInput
        val normalizedCheck = AdminUrlValidators.normalizeStartUrl(rawInput)
        if (normalizedCheck.isFailure) {
            _state.update {
                it.copy(
                    isDiscovering = false,
                    urlError = normalizedCheck.exceptionOrNull()?.message ?: INVALID_URL_ERROR,
                )
            }
            return
        }

        val generationAtStart = formGeneration
        _state.update {
            it.copy(
                isDiscovering = true,
                urlError = null,
                discoveryNotice = null,
            )
        }

        discoverJob = viewModelScope.launch {
            val outcome = runCancellableCatching {
                metadataDiscoverer.discover(rawInput)
            }.getOrElse { error ->
                val normalizedUrl = normalizedCheck.getOrDefault(rawInput.trim())
                val hostFallback = normalizedUrl.toHttpUrlOrNull()
                    ?.host
                    ?.removePrefix("[")
                    ?.removeSuffix("]")
                    ?.takeIf { it.isNotBlank() }
                    ?: normalizedUrl.ifBlank { "Lite-App" }
                DiscoveryOutcome.PartialOrFailed(
                    startUrl = normalizedUrl,
                    suggestedName = hostFallback,
                    errorMessage = error.message ?: error::class.simpleName ?: "Metadata parse error",
                )
            }
            coroutineContext.ensureActive()
            if (formGeneration != generationAtStart) return@launch
            applyDiscoveryOutcome(expectedRawInput = rawInput, outcome = outcome)
        }
    }

    private fun applyDiscoveryOutcome(
        expectedRawInput: String,
        outcome: DiscoveryOutcome,
    ) {
        when (outcome) {
            is DiscoveryOutcome.Discovered -> {
                _state.update { current ->
                    val nextUrl = if (current.urlInput == expectedRawInput) outcome.startUrl else current.urlInput
                    val shouldReplaceName = !userEditedName || current.nameInput.isBlank()
                    val nextName = if (shouldReplaceName) outcome.suggestedName else current.nameInput
                    val nextThemeColor = if (!userSelectedThemeColor) {
                        outcome.themeColorHex
                    } else {
                        current.themeColorHex
                    }
                    val keepCustomIcon = userPickedCustomIcon && current.pendingIconPngBytes != null
                    val validatedBestIconBytes = outcome.bestIconPngBytes
                        ?.takeIf(::isValidPngPayload)
                        ?.copyOf()
                    val nextSelectedIconUrl = if (keepCustomIcon) current.selectedIconUrl else outcome.bestIconUrl
                    val nextIconBytes = if (keepCustomIcon) {
                        current.pendingIconPngBytes
                    } else {
                        validatedBestIconBytes
                    }
                    val existingSelections = current.discoveredFeeds.associate { it.url to it.selected }
                    val preservedPrefillFeed = prefilledFeedUrl?.takeIf {
                        prefilledCanonicalStartUrl != null &&
                            AdminUrlValidators.canonicalCompareUrl(nextUrl) == prefilledCanonicalStartUrl
                    }
                    val mergedFeedUrls = (listOfNotNull(preservedPrefillFeed) + outcome.discoveredFeedUrls).distinct()
                    val nextFeeds = mergedFeedUrls.map { url ->
                        DiscoveredFeedChoiceUi(url = url, selected = existingSelections[url] ?: true)
                    }

                    current.copy(
                        urlInput = nextUrl,
                        nameInput = nextName,
                        nameError = if (shouldReplaceName) null else current.nameError,
                        themeColorHex = nextThemeColor,
                        discoveredPageColorHex = outcome.themeColorHex,
                        iconCandidates = outcome.iconCandidates,
                        selectedIconUrl = nextSelectedIconUrl,
                        pendingIconPngBytes = nextIconBytes,
                        discoveredFeeds = nextFeeds,
                        isDiscovering = false,
                        discoveryNotice = null,
                    )
                }
            }

            is DiscoveryOutcome.ManualOnly -> {
                val notice = when (outcome.reason) {
                    DiscoveryNotice.CLEARTEXT_HTTP_MANUAL_ONLY -> CLEARTEXT_DISCOVERY_NOTICE
                }
                _state.update { current ->
                    val nextUrl = if (current.urlInput == expectedRawInput) outcome.startUrl else current.urlInput
                    val shouldFillName = !userEditedName && current.nameInput.isBlank()
                    current.copy(
                        urlInput = nextUrl,
                        nameInput = if (shouldFillName) outcome.suggestedName else current.nameInput,
                        nameError = if (shouldFillName) null else current.nameError,
                        isDiscovering = false,
                        discoveryNotice = notice,
                    )
                }
            }

            is DiscoveryOutcome.PartialOrFailed -> {
                val notice = if (outcome.errorMessage.isBlank()) {
                    MANUAL_DISCOVERY_FALLBACK_NOTICE
                } else {
                    "Auto-discovery unavailable (${outcome.errorMessage}); fill details manually."
                }
                _state.update { current ->
                    val nextUrl = if (current.urlInput == expectedRawInput) outcome.startUrl else current.urlInput
                    val shouldFillName = !userEditedName && current.nameInput.isBlank()
                    current.copy(
                        urlInput = nextUrl,
                        nameInput = if (shouldFillName) outcome.suggestedName else current.nameInput,
                        nameError = if (shouldFillName) null else current.nameError,
                        isDiscovering = false,
                        discoveryNotice = notice,
                    )
                }
            }
        }
    }

    private fun handleUpdateNameInput(name: String) {
        userEditedName = name.isNotBlank()
        _state.update { it.copy(nameInput = name, nameError = null) }
    }

    private fun handleSelectThemeColorHex(hex: String?) {
        if (hex == null) {
            userSelectedThemeColor = true
            _state.update { it.copy(themeColorHex = null, activeModal = null) }
            return
        }
        val normalized = AdminUrlValidators.normalizeThemeColorHex(hex)
        if (normalized == null) {
            _state.update {
                it.copy(activeModal = CreateLiteAppModal.ThemeColorPicker(hexInputError = INVALID_THEME_HEX_ERROR))
            }
            return
        }
        userSelectedThemeColor = true
        _state.update { it.copy(themeColorHex = normalized, activeModal = null) }
    }

    private fun handleApplyCustomThemeColorHex(rawHex: String) {
        val normalized = AdminUrlValidators.normalizeThemeColorHex(rawHex)
        if (normalized == null) {
            _state.update {
                it.copy(activeModal = CreateLiteAppModal.ThemeColorPicker(hexInputError = INVALID_THEME_HEX_ERROR))
            }
            return
        }
        userSelectedThemeColor = true
        _state.update { it.copy(themeColorHex = normalized, activeModal = null) }
    }

    private fun handleSelectSandboxId(sandboxId: SandboxId) {
        val builtIn = (sandboxId as? SandboxId.BuiltIn)?.sandbox ?: Sandbox.DEFAULT
        _state.update {
            it.copy(
                selectedSandbox = builtIn,
                selectedSandboxId = sandboxId,
                activeModal = null,
            )
        }
    }

    private fun handleToggleAddToHomeScreen() {
        userEditedHomePinInCurrentForm = true
        _state.update { it.copy(addToHomeScreen = !it.addToHomeScreen) }
    }

    private fun handleSelectDiscoveredIcon(url: String) {
        val trimmedUrl = url.trim()
        if (!AdminUrlValidators.isAllowedHttpsOrLoopbackUrl(trimmedUrl)) {
            emitEffect(CreateLiteAppEffect.ShowToast(AdminToastKey.ICON_PICK_FAILED))
            return
        }
        val current = _state.value
        iconFetchJob?.cancel()
        val generationAtStart = formGeneration
        if (trimmedUrl != current.selectedIconUrl) {
            userPickedCustomIcon = false
            _state.update {
                it.copy(
                    selectedIconUrl = trimmedUrl,
                    pendingIconPngBytes = null,
                )
            }
        }
        iconFetchJob = viewModelScope.launch {
            val fetched = runCancellableCatching {
                withContext(ioDispatcher) { iconDecodeGateway.fetchRemoteIconPng(trimmedUrl) }.getOrThrow()
            }
            coroutineContext.ensureActive()
            if (formGeneration != generationAtStart || _state.value.selectedIconUrl != trimmedUrl) {
                return@launch
            }
            fetched.onSuccess { bytes ->
                if (isValidPngPayload(bytes)) {
                    userPickedCustomIcon = false
                    _state.update { it.copy(pendingIconPngBytes = bytes.copyOf()) }
                } else {
                    _state.update { it.copy(pendingIconPngBytes = null) }
                    emitEffect(CreateLiteAppEffect.ShowToast(AdminToastKey.ICON_PICK_FAILED))
                }
            }.onFailure {
                _state.update { it.copy(pendingIconPngBytes = null) }
                emitEffect(CreateLiteAppEffect.ShowToast(AdminToastKey.ICON_PICK_FAILED))
            }
        }
    }

    private fun handleOnLocalIconPicked(pngBytes: ByteArray) {
        if (!isValidPngPayload(pngBytes)) {
            emitEffect(CreateLiteAppEffect.ShowToast(AdminToastKey.ICON_PICK_FAILED))
            return
        }
        iconFetchJob?.cancel()
        iconFetchJob = null
        userPickedCustomIcon = true
        _state.update {
            it.copy(
                selectedIconUrl = null,
                pendingIconPngBytes = pngBytes.copyOf(),
            )
        }
    }

    private fun handleResetIconToMonogram() {
        iconFetchJob?.cancel()
        iconFetchJob = null
        userPickedCustomIcon = true
        _state.update {
            it.copy(
                selectedIconUrl = null,
                pendingIconPngBytes = null,
            )
        }
    }

    private fun handleToggleDiscoveredFeed(url: String) {
        _state.update { current ->
            val updatedFeeds = current.discoveredFeeds.map { choice ->
                if (choice.url == url) choice.copy(selected = !choice.selected) else choice
            }
            current.copy(discoveredFeeds = updatedFeeds)
        }
    }

    private fun handleConfirmDuplicateCreateAnyway(openAfterCreate: Boolean) {
        val shouldOpen = openAfterCreate || pendingOpenAfterDuplicateConfirm
        pendingOpenAfterDuplicateConfirm = false
        _state.update { it.copy(activeModal = null) }
        handleSubmitCreate(allowDuplicate = true, openAfterCreate = shouldOpen)
    }

    private fun handleOpenExistingDuplicate(liteAppKey: String) {
        pendingOpenAfterDuplicateConfirm = false
        _state.update { it.copy(activeModal = null) }
        emitEffect(
            CreateLiteAppEffect.LaunchLiteApp(
                LiteAppLaunchRequest(
                    liteAppKey = liteAppKey,
                    destination = BrowserDestination.WEB,
                ),
            ),
        )
    }

    private fun handleSubmitCreate(
        allowDuplicate: Boolean,
        openAfterCreate: Boolean,
    ) {
        val current = _state.value
        if (current.isSaving) return

        discoverJob?.cancel()
        discoverJob = null
        iconFetchJob?.cancel()
        iconFetchJob = null

        val nameError = validateLiteAppName(current.nameInput)
        val normalizedStartUrlResult = AdminUrlValidators.normalizeStartUrl(current.urlInput)
        val urlError = normalizedStartUrlResult.exceptionOrNull()?.message
            ?: normalizedStartUrlResult.getOrNull()
                ?.takeUnless { LiteAppValidators.isNavigableStartUrl(it) }
                ?.let { INVALID_URL_ERROR }

        if (nameError != null || urlError != null) {
            _state.update {
                it.copy(
                    isDiscovering = false,
                    nameError = nameError,
                    urlError = urlError,
                )
            }
            return
        }

        val trimmedName = current.nameInput.trim()
        val normalizedStartUrl = normalizedStartUrlResult.getOrThrow()
        val themeColorHex = AdminUrlValidators.normalizeThemeColorHex(current.themeColorHex)
        val validatedSearchUrl = persister.sanitizeOptionalSearchUrl(current.prefilledSearchUrl)
        val validatedFeeds = current.discoveredFeeds
            .filter { it.selected }
            .mapNotNull { persister.sanitizeOptionalFeedUrl(it.url) }
            .distinct()
        val iconBytesCopy = current.pendingIconPngBytes?.copyOf()

        _state.update {
            it.copy(
                isDiscovering = false,
                isSaving = true,
                urlError = null,
                nameError = null,
            )
        }

        saveJob?.cancel()
        saveJob = viewModelScope.launch {
            try {
                val existingApps = liteAppRepository.getAllLiteApps()
                if (!allowDuplicate) {
                    val canonicalTarget = AdminUrlValidators.canonicalCompareUrl(normalizedStartUrl)
                    val duplicate = existingApps.firstOrNull { app ->
                        AdminUrlValidators.canonicalCompareUrl(app.startUrl) == canonicalTarget
                    }
                    if (duplicate != null) {
                        pendingOpenAfterDuplicateConfirm = openAfterCreate
                        _state.update {
                            it.copy(
                                isSaving = false,
                                urlInput = normalizedStartUrl,
                                activeModal = CreateLiteAppModal.ConfirmDuplicateUrl(
                                    existingLiteAppKey = duplicate.key,
                                    existingName = duplicate.name,
                                    normalizedUrl = normalizedStartUrl,
                                ),
                            )
                        }
                        return@launch
                    }
                }

                val newApp = persister.createAndPersistNewLiteApp(
                    existingApps = existingApps,
                    name = trimmedName,
                    startUrl = normalizedStartUrl,
                    sandboxId = current.selectedSandboxId,
                    themeColorHex = themeColorHex,
                    searchUrl = validatedSearchUrl,
                    feedUrls = validatedFeeds,
                    iconPngBytes = iconBytesCopy,
                    shouldPinShortcut = current.addToHomeScreen,
                )

                _state.update { it.copy(isSaving = false) }
                emitEffect(CreateLiteAppEffect.NotifyHomeChanged)
                emitEffect(CreateLiteAppEffect.ShowToast(AdminToastKey.LITE_APP_CREATED, arg = newApp.name))
                if (openAfterCreate) {
                    emitEffect(
                        CreateLiteAppEffect.LaunchLiteApp(
                            LiteAppLaunchRequest(
                                liteAppKey = newApp.key,
                                destination = BrowserDestination.WEB,
                            ),
                        ),
                    )
                }
                emitEffect(CreateLiteAppEffect.NavigateBackToHome)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                _state.update { it.copy(isSaving = false) }
                emitEffect(CreateLiteAppEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
            }
        }
    }

    private fun handleDismissModal() {
        pendingOpenAfterDuplicateConfirm = false
        _state.update { it.copy(activeModal = null) }
    }

    private suspend fun loadSandboxUiMetadataSafe(): SandboxUiSnapshot =
        runCancellableCatching {
            sandboxSnapshotLoader.loadUiSnapshot(
                supportsMultiProfileProvider = {
                    biometricCapabilityGateway?.isMultiProfileSupported() ?: true
                },
            )
        }.getOrDefault(SandboxUiSnapshot())

    private fun validateLiteAppName(rawName: String): String? {
        val trimmed = rawName.trim()
        return when {
            trimmed.isEmpty() -> "Name cannot be blank"
            trimmed.length > MAX_LITE_APP_NAME_LENGTH -> "Name exceeds $MAX_LITE_APP_NAME_LENGTH characters"
            trimmed.any { it.isISOControl() } -> "Name cannot contain control characters"
            else -> null
        }
    }

    private fun isValidPngPayload(bytes: ByteArray): Boolean {
        if (bytes.size < PNG_MAGIC_HEADER.size || bytes.size.toLong() > LiteAppIconStore.MAX_ICON_BYTES) {
            return false
        }
        for (i in PNG_MAGIC_HEADER.indices) {
            if (bytes[i] != PNG_MAGIC_HEADER[i]) return false
        }
        return true
    }

    private fun emitEffect(effect: CreateLiteAppEffect) {
        _effects.emitBuffered(viewModelScope, effect)
    }

    private companion object {
        private const val MAX_LITE_APP_NAME_LENGTH: Int = 128

        private const val CLEARTEXT_DISCOVERY_NOTICE: String =
            "Cleartext HTTP auto-discovery is disabled; fill details manually."
        private const val MANUAL_DISCOVERY_FALLBACK_NOTICE: String =
            "Auto-discovery unavailable; fill details manually."
        private const val INVALID_URL_ERROR: String = "Enter a valid http:// or https:// URL"
        private const val INVALID_THEME_HEX_ERROR: String = "Enter a valid #RGB or #RRGGBB hex color"

        private val PNG_MAGIC_HEADER: ByteArray = byteArrayOf(
            0x89.toByte(),
            0x50,
            0x4E,
            0x47,
            0x0D,
            0x0A,
            0x1A,
            0x0A,
        )
    }
}
