package ai.id.vasperalabs.litebox.core.network

import ai.id.vasperalabs.litebox.core.model.ProxyScheme
import ai.id.vasperalabs.litebox.core.model.SandboxProxyConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.SocketAddress
import java.net.URI

class DynamicSandboxProxySelectorTest {
    @Test
    fun select_whenConfigNull_returnsNoProxy() {
        val selector = DynamicSandboxProxySelector()
        assertNull(selector.currentConfig())
        assertEquals(listOf(Proxy.NO_PROXY), selector.select(URI("https://example.com/path")))
        assertEquals(listOf(Proxy.NO_PROXY), selector.select(URI("http://example.com/path")))
    }

    @Test
    fun select_routesHttpHttpsAndSocks5SchemesForHttpAndWsUris() {
        val selector = DynamicSandboxProxySelector(
            SandboxProxyConfig(scheme = ProxyScheme.HTTP, host = "127.0.0.1", port = 8080),
        )
        for (uri in listOf(
            URI("http://example.com/a"),
            URI("https://example.com/b"),
            URI("ws://example.com/ws"),
            URI("wss://example.com/wss"),
        )) {
            val proxies = selector.select(uri)
            assertEquals(1, proxies.size)
            assertEquals(Proxy.Type.HTTP, proxies.single().type())
            val addr = proxies.single().address() as InetSocketAddress
            assertEquals("127.0.0.1", addr.hostString)
            assertEquals(8080, addr.port)
        }

        selector.updateConfig(
            SandboxProxyConfig(scheme = ProxyScheme.HTTPS, host = "proxy.corp.local", port = 8443),
        )
        val httpsProxy = selector.select(URI("https://example.com")).single()
        assertEquals(Proxy.Type.HTTP, httpsProxy.type())
        val httpsAddr = httpsProxy.address() as InetSocketAddress
        assertEquals("proxy.corp.local", httpsAddr.hostString)
        assertEquals(8443, httpsAddr.port)

        selector.updateConfig(
            SandboxProxyConfig(scheme = ProxyScheme.SOCKS5, host = "::1", port = 9050),
        )
        val socksProxy = selector.select(URI("https://example.com")).single()
        assertEquals(Proxy.Type.SOCKS, socksProxy.type())
        val socksAddr = socksProxy.address() as InetSocketAddress
        assertEquals(9050, socksAddr.port)
    }

    @Test
    fun select_bypassesNonHttpSchemesAndNullUris() {
        val selector = DynamicSandboxProxySelector(
            SandboxProxyConfig(
                scheme = ProxyScheme.HTTP,
                host = "127.0.0.1",
                port = 8080,
                bypassRules = listOf("example.com"),
                reverseBypass = true,
            ),
        )

        assertEquals(listOf(Proxy.NO_PROXY), selector.select(null))
        assertEquals(listOf(Proxy.NO_PROXY), selector.select(URI("ftp://example.com/file")))
        assertEquals(listOf(Proxy.NO_PROXY), selector.select(URI("file:///data/local/tmp/a.html")))
        assertEquals(listOf(Proxy.NO_PROXY), selector.select(URI("mailto:user@example.com")))
        assertEquals(listOf(Proxy.NO_PROXY), selector.select(URI("data:text/plain,hello")))
    }

    @Test
    fun select_evaluatesLocalExactWildcardAndCidrBypassRules() {
        val selector = DynamicSandboxProxySelector(
            SandboxProxyConfig(
                scheme = ProxyScheme.HTTP,
                host = "127.0.0.1",
                port = 8888,
                bypassRules = listOf(
                    "<local>",
                    "exact.example.org",
                    "portonly.example.org:8443",
                    "*.corp.local",
                    "10.0.0.0/8",
                    "192.168.10.0/24",
                    "fc00::/7",
                ),
            ),
        )

        // <local>: single-label hosts and loopback IPs
        assertEquals(listOf(Proxy.NO_PROXY), selector.select(URI("http://localhost:3000/")))
        assertEquals(listOf(Proxy.NO_PROXY), selector.select(URI("http://intranet/dashboard")))
        assertEquals(listOf(Proxy.NO_PROXY), selector.select(URI("http://127.0.0.1:8080/health")))
        assertEquals(listOf(Proxy.NO_PROXY), selector.select(URI("http://[::1]:8080/health")))

        // Exact host & host:port
        assertEquals(listOf(Proxy.NO_PROXY), selector.select(URI("https://EXACT.example.org/test")))
        assertEquals(listOf(Proxy.NO_PROXY), selector.select(URI("https://portonly.example.org:8443/api")))
        assertEquals(Proxy.Type.HTTP, selector.select(URI("https://portonly.example.org/api")).single().type())

        // Wildcard *.corp.local
        assertEquals(listOf(Proxy.NO_PROXY), selector.select(URI("https://git.corp.local/repo")))
        assertEquals(listOf(Proxy.NO_PROXY), selector.select(URI("https://api.dev.CORP.local/v1")))
        assertEquals(Proxy.Type.HTTP, selector.select(URI("https://evilcorp.local/")).single().type())

        // IPv4 CIDR
        assertEquals(listOf(Proxy.NO_PROXY), selector.select(URI("http://10.0.0.1/")))
        assertEquals(listOf(Proxy.NO_PROXY), selector.select(URI("http://10.254.12.34:9000/")))
        assertEquals(listOf(Proxy.NO_PROXY), selector.select(URI("http://192.168.10.42/")))
        assertEquals(Proxy.Type.HTTP, selector.select(URI("http://192.168.11.42/")).single().type())
        assertEquals(Proxy.Type.HTTP, selector.select(URI("http://11.0.0.1/")).single().type())

        // IPv6 CIDR
        assertEquals(listOf(Proxy.NO_PROXY), selector.select(URI("http://[fd12:3456::1]:8080/")))
        assertEquals(Proxy.Type.HTTP, selector.select(URI("https://[2001:db8::1]/")).single().type())

        // Non-bypassed public domain routes through proxy
        assertEquals(Proxy.Type.HTTP, selector.select(URI("https://example.com/")).single().type())
    }

    @Test
    fun select_whenReverseBypassTrue_flipsBypassMatching() {
        val selector = DynamicSandboxProxySelector(
            SandboxProxyConfig(
                scheme = ProxyScheme.SOCKS5,
                host = "127.0.0.1",
                port = 9050,
                bypassRules = listOf("*.corp.local", "10.0.0.0/8"),
                reverseBypass = true,
            ),
        )

        // Matching rules use the proxy when reverseBypass = true
        assertEquals(Proxy.Type.SOCKS, selector.select(URI("https://git.corp.local/")).single().type())
        assertEquals(Proxy.Type.SOCKS, selector.select(URI("http://10.20.30.40/")).single().type())

        // Non-matching destinations bypass directly when reverseBypass = true
        assertEquals(listOf(Proxy.NO_PROXY), selector.select(URI("https://example.com/")))
        assertEquals(listOf(Proxy.NO_PROXY), selector.select(URI("http://192.168.1.1/")))

        // Empty bypass rules + reverseBypass = true -> everything bypasses
        selector.updateConfig(
            SandboxProxyConfig(
                scheme = ProxyScheme.HTTP,
                host = "127.0.0.1",
                port = 8080,
                bypassRules = emptyList(),
                reverseBypass = true,
            ),
        )
        assertEquals(listOf(Proxy.NO_PROXY), selector.select(URI("https://git.corp.local/")))
        assertEquals(listOf(Proxy.NO_PROXY), selector.select(URI("https://example.com/")))

        selector.updateConfig(null)
        assertNull(selector.currentConfig())
        assertEquals(listOf(Proxy.NO_PROXY), selector.select(URI("https://git.corp.local/")))
    }

    @Test
    fun connectFailed_invokesOptionalCallbackWithoutThrowing() {
        var recordedUri: URI? = null
        var recordedSa: SocketAddress? = null
        var recordedError: IOException? = null
        val selector = DynamicSandboxProxySelector(
            onConnectFailed = { uri, sa, ioe ->
                recordedUri = uri
                recordedSa = sa
                recordedError = ioe
            },
        )
        val uri = URI("https://example.com")
        val addr = InetSocketAddress.createUnresolved("127.0.0.1", 8080)
        val err = IOException("refused")

        selector.connectFailed(uri, addr, err)
        assertSame(uri, recordedUri)
        assertSame(addr, recordedSa)
        assertSame(err, recordedError)

        // Safe when callback is omitted and args are null
        DynamicSandboxProxySelector().connectFailed(null, null, null)
    }
}
