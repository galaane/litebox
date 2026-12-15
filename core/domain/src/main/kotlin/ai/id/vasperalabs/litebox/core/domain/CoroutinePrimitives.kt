package ai.id.vasperalabs.litebox.core.domain

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/** Executes [block] catching non-cancellation [Exception]s into [Result], while rethrowing [CancellationException] and [Error]s. */
inline fun <T> runCancellableCatching(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (ce: CancellationException) {
    throw ce
} catch (e: Exception) {
    Result.failure(e)
}

/** Sends [effect] via non-blocking [Channel.trySend], falling back to suspending `send` on [scope] if the channel buffer is full. */
fun <E> Channel<E>.emitBuffered(scope: CoroutineScope, effect: E) {
    if (!trySend(effect).isSuccess) {
        scope.launch { send(effect) }
    }
}
