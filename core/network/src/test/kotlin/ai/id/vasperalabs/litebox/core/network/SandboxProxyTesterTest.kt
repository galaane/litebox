package ai.id.vasperalabs.litebox.core.network

import ai.id.vasperalabs.litebox.core.model.ProxyScheme
import ai.id.vasperalabs.litebox.core.model.SandboxProxyConfig
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.security.KeyStore
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory

class SandboxProxyTesterTest {
    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    @Test
    fun testConnection_invalidConfig_returnsInvalidConfig() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val invalidConfigs = listOf(
            SandboxProxyConfig(ProxyScheme.HTTP, "", 8080),
            SandboxProxyConfig(ProxyScheme.HTTP, "user:pass@proxy.local", 8080),
            SandboxProxyConfig(ProxyScheme.HTTP, "proxy.local:8080", 8080),
            SandboxProxyConfig(ProxyScheme.HTTP, "127.0.0.1", 0),
            SandboxProxyConfig(ProxyScheme.HTTP, "127.0.0.1", 65_536),
            SandboxProxyConfig(
                ProxyScheme.HTTP,
                "127.0.0.1",
                8080,
                bypassRules = (1..33).map { "host$it.local" },
            ),
        )
        for (cfg in invalidConfigs) {
            val result = SandboxProxyTester.testConnection(cfg, timeoutMs = 1_000L, ioDispatcher = dispatcher)
            assertTrue("Expected InvalidConfig for $cfg, got $result", result is ProxyTestResult.InvalidConfig)
        }

        val badTimeout = SandboxProxyTester.testConnection(
            SandboxProxyConfig(ProxyScheme.HTTP, "127.0.0.1", 8080),
            timeoutMs = 0L,
            ioDispatcher = dispatcher,
        )
        assertTrue(badTimeout is ProxyTestResult.InvalidConfig)
    }

    @Test
    fun testConnection_httpReachableAndClosedPortUnreachable() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val port = server.localPort
        val executor = Executors.newSingleThreadExecutor()
        val serverFuture = executor.submit {
            server.use { s ->
                s.accept().close()
            }
        }

        try {
            val reachable = SandboxProxyTester.testConnection(
                SandboxProxyConfig(ProxyScheme.HTTP, "127.0.0.1", port),
                timeoutMs = 2_000L,
                ioDispatcher = dispatcher,
            )
            assertTrue("Expected Reachable, got $reachable", reachable is ProxyTestResult.Reachable)
            assertTrue((reachable as ProxyTestResult.Reachable).latencyMs >= 0L)
            serverFuture.get(2, TimeUnit.SECONDS)
        } finally {
            try {
                server.close()
            } catch (_: Throwable) {
            }
            executor.shutdownNow()
            executor.awaitTermination(2, TimeUnit.SECONDS)
        }

        // Now port is closed -> Unreachable
        val unreachable = SandboxProxyTester.testConnection(
            SandboxProxyConfig(ProxyScheme.HTTP, "127.0.0.1", port),
            timeoutMs = 1_000L,
            ioDispatcher = dispatcher,
        )
        assertTrue("Expected Unreachable for closed port, got $unreachable", unreachable is ProxyTestResult.Unreachable)
    }

    @Test
    fun testConnection_socks5AuthRequiredMethods_returnUnreachable() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val server = ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"))
        val port = server.localPort
        val executor = Executors.newSingleThreadExecutor()
        val serverFuture = executor.submit {
            server.use { s ->
                // 1. Username/password auth required (0x05, 0x02)
                s.accept().use { client ->
                    client.getInputStream().read(ByteArray(3))
                    client.getOutputStream().write(byteArrayOf(0x05, 0x02))
                    client.getOutputStream().flush()
                }
                // 2. GSSAPI auth required (0x05, 0x01)
                s.accept().use { client ->
                    client.getInputStream().read(ByteArray(3))
                    client.getOutputStream().write(byteArrayOf(0x05, 0x01))
                    client.getOutputStream().flush()
                }
            }
        }

        try {
            val cfg = SandboxProxyConfig(ProxyScheme.SOCKS5, "127.0.0.1", port)

            val userPass = SandboxProxyTester.testConnection(cfg, timeoutMs = 2_000L, ioDispatcher = dispatcher)
            assertTrue("Expected Unreachable for 0x02 auth method, got $userPass", userPass is ProxyTestResult.Unreachable)

            val gssapi = SandboxProxyTester.testConnection(cfg, timeoutMs = 2_000L, ioDispatcher = dispatcher)
            assertTrue("Expected Unreachable for 0x01 auth method, got $gssapi", gssapi is ProxyTestResult.Unreachable)

            serverFuture.get(2, TimeUnit.SECONDS)
        } finally {
            try {
                server.close()
            } catch (_: Throwable) {
            }
            executor.shutdownNow()
            executor.awaitTermination(2, TimeUnit.SECONDS)
        }
    }

    @Test
    fun testConnection_socks5ValidGreetingAndRejectsGarbageOrAuthRejected() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val server = ServerSocket(0, 3, InetAddress.getByName("127.0.0.1"))
        val port = server.localPort
        var receivedGreeting: ByteArray? = null
        val executor = Executors.newSingleThreadExecutor()
        executor.submit {
            server.use { s ->
                // 1. Valid SOCKS5 greeting reply
                s.accept().use { client ->
                    val buf = ByteArray(3)
                    val read = client.getInputStream().read(buf)
                    if (read == 3) receivedGreeting = buf
                    client.getOutputStream().write(byteArrayOf(0x05, 0x00))
                    client.getOutputStream().flush()
                }
                // 2. Garbage HTTP banner instead of SOCKS5
                s.accept().use { client ->
                    client.getInputStream().read(ByteArray(3))
                    client.getOutputStream().write("HTTP/1.1 200 OK\r\n\r\n".toByteArray())
                    client.getOutputStream().flush()
                }
                // 3. SOCKS5 no acceptable methods (0x05, 0xFF)
                s.accept().use { client ->
                    client.getInputStream().read(ByteArray(3))
                    client.getOutputStream().write(byteArrayOf(0x05, 0xFF.toByte()))
                    client.getOutputStream().flush()
                }
            }
        }

        try {
            val cfg = SandboxProxyConfig(ProxyScheme.SOCKS5, "127.0.0.1", port)

            val ok = SandboxProxyTester.testConnection(cfg, timeoutMs = 2_000L, ioDispatcher = dispatcher)
            assertTrue("Expected Reachable, got $ok", ok is ProxyTestResult.Reachable)
            assertArrayEquals(byteArrayOf(0x05, 0x01, 0x00), receivedGreeting)

            val garbage = SandboxProxyTester.testConnection(cfg, timeoutMs = 2_000L, ioDispatcher = dispatcher)
            assertTrue("Expected Unreachable for garbage, got $garbage", garbage is ProxyTestResult.Unreachable)

            val rejected = SandboxProxyTester.testConnection(cfg, timeoutMs = 2_000L, ioDispatcher = dispatcher)
            assertTrue("Expected Unreachable for 0xFF auth method, got $rejected", rejected is ProxyTestResult.Unreachable)
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun testConnection_httpsTlsHandshakeSuccessAndHostnameOrPlaintextFailure() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val tlsEnv = createTestTlsEnvironment()
        val tlsServer = tlsEnv.serverSocketFactory.createServerSocket(
            0,
            2,
            InetAddress.getByName("127.0.0.1"),
        ) as SSLServerSocket
        val tlsPort = tlsServer.localPort
        val executor = Executors.newFixedThreadPool(2)

        executor.submit {
            tlsServer.use { s ->
                repeat(2) {
                    try {
                        s.accept().use { client ->
                            try {
                                (client as SSLSocket).startHandshake()
                            } catch (_: Throwable) {
                            }
                        }
                    } catch (_: Throwable) {
                    }
                }
            }
        }

        val plainServer = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val plainPort = plainServer.localPort
        executor.submit {
            plainServer.use { s ->
                s.accept().use { client ->
                    client.getOutputStream().write("HTTP/1.1 400 Bad Request\r\n\r\n".toByteArray())
                    client.getOutputStream().flush()
                }
            }
        }

        try {
            val validResult = SandboxProxyTester.testConnectionInternal(
                config = SandboxProxyConfig(ProxyScheme.HTTPS, "127.0.0.1", tlsPort),
                timeoutMs = 2_000L,
                ioDispatcher = dispatcher,
                tlsSocketFactory = tlsEnv.clientSocketFactory,
                hostnameVerifier = HostnameVerifier { hostname, _ -> hostname == "127.0.0.1" },
            )
            assertTrue("Expected Reachable for valid HTTPS proxy, got $validResult", validResult is ProxyTestResult.Reachable)

            val badHostnameResult = SandboxProxyTester.testConnectionInternal(
                config = SandboxProxyConfig(ProxyScheme.HTTPS, "127.0.0.1", tlsPort),
                timeoutMs = 2_000L,
                ioDispatcher = dispatcher,
                tlsSocketFactory = tlsEnv.clientSocketFactory,
                hostnameVerifier = HostnameVerifier { _, _ -> false },
            )
            assertTrue("Expected Unreachable when hostname fails, got $badHostnameResult", badHostnameResult is ProxyTestResult.Unreachable)

            val plaintextMismatch = SandboxProxyTester.testConnectionInternal(
                config = SandboxProxyConfig(ProxyScheme.HTTPS, "127.0.0.1", plainPort),
                timeoutMs = 2_000L,
                ioDispatcher = dispatcher,
                tlsSocketFactory = tlsEnv.clientSocketFactory,
                hostnameVerifier = HostnameVerifier { hostname, _ -> hostname == "127.0.0.1" },
            )
            assertTrue("Expected Unreachable when HTTPS connects to plaintext port, got $plaintextMismatch", plaintextMismatch is ProxyTestResult.Unreachable)
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun testConnection_socks5StalledServer_timesOutCleanlyAsUnreachable() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val server = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        val port = server.localPort
        val executor = Executors.newSingleThreadExecutor()
        executor.submit {
            try {
                server.use { s ->
                    s.accept().use { client ->
                        client.getInputStream().read(ByteArray(3))
                        Thread.sleep(1_500L)
                    }
                }
            } catch (_: Throwable) {
            }
        }

        try {
            val result = SandboxProxyTester.testConnection(
                config = SandboxProxyConfig(ProxyScheme.SOCKS5, "127.0.0.1", port),
                timeoutMs = 150L,
                ioDispatcher = dispatcher,
            )
            assertTrue("Expected Unreachable on timeout, got $result", result is ProxyTestResult.Unreachable)
        } finally {
            executor.shutdownNow()
            try {
                server.close()
            } catch (_: Throwable) {
            }
        }
    }

    private data class TestTlsEnvironment(
        val serverSocketFactory: javax.net.ssl.SSLServerSocketFactory,
        val clientSocketFactory: javax.net.ssl.SSLSocketFactory,
    )

    private fun createTestTlsEnvironment(): TestTlsEnvironment {
        val keystoreFile = File(tempFolder.newFolder("tls"), "probe.p12")
        val password = "changeit".toCharArray()
        val keytool = File(System.getProperty("java.home"), "bin/keytool")
            .takeIf { it.exists() }?.absolutePath ?: "keytool"
        val process = ProcessBuilder(
            keytool,
            "-genkeypair",
            "-alias", "proxy",
            "-keyalg", "RSA",
            "-keysize", "2048",
            "-validity", "1",
            "-storetype", "PKCS12",
            "-keystore", keystoreFile.absolutePath,
            "-storepass", "changeit",
            "-keypass", "changeit",
            "-dname", "CN=localhost",
            "-ext", "SAN=IP:127.0.0.1,DNS:localhost",
        ).redirectErrorStream(true).start()
        val output = process.inputStream.bufferedReader().readText()
        val exitCode = process.waitFor()
        check(exitCode == 0) { "keytool failed ($exitCode): $output" }

        val keyStore = KeyStore.getInstance("PKCS12").apply {
            keystoreFile.inputStream().use { load(it, password) }
        }
        val kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
            init(keyStore, password)
        }
        val tmf = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply {
            init(keyStore)
        }
        val sslContext = SSLContext.getInstance("TLS").apply {
            init(kmf.keyManagers, tmf.trustManagers, null)
        }
        return TestTlsEnvironment(
            serverSocketFactory = sslContext.serverSocketFactory,
            clientSocketFactory = sslContext.socketFactory,
        )
    }
}
