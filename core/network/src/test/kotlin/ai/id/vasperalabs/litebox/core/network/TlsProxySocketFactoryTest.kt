package ai.id.vasperalabs.litebox.core.network

import ai.id.vasperalabs.litebox.core.model.ProxyScheme
import ai.id.vasperalabs.litebox.core.model.SandboxProxyConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.BufferedReader
import java.io.File
import java.io.InputStreamReader
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.security.KeyStore
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLServerSocket
import javax.net.ssl.SSLSocket
import javax.net.ssl.TrustManagerFactory

class TlsProxySocketFactoryTest {
    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    @Test
    fun createSocketDirect_underHttpsProxy_upgradesToTlsAndVerifiesHostname() {
        val tlsEnv = createTestTlsEnvironment()
        val serverSocket = tlsEnv.serverSocketFactory.createServerSocket(
            0,
            1,
            InetAddress.getByName("127.0.0.1"),
        ) as SSLServerSocket
        serverSocket.soTimeout = 5_000

        val executor = Executors.newSingleThreadExecutor()
        val serverFuture = executor.submit<String> {
            serverSocket.use { server ->
                server.accept().use { client ->
                    val line = BufferedReader(InputStreamReader(client.getInputStream())).readLine()
                    client.getOutputStream().write("PONG\n".toByteArray(Charsets.UTF_8))
                    client.getOutputStream().flush()
                    line ?: ""
                }
            }
        }

        try {
            val port = serverSocket.localPort
            val factory = TlsProxySocketFactory(
                activeProxyProvider = {
                    SandboxProxyConfig(ProxyScheme.HTTPS, "127.0.0.1", port)
                },
                tlsSocketFactory = tlsEnv.clientSocketFactory,
                hostnameVerifier = HostnameVerifier { hostname, _ -> hostname == "127.0.0.1" },
            )

            factory.createSocket("127.0.0.1", port).use { socket ->
                assertTrue("Expected TLS socket after upgrade", socket is SSLSocket)
                socket.soTimeout = 5_000
                socket.getOutputStream().write("PING\n".toByteArray(Charsets.UTF_8))
                socket.getOutputStream().flush()
                val reply = BufferedReader(InputStreamReader(socket.getInputStream())).readLine()
                assertEquals("PONG", reply)
            }

            assertEquals("PING", serverFuture.get(5, TimeUnit.SECONDS))
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun createSocketZeroArg_withOkHttpClientOverHttpsProxy_routesAndVerifiesTls() {
        val tlsEnv = createTestTlsEnvironment()
        val serverSocket = tlsEnv.serverSocketFactory.createServerSocket(
            0,
            2,
            InetAddress.getByName("127.0.0.1"),
        ) as SSLServerSocket
        serverSocket.soTimeout = 5_000

        val executor = Executors.newSingleThreadExecutor()
        val serverFuture = executor.submit<String> {
            serverSocket.use { server ->
                server.accept().use { client ->
                    val reader = BufferedReader(InputStreamReader(client.getInputStream()))
                    val requestLine = reader.readLine() ?: ""
                    while (true) {
                        val header = reader.readLine() ?: break
                        if (header.isEmpty()) break
                    }
                    val body = "proxied-ok"
                    val response = buildString {
                        append("HTTP/1.1 200 OK\r\n")
                        append("Content-Length: ${body.length}\r\n")
                        append("Connection: close\r\n\r\n")
                        append(body)
                    }
                    client.getOutputStream().write(response.toByteArray(Charsets.UTF_8))
                    client.getOutputStream().flush()
                    requestLine
                }
            }
        }

        try {
            val port = serverSocket.localPort
            val config = SandboxProxyConfig(ProxyScheme.HTTPS, "127.0.0.1", port)
            val selector = DynamicSandboxProxySelector(config)
            val socketFactory = TlsProxySocketFactory(
                activeProxyProvider = selector::currentConfig,
                tlsSocketFactory = tlsEnv.clientSocketFactory,
                hostnameVerifier = HostnameVerifier { hostname, _ -> hostname == "127.0.0.1" },
            )
            val client = NetworkClientProvider.createClient(
                proxySelector = selector,
                socketFactory = socketFactory,
            )

            val request = okhttp3.Request.Builder()
                .url("http://example.invalid/hello")
                .build()
            client.newCall(request).execute().use { response ->
                assertEquals(200, response.code)
                assertEquals("proxied-ok", response.body.string())
            }

            val observedRequestLine = serverFuture.get(5, TimeUnit.SECONDS)
            assertTrue(
                "Expected proxied HTTP GET request line, got: $observedRequestLine",
                observedRequestLine.startsWith("GET http://example.invalid/hello HTTP/1.1"),
            )
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun createSocket_leavesHttpSocks5AndNonProxyDestinationsUntouched() {
        val plainServer = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        plainServer.soTimeout = 5_000
        val executor = Executors.newSingleThreadExecutor()
        val serverFuture = executor.submit<Int> {
            var count = 0
            plainServer.use { server ->
                repeat(4) {
                    server.accept().use { client ->
                        val line = BufferedReader(InputStreamReader(client.getInputStream())).readLine()
                        if (line == "PLAIN") count++
                        client.getOutputStream().write("OK\n".toByteArray(Charsets.UTF_8))
                        client.getOutputStream().flush()
                    }
                }
            }
            count
        }

        try {
            val port = plainServer.localPort
            val scenarios = listOf<SandboxProxyConfig?>(
                null,
                SandboxProxyConfig(ProxyScheme.HTTP, "127.0.0.1", port),
                SandboxProxyConfig(ProxyScheme.SOCKS5, "127.0.0.1", port),
                SandboxProxyConfig(ProxyScheme.HTTPS, "127.0.0.1", port + 1), // different port -> direct
            )

            for ((idx, cfg) in scenarios.withIndex()) {
                val factory = TlsProxySocketFactory(activeProxyProvider = { cfg })
                val socket = if (idx % 2 == 0) {
                    factory.createSocket("127.0.0.1", port)
                } else {
                    factory.createSocket().apply {
                        soTimeout = 5_000
                        connect(InetSocketAddress("127.0.0.1", port), 5_000)
                    }
                }
                socket.use { s ->
                    assertFalse("Expected plain socket for config=$cfg", s is SSLSocket)
                    s.soTimeout = 5_000
                    s.getOutputStream().write("PLAIN\n".toByteArray(Charsets.UTF_8))
                    s.getOutputStream().flush()
                    assertEquals("OK", BufferedReader(InputStreamReader(s.getInputStream())).readLine())
                }
            }

            assertEquals(4, serverFuture.get(5, TimeUnit.SECONDS))
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun createSocket_whenHostnameVerificationFails_throwsSslPeerUnverifiedException() {
        val tlsEnv = createTestTlsEnvironment()
        val serverSocket = tlsEnv.serverSocketFactory.createServerSocket(
            0,
            2,
            InetAddress.getByName("127.0.0.1"),
        ) as SSLServerSocket
        serverSocket.soTimeout = 5_000

        val executor = Executors.newSingleThreadExecutor()
        executor.submit {
            serverSocket.use { server ->
                repeat(2) {
                    try {
                        server.accept().use { client ->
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

        try {
            val port = serverSocket.localPort
            val factory = TlsProxySocketFactory(
                activeProxyProvider = {
                    SandboxProxyConfig(ProxyScheme.HTTPS, "127.0.0.1", port)
                },
                tlsSocketFactory = tlsEnv.clientSocketFactory,
                hostnameVerifier = HostnameVerifier { _, _ -> false },
            )

            // Direct createSocket(host, port)
            try {
                factory.createSocket("127.0.0.1", port).close()
                fail("Expected SSLPeerUnverifiedException")
            } catch (_: SSLPeerUnverifiedException) {
                // Expected
            }

            // 0-arg createSocket() + connect(...)
            val zeroArgSocket = factory.createSocket()
            try {
                zeroArgSocket.soTimeout = 5_000
                zeroArgSocket.connect(InetSocketAddress("127.0.0.1", port), 5_000)
                fail("Expected SSLPeerUnverifiedException")
            } catch (_: SSLPeerUnverifiedException) {
                assertTrue(zeroArgSocket.isClosed)
            } finally {
                zeroArgSocket.close()
            }
        } finally {
            executor.shutdownNow()
        }
    }

    private data class TestTlsEnvironment(
        val serverSocketFactory: javax.net.ssl.SSLServerSocketFactory,
        val clientSocketFactory: javax.net.ssl.SSLSocketFactory,
    )

    private fun createTestTlsEnvironment(): TestTlsEnvironment {
        val keystoreFile = File(tempFolder.newFolder("tls"), "proxy.p12")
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
