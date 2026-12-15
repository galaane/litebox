package ai.id.vasperalabs.litebox.feature.admin.settings

import ai.id.vasperalabs.litebox.core.database.LiteAppRepository
import ai.id.vasperalabs.litebox.core.database.SandboxPolicyRepository
import ai.id.vasperalabs.litebox.core.database.SslOverrideRepositoryStore
import ai.id.vasperalabs.litebox.core.domain.runCancellableCatching
import ai.id.vasperalabs.litebox.core.domain.sandbox.SandboxUiSnapshotLoader
import ai.id.vasperalabs.litebox.core.model.CustomSandboxProfile
import ai.id.vasperalabs.litebox.core.model.LiteAppSummary
import ai.id.vasperalabs.litebox.core.model.ManifestScopedSandboxMetadata
import ai.id.vasperalabs.litebox.core.model.OutboundContainmentMode
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxConfigBackup
import ai.id.vasperalabs.litebox.core.model.SandboxConfigBackupCodec
import ai.id.vasperalabs.litebox.core.model.SandboxConfigImportReport
import ai.id.vasperalabs.litebox.core.model.SandboxDomainRule
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.model.SandboxMetadata
import ai.id.vasperalabs.litebox.core.model.SandboxPolicy
import ai.id.vasperalabs.litebox.core.model.SandboxProfileValidator
import ai.id.vasperalabs.litebox.core.model.SandboxReaperConfig
import ai.id.vasperalabs.litebox.core.prefs.PrefsKeys
import ai.id.vasperalabs.litebox.core.prefs.PrefsRepository
import ai.id.vasperalabs.litebox.feature.admin.AdminToastKey
import ai.id.vasperalabs.litebox.feature.admin.BiometricCapabilityGateway
import ai.id.vasperalabs.litebox.feature.admin.SandboxConfigTransferGateway
import ai.id.vasperalabs.litebox.feature.admin.SandboxReapReport
import ai.id.vasperalabs.litebox.feature.admin.SandboxRuntimeGateway
import ai.id.vasperalabs.litebox.feature.admin.SandboxRuntimeSnapshot
import ai.id.vasperalabs.litebox.feature.admin.create.AdminUrlValidators
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import kotlin.coroutines.coroutineContext

internal data class SandboxesSnapshot(
    val items: List<SandboxItemUi>,
    val customProfiles: List<CustomSandboxProfileUi>,
    val supportsMultiProfile: Boolean,
    val totalActiveBrowserTasks: Int,
    val totalRunningSandboxProcesses: Int,
    val totalRunningRssBytes: Long,
    val maxConcurrentProcesses: Int,
    val idleTimeoutMinutes: Int,
)

/**
 * Coordinates the 22 built-in process sandboxes, custom WebView Multi-Profile containers,
 * process reaper lifecycle, runtime storage cleanup, and SAF JSON backup/restore.
 */
internal class SandboxGovernanceCoordinator(
    private val scope: CoroutineScope,
    private val liteAppRepository: LiteAppRepository,
    private val sandboxPolicyRepository: SandboxPolicyRepository?,
    private val sslOverrideRepositoryStore: SslOverrideRepositoryStore?,
    private val prefsRepository: PrefsRepository,
    private val sandboxRuntimeGateway: SandboxRuntimeGateway,
    private val sandboxConfigTransferGateway: SandboxConfigTransferGateway?,
    private val biometricCapabilityGateway: BiometricCapabilityGateway?,
    private val ioDispatcher: CoroutineDispatcher,
    private val defaultDispatcher: CoroutineDispatcher,
    private val state: MutableStateFlow<GlobalSettingsUiState>,
    private val emitEffect: (GlobalSettingsEffect) -> Unit,
    private val bumpMutation: () -> Unit,
    private val enqueuePersistenceWrite: (suspend () -> Unit) -> Unit,
    private val awaitPendingPersistenceWrites: suspend () -> Unit,
    private val launchRefresh: (recomputeSandboxStorage: Boolean) -> Unit,
) {
    private val snapshotLoader = SandboxUiSnapshotLoader(
        liteAppRepository = liteAppRepository,
        sandboxPolicyRepository = sandboxPolicyRepository,
        ioDispatcher = ioDispatcher,
    )

    @Volatile
    var hasVisitedSandboxes: Boolean = false
        private set

    private var sandboxEnterJob: Job? = null
    private var reapIdleJob: Job? = null
    private var sandboxTransferJob: Job? = null
    private val clearingSandboxes = ConcurrentHashMap.newKeySet<Sandbox>()
    private val clearSandboxJobs = HashMap<Sandbox, Job>()
    private val clearingCustomProfiles = ConcurrentHashMap.newKeySet<String>()
    private val clearCustomProfileJobs = HashMap<String, Job>()

    fun cancelAll() {
        sandboxEnterJob?.cancel()
        sandboxEnterJob = null
        reapIdleJob?.cancel()
        reapIdleJob = null
        sandboxTransferJob?.cancel()
        sandboxTransferJob = null
        val jobs = clearSandboxJobs.values.toList()
        clearSandboxJobs.clear()
        jobs.forEach { it.cancel() }
        clearingSandboxes.clear()
        val customJobs = clearCustomProfileJobs.values.toList()
        clearCustomProfileJobs.clear()
        customJobs.forEach { it.cancel() }
        clearingCustomProfiles.clear()
    }

    fun onEnterSandboxesScreen() {
        hasVisitedSandboxes = true
        sandboxEnterJob?.cancel()
        state.update { it.copy(isLoadingSandboxes = true) }
        sandboxEnterJob = scope.launch {
            awaitPendingPersistenceWrites()
            val result = runCancellableCatching {
                loadSandboxes(includeStorageBytes = true)
            }
            coroutineContext.ensureActive()
            result.onSuccess { snapshot ->
                state.update { current ->
                    val merged = mergeSandboxItemsPreservingClearing(
                        incoming = snapshot.items,
                        existing = current.sandboxes,
                    )
                    val mergedCustom = mergeCustomProfilesPreservingClearing(
                        incoming = snapshot.customProfiles,
                        existing = current.customProfiles,
                    )
                    current.copy(
                        sandboxes = merged,
                        customProfiles = mergedCustom,
                        supportsMultiProfile = snapshot.supportsMultiProfile,
                        totalActiveBrowserTasks = snapshot.totalActiveBrowserTasks,
                        totalRunningSandboxProcesses = snapshot.totalRunningSandboxProcesses,
                        totalRunningRssBytes = snapshot.totalRunningRssBytes,
                        sandboxMaxConcurrentProcesses = snapshot.maxConcurrentProcesses,
                        sandboxIdleTimeoutMinutes = snapshot.idleTimeoutMinutes,
                        isLoadingSandboxes = false,
                    )
                }
            }.onFailure {
                state.update { it.copy(isLoadingSandboxes = false) }
                emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
            }
        }
    }

    suspend fun loadSandboxes(includeStorageBytes: Boolean): SandboxesSnapshot =
        withContext(ioDispatcher) {
            val liteApps = liteAppRepository.getLiteAppsForHome()
            val uiSnapshot = snapshotLoader.loadUiSnapshot(
                supportsMultiProfileProvider = {
                    biometricCapabilityGateway?.isMultiProfileSupported() ?: true
                },
            )
            val governanceSnapshot = snapshotLoader.loadGovernanceSnapshot()
            val customProfiles = uiSnapshot.customProfiles
            val runtimeSnapshot = runCancellableCatching {
                sandboxRuntimeGateway.snapshotRuntimeState()
            }.getOrDefault(SandboxRuntimeSnapshot())
            val customTaskCounts = customProfiles.associate { profile ->
                profile.profileId to runCancellableCatching {
                    sandboxRuntimeGateway.snapshotCustomProfileTasks(profile.profileId)
                }.getOrDefault(0)
            }
            val maxConcurrentProcesses = runCancellableCatching {
                prefsRepository.getSandboxMaxConcurrentProcesses()
            }.getOrDefault(PrefsKeys.DEFAULT_SANDBOX_MAX_CONCURRENT_PROCESSES)
            val idleTimeoutMinutes = runCancellableCatching {
                prefsRepository.getSandboxIdleTimeoutMinutes()
            }.getOrDefault(PrefsKeys.DEFAULT_SANDBOX_IDLE_TIMEOUT_MINUTES)
            val storageBySandbox = if (includeStorageBytes) {
                Sandbox.entries.associateWith { sandbox ->
                    runCancellableCatching {
                        sandboxRuntimeGateway.computeStorageBytes(sandbox)
                    }.getOrNull()
                }
            } else {
                emptyMap()
            }
            val storageByProfileId = if (includeStorageBytes) {
                customProfiles.associate { profile ->
                    profile.profileId to runCancellableCatching {
                        sandboxRuntimeGateway.computeStorageBytesForId(SandboxId.CustomProfile(profile.profileId))
                    }.getOrNull()
                }
            } else {
                emptyMap()
            }
            val policySummaries = buildPolicySummaries(
                policies = governanceSnapshot.policies,
                domainRules = governanceSnapshot.domainRules,
            )
            val items = buildSandboxItems(
                liteApps = liteApps,
                metadata = uiSnapshot.metadata,
                runtimeSnapshot = runtimeSnapshot,
                storageBySandbox = storageBySandbox,
                policySummaries = policySummaries,
            )
            val customProfileItems = buildCustomProfileItems(
                liteApps = liteApps,
                customProfiles = customProfiles,
                customTaskCounts = customTaskCounts,
                storageByProfileId = storageByProfileId,
                policySummaries = policySummaries,
            )
            SandboxesSnapshot(
                items = items,
                customProfiles = customProfileItems,
                supportsMultiProfile = uiSnapshot.supportsMultiProfile,
                totalActiveBrowserTasks = runtimeSnapshot.tasks.totalBrowserTasks + customTaskCounts.values.sum(),
                totalRunningSandboxProcesses = runtimeSnapshot.totalRunningSandboxProcesses,
                totalRunningRssBytes = runtimeSnapshot.totalRssBytes,
                maxConcurrentProcesses = maxConcurrentProcesses,
                idleTimeoutMinutes = idleTimeoutMinutes,
            )
        }

    fun mergeSandboxItemsPreservingClearing(
        incoming: List<SandboxItemUi>,
        existing: List<SandboxItemUi>,
    ): List<SandboxItemUi> {
        val existingBySandbox = existing.associateBy { it.sandbox }
        return incoming.map { item ->
            val prev = existingBySandbox[item.sandbox]
            item.copy(
                storageBytes = item.storageBytes ?: prev?.storageBytes,
                isClearing = item.sandbox in clearingSandboxes ||
                    (prev?.isClearing == true && item.sandbox in clearingSandboxes),
            )
        }
    }

    fun mergeCustomProfilesPreservingClearing(
        incoming: List<CustomSandboxProfileUi>,
        existing: List<CustomSandboxProfileUi>,
    ): List<CustomSandboxProfileUi> {
        val existingById = existing.associateBy { it.profile.profileId }
        return incoming.map { item ->
            val id = item.profile.profileId
            val prev = existingById[id]
            item.copy(
                storageBytes = item.storageBytes ?: prev?.storageBytes,
                isClearing = id in clearingCustomProfiles ||
                    (prev?.isClearing == true && id in clearingCustomProfiles),
            )
        }
    }

    fun handleCloseAllBrowserTasks() {
        scope.launch {
            val result = runCancellableCatching {
                withContext(ioDispatcher) {
                    sandboxRuntimeGateway.closeAllBrowserTasks()
                    sandboxRuntimeGateway.snapshotRuntimeState()
                }
            }
            result.onSuccess { snapshot ->
                applyRuntimeSnapshot(snapshot)
                emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.TASKS_CLOSED))
                emitEffect(GlobalSettingsEffect.NotifyHomeChanged)
            }.onFailure {
                emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
            }
        }
    }

    fun handleCloseSandboxTasks(sandbox: Sandbox) {
        scope.launch {
            val result = runCancellableCatching {
                withContext(ioDispatcher) {
                    sandboxRuntimeGateway.closeSandboxTasks(sandbox)
                    sandboxRuntimeGateway.snapshotRuntimeState()
                }
            }
            result.onSuccess { snapshot ->
                applyRuntimeSnapshot(snapshot)
                emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.TASKS_CLOSED))
                emitEffect(GlobalSettingsEffect.NotifyHomeChanged)
            }.onFailure {
                emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
            }
        }
    }

    fun handleOpenRenameSandbox(sandbox: Sandbox) {
        if (!sandbox.isRenameable()) return
        val currentLabel = state.value.sandboxes.firstOrNull { it.sandbox == sandbox }?.customLabel.orEmpty()
        state.update {
            it.copy(
                activeModal = GlobalSettingsModal.RenameSandbox(
                    sandbox = sandbox,
                    draftLabel = currentLabel,
                    error = null,
                ),
            )
        }
    }

    fun handleUpdateRenameSandboxDraft(label: String) {
        state.update { current ->
            val modal = current.activeModal as? GlobalSettingsModal.RenameSandbox ?: return@update current
            current.copy(activeModal = modal.copy(draftLabel = label, error = null))
        }
    }

    fun handleSubmitRenameSandbox() {
        val modal = state.value.activeModal as? GlobalSettingsModal.RenameSandbox ?: return
        if (!modal.sandbox.isRenameable()) {
            state.update { it.copy(activeModal = null) }
            return
        }
        val normalizedLabel = AdminUrlValidators.normalizeSandboxLabel(modal.draftLabel).getOrElse { err ->
            state.update {
                it.copy(activeModal = modal.copy(error = err.message ?: DEFAULT_SANDBOX_LABEL_ERROR))
            }
            return
        }

        bumpMutation()
        state.update { current ->
            val updatedSandboxes = current.sandboxes.map { item ->
                if (item.sandbox == modal.sandbox) item.copy(customLabel = normalizedLabel) else item
            }
            current.copy(sandboxes = updatedSandboxes, activeModal = null)
        }
        enqueuePersistenceWrite {
            runCancellableCatching {
                liteAppRepository.updateSandboxLabel(modal.sandbox, normalizedLabel)
            }.onSuccess {
                emitEffect(
                    GlobalSettingsEffect.ShowToast(
                        AdminToastKey.SANDBOX_UPDATED,
                        arg = normalizedLabel ?: modal.sandbox.colorName,
                    ),
                )
                emitEffect(GlobalSettingsEffect.NotifyHomeChanged)
            }.onFailure {
                emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                launchRefresh(hasVisitedSandboxes)
            }
        }
    }

    fun handleRequestClearSandboxStorage(sandbox: Sandbox) {
        val item = state.value.sandboxes.firstOrNull { it.sandbox == sandbox }
        val displayName = sandboxDisplayName(sandbox, item?.customLabel)
        val activeTaskCount = item?.activeTaskCount ?: 0
        state.update {
            it.copy(
                activeModal = GlobalSettingsModal.ConfirmClearSandbox(
                    sandbox = sandbox,
                    displayName = displayName,
                    activeTaskCount = activeTaskCount,
                ),
            )
        }
    }

    fun handleConfirmClearSandboxStorage(sandbox: Sandbox) {
        state.update { it.copy(activeModal = null) }
        if (!clearingSandboxes.add(sandbox)) return

        val existingItem = state.value.sandboxes.firstOrNull { it.sandbox == sandbox }
        val displayName = sandboxDisplayName(sandbox, existingItem?.customLabel)
        setSandboxClearing(sandbox, clearing = true)

        clearSandboxJobs[sandbox]?.cancel()
        clearSandboxJobs[sandbox] = scope.launch {
            var clearResult: Result<Unit> = Result.failure(IllegalStateException("Storage clear aborted"))
            var updatedSnapshot: SandboxRuntimeSnapshot? = null
            var updatedBytes: Long? = null
            try {
                withContext(ioDispatcher) {
                    clearResult = runCancellableCatching {
                        sandboxRuntimeGateway.clearSandboxStorage(sandbox)
                    }.fold(onSuccess = { it }, onFailure = { Result.failure(it) })
                    if (clearResult.isSuccess && sandbox != Sandbox.INCOGNITO) {
                        runCancellableCatching {
                            sslOverrideRepositoryStore?.clearForSandbox(sandbox)
                        }
                    }
                    updatedSnapshot = runCancellableCatching {
                        sandboxRuntimeGateway.snapshotRuntimeState()
                    }.getOrNull()
                    updatedBytes = runCancellableCatching {
                        sandboxRuntimeGateway.computeStorageBytes(sandbox)
                    }.getOrNull()
                }
            } finally {
                clearingSandboxes.remove(sandbox)
                clearSandboxJobs.remove(sandbox)
                state.update { current ->
                    val afterSnapshot = updatedSnapshot?.let { current.withRuntimeSnapshot(it) } ?: current
                    afterSnapshot.copy(
                        sandboxes = afterSnapshot.sandboxes.map { item ->
                            if (item.sandbox == sandbox) {
                                item.copy(
                                    isClearing = false,
                                    storageBytes = updatedBytes ?: item.storageBytes,
                                )
                            } else {
                                item
                            }
                        },
                    )
                }
            }
            if (clearResult.isSuccess) {
                emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.SANDBOX_CLEARED, arg = displayName))
                emitEffect(GlobalSettingsEffect.NotifyHomeChanged)
            } else {
                emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
            }
        }
    }

    fun handleSetSandboxEnabled(sandbox: Sandbox, enabled: Boolean) {
        if (sandbox.colorName == null) return
        val existingItem = state.value.sandboxes.firstOrNull { it.sandbox == sandbox }
        if (existingItem?.enabled == enabled) return
        val displayName = sandboxDisplayName(sandbox, existingItem?.customLabel)

        bumpMutation()
        state.update { current ->
            current.copy(
                sandboxes = current.sandboxes.map { item ->
                    if (item.sandbox == sandbox) item.copy(enabled = enabled) else item
                },
            )
        }
        enqueuePersistenceWrite {
            runCancellableCatching {
                liteAppRepository.setSandboxEnabled(sandbox, enabled)
            }.onSuccess {
                emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.SANDBOX_UPDATED, arg = displayName))
                emitEffect(GlobalSettingsEffect.NotifyHomeChanged)
            }.onFailure {
                emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                launchRefresh(hasVisitedSandboxes)
            }
        }
    }

    fun handleStopSandboxProcess(sandbox: Sandbox) {
        if (sandbox == Sandbox.DEFAULT) return
        scope.launch {
            val stopResult = runCancellableCatching {
                withContext(ioDispatcher) {
                    sandboxRuntimeGateway.stopSandboxProcess(sandbox)
                }
            }.fold(onSuccess = { it }, onFailure = { Result.failure(it) })
            val runtimeSnapshot = runCancellableCatching {
                withContext(ioDispatcher) { sandboxRuntimeGateway.snapshotRuntimeState() }
            }.getOrNull()
            if (runtimeSnapshot != null) {
                applyRuntimeSnapshot(runtimeSnapshot)
            }
            if (stopResult.isSuccess) {
                emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.SANDBOX_PROCESS_STOPPED))
                emitEffect(GlobalSettingsEffect.NotifyHomeChanged)
            } else {
                emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
            }
        }
    }

    fun handleReapIdleSandboxProcesses() {
        if (state.value.isReapingIdleSandboxes || reapIdleJob?.isActive == true) return
        state.update { it.copy(isReapingIdleSandboxes = true) }
        reapIdleJob = scope.launch {
            var reapResult: Result<SandboxReapReport> =
                Result.failure(IllegalStateException("Idle reap aborted"))
            var runtimeSnapshot: SandboxRuntimeSnapshot? = null
            try {
                withContext(ioDispatcher) {
                    reapResult = runCancellableCatching {
                        sandboxRuntimeGateway.reapIdleSandboxProcesses()
                    }.fold(onSuccess = { it }, onFailure = { Result.failure(it) })
                    runtimeSnapshot = runCancellableCatching {
                        sandboxRuntimeGateway.snapshotRuntimeState()
                    }.getOrNull()
                }
            } finally {
                state.update { current ->
                    val afterSnapshot = runtimeSnapshot?.let { current.withRuntimeSnapshot(it) } ?: current
                    afterSnapshot.copy(isReapingIdleSandboxes = false)
                }
            }
            reapResult.onSuccess { report ->
                if (report.reapedSandboxes.isNotEmpty()) {
                    emitEffect(
                        GlobalSettingsEffect.ShowToast(
                            AdminToastKey.SANDBOX_IDLE_REAPED,
                            arg = report.reapedSandboxes.size.toString(),
                        ),
                    )
                } else {
                    emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.SANDBOX_NO_IDLE_PROCESSES))
                }
                emitEffect(GlobalSettingsEffect.NotifyHomeChanged)
            }.onFailure {
                emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
            }
        }
    }

    fun handleOpenMaxSandboxProcessesPicker() {
        state.update {
            it.copy(
                activeModal = GlobalSettingsModal.MaxSandboxProcessesPicker(
                    selectedLimit = it.sandboxMaxConcurrentProcesses,
                ),
            )
        }
    }

    fun handleSelectMaxSandboxProcesses(rawLimit: Int) {
        val normalized = SandboxReaperConfig.normalizeMaxConcurrentProcesses(rawLimit)
        bumpMutation()
        state.update {
            it.copy(
                sandboxMaxConcurrentProcesses = normalized,
                activeModal = null,
            )
        }
        enqueuePersistenceWrite {
            runCancellableCatching {
                prefsRepository.setSandboxMaxConcurrentProcesses(normalized)
            }.onSuccess {
                emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.PREF_UPDATED))
            }.onFailure {
                emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                launchRefresh(hasVisitedSandboxes)
            }
        }
    }

    fun handleOpenSandboxIdleTimeoutPicker() {
        state.update {
            it.copy(
                activeModal = GlobalSettingsModal.SandboxIdleTimeoutPicker(
                    selectedMinutes = it.sandboxIdleTimeoutMinutes,
                ),
            )
        }
    }

    fun handleSelectSandboxIdleTimeout(rawMinutes: Int) {
        val normalized = SandboxReaperConfig.normalizeIdleTimeoutMinutes(rawMinutes)
        bumpMutation()
        state.update {
            it.copy(
                sandboxIdleTimeoutMinutes = normalized,
                activeModal = null,
            )
        }
        enqueuePersistenceWrite {
            runCancellableCatching {
                prefsRepository.setSandboxIdleTimeoutMinutes(normalized)
            }.onSuccess {
                emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.PREF_UPDATED))
            }.onFailure {
                emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                launchRefresh(hasVisitedSandboxes)
            }
        }
    }

    fun handleOpenCreateCustomProfileModal() {
        state.update {
            it.copy(
                activeModal = GlobalSettingsModal.CreateOrEditCustomProfile(
                    editingProfileId = null,
                    displayNameDraft = "",
                    colorHexDraft = GlobalSettingsModal.CreateOrEditCustomProfile.DEFAULT_CUSTOM_PROFILE_COLOR_HEX,
                    error = null,
                ),
            )
        }
    }

    fun handleOpenEditCustomProfileModal(profile: CustomSandboxProfile) {
        state.update {
            it.copy(
                activeModal = GlobalSettingsModal.CreateOrEditCustomProfile(
                    editingProfileId = profile.profileId,
                    displayNameDraft = profile.displayName,
                    colorHexDraft = profile.colorHex,
                    error = null,
                ),
            )
        }
    }

    fun handleUpdateCustomProfileFields(displayName: String, colorHex: String) {
        state.update { current ->
            val modal = current.activeModal as? GlobalSettingsModal.CreateOrEditCustomProfile
                ?: return@update current
            current.copy(
                activeModal = modal.copy(
                    displayNameDraft = displayName,
                    colorHexDraft = colorHex,
                    error = null,
                ),
            )
        }
    }

    fun handleSubmitCustomProfile() {
        val modal = state.value.activeModal as? GlobalSettingsModal.CreateOrEditCustomProfile ?: return
        val repo = sandboxPolicyRepository
        if (repo == null) {
            state.update { it.copy(activeModal = null) }
            emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
            return
        }

        val validName = SandboxProfileValidator.validateDisplayName(modal.displayNameDraft).getOrElse { err ->
            state.update {
                it.copy(activeModal = modal.copy(error = err.message ?: DEFAULT_CUSTOM_PROFILE_NAME_ERROR))
            }
            return
        }
        val validColor = SandboxProfileValidator.normalizeHexColor(modal.colorHexDraft).getOrElse { err ->
            state.update {
                it.copy(activeModal = modal.copy(error = err.message ?: DEFAULT_CUSTOM_PROFILE_COLOR_ERROR))
            }
            return
        }

        val editingId = modal.editingProfileId
        if (editingId == null && state.value.customProfiles.size >= SandboxId.MAX_CUSTOM_PROFILES) {
            state.update { it.copy(activeModal = null) }
            emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.CUSTOM_PROFILE_LIMIT_REACHED))
            return
        }

        state.update { it.copy(activeModal = null) }
        bumpMutation()
        enqueuePersistenceWrite {
            if (editingId == null) {
                val createdResult = runCancellableCatching {
                    repo.createCustomProfile(displayName = validName, colorHex = validColor)
                }
                createdResult.onSuccess { created ->
                    reloadLatestSandboxesIntoState()
                    emitEffect(
                        GlobalSettingsEffect.ShowToast(
                            AdminToastKey.CUSTOM_PROFILE_CREATED,
                            arg = created.displayName,
                        ),
                    )
                    emitEffect(GlobalSettingsEffect.NotifyHomeChanged)
                }.onFailure { err ->
                    val toastKey = if (err is IllegalStateException) {
                        AdminToastKey.CUSTOM_PROFILE_LIMIT_REACHED
                    } else {
                        AdminToastKey.OPERATION_FAILED
                    }
                    emitEffect(GlobalSettingsEffect.ShowToast(toastKey))
                }
            } else {
                val updatedResult = runCancellableCatching {
                    repo.updateCustomProfile(
                        profileId = editingId,
                        displayName = validName,
                        colorHex = validColor,
                    )
                }
                updatedResult.onSuccess { updated ->
                    reloadLatestSandboxesIntoState()
                    if (updated != null) {
                        emitEffect(
                            GlobalSettingsEffect.ShowToast(
                                AdminToastKey.CUSTOM_PROFILE_UPDATED,
                                arg = updated.displayName,
                            ),
                        )
                        emitEffect(GlobalSettingsEffect.NotifyHomeChanged)
                    }
                }.onFailure {
                    emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                }
            }
        }
    }

    fun handleSetCustomProfileEnabled(profileId: String, enabled: Boolean) {
        val repo = sandboxPolicyRepository ?: return
        val existingItem = state.value.customProfiles.firstOrNull { it.profile.profileId == profileId } ?: return
        if (existingItem.profile.enabled == enabled) return

        bumpMutation()
        state.update { current ->
            current.copy(
                customProfiles = current.customProfiles.map { item ->
                    if (item.profile.profileId == profileId) {
                        item.copy(profile = item.profile.copy(enabled = enabled))
                    } else {
                        item
                    }
                },
            )
        }
        enqueuePersistenceWrite {
            runCancellableCatching {
                repo.setCustomProfileEnabled(profileId, enabled)
            }.onSuccess { updated ->
                if (updated) {
                    emitEffect(
                        GlobalSettingsEffect.ShowToast(
                            AdminToastKey.CUSTOM_PROFILE_UPDATED,
                            arg = existingItem.profile.displayName,
                        ),
                    )
                    emitEffect(GlobalSettingsEffect.NotifyHomeChanged)
                }
            }.onFailure {
                emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                reloadLatestSandboxesIntoState()
            }
        }
    }

    fun handleRequestDeleteCustomProfile(profile: CustomSandboxProfile) {
        val item = state.value.customProfiles.firstOrNull { it.profile.profileId == profile.profileId }
        state.update {
            it.copy(
                activeModal = GlobalSettingsModal.ConfirmDeleteCustomProfile(
                    profile = item?.profile ?: profile,
                    assignedLiteAppCount = item?.assignedLiteAppCount ?: 0,
                    activeTaskCount = item?.activeTaskCount ?: 0,
                ),
            )
        }
    }

    fun handleConfirmDeleteCustomProfile(profileId: String) {
        val repo = sandboxPolicyRepository
        val displayName = state.value.customProfiles
            .firstOrNull { it.profile.profileId == profileId }
            ?.profile?.displayName
            ?: profileId
        state.update { it.copy(activeModal = null) }
        if (repo == null) return

        bumpMutation()
        enqueuePersistenceWrite {
            runCancellableCatching {
                // Must clear container storage before deleting profile row so no orphan WebView dir leaks.
                sandboxRuntimeGateway.clearSandboxStorageForId(SandboxId.CustomProfile(profileId)).getOrThrow()
                repo.deleteCustomProfile(profileId)
            }.onSuccess { deleted ->
                reloadLatestSandboxesIntoState()
                if (deleted) {
                    emitEffect(
                        GlobalSettingsEffect.ShowToast(
                            AdminToastKey.CUSTOM_PROFILE_DELETED,
                            arg = displayName,
                        ),
                    )
                    emitEffect(GlobalSettingsEffect.NotifyHomeChanged)
                }
            }.onFailure {
                emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
            }
        }
    }

    fun handleRequestClearCustomProfileStorage(profile: CustomSandboxProfile) {
        val item = state.value.customProfiles.firstOrNull { it.profile.profileId == profile.profileId }
        state.update {
            it.copy(
                activeModal = GlobalSettingsModal.ConfirmClearCustomProfile(
                    profile = item?.profile ?: profile,
                    activeTaskCount = item?.activeTaskCount ?: 0,
                ),
            )
        }
    }

    fun handleConfirmClearCustomProfileStorage(profileId: String) {
        state.update { it.copy(activeModal = null) }
        if (!clearingCustomProfiles.add(profileId)) return

        val displayName = state.value.customProfiles
            .firstOrNull { it.profile.profileId == profileId }
            ?.profile?.displayName
            ?: profileId
        setCustomProfileClearing(profileId, clearing = true)

        clearCustomProfileJobs[profileId]?.cancel()
        clearCustomProfileJobs[profileId] = scope.launch {
            var clearResult: Result<Unit> = Result.failure(IllegalStateException("Storage clear aborted"))
            var updatedBytes: Long? = null
            var updatedTasks: Int? = null
            try {
                withContext(ioDispatcher) {
                    val targetId = SandboxId.CustomProfile(profileId)
                    clearResult = runCancellableCatching {
                        sandboxRuntimeGateway.clearSandboxStorageForId(targetId)
                    }.fold(onSuccess = { it }, onFailure = { Result.failure(it) })
                    if (clearResult.isSuccess) {
                        runCancellableCatching {
                            sslOverrideRepositoryStore?.clearForSandbox(targetId)
                        }
                    }
                    updatedTasks = runCancellableCatching {
                        sandboxRuntimeGateway.snapshotCustomProfileTasks(profileId)
                    }.getOrNull()
                    updatedBytes = runCancellableCatching {
                        sandboxRuntimeGateway.computeStorageBytesForId(targetId)
                    }.getOrNull()
                }
            } finally {
                clearingCustomProfiles.remove(profileId)
                clearCustomProfileJobs.remove(profileId)
                state.update { current ->
                    val nextCustom = current.customProfiles.map { item ->
                        if (item.profile.profileId == profileId) {
                            item.copy(
                                isClearing = false,
                                activeTaskCount = updatedTasks ?: item.activeTaskCount,
                                storageBytes = updatedBytes ?: item.storageBytes,
                            )
                        } else {
                            item
                        }
                    }
                    current.copy(
                        customProfiles = nextCustom,
                        totalActiveBrowserTasks = current.sandboxes.sumOf { it.activeTaskCount } +
                            nextCustom.sumOf { it.activeTaskCount },
                    )
                }
            }
            if (clearResult.isSuccess) {
                emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.SANDBOX_CLEARED, arg = displayName))
                emitEffect(GlobalSettingsEffect.NotifyHomeChanged)
            } else {
                emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
            }
        }
    }

    fun handleRequestExportSandboxConfig() {
        emitEffect(GlobalSettingsEffect.LaunchExportSandboxConfigJson(GlobalSettingsViewModel.DEFAULT_SANDBOX_BACKUP_FILE_NAME))
    }

    fun handleExportSandboxConfigUriSelected(uriString: String?) {
        if (uriString.isNullOrBlank()) return
        if (state.value.isTransferringSandboxConfig || sandboxTransferJob?.isActive == true) return
        val repo = sandboxPolicyRepository
        val gateway = sandboxConfigTransferGateway
        if (repo == null || gateway == null) {
            emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.SANDBOX_BACKUP_FAILED))
            return
        }

        state.update { it.copy(isTransferringSandboxConfig = true) }
        sandboxTransferJob = scope.launch {
            val exportResult = runCancellableCatching {
                awaitPendingPersistenceWrites()
                val backup = withContext(ioDispatcher) {
                    val profiles = repo.getCustomProfiles()
                    val metadata = liteAppRepository.getSandboxMetadata()
                        .filter { it.sandbox.colorName != null }
                        .map { ManifestScopedSandboxMetadata(sandbox = it.sandbox, label = it.label, enabled = it.enabled) }
                    val policies = repo.getAllPolicies()
                    val domainRules = repo.getAllDomainRules()
                    SandboxConfigBackup(
                        schemaVersion = SandboxConfigBackup.CURRENT_SCHEMA_VERSION,
                        customProfiles = profiles,
                        sandboxMetadata = metadata,
                        policies = policies,
                        domainRules = domainRules,
                    )
                }
                val jsonPayload = withContext(defaultDispatcher) {
                    SandboxConfigBackupCodec.encode(backup)
                }
                withContext(ioDispatcher) {
                    gateway.writeJsonToUri(uriString, jsonPayload).getOrThrow()
                }
            }
            coroutineContext.ensureActive()

            state.update { it.copy(isTransferringSandboxConfig = false) }
            exportResult.onSuccess {
                emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.SANDBOX_BACKUP_EXPORTED))
            }.onFailure {
                emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.SANDBOX_BACKUP_FAILED))
            }
        }
    }

    fun handleRequestImportSandboxConfig() {
        emitEffect(GlobalSettingsEffect.LaunchImportSandboxConfigJson)
    }

    fun handleImportSandboxConfigUriSelected(uriString: String?) {
        if (uriString.isNullOrBlank()) return
        if (state.value.isTransferringSandboxConfig || sandboxTransferJob?.isActive == true) return
        val repo = sandboxPolicyRepository
        val gateway = sandboxConfigTransferGateway
        if (repo == null || gateway == null) {
            emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.SANDBOX_BACKUP_FAILED))
            return
        }

        state.update { it.copy(isTransferringSandboxConfig = true) }
        sandboxTransferJob = scope.launch {
            val importResult = runCancellableCatching {
                awaitPendingPersistenceWrites()
                val rawJson = withContext(ioDispatcher) {
                    gateway.readJsonFromUri(uriString).getOrThrow()
                }
                val parsed = withContext(defaultDispatcher) {
                    SandboxConfigBackupCodec.decodeAndNormalize(rawJson).getOrThrow()
                }
                val report = withContext(ioDispatcher) {
                    repo.importConfigBackup(parsed.backup)
                }
                val refreshed = loadSandboxes(includeStorageBytes = hasVisitedSandboxes)
                Triple(report, parsed.totalSkipped, refreshed)
            }
            coroutineContext.ensureActive()

            importResult.onSuccess { (report, totalSkipped, refreshed) ->
                state.update { current ->
                    current.copy(
                        isTransferringSandboxConfig = false,
                        sandboxes = mergeSandboxItemsPreservingClearing(refreshed.items, current.sandboxes),
                        customProfiles = mergeCustomProfilesPreservingClearing(
                            refreshed.customProfiles,
                            current.customProfiles,
                        ),
                        supportsMultiProfile = refreshed.supportsMultiProfile,
                        totalActiveBrowserTasks = refreshed.totalActiveBrowserTasks,
                        totalRunningSandboxProcesses = refreshed.totalRunningSandboxProcesses,
                        totalRunningRssBytes = refreshed.totalRunningRssBytes,
                        sandboxMaxConcurrentProcesses = refreshed.maxConcurrentProcesses,
                        sandboxIdleTimeoutMinutes = refreshed.idleTimeoutMinutes,
                    )
                }
                emitEffect(GlobalSettingsEffect.NotifyHomeChanged)
                emitEffect(
                    GlobalSettingsEffect.ShowToast(
                        key = AdminToastKey.SANDBOX_BACKUP_RESTORED,
                        arg = formatSandboxImportSummary(report, totalSkipped),
                    ),
                )
            }.onFailure {
                state.update { it.copy(isTransferringSandboxConfig = false) }
                emitEffect(GlobalSettingsEffect.ShowToast(AdminToastKey.SANDBOX_BACKUP_FAILED))
            }
        }
    }

    private suspend fun reloadLatestSandboxesIntoState() {
        val snapshot = runCancellableCatching {
            loadSandboxes(includeStorageBytes = hasVisitedSandboxes)
        }.getOrNull() ?: return
        state.update { current ->
            current.copy(
                sandboxes = mergeSandboxItemsPreservingClearing(snapshot.items, current.sandboxes),
                customProfiles = mergeCustomProfilesPreservingClearing(
                    snapshot.customProfiles,
                    current.customProfiles,
                ),
                supportsMultiProfile = snapshot.supportsMultiProfile,
                totalActiveBrowserTasks = snapshot.totalActiveBrowserTasks,
                totalRunningSandboxProcesses = snapshot.totalRunningSandboxProcesses,
                totalRunningRssBytes = snapshot.totalRunningRssBytes,
                sandboxMaxConcurrentProcesses = snapshot.maxConcurrentProcesses,
                sandboxIdleTimeoutMinutes = snapshot.idleTimeoutMinutes,
            )
        }
    }

    private fun buildPolicySummaries(
        policies: List<SandboxPolicy>,
        domainRules: List<SandboxDomainRule>,
    ): Map<String, SandboxPolicySummaryUi> {
        val ruleCounts = domainRules.groupingBy { it.sandboxId.storageKey }.eachCount()
        val policiesByKey = policies.associateBy { it.sandboxId.storageKey }
        val keys = policiesByKey.keys + ruleCounts.keys
        return keys.associateWith { key ->
            val policy = policiesByKey[key]
            SandboxPolicySummaryUi(
                proxyScheme = policy?.proxy?.scheme,
                ephemeral = policy?.ephemeral == true,
                flagSecure = policy?.flagSecure == true,
                requireAuth = policy?.requireAuth == true,
                outboundMode = policy?.outboundMode ?: OutboundContainmentMode.ALLOW_ALL,
                domainRuleCount = ruleCounts[key] ?: 0,
            )
        }
    }

    private fun buildSandboxItems(
        liteApps: List<LiteAppSummary>,
        metadata: List<SandboxMetadata>,
        runtimeSnapshot: SandboxRuntimeSnapshot,
        storageBySandbox: Map<Sandbox, Long?>,
        policySummaries: Map<String, SandboxPolicySummaryUi>,
    ): List<SandboxItemUi> {
        val metadataBySandbox = metadata.associateBy { it.sandbox }
        val assignedCounts = liteApps.groupingBy { app ->
            SandboxId.parseOrDefault(app.sandbox).storageKey
        }.eachCount()
        return Sandbox.entries.map { sandbox ->
            val meta = metadataBySandbox[sandbox]
            val label = meta?.label?.trim()?.takeIf { it.isNotEmpty() && sandbox.isRenameable() }
            val enabled = if (sandbox.colorName != null) meta?.enabled ?: true else true
            val processInfo = runtimeSnapshot.runningProcesses[sandbox]
            val defaultSummary = if (sandbox == Sandbox.INCOGNITO) {
                SandboxPolicySummaryUi(ephemeral = true)
            } else {
                SandboxPolicySummaryUi()
            }
            SandboxItemUi(
                sandbox = sandbox,
                customLabel = label,
                enabled = enabled,
                assignedLiteAppCount = assignedCounts[sandbox.suffix] ?: 0,
                activeTaskCount = runtimeSnapshot.tasks.countsBySandbox[sandbox] ?: 0,
                isProcessRunning = processInfo != null,
                isProcessForeground = processInfo?.isForeground == true,
                processRssBytes = processInfo?.rssBytes,
                lastActiveMs = processInfo?.lastActiveMs,
                storageBytes = storageBySandbox[sandbox],
                isClearing = sandbox in clearingSandboxes,
                policySummary = policySummaries[sandbox.suffix] ?: defaultSummary,
            )
        }
    }

    private fun buildCustomProfileItems(
        liteApps: List<LiteAppSummary>,
        customProfiles: List<CustomSandboxProfile>,
        customTaskCounts: Map<String, Int>,
        storageByProfileId: Map<String, Long?>,
        policySummaries: Map<String, SandboxPolicySummaryUi>,
    ): List<CustomSandboxProfileUi> {
        val assignedCounts = liteApps.groupingBy { app ->
            SandboxId.parseOrDefault(app.sandbox).storageKey
        }.eachCount()
        return customProfiles.map { profile ->
            CustomSandboxProfileUi(
                profile = profile,
                assignedLiteAppCount = assignedCounts[profile.profileId] ?: 0,
                activeTaskCount = customTaskCounts[profile.profileId] ?: 0,
                storageBytes = storageByProfileId[profile.profileId],
                isClearing = profile.profileId in clearingCustomProfiles,
                policySummary = policySummaries[profile.profileId] ?: SandboxPolicySummaryUi(),
            )
        }
    }

    private fun applyRuntimeSnapshot(snapshot: SandboxRuntimeSnapshot) {
        state.update { current -> current.withRuntimeSnapshot(snapshot) }
    }

    private fun GlobalSettingsUiState.withRuntimeSnapshot(
        snapshot: SandboxRuntimeSnapshot,
    ): GlobalSettingsUiState = copy(
        totalActiveBrowserTasks = snapshot.tasks.totalBrowserTasks + customProfiles.sumOf { it.activeTaskCount },
        totalRunningSandboxProcesses = snapshot.totalRunningSandboxProcesses,
        totalRunningRssBytes = snapshot.totalRssBytes,
        sandboxes = sandboxes.map { item ->
            val proc = snapshot.runningProcesses[item.sandbox]
            item.copy(
                activeTaskCount = snapshot.tasks.countsBySandbox[item.sandbox] ?: 0,
                isProcessRunning = proc != null,
                isProcessForeground = proc?.isForeground == true,
                processRssBytes = proc?.rssBytes,
                lastActiveMs = proc?.lastActiveMs,
            )
        },
    )

    private fun setSandboxClearing(sandbox: Sandbox, clearing: Boolean) {
        state.update { current ->
            current.copy(
                sandboxes = current.sandboxes.map { item ->
                    if (item.sandbox == sandbox) item.copy(isClearing = clearing) else item
                },
            )
        }
    }

    private fun setCustomProfileClearing(profileId: String, clearing: Boolean) {
        state.update { current ->
            current.copy(
                customProfiles = current.customProfiles.map { item ->
                    if (item.profile.profileId == profileId) item.copy(isClearing = clearing) else item
                },
            )
        }
    }

    private fun formatSandboxImportSummary(
        report: SandboxConfigImportReport,
        decodeSkipped: Int,
    ): String {
        val skipped = decodeSkipped + report.skippedDueToLimitCount
        val base = "${report.importedProfiles} profiles, ${report.updatedPolicies} policies, ${report.importedRules} rules"
        return if (skipped > 0) "$base ($skipped skipped)" else base
    }

    private fun Sandbox.isRenameable(): Boolean =
        this != Sandbox.DEFAULT && this != Sandbox.INCOGNITO

    private fun sandboxDisplayName(sandbox: Sandbox, customLabel: String?): String =
        customLabel ?: sandbox.colorName ?: when (sandbox) {
            Sandbox.INCOGNITO -> INCOGNITO_SANDBOX_DISPLAY_NAME
            else -> DEFAULT_SANDBOX_DISPLAY_NAME
        }

    private companion object {
        private const val DEFAULT_SANDBOX_DISPLAY_NAME: String = "Default"
        private const val INCOGNITO_SANDBOX_DISPLAY_NAME: String = "Incognito"
        private const val DEFAULT_SANDBOX_LABEL_ERROR: String = "Invalid sandbox label"
        private const val DEFAULT_CUSTOM_PROFILE_NAME_ERROR: String = "Invalid container name"
        private const val DEFAULT_CUSTOM_PROFILE_COLOR_ERROR: String = "Invalid hex color"
    }
}
