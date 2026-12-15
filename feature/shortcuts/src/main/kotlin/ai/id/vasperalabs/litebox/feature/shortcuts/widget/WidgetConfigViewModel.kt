package ai.id.vasperalabs.litebox.feature.shortcuts.widget

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import ai.id.vasperalabs.litebox.core.model.CustomSandboxProfile
import ai.id.vasperalabs.litebox.core.model.LiteApp
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.ui.icons.LiteAppIconStore
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** UI item representing a selectable Lite-App in the launcher shortcut picker grid. */
@Immutable
data class ShortcutPickerItemUiModel(
    val key: String,
    val name: String,
    val startUrl: String,
    val sandbox: Sandbox,
    val themeColorHex: String?,
    val iconFile: File?,
    val sandboxId: SandboxId = SandboxId.BuiltIn(sandbox),
    val customProfile: CustomSandboxProfile? = null,
)

/** Immutable UI state for [WidgetShortcutPickerScreen]. */
@Immutable
data class WidgetConfigUiState(
    val items: List<ShortcutPickerItemUiModel> = emptyList(),
    val isLoading: Boolean = true,
    val isCreatingShortcut: Boolean = false,
)

/** User actions emitted from [WidgetShortcutPickerScreen]. */
sealed interface WidgetConfigEvent {
    data class SelectLiteApp(val liteAppKey: String) : WidgetConfigEvent
    data object Dismiss : WidgetConfigEvent
}

/** One-shot effects emitted by [WidgetConfigViewModel]. */
sealed interface WidgetConfigEffect {
    data class CreateShortcutResult(val liteApp: LiteApp) : WidgetConfigEffect
    data object Cancel : WidgetConfigEffect
}

/**
 * Observes stored [LiteApp] records, resolves existing on-disk icons, and guards
 * duplicate selection taps while creating an `ACTION_CREATE_SHORTCUT` result.
 */
class WidgetConfigViewModel(
    observeLiteApps: () -> Flow<List<LiteApp>>,
    private val filesDir: File,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    observeCustomProfiles: (() -> Flow<List<CustomSandboxProfile>>)? = null,
) : ViewModel() {
    private val _state = MutableStateFlow(WidgetConfigUiState())
    val state: StateFlow<WidgetConfigUiState> = _state.asStateFlow()

    private val _effects = MutableSharedFlow<WidgetConfigEffect>(extraBufferCapacity = 1)
    val effects: SharedFlow<WidgetConfigEffect> = _effects.asSharedFlow()

    private val _pendingEffect = MutableStateFlow<WidgetConfigEffect?>(null)
    val pendingEffect: StateFlow<WidgetConfigEffect?> = _pendingEffect.asStateFlow()

    @Volatile
    private var latestLiteAppsByKey: Map<String, LiteApp> = emptyMap()

    init {
        viewModelScope.launch {
            val sourceFlow: Flow<Pair<List<LiteApp>, List<CustomSandboxProfile>>> =
                if (observeCustomProfiles != null) {
                    combine(
                        observeLiteApps(),
                        observeCustomProfiles().catch { cause ->
                            if (cause is CancellationException || cause is Error) throw cause
                            emit(emptyList())
                        },
                    ) { apps, profiles -> apps to profiles }
                } else {
                    observeLiteApps().map { apps -> apps to emptyList() }
                }

            sourceFlow
                .map { (liteApps, customProfiles) ->
                    withContext(ioDispatcher) {
                        val profilesById = customProfiles.associateBy { it.profileId }
                        val byKey = liteApps.associateBy { it.key }
                        val items = liteApps.map { app ->
                            val sandboxId = SandboxId.parseOrDefault(app.sandbox)
                            val builtInSandbox = (sandboxId as? SandboxId.BuiltIn)?.sandbox ?: Sandbox.DEFAULT
                            val customProfile = (sandboxId as? SandboxId.CustomProfile)?.let {
                                profilesById[it.profileId]
                            }
                            ShortcutPickerItemUiModel(
                                key = app.key,
                                name = app.name,
                                startUrl = app.startUrl,
                                sandbox = builtInSandbox,
                                themeColorHex = app.themeColorHex,
                                iconFile = LiteAppIconStore.existingIconFileOrNull(filesDir, app.key),
                                sandboxId = sandboxId,
                                customProfile = customProfile,
                            )
                        }
                        byKey to items
                    }
                }
                .catch { cause ->
                    if (cause is CancellationException || cause is Error) throw cause
                    latestLiteAppsByKey = emptyMap()
                    _state.update { it.copy(items = emptyList(), isLoading = false) }
                }
                .collect { (byKey, items) ->
                    latestLiteAppsByKey = byKey
                    _state.update { it.copy(items = items, isLoading = false) }
                }
        }
    }

    /** Clears the currently latched [pendingEffect] once handled by the host Activity. */
    fun clearPendingEffect() {
        _pendingEffect.value = null
    }

    /** Clears [pendingEffect] and re-enables picker taps after a non-cancellation creation failure. */
    fun resetAfterCreationFailure() {
        _pendingEffect.value = null
        _state.update { it.copy(isCreatingShortcut = false) }
    }

    /** Handles grid selection and dismissal events from [WidgetShortcutPickerScreen]. */
    fun onEvent(event: WidgetConfigEvent) {
        when (event) {
            is WidgetConfigEvent.SelectLiteApp -> {
                var selectedApp: LiteApp? = null
                _state.update { current ->
                    selectedApp = null
                    if (current.isCreatingShortcut) {
                        current
                    } else {
                        val candidate = latestLiteAppsByKey[event.liteAppKey]
                        if (candidate != null) {
                            selectedApp = candidate
                            current.copy(isCreatingShortcut = true)
                        } else {
                            current
                        }
                    }
                }
                selectedApp?.let { app ->
                    val effect = WidgetConfigEffect.CreateShortcutResult(app)
                    _pendingEffect.value = effect
                    viewModelScope.launch {
                        _effects.emit(effect)
                    }
                }
            }
            WidgetConfigEvent.Dismiss -> {
                val effect = WidgetConfigEffect.Cancel
                _pendingEffect.value = effect
                viewModelScope.launch {
                    _effects.emit(effect)
                }
            }
        }
    }
}
