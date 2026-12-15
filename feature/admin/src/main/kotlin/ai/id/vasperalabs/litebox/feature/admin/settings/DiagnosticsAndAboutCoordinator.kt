package ai.id.vasperalabs.litebox.feature.admin.settings

import ai.id.vasperalabs.litebox.core.database.BlockListRepository
import ai.id.vasperalabs.litebox.core.database.FeedRepository
import ai.id.vasperalabs.litebox.core.database.LiteAppRepository
import ai.id.vasperalabs.litebox.core.database.UserAgentPresetRepository
import ai.id.vasperalabs.litebox.core.domain.runCancellableCatching
import ai.id.vasperalabs.litebox.core.prefs.PrefsRepository
import ai.id.vasperalabs.litebox.feature.admin.AdminToastKey
import ai.id.vasperalabs.litebox.feature.admin.WebDataCleanerGateway
import ai.id.vasperalabs.litebox.feature.admin.WorkScheduleGateway
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.coroutines.coroutineContext

/**
 * Coordinates About unlock taps, offline Debug diagnostics loading, serialized SQLite `VACUUM`
 * compaction, and Material You hex copy actions.
 */
internal class DiagnosticsAndAboutCoordinator(
    private val scope: CoroutineScope,
    private val liteAppRepository: LiteAppRepository,
    private val feedRepository: FeedRepository,
    private val blockListRepository: BlockListRepository,
    private val userAgentPresetRepository: UserAgentPresetRepository,
    private val prefsRepository: PrefsRepository,
    private val webDataCleanerGateway: WebDataCleanerGateway,
    private val workScheduleGateway: WorkScheduleGateway,
    private val coreVersionFn: () -> String,
    private val effectiveTldPlusOneFn: (String) -> String?,
    private val blockedHostCountFn: suspend () -> Long,
    private val dbFileSizesProvider: suspend () -> Map<String, Long>,
    private val iconCountProvider: suspend () -> Int,
    private val appVersionName: String,
    private val appVersionCode: Int,
    private val ioDispatcher: CoroutineDispatcher,
    private val defaultDispatcher: CoroutineDispatcher,
    private val state: MutableStateFlow<GlobalSettingsUiState>,
    private val emitEffect: (GlobalSettingsEffect) -> Unit,
    private val enqueuePersistenceWrite: (suspend () -> Unit) -> Unit,
    private val awaitPendingPersistenceWrites: suspend () -> Unit,
) {
    private var debugEnterJob: Job? = null
    private var vacuumJob: Job? = null

    fun cancelAll() {
        debugEnterJob?.cancel()
        debugEnterJob = null
        vacuumJob?.cancel()
        vacuumJob = null
    }

    fun handleTapAboutVersion() {
        val nextCount = state.value.debugTapCount + 1
        if (nextCount >= DEBUG_UNLOCK_TAPS) {
            state.update { it.copy(debugTapCount = 0) }
            emitEffect(GlobalSettingsEffect.NavigateToDebug)
        } else {
            state.update { it.copy(debugTapCount = nextCount) }
        }
    }

    fun handleLongPressAboutVersion() {
        state.update { it.copy(debugTapCount = 0) }
        emitEffect(GlobalSettingsEffect.NavigateToDebug)
    }

    fun loadDebugDiagnostics() {
        debugEnterJob?.cancel()
        state.update {
            it.copy(
                diagnostics = it.diagnostics.copy(isLoading = true),
            )
        }
        debugEnterJob = scope.launch {
            awaitPendingPersistenceWrites()
            val diagnosticsResult = runCancellableCatching {
                loadDiagnosticsSnapshot(isVacuuming = state.value.diagnostics.isVacuuming)
            }
            coroutineContext.ensureActive()
            diagnosticsResult.onSuccess { diagnostics ->
                state.update { current ->
                    current.copy(
                        rustCoreVersion = diagnostics.rustCoreVersion,
                        diagnostics = diagnostics.copy(isVacuuming = current.diagnostics.isVacuuming),
                    )
                }
            }.onFailure {
                state.update {
                    it.copy(diagnostics = it.diagnostics.copy(isLoading = false))
                }
                emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
            }
        }
    }

    fun handleCompactDatabase() {
        if (state.value.diagnostics.isVacuuming || vacuumJob?.isActive == true) return
        state.update {
            it.copy(diagnostics = it.diagnostics.copy(isVacuuming = true))
        }
        vacuumJob = scope.launch {
            var vacuumResult: Result<Unit> = Result.failure(IllegalStateException("Vacuum aborted"))
            var updatedDbSizes: Map<String, Long>? = null
            try {
                val vacuumDone = CompletableDeferred<Result<Unit>>()
                enqueuePersistenceWrite {
                    try {
                        val outcome = runCancellableCatching {
                            liteAppRepository.vacuum()
                        }
                        vacuumDone.complete(outcome)
                    } finally {
                        if (!vacuumDone.isCompleted) {
                            vacuumDone.complete(Result.failure(IllegalStateException("Vacuum aborted")))
                        }
                    }
                }
                vacuumResult = vacuumDone.await()
                if (vacuumResult.isSuccess) {
                    updatedDbSizes = runCancellableCatching {
                        withContext(ioDispatcher) { dbFileSizesProvider() }
                    }.getOrNull()
                }
            } finally {
                state.update { current ->
                    current.copy(
                        diagnostics = current.diagnostics.copy(
                            isVacuuming = false,
                            dbFileSizesBytes = updatedDbSizes ?: current.diagnostics.dbFileSizesBytes,
                        ),
                    )
                }
            }
            if (vacuumResult.isSuccess) {
                emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.DATABASE_COMPACTED))
            } else {
                emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
            }
        }
    }

    fun handleCopyColorHex(rawHex: String) {
        val trimmed = rawHex.trim()
        if (trimmed.isEmpty()) return
        emitEffect(GlobalSettingsEffect.CopyToClipboard(trimmed))
        emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.HEX_COPIED))
    }

    private suspend fun loadDiagnosticsSnapshot(isVacuuming: Boolean): DebugDiagnosticsUi =
        withContext(ioDispatcher) {
            val rustVersion = runCancellableCatching {
                withContext(defaultDispatcher) { coreVersionFn() }
            }.getOrDefault("")
            val pslSample = runCancellableCatching {
                withContext(defaultDispatcher) { effectiveTldPlusOneFn(PSL_SAMPLE_HOST) }
            }.getOrNull()?.takeIf { it.isNotBlank() } ?: PSL_UNAVAILABLE_RESULT
            val timesLaunched = runCancellableCatching { prefsRepository.getTimesLaunched() }.getOrDefault(0L)
            val liteAppCount = runCancellableCatching { liteAppRepository.countLiteApps() }.getOrDefault(0)
            val endpointCount = runCancellableCatching { liteAppRepository.countAllEndpoints() }.getOrDefault(0)
            val tagCount = runCancellableCatching { liteAppRepository.getAllTags().size }.getOrDefault(0)
            val unacknowledgedCount = runCancellableCatching {
                feedRepository.countUnacknowledgedEntries()
            }.getOrDefault(0)
            val blockListCount = runCancellableCatching { blockListRepository.getAllBlockLists().size }.getOrDefault(0)
            val blockedHostCount = runCancellableCatching { blockedHostCountFn() }.getOrDefault(0L)
            val userAgentCount = runCancellableCatching {
                userAgentPresetRepository.getAllPresets().size
            }.getOrDefault(0)
            val dbSizes = runCancellableCatching { dbFileSizesProvider() }.getOrDefault(emptyMap())
            val totalCacheBytes = runCancellableCatching {
                webDataCleanerGateway.computeTotalCacheBytes()
            }.getOrDefault(0L)
            val iconCount = runCancellableCatching { iconCountProvider() }.getOrDefault(0)
            val workStatuses = runCancellableCatching {
                workScheduleGateway.getPeriodicWorkSummaries()
            }.getOrDefault(emptyList())

            DebugDiagnosticsUi(
                isLoading = false,
                appVersionName = appVersionName,
                appVersionCode = appVersionCode,
                rustCoreVersion = rustVersion,
                pslSampleResult = pslSample,
                timesLaunched = timesLaunched,
                liteAppCount = liteAppCount,
                endpointCount = endpointCount,
                tagCount = tagCount,
                unacknowledgedEntryCount = unacknowledgedCount,
                blockListCount = blockListCount,
                blockedHostCount = blockedHostCount,
                userAgentPresetCount = userAgentCount,
                dbFileSizesBytes = dbSizes,
                totalCacheBytes = totalCacheBytes,
                iconFileCount = iconCount,
                periodicWorkStatuses = workStatuses,
                isVacuuming = isVacuuming,
            )
        }

    private companion object {
        private const val DEBUG_UNLOCK_TAPS: Int = 7
        private const val PSL_SAMPLE_HOST: String = "sub.example.co.uk"
        private const val PSL_UNAVAILABLE_RESULT: String = "unavailable"
    }
}
