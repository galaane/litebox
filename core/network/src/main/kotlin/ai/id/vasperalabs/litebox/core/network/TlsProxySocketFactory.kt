package ai.id.vasperalabs.litebox.core.network

import ai.id.vasperalabs.litebox.core.model.ProxyScheme
import ai.id.vasperalabs.litebox.core.model.SandboxProxyConfig
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketAddress
import java.nio.channels.SocketChannel
import javax.net.SocketFactory
import javax.net.ssl.HostnameVerifier
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.SSLPeerUnverifiedException
import javax.net.ssl.SSLSocket
import javax.net.ssl.SSLSocketFactory

/**
 * [SocketFactory] enabling end-to-end `ProxyScheme.HTTPS` (TLS-to-proxy) connections in [okhttp3.OkHttpClient].
 *
 * Java's `Proxy(Proxy.Type.HTTP, ...)` issues plaintext TCP connections by default. When [activeProxyProvider]
 * returns an active [ProxyScheme.HTTPS] configuration and the caller connects directly to that proxy's
 * `(host, port)` (via either 0-arg `createSocket()` + `connect(...)` as used by OkHttp's `RealConnection`, or
 * direct `createSocket(host, port, ...)` overloads), this factory upgrades the underlying TCP socket to TLS,
 * runs the TLS handshake, and enforces [hostnameVerifier].
 *
 * Non-`HTTPS` proxies, `null` configs, and direct/bypassed destinations pass through untouched.
 */
class TlsProxySocketFactory(
    private val activeProxyProvider: () -> SandboxProxyConfig?,
    private val baseSocketFactory: SocketFactory = SocketFactory.getDefault(),
    private val tlsSocketFactory: SSLSocketFactory = SSLSocketFactory.getDefault() as SSLSocketFactory,
    private val hostnameVerifier: HostnameVerifier = HttpsURLConnection.getDefaultHostnameVerifier(),
) : SocketFactory() {

    override fun createSocket(): Socket = ProxyUpgradingSocket(baseSocketFactory.createSocket())

    override fun createSocket(host: String, port: Int): Socket {
        val tcpSocket = baseSocketFactory.createSocket(host, port)
        return maybeUpgradeConnectedSocket(tcpSocket, host, port)
    }

    override fun createSocket(host: String, port: Int, localHost: InetAddress, localPort: Int): Socket {
        val tcpSocket = baseSocketFactory.createSocket(host, port, localHost, localPort)
        return maybeUpgradeConnectedSocket(tcpSocket, host, port)
    }

    override fun createSocket(host: InetAddress, port: Int): Socket {
        val tcpSocket = baseSocketFactory.createSocket(host, port)
        return maybeUpgradeConnectedSocket(tcpSocket, InetSocketAddress(host, port).hostString, port)
    }

    override fun createSocket(
        address: InetAddress,
        port: Int,
        localAddress: InetAddress,
        localPort: Int,
    ): Socket {
        val tcpSocket = baseSocketFactory.createSocket(address, port, localAddress, localPort)
        return maybeUpgradeConnectedSocket(tcpSocket, InetSocketAddress(address, port).hostString, port)
    }

    private fun maybeUpgradeConnectedSocket(tcpSocket: Socket, host: String, port: Int): Socket {
        val active = activeProxyProvider() ?: return tcpSocket
        if (!isActiveHttpsProxyTarget(active, host, port)) {
            return tcpSocket
        }
        return upgradeToTls(tcpSocket, active.host, active.port)
    }

    private fun upgradeToTls(tcpSocket: Socket, rawProxyHost: String, proxyPort: Int): SSLSocket {
        val proxyHost = DynamicSandboxProxySelector.normalizeUriHost(rawProxyHost)
        var sslSocket: SSLSocket? = null
        try {
            val upgraded = tlsSocketFactory.createSocket(tcpSocket, proxyHost, proxyPort, true) as? SSLSocket
                ?: throw SSLHandshakeException("tlsSocketFactory did not return an SSLSocket")
            sslSocket = upgraded
            upgraded.startHandshake()
            if (!hostnameVerifier.verify(proxyHost, upgraded.session)) {
                throw SSLPeerUnverifiedException("Hostname verification failed for HTTPS proxy: $proxyHost")
            }
            return upgraded
        } catch (t: Throwable) {
            try {
                sslSocket?.close()
            } catch (_: Throwable) {
            }
            try {
                tcpSocket.close()
            } catch (_: Throwable) {
            }
            throw t
        }
    }

    private fun isActiveHttpsProxyTarget(
        active: SandboxProxyConfig,
        targetHost: String,
        targetPort: Int,
    ): Boolean {
        if (active.scheme != ProxyScheme.HTTPS || active.port != targetPort) return false
        val normalizedProxyHost = DynamicSandboxProxySelector.normalizeUriHost(active.host)
        val normalizedTargetHost = DynamicSandboxProxySelector.normalizeUriHost(targetHost)
        if (normalizedProxyHost == normalizedTargetHost) return true

        val proxyIpv4 = DynamicSandboxProxySelector.parseIpv4(normalizedProxyHost)
        val targetIpv4 = DynamicSandboxProxySelector.parseIpv4(normalizedTargetHost)
        if (proxyIpv4 != null && targetIpv4 != null) {
            return proxyIpv4 == targetIpv4
        }

        val proxyIpv6 = DynamicSandboxProxySelector.parseIpv6Bytes(normalizedProxyHost)
        val targetIpv6 = DynamicSandboxProxySelector.parseIpv6Bytes(normalizedTargetHost)
        if (proxyIpv6 != null && targetIpv6 != null) {
            return proxyIpv6.contentEquals(targetIpv6)
        }
        return false
    }

    /**
     * Unconnected [Socket] wrapper supporting OkHttp's `createSocket()` -> `setSoTimeout()` -> `connect()` flow,
     * transparently swapping its internal delegate to an [SSLSocket] when connecting to an active HTTPS proxy.
     */
    private inner class ProxyUpgradingSocket(
        initialSocket: Socket,
    ) : Socket() {
        @Volatile
        private var delegate: Socket = initialSocket

        override fun connect(endpoint: SocketAddress) {
            connect(endpoint, 0)
        }

        override fun connect(endpoint: SocketAddress, timeout: Int) {
            val current = delegate
            current.connect(endpoint, timeout)
            val inetEndpoint = endpoint as? InetSocketAddress ?: return
            val active = activeProxyProvider() ?: return
            if (isActiveHttpsProxyTarget(active, inetEndpoint.hostString, inetEndpoint.port)) {
                delegate = upgradeToTls(current, active.host, active.port)
            }
        }

        override fun bind(bindpoint: SocketAddress?) = delegate.bind(bindpoint)
        override fun close() = delegate.close()
        override fun getChannel(): SocketChannel? = delegate.channel
        override fun getInetAddress(): InetAddress? = delegate.inetAddress
        override fun getInputStream(): InputStream = delegate.getInputStream()
        override fun getKeepAlive(): Boolean = delegate.keepAlive
        override fun setKeepAlive(on: Boolean) {
            delegate.keepAlive = on
        }

        override fun getLocalAddress(): InetAddress = delegate.localAddress
        override fun getLocalPort(): Int = delegate.localPort
        override fun getLocalSocketAddress(): SocketAddress? = delegate.localSocketAddress
        override fun getOOBInline(): Boolean = delegate.oobInline
        override fun setOOBInline(on: Boolean) {
            delegate.oobInline = on
        }

        override fun getOutputStream(): OutputStream = delegate.getOutputStream()
        override fun getPort(): Int = delegate.port
        override fun getReceiveBufferSize(): Int = delegate.receiveBufferSize
        override fun setReceiveBufferSize(size: Int) {
            delegate.receiveBufferSize = size
        }

        override fun getRemoteSocketAddress(): SocketAddress? = delegate.remoteSocketAddress
        override fun getReuseAddress(): Boolean = delegate.reuseAddress
        override fun setReuseAddress(on: Boolean) {
            delegate.reuseAddress = on
        }

        override fun getSendBufferSize(): Int = delegate.sendBufferSize
        override fun setSendBufferSize(size: Int) {
            delegate.sendBufferSize = size
        }

        override fun getSoLinger(): Int = delegate.soLinger
        override fun setSoLinger(on: Boolean, linger: Int) = delegate.setSoLinger(on, linger)
        override fun getSoTimeout(): Int = delegate.soTimeout
        override fun setSoTimeout(timeout: Int) {
            delegate.soTimeout = timeout
        }

        override fun getTcpNoDelay(): Boolean = delegate.tcpNoDelay
        override fun setTcpNoDelay(on: Boolean) {
            delegate.tcpNoDelay = on
        }

        override fun getTrafficClass(): Int = delegate.trafficClass
        override fun setTrafficClass(tc: Int) {
            delegate.trafficClass = tc
        }

        override fun isBound(): Boolean = delegate.isBound
        override fun isClosed(): Boolean = delegate.isClosed
        override fun isConnected(): Boolean = delegate.isConnected
        override fun isInputShutdown(): Boolean = delegate.isInputShutdown
        override fun isOutputShutdown(): Boolean = delegate.isOutputShutdown
        override fun sendUrgentData(data: Int) = delegate.sendUrgentData(data)
        override fun setPerformancePreferences(connectionTime: Int, latency: Int, bandwidth: Int) =
            delegate.setPerformancePreferences(connectionTime, latency, bandwidth)

        override fun shutdownInput() = delegate.shutdownInput()
        override fun shutdownOutput() = delegate.shutdownOutput()
        override fun toString(): String = "ProxyUpgradingSocket(${delegate})"
    }
}
