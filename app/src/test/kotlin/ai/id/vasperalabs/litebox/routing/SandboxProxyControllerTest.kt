package ai.id.vasperalabs.litebox.routing

import ai.id.vasperalabs.litebox.core.model.ProxyScheme
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.model.SandboxProxyConfig
import ai.id.vasperalabs.litebox.core.network.DynamicSandboxProxySelector
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.Proxy
import java.net.URI

class SandboxProxyControllerTest {
    @Test
    fun applyPolicyProxy_inDefaultProcess_isIgnoredAndNeverBlocksOrMutatesSelector() = runTest {
        val adapter = FakeWebViewProxyAdapter(
            proxyOverrideSupported = false,
            reverseBypassSupported = false,
        )
        val selector = DynamicSandboxProxySelector()
        var evictedCount = 0
        val controller = SandboxProxyController(
            processSandbox = Sandbox.DEFAULT,
            dynamicProxySelector = selector,
            proxyAdapter = adapter,
            evictAllFn = { evictedCount++ },
        )

        val proxy = SandboxProxyConfig(
            scheme = ProxyScheme.HTTP,
            host = "127.0.0.1",
            port = 8080,
        )
        val outcome = controller.applyPolicyProxy(SandboxId.BuiltIn(Sandbox.DEFAULT), proxy)

        assertEquals(ProxyApplyOutcome.IgnoredInMainProcess, outcome)
        assertFalse(controller.isProxyBlocked())
        assertFalse(controller.isProxyActive())
        assertFalse(selector.isBlocked())
        assertNull(selector.currentConfig())
        assertEquals(0, adapter.setCallCount)
        assertEquals(0, adapter.clearCallCount)
        assertEquals(0, evictedCount)
    }

    @Test
    fun applyPolicyProxy_inIsolatedSandbox_setsOverrideWithReverseBypassUpdatesSelectorAndEvictsPool() = runTest {
        val adapter = FakeWebViewProxyAdapter(
            proxyOverrideSupported = true,
            reverseBypassSupported = true,
        )
        val selector = DynamicSandboxProxySelector()
        var evictedCount = 0
        val controller = SandboxProxyController(
            processSandbox = Sandbox.RED,
            dynamicProxySelector = selector,
            proxyAdapter = adapter,
            evictAllFn = { evictedCount++ },
        )

        val proxy = SandboxProxyConfig(
            scheme = ProxyScheme.SOCKS5,
            host = "127.0.0.1",
            port = 9050,
            bypassRules = listOf("localhost", "*.internal.example"),
            reverseBypass = true,
        )
        val outcome = controller.applyPolicyProxy(SandboxId.BuiltIn(Sandbox.RED), proxy)

        assertEquals(ProxyApplyOutcome.Applied, outcome)
        assertFalse(controller.isProxyBlocked())
        assertTrue(controller.isProxyActive())
        assertFalse(selector.isBlocked())
        assertEquals(1, adapter.setCallCount)
        assertEquals("socks5://127.0.0.1:9050", adapter.lastProxyUrl)
        assertEquals(listOf("localhost", "*.internal.example"), adapter.lastBypassRules)
        assertTrue(adapter.lastReverseBypass)
        assertEquals(proxy, selector.currentConfig())
        assertEquals(Proxy.Type.SOCKS, selector.select(URI("https://app.internal.example/")).single().type())
        assertEquals(Proxy.NO_PROXY, selector.select(URI("https://internal.example/")).single())
        assertEquals(Proxy.NO_PROXY, selector.select(URI("https://public.example/")).single())
        assertEquals(1, evictedCount)

        // Clearing resets selector, invokes clearProxyOverride, evicts pool, and remains unblocked.
        val clearOutcome = controller.applyPolicyProxy(SandboxId.BuiltIn(Sandbox.RED), null)
        assertEquals(ProxyApplyOutcome.Cleared, clearOutcome)
        assertFalse(controller.isProxyBlocked())
        assertFalse(controller.isProxyActive())
        assertFalse(selector.isBlocked())
        assertEquals(1, adapter.clearCallCount)
        assertNull(selector.currentConfig())
        assertEquals(2, evictedCount)
    }

    @Test
    fun applyPolicyProxy_reverseBypassUnsupported_failsClosedAndBlocksSelector() = runTest {
        val adapter = FakeWebViewProxyAdapter(
            proxyOverrideSupported = true,
            reverseBypassSupported = false,
        )
        val selector = DynamicSandboxProxySelector()
        var evictedCount = 0
        val controller = SandboxProxyController(
            processSandbox = Sandbox.INCOGNITO,
            dynamicProxySelector = selector,
            proxyAdapter = adapter,
            evictAllFn = { evictedCount++ },
        )

        val proxy = SandboxProxyConfig(
            scheme = ProxyScheme.HTTPS,
            host = "proxy.example.com",
            port = 8443,
            bypassRules = listOf("10.0.0.0/8"),
            reverseBypass = true,
        )
        val outcome = controller.applyPolicyProxy(SandboxId.BuiltIn(Sandbox.INCOGNITO), proxy)

        assertTrue(outcome is ProxyApplyOutcome.Failed)
        assertTrue(controller.isProxyBlocked())
        assertFalse(controller.isProxyActive())
        assertTrue(selector.isBlocked())
        assertNull(selector.currentConfig())
        assertEquals(0, adapter.setCallCount)
        assertEquals(1, evictedCount)
    }

    @Test
    fun applyPolicyProxy_reverseBypassFalseAndUnsupported_stillApplies() = runTest {
        val adapter = FakeWebViewProxyAdapter(
            proxyOverrideSupported = true,
            reverseBypassSupported = false,
        )
        val selector = DynamicSandboxProxySelector()
        val controller = SandboxProxyController(
            processSandbox = Sandbox.INCOGNITO,
            dynamicProxySelector = selector,
            proxyAdapter = adapter,
            evictAllFn = {},
        )

        val proxy = SandboxProxyConfig(
            scheme = ProxyScheme.HTTPS,
            host = "proxy.example.com",
            port = 8443,
            bypassRules = listOf("10.0.0.0/8"),
            reverseBypass = false,
        )
        val outcome = controller.applyPolicyProxy(SandboxId.BuiltIn(Sandbox.INCOGNITO), proxy)

        assertEquals(ProxyApplyOutcome.Applied, outcome)
        assertFalse(controller.isProxyBlocked())
        assertTrue(controller.isProxyActive())
        assertFalse(selector.isBlocked())
        assertEquals(1, adapter.setCallCount)
        assertFalse(adapter.lastReverseBypass)
        assertEquals("https://proxy.example.com:8443", adapter.lastProxyUrl)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun applyPolicyProxy_unsupportedCallbackErrorOrTimeout_failsClosed() = runTest {
        val proxy = SandboxProxyConfig(
            scheme = ProxyScheme.HTTP,
            host = "127.0.0.1",
            port = 8888,
        )

        // 1. PROXY_OVERRIDE unsupported -> fails closed.
        val unsupportedAdapter = FakeWebViewProxyAdapter(
            proxyOverrideSupported = false,
            reverseBypassSupported = false,
        )
        val unsupportedSelector = DynamicSandboxProxySelector(proxy)
        val unsupportedController = SandboxProxyController(
            processSandbox = Sandbox.BLUE,
            dynamicProxySelector = unsupportedSelector,
            proxyAdapter = unsupportedAdapter,
            evictAllFn = {},
        )
        val unsupportedOutcome = unsupportedController.applyPolicyProxy(SandboxId.BuiltIn(Sandbox.BLUE), proxy)
        assertTrue(unsupportedOutcome is ProxyApplyOutcome.Failed)
        assertTrue(unsupportedController.isProxyBlocked())
        assertFalse(unsupportedController.isProxyActive())
        assertTrue(unsupportedSelector.isBlocked())
        assertNull(unsupportedSelector.currentConfig())

        // 2. Callback throws -> fails closed.
        val throwingAdapter = FakeWebViewProxyAdapter(
            proxyOverrideSupported = true,
            reverseBypassSupported = true,
            throwOnSet = IllegalStateException("WebView proxy error"),
        )
        val throwingController = SandboxProxyController(
            processSandbox = Sandbox.BLUE,
            dynamicProxySelector = DynamicSandboxProxySelector(),
            proxyAdapter = throwingAdapter,
            evictAllFn = {},
        )
        val throwingOutcome = throwingController.applyPolicyProxy(SandboxId.BuiltIn(Sandbox.BLUE), proxy)
        assertTrue(throwingOutcome is ProxyApplyOutcome.Failed)
        assertTrue(throwingController.isProxyBlocked())

        // 3. Callback hangs past 2_000 ms barrier -> fails closed.
        val hangingAdapter = FakeWebViewProxyAdapter(
            proxyOverrideSupported = true,
            reverseBypassSupported = true,
            invokeSetCallback = false,
        )
        var evictedCount = 0
        val hangingController = SandboxProxyController(
            processSandbox = Sandbox.GREEN,
            dynamicProxySelector = DynamicSandboxProxySelector(proxy),
            proxyAdapter = hangingAdapter,
            evictAllFn = { evictedCount++ },
            barrierTimeoutMs = 2_000L,
        )
        val timeoutOutcome = hangingController.applyPolicyProxy(SandboxId.BuiltIn(Sandbox.GREEN), proxy)
        assertTrue(timeoutOutcome is ProxyApplyOutcome.Failed)
        assertTrue(hangingController.isProxyBlocked())
        assertNull(hangingController.currentProxyConfig())
        assertEquals(1, evictedCount)
    }

    private class FakeWebViewProxyAdapter(
        private val proxyOverrideSupported: Boolean,
        private val reverseBypassSupported: Boolean,
        private val throwOnSet: Throwable? = null,
        private val invokeSetCallback: Boolean = true,
    ) : WebViewProxyAdapter {
        var setCallCount: Int = 0
        var clearCallCount: Int = 0
        var lastProxyUrl: String? = null
        var lastBypassRules: List<String> = emptyList()
        var lastReverseBypass: Boolean = false

        override fun isProxyOverrideSupported(): Boolean = proxyOverrideSupported

        override fun isReverseBypassSupported(): Boolean = reverseBypassSupported

        override fun setProxyOverride(
            proxyUrl: String,
            bypassRules: List<String>,
            reverseBypass: Boolean,
            onApplied: () -> Unit,
        ) {
            setCallCount++
            lastProxyUrl = proxyUrl
            lastBypassRules = bypassRules
            lastReverseBypass = reverseBypass
            throwOnSet?.let { throw it }
            if (invokeSetCallback) {
                onApplied()
            }
        }

        override fun clearProxyOverride(onCleared: () -> Unit) {
            clearCallCount++
            onCleared()
        }
    }
}
