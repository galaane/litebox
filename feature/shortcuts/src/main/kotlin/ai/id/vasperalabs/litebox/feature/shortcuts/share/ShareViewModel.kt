package ai.id.vasperalabs.litebox.feature.shortcuts.share

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import ai.id.vasperalabs.litebox.core.model.BrowserDestination
import ai.id.vasperalabs.litebox.core.model.EnabledEndpoint
import ai.id.vasperalabs.litebox.core.model.LiteAppLaunchRequest
import ai.id.vasperalabs.litebox.core.model.ShareTemplateFormatter
import ai.id.vasperalabs.litebox.core.rustbridge.RustCoreBridge
import ai.id.vasperalabs.litebox.core.ui.icons.LiteAppIconStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** UI projection for a single Lite-App share endpoint with its expanded destination URL. */
@Immutable
data class ShareTargetUiModel(
    val endpointId: Long,
    val liteAppKey: String,
    val liteAppName: String,
    val endpointName: String,
    val expandedUrl: String,
    val themeColorHex: String?,
    val iconFile: File?,
)

/** Immutable UI state for the Android `ACTION_SEND` share sheet. */
@Immutable
data class ShareUiState(
    val rawText: String = "",
    val extractedUrl: String? = null,
    val targets: List<ShareTargetUiModel> = emptyList(),
    val isLoading: Boolean = true,
)

/** User actions emitted from [ShareSheetScreen]. */
sealed interface ShareEvent {
    data class SelectTarget(val target: ShareTargetUiModel) : ShareEvent
    data object OpenInBrowser : ShareEvent
    data object OpenInReader : ShareEvent
    data object OpenSystemShare : ShareEvent
    data object Dismiss : ShareEvent
}

/** One-shot navigation or finish side effects produced by [ShareViewModel]. */
sealed interface ShareEffect {
    data class LaunchRequest(val request: LiteAppLaunchRequest) : ShareEffect
    data class LaunchSystemShare(val rawText: String) : ShareEffect
    data object Finish : ShareEffect
}

/**
 * Resolves shared text, extracts the first URL via Rust FFI, and expands enabled
 * `EndpointRole.SHARE` templates into validated [ShareTargetUiModel] rows.
 */
class ShareViewModel(
    private val rawText: String,
    private val filesDir: File,
    private val loadShareEndpoints: suspend () -> List<EnabledEndpoint>,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val extractFirstUrl: (String) -> String? = RustCoreBridge::extractFirstUrl,
) : ViewModel() {
    private val _state = MutableStateFlow(ShareUiState(rawText = rawText, isLoading = true))
    val state: StateFlow<ShareUiState> = _state.asStateFlow()

    private val _effects = MutableSharedFlow<ShareEffect>(extraBufferCapacity = 1)
    val effects: SharedFlow<ShareEffect> = _effects.asSharedFlow()

    private val _pendingEffect = MutableStateFlow<ShareEffect?>(null)
    val pendingEffect: StateFlow<ShareEffect?> = _pendingEffect.asStateFlow()

    init {
        viewModelScope.launch {
            val resolvedState = try {
                withContext(ioDispatcher) {
                    val extracted = extractFirstUrl(rawText)
                    val parsed = ShareTemplateFormatter.parseShareText(rawText, extracted)
                    val endpoints = loadShareEndpoints()
                    val targets = endpoints.mapNotNull { endpoint ->
                        val expandedUrl = ShareTemplateFormatter.expandShareTemplate(endpoint.url, parsed)
                            ?: return@mapNotNull null
                        ShareTargetUiModel(
                            endpointId = endpoint.endpointId,
                            liteAppKey = endpoint.liteAppKey,
                            liteAppName = endpoint.liteAppName,
                            endpointName = endpoint.endpointName,
                            expandedUrl = expandedUrl,
                            themeColorHex = endpoint.themeColorHex,
                            iconFile = LiteAppIconStore.existingIconFileOrNull(filesDir, endpoint.liteAppKey),
                        )
                    }
                    ShareUiState(
                        rawText = rawText,
                        extractedUrl = parsed.extractedUrl,
                        targets = targets,
                        isLoading = false,
                    )
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                ShareUiState(
                    rawText = rawText,
                    extractedUrl = null,
                    targets = emptyList(),
                    isLoading = false,
                )
            }
            _state.value = resolvedState
        }
    }

    /** Clears the currently latched [pendingEffect] once handled by the host Activity. */
    fun clearPendingEffect() {
        _pendingEffect.value = null
    }

    /** Handles user interactions from [ShareSheetScreen]. */
    fun onEvent(event: ShareEvent) {
        val effect = when (event) {
            is ShareEvent.SelectTarget -> ShareEffect.LaunchRequest(
                LiteAppLaunchRequest(
                    liteAppKey = event.target.liteAppKey,
                    url = event.target.expandedUrl,
                    destination = BrowserDestination.WEB,
                    forceIncognito = false,
                ),
            )
            ShareEvent.OpenInBrowser -> {
                val url = _state.value.extractedUrl ?: return
                ShareEffect.LaunchRequest(
                    LiteAppLaunchRequest(
                        url = url,
                        destination = BrowserDestination.WEB,
                        forceIncognito = false,
                    ),
                )
            }
            ShareEvent.OpenInReader -> {
                val url = _state.value.extractedUrl ?: return
                ShareEffect.LaunchRequest(
                    LiteAppLaunchRequest(
                        url = url,
                        destination = BrowserDestination.READER,
                        forceIncognito = false,
                    ),
                )
            }
            ShareEvent.OpenSystemShare -> ShareEffect.LaunchSystemShare(_state.value.rawText)
            ShareEvent.Dismiss -> ShareEffect.Finish
        }
        _pendingEffect.value = effect
        viewModelScope.launch { _effects.emit(effect) }
    }
}
