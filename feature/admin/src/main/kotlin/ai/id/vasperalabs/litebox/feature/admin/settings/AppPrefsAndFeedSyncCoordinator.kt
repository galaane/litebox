package ai.id.vasperalabs.litebox.feature.admin.settings

import ai.id.vasperalabs.litebox.core.domain.runCancellableCatching
import ai.id.vasperalabs.litebox.core.model.DayNightMode
import ai.id.vasperalabs.litebox.core.model.LiteAppsSortOrder
import ai.id.vasperalabs.litebox.core.model.ToolbarPosition
import ai.id.vasperalabs.litebox.core.prefs.PrefsKeys
import ai.id.vasperalabs.litebox.core.prefs.PrefsRepository
import ai.id.vasperalabs.litebox.feature.admin.AdminToastKey
import ai.id.vasperalabs.litebox.feature.admin.BrowserRoleGateway
import ai.id.vasperalabs.litebox.feature.admin.ManualFeedSyncResult
import ai.id.vasperalabs.litebox.feature.admin.WorkScheduleGateway
import ai.id.vasperalabs.litebox.feature.admin.create.AdminUrlValidators
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicInteger

/**
 * Coordinates global app preferences (theme, toolbar, sort order, search engine, booleans),
 * default browser role prompt, optimistic `darkMode` writes, and RSS/Atom feed notification sync.
 */
internal class AppPrefsAndFeedSyncCoordinator(
    private val scope: CoroutineScope,
    private val prefsRepository: PrefsRepository,
    private val browserRoleGateway: BrowserRoleGateway,
    private val workScheduleGateway: WorkScheduleGateway,
    private val dayNightMode: StateFlow<DayNightMode>,
    private val ioDispatcher: CoroutineDispatcher,
    private val state: MutableStateFlow<GlobalSettingsUiState>,
    private val emitEffect: (GlobalSettingsEffect) -> Unit,
    private val bumpMutation: () -> Unit,
    private val enqueuePersistenceWrite: (suspend () -> Unit) -> Unit,
    private val reloadLatestPrefsIntoState: suspend () -> Unit,
) {
    private val pendingDarkModeWrites = AtomicInteger(0)

    @Volatile
    private var optimisticDarkMode: DayNightMode? = null
    private var manualFeedSyncJob: Job? = null

    fun observeSharedStreams() {
        scope.launch {
            dayNightMode.collect { mode ->
                if (pendingDarkModeWrites.get() == 0 || mode == optimisticDarkMode) {
                    state.update { it.copy(darkMode = mode) }
                }
            }
        }
        scope.launch {
            prefsRepository.observeTrackingUrlsRemovedCount().collect { count ->
                state.update { it.copy(trackingUrlsRemovedCount = count) }
            }
        }
    }

    fun cancelAll() {
        manualFeedSyncJob?.cancel()
        manualFeedSyncJob = null
    }

    fun handleRequestDefaultBrowserRole() {
        val launched = runCatching { browserRoleGateway.requestDefaultBrowserRole() }.getOrDefault(false)
        if (!launched) {
            emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.DEFAULT_BROWSER_UNAVAILABLE))
        }
    }

    fun handleSetDarkMode(mode: DayNightMode) {
        bumpMutation()
        optimisticDarkMode = mode
        pendingDarkModeWrites.incrementAndGet()
        state.update { it.copy(darkMode = mode) }
        enqueuePersistenceWrite {
            try {
                runCancellableCatching {
                    prefsRepository.setDarkMode(mode)
                }.onFailure {
                    val actualMode = runCancellableCatching {
                        prefsRepository.getDarkMode()
                    }.getOrDefault(dayNightMode.value)
                    state.update { it.copy(darkMode = actualMode) }
                    emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                    reloadLatestPrefsIntoState()
                }
            } finally {
                pendingDarkModeWrites.decrementAndGet()
            }
        }
    }

    fun handleSetToolbarPosition(position: ToolbarPosition) {
        bumpMutation()
        state.update { it.copy(toolbarPosition = position) }
        enqueuePersistenceWrite {
            runCancellableCatching {
                prefsRepository.setToolbarPosition(position)
            }.onFailure {
                emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                reloadLatestPrefsIntoState()
            }
        }
    }

    fun handleSetDefaultSortOrder(sortOrder: LiteAppsSortOrder) {
        bumpMutation()
        state.update { it.copy(defaultSortOrder = sortOrder) }
        enqueuePersistenceWrite {
            runCancellableCatching {
                prefsRepository.setLiteAppsSortOrder(sortOrder)
            }.onSuccess {
                emitEffect(GlobalSettingsEffect.NotifyHomeChanged)
            }.onFailure {
                emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                reloadLatestPrefsIntoState()
            }
        }
    }

    fun handleSetBooleanPref(
        applyOptimistic: GlobalSettingsUiState.() -> GlobalSettingsUiState,
        persist: suspend () -> Unit,
    ) {
        bumpMutation()
        state.update { it.applyOptimistic() }
        enqueuePersistenceWrite {
            runCancellableCatching {
                persist()
            }.onFailure {
                emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                reloadLatestPrefsIntoState()
            }
        }
    }

    fun handleOpenSearchEnginePicker() {
        val currentUrl = state.value.searchQueryUrl
        val isPreset = SEARCH_ENGINE_PRESETS.any { it.queryUrlPrefix == currentUrl }
        state.update {
            it.copy(
                activeModal = GlobalSettingsModal.SearchEnginePicker(
                    selectedOrCustomUrl = currentUrl,
                    customDraft = if (isPreset) "" else currentUrl,
                    error = null,
                ),
            )
        }
    }

    fun handleSelectSearchEnginePreset(queryUrlPrefix: String) {
        val preset = SEARCH_ENGINE_PRESETS.firstOrNull { it.queryUrlPrefix == queryUrlPrefix } ?: return
        persistSearchQueryUrl(preset.queryUrlPrefix)
    }

    fun handleUpdateCustomSearchUrlDraft(url: String) {
        state.update { current ->
            val modal = current.activeModal as? GlobalSettingsModal.SearchEnginePicker ?: return@update current
            current.copy(
                activeModal = modal.copy(
                    selectedOrCustomUrl = "",
                    customDraft = url,
                    error = null,
                ),
            )
        }
    }

    fun handleSubmitCustomSearchUrl() {
        val modal = state.value.activeModal as? GlobalSettingsModal.SearchEnginePicker ?: return
        val normalized = AdminUrlValidators.normalizeSearchQueryUrl(modal.customDraft).getOrElse { err ->
            state.update {
                it.copy(
                    activeModal = modal.copy(
                        error = err.message ?: DEFAULT_SEARCH_URL_ERROR,
                    ),
                )
            }
            return
        }
        persistSearchQueryUrl(normalized)
    }

    fun handleSetFeedNotificationsEnabled(enabled: Boolean) {
        bumpMutation()
        state.update { it.copy(feedNotificationsEnabled = enabled) }
        if (enabled) {
            emitEffect(GlobalSettingsEffect.RequestNotificationPermission)
        }
        enqueuePersistenceWrite {
            runCancellableCatching {
                prefsRepository.setFeedNotificationsEnabled(enabled)
                val frequencySec = prefsRepository.getNotificationsSyncFrequencySec()
                withContext(ioDispatcher) {
                    workScheduleGateway.rescheduleNotifications(enabled = enabled, frequencySec = frequencySec)
                }
            }.onFailure {
                emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                reloadLatestPrefsIntoState()
            }
        }
    }

    fun handleNotificationPermissionResult(granted: Boolean) {
        if (!granted) {
            emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.NOTIFICATIONS_PERMISSION_DENIED))
        }
    }

    fun handleOpenSyncFrequencyPicker() {
        state.update {
            it.copy(
                activeModal = GlobalSettingsModal.SyncFrequencyPicker(
                    selectedSec = it.notificationsSyncFrequencySec,
                ),
            )
        }
    }

    fun handleSelectSyncFrequency(frequencySec: Long) {
        if (frequencySec !in PrefsKeys.VALID_SYNC_FREQUENCIES_SEC) return
        bumpMutation()
        state.update {
            it.copy(
                notificationsSyncFrequencySec = frequencySec,
                activeModal = if (it.activeModal is GlobalSettingsModal.SyncFrequencyPicker) null else it.activeModal,
            )
        }
        enqueuePersistenceWrite {
            runCancellableCatching {
                prefsRepository.setNotificationsSyncFrequencySec(frequencySec)
                val enabled = prefsRepository.isFeedNotificationsEnabled()
                withContext(ioDispatcher) {
                    workScheduleGateway.rescheduleNotifications(enabled = enabled, frequencySec = frequencySec)
                }
            }.onSuccess {
                emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.PREF_UPDATED))
            }.onFailure {
                emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                reloadLatestPrefsIntoState()
            }
        }
    }

    fun handleTriggerManualFeedSync() {
        if (state.value.isSyncingFeeds || manualFeedSyncJob?.isActive == true) return
        state.update { it.copy(isSyncingFeeds = true) }
        manualFeedSyncJob = scope.launch {
            val result = try {
                runCancellableCatching {
                    withContext(ioDispatcher) { workScheduleGateway.triggerManualFeedSync() }
                }.getOrElse { err ->
                    ManualFeedSyncResult.Failed(err.message?.takeIf { it.isNotBlank() } ?: DEFAULT_FEED_SYNC_ERROR)
                }
            } finally {
                state.update { it.copy(isSyncingFeeds = false) }
            }
            state.update { it.copy(lastFeedSyncSummary = result) }
            when (result) {
                is ManualFeedSyncResult.Completed -> emitEffect(
                    GlobalSettingsEffect.ShowToast(
                        AdminToastKey.FEED_SYNC_COMPLETED,
                        arg = result.insertedCount.toString(),
                    ),
                )
                ManualFeedSyncResult.AlreadyRunning -> emitEffect(
                    GlobalSettingsEffect.ShowToast(AdminToastKey.FEED_SYNC_BUSY),
                )
                ManualFeedSyncResult.Disabled -> emitEffect(
                    GlobalSettingsEffect.ShowToast(AdminToastKey.FEED_SYNC_DISABLED),
                )
                is ManualFeedSyncResult.Failed -> emitEffect(
                    GlobalSettingsEffect.ShowToast(
                        AdminToastKey.FEED_SYNC_FAILED,
                        arg = result.reason.takeIf { it.isNotBlank() },
                    ),
                )
            }
        }
    }

    private fun persistSearchQueryUrl(normalizedUrl: String) {
        bumpMutation()
        state.update {
            it.copy(
                searchQueryUrl = normalizedUrl,
                activeModal = if (it.activeModal is GlobalSettingsModal.SearchEnginePicker) null else it.activeModal,
            )
        }
        enqueuePersistenceWrite {
            runCancellableCatching {
                prefsRepository.setSearchQueryUrl(normalizedUrl)
            }.onSuccess {
                emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.PREF_UPDATED))
            }.onFailure {
                emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                reloadLatestPrefsIntoState()
            }
        }
    }

    private companion object {
        private const val DEFAULT_SEARCH_URL_ERROR: String = "Invalid search URL"
        private const val DEFAULT_FEED_SYNC_ERROR: String = "Feed sync failed"
    }
}
