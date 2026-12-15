package ai.id.vasperalabs.litebox.feature.browser.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ai.id.vasperalabs.litebox.core.ui.components.LiteBoxGroupCard
import ai.id.vasperalabs.litebox.core.ui.motion.LiteBoxMotion
import ai.id.vasperalabs.litebox.core.webview.PageBlockReason
import ai.id.vasperalabs.litebox.feature.browser.BrowserEvent
import ai.id.vasperalabs.litebox.feature.browser.BrowserUiState
import ai.id.vasperalabs.litebox.feature.browser.R
import ai.id.vasperalabs.litebox.core.ui.R as CoreUiR

private const val ERROR_CARD_INITIAL_SCALE = 0.96f

/**
 * Full-surface error, policy-block, and renderer-crash recovery overlay rendered over the active WebView.
 * Distinguishes network/policy Retry from renderer-crash Reload Page and Restart Window actions.
 */
@Composable
fun BrowserErrorOverlay(
    state: BrowserUiState,
    onEvent: (BrowserEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val crash = state.activeRendererCrash
    val blocked = state.activeBlockedReason
    val navError = state.activeErrorOverlay
    if (crash == null && blocked == null && navError == null) return

    val cardVisibleState = remember { MutableTransitionState(false).apply { targetState = true } }
    val buttonShape = remember { RoundedCornerShape(14.dp) }

    Surface(
        modifier = modifier
            .fillMaxSize()
            .pointerInput(Unit) { detectTapGestures { } },
        color = MaterialTheme.colorScheme.surface,
        contentColor = MaterialTheme.colorScheme.onSurface,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .verticalScroll(rememberScrollState())
                .padding(24.dp),
            contentAlignment = Alignment.Center,
        ) {
            AnimatedVisibility(
                visibleState = cardVisibleState,
                enter = fadeIn(
                    animationSpec = tween(
                        durationMillis = LiteBoxMotion.StandardMs,
                        easing = LiteBoxMotion.EmphasizedDecelerate,
                    ),
                ) + scaleIn(
                    initialScale = ERROR_CARD_INITIAL_SCALE,
                    animationSpec = tween(
                        durationMillis = LiteBoxMotion.StandardMs,
                        easing = LiteBoxMotion.EmphasizedDecelerate,
                    ),
                ),
                exit = fadeOut(
                    animationSpec = tween(
                        durationMillis = LiteBoxMotion.ExitMs,
                        easing = LiteBoxMotion.EmphasizedAccelerate,
                    ),
                ),
            ) {
                LiteBoxGroupCard(
                    modifier = Modifier.widthIn(max = 400.dp),
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(24.dp),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(14.dp),
                    ) {
                        if (crash != null) {
                            ErrorOverlayIconTile(
                                iconRes = CoreUiR.drawable.ic_litebox_warning,
                                isError = true,
                            )
                            Text(
                                text = stringResource(R.string.renderer_crash_title),
                                style = MaterialTheme.typography.headlineSmall,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.semantics { heading() },
                            )
                            Text(
                                text = stringResource(R.string.renderer_crash_message),
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            )
                            val failingUrl = crash.failingUrl?.trim().orEmpty()
                            if (failingUrl.isNotEmpty()) {
                                Text(
                                    text = failingUrl,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                Button(
                                    onClick = { onEvent(BrowserEvent.ReloadCrashedRenderer) },
                                    shape = buttonShape,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp),
                                ) {
                                    Text(text = stringResource(R.string.renderer_crash_reload))
                                }
                                FilledTonalButton(
                                    onClick = { onEvent(BrowserEvent.RestartWindow) },
                                    shape = buttonShape,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 48.dp),
                                ) {
                                    Text(text = stringResource(R.string.renderer_crash_restart_window))
                                }
                            }
                        } else {
                            val isPolicyBlock = blocked != null && blocked != PageBlockReason.PROXY_UNAVAILABLE
                            val iconRes = when (blocked) {
                                PageBlockReason.PROXY_UNAVAILABLE, null -> CoreUiR.drawable.ic_litebox_warning
                                else -> CoreUiR.drawable.ic_litebox_shield
                            }
                            val titleRes = when (blocked) {
                                PageBlockReason.DOMAIN_CONTAINMENT ->
                                    R.string.error_blocked_domain_containment_title
                                PageBlockReason.PROXY_UNAVAILABLE ->
                                    R.string.error_blocked_proxy_unavailable_title
                                null -> R.string.error_page_title
                                else -> R.string.error_blocked_title
                            }
                            val reasonText = when (blocked) {
                                PageBlockReason.CONTENT_BLOCKER ->
                                    stringResource(R.string.error_blocked_content_blocker)
                                PageBlockReason.APP_INSTALL_ATTEMPT ->
                                    stringResource(R.string.error_blocked_app_install)
                                PageBlockReason.NON_HTTP_URL ->
                                    stringResource(R.string.error_blocked_non_http)
                                PageBlockReason.DOMAIN_CONTAINMENT ->
                                    stringResource(R.string.error_blocked_domain_containment)
                                PageBlockReason.PROXY_UNAVAILABLE ->
                                    stringResource(R.string.error_blocked_proxy_unavailable)
                                null -> navError?.description?.takeIf { it.isNotBlank() }
                                    ?: stringResource(R.string.browser_error_code, navError?.errorCode ?: 0)
                            }
                            val failedUrl = (navError?.url ?: state.activeBlockedUrl)?.trim().orEmpty()

                            ErrorOverlayIconTile(
                                iconRes = iconRes,
                                isError = !isPolicyBlock,
                            )
                            Text(
                                text = stringResource(titleRes),
                                style = MaterialTheme.typography.headlineSmall,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.semantics { heading() },
                            )
                            Text(
                                text = reasonText,
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                textAlign = TextAlign.Center,
                                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                            )
                            if (failedUrl.isNotEmpty()) {
                                Text(
                                    text = failedUrl,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    textAlign = TextAlign.Center,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                            ) {
                                if (blocked == PageBlockReason.DOMAIN_CONTAINMENT) {
                                    if (failedUrl.isNotEmpty()) {
                                        Button(
                                            onClick = { onEvent(BrowserEvent.OpenBlockedUrlInIncognito) },
                                            shape = buttonShape,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .heightIn(min = 48.dp),
                                        ) {
                                            Text(text = stringResource(R.string.error_blocked_open_in_incognito))
                                        }
                                    }
                                } else {
                                    Button(
                                        onClick = { onEvent(BrowserEvent.RetryFailedNavigation) },
                                        shape = buttonShape,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 48.dp),
                                    ) {
                                        Text(text = stringResource(R.string.error_retry))
                                    }
                                    if (blocked == PageBlockReason.PROXY_UNAVAILABLE) {
                                        FilledTonalButton(
                                            onClick = { onEvent(BrowserEvent.OpenSandboxPolicySettings) },
                                            shape = buttonShape,
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .heightIn(min = 48.dp),
                                        ) {
                                            Text(text = stringResource(R.string.error_open_sandbox_policies))
                                        }
                                    }
                                }

                                if (state.displayedCanGoBack) {
                                    OutlinedButton(
                                        onClick = { onEvent(BrowserEvent.GoBack) },
                                        shape = buttonShape,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .heightIn(min = 48.dp),
                                    ) {
                                        Text(text = stringResource(R.string.error_go_back))
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ErrorOverlayIconTile(
    iconRes: Int,
    isError: Boolean,
) {
    val containerColor = if (isError) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        MaterialTheme.colorScheme.primaryContainer
    }
    val contentColor = if (isError) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.onPrimaryContainer
    }

    Surface(
        modifier = Modifier.size(56.dp),
        shape = RoundedCornerShape(16.dp),
        color = containerColor,
        contentColor = contentColor,
    ) {
        Box(contentAlignment = Alignment.Center) {
            Icon(
                painter = painterResource(iconRes),
                contentDescription = null,
                modifier = Modifier.size(28.dp),
            )
        }
    }
}
