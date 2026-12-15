package ai.id.vasperalabs.litebox

import androidx.activity.ComponentActivity

/** Finishes a standalone dispatcher Activity, removing its task only when it owns the task root. */
internal fun ComponentActivity.finishOwnTaskOnly() {
    if (isFinishing || isDestroyed) return
    finishActivityRespectingTaskRoot(
        isTaskRoot = isTaskRoot,
        finishAndRemoveTask = ::finishAndRemoveTask,
        finish = ::finish,
    )
}

/** Pure-JVM dispatch selecting [finishAndRemoveTask] when [isTaskRoot] is true, else [finish]. */
internal fun finishActivityRespectingTaskRoot(
    isTaskRoot: Boolean,
    finishAndRemoveTask: () -> Unit,
    finish: () -> Unit,
) {
    if (isTaskRoot) {
        finishAndRemoveTask()
    } else {
        finish()
    }
}
