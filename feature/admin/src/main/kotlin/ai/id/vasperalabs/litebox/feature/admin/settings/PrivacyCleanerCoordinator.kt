package ai.id.vasperalabs.litebox.feature.admin.settings

import ai.id.vasperalabs.litebox.core.database.SslOverrideRepositoryStore
import ai.id.vasperalabs.litebox.core.domain.runCancellableCatching
import ai.id.vasperalabs.litebox.feature.admin.ActiveSandboxTasksSnapshot
import ai.id.vasperalabs.litebox.feature.admin.AdminToastKey
import ai.id.vasperalabs.litebox.feature.admin.BrowserRoleGateway
import ai.id.vasperalabs.litebox.feature.admin.SandboxRuntimeGateway
import ai.id.vasperalabs.litebox.feature.admin.WebDataCleanerGateway
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Coordinates global Privacy Settings actions: system autofill, cache/cookies/site-data clearing,
 * SSL certificate overrides clearing, and tooltip/warning throttle resets.
 */
internal class PrivacyCleanerCoordinator(
    private val scope: CoroutineScope,
    private val browserRoleGateway: BrowserRoleGateway,
    private val webDataCleanerGateway: WebDataCleanerGateway,
    private val sandboxRuntimeGateway: SandboxRuntimeGateway,
    private val sslOverrideRepositoryStore: SslOverrideRepositoryStore?,
    private val ioDispatcher: CoroutineDispatcher,
    private val state: MutableStateFlow<GlobalSettingsUiState>,
    private val emitEffect: (GlobalSettingsEffect) -> Unit,
    private val enqueuePersistenceWrite: (suspend () -> Unit) -> Unit,
    private val hasVisitedSandboxes: () -> Boolean,
    private val launchRefresh: (recomputeSandboxStorage: Boolean) -> Unit,
) {
    private var clearDataJob: Job? = null

    fun cancelAll() {
        clearDataJob?.cancel()
        clearDataJob = null
    }

    fun handleOpenAutofillSettings() {
        val supported = runCatching { browserRoleGateway.isAutofillSupported() }.getOrDefault(false)
        if (!supported) {
            emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.AUTOFILL_UNAVAILABLE))
            return
        }
        val opened = runCatching { browserRoleGateway.openAutofillSettings() }.getOrDefault(false)
        if (!opened) {
            emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.AUTOFILL_UNAVAILABLE))
        }
    }

    fun handleRequestClearCache() {
        if (state.value.isClearingData) return
        state.update { it.copy(activeModal = GlobalSettingsModal.ConfirmClearCache) }
    }

    fun handleConfirmClearCache() {
        state.update { it.copy(activeModal = null) }
        if (state.value.isClearingData || clearDataJob?.isActive == true) return
        state.update { it.copy(isClearingData = true) }

        clearDataJob = scope.launch {
            val result = try {
                runCancellableCatching {
                    withContext(ioDispatcher) { webDataCleanerGateway.clearGlobalCache() }
                }.fold(onSuccess = { it }, onFailure = { Result.failure(it) })
            } finally {
                state.update { it.copy(isClearingData = false) }
            }
            if (result.isSuccess) {
                emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.CACHE_CLEARED))
                if (hasVisitedSandboxes()) {
                    launchRefresh(true)
                }
            } else {
                emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
            }
        }
    }

    fun handleRequestClearCookiesAndSiteData() {
        if (state.value.isClearingData) return
        val activeColoredTasks = state.value.sandboxes
            .filter { it.sandbox.colorName != null }
            .sumOf { it.activeTaskCount }
        val activeCustomTasks = state.value.customProfiles.sumOf { it.activeTaskCount }
        state.update {
            it.copy(
                activeModal = GlobalSettingsModal.ConfirmClearCookiesAndSiteData(
                    activeColoredSandboxTasks = activeColoredTasks + activeCustomTasks,
                ),
            )
        }
    }

    fun handleConfirmClearCookiesAndSiteData() {
        state.update { it.copy(activeModal = null) }
        if (state.value.isClearingData || clearDataJob?.isActive == true) return
        state.update { it.copy(isClearingData = true) }

        clearDataJob = scope.launch {
            var clearResult: Result<Unit> = Result.failure(IllegalStateException("Clear aborted"))
            var refreshedSnapshot: ActiveSandboxTasksSnapshot? = null
            var refreshedCustomTasks: Map<String, Int>? = null
            try {
                withContext(ioDispatcher) {
                    clearResult = runCancellableCatching {
                        webDataCleanerGateway.clearGlobalCookiesAndSiteData()
                    }.fold(onSuccess = { it }, onFailure = { Result.failure(it) })
                    refreshedSnapshot = runCancellableCatching {
                        sandboxRuntimeGateway.snapshotActiveTasks()
                    }.getOrNull()
                    val customIds = state.value.customProfiles.map { it.profile.profileId }
                    if (customIds.isNotEmpty()) {
                        refreshedCustomTasks = customIds.associateWith { id ->
                            runCancellableCatching {
                                sandboxRuntimeGateway.snapshotCustomProfileTasks(id)
                            }.getOrDefault(0)
                        }
                    }
                }
            } finally {
                val snapshot = refreshedSnapshot
                val customTasks = refreshedCustomTasks
                state.update { current ->
                    val nextSandboxes = if (snapshot != null) {
                        current.sandboxes.map { item ->
                            item.copy(activeTaskCount = snapshot.countsBySandbox[item.sandbox] ?: 0)
                        }
                    } else {
                        current.sandboxes
                    }
                    val nextCustomProfiles = if (customTasks != null) {
                        current.customProfiles.map { item ->
                            item.copy(activeTaskCount = customTasks[item.profile.profileId] ?: 0)
                        }
                    } else {
                        current.customProfiles
                    }
                    val totalActive = if (snapshot != null) {
                        snapshot.totalBrowserTasks + nextCustomProfiles.sumOf { it.activeTaskCount }
                    } else {
                        current.totalActiveBrowserTasks
                    }
                    current.copy(
                        isClearingData = false,
                        sandboxes = nextSandboxes,
                        customProfiles = nextCustomProfiles,
                        totalActiveBrowserTasks = totalActive,
                    )
                }
            }
            if (clearResult.isSuccess) {
                emitEffect(GlobalSettingsEffect.NotifyHomeChanged)
                emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.COOKIES_CLEARED))
                if (hasVisitedSandboxes()) {
                    launchRefresh(true)
                }
            } else {
                emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
            }
        }
    }

    fun handleRequestClearSslOverrides() {
        state.update { it.copy(activeModal = GlobalSettingsModal.ConfirmClearSslOverrides) }
    }

    fun handleConfirmClearSslOverrides() {
        state.update { it.copy(activeModal = null) }
        enqueuePersistenceWrite {
            runCancellableCatching {
                sslOverrideRepositoryStore?.clearAll()
            }.onSuccess {
                emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.SSL_OVERRIDES_CLEARED))
            }.onFailure {
                emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
            }
        }
    }

    fun handleResetThrottlePrefs(
        action: suspend () -> Unit,
        toastKey: AdminToastKey,
    ) {
        enqueuePersistenceWrite {
            runCancellableCatching {
                action()
            }.onSuccess {
                emitEffect(GlobalSettingsEffect.ShowToast(toastKey))
            }.onFailure {
                emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
            }
        }
    }
}
