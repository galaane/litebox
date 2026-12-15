package ai.id.vasperalabs.litebox.core.domain

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CoroutinePrimitivesAndQueueTest {
    @Test
    fun runCancellableCatching_catchesException_andRethrowsCancellationAndError() {
        var threwCancellation = false
        try {
            runCancellableCatching { throw CancellationException("cancelled") }
        } catch (_: CancellationException) {
            threwCancellation = true
        }
        assertTrue(threwCancellation)

        var threwError = false
        try {
            runCancellableCatching { throw AssertionError("fatal error") }
        } catch (_: AssertionError) {
            threwError = true
        }
        assertTrue(threwError)

        val failed = runCancellableCatching { throw IllegalStateException("recoverable") }
        assertTrue(failed.isFailure)
        assertEquals("recoverable", failed.exceptionOrNull()?.message)
    }

    @Test
    fun emitBuffered_usesTrySendAndFallsBackWhenChannelIsFull() = runTest {
        val channel = Channel<Int>(capacity = 1)
        val received = mutableListOf<Int>()

        channel.emitBuffered(backgroundScope, 1)
        channel.emitBuffered(backgroundScope, 2)

        val collector = launch {
            for (item in channel) {
                received += item
                if (received.size == 2) break
            }
        }
        advanceUntilIdle()
        collector.join()

        assertEquals(listOf(1, 2), received)
    }

    @Test
    fun serializedWriteQueue_preservesFifoOrder_handlesFailures_andTracksPendingState() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val events = mutableListOf<String>()
        var extraIdle = false

        val recoverableQueue = SerializedWriteQueue(
            scope = backgroundScope,
            context = dispatcher,
            onOpFailure = { err -> events += "err:${err.message}" },
            pollIdleStepLocked = { _ ->
                if (extraIdle) {
                    extraIdle = false
                    suspend { events += "idle-step" }
                } else {
                    null
                }
            },
            hasPendingExtraLocked = { extraIdle },
        )

        recoverableQueue.enqueue {
            events += "op1"
            assertTrue(recoverableQueue.hasPending())
            assertTrue(recoverableQueue.hasQueued())
        }
        recoverableQueue.enqueue {
            extraIdle = true
            throw IllegalArgumentException("boom")
        }
        recoverableQueue.enqueue {
            events += "op3"
            assertTrue(recoverableQueue.hasPending())
            assertFalse(recoverableQueue.hasQueued())
        }

        assertTrue(recoverableQueue.hasPending())
        assertTrue(recoverableQueue.hasQueued())

        recoverableQueue.awaitIdle()
        assertEquals(listOf("op1", "err:boom", "op3", "idle-step"), events)
        assertFalse(recoverableQueue.hasPending())
        assertFalse(recoverableQueue.hasQueued())

        val awaitOk = recoverableQueue.enqueueAndAwait { "done" }
        assertEquals("done", awaitOk.getOrNull())
    }

    @Test
    fun serializedWriteQueue_unhandledErrorClearsQueue_andCancelAndClearStopsPendingWork() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var clearedCount = 0
        val fatalQueue = SerializedWriteQueue(
            scope = backgroundScope,
            context = dispatcher,
            onOpFailure = null,
            onClearLocked = { clearedCount += 1 },
        )

        fatalQueue.enqueue { clearedCount += 10 }
        fatalQueue.enqueue { clearedCount += 20 }
        assertTrue(fatalQueue.hasPending())
        fatalQueue.cancelAndClear()
        assertFalse(fatalQueue.hasPending())
        assertEquals(1, clearedCount)

        var skippedExecuted = false
        val childErrors = mutableListOf<Throwable>()
        val childScope = CoroutineScope(
            SupervisorJob() + dispatcher + CoroutineExceptionHandler { _, throwable ->
                childErrors += throwable
            },
        )
        try {
            val childQueue = SerializedWriteQueue(
                scope = childScope,
                context = dispatcher,
                onOpFailure = null,
                onClearLocked = { clearedCount += 1 },
            )
            childQueue.enqueue { throw IllegalStateException("unhandled") }
            childQueue.enqueue { skippedExecuted = true }
            advanceUntilIdle()
            assertFalse(childQueue.hasPending())
        } finally {
            childScope.cancel()
        }

        assertFalse(skippedExecuted)
        assertEquals(1, childErrors.size)
        assertEquals(2, clearedCount)
    }
}
