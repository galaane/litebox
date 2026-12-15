package ai.id.vasperalabs.litebox.core.domain

import java.util.concurrent.atomic.AtomicBoolean

/**
 * Thread-safe single-shot callback wrapper backed by an [AtomicBoolean].
 *
 * Ensures one-shot native/WebView callbacks (SSL decisions, HTTP auth prompts, permissions,
 * downloads) invoke their underlying handler at most once even under cancellation or races.
 */
class SingleShotAction<T>(
    private val action: (T) -> Unit,
) {
    private val invoked = AtomicBoolean(false)

    /** Invokes [action] with [value] iff this action has not already fired; returns `true` on first execution. */
    fun invokeOnce(value: T): Boolean {
        if (!invoked.compareAndSet(false, true)) return false
        action(value)
        return true
    }

    /** Returns `true` once [invokeOnce] has claimed execution. */
    fun isInvoked(): Boolean = invoked.get()
}
