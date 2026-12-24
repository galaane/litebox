package com.galaane.litebox.core.ui.motion

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.ui.unit.IntOffset
import kotlin.math.roundToInt

/** Centralized durations, easings, springs, and navigation transitions for LiteBox. */
object LiteBoxMotion {
    const val FastMs = 150
    const val StandardMs = 240
    const val EmphasizedMs = 280
    const val ExitMs = 190
    private const val SWIPE_EDGE_RIGHT = 1
    private const val PREDICTIVE_POP_ENTER_PARALLAX_FRACTION = 0.14f

    val EmphasizedDecelerate: Easing = CubicBezierEasing(0.05f, 0.7f, 0.1f, 1.0f)
    val EmphasizedAccelerate: Easing = CubicBezierEasing(0.3f, 0.0f, 0.8f, 0.15f)
    val StandardEasing: Easing = FastOutSlowInEasing

    val SnappySpring: SpringSpec<Float> = spring(
        dampingRatio = 0.86f,
        stiffness = 520f,
    )

    val GentleSpring: SpringSpec<IntOffset> = spring(
        dampingRatio = 0.90f,
        stiffness = 360f,
    )

    /** Forward navigation enter transition (+6% horizontal slide + fade). */
    fun navEnterTransition(): EnterTransition =
        fadeIn(tween(durationMillis = StandardMs, easing = EmphasizedDecelerate)) +
            slideInHorizontally(tween(durationMillis = StandardMs, easing = EmphasizedDecelerate)) {
                (it * 0.06f).roundToInt()
            }

    /** Forward navigation exit transition (-3% horizontal slide + fade). */
    fun navExitTransition(): ExitTransition =
        fadeOut(tween(durationMillis = ExitMs, easing = EmphasizedAccelerate)) +
            slideOutHorizontally(tween(durationMillis = ExitMs, easing = EmphasizedAccelerate)) {
                -(it * 0.03f).roundToInt()
            }

    /** Back-stack pop enter transition (-4% horizontal slide + fade). */
    fun navPopEnterTransition(): EnterTransition =
        fadeIn(tween(durationMillis = StandardMs, easing = EmphasizedDecelerate)) +
            slideInHorizontally(tween(durationMillis = StandardMs, easing = EmphasizedDecelerate)) {
                -(it * 0.04f).roundToInt()
            }

    /** Back-stack pop exit transition (+6% horizontal slide + fade). */
    fun navPopExitTransition(): ExitTransition =
        fadeOut(tween(durationMillis = ExitMs, easing = EmphasizedAccelerate)) +
            slideOutHorizontally(tween(durationMillis = ExitMs, easing = EmphasizedAccelerate)) {
                (it * 0.06f).roundToInt()
            }

    /** Returns `+1` for left-edge/non-edge back gestures (slide right) and `-1` for right-edge swipes (slide left). */
    internal fun resolvePredictiveBackSlideDirection(swipeEdge: Int): Int =
        if (swipeEdge == SWIPE_EDGE_RIGHT) -1 else 1

    /** Resolves initial horizontal parallax offset in px for the destination revealed under a predictive back swipe. */
    internal fun resolvePredictiveBackEnterOffsetPx(fullWidth: Int, swipeEdge: Int): Int =
        -(fullWidth * PREDICTIVE_POP_ENTER_PARALLAX_FRACTION * resolvePredictiveBackSlideDirection(swipeEdge))
            .roundToInt()

    /** Resolves full-width horizontal exit offset in px so the top screen slides off cleanly without scaling down. */
    internal fun resolvePredictiveBackExitOffsetPx(fullWidth: Int, swipeEdge: Int): Int =
        fullWidth * resolvePredictiveBackSlideDirection(swipeEdge)

    /** Predictive-back pop enter transition revealing the underlying destination with subtle horizontal parallax. */
    fun navPredictivePopEnterTransition(swipeEdge: Int): EnterTransition =
        slideInHorizontally(tween(durationMillis = StandardMs, easing = LinearEasing)) { fullWidth ->
            resolvePredictiveBackEnterOffsetPx(fullWidth = fullWidth, swipeEdge = swipeEdge)
        }

    /** Predictive-back pop exit transition sliding the exiting screen off horizontally in the gesture direction. */
    fun navPredictivePopExitTransition(swipeEdge: Int): ExitTransition =
        slideOutHorizontally(tween(durationMillis = StandardMs, easing = LinearEasing)) { fullWidth ->
            resolvePredictiveBackExitOffsetPx(fullWidth = fullWidth, swipeEdge = swipeEdge)
        }
}
