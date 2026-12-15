package ai.id.vasperalabs.litebox.core.ui.components

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ai.id.vasperalabs.litebox.core.ui.LocalInWindowModalBackEnabled
import ai.id.vasperalabs.litebox.core.ui.R
import ai.id.vasperalabs.litebox.core.ui.motion.LiteBoxMotion
import ai.id.vasperalabs.litebox.core.ui.resolveModalBackHandlerEnabled
import ai.id.vasperalabs.litebox.core.ui.theme.liteBoxColors

private const val MODAL_SCRIM_ENTER_MS = 180
private const val MODAL_CARD_ENTER_MS = 220
private const val MODAL_CARD_EXIT_MS = 160
private const val SHEET_ENTER_MS = 260
private const val MODAL_CARD_INITIAL_SCALE = 0.95f
private const val MODAL_CARD_EXIT_SCALE = 0.97f
private val MODAL_CORNER = 26.dp
private val MODAL_MAX_WIDTH = 460.dp
private val SHEET_MAX_WIDTH = 560.dp

internal val LocalModalHostAnimatedVisibilityScope =
    compositionLocalOf<AnimatedVisibilityScope?> { null }

private val LocalModalHostIsLive = compositionLocalOf { true }

/**
 * Returns `true` only when a live modal is currently open ([isLiveModalPresent]) and the host
 * allows modal Back interception ([hostAllowsModalBack]). Exit animations pass `isLiveModalPresent = false`
 * so hardware Back passes directly through to underlying navigation or lock-shield handling.
 */
fun resolveAnimatedModalBackEnabled(
    isLiveModalPresent: Boolean,
    hostAllowsModalBack: Boolean,
): Boolean = resolveModalBackHandlerEnabled(
    explicitEnabled = isLiveModalPresent,
    hostAllowsModalBack = hostAllowsModalBack,
)

internal fun resolveHostedModalBackEnabled(
    explicitBackEnabled: Boolean,
    hostIsLive: Boolean,
    hostAllowsModalBack: Boolean,
): Boolean = resolveAnimatedModalBackEnabled(
    isLiveModalPresent = explicitBackEnabled && hostIsLive,
    hostAllowsModalBack = hostAllowsModalBack,
)

private class ModalSnapshotHolder<T>(var value: T? = null)

/**
 * Animated in-window modal host that snapshots the last non-null [modal] only while animating out.
 * Passes `isLive = (modal != null)` to [content] so callers immediately release `BackHandler` on dismiss.
 */
@Composable
fun <T : Any> AnimatedInWindowModalHost(
    modal: T?,
    modifier: Modifier = Modifier,
    content: @Composable (activeModal: T, isLive: Boolean) -> Unit,
) {
    val transitionState = remember { MutableTransitionState(false) }
    val snapshotHolder = remember { ModalSnapshotHolder<T>() }

    if (modal != null) {
        snapshotHolder.value = modal
    }
    val isLive = modal != null
    transitionState.targetState = isLive

    val isVisibleOrAnimating = transitionState.currentState || transitionState.targetState
    if (!isVisibleOrAnimating) {
        snapshotHolder.value = null
        return
    }

    val activeModal = modal ?: snapshotHolder.value ?: return

    AnimatedVisibility(
        visibleState = transitionState,
        modifier = modifier.fillMaxSize(),
        enter = EnterTransition.None,
        exit = ExitTransition.None,
    ) {
        Box(modifier = Modifier.fillMaxSize()) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .animateEnterExit(
                        enter = fadeIn(
                            animationSpec = tween(
                                durationMillis = MODAL_SCRIM_ENTER_MS,
                                easing = LiteBoxMotion.StandardEasing,
                            ),
                        ),
                        exit = fadeOut(
                            animationSpec = tween(
                                durationMillis = LiteBoxMotion.FastMs,
                                easing = LiteBoxMotion.StandardEasing,
                            ),
                        ),
                    )
                    .background(MaterialTheme.liteBoxColors.modalScrim),
            )

            CompositionLocalProvider(
                LocalModalHostAnimatedVisibilityScope provides this@AnimatedVisibility,
                LocalModalHostIsLive provides isLive,
                LocalInWindowModalBackEnabled provides resolveAnimatedModalBackEnabled(
                    isLiveModalPresent = isLive,
                    hostAllowsModalBack = LocalInWindowModalBackEnabled.current,
                ),
            ) {
                content(activeModal, isLive)
            }
        }
    }
}

/**
 * Unified centered in-window modal dialog frame (`26.dp` corners, `0.75.dp` frosted border,
 * `Role.Button` sibling scrim, `focusGroup()`, `safeDrawingPadding()`, and `FlowRow` actions).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun LiteBoxModalFrame(
    title: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    backHandlerEnabled: Boolean = true,
    showCloseButton: Boolean = true,
    headerContent: (@Composable () -> Unit)? = null,
    actions: @Composable () -> Unit,
    content: @Composable ColumnScope.() -> Unit,
) {
    val hostAnimatedScope = LocalModalHostAnimatedVisibilityScope.current
    val hostIsLive = LocalModalHostIsLive.current
    val closeLabel = stringResource(R.string.close)
    val modalShape = remember { RoundedCornerShape(MODAL_CORNER) }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.Center,
    ) {
        ModalBackAndScrim(
            onDismiss = onDismiss,
            backHandlerEnabled = backHandlerEnabled,
            closeLabel = closeLabel,
            isHostedInAnimatedHost = hostAnimatedScope != null,
        )

        Box(
            modifier = Modifier
                .fillMaxSize()
                .safeDrawingPadding(),
            contentAlignment = Alignment.Center,
        ) {
            val animatedModifier = if (hostAnimatedScope != null) {
                with(hostAnimatedScope) {
                    Modifier.animateEnterExit(
                        enter = fadeIn(
                            animationSpec = tween(
                                durationMillis = MODAL_CARD_ENTER_MS,
                                easing = LiteBoxMotion.EmphasizedDecelerate,
                            ),
                        ) + scaleIn(
                            initialScale = MODAL_CARD_INITIAL_SCALE,
                            animationSpec = tween(
                                durationMillis = MODAL_CARD_ENTER_MS,
                                easing = LiteBoxMotion.EmphasizedDecelerate,
                            ),
                        ),
                        exit = fadeOut(
                            animationSpec = tween(
                                durationMillis = MODAL_CARD_EXIT_MS,
                                easing = LiteBoxMotion.EmphasizedAccelerate,
                            ),
                        ) + scaleOut(
                            targetScale = MODAL_CARD_EXIT_SCALE,
                            animationSpec = tween(
                                durationMillis = MODAL_CARD_EXIT_MS,
                                easing = LiteBoxMotion.EmphasizedAccelerate,
                            ),
                        ),
                    )
                }
            } else {
                Modifier
            }

            Surface(
                modifier = animatedModifier
                    .padding(24.dp)
                    .fillMaxWidth()
                    .widthIn(max = MODAL_MAX_WIDTH)
                    .focusGroup()
                    .modalSurfacePointerGuard(isLive = hostIsLive),
                shape = modalShape,
                color = MaterialTheme.colorScheme.surface,
                contentColor = MaterialTheme.colorScheme.onSurface,
                border = BorderStroke(0.75.dp, MaterialTheme.liteBoxColors.frostedBorder),
                shadowElevation = 6.dp,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 16.dp),
                ) {
                    ModalTitleHeaderRow(
                        title = title,
                        showCloseButton = showCloseButton,
                        closeLabel = closeLabel,
                        onDismiss = { if (hostIsLive) onDismiss() },
                    )
                    if (headerContent != null) {
                        Spacer(modifier = Modifier.height(6.dp))
                        headerContent()
                    }
                    Spacer(modifier = Modifier.height(8.dp))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false),
                        verticalArrangement = Arrangement.spacedBy(10.dp),
                        content = content,
                    )
                    Spacer(modifier = Modifier.height(16.dp))
                    FlowRow(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        actions()
                    }
                }
            }
        }
    }
}

/**
 * Unified bottom-anchored in-window sheet frame (`26.dp` top corners, `36×4.dp` drag handle pill,
 * `0.75.dp` frosted border, `navigationBarsPadding()`, sibling `Role.Button` scrim, and `BackHandler`).
 */
@Composable
fun LiteBoxBottomSheetFrame(
    title: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    backHandlerEnabled: Boolean = true,
    content: @Composable ColumnScope.() -> Unit,
) {
    val hostAnimatedScope = LocalModalHostAnimatedVisibilityScope.current
    val hostIsLive = LocalModalHostIsLive.current
    val closeLabel = stringResource(R.string.close)
    val sheetShape = remember {
        RoundedCornerShape(topStart = MODAL_CORNER, topEnd = MODAL_CORNER)
    }

    Box(
        modifier = modifier.fillMaxSize(),
        contentAlignment = Alignment.BottomCenter,
    ) {
        ModalBackAndScrim(
            onDismiss = onDismiss,
            backHandlerEnabled = backHandlerEnabled,
            closeLabel = closeLabel,
            isHostedInAnimatedHost = hostAnimatedScope != null,
        )

        Box(
            modifier = Modifier
                .fillMaxSize()
                .statusBarsPadding(),
            contentAlignment = Alignment.BottomCenter,
        ) {
            val animatedModifier = if (hostAnimatedScope != null) {
                with(hostAnimatedScope) {
                    Modifier.animateEnterExit(
                        enter = slideInVertically(
                            animationSpec = tween(
                                durationMillis = SHEET_ENTER_MS,
                                easing = LiteBoxMotion.EmphasizedDecelerate,
                            ),
                        ) { it / 3 } + fadeIn(
                            animationSpec = tween(
                                durationMillis = SHEET_ENTER_MS,
                                easing = LiteBoxMotion.EmphasizedDecelerate,
                            ),
                        ),
                        exit = slideOutVertically(
                            animationSpec = tween(
                                durationMillis = LiteBoxMotion.ExitMs,
                                easing = LiteBoxMotion.EmphasizedAccelerate,
                            ),
                        ) { it / 3 } + fadeOut(
                            animationSpec = tween(
                                durationMillis = LiteBoxMotion.ExitMs,
                                easing = LiteBoxMotion.EmphasizedAccelerate,
                            ),
                        ),
                    )
                }
            } else {
                Modifier
            }

            Surface(
                modifier = animatedModifier
                    .fillMaxWidth()
                    .widthIn(max = SHEET_MAX_WIDTH)
                    .focusGroup()
                    .modalSurfacePointerGuard(isLive = hostIsLive),
                shape = sheetShape,
                color = MaterialTheme.colorScheme.surface,
                contentColor = MaterialTheme.colorScheme.onSurface,
                border = BorderStroke(0.75.dp, MaterialTheme.liteBoxColors.frostedBorder),
                shadowElevation = 6.dp,
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .navigationBarsPadding()
                        .padding(bottom = 16.dp),
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 10.dp, bottom = 4.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Box(
                            modifier = Modifier
                                .size(width = 36.dp, height = 4.dp)
                                .clip(RoundedCornerShape(50))
                                .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.36f)),
                        )
                    }
                    ModalTitleHeaderRow(
                        title = title,
                        showCloseButton = true,
                        closeLabel = closeLabel,
                        onDismiss = { if (hostIsLive) onDismiss() },
                        modifier = Modifier.padding(start = 20.dp, end = 8.dp),
                    )
                    if (!subtitle.isNullOrBlank()) {
                        Text(
                            text = subtitle,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 4.dp),
                        )
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .weight(1f, fill = false),
                        content = content,
                    )
                }
            }
        }
    }
}

private fun Modifier.modalSurfacePointerGuard(isLive: Boolean): Modifier = this
    .then(if (!isLive) Modifier.clearAndSetSemantics {} else Modifier)
    .pointerInput(isLive) {
        if (!isLive) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    event.changes.forEach { it.consume() }
                }
            }
        } else {
            detectTapGestures { }
        }
    }

@Composable
private fun ModalBackAndScrim(
    onDismiss: () -> Unit,
    backHandlerEnabled: Boolean,
    closeLabel: String,
    isHostedInAnimatedHost: Boolean,
) {
    val hostIsLive = LocalModalHostIsLive.current
    BackHandler(
        enabled = resolveHostedModalBackEnabled(
            explicitBackEnabled = backHandlerEnabled,
            hostIsLive = hostIsLive,
            hostAllowsModalBack = LocalInWindowModalBackEnabled.current,
        ),
        onBack = onDismiss,
    )

    val scrimInteraction = remember { MutableInteractionSource() }
    val scrimColor = if (isHostedInAnimatedHost) {
        Color.Transparent
    } else {
        MaterialTheme.liteBoxColors.modalScrim
    }
    val scrimClickModifier = if (hostIsLive) {
        Modifier.clickable(
            interactionSource = scrimInteraction,
            indication = null,
            role = Role.Button,
            onClickLabel = closeLabel,
            onClick = onDismiss,
        )
    } else {
        Modifier
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(scrimColor)
            .then(scrimClickModifier),
    )
}

@Composable
private fun ModalTitleHeaderRow(
    title: String,
    showCloseButton: Boolean,
    closeLabel: String,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(vertical = if (showCloseButton) 0.dp else 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.titleLarge,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier
                .weight(1f)
                .semantics { heading() },
        )
        if (showCloseButton) {
            IconButton(
                onClick = onDismiss,
                modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
            ) {
                Icon(
                    painter = painterResource(R.drawable.ic_litebox_close),
                    contentDescription = closeLabel,
                )
            }
        }
    }
}
