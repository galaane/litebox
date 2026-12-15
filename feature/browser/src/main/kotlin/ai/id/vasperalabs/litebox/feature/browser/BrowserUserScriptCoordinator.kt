package ai.id.vasperalabs.litebox.feature.browser

import ai.id.vasperalabs.litebox.core.database.LiteAppRepository
import ai.id.vasperalabs.litebox.core.domain.runCancellableCatching
import ai.id.vasperalabs.litebox.core.domain.userscripts.StoredUserScript
import ai.id.vasperalabs.litebox.core.domain.userscripts.UserScriptDiskStore
import ai.id.vasperalabs.litebox.core.model.LiteAppValidators
import ai.id.vasperalabs.litebox.core.model.UserScriptRef
import ai.id.vasperalabs.litebox.core.network.HttpFetcher
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import uniffi.litebox_core.UserScriptMatchDescriptor
import uniffi.litebox_core.UserScriptRecord
import uniffi.litebox_core.UserScriptRunAt

/**
 * Coordinates in-browser UserScript URL interception, bounded remote installation onto
 * [UserScriptDiskStore], Lite-App attachment toggles, and Rust-backed page URL matching.
 */
internal class BrowserUserScriptCoordinator(
    private val scope: CoroutineScope,
    private val liteAppRepository: LiteAppRepository,
    private val userScriptDiskStore: UserScriptDiskStore,
    private val httpFetcher: HttpFetcher,
    private val isIncognitoProcess: Boolean,
    private val selectMatchingScriptIndicesFn: (
        scripts: List<UserScriptMatchDescriptor>,
        pageUrl: String,
        runAt: UserScriptRunAt?,
    ) -> List<Int>,
    private val defaultDispatcher: CoroutineDispatcher,
    private val state: MutableStateFlow<BrowserUiState>,
    private val updateState: ((BrowserUiState) -> BrowserUiState) -> Unit,
    private val emitEffect: (BrowserEffect) -> Unit,
    private val showDialog: (BrowserDialogState) -> Unit,
    private val dismissActiveDialog: () -> Unit,
    private val enqueuePersistenceWrite: (suspend () -> Unit) -> Unit,
    private val markPersistenceWriteFailure: () -> Unit,
    private val handlePersistenceWriteFailure: (String?) -> Unit,
) {
    private var userScriptMatchJob: Job? = null

    fun cancelMatchJob() {
        userScriptMatchJob?.cancel()
        userScriptMatchJob = null
    }

    fun onSpecialUserScriptUrl(url: String) {
        if (isIncognitoProcess) {
            emitEffect(BrowserEffect.ShowToastMessageRes(BrowserToastKey.USERSCRIPT_INCOGNITO_DISABLED))
            return
        }
        val trimmed = url.trim()
        val httpUrl = trimmed.toHttpUrlOrNull()
        if (httpUrl == null || !LiteAppValidators.isAllowedHttpsOrLoopbackUrl(trimmed)) {
            emitEffect(BrowserEffect.ShowToastMessageRes(BrowserToastKey.USERSCRIPT_INVALID_URL))
            return
        }
        val normalizedUrl = httpUrl.toString()
        state.update { it.copy(pendingInstallUserScriptUrl = normalizedUrl) }
        showDialog(BrowserDialogState.InstallUserScript(normalizedUrl))
    }

    fun handleToggleUserScript(fileName: String, attach: Boolean) {
        val current = state.value
        val key = current.liteAppKey
        if (!current.canPersistSettings || key == null) return
        val script = current.compatibleScripts.firstOrNull { it.fileName == fileName } ?: return

        enqueuePersistenceWrite {
            runCancellableCatching {
                val latestBefore = state.value
                if (!latestBefore.canPersistSettings || latestBefore.liteAppKey != key) {
                    return@runCancellableCatching null
                }
                if (attach) {
                    liteAppRepository.addUserScriptToLiteApp(key, UserScriptRef(fileName))
                } else {
                    liteAppRepository.removeUserScriptFromLiteApp(key, UserScriptRef(fileName))
                }
                liteAppRepository.getUserScriptsForLiteApp(key).mapTo(linkedSetOf()) { it.fileName }
            }.onSuccess { updatedAttached ->
                if (updatedAttached == null) return@onSuccess
                val snapshot = state.value
                if (!snapshot.canPersistSettings || snapshot.liteAppKey != key) return@onSuccess
                val compatible = snapshot.compatibleScripts
                val activeUrl = snapshot.displayedUrl
                val updatedMatches = computeMatchingScripts(
                    compatibleScripts = compatible,
                    attachedFiles = updatedAttached,
                    pageUrl = activeUrl,
                )
                var applied = false
                state.update { latest ->
                    if (!latest.canPersistSettings || latest.liteAppKey != key) {
                        latest
                    } else {
                        applied = true
                        latest.copy(
                            attachedScriptFiles = updatedAttached,
                            matchingPageScripts = updatedMatches,
                        )
                    }
                }
                if (!applied) return@onSuccess
                emitEffect(BrowserEffect.UpdateWebUserScripts(attachedRecords(compatible, updatedAttached)))

                if (attach && isHttpOrHttps(activeUrl)) {
                    val descriptor = UserScriptMatchDescriptor(
                        runAt = script.record.runAt,
                        headers = script.record.headers,
                        isCompatible = script.record.isCompatible,
                    )
                    val matchesNow = withContext(defaultDispatcher) {
                        runCancellableCatching {
                            selectMatchingScriptIndicesFn(
                                listOf(descriptor),
                                activeUrl,
                                script.record.runAt,
                            ).isNotEmpty()
                        }.getOrDefault(false)
                    }
                    if (matchesNow && state.value.liteAppKey == key) {
                        emitEffect(BrowserEffect.RunMatchingUserScripts(script.record.runAt, activeUrl))
                    }
                }
            }.onFailure {
                handlePersistenceWriteFailure(key)
            }
        }
    }

    fun handleConfirmInstallUserScript(url: String) {
        dismissActiveDialog()
        if (isIncognitoProcess) {
            emitEffect(BrowserEffect.ShowToastMessageRes(BrowserToastKey.USERSCRIPT_INCOGNITO_DISABLED))
            return
        }
        val trimmed = url.trim()
        val httpUrl = trimmed.toHttpUrlOrNull()
        if (httpUrl == null || !LiteAppValidators.isAllowedHttpsOrLoopbackUrl(trimmed)) {
            emitEffect(BrowserEffect.ShowToastMessageRes(BrowserToastKey.USERSCRIPT_INVALID_URL))
            return
        }

        val originState = state.value
        val originKey = originState.liteAppKey
        val originHasSavedLiteApp = originState.hasSavedLiteApp

        scope.launch {
            val response = runCancellableCatching {
                val fetchResult = httpFetcher.fetchBytes(
                    url = httpUrl.toString(),
                    forceNetwork = true,
                    maxBytes = UserScriptDiskStore.MAX_USERSCRIPT_BYTES,
                )
                fetchResult.getOrNull()
            }.getOrNull()

            if (response == null || response.statusCode !in 200..299) {
                if (state.value.liteAppKey == originKey) {
                    emitEffect(BrowserEffect.ShowToastMessageRes(BrowserToastKey.USERSCRIPT_INSTALL_FAILED))
                }
                return@launch
            }
            if (state.value.isIncognito || state.value.liteAppKey != originKey) {
                return@launch
            }

            val rawSource = response.bodyBytes.toString(Charsets.UTF_8)
            val suggestedFileName = httpUrl.pathSegments.lastOrNull()?.takeIf { it.isNotBlank() }

            enqueuePersistenceWrite {
                runCancellableCatching {
                    val currentAtWrite = state.value
                    if (currentAtWrite.isIncognito || currentAtWrite.liteAppKey != originKey) {
                        return@runCancellableCatching null
                    }
                    val saved = userScriptDiskStore.saveScript(
                        rawSource = rawSource,
                        suggestedFileName = suggestedFileName,
                        overwriteExisting = false,
                    ).getOrThrow()
                    val shouldAttach = currentAtWrite.hasSavedLiteApp && originKey != null && originHasSavedLiteApp
                    if (shouldAttach) {
                        liteAppRepository.addUserScriptToLiteApp(originKey, UserScriptRef(saved.fileName))
                    }
                    val scripts = userScriptDiskStore.listScripts().filter { it.record.isCompatible }
                    val attachedSet = if (shouldAttach) {
                        liteAppRepository.getUserScriptsForLiteApp(originKey).mapTo(linkedSetOf()) { it.fileName }
                    } else {
                        emptySet()
                    }
                    Triple(saved, scripts, attachedSet)
                }.onSuccess { result ->
                    val (saved, compatible, attached) = result ?: return@onSuccess
                    val activeUrl = state.value.displayedUrl
                    val matches = computeMatchingScripts(
                        compatibleScripts = compatible,
                        attachedFiles = attached,
                        pageUrl = activeUrl,
                    )
                    var applied = false
                    updateState { latest ->
                        if (latest.isIncognito || latest.liteAppKey != originKey) {
                            latest
                        } else {
                            applied = true
                            latest.copy(
                                compatibleScripts = compatible,
                                attachedScriptFiles = attached,
                                matchingPageScripts = matches,
                                pendingInstallUserScriptUrl = if (latest.pendingInstallUserScriptUrl == httpUrl.toString()) {
                                    null
                                } else {
                                    latest.pendingInstallUserScriptUrl
                                },
                            )
                        }
                    }
                    if (!applied) return@onSuccess

                    if (originHasSavedLiteApp && originKey != null) {
                        emitEffect(BrowserEffect.UpdateWebUserScripts(attachedRecords(compatible, attached)))
                        if (isHttpOrHttps(activeUrl)) {
                            val descriptor = UserScriptMatchDescriptor(
                                runAt = saved.record.runAt,
                                headers = saved.record.headers,
                                isCompatible = saved.record.isCompatible,
                            )
                            val matchesPageNow = withContext(defaultDispatcher) {
                                runCancellableCatching {
                                    selectMatchingScriptIndicesFn(
                                        listOf(descriptor),
                                        activeUrl,
                                        saved.record.runAt,
                                    ).isNotEmpty()
                                }.getOrDefault(false)
                            }
                            if (matchesPageNow && state.value.liteAppKey == originKey) {
                                emitEffect(BrowserEffect.RunMatchingUserScripts(saved.record.runAt, activeUrl))
                            }
                        }
                    }

                    emitEffect(BrowserEffect.ShowToastMessageRes(BrowserToastKey.USERSCRIPT_INSTALLED, saved.record.displayName))
                }.onFailure {
                    if (originHasSavedLiteApp && originKey != null) {
                        markPersistenceWriteFailure()
                    }
                    if (state.value.liteAppKey == originKey) {
                        emitEffect(BrowserEffect.ShowToastMessageRes(BrowserToastKey.USERSCRIPT_INSTALL_FAILED))
                    }
                }
            }
        }
    }

    fun recomputeMatchingPageScripts(pageUrl: String) {
        if (isIncognitoProcess || pageUrl.isBlank()) {
            userScriptMatchJob?.cancel()
            state.update { it.copy(matchingPageScripts = emptyList()) }
            return
        }
        val compatible = state.value.compatibleScripts
        val attached = state.value.attachedScriptFiles
        userScriptMatchJob?.cancel()
        userScriptMatchJob = scope.launch {
            val matched = computeMatchingScripts(
                compatibleScripts = compatible,
                attachedFiles = attached,
                pageUrl = pageUrl,
            )
            state.update { it.copy(matchingPageScripts = matched) }
        }
    }

    suspend fun computeMatchingScripts(
        compatibleScripts: List<StoredUserScript>,
        attachedFiles: Set<String>,
        pageUrl: String,
    ): List<StoredUserScript> {
        if (compatibleScripts.isEmpty()) return emptyList()
        return withContext(defaultDispatcher) {
            val matchedNames = linkedSetOf<String>()
            if (isHttpOrHttps(pageUrl)) {
                val descriptors = compatibleScripts.map { script ->
                    UserScriptMatchDescriptor(
                        runAt = script.record.runAt,
                        headers = script.record.headers,
                        isCompatible = script.record.isCompatible,
                    )
                }
                val matchedIndices = runCatching {
                    selectMatchingScriptIndicesFn(descriptors, pageUrl, null)
                }.getOrDefault(emptyList())
                for (index in matchedIndices) {
                    compatibleScripts.getOrNull(index)?.let { matchedNames += it.fileName }
                }
            }
            matchedNames += attachedFiles
            compatibleScripts.filter { it.fileName in matchedNames }
        }
    }

    fun attachedRecords(
        compatibleScripts: List<StoredUserScript>,
        attachedFiles: Set<String>,
    ): List<UserScriptRecord> =
        compatibleScripts.filter { it.fileName in attachedFiles }.map { it.record }

    private fun isHttpOrHttps(url: String): Boolean =
        url.startsWith("http://", ignoreCase = true) || url.startsWith("https://", ignoreCase = true)
}
