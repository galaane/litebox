package ai.id.vasperalabs.litebox.core.domain

import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SingleShotActionTest {
    @Test
    fun invokeOnce_executesUnderlyingActionExactlyOnceAndClaimsFirstWinner() {
        val calls = mutableListOf<String>()
        val action = SingleShotAction<String> { calls += it }

        assertFalse(action.isInvoked())
        assertTrue(action.invokeOnce("first"))
        assertTrue(action.isInvoked())
        assertFalse(action.invokeOnce("second"))
        assertEquals(listOf("first"), calls)
    }

    @Test
    fun invokeOnce_concurrentCallers_onlyOneExecutes() {
        val invocationCount = AtomicInteger(0)
        val action = SingleShotAction<Int> { invocationCount.incrementAndGet() }
        val pool = Executors.newFixedThreadPool(8)
        val startGate = CountDownLatch(1)
        val doneGate = CountDownLatch(8)
        val winners = AtomicInteger(0)

        try {
            repeat(8) { index ->
                pool.execute {
                    startGate.await()
                    if (action.invokeOnce(index)) {
                        winners.incrementAndGet()
                    }
                    doneGate.countDown()
                }
            }
            startGate.countDown()
            doneGate.await()
            assertEquals(1, winners.get())
            assertEquals(1, invocationCount.get())
            assertTrue(action.isInvoked())
        } finally {
            pool.shutdownNow()
        }
    }
}
