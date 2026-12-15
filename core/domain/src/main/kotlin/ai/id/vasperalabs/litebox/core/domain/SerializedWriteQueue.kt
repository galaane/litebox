package ai.id.vasperalabs.litebox.core.domain

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext

/**
 * Single-writer FIFO coroutine queue preserving strict serialization order for asynchronous persistence
 * and filesystem mutations. Exposes [withLock] so callers can coordinate atomic state updates under
 * the same monitor as queue enqueue/drain state.
 */
class SerializedWriteQueue(
    private val scope: CoroutineScope,
    private val context: CoroutineContext = EmptyCoroutineContext,
    private val onOpFailure: (suspend (Exception) -> Unit)? = null,
    private val pollIdleStepLocked: ((enqueueSeq: Long) -> (suspend () -> Unit)?)? = null,
    private val hasPendingExtraLocked: (() -> Boolean)? = null,
    private val hasIdleWorkLocked: (() -> Boolean)? = hasPendingExtraLocked,
    private val onClearLocked: (() -> Unit)? = null,
) {
    @PublishedApi
    internal val lock = Any()

    private val queue = ArrayDeque<suspend () -> Unit>()
    private var drainJob: Job? = null
    private var enqueueSeq: Long = 0L

    inline fun <R> withLock(block: () -> R): R = synchronized(lock) { block() }

    /**
     * Enqueues [op] while the caller already holds [withLock]. Returns the newly created lazy [Job]
     * if no drain coroutine was active; callers MUST call `job?.start()` outside [withLock].
     */
    fun enqueueLocked(op: suspend () -> Unit): Job? {
        enqueueSeq += 1L
        queue.addLast(op)
        if (drainJob?.isActive == true) {
            return null
        }
        lateinit var launched: Job
        launched = scope.launch(context, start = CoroutineStart.LAZY) {
            drainLoop(launched)
        }
        drainJob = launched
        return launched
    }

    fun enqueue(op: suspend () -> Unit) {
        val jobToStart = withLock { enqueueLocked(op) }
        jobToStart?.start()
    }

    suspend fun <T> enqueueAndAwait(block: suspend () -> T): Result<T> {
        val result = CompletableDeferred<Result<T>>()
        enqueue {
            val outcome = runCancellableCatching { block() }
            result.complete(outcome)
        }
        return result.await()
    }

    suspend fun awaitIdle() {
        while (true) {
            val job = withLock { drainJob } ?: return
            job.join()
        }
    }

    fun hasPending(): Boolean = withLock { hasPendingLocked() }

    fun hasPendingLocked(): Boolean =
        drainJob?.isActive == true ||
            queue.isNotEmpty() ||
            (hasPendingExtraLocked?.invoke() == true)

    fun hasQueued(): Boolean = withLock { hasQueuedLocked() }

    fun hasQueuedLocked(): Boolean = queue.isNotEmpty()

    fun enqueueSequenceLocked(): Long = enqueueSeq

    fun cancelAndClear(cancelJob: Boolean = true) {
        val activeJob = withLock {
            queue.clear()
            onClearLocked?.invoke()
            drainJob.also { drainJob = null }
        }
        if (cancelJob) {
            activeJob?.cancel()
        }
    }

    private suspend fun drainLoop(selfJob: Job) {
        try {
            while (true) {
                var isIdleStep = false
                val step = withLock {
                    val queued = queue.removeFirstOrNull()
                    if (queued != null) {
                        queued
                    } else {
                        val idle = pollIdleStepLocked?.invoke(enqueueSeq)
                        if (idle != null) {
                            isIdleStep = true
                            idle
                        } else if (hasIdleWorkLocked?.invoke() != true) {
                            if (drainJob === selfJob) {
                                drainJob = null
                            }
                            null
                        } else {
                            isIdleStep = true
                            suspend {}
                        }
                    }
                } ?: return

                if (!isIdleStep) {
                    val failureHandler = onOpFailure
                    if (failureHandler != null) {
                        try {
                            step()
                        } catch (ce: CancellationException) {
                            throw ce
                        } catch (e: Exception) {
                            failureHandler(e)
                        }
                    } else {
                        step()
                    }
                } else {
                    step()
                }
            }
        } catch (t: Throwable) {
            withLock {
                if (drainJob === selfJob) {
                    drainJob = null
                }
                queue.clear()
                onClearLocked?.invoke()
            }
            throw t
        }
    }
}
