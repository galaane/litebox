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
import ai.id.vasperalabs.litebox.core.model.DayNightMode
import ai.id.vasperalabs.litebox.core.model.EndpointRole
import ai.id.vasperalabs.litebox.core.model.LiteAppLaunchRequest
import ai.id.vasperalabs.litebox.core.rustbridge.ProcessGuard
import ai.id.vasperalabs.litebox.core.ui.theme.LiteBoxTheme
import ai.id.vasperalabs.litebox.di.LiteBoxAppContainer
import ai.id.vasperalabs.litebox.di.viewModelFactory
import ai.id.vasperalabs.litebox.feature.shortcuts.share.ShareEffect
import ai.id.vasperalabs.litebox.feature.shortcuts.share.ShareSheetScreen
import ai.id.vasperalabs.litebox.feature.shortcuts.share.ShareViewModel
import ai.id.vasperalabs.litebox.routing.MultiWindowRouter
import kotlinx.coroutines.CancellationException

/** Translucent `ACTION_SEND` (`text/plain`) bottom-sheet host routing shared URLs/text to Lite-Apps, Browser, or Reader. */
class ShareActivity : ComponentActivity() {
    private var validatedSharedText: String = ""
    private var activeContainer: LiteBoxAppContainer? = null

    private val viewModel: ShareViewModel by viewModels {
        viewModelFactory {
            val container = requireNotNull(activeContainer)
            ShareViewModel(
                rawText = validatedSharedText,
                filesDir = container.appContext.filesDir,
                loadShareEndpoints = {
                    container.feedRepository.getEnabledEndpoints(EndpointRole.SHARE)
                },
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

        val sharedText = extractValidSharedText(intent) ?: run {
            finish()
            return
        }
        val appContainer = (application as? LiteBoxApplication)?.appContainer ?: run {
            finish()
            return
        }

        validatedSharedText = sharedText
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
                ShareSheetScreen(
                    state = state,
                    onEvent = activeViewModel::onEvent,
                )
            }
        }
    }

    private suspend fun handleEffect(
        effect: ShareEffect,
        appContainer: LiteBoxAppContainer,
        viewModel: ShareViewModel,
    ) {
        executeEffect(
            effect = effect,
            canFinish = { canFinishSafely(isFinishing, isDestroyed, isChangingConfigurations) },
            routeLaunchRequest = { request ->
                appContainer.createActivityRouter(this@ShareActivity)
                    .routeLaunchRequest(request)
            },
            launchSystemShare = { text ->
                MultiWindowRouter.launchExternalSystemShare(this@ShareActivity, text)
            },
            clearPendingEffect = viewModel::clearPendingEffect,
            finishSafely = ::finishSafely,
        )
    }

    private fun finishSafely() {
        if (canFinishSafely(isFinishing, isDestroyed, isChangingConfigurations)) {
            finish()
        }
    }

    internal companion object {
        internal fun canFinishSafely(
            isFinishing: Boolean,
            isDestroyed: Boolean,
            isChangingConfigurations: Boolean,
        ): Boolean = !isFinishing && !isDestroyed && !isChangingConfigurations

        internal suspend fun executeEffect(
            effect: ShareEffect,
            canFinish: () -> Boolean,
            routeLaunchRequest: suspend (LiteAppLaunchRequest) -> Unit,
            launchSystemShare: (String) -> Unit,
            clearPendingEffect: () -> Unit,
            finishSafely: () -> Unit,
        ) {
            if (!canFinish()) return
            when (effect) {
                is ShareEffect.LaunchRequest -> {
                    try {
                        routeLaunchRequest(effect.request)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Exception) {
                        // Ensure translucent share overlay always closes cleanly on unexpected errors.
                    }
                    if (!canFinish()) return
                    clearPendingEffect()
                    finishSafely()
                }
                is ShareEffect.LaunchSystemShare -> {
                    launchSystemShare(effect.rawText)
                    clearPendingEffect()
                    finishSafely()
                }
                ShareEffect.Finish -> {
                    clearPendingEffect()
                    finishSafely()
                }
            }
        }

        /** Validates `ACTION_SEND` + `text/plain*` MIME + non-blank `EXTRA_TEXT`, isolating untrusted Parcelables. */
        internal fun extractValidSharedText(intent: Intent?): String? {
            if (intent == null) return null
            val action = runCatching { intent.action }.getOrNull()
            val mimeType = runCatching { intent.type }.getOrNull()
            val extraText = runCatching {
                intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString()
                    ?: intent.getStringExtra(Intent.EXTRA_TEXT)
            }.getOrNull()
            return validateSharePayload(action = action, mimeType = mimeType, extraText = extraText)
        }

        /** Pure-JVM validation helper for incoming `ACTION_SEND` payloads. */
        internal fun validateSharePayload(
            action: String?,
            mimeType: String?,
            extraText: String?,
        ): String? {
            if (action != Intent.ACTION_SEND) return null
            val normalizedMime = mimeType?.trim() ?: return null
            if (!normalizedMime.startsWith("text/plain", ignoreCase = true)) return null
            return extraText?.takeIf { it.isNotBlank() }
        }
    }
}
