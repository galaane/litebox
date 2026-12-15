package ai.id.vasperalabs.litebox.feature.admin.sandbox

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import ai.id.vasperalabs.litebox.core.database.LiteAppRepository
import ai.id.vasperalabs.litebox.core.database.SandboxPolicyRepository
import ai.id.vasperalabs.litebox.core.domain.emitBuffered
import ai.id.vasperalabs.litebox.core.domain.runCancellableCatching
import ai.id.vasperalabs.litebox.core.domain.sandbox.SandboxUiSnapshot
import ai.id.vasperalabs.litebox.core.domain.sandbox.SandboxUiSnapshotLoader
import ai.id.vasperalabs.litebox.core.model.DomainUserAgentRuleValidator
import ai.id.vasperalabs.litebox.core.model.ProxyScheme
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxDomainRule
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.model.SandboxPolicy
import ai.id.vasperalabs.litebox.core.model.SandboxPolicyValidator
import ai.id.vasperalabs.litebox.core.model.SandboxProxyConfig
import ai.id.vasperalabs.litebox.core.network.ProxyTestResult
import ai.id.vasperalabs.litebox.feature.admin.AdminToastKey
import ai.id.vasperalabs.litebox.feature.admin.BiometricCapabilityGateway
import ai.id.vasperalabs.litebox.feature.admin.ProxyTestGateway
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
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

/**
 * ViewModel owning `SandboxPolicyEditorScreen`: per-sandbox proxy configuration & reachability test,
 * ephemeral auto-wipe, `FLAG_SECURE`, biometric/device lock, outbound containment, and domain rules.
 */
class SandboxPolicyViewModel(
    private val sandboxPolicyRepository: SandboxPolicyRepository,
    private val liteAppRepository: LiteAppRepository,
    private val proxyTestGateway: ProxyTestGateway,
    private val biometricCapabilityGateway: BiometricCapabilityGateway,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {
    private val _state = MutableStateFlow(SandboxPolicyUiState())
    val state: StateFlow<SandboxPolicyUiState> = _state.asStateFlow()

    private val _effects = Channel<SandboxPolicyEffect>(Channel.BUFFERED)
    val effects: Flow<SandboxPolicyEffect> = _effects.receiveAsFlow()

    private val sandboxSnapshotLoader = SandboxUiSnapshotLoader(
        liteAppRepository = liteAppRepository,
        sandboxPolicyRepository = sandboxPolicyRepository,
        ioDispatcher = ioDispatcher,
    )

    @Volatile
    private var cachedAllRules: List<SandboxDomainRule> = emptyList()

    @Volatile
    private var cachedLabelsByStorageKey: Map<String, String> = emptyMap()

    @Volatile
    private var cachedCustomProfileIds: Set<String> = emptySet()

    @Volatile
    private var hasLoadedSandbox: Boolean = false

    @Volatile
    private var lastLoadedPersistedPolicy: SandboxPolicy? = null

    private val loadGeneration = AtomicLong(0L)

    private var loadJob: Job? = null
    private var proxyTestJob: Job? = null
    private var savePolicyJob: Job? = null
    private var domainRuleJob: Job? = null

    init {
        viewModelScope.launch {
            sandboxPolicyRepository.observeAllDomainRules().collect { allRules ->
                cachedAllRules = allRules
                _state.update { current ->
                    if (current.isLoading || !hasLoadedSandbox) {
                        current
                    } else {
                        current.copy(
                            domainRules = allRules.filter { it.sandboxId == current.sandboxId },
                            allDomainRulesCount = allRules.size,
                        )
                    }
                }
            }
        }
    }

    private var isStale: Boolean = false

    /** Marks sandbox policy state stale after sibling ViewModel changes until the editor route becomes active. */
    fun markStale() {
        isStale = true
    }

    /** Reloads active sandbox policy state if marked stale while the editor was inactive. */
    fun refreshIfStale() {
        if (isStale) {
            isStale = false
            refreshFromPersistence()
        }
    }

    /** Refreshes metadata, custom profiles, policy, and rules on host start if a sandbox is loaded. */
    fun refreshOnHostStart() {
        isStale = false
        if (!hasLoadedSandbox) return
        refreshActiveSandboxInPlace()
    }

    /** Reloads persisted sandbox metadata, custom profiles, policy, and rules after sibling ViewModel changes. */
    fun refreshFromPersistence() {
        isStale = false
        if (!hasLoadedSandbox) return
        refreshActiveSandboxInPlace()
    }

    /** Handles a typed user event from `SandboxPolicyEditorScreen` or `AdminModalHost`. */
    fun onEvent(event: SandboxPolicyEvent) {
        when (event) {
            is SandboxPolicyEvent.LoadSandbox -> {
                isStale = false
                loadSandbox(SandboxId.parseOrDefault(event.rawSandboxId))
            }
            SandboxPolicyEvent.Refresh -> loadSandbox(_state.value.sandboxId)
            is SandboxPolicyEvent.SetProxyEnabled -> updateProxyDraftIfSupported {
                copy(proxyEnabled = event.enabled, proxyValidationError = null, proxyTestStatus = null)
            }
            is SandboxPolicyEvent.SelectProxyScheme -> updateProxyDraftIfSupported {
                copy(proxyScheme = event.scheme, proxyValidationError = null, proxyTestStatus = null)
            }
            is SandboxPolicyEvent.UpdateProxyHost -> updateProxyDraftIfSupported {
                copy(proxyHostDraft = event.host, proxyValidationError = null, proxyTestStatus = null)
            }
            is SandboxPolicyEvent.UpdateProxyPort -> updateProxyDraftIfSupported {
                copy(proxyPortDraft = event.port, proxyValidationError = null, proxyTestStatus = null)
            }
            is SandboxPolicyEvent.UpdateProxyBypassRules -> updateProxyDraftIfSupported {
                copy(proxyBypassRulesDraft = event.rawRules, proxyValidationError = null, proxyTestStatus = null)
            }
            is SandboxPolicyEvent.SetProxyReverseBypass -> updateProxyDraftIfSupported {
                copy(proxyReverseBypass = event.reverse, proxyValidationError = null, proxyTestStatus = null)
            }
            SandboxPolicyEvent.TestProxyConnection -> handleTestProxyConnection()
            is SandboxPolicyEvent.SetEphemeral -> handleSetEphemeral(event.enabled)
            is SandboxPolicyEvent.SetFlagSecure -> _state.update { it.copy(flagSecure = event.enabled) }
            is SandboxPolicyEvent.SetRequireAuth -> handleSetRequireAuth(event.enabled)
            is SandboxPolicyEvent.SelectAuthTimeout -> _state.update { it.copy(authTimeout = event.timeout) }
            is SandboxPolicyEvent.SelectOutboundMode -> _state.update { it.copy(outboundMode = event.mode) }
            SandboxPolicyEvent.SavePolicy -> handleSavePolicy()
            SandboxPolicyEvent.OpenAddDomainRuleModal -> handleOpenAddDomainRuleModal()
            is SandboxPolicyEvent.OpenEditDomainRuleModal -> handleOpenEditDomainRuleModal(event.rule)
            is SandboxPolicyEvent.UpdateDomainRuleFields -> handleUpdateDomainRuleFields(event.hostPattern, event.enabled)
            SandboxPolicyEvent.SubmitDomainRule -> handleSubmitDomainRule()
            is SandboxPolicyEvent.ToggleDomainRuleEnabled -> handleToggleDomainRuleEnabled(event.hostPattern, event.enabled)
            is SandboxPolicyEvent.RequestDeleteDomainRule -> handleRequestDeleteDomainRule(event.rule)
            is SandboxPolicyEvent.ConfirmDeleteDomainRule -> handleConfirmDeleteDomainRule(event.rule)
            SandboxPolicyEvent.DismissModal -> handleDismissModal()
        }
    }

    override fun onCleared() {
        super.onCleared()
        loadJob?.cancel()
        loadJob = null
        proxyTestJob?.cancel()
        proxyTestJob = null
        savePolicyJob?.cancel()
        savePolicyJob = null
        domainRuleJob?.cancel()
        domainRuleJob = null
    }

    private fun loadSandbox(targetId: SandboxId) {
        hasLoadedSandbox = true
        val generation = loadGeneration.incrementAndGet()
        lastLoadedPersistedPolicy = null
        loadJob?.cancel()
        proxyTestJob?.cancel()
        proxyTestJob = null
        _state.update {
            it.copy(
                isLoading = true,
                sandboxId = targetId,
                proxyValidationError = null,
                proxyTestStatus = null,
                isTestingProxy = false,
                isSavingPolicy = false,
                activeModal = null,
            )
        }
        loadJob = viewModelScope.launch {
            val result = fetchPolicySnapshot(targetId)
            coroutineContext.ensureActive()
            if (loadGeneration.get() != generation || _state.value.sandboxId != targetId) return@launch
            result.onSuccess { snapshot ->
                applyLoadedSnapshot(
                    snapshot = snapshot,
                    preserveDirtyDraft = false,
                    expectedGeneration = generation,
                )
            }.onFailure {
                _state.update { current ->
                    if (current.sandboxId == targetId && loadGeneration.get() == generation) {
                        current.copy(isLoading = false)
                    } else {
                        current
                    }
                }
                emitEffect(SandboxPolicyEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
            }
        }
    }

    private fun refreshActiveSandboxInPlace() {
        val targetId = _state.value.sandboxId
        val generation = loadGeneration.get()
        loadJob?.cancel()
        loadJob = viewModelScope.launch {
            val result = fetchPolicySnapshot(targetId)
            coroutineContext.ensureActive()
            if (loadGeneration.get() != generation || _state.value.sandboxId != targetId) return@launch
            result.onSuccess { snapshot ->
                applyLoadedSnapshot(
                    snapshot = snapshot,
                    preserveDirtyDraft = true,
                    expectedGeneration = generation,
                )
            }.onFailure {
                emitEffect(SandboxPolicyEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
            }
        }
    }

    private suspend fun fetchPolicySnapshot(targetId: SandboxId): Result<LoadedPolicySnapshot> =
        runCancellableCatching {
            withContext(ioDispatcher) {
                val sandboxSnapshot = sandboxSnapshotLoader.loadUiSnapshot(
                    supportsMultiProfileProvider = {
                        biometricCapabilityGateway.isMultiProfileSupported()
                    },
                    ignoreCustomProfileErrors = false,
                )
                val policy = sandboxPolicyRepository.getPolicy(targetId)
                val allRules = sandboxPolicyRepository.getAllDomainRules()
                val canAuth = runCatching {
                    biometricCapabilityGateway.canAuthenticateWithBiometricOrDeviceCredential()
                }.getOrDefault(false)
                LoadedPolicySnapshot(
                    sandboxId = targetId,
                    policy = policy,
                    sandboxSnapshot = sandboxSnapshot,
                    allRules = allRules,
                    canAuthenticate = canAuth,
                )
            }
        }

    private fun applyLoadedSnapshot(
        snapshot: LoadedPolicySnapshot,
        preserveDirtyDraft: Boolean,
        expectedGeneration: Long,
    ) {
        if (loadGeneration.get() != expectedGeneration || _state.value.sandboxId != snapshot.sandboxId) {
            return
        }
        val labels = snapshot.sandboxSnapshot.buildDisplayNamesByStorageKey()
        cachedAllRules = snapshot.allRules
        cachedLabelsByStorageKey = labels
        cachedCustomProfileIds = snapshot.sandboxSnapshot.customProfilesById.keys

        val targetId = snapshot.sandboxId
        val supportsProxy = SandboxPolicyValidator.supportsPerSandboxProxy(targetId)
        val isIncognito = targetId == SandboxId.BuiltIn(Sandbox.INCOGNITO)
        val customProfile = (targetId as? SandboxId.CustomProfile)?.let { id ->
            snapshot.sandboxSnapshot.customProfilesById[id.profileId]
        }
        val builtInMetaLabel = (targetId as? SandboxId.BuiltIn)?.let { id ->
            snapshot.sandboxSnapshot.labelsBySandbox[id.sandbox]
        }
        val displayName = labels[targetId.storageKey] ?: targetId.routeKey
        val proxy = snapshot.policy.proxy?.takeIf { supportsProxy }
        val canOwnDomainRules = SandboxPolicyValidator.isAllowedDomainRuleTarget(targetId, cachedCustomProfileIds)
        val previousPersisted = lastLoadedPersistedPolicy
        val savingInProgress = savePolicyJob?.isActive == true

        _state.update { current ->
            if (current.sandboxId != targetId || loadGeneration.get() != expectedGeneration) {
                return@update current
            }
            val keepLocalDraft = preserveDirtyDraft &&
                !current.isLoading &&
                (savingInProgress || isPolicyDraftDirty(current, previousPersisted))
            val resolvedEphemeral = if (isIncognito) true else snapshot.policy.ephemeral
            if (keepLocalDraft) {
                current.copy(
                    isLoading = false,
                    displayName = displayName,
                    customProfile = customProfile,
                    customLabel = builtInMetaLabel,
                    supportsProxy = supportsProxy,
                    isIncognito = isIncognito,
                    canOwnDomainRules = canOwnDomainRules,
                    supportsBiometricOrDeviceCredential = snapshot.canAuthenticate,
                    supportsMultiProfile = snapshot.sandboxSnapshot.supportsMultiProfile,
                    domainRules = snapshot.allRules.filter { rule -> rule.sandboxId == targetId },
                    allDomainRulesCount = snapshot.allRules.size,
                )
            } else {
                SandboxPolicyUiState(
                    isLoading = false,
                    sandboxId = targetId,
                    displayName = displayName,
                    customProfile = customProfile,
                    customLabel = builtInMetaLabel,
                    supportsProxy = supportsProxy,
                    isIncognito = isIncognito,
                    canOwnDomainRules = canOwnDomainRules,
                    supportsBiometricOrDeviceCredential = snapshot.canAuthenticate,
                    supportsMultiProfile = snapshot.sandboxSnapshot.supportsMultiProfile,
                    proxyEnabled = proxy != null,
                    proxyScheme = proxy?.scheme ?: ProxyScheme.SOCKS5,
                    proxyHostDraft = proxy?.host.orEmpty(),
                    proxyPortDraft = proxy?.port?.toString().orEmpty(),
                    proxyBypassRulesDraft = proxy?.bypassRules?.joinToString(", ").orEmpty(),
                    proxyReverseBypass = proxy?.reverseBypass == true,
                    proxyTestStatus = if (preserveDirtyDraft) current.proxyTestStatus else null,
                    isTestingProxy = if (preserveDirtyDraft) current.isTestingProxy else false,
                    ephemeral = resolvedEphemeral,
                    flagSecure = snapshot.policy.flagSecure,
                    requireAuth = snapshot.policy.requireAuth,
                    authTimeout = snapshot.policy.authTimeout,
                    outboundMode = snapshot.policy.outboundMode,
                    domainRules = snapshot.allRules.filter { rule -> rule.sandboxId == targetId },
                    allDomainRulesCount = snapshot.allRules.size,
                    isSavingPolicy = if (preserveDirtyDraft) current.isSavingPolicy else false,
                    activeModal = if (preserveDirtyDraft) current.activeModal else null,
                )
            }
        }
        lastLoadedPersistedPolicy = snapshot.policy
    }

    private fun isPolicyDraftDirty(
        current: SandboxPolicyUiState,
        persisted: SandboxPolicy?,
    ): Boolean {
        if (persisted == null) return false
        val supportsProxy = SandboxPolicyValidator.supportsPerSandboxProxy(current.sandboxId)
        val persistedProxy = persisted.proxy?.takeIf { supportsProxy }
        val persistedEphemeral = if (current.isIncognito) true else persisted.ephemeral
        return current.proxyEnabled != (persistedProxy != null) ||
            current.proxyScheme != (persistedProxy?.scheme ?: ProxyScheme.SOCKS5) ||
            current.proxyHostDraft != persistedProxy?.host.orEmpty() ||
            current.proxyPortDraft != persistedProxy?.port?.toString().orEmpty() ||
            current.proxyBypassRulesDraft != persistedProxy?.bypassRules?.joinToString(", ").orEmpty() ||
            current.proxyReverseBypass != (persistedProxy?.reverseBypass == true) ||
            current.ephemeral != persistedEphemeral ||
            current.flagSecure != persisted.flagSecure ||
            current.requireAuth != persisted.requireAuth ||
            current.authTimeout != persisted.authTimeout ||
            current.outboundMode != persisted.outboundMode
    }

    private inline fun updateProxyDraftIfSupported(
        transform: SandboxPolicyUiState.() -> SandboxPolicyUiState,
    ) {
        _state.update { current ->
            if (!current.supportsProxy) current else current.transform()
        }
    }

    private fun handleTestProxyConnection() {
        val current = _state.value
        if (!current.supportsProxy || current.isTestingProxy) return

        val config = validateProxyDraft(current).getOrElse { err ->
            val reason = err.message ?: DEFAULT_PROXY_ERROR
            _state.update {
                it.copy(
                    proxyValidationError = reason,
                    proxyTestStatus = ProxyTestStatusUi.InvalidConfig(reason),
                )
            }
            return
        }

        proxyTestJob?.cancel()
        _state.update {
            it.copy(
                isTestingProxy = true,
                proxyValidationError = null,
                proxyTestStatus = null,
            )
        }
        proxyTestJob = viewModelScope.launch {
            val result = runCancellableCatching {
                withContext(ioDispatcher) { proxyTestGateway.testProxy(config) }
            }.getOrElse { err ->
                ProxyTestResult.Unreachable(err.message ?: DEFAULT_PROXY_UNREACHABLE_ERROR)
            }
            coroutineContext.ensureActive()

            val mappedStatus = when (result) {
                is ProxyTestResult.Reachable -> ProxyTestStatusUi.Reachable(result.latencyMs)
                is ProxyTestResult.Unreachable -> ProxyTestStatusUi.Unreachable(result.reason)
                is ProxyTestResult.InvalidConfig -> ProxyTestStatusUi.InvalidConfig(result.reason)
            }
            _state.update {
                it.copy(
                    isTestingProxy = false,
                    proxyTestStatus = mappedStatus,
                    proxyValidationError = if (mappedStatus is ProxyTestStatusUi.InvalidConfig) {
                        mappedStatus.reason
                    } else {
                        null
                    },
                )
            }
        }
    }

    private fun handleSetEphemeral(enabled: Boolean) {
        _state.update { current ->
            val effective = if (current.isIncognito) true else enabled
            current.copy(ephemeral = effective)
        }
    }

    private fun handleSetRequireAuth(enabled: Boolean) {
        _state.update { current ->
            if (enabled && !current.supportsBiometricOrDeviceCredential) {
                current
            } else {
                current.copy(requireAuth = enabled)
            }
        }
    }

    private fun handleSavePolicy() {
        val current = _state.value
        if (current.isSavingPolicy || savePolicyJob?.isActive == true) return

        val validatedProxy = if (current.supportsProxy && current.proxyEnabled) {
            validateProxyDraft(current).getOrElse { err ->
                _state.update {
                    it.copy(proxyValidationError = err.message ?: DEFAULT_PROXY_ERROR)
                }
                return
            }
        } else {
            null
        }

        val effectiveRequireAuth = if (current.supportsBiometricOrDeviceCredential) {
            current.requireAuth
        } else {
            false
        }
        val policy = SandboxPolicy(
            sandboxId = current.sandboxId,
            proxy = validatedProxy,
            ephemeral = if (current.isIncognito) true else current.ephemeral,
            flagSecure = current.flagSecure,
            requireAuth = effectiveRequireAuth,
            authTimeout = current.authTimeout,
            outboundMode = current.outboundMode,
        )

        val originSandboxId = current.sandboxId
        val originDisplayName = current.displayName
        val originGeneration = loadGeneration.get()

        _state.update { it.copy(isSavingPolicy = true, proxyValidationError = null) }
        savePolicyJob = viewModelScope.launch {
            val saveResult = runCancellableCatching {
                withContext(ioDispatcher) {
                    sandboxPolicyRepository.upsertPolicy(policy)
                    sandboxPolicyRepository.getPolicy(originSandboxId)
                }
            }
            coroutineContext.ensureActive()

            saveResult.onSuccess { persisted ->
                emitEffect(SandboxPolicyEffect.NotifySandboxDataChanged)
                if (loadGeneration.get() != originGeneration || _state.value.sandboxId != originSandboxId) {
                    return@launch
                }
                lastLoadedPersistedPolicy = persisted
                _state.update { latest ->
                    if (latest.sandboxId != originSandboxId || loadGeneration.get() != originGeneration) {
                        return@update latest
                    }
                    val savedProxy = persisted.proxy?.takeIf { latest.supportsProxy }
                    latest.copy(
                        isSavingPolicy = false,
                        proxyEnabled = savedProxy != null,
                        proxyScheme = savedProxy?.scheme ?: latest.proxyScheme,
                        proxyHostDraft = savedProxy?.host ?: if (savedProxy == null && !latest.proxyEnabled) latest.proxyHostDraft else "",
                        proxyPortDraft = savedProxy?.port?.toString() ?: if (savedProxy == null && !latest.proxyEnabled) latest.proxyPortDraft else "",
                        proxyBypassRulesDraft = savedProxy?.bypassRules?.joinToString(", ")
                            ?: if (savedProxy == null && !latest.proxyEnabled) latest.proxyBypassRulesDraft else "",
                        proxyReverseBypass = savedProxy?.reverseBypass ?: latest.proxyReverseBypass,
                        ephemeral = if (latest.isIncognito) true else persisted.ephemeral,
                        flagSecure = persisted.flagSecure,
                        requireAuth = persisted.requireAuth,
                        authTimeout = persisted.authTimeout,
                        outboundMode = persisted.outboundMode,
                    )
                }
                emitEffect(
                    SandboxPolicyEffect.ShowToast(
                        AdminToastKey.SANDBOX_POLICY_SAVED,
                        arg = originDisplayName,
                    ),
                )
            }.onFailure { err ->
                if (loadGeneration.get() != originGeneration || _state.value.sandboxId != originSandboxId) {
                    return@launch
                }
                _state.update { latest ->
                    if (latest.sandboxId != originSandboxId || loadGeneration.get() != originGeneration) {
                        latest
                    } else {
                        latest.copy(
                            isSavingPolicy = false,
                            proxyValidationError = err.message ?: DEFAULT_POLICY_SAVE_ERROR,
                        )
                    }
                }
                emitEffect(SandboxPolicyEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
            }
        }
    }

    private fun handleOpenAddDomainRuleModal() {
        if (!_state.value.canOwnDomainRules) return
        _state.update {
            it.copy(
                activeModal = SandboxPolicyModal.EditDomainRule(
                    editingHostPattern = null,
                    hostPatternDraft = "",
                    enabled = true,
                ),
            )
        }
    }

    private fun handleOpenEditDomainRuleModal(rule: SandboxDomainRule) {
        if (!_state.value.canOwnDomainRules) return
        _state.update {
            it.copy(
                activeModal = SandboxPolicyModal.EditDomainRule(
                    editingHostPattern = rule.hostPattern,
                    hostPatternDraft = rule.hostPattern,
                    enabled = rule.enabled,
                ),
            )
        }
    }

    private fun handleUpdateDomainRuleFields(hostPattern: String, enabled: Boolean) {
        _state.update { current ->
            val modal = current.activeModal as? SandboxPolicyModal.EditDomainRule ?: return@update current
            if (modal.isSaving) return@update current
            val reassignment = detectOtherSandboxOwner(hostPattern, current.sandboxId)
            current.copy(
                activeModal = modal.copy(
                    hostPatternDraft = hostPattern,
                    enabled = enabled,
                    existingOwnerLabel = reassignment,
                    isReassigningFromOtherSandbox = reassignment != null,
                    error = null,
                ),
            )
        }
    }

    private fun handleSubmitDomainRule() {
        val current = _state.value
        if (!current.canOwnDomainRules) return
        val modal = current.activeModal as? SandboxPolicyModal.EditDomainRule ?: return
        if (modal.isSaving || domainRuleJob?.isActive == true) return

        val normalizedHost = DomainUserAgentRuleValidator
            .normalizeAndValidateHostPattern(modal.hostPatternDraft)
            .getOrElse { err ->
                _state.update {
                    it.copy(activeModal = modal.copy(error = err.message ?: DEFAULT_HOST_PATTERN_ERROR))
                }
                return
            }

        val rule = SandboxDomainRule(
            hostPattern = normalizedHost,
            sandboxId = current.sandboxId,
            enabled = modal.enabled,
        )
        val validatedRule = SandboxPolicyValidator.normalizeAndValidateDomainRule(rule, cachedCustomProfileIds).getOrElse { err ->
            _state.update {
                it.copy(activeModal = modal.copy(error = err.message ?: DEFAULT_RULE_SAVE_ERROR))
            }
            return
        }

        _state.update { latest ->
            val active = latest.activeModal as? SandboxPolicyModal.EditDomainRule ?: return@update latest
            latest.copy(activeModal = active.copy(isSaving = true, error = null))
        }

        val originSandboxId = current.sandboxId
        val originGeneration = loadGeneration.get()

        domainRuleJob = viewModelScope.launch {
            val saveResult = runCancellableCatching {
                withContext(ioDispatcher) {
                    sandboxPolicyRepository.upsertDomainRule(
                        rule = validatedRule,
                        editingHostPattern = modal.editingHostPattern,
                    )
                    sandboxPolicyRepository.getAllDomainRules()
                }
            }
            coroutineContext.ensureActive()

            saveResult.onSuccess { allRules ->
                cachedAllRules = allRules
                emitEffect(SandboxPolicyEffect.NotifySandboxDataChanged)
                if (loadGeneration.get() != originGeneration || _state.value.sandboxId != originSandboxId) {
                    return@launch
                }
                _state.update { latest ->
                    if (latest.sandboxId != originSandboxId || loadGeneration.get() != originGeneration) {
                        return@update latest
                    }
                    latest.copy(
                        domainRules = allRules.filter { it.sandboxId == originSandboxId },
                        allDomainRulesCount = allRules.size,
                        activeModal = if (latest.activeModal is SandboxPolicyModal.EditDomainRule) {
                            null
                        } else {
                            latest.activeModal
                        },
                    )
                }
                emitEffect(SandboxPolicyEffect.ShowToast(AdminToastKey.DOMAIN_RULE_SAVED, arg = normalizedHost))
            }.onFailure { err ->
                if (loadGeneration.get() != originGeneration || _state.value.sandboxId != originSandboxId) {
                    return@launch
                }
                _state.update { latest ->
                    if (latest.sandboxId != originSandboxId || loadGeneration.get() != originGeneration) {
                        return@update latest
                    }
                    val active = latest.activeModal as? SandboxPolicyModal.EditDomainRule
                        ?: return@update latest
                    latest.copy(
                        activeModal = active.copy(
                            isSaving = false,
                            error = err.message ?: DEFAULT_RULE_SAVE_ERROR,
                        ),
                    )
                }
            }
        }
    }

    private fun handleToggleDomainRuleEnabled(hostPattern: String, enabled: Boolean) {
        val originSandboxId = _state.value.sandboxId
        val originGeneration = loadGeneration.get()
        _state.update { current ->
            current.copy(
                domainRules = current.domainRules.map { rule ->
                    if (rule.hostPattern == hostPattern) rule.copy(enabled = enabled) else rule
                },
            )
        }
        viewModelScope.launch {
            val result = runCancellableCatching {
                withContext(ioDispatcher) {
                    sandboxPolicyRepository.setDomainRuleEnabled(hostPattern, enabled)
                    sandboxPolicyRepository.getAllDomainRules()
                }
            }
            coroutineContext.ensureActive()
            result.onSuccess { allRules ->
                cachedAllRules = allRules
                emitEffect(SandboxPolicyEffect.NotifySandboxDataChanged)
                if (loadGeneration.get() != originGeneration || _state.value.sandboxId != originSandboxId) {
                    return@launch
                }
                _state.update { latest ->
                    if (latest.sandboxId != originSandboxId || loadGeneration.get() != originGeneration) {
                        latest
                    } else {
                        latest.copy(
                            domainRules = allRules.filter { it.sandboxId == originSandboxId },
                            allDomainRulesCount = allRules.size,
                        )
                    }
                }
            }.onFailure {
                val latestRules = runCancellableCatching {
                    withContext(ioDispatcher) { sandboxPolicyRepository.getAllDomainRules() }
                }.getOrElse { cachedAllRules }
                cachedAllRules = latestRules
                if (loadGeneration.get() != originGeneration || _state.value.sandboxId != originSandboxId) {
                    return@launch
                }
                _state.update { latest ->
                    if (latest.sandboxId != originSandboxId || loadGeneration.get() != originGeneration) {
                        latest
                    } else {
                        latest.copy(
                            domainRules = latestRules.filter { it.sandboxId == originSandboxId },
                            allDomainRulesCount = latestRules.size,
                        )
                    }
                }
                emitEffect(SandboxPolicyEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
            }
        }
    }

    private fun handleRequestDeleteDomainRule(rule: SandboxDomainRule) {
        val authoritative = _state.value.domainRules.firstOrNull { it.hostPattern == rule.hostPattern } ?: rule
        _state.update { it.copy(activeModal = SandboxPolicyModal.ConfirmDeleteDomainRule(authoritative)) }
    }

    private fun handleConfirmDeleteDomainRule(rule: SandboxDomainRule) {
        val originSandboxId = _state.value.sandboxId
        val originGeneration = loadGeneration.get()
        _state.update { it.copy(activeModal = null) }
        viewModelScope.launch {
            val result = runCancellableCatching {
                withContext(ioDispatcher) {
                    val deleted = sandboxPolicyRepository.deleteDomainRule(rule.hostPattern)
                    val allRules = sandboxPolicyRepository.getAllDomainRules()
                    deleted to allRules
                }
            }
            coroutineContext.ensureActive()
            result.onSuccess { (deleted, allRules) ->
                cachedAllRules = allRules
                if (deleted) {
                    emitEffect(SandboxPolicyEffect.NotifySandboxDataChanged)
                }
                if (loadGeneration.get() != originGeneration || _state.value.sandboxId != originSandboxId) {
                    return@launch
                }
                _state.update { latest ->
                    if (latest.sandboxId != originSandboxId || loadGeneration.get() != originGeneration) {
                        latest
                    } else {
                        latest.copy(
                            domainRules = allRules.filter { it.sandboxId == originSandboxId },
                            allDomainRulesCount = allRules.size,
                        )
                    }
                }
                if (deleted) {
                    emitEffect(
                        SandboxPolicyEffect.ShowToast(
                            AdminToastKey.DOMAIN_RULE_DELETED,
                            arg = rule.hostPattern,
                        ),
                    )
                }
            }.onFailure {
                val latestRules = runCancellableCatching {
                    withContext(ioDispatcher) { sandboxPolicyRepository.getAllDomainRules() }
                }.getOrElse { cachedAllRules }
                cachedAllRules = latestRules
                if (loadGeneration.get() != originGeneration || _state.value.sandboxId != originSandboxId) {
                    return@launch
                }
                _state.update { latest ->
                    if (latest.sandboxId != originSandboxId || loadGeneration.get() != originGeneration) {
                        latest
                    } else {
                        latest.copy(
                            domainRules = latestRules.filter { it.sandboxId == originSandboxId },
                            allDomainRulesCount = latestRules.size,
                        )
                    }
                }
                emitEffect(SandboxPolicyEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
            }
        }
    }

    private fun handleDismissModal() {
        domainRuleJob?.cancel()
        domainRuleJob = null
        _state.update { it.copy(activeModal = null) }
    }

    private fun detectOtherSandboxOwner(rawHostPattern: String, targetId: SandboxId): String? {
        val normalized = DomainUserAgentRuleValidator
            .normalizeAndValidateHostPattern(rawHostPattern)
            .getOrNull() ?: return null
        val existing = cachedAllRules.firstOrNull { it.hostPattern == normalized } ?: return null
        if (existing.sandboxId == targetId) return null
        return cachedLabelsByStorageKey[existing.sandboxId.storageKey] ?: existing.sandboxId.routeKey
    }

    private fun validateProxyDraft(state: SandboxPolicyUiState): Result<SandboxProxyConfig> {
        val port = state.proxyPortDraft.trim().toIntOrNull()
            ?: return Result.failure(
                IllegalArgumentException("Proxy port must be in 1..${SandboxPolicyValidator.MAX_PROXY_PORT}"),
            )
        val bypassRules = SandboxPolicyValidator.parseBypassRules(state.proxyBypassRulesDraft)
            .getOrElse { return Result.failure(it) }
        return SandboxPolicyValidator.validateProxy(
            SandboxProxyConfig(
                scheme = state.proxyScheme,
                host = state.proxyHostDraft,
                port = port,
                bypassRules = bypassRules,
                reverseBypass = state.proxyReverseBypass,
            ),
        )
    }

    private fun emitEffect(effect: SandboxPolicyEffect) {
        _effects.emitBuffered(viewModelScope, effect)
    }

    private data class LoadedPolicySnapshot(
        val sandboxId: SandboxId,
        val policy: SandboxPolicy,
        val sandboxSnapshot: SandboxUiSnapshot,
        val allRules: List<SandboxDomainRule>,
        val canAuthenticate: Boolean,
    )

    companion object {
        private const val DEFAULT_PROXY_ERROR: String = "Invalid proxy configuration"
        private const val DEFAULT_PROXY_UNREACHABLE_ERROR: String = "Proxy unreachable"
        private const val DEFAULT_POLICY_SAVE_ERROR: String = "Unable to save sandbox policy"
        private const val DEFAULT_HOST_PATTERN_ERROR: String = "Invalid host pattern"
        private const val DEFAULT_RULE_SAVE_ERROR: String = "Unable to save domain rule"
    }
}
