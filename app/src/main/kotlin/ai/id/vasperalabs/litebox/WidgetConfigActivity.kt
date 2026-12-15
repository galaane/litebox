package ai.id.vasperalabs.litebox

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ai.id.vasperalabs.litebox.core.database.LiteAppRepository
import ai.id.vasperalabs.litebox.core.database.SandboxPolicyRepository
import ai.id.vasperalabs.litebox.core.model.DayNightMode
import ai.id.vasperalabs.litebox.core.model.LiteApp
import ai.id.vasperalabs.litebox.core.rustbridge.ProcessGuard
import ai.id.vasperalabs.litebox.core.ui.theme.LiteBoxTheme
import ai.id.vasperalabs.litebox.di.LiteBoxAppContainer
import ai.id.vasperalabs.litebox.di.viewModelFactory
import ai.id.vasperalabs.litebox.feature.shortcuts.widget.WidgetConfigEffect
import ai.id.vasperalabs.litebox.feature.shortcuts.widget.WidgetConfigViewModel
import ai.id.vasperalabs.litebox.feature.shortcuts.widget.WidgetShortcutPickerScreen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Translucent `ACTION_CREATE_SHORTCUT` picker returning adaptive and circular launcher shortcut intents. */
class WidgetConfigActivity : ComponentActivity() {
    private var activeContainer: LiteBoxAppContainer? = null

    private val viewModel: WidgetConfigViewModel by viewModels {
        viewModelFactory {
            val container = requireNotNull(activeContainer)
            createWidgetConfigViewModel(
                liteAppRepository = container.liteAppRepository,
                sandboxPolicyRepository = container.sandboxPolicyRepository,
                filesDir = container.appContext.filesDir,
            )
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (ProcessGuard.isCurrentProcessPhoenix()) {
            finish()
            return
        }

        enableEdgeToEdge()
        setResult(RESULT_CANCELED)

        val appContainer = (application as? LiteBoxApplication)?.appContainer ?: run {
            finish()
            return
        }

        activeContainer = appContainer
        val activeViewModel = viewModel

        setContent {
            val dayNightMode by produceState(initialValue = DayNightMode.SYSTEM) {
                value = try {
                    appContainer.prefsRepository.getDarkMode()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Exception) {
                    DayNightMode.SYSTEM
                }
            }
            val state by activeViewModel.state.collectAsStateWithLifecycle()
            val pendingEffect by activeViewModel.pendingEffect.collectAsStateWithLifecycle()

            LaunchedEffect(pendingEffect) {
                val effect = pendingEffect ?: return@LaunchedEffect
                handleEffect(effect, appContainer, activeViewModel)
            }

            LiteBoxTheme(dayNightMode = dayNightMode) {
                WidgetShortcutPickerScreen(
                    state = state,
                    onEvent = activeViewModel::onEvent,
                )
            }
        }
    }

    private suspend fun handleEffect(
        effect: WidgetConfigEffect,
        appContainer: LiteBoxAppContainer,
        viewModel: WidgetConfigViewModel,
    ) {
        executeEffect(
            effect = effect,
            canFinish = { canFinishSafely(isFinishing, isDestroyed, isChangingConfigurations) },
            buildResultIntent = { liteApp ->
                withContext(Dispatchers.IO) {
                    appContainer.appShortcutsHelper.createShortcutResultIntent(
                        context = appContainer.appContext,
                        liteApp = liteApp,
                    )
                }
            },
            clearPendingEffect = viewModel::clearPendingEffect,
            resetAfterCreationFailure = viewModel::resetAfterCreationFailure,
            onResultOk = { intent -> setResult(RESULT_OK, intent) },
            onResultCanceled = { setResult(RESULT_CANCELED) },
            finishOwnTask = ::finishOwnTaskOnly,
            finishSafely = ::finishSafely,
        )
    }

    private fun finishSafely() {
        if (canFinishSafely(isFinishing, isDestroyed, isChangingConfigurations)) {
            finish()
        }
    }

    internal companion object {
        internal fun createWidgetConfigViewModel(
            liteAppRepository: LiteAppRepository,
            sandboxPolicyRepository: SandboxPolicyRepository,
            filesDir: File,
            ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        ): WidgetConfigViewModel = WidgetConfigViewModel(
            observeLiteApps = { liteAppRepository.observeAllLiteApps() },
            filesDir = filesDir,
            ioDispatcher = ioDispatcher,
            observeCustomProfiles = { sandboxPolicyRepository.observeCustomProfiles() },
        )

        internal fun canFinishSafely(
            isFinishing: Boolean,
            isDestroyed: Boolean,
            isChangingConfigurations: Boolean,
        ): Boolean = !isFinishing && !isDestroyed && !isChangingConfigurations

        internal suspend fun executeEffect(
            effect: WidgetConfigEffect,
            canFinish: () -> Boolean,
            buildResultIntent: suspend (LiteApp) -> Intent,
            clearPendingEffect: () -> Unit,
            resetAfterCreationFailure: () -> Unit,
            onResultOk: (Intent) -> Unit,
            onResultCanceled: () -> Unit,
            finishOwnTask: () -> Unit,
            finishSafely: () -> Unit,
        ) {
            if (!canFinish()) return
            when (effect) {
                is WidgetConfigEffect.CreateShortcutResult -> {
                    val resultIntent = try {
                        buildResultIntent(effect.liteApp)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Exception) {
                        resetAfterCreationFailure()
                        onResultCanceled()
                        finishSafely()
                        return
                    }
                    if (!canFinish()) return
                    clearPendingEffect()
                    onResultOk(resultIntent)
                    finishOwnTask()
                }
                WidgetConfigEffect.Cancel -> {
                    clearPendingEffect()
                    onResultCanceled()
                    finishSafely()
                }
            }
        }
    }
}
