package ai.id.vasperalabs.litebox.feature.browser.settings

import ai.id.vasperalabs.litebox.core.database.DomainUserAgentRuleRepository
import ai.id.vasperalabs.litebox.core.database.LiteAppRepository
import ai.id.vasperalabs.litebox.core.domain.runCancellableCatching
import ai.id.vasperalabs.litebox.core.model.CompiledDomainUserAgentIndex
import ai.id.vasperalabs.litebox.core.model.CoreWebViewSettings
import ai.id.vasperalabs.litebox.core.model.Endpoint
import ai.id.vasperalabs.litebox.core.model.EndpointRole
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import uniffi.litebox_core.UserAgentResolution
import java.net.URI
import kotlin.coroutines.coroutineContext

/**
 * Coordinates CRUD operations for Lite-App endpoints (`BOOKMARK`, `SEARCH`, `FEED`, `MONITOR`),
 * in-flight double-tap insert deduplication, discovered feed 1-tap adds, and live endpoint testing.
 */
internal class EndpointCrudAndTestCoordinator(
    private val scope: CoroutineScope,
    private val liteAppRepository: LiteAppRepository,
    private val endpointTester: EndpointTester,
    private val domainUserAgentRuleRepository: DomainUserAgentRuleRepository?,
    private val resolveEndpointUserAgentFn: (suspend (url: String, settings: CoreWebViewSettings) -> String?)?,
    private val resolveUserAgentFn: (String, String?, Boolean) -> UserAgentResolution,
    private val resolveChromeMajorVersionSafe: () -> String,
    private val runMigrationSafely: suspend () -> Unit,
    private val defaultDispatcher: CoroutineDispatcher,
    private val state: MutableStateFlow<LiteAppSettingsUiState>,
    private val writeSession: LiteAppSettingsWriteSession,
    private val emitEffect: (LiteAppSettingsEffect) -> Unit,
) {
    private var testJob: Job? = null

    fun cancelAll() {
        testJob?.cancel()
        testJob = null
    }

    fun clearEndpointTestInternal() {
        cancelAll()
        state.update { it.copy(endpointTestState = EndpointTestState()) }
    }

    fun handleOpenAddEndpointModal(event: LiteAppSettingsEvent.OpenAddEndpointModal) {
        if (!writeSession.guardMutable()) return
        clearEndpointTestInternal()
        state.update {
            it.copy(
                activeModal = LiteAppSettingsModal.EditEndpoint(
                    role = event.role,
                    editingId = null,
                    name = event.prefillName,
                    url = event.prefillUrl,
                    selector = "",
                ),
            )
        }
    }

    fun handleOpenEditEndpointModal(endpoint: Endpoint) {
        if (!writeSession.guardMutable()) return
        clearEndpointTestInternal()
        state.update {
            it.copy(
                activeModal = LiteAppSettingsModal.EditEndpoint(
                    role = endpoint.role,
                    editingId = endpoint.id,
                    name = endpoint.name,
                    url = endpoint.url,
                    selector = endpoint.selector.orEmpty(),
                ),
            )
        }
    }

    fun updateEditEndpointFields(name: String, url: String, selector: String) {
        if (!writeSession.guardMutable()) return
        state.update { current ->
            val modal = current.activeModal as? LiteAppSettingsModal.EditEndpoint ?: return@update current
            current.copy(
                activeModal = modal.copy(
                    name = name,
                    url = url,
                    selector = selector,
                    validationError = null,
                ),
            )
        }
    }

    fun handleSaveEndpoint(
        role: EndpointRole,
        editingId: Long?,
        name: String,
        url: String,
        selector: String?,
        fromDiscoveredFeed: Boolean = false,
    ) {
        if (!writeSession.guardMutable()) return
        val key = state.value.liteAppKey ?: return
        val existingForRole = state.value.endpointsByRole[role].orEmpty()

        val validated = when (
            val result = SettingsValidators.validateEndpoint(
                role = role,
                name = name,
                rawUrl = url,
                selector = selector,
                existingEndpoints = existingForRole,
                editingId = editingId,
            )
        ) {
            is ValidationResult.Invalid -> {
                if (fromDiscoveredFeed && result.error == SettingsValidationError.ENDPOINT_DUPLICATE) {
                    return
                }
                state.update {
                    it.copy(
                        activeModal = LiteAppSettingsModal.EditEndpoint(
                            role = role,
                            editingId = editingId,
                            name = name,
                            url = url,
                            selector = selector.orEmpty(),
                            validationError = result.error,
                        ),
                    )
                }
                return
            }
            is ValidationResult.Valid -> result.value
        }

        val insertToken = if (editingId == null) {
            PendingEndpointInsert(liteAppKey = key, role = role, url = validated.url)
        } else {
            null
        }
        if (insertToken != null && !writeSession.tryClaimEndpointInsert(insertToken)) {
            if (state.value.activeModal is LiteAppSettingsModal.EditEndpoint) {
                clearEndpointTestInternal()
                state.update { it.copy(activeModal = null) }
            }
            return
        }

        clearEndpointTestInternal()
        state.update { it.copy(activeModal = null) }
        val expectedGeneration = writeSession.bindingGeneration

        writeSession.enqueuePersistenceWrite {
            try {
                runCancellableCatching {
                    var mutated = false
                    if (editingId == null) {
                        val currentDbEndpoints = liteAppRepository.getEndpoints(key, role)
                        if (currentDbEndpoints.none { it.url == validated.url }) {
                            liteAppRepository.insertEndpoint(
                                Endpoint(
                                    liteAppKey = key,
                                    role = role,
                                    url = validated.url,
                                    enabled = true,
                                    name = validated.name,
                                    selector = validated.selector,
                                ),
                            )
                            mutated = true
                        }
                    } else {
                        val currentDbEndpoints = liteAppRepository.getEndpoints(key, role)
                        val previous = currentDbEndpoints.firstOrNull { it.id == editingId }
                        val urlConflict = currentDbEndpoints.any { it.url == validated.url && it.id != editingId }
                        if (previous != null && !urlConflict) {
                            liteAppRepository.updateEndpoint(
                                previous.copy(
                                    url = validated.url,
                                    name = validated.name,
                                    selector = validated.selector,
                                ),
                            )
                            mutated = true
                        }
                    }
                    if (writeSession.bindingGeneration == expectedGeneration) {
                        refreshEndpointsLocked(key)
                        if (mutated) {
                            if (role.affectsBrowserRuntime()) {
                                emitEffect(LiteAppSettingsEffect.NotifyBrowserChanged(reloadWebView = false))
                            }
                            emitEffect(
                                LiteAppSettingsEffect.ShowToast(SettingsToastKey.ENDPOINT_SAVED, arg = validated.name),
                            )
                        }
                    }
                }.onFailure {
                    writeSession.handlePersistenceWriteFailure(expectedGeneration)
                }
            } finally {
                if (insertToken != null) {
                    writeSession.releaseEndpointInsert(insertToken)
                }
            }
        }
    }

    fun handleToggleEndpointEnabled(endpointId: Long, enabled: Boolean) {
        if (!writeSession.guardMutable()) return
        val key = state.value.liteAppKey ?: return
        val affectedRole = state.value.endpointsByRole.entries
            .firstOrNull { (_, list) -> list.any { it.id == endpointId } }
            ?.key

        state.update { current ->
            val updatedMap = current.endpointsByRole.mapValues { (_, list) ->
                list.map { endpoint ->
                    if (endpoint.id == endpointId) endpoint.copy(enabled = enabled) else endpoint
                }
            }
            current.copy(endpointsByRole = updatedMap)
        }

        val expectedGeneration = writeSession.bindingGeneration
        writeSession.enqueueGuardedPersistenceWrite(expectedGeneration) {
            liteAppRepository.setEndpointEnabled(endpointId, enabled)
            if (writeSession.bindingGeneration == expectedGeneration) {
                refreshEndpointsLocked(key)
                if (affectedRole?.affectsBrowserRuntime() == true) {
                    emitEffect(LiteAppSettingsEffect.NotifyBrowserChanged(reloadWebView = false))
                }
            }
        }
    }

    fun handleConfirmDeleteEndpoint(endpoint: Endpoint) {
        if (!writeSession.guardMutable()) return
        val key = state.value.liteAppKey ?: return
        state.update { it.copy(activeModal = null) }

        val expectedGeneration = writeSession.bindingGeneration
        writeSession.enqueueGuardedPersistenceWrite(expectedGeneration) {
            liteAppRepository.deleteEndpoint(endpoint.id)
            if (writeSession.bindingGeneration == expectedGeneration) {
                refreshEndpointsLocked(key)
                if (endpoint.role.affectsBrowserRuntime()) {
                    emitEffect(LiteAppSettingsEffect.NotifyBrowserChanged(reloadWebView = false))
                }
                emitEffect(LiteAppSettingsEffect.ShowToast(SettingsToastKey.ENDPOINT_DELETED, arg = endpoint.name))
            }
        }
    }

    fun handleAddDiscoveredFeed(feedUrl: String) {
        if (!writeSession.guardMutable()) return
        val trimmedUrl = feedUrl.trim()
        if (state.value.endpointsByRole[EndpointRole.FEED].orEmpty().any { it.url == trimmedUrl }) {
            return
        }
        val derivedName = deriveFeedDisplayName(trimmedUrl, state.value.liteAppName)
        handleSaveEndpoint(
            role = EndpointRole.FEED,
            editingId = null,
            name = derivedName,
            url = trimmedUrl,
            selector = null,
            fromDiscoveredFeed = true,
        )
    }

    fun handleTestEndpoint(role: EndpointRole, url: String, selector: String?) {
        if (!writeSession.guardMutable()) return
        testJob?.cancel()
        val trimmedUrl = url.trim()
        val settingsSnapshot = state.value.settings
        state.update {
            it.copy(
                endpointTestState = EndpointTestState(
                    isTesting = true,
                    testedUrl = trimmedUrl,
                ),
            )
        }
        testJob = scope.launch {
            val resolvedUserAgent = if (
                (role == EndpointRole.FEED || role == EndpointRole.MONITOR) &&
                SettingsValidators.isAllowedHttpsOrLoopbackUrl(trimmedUrl)
            ) {
                runCancellableCatching {
                    resolveEndpointUserAgentFn?.invoke(trimmedUrl, settingsSnapshot)
                        ?: resolveEndpointUserAgentDefault(trimmedUrl, settingsSnapshot)
                }.getOrNull()
            } else {
                null
            }
            coroutineContext.ensureActive()
            val outcome = endpointTester.test(
                role = role,
                rawUrl = trimmedUrl,
                cssSelector = selector,
                userAgentOverride = resolvedUserAgent,
            )
            coroutineContext.ensureActive()
            val nextTestState = when (outcome) {
                is EndpointTestOutcome.Success -> EndpointTestState(
                    isTesting = false,
                    testedUrl = trimmedUrl,
                    matchedCount = outcome.totalCount,
                    previewEntries = outcome.preview,
                    errorMessage = null,
                )
                is EndpointTestOutcome.Failure -> EndpointTestState(
                    isTesting = false,
                    testedUrl = trimmedUrl,
                    matchedCount = null,
                    previewEntries = emptyList(),
                    errorMessage = outcome.detail?.takeIf { it.isNotBlank() } ?: outcome.reason.name,
                )
            }
            state.update { it.copy(endpointTestState = nextTestState) }
        }
    }

    private suspend fun resolveEndpointUserAgentDefault(
        url: String,
        settings: CoreWebViewSettings,
    ): String? {
        runMigrationSafely()
        val rules = domainUserAgentRuleRepository?.getAllRules().orEmpty()
        val effective = CompiledDomainUserAgentIndex(rules).resolve(
            url = url,
            baseSettings = settings,
            oauthCompatEnabled = false,
            isOAuthUrl = { false },
        )
        return withContext(defaultDispatcher) {
            val chromeMajor = resolveChromeMajorVersionSafe()
            resolveUserAgentFn(chromeMajor, effective.userAgent, effective.desktopMode).userAgent
        }
    }

    private suspend fun refreshEndpointsLocked(liteAppKey: String) {
        val grouped = liteAppRepository.getAllEndpoints(liteAppKey).groupBy { it.role }
        state.update { it.copy(endpointsByRole = grouped) }
    }

    private fun EndpointRole.affectsBrowserRuntime(): Boolean =
        this == EndpointRole.BOOKMARK || this == EndpointRole.SEARCH

    private fun deriveFeedDisplayName(url: String, fallbackAppName: String): String {
        val host = runCatching {
            URI(url).host?.removePrefix("www.")
        }.getOrNull()?.takeIf { it.isNotBlank() }
        return (host ?: fallbackAppName.trim().ifEmpty { url }).take(SettingsValidators.MAX_NAME_LENGTH)
    }
}
