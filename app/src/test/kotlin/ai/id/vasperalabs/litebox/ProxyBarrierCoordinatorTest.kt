package ai.id.vasperalabs.litebox

import ai.id.vasperalabs.litebox.browser.ProxyBarrierCoordinator
import ai.id.vasperalabs.litebox.core.model.ProxyScheme
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.model.SandboxProxyConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ProxyBarrierCoordinatorTest {
    private val sandboxBlue = SandboxId.BuiltIn(Sandbox.BLUE)
    private val httpProxy = SandboxProxyConfig(scheme = ProxyScheme.HTTP, host = "127.0.0.1", port = 8080)
    private val socksProxy = SandboxProxyConfig(scheme = ProxyScheme.SOCKS5, host = "127.0.0.1", port = 9050)

    @Test
    fun startInitial_isIdempotentAndSkipsDuplicateInitialApplies() = runTest {
        var applyCount = 0
        val coordinator = ProxyBarrierCoordinator(
            scope = this,
            applyFn = { _, _ -> applyCount++ },
        )

        coordinator.startInitial(sandboxBlue, httpProxy)
        coordinator.startInitial(sandboxBlue, httpProxy)
        advanceUntilIdle()

        assertEquals(1, applyCount)
        assertTrue(coordinator.hasCompletedInitialApply)
        assertEquals(httpProxy, coordinator.lastAppliedConfig)

        coordinator.startInitial(sandboxBlue, socksProxy)
        advanceUntilIdle()
        assertEquals(1, applyCount)
    }

    @Test
    fun scheduleLiveUpdate_isIgnoredBeforeInitialCompletesAndDeduplicatesEqualConfigs() = runTest {
        var applyCount = 0
        val coordinator = ProxyBarrierCoordinator(
            scope = this,
            applyFn = { _, _ -> applyCount++ },
        )

        coordinator.scheduleLiveUpdate(sandboxBlue, httpProxy)
        advanceUntilIdle()
        assertEquals(0, applyCount)

        coordinator.startInitial(sandboxBlue, httpProxy)
        advanceUntilIdle()
        assertEquals(1, applyCount)

        coordinator.scheduleLiveUpdate(sandboxBlue, httpProxy)
        advanceUntilIdle()
        assertEquals(1, applyCount)

        coordinator.scheduleLiveUpdate(sandboxBlue, socksProxy)
        coordinator.scheduleLiveUpdate(sandboxBlue, socksProxy)
        advanceUntilIdle()
        assertEquals(2, applyCount)
        assertEquals(socksProxy, coordinator.lastAppliedConfig)
    }

    @Test
    fun awaitBarrier_retriesFailClosedWhenInitialApplyFailed() = runTest {
        var attempt = 0
        val coordinator = ProxyBarrierCoordinator(
            scope = this,
            applyFn = { _, _ ->
                attempt++
                if (attempt == 1) {
                    error("transient proxy daemon startup failure")
                }
            },
        )

        coordinator.startInitial(sandboxBlue, httpProxy)
        advanceUntilIdle()
        assertFalse(coordinator.hasCompletedInitialApply)
        assertNull(coordinator.lastAppliedConfig)

        coordinator.awaitBarrier(sandboxBlue, httpProxy)
        assertEquals(2, attempt)
        assertTrue(coordinator.hasCompletedInitialApply)
        assertEquals(httpProxy, coordinator.lastAppliedConfig)
    }

    @Test
    fun awaitBarrier_suspendsUntilLiveUpdateFinishesAndThrowsWhenCancelled() = runTest {
        val gate = CompletableDeferred<Unit>()
        val coordinator = ProxyBarrierCoordinator(
            scope = this,
            applyFn = { _, proxy ->
                if (proxy == socksProxy) {
                    gate.await()
                }
            },
            initialCompleted = true,
        )

        coordinator.scheduleLiveUpdate(sandboxBlue, socksProxy)
        var finished = false
        val waiter = launch {
            coordinator.awaitBarrier(sandboxBlue, socksProxy)
            finished = true
        }
        testScheduler.runCurrent()
        assertFalse(finished)

        coordinator.cancel()
        advanceUntilIdle()
        assertTrue(waiter.isCancelled || !finished)
        assertNull(coordinator.lastAppliedConfig)

        try {
            coordinator.awaitBarrier(sandboxBlue, httpProxy)
            fail("Expected CancellationException after coordinator.cancel()")
        } catch (_: CancellationException) {
            // Expected cancellation barrier propagation.
        }
    }
}
