package ai.id.vasperalabs.litebox.core.ui.motion

import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FastOutSlowInEasing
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
}
