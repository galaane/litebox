package ai.id.vasperalabs.litebox.feature.browser.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import ai.id.vasperalabs.litebox.core.ui.theme.liteBoxColors
import ai.id.vasperalabs.litebox.feature.browser.R

private const val PROGRESS_ENTER_MS = 120
private const val PROGRESS_EXIT_MS = 220
private const val PROGRESS_FILL_MS = 160

/** Normalizes a `0..100` integer page progress percentage into a `0f..1f` fraction. */
internal fun normalizedProgressFraction(progress: Int): Float = progress.coerceIn(0, 100) / 100f

/** Smooth animated coral-crimson gradient progress bar with polite TalkBack live-region announcements. */
@Composable
fun BrowserProgressBar(
    progress: Int,
    isVisible: Boolean,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = isVisible,
        modifier = modifier.fillMaxWidth(),
        enter = fadeIn(animationSpec = tween(durationMillis = PROGRESS_ENTER_MS)),
        exit = fadeOut(animationSpec = tween(durationMillis = PROGRESS_EXIT_MS)),
    ) {
        val clamped = progress.coerceIn(0, 100)
        val progressLabel = stringResource(R.string.browser_loading_progress, clamped)
        val animatedFractionState = animateFloatAsState(
            targetValue = normalizedProgressFraction(progress),
            animationSpec = tween(
                durationMillis = PROGRESS_FILL_MS,
                easing = FastOutSlowInEasing,
            ),
            label = "browserProgressFraction",
        )
        val brandColors = MaterialTheme.liteBoxColors
        val brandStart = brandColors.brandGradientStart
        val brandMid = brandColors.brandGradientMid
        val brandEnd = brandColors.brandGradientEnd
        val trackColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)

        Spacer(
            modifier = Modifier
                .fillMaxWidth()
                .height(3.dp)
                .semantics {
                    contentDescription = progressLabel
                    liveRegion = LiveRegionMode.Polite
                }
                .drawWithCache {
                    val barHeight = size.height
                    val corner = CornerRadius(barHeight / 2f, barHeight / 2f)
                    val fillBrush = Brush.horizontalGradient(
                        colorStops = arrayOf(
                            0.0f to brandStart,
                            0.45f to brandMid,
                            1.0f to brandEnd,
                        ),
                        startX = 0f,
                        endX = size.width.coerceAtLeast(1f),
                    )
                    onDrawBehind {
                        drawRoundRect(
                            color = trackColor,
                            size = size,
                            cornerRadius = corner,
                        )
                        val fillWidth = size.width * animatedFractionState.value.coerceIn(0f, 1f)
                        if (fillWidth > 0f) {
                            drawRoundRect(
                                brush = fillBrush,
                                size = Size(width = fillWidth, height = barHeight),
                                cornerRadius = corner,
                            )
                        }
                    }
                },
        )
    }
}
