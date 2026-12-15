package ai.id.vasperalabs.litebox.feature.admin.useragent

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import ai.id.vasperalabs.litebox.core.database.DomainUserAgentRuleRepository
import ai.id.vasperalabs.litebox.core.database.LiteAppRepository
import ai.id.vasperalabs.litebox.core.database.UserAgentPresetRepository
import ai.id.vasperalabs.litebox.core.domain.SerializedWriteQueue
import ai.id.vasperalabs.litebox.core.domain.emitBuffered
import ai.id.vasperalabs.litebox.core.domain.runCancellableCatching
import ai.id.vasperalabs.litebox.core.model.CoreWebViewSettings
import ai.id.vasperalabs.litebox.core.model.DEFAULT_LITE_APP_KEY
import ai.id.vasperalabs.litebox.core.model.DomainUserAgentRule
import ai.id.vasperalabs.litebox.core.model.UserAgentPreset
import ai.id.vasperalabs.litebox.core.prefs.PrefsRepository
import ai.id.vasperalabs.litebox.core.rustbridge.RustCoreBridge
import ai.id.vasperalabs.litebox.feature.admin.AdminToastKey
import ai.id.vasperalabs.litebox.feature.admin.UserAgentConfigTransferGateway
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
import uniffi.litebox_core.UserAgentResolution
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

/**
 * ViewModel owning the Admin User-Agent & Domain Rules Hub (`UserAgentSettings`):
 * global default UA/Desktop Mode, OAuth compatibility, per-domain rules CRUD, remote
 * preset catalog sync, custom preset CRUD with cross-app propagation, and SAF JSON backup/restore.
 */
class UserAgentAdminViewModel(
    private val liteAppRepository: LiteAppRepository,
    private val userAgentPresetRepository: UserAgentPresetRepository,
    private val prefsRepository: PrefsRepository,
    private val backupTransferGateway: UserAgentConfigTransferGateway,
    private val syncUserAgentsNowFn: suspend () -> Result<Unit> = { Result.success(Unit) },
    private val seedBundledUserAgentsIfEmptyFn: suspend () -> Unit = {},
    private val chromeMajorVersionProvider: () -> String = { UserAgentAdminUiState.DEFAULT_CHROME_MAJOR_VERSION },
    private val resolveUserAgentFn: (String, String?, Boolean) -> UserAgentResolution = RustCoreBridge::resolveUserAgent,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val clock: () -> Long = System::currentTimeMillis,
    private val domainUserAgentRuleRepository: DomainUserAgentRuleRepository? = null,
    private val ensureMigratedFn: (suspend () -> Unit)? = null,
) : ViewModel() {
    private val _state = MutableStateFlow(
        UserAgentAdminUiState(
            chromeMajorVersion = UserAgentAdminUiState.DEFAULT_CHROME_MAJOR_VERSION,
        ),
    )
    val state: StateFlow<UserAgentAdminUiState> = _state.asStateFlow()

    private val _effects = Channel<UserAgentAdminEffect>(Channel.BUFFERED)
    val effects: Flow<UserAgentAdminEffect> = _effects.receiveAsFlow()

    private var pendingSnapshotReload: Boolean = false
    private var droppedFlowEmissionWhileDraining: Boolean = false
    private val persistenceQueue: SerializedWriteQueue = SerializedWriteQueue(
        scope = viewModelScope,
        context = ioDispatcher,
        pollIdleStepLocked = { _ ->
            val reload = pendingSnapshotReload
            val resyncFlow = !reload && droppedFlowEmissionWhileDraining
            pendingSnapshotReload = false
            droppedFlowEmissionWhileDraining = false
            when {
                reload -> suspend { reloadLatestSnapshotIntoState() }
                resyncFlow -> suspend { resyncFlowSnapshotsFromDb() }
                else -> null
            }
        },
        hasPendingExtraLocked = { pendingSnapshotReload },
        hasIdleWorkLocked = { pendingSnapshotReload || droppedFlowEmissionWhileDraining },
        onClearLocked = {
            pendingSnapshotReload = false
            droppedFlowEmissionWhileDraining = false
        },
    )
    private val mutationCounter = AtomicLong(0L)
    private var enterJob: Job? = null
    private var isStale: Boolean = false

    private val domainRulesCoordinator: DomainUserAgentRulesCoordinator = DomainUserAgentRulesCoordinator(
        scope = viewModelScope,
        prefsRepository = prefsRepository,
        domainUserAgentRuleRepository = domainUserAgentRuleRepository,
        state = _state,
        emitEffect = ::emitEffect,
        bumpMutation = { mutationCounter.incrementAndGet() },
        enqueuePersistenceWrite = ::enqueuePersistenceWrite,
        runMigrationSafely = { presetCoordinator.runMigrationSafely() },
        reloadLatestSnapshotIntoState = ::reloadLatestSnapshotIntoState,
    )

    private val presetCoordinator: AdminUserAgentPresetCoordinator = AdminUserAgentPresetCoordinator(
        scope = viewModelScope,
        liteAppRepository = liteAppRepository,
        userAgentPresetRepository = userAgentPresetRepository,
        domainUserAgentRuleRepository = domainUserAgentRuleRepository,
        ensureMigratedFn = ensureMigratedFn,
        chromeMajorVersionProvider = chromeMajorVersionProvider,
        resolveUserAgentFn = resolveUserAgentFn,
        defaultDispatcher = defaultDispatcher,
        state = _state,
        emitEffect = ::emitEffect,
        bumpMutation = { mutationCounter.incrementAndGet() },
        enqueuePersistenceWrite = ::enqueuePersistenceWrite,
        getAllDomainRulesFromSource = domainRulesCoordinator::getAllDomainRulesFromSource,
        reloadLatestSnapshotIntoState = ::reloadLatestSnapshotIntoState,
    )

    private val catalogSyncCoordinator: UserAgentCatalogSyncCoordinator = UserAgentCatalogSyncCoordinator(
        scope = viewModelScope,
        userAgentPresetRepository = userAgentPresetRepository,
        prefsRepository = prefsRepository,
        syncUserAgentsNowFn = syncUserAgentsNowFn,
        ioDispatcher = ioDispatcher,
        clock = clock,
        state = _state,
        emitEffect = ::emitEffect,
        bumpMutation = { mutationCounter.incrementAndGet() },
        awaitPendingPersistenceWrites = ::awaitPendingPersistenceWrites,
        awaitQueuedWrite = ::awaitQueuedWrite,
    )

    private val backupTransferCoordinator: UserAgentBackupTransferCoordinator = UserAgentBackupTransferCoordinator(
        scope = viewModelScope,
        liteAppRepository = liteAppRepository,
        userAgentPresetRepository = userAgentPresetRepository,
        prefsRepository = prefsRepository,
        backupTransferGateway = backupTransferGateway,
        ioDispatcher = ioDispatcher,
        defaultDispatcher = defaultDispatcher,
        clock = clock,
        state = _state,
        emitEffect = ::emitEffect,
        awaitPendingPersistenceWrites = ::awaitPendingPersistenceWrites,
        awaitQueuedWrite = { block -> persistenceQueue.enqueueAndAwait(block) },
        runMigrationSafely = { presetCoordinator.runMigrationSafely() },
        getAllDomainRulesFromSource = domainRulesCoordinator::getAllDomainRulesFromSource,
        mergeImportedDomainRulesInSource = domainRulesCoordinator::mergeImportedDomainRulesInSource,
        resolveChromeMajorVersionSafe = presetCoordinator::resolveChromeMajorVersionSafe,
        resolveUserAgentPreviewSafe = presetCoordinator::resolveUserAgentPreviewSafe,
        onRestoredStateCommitted = { defaultSettings, oauthCompat ->
            presetCoordinator.defaultBaseSettings = defaultSettings
            domainRulesCoordinator.lastPersistedOAuthCompat = oauthCompat
        },
    )

    init {
        _state.update { it.copy(chromeMajorVersion = presetCoordinator.resolveChromeMajorVersionSafe()) }
        viewModelScope.launch {
            userAgentPresetRepository.observeAllPresets().collect { presets ->
                if (canApplyFlowEmissionOrMarkDropped()) {
                    _state.update { it.copy(presets = presets) }
                }
            }
        }
        viewModelScope.launch {
            domainRulesCoordinator.observeDomainRulesSource().collect { rules ->
                if (canApplyFlowEmissionOrMarkDropped()) {
                    _state.update { it.copy(domainRules = rules) }
                }
            }
        }
        viewModelScope.launch {
            prefsRepository.observeOAuthUaCompatEnabled().collect { enabled ->
                domainRulesCoordinator.lastPersistedOAuthCompat = enabled
                if (canApplyFlowEmissionOrMarkDropped()) {
                    _state.update { it.copy(oauthUaCompatEnabled = enabled) }
                }
            }
        }
    }

    /** Marks User-Agent admin state stale after sibling ViewModel persistence changes until the route becomes active. */
    fun markStale() {
        isStale = true
    }

    /** Reloads persisted state if previously marked stale while User-Agent Settings was inactive. */
    fun refreshIfStale() {
        if (isStale) {
            isStale = false
            refreshFromPersistence()
        }
    }

    /** Seeds bundled presets if empty and loads defaults, preview, OAuth compat, rules, catalog, and presets. */
    fun onEnterScreen() {
        isStale = false
        loadSnapshot()
    }

    /** Refreshes persisted state on host resume without clobbering active modals. */
    fun refreshOnHostStart() {
        isStale = false
        loadSnapshot()
    }

    /** Reloads persisted state after sibling ViewModel mutations. */
    fun refreshFromPersistence() {
        isStale = false
        loadSnapshot()
    }

    /** Handles a typed user or SAF-launcher event for the Admin User-Agent Hub. */
    fun onEvent(event: UserAgentAdminEvent) {
        when (event) {
            UserAgentAdminEvent.DismissModal -> handleDismissModal()
            is UserAgentAdminEvent.SelectDefaultUserAgent ->
                presetCoordinator.handleSelectDefaultUserAgent(event.userAgent)
            is UserAgentAdminEvent.SetDefaultDesktopMode ->
                presetCoordinator.handleSetDefaultDesktopMode(event.enabled)
            is UserAgentAdminEvent.SetOAuthUaCompatEnabled ->
                domainRulesCoordinator.handleSetOAuthUaCompatEnabled(event.enabled)
            UserAgentAdminEvent.OpenAddDomainRuleModal -> domainRulesCoordinator.handleOpenAddDomainRuleModal()
            is UserAgentAdminEvent.OpenEditDomainRuleModal ->
                domainRulesCoordinator.handleOpenEditDomainRuleModal(event.rule)
            is UserAgentAdminEvent.UpdateDomainRuleFields -> domainRulesCoordinator.handleUpdateDomainRuleFields(
                hostPattern = event.hostPattern,
                userAgent = event.userAgent,
                enabled = event.enabled,
            )
            UserAgentAdminEvent.SubmitDomainRule -> domainRulesCoordinator.handleSubmitDomainRule()
            is UserAgentAdminEvent.ToggleDomainRuleEnabled -> domainRulesCoordinator.handleToggleDomainRuleEnabled(
                hostPattern = event.hostPattern,
                enabled = event.enabled,
            )
            is UserAgentAdminEvent.RequestDeleteDomainRule ->
                domainRulesCoordinator.handleRequestDeleteDomainRule(event.rule)
            is UserAgentAdminEvent.ConfirmDeleteDomainRule ->
                domainRulesCoordinator.handleConfirmDeleteDomainRule(event.rule)
            UserAgentAdminEvent.SyncCatalogNow -> catalogSyncCoordinator.handleSyncCatalogNow()
            UserAgentAdminEvent.OpenCustomCatalogUrlModal -> catalogSyncCoordinator.handleOpenCustomCatalogUrlModal()
            is UserAgentAdminEvent.UpdateCustomCatalogUrlDraft ->
                catalogSyncCoordinator.handleUpdateCustomCatalogUrlDraft(event.url)
            UserAgentAdminEvent.SubmitCustomCatalogUrl -> catalogSyncCoordinator.handleSubmitCustomCatalogUrl()
            UserAgentAdminEvent.ResetCustomCatalogToBundled ->
                catalogSyncCoordinator.handleResetCustomCatalogToBundled()
            is UserAgentAdminEvent.SelectCategory -> _state.update { it.copy(selectedCategory = event.category) }
            is UserAgentAdminEvent.UpdateSearchQuery -> _state.update { it.copy(searchQuery = event.query) }
            UserAgentAdminEvent.OpenAddUserAgentPresetModal -> presetCoordinator.handleOpenAddUserAgentPresetModal()
            is UserAgentAdminEvent.OpenEditUserAgentPresetModal ->
                presetCoordinator.handleOpenEditUserAgentPresetModal(event.preset)
            is UserAgentAdminEvent.UpdateUserAgentPresetFields ->
                presetCoordinator.handleUpdateUserAgentPresetFields(
                    title = event.title,
                    userAgent = event.userAgent,
                )
            UserAgentAdminEvent.SubmitUserAgentPreset -> presetCoordinator.handleSubmitUserAgentPreset()
            is UserAgentAdminEvent.RequestDeleteUserAgentPreset ->
                presetCoordinator.handleRequestDeleteUserAgentPreset(event.preset)
            is UserAgentAdminEvent.ConfirmDeleteUserAgentPreset ->
                presetCoordinator.handleConfirmDeleteUserAgentPreset(event.preset)
            UserAgentAdminEvent.RequestExportConfig -> backupTransferCoordinator.handleRequestExportConfig()
            is UserAgentAdminEvent.OnExportUriSelected ->
                backupTransferCoordinator.handleExportUriSelected(event.uriString)
            UserAgentAdminEvent.RequestImportConfig -> backupTransferCoordinator.handleRequestImportConfig()
            is UserAgentAdminEvent.OnImportUriSelected ->
                backupTransferCoordinator.handleImportUriSelected(event.uriString)
        }
    }

    override fun onCleared() {
        super.onCleared()
        enterJob?.cancel()
        enterJob = null
        presetCoordinator.cancelAll()
        domainRulesCoordinator.cancelAll()
        catalogSyncCoordinator.cancelAll()
        backupTransferCoordinator.cancelAll()
        persistenceQueue.cancelAndClear()
    }

    private fun handleDismissModal() {
        domainRulesCoordinator.cancelSaveJob()
        presetCoordinator.cancelDeleteCountJob()
        _state.update { it.copy(activeModal = null) }
    }

    private fun loadSnapshot() {
        enterJob?.cancel()
        enterJob = viewModelScope.launch {
            awaitPendingPersistenceWrites()
            val snapshotResult = runCancellableCatching {
                val chromeMajor = presetCoordinator.resolveChromeMajorVersionSafe()
                val loaded = withContext(ioDispatcher) {
                    presetCoordinator.runMigrationSafely()
                    if (userAgentPresetRepository.getBundledPresetCount() == 0) {
                        seedBundledUserAgentsIfEmptyFn()
                    }
                    val defaultSettings = liteAppRepository.getSettings(DEFAULT_LITE_APP_KEY)
                    val presets = userAgentPresetRepository.getAllPresets()
                    val domainRules = domainRulesCoordinator.getAllDomainRulesFromSource()
                    val oauthCompat = prefsRepository.isOAuthUaCompatEnabled()
                    val customCatalogUrl = prefsRepository.getCustomUserAgentsUrl()
                    val lastSyncedMs = prefsRepository.getUserAgentPresetsLastSyncedMs()
                    LoadedSnapshot(
                        defaultSettings = defaultSettings,
                        presets = presets,
                        domainRules = domainRules,
                        oauthUaCompatEnabled = oauthCompat,
                        customCatalogUrl = customCatalogUrl,
                        lastSyncedMs = lastSyncedMs,
                        chromeMajorVersion = chromeMajor,
                    )
                }
                val preview = presetCoordinator.resolveUserAgentPreviewSafe(
                    chromeMajor = loaded.chromeMajorVersion,
                    userAgentSetting = loaded.defaultSettings.userAgent,
                    desktopMode = loaded.defaultSettings.desktopMode,
                )
                loaded to preview
            }
            coroutineContext.ensureActive()

            snapshotResult.onSuccess { (snapshot, preview) ->
                val pendingWrites = persistenceQueue.hasPending()
                if (!pendingWrites) {
                    presetCoordinator.defaultBaseSettings = snapshot.defaultSettings
                    domainRulesCoordinator.lastPersistedOAuthCompat = snapshot.oauthUaCompatEnabled
                }
                _state.update { current ->
                    val keepCatalog = current.isSyncingCatalog || catalogSyncCoordinator.isSyncActive()
                    current.copy(
                        isLoading = false,
                        defaultUserAgent = if (pendingWrites) current.defaultUserAgent else snapshot.defaultSettings.userAgent,
                        defaultDesktopMode = if (pendingWrites) current.defaultDesktopMode else snapshot.defaultSettings.desktopMode,
                        preview = if (pendingWrites) current.preview else preview,
                        chromeMajorVersion = snapshot.chromeMajorVersion,
                        oauthUaCompatEnabled = if (pendingWrites) current.oauthUaCompatEnabled else snapshot.oauthUaCompatEnabled,
                        domainRules = if (pendingWrites) current.domainRules else snapshot.domainRules,
                        presets = if (pendingWrites || keepCatalog) current.presets else snapshot.presets,
                        customCatalogUrl = if (pendingWrites || keepCatalog) current.customCatalogUrl else snapshot.customCatalogUrl,
                        lastSyncedMs = if (pendingWrites || keepCatalog) current.lastSyncedMs else snapshot.lastSyncedMs,
                    )
                }
            }.onFailure {
                _state.update { it.copy(isLoading = false) }
                emitEffect(UserAgentAdminEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
            }
        }
    }

    private suspend fun reloadLatestSnapshotIntoState() {
        val shouldDeferBeforeLoad = persistenceQueue.withLock {
            if (persistenceQueue.hasQueuedLocked()) {
                pendingSnapshotReload = true
                true
            } else {
                false
            }
        }
        if (shouldDeferBeforeLoad) return

        val seqBefore = mutationCounter.get()
        val chromeMajor = presetCoordinator.resolveChromeMajorVersionSafe()
        val loaded = withContext(ioDispatcher) {
            presetCoordinator.runMigrationSafely()
            val defaultSettings = runCancellableCatching {
                liteAppRepository.getSettings(DEFAULT_LITE_APP_KEY)
            }.getOrElse { presetCoordinator.defaultBaseSettings }
            val presets = runCancellableCatching {
                userAgentPresetRepository.getAllPresets()
            }.getOrElse { _state.value.presets }
            val domainRules = runCancellableCatching {
                domainRulesCoordinator.getAllDomainRulesFromSource()
            }.getOrElse { _state.value.domainRules }
            val oauthCompat = runCancellableCatching {
                prefsRepository.isOAuthUaCompatEnabled()
            }.getOrDefault(domainRulesCoordinator.lastPersistedOAuthCompat)
            val customCatalogUrl = runCancellableCatching {
                prefsRepository.getCustomUserAgentsUrl()
            }.getOrElse { _state.value.customCatalogUrl }
            val lastSyncedMs = runCancellableCatching {
                prefsRepository.getUserAgentPresetsLastSyncedMs()
            }.getOrElse { _state.value.lastSyncedMs }
            LoadedSnapshot(
                defaultSettings = defaultSettings,
                presets = presets,
                domainRules = domainRules,
                oauthUaCompatEnabled = oauthCompat,
                customCatalogUrl = customCatalogUrl,
                lastSyncedMs = lastSyncedMs,
                chromeMajorVersion = chromeMajor,
            )
        }
        val preview = presetCoordinator.resolveUserAgentPreviewSafe(
            chromeMajor = loaded.chromeMajorVersion,
            userAgentSetting = loaded.defaultSettings.userAgent,
            desktopMode = loaded.defaultSettings.desktopMode,
        )
        val shouldDeferAfterLoad = persistenceQueue.withLock {
            if (mutationCounter.get() != seqBefore || persistenceQueue.hasQueuedLocked()) {
                pendingSnapshotReload = true
                true
            } else {
                false
            }
        }
        if (shouldDeferAfterLoad) return

        presetCoordinator.defaultBaseSettings = loaded.defaultSettings
        domainRulesCoordinator.lastPersistedOAuthCompat = loaded.oauthUaCompatEnabled
        _state.update { current ->
            val keepCatalog = current.isSyncingCatalog || catalogSyncCoordinator.isSyncActive()
            current.copy(
                defaultUserAgent = loaded.defaultSettings.userAgent,
                defaultDesktopMode = loaded.defaultSettings.desktopMode,
                preview = preview ?: current.preview,
                chromeMajorVersion = loaded.chromeMajorVersion,
                oauthUaCompatEnabled = loaded.oauthUaCompatEnabled,
                domainRules = loaded.domainRules,
                presets = if (keepCatalog) current.presets else loaded.presets,
                customCatalogUrl = if (keepCatalog) current.customCatalogUrl else loaded.customCatalogUrl,
                lastSyncedMs = if (keepCatalog) current.lastSyncedMs else loaded.lastSyncedMs,
            )
        }
    }

    private suspend fun resyncFlowSnapshotsFromDb() {
        val shouldDeferBeforeLoad = persistenceQueue.withLock {
            if (persistenceQueue.hasQueuedLocked() || pendingSnapshotReload) {
                droppedFlowEmissionWhileDraining = true
                true
            } else {
                false
            }
        }
        if (shouldDeferBeforeLoad) return

        val seqBefore = mutationCounter.get()
        val (presets, domainRules, oauthCompat) = withContext(ioDispatcher) {
            presetCoordinator.runMigrationSafely()
            val presets = runCancellableCatching {
                userAgentPresetRepository.getAllPresets()
            }.getOrElse { _state.value.presets }
            val rules = runCancellableCatching {
                domainRulesCoordinator.getAllDomainRulesFromSource()
            }.getOrElse { _state.value.domainRules }
            val oauth = runCancellableCatching {
                prefsRepository.isOAuthUaCompatEnabled()
            }.getOrDefault(domainRulesCoordinator.lastPersistedOAuthCompat)
            Triple(presets, rules, oauth)
        }
        val shouldDeferAfterLoad = persistenceQueue.withLock {
            if (mutationCounter.get() != seqBefore || persistenceQueue.hasQueuedLocked() || pendingSnapshotReload) {
                droppedFlowEmissionWhileDraining = true
                true
            } else {
                false
            }
        }
        if (shouldDeferAfterLoad) return

        domainRulesCoordinator.lastPersistedOAuthCompat = oauthCompat
        _state.update { current ->
            val keepCatalog = current.isSyncingCatalog || catalogSyncCoordinator.isSyncActive()
            current.copy(
                presets = if (keepCatalog) current.presets else presets,
                domainRules = domainRules,
                oauthUaCompatEnabled = oauthCompat,
            )
        }
    }

    private suspend fun awaitPendingPersistenceWrites() {
        persistenceQueue.awaitIdle()
    }

    private fun canApplyFlowEmissionOrMarkDropped(): Boolean =
        persistenceQueue.withLock {
            if (persistenceQueue.hasPendingLocked()) {
                droppedFlowEmissionWhileDraining = true
                false
            } else {
                true
            }
        }

    private suspend fun <T> awaitQueuedWrite(block: suspend () -> T): Result<T> =
        persistenceQueue.enqueueAndAwait(block)

    private fun enqueuePersistenceWrite(op: suspend () -> Unit) {
        persistenceQueue.enqueue(op)
    }

    private fun emitEffect(effect: UserAgentAdminEffect) {
        _effects.emitBuffered(viewModelScope, effect)
    }

    private data class LoadedSnapshot(
        val defaultSettings: CoreWebViewSettings,
        val presets: List<UserAgentPreset>,
        val domainRules: List<DomainUserAgentRule>,
        val oauthUaCompatEnabled: Boolean,
        val customCatalogUrl: String?,
        val lastSyncedMs: Long,
        val chromeMajorVersion: String,
    )

    companion object {
        const val DEFAULT_BACKUP_FILE_NAME: String = "litebox-user-agents-backup.json"
    }
}
