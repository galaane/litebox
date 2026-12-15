package ai.id.vasperalabs.litebox.feature.admin.useragent

import ai.id.vasperalabs.litebox.core.database.UserAgentPresetRepository
import ai.id.vasperalabs.litebox.core.domain.runCancellableCatching
import ai.id.vasperalabs.litebox.core.model.UserAgentPreset
import ai.id.vasperalabs.litebox.core.prefs.PrefsRepository
import ai.id.vasperalabs.litebox.feature.admin.AdminToastKey
import ai.id.vasperalabs.litebox.feature.admin.create.AdminUrlValidators
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

/**
 * Coordinates remote User-Agent preset catalog synchronization and custom catalog URL persistence
 * with a monotonic generation guard preventing stale cancelled syncs from clobbering newer runs.
 */
internal class UserAgentCatalogSyncCoordinator(
    private val scope: CoroutineScope,
    private val userAgentPresetRepository: UserAgentPresetRepository,
    private val prefsRepository: PrefsRepository,
    private val syncUserAgentsNowFn: suspend () -> Result<Unit>,
    private val ioDispatcher: CoroutineDispatcher,
    private val clock: () -> Long,
    private val state: MutableStateFlow<UserAgentAdminUiState>,
    private val emitEffect: (UserAgentAdminEffect) -> Unit,
    private val bumpMutation: () -> Unit,
    private val awaitPendingPersistenceWrites: suspend () -> Unit,
    private val awaitQueuedWrite: suspend (suspend () -> Unit) -> Result<Unit>,
) {
    private var catalogSyncJob: Job? = null
    private val catalogSyncGeneration = AtomicLong(0L)

    fun isSyncActive(): Boolean = catalogSyncJob?.isActive == true

    fun cancelAll() {
        catalogSyncJob?.cancel()
        catalogSyncJob = null
    }

    fun handleSyncCatalogNow() {
        if (state.value.isSyncingCatalog || catalogSyncJob?.isActive == true) return
        val syncGeneration = catalogSyncGeneration.incrementAndGet()
        state.update { it.copy(isSyncingCatalog = true, catalogError = null) }
        val job = scope.launch(start = CoroutineStart.LAZY) {
            awaitPendingPersistenceWrites()
            executeCatalogSync(
                toastOnSuccess = AdminToastKey.UA_CATALOG_UPDATED,
                syncGeneration = syncGeneration,
            )
        }
        catalogSyncJob = job
        job.start()
    }

    fun handleOpenCustomCatalogUrlModal() {
        state.update {
            it.copy(
                activeModal = UserAgentAdminModal.CustomCatalogUrl(
                    draftUrl = it.customCatalogUrl.orEmpty(),
                    error = null,
                ),
            )
        }
    }

    fun handleUpdateCustomCatalogUrlDraft(url: String) {
        state.update { current ->
            val modal = current.activeModal as? UserAgentAdminModal.CustomCatalogUrl ?: return@update current
            current.copy(activeModal = modal.copy(draftUrl = url, error = null))
        }
    }

    fun handleSubmitCustomCatalogUrl() {
        val modal = state.value.activeModal as? UserAgentAdminModal.CustomCatalogUrl ?: return
        val normalized = AdminUrlValidators.normalizeStartUrl(modal.draftUrl).getOrElse { err ->
            state.update {
                it.copy(activeModal = modal.copy(error = err.message ?: DEFAULT_CATALOG_URL_ERROR))
            }
            return
        }
        if (!AdminUrlValidators.isAllowedHttpsOrLoopbackUrl(normalized)) {
            state.update {
                it.copy(activeModal = modal.copy(error = HTTPS_OR_LOOPBACK_REQUIRED_ERROR))
            }
            return
        }

        val syncGeneration = catalogSyncGeneration.incrementAndGet()
        bumpMutation()
        catalogSyncJob?.cancel()
        state.update {
            it.copy(
                customCatalogUrl = normalized,
                activeModal = null,
                isSyncingCatalog = true,
                catalogError = null,
            )
        }
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val saved = awaitQueuedWrite {
                prefsRepository.setCustomUserAgentsUrl(normalized)
            }
            if (saved.isFailure) {
                if (isCurrentCatalogSync(syncGeneration)) {
                    state.update { it.copy(isSyncingCatalog = false) }
                    emitEffect(UserAgentAdminEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                }
                return@launch
            }
            executeCatalogSync(
                toastOnSuccess = AdminToastKey.UA_CATALOG_UPDATED,
                syncGeneration = syncGeneration,
            )
        }
        catalogSyncJob = job
        job.start()
    }

    fun handleResetCustomCatalogToBundled() {
        val syncGeneration = catalogSyncGeneration.incrementAndGet()
        bumpMutation()
        catalogSyncJob?.cancel()
        state.update {
            it.copy(
                customCatalogUrl = null,
                activeModal = if (it.activeModal is UserAgentAdminModal.CustomCatalogUrl) null else it.activeModal,
                isSyncingCatalog = true,
                catalogError = null,
            )
        }
        val job = scope.launch(start = CoroutineStart.LAZY) {
            val saved = awaitQueuedWrite {
                prefsRepository.setCustomUserAgentsUrl(null)
            }
            if (saved.isFailure) {
                if (isCurrentCatalogSync(syncGeneration)) {
                    state.update { it.copy(isSyncingCatalog = false) }
                    emitEffect(UserAgentAdminEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                }
                return@launch
            }
            executeCatalogSync(
                toastOnSuccess = AdminToastKey.UA_CATALOG_RESET,
                syncGeneration = syncGeneration,
            )
        }
        catalogSyncJob = job
        job.start()
    }

    private suspend fun executeCatalogSync(
        toastOnSuccess: AdminToastKey,
        syncGeneration: Long,
    ) {
        var syncResult: Result<Unit> = Result.failure(IllegalStateException(DEFAULT_CATALOG_SYNC_ERROR))
        var refreshedPresets: List<UserAgentPreset>? = null
        var refreshedCustomUrl: String? = null
        var refreshedLastSyncedMs: Long? = null

        try {
            val beforeSyncMs = withContext(ioDispatcher) {
                prefsRepository.getUserAgentPresetsLastSyncedMs()
            }
            syncResult = runCancellableCatching {
                withContext(ioDispatcher) { syncUserAgentsNowFn() }
            }.fold(onSuccess = { it }, onFailure = { Result.failure(it) })

            if (syncResult.isSuccess) {
                val afterSyncMs = withContext(ioDispatcher) {
                    prefsRepository.getUserAgentPresetsLastSyncedMs()
                }
                if (afterSyncMs == beforeSyncMs || afterSyncMs <= 0L) {
                    val nowMs = clock()
                    awaitQueuedWrite {
                        prefsRepository.setUserAgentPresetsLastSyncedMs(nowMs)
                    }.let { }
                }
            }

            withContext(ioDispatcher) {
                refreshedPresets = userAgentPresetRepository.getAllPresets()
                refreshedCustomUrl = prefsRepository.getCustomUserAgentsUrl()
                refreshedLastSyncedMs = prefsRepository.getUserAgentPresetsLastSyncedMs()
            }
        } finally {
            if (isCurrentCatalogSync(syncGeneration)) {
                state.update { current ->
                    current.copy(
                        presets = refreshedPresets ?: current.presets,
                        customCatalogUrl = if (refreshedPresets != null) refreshedCustomUrl else current.customCatalogUrl,
                        lastSyncedMs = refreshedLastSyncedMs ?: current.lastSyncedMs,
                        isSyncingCatalog = false,
                        catalogError = syncResult.exceptionOrNull()?.let {
                            it.message ?: DEFAULT_CATALOG_SYNC_ERROR
                        },
                    )
                }
            }
        }

        if (!isCurrentCatalogSync(syncGeneration)) return
        if (syncResult.isSuccess) {
            emitEffect(UserAgentAdminEffect.ShowToast(toastOnSuccess))
        } else {
            emitEffect(UserAgentAdminEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
        }
    }

    private suspend fun isCurrentCatalogSync(syncGeneration: Long): Boolean =
        coroutineContext.isActive &&
            catalogSyncGeneration.get() == syncGeneration &&
            coroutineContext[Job] === catalogSyncJob

    private companion object {
        private const val DEFAULT_CATALOG_URL_ERROR: String = "Invalid catalog URL"
        private const val HTTPS_OR_LOOPBACK_REQUIRED_ERROR: String = "URL must use https:// or loopback http://"
        private const val DEFAULT_CATALOG_SYNC_ERROR: String = "Unable to sync User-Agent catalog"
    }
}
