package ai.id.vasperalabs.litebox.core.network

import ai.id.vasperalabs.litebox.core.model.ProxyScheme
import ai.id.vasperalabs.litebox.core.model.SandboxPolicyValidator
import ai.id.vasperalabs.litebox.core.model.SandboxProxyConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory
import kotlin.coroutines.coroutineContext

/** Result returned by [SandboxProxyTester.testConnection]. */
sealed interface ProxyTestResult {
    data class Reachable(val latencyMs: Long) : ProxyTestResult
    data class Unreachable(val reason: String) : ProxyTestResult
    data class InvalidConfig(val reason: String) : ProxyTestResult
}

/**
 * Bounded coroutine-based live reachability probe for [SandboxProxyConfig] endpoints.
 *
 * Performs validation via [SandboxPolicyValidator.validateProxy], measures TCP connect RTT,
 * and validates protocol framing for [ProxyScheme.SOCKS5] (`0x05 0x01 0x00` greeting) and
 * [ProxyScheme.HTTPS] (TLS handshake + hostname verification).
 */
object SandboxProxyTester {
    /** Probes [config] reachability within [timeoutMs] on [ioDispatcher]. */
    suspend fun testConnection(
        config: SandboxProxyConfig,
        timeoutMs: Long = 5_000L,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    ): ProxyTestResult = testConnectionInternal(
        config = config,
        timeoutMs = timeoutMs,
        ioDispatcher = ioDispatcher,
        tlsSocketFactory = SSLSocketFactory.getDefault() as SSLSocketFactory,
        hostnameVerifier = HttpsURLConnection.getDefaultHostnameVerifier(),
    )

    internal suspend fun testConnectionInternal(
        config: SandboxProxyConfig,
        timeoutMs: Long = 5_000L,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        tlsSocketFactory: SSLSocketFactory,
        hostnameVerifier: HostnameVerifier,
    ): ProxyTestResult {
        if (timeoutMs <= 0L) {
            return ProxyTestResult.InvalidConfig("Timeout must be positive: $timeoutMs ms")
        }
        val validated = SandboxPolicyValidator.validateProxy(config).getOrElse { error ->
            return ProxyTestResult.InvalidConfig(error.message ?: "Invalid proxy configuration")
        }

        return withContext(ioDispatcher) {
            coroutineContext.ensureActive()
            val startNs = System.nanoTime()
            val deadlineNs = startNs + timeoutMs * 1_000_000L

            try {
                val resolvedAddress = InetAddress.getByName(validated.host)
                val endpoint = InetSocketAddress(resolvedAddress, validated.port)

                Socket().use { tcpSocket ->
                    tcpSocket.soTimeout = remainingTimeoutMs(deadlineNs)
                    tcpSocket.connect(endpoint, remainingTimeoutMs(deadlineNs))
                    coroutineContext.ensureActive()

                    when (validated.scheme) {
                        ProxyScheme.HTTP -> Unit
                        ProxyScheme.SOCKS5 -> {
                            val output = tcpSocket.getOutputStream()
                            output.write(byteArrayOf(0x05, 0x01, 0x00))
                            output.flush()
                            tcpSocket.soTimeout = remainingTimeoutMs(deadlineNs)
                            val input = tcpSocket.getInputStream()
                            val version = input.read()
                            val authMethod = input.read()
                            if (version != 0x05 || authMethod != 0x00) {
                                return@withContext ProxyTestResult.Unreachable(
                                    "SOCKS5 handshake rejected (version=$version, method=$authMethod)",
                                )
                            }
                        }

                        ProxyScheme.HTTPS -> {
                            val tlsSocket = (tlsSocketFactory.createSocket(
                                tcpSocket,
                                validated.host,
                                validated.port,
                                true,
                            ) as? SSLSocket) ?: return@withContext ProxyTestResult.Unreachable(
                                "Failed to wrap proxy socket in TLS",
                            )
                            tlsSocket.use { tls ->
                                tls.soTimeout = remainingTimeoutMs(deadlineNs)
                                tls.startHandshake()
                                if (!hostnameVerifier.verify(validated.host, tls.session)) {
                                    return@withContext ProxyTestResult.Unreachable(
                                        "TLS hostname verification failed for ${validated.host}",
                                    )
                                }
                            }
                        }
                    }
                }

                val elapsedMs = ((System.nanoTime() - startNs) / 1_000_000L).coerceAtLeast(0L)
                ProxyTestResult.Reachable(latencyMs = elapsedMs)
            } catch (e: CancellationException) {
                throw e
            } catch (t: Throwable) {
                ProxyTestResult.Unreachable(t.message ?: t::class.java.simpleName)
            }
        }
    }

    private fun remainingTimeoutMs(deadlineNs: Long): Int {
        val remainingMs = (deadlineNs - System.nanoTime()) / 1_000_000L
        if (remainingMs <= 0L) {
            throw SocketTimeoutException("Proxy probe exceeded timeout")
        }
        return remainingMs.coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }
}
