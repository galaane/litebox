package ai.id.vasperalabs.litebox.feature.admin.useragent

import ai.id.vasperalabs.litebox.core.database.DomainUserAgentRuleRepository
import ai.id.vasperalabs.litebox.core.domain.runCancellableCatching
import ai.id.vasperalabs.litebox.core.model.CoreWebViewSettings
import ai.id.vasperalabs.litebox.core.model.DomainUserAgentRule
import ai.id.vasperalabs.litebox.core.model.DomainUserAgentRuleValidator
import ai.id.vasperalabs.litebox.core.model.MergeDomainRulesResult
import ai.id.vasperalabs.litebox.core.prefs.PrefsRepository
import ai.id.vasperalabs.litebox.feature.admin.AdminToastKey
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlin.coroutines.coroutineContext

/**
 * Coordinates the OAuth UA compatibility switch and v2 per-domain User-Agent override rules CRUD
 * with best-effort v1->v2 migration gating before mutations.
 */
internal class DomainUserAgentRulesCoordinator(
    private val scope: CoroutineScope,
    private val prefsRepository: PrefsRepository,
    private val domainUserAgentRuleRepository: DomainUserAgentRuleRepository?,
    private val state: MutableStateFlow<UserAgentAdminUiState>,
    private val emitEffect: (UserAgentAdminEffect) -> Unit,
    private val bumpMutation: () -> Unit,
    private val enqueuePersistenceWrite: (suspend () -> Unit) -> Unit,
    private val runMigrationSafely: suspend () -> Unit,
    private val reloadLatestSnapshotIntoState: suspend () -> Unit,
) {
    @Volatile
    var lastPersistedOAuthCompat: Boolean = true

    private var domainRuleSaveJob: Job? = null

    fun cancelSaveJob() {
        domainRuleSaveJob?.cancel()
        domainRuleSaveJob = null
    }

    fun cancelAll() {
        cancelSaveJob()
    }

    fun observeDomainRulesSource(): Flow<List<DomainUserAgentRule>> =
        domainUserAgentRuleRepository?.observeAllRules() ?: emptyFlow()

    suspend fun getAllDomainRulesFromSource(): List<DomainUserAgentRule> =
        domainUserAgentRuleRepository?.getAllRules() ?: emptyList()

    suspend fun mergeImportedDomainRulesInSource(rules: List<DomainUserAgentRule>): MergeDomainRulesResult =
        domainUserAgentRuleRepository?.mergeImportedRules(rules)
            ?: MergeDomainRulesResult(addedCount = 0, updatedCount = 0, droppedDueToLimitCount = 0)

    fun handleSetOAuthUaCompatEnabled(enabled: Boolean) {
        bumpMutation()
        state.update { it.copy(oauthUaCompatEnabled = enabled) }
        enqueuePersistenceWrite {
            runCancellableCatching {
                prefsRepository.setOAuthUaCompatEnabled(enabled)
                lastPersistedOAuthCompat = enabled
            }.onFailure {
                emitEffect(UserAgentAdminEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                reloadLatestSnapshotIntoState()
            }
        }
    }

    fun handleOpenAddDomainRuleModal() {
        state.update {
            it.copy(
                activeModal = UserAgentAdminModal.EditDomainRule(
                    editingHostPattern = null,
                    hostPattern = "",
                    userAgent = CoreWebViewSettings.USER_AGENT_MOBILE,
                    enabled = true,
                    isSaving = false,
                    error = null,
                ),
            )
        }
    }

    fun handleOpenEditDomainRuleModal(rule: DomainUserAgentRule) {
        state.update {
            it.copy(
                activeModal = UserAgentAdminModal.EditDomainRule(
                    editingHostPattern = rule.hostPattern,
                    hostPattern = rule.hostPattern,
                    userAgent = rule.userAgent,
                    enabled = rule.enabled,
                    isSaving = false,
                    error = null,
                ),
            )
        }
    }

    fun handleUpdateDomainRuleFields(hostPattern: String, userAgent: String, enabled: Boolean) {
        state.update { current ->
            val modal = current.activeModal as? UserAgentAdminModal.EditDomainRule ?: return@update current
            current.copy(
                activeModal = modal.copy(
                    hostPattern = hostPattern,
                    userAgent = userAgent,
                    enabled = enabled,
                    error = null,
                ),
            )
        }
    }

    fun handleSubmitDomainRule() {
        val modal = state.value.activeModal as? UserAgentAdminModal.EditDomainRule ?: return
        if (modal.isSaving || domainRuleSaveJob?.isActive == true) return

        val normalizedHost = DomainUserAgentRuleValidator
            .normalizeAndValidateHostPattern(modal.hostPattern)
            .getOrElse { err ->
                state.update {
                    it.copy(activeModal = modal.copy(error = err.message ?: DEFAULT_HOST_PATTERN_ERROR))
                }
                return
            }
        val sanitizedUa = DomainUserAgentRuleValidator
            .sanitizeAndValidateUserAgent(modal.userAgent)
            .getOrElse { err ->
                state.update {
                    it.copy(activeModal = modal.copy(error = err.message ?: DEFAULT_USER_AGENT_ERROR))
                }
                return
            }

        state.update { current ->
            val active = current.activeModal as? UserAgentAdminModal.EditDomainRule ?: return@update current
            current.copy(activeModal = active.copy(isSaving = true, error = null))
        }

        val rule = DomainUserAgentRule(
            hostPattern = normalizedHost,
            userAgent = sanitizedUa,
            enabled = modal.enabled,
        )
        val editingHostPattern = modal.editingHostPattern

        bumpMutation()
        domainRuleSaveJob = scope.launch {
            val outcome = CompletableDeferred<Result<List<DomainUserAgentRule>>>()
            enqueuePersistenceWrite {
                val result = runCancellableCatching {
                    runMigrationSafely()
                    domainUserAgentRuleRepository?.upsertRule(rule, editingHostPattern)
                    getAllDomainRulesFromSource()
                }
                outcome.complete(result)
            }
            val result = outcome.await()
            coroutineContext.ensureActive()

            result.onSuccess { updatedRules ->
                state.update { current ->
                    current.copy(
                        domainRules = updatedRules,
                        activeModal = if (current.activeModal is UserAgentAdminModal.EditDomainRule) {
                            null
                        } else {
                            current.activeModal
                        },
                    )
                }
                emitEffect(UserAgentAdminEffect.ShowToast(AdminToastKey.UA_RULE_SAVED, arg = normalizedHost))
            }.onFailure { err ->
                state.update { current ->
                    val active = current.activeModal as? UserAgentAdminModal.EditDomainRule
                        ?: return@update current
                    current.copy(
                        activeModal = active.copy(
                            isSaving = false,
                            error = err.message ?: DEFAULT_RULE_SAVE_ERROR,
                        ),
                    )
                }
            }
        }
    }

    fun handleToggleDomainRuleEnabled(hostPattern: String, enabled: Boolean) {
        bumpMutation()
        state.update { current ->
            current.copy(
                domainRules = current.domainRules.map { rule ->
                    if (rule.hostPattern == hostPattern) rule.copy(enabled = enabled) else rule
                },
            )
        }
        enqueuePersistenceWrite {
            runCancellableCatching {
                runMigrationSafely()
                domainUserAgentRuleRepository?.setRuleEnabled(hostPattern, enabled)
                getAllDomainRulesFromSource()
            }.onSuccess { updatedRules ->
                state.update { it.copy(domainRules = updatedRules) }
            }.onFailure {
                emitEffect(UserAgentAdminEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                reloadLatestSnapshotIntoState()
            }
        }
    }

    fun handleRequestDeleteDomainRule(rule: DomainUserAgentRule) {
        val authoritative = state.value.domainRules.firstOrNull { it.hostPattern == rule.hostPattern } ?: rule
        state.update { it.copy(activeModal = UserAgentAdminModal.ConfirmDeleteDomainRule(authoritative)) }
    }

    fun handleConfirmDeleteDomainRule(rule: DomainUserAgentRule) {
        bumpMutation()
        state.update { it.copy(activeModal = null) }
        enqueuePersistenceWrite {
            runCancellableCatching {
                runMigrationSafely()
                val deleted = domainUserAgentRuleRepository?.deleteRule(rule.hostPattern) ?: false
                val updatedRules = getAllDomainRulesFromSource()
                deleted to updatedRules
            }.onSuccess { (deleted, updatedRules) ->
                state.update { it.copy(domainRules = updatedRules) }
                if (deleted) {
                    emitEffect(UserAgentAdminEffect.ShowToast(AdminToastKey.UA_RULE_DELETED, arg = rule.hostPattern))
                }
            }.onFailure {
                emitEffect(UserAgentAdminEffect.ShowToast(AdminToastKey.OPERATION_FAILED))
                reloadLatestSnapshotIntoState()
            }
        }
    }

    private companion object {
        private const val DEFAULT_HOST_PATTERN_ERROR: String = "Invalid host pattern"
        private const val DEFAULT_USER_AGENT_ERROR: String = "Invalid User-Agent string"
        private const val DEFAULT_RULE_SAVE_ERROR: String = "Unable to save domain rule"
    }
}
