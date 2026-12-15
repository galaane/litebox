package ai.id.vasperalabs.litebox.core.network

import ai.id.vasperalabs.litebox.core.model.ProxyScheme
import ai.id.vasperalabs.litebox.core.model.SandboxPolicyValidator
import ai.id.vasperalabs.litebox.core.model.SandboxProxyConfig
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.ProxySelector
import java.net.SocketAddress
import java.net.URI
import java.util.Locale

/**
 * Thread-safe, dynamically updatable [ProxySelector] routing HTTP/HTTPS/WS/WSS traffic
 * according to the sandbox's active [SandboxProxyConfig].
 *
 * Non-HTTP(S) schemes and `null` configurations always resolve to [Proxy.NO_PROXY].
 * Bypass evaluation supports `<local>`, exact `host[:port]`, `*.suffix[:port]` wildcards,
 * IPv4/IPv6 CIDR ranges, and Chromium-compatible `reverseBypass` inversion.
 */
class DynamicSandboxProxySelector(
    initialConfig: SandboxProxyConfig? = null,
    private val onConnectFailed: ((uri: URI?, sa: SocketAddress?, ioe: IOException?) -> Unit)? = null,
) : ProxySelector() {

    private data class CompiledState(
        val config: SandboxProxyConfig,
        val proxy: Proxy,
        val matchers: List<BypassMatcher>,
    )

    @Volatile
    private var state: CompiledState? = compile(initialConfig)

    @Volatile
    private var blocked: Boolean = false

    /** Returns `true` when the sandbox proxy gate failed closed and HTTP(S) must be rejected. */
    fun isBlocked(): Boolean = blocked

    /** Atomically updates the fail-closed proxy block state observed by [OkHttpClient] interceptors. */
    fun setBlocked(blocked: Boolean) {
        this.blocked = blocked
    }

    /** Replaces the active proxy configuration atomically (`null` disables proxying). */
    fun updateConfig(config: SandboxProxyConfig?) {
        state = compile(config)
    }

    /** Returns the currently active validated [SandboxProxyConfig], or `null` when direct. */
    fun currentConfig(): SandboxProxyConfig? = state?.config

    override fun select(uri: URI?): List<Proxy> {
        val active = state ?: return DIRECT_PROXY_LIST
        if (uri == null) return DIRECT_PROXY_LIST

        val scheme = uri.scheme?.lowercase(Locale.ROOT) ?: return DIRECT_PROXY_LIST
        if (scheme !in PROXIABLE_SCHEMES) {
            return DIRECT_PROXY_LIST
        }

        val rawHost = uri.host ?: return DIRECT_PROXY_LIST
        val normalizedHost = normalizeUriHost(rawHost)
        if (normalizedHost.isEmpty()) {
            return DIRECT_PROXY_LIST
        }
        val effectivePort = if (uri.port > 0) uri.port else defaultPortForScheme(scheme)

        val matchesBypass = active.matchers.any { it.matches(normalizedHost, effectivePort) }
        val shouldBypass = if (active.config.reverseBypass) !matchesBypass else matchesBypass
        return if (shouldBypass) DIRECT_PROXY_LIST else listOf(active.proxy)
    }

    override fun connectFailed(uri: URI?, sa: SocketAddress?, ioe: IOException?) {
        onConnectFailed?.invoke(uri, sa, ioe)
    }

    private fun compile(rawConfig: SandboxProxyConfig?): CompiledState? {
        if (rawConfig == null) return null
        val validated = SandboxPolicyValidator.validateProxy(rawConfig).getOrNull() ?: return null
        val proxyType = when (validated.scheme) {
            ProxyScheme.HTTP, ProxyScheme.HTTPS -> Proxy.Type.HTTP
            ProxyScheme.SOCKS5 -> Proxy.Type.SOCKS
        }
        val proxyAddress = buildSocketAddress(validated.host, validated.port)
        val proxy = Proxy(proxyType, proxyAddress)
        val matchers = validated.bypassRules.mapNotNull(::parseBypassMatcher)
        return CompiledState(
            config = validated,
            proxy = proxy,
            matchers = matchers,
        )
    }

    private sealed interface BypassMatcher {
        fun matches(host: String, port: Int): Boolean

        data object Local : BypassMatcher {
            override fun matches(host: String, port: Int): Boolean {
                // Single-label hostnames (e.g. localhost, intranet) have no dot and no colon.
                if ('.' !in host && ':' !in host) return true
                val ipv4 = parseIpv4(host)
                if (ipv4 != null) {
                    return (ipv4 ushr 24) == 127L
                }
                val ipv6 = parseIpv6Bytes(host)
                if (ipv6 != null) {
                    return isIpv6Loopback(ipv6)
                }
                return false
            }
        }

        data class ExactHost(val host: String, val port: Int?) : BypassMatcher {
            override fun matches(host: String, port: Int): Boolean =
                (this.port == null || this.port == port) && host == this.host
        }

        data class ExactIpv6(val address: ByteArray, val port: Int?) : BypassMatcher {
            override fun matches(host: String, port: Int): Boolean {
                if (this.port != null && this.port != port) return false
                val target = parseIpv6Bytes(host) ?: return false
                return target.contentEquals(address)
            }
        }

        data class WildcardSuffix(val suffix: String, val port: Int?) : BypassMatcher {
            override fun matches(host: String, port: Int): Boolean {
                if (this.port != null && this.port != port) return false
                return host.endsWith(".$suffix")
            }
        }

        data class Ipv4Cidr(val network: Long, val mask: Long) : BypassMatcher {
            override fun matches(host: String, port: Int): Boolean {
                val target = parseIpv4(host) ?: return false
                return (target and mask) == (network and mask)
            }
        }

        data class Ipv6Cidr(val network: ByteArray, val prefixBits: Int) : BypassMatcher {
            override fun matches(host: String, port: Int): Boolean {
                val target = parseIpv6Bytes(host) ?: return false
                val fullBytes = prefixBits / 8
                for (i in 0 until fullBytes) {
                    if (target[i] != network[i]) return false
                }
                val remBits = prefixBits % 8
                if (remBits != 0) {
                    val mask = (0xFF shl (8 - remBits)) and 0xFF
                    if ((target[fullBytes].toInt() and mask) != (network[fullBytes].toInt() and mask)) {
                        return false
                    }
                }
                return true
            }
        }
    }

    private fun parseBypassMatcher(rawRule: String): BypassMatcher? {
        val rule = rawRule.trim()
        if (rule.isEmpty()) return null
        if (rule.equals("<local>", ignoreCase = true)) {
            return BypassMatcher.Local
        }

        if ('/' in rule) {
            val slashIdx = rule.indexOf('/')
            val addrPart = rule.substring(0, slashIdx)
            val prefixPart = rule.substring(slashIdx + 1)
            val prefixLen = prefixPart.toIntOrNull() ?: return null

            val ipv4 = parseIpv4(addrPart)
            if (ipv4 != null && prefixLen in 0..32) {
                val mask = if (prefixLen == 0) 0L else (-1L shl (32 - prefixLen)) and 0xFFFFFFFFL
                return BypassMatcher.Ipv4Cidr(network = ipv4 and mask, mask = mask)
            }

            val ipv6 = parseIpv6Bytes(addrPart)
            if (ipv6 != null && prefixLen in 0..128) {
                return BypassMatcher.Ipv6Cidr(network = ipv6, prefixBits = prefixLen)
            }
            return null
        }

        val (hostPart, port) = splitHostAndOptionalPort(rule) ?: return null
        val normalizedHost = normalizeUriHost(hostPart)
        if (normalizedHost.isEmpty()) return null

        if (normalizedHost.startsWith("*.")) {
            val suffix = normalizedHost.removePrefix("*.")
            if (suffix.isEmpty()) return null
            return BypassMatcher.WildcardSuffix(suffix = suffix, port = port)
        }
        if (normalizedHost.startsWith('.')) {
            val suffix = normalizedHost.removePrefix(".")
            if (suffix.isEmpty()) return null
            return BypassMatcher.WildcardSuffix(suffix = suffix, port = port)
        }

        val ipv6 = parseIpv6Bytes(normalizedHost)
        if (ipv6 != null) {
            return BypassMatcher.ExactIpv6(address = ipv6, port = port)
        }
        return BypassMatcher.ExactHost(host = normalizedHost, port = port)
    }

    private fun splitHostAndOptionalPort(rule: String): Pair<String, Int?>? {
        if (rule.startsWith('[')) {
            val closeIdx = rule.indexOf(']')
            if (closeIdx <= 1) return null
            val inner = rule.substring(1, closeIdx)
            val remainder = rule.substring(closeIdx + 1)
            if (remainder.isEmpty()) return inner to null
            if (!remainder.startsWith(':')) return null
            val port = remainder.substring(1).toIntOrNull()?.takeIf { it in 1..65_535 } ?: return null
            return inner to port
        }

        val firstColon = rule.indexOf(':')
        if (firstColon < 0) {
            return rule to null
        }
        val lastColon = rule.lastIndexOf(':')
        if (firstColon == lastColon) {
            val host = rule.substring(0, firstColon)
            val port = rule.substring(firstColon + 1).toIntOrNull()?.takeIf { it in 1..65_535 } ?: return null
            return host to port
        }
        // Multiple colons without brackets -> unbracketed IPv6 literal.
        return rule to null
    }

    private fun buildSocketAddress(normalizedHost: String, port: Int): InetSocketAddress {
        val ipv4 = parseIpv4(normalizedHost)
        if (ipv4 != null) {
            val bytes = byteArrayOf(
                ((ipv4 ushr 24) and 0xFF).toByte(),
                ((ipv4 ushr 16) and 0xFF).toByte(),
                ((ipv4 ushr 8) and 0xFF).toByte(),
                (ipv4 and 0xFF).toByte(),
            )
            return InetSocketAddress(InetAddress.getByAddress(normalizedHost, bytes), port)
        }
        val ipv6 = parseIpv6Bytes(normalizedHost)
        if (ipv6 != null) {
            return InetSocketAddress(InetAddress.getByAddress(normalizedHost, ipv6), port)
        }
        return InetSocketAddress.createUnresolved(normalizedHost, port)
    }

    internal companion object {
        private val DIRECT_PROXY_LIST: List<Proxy> = listOf(Proxy.NO_PROXY)
        private val PROXIABLE_SCHEMES: Set<String> = setOf("http", "https", "ws", "wss")

        private fun defaultPortForScheme(scheme: String): Int = when (scheme) {
            "https", "wss" -> 443
            else -> 80
        }

        internal fun normalizeUriHost(rawHost: String): String {
            val trimmed = rawHost.trim()
            val unbracketed = if (trimmed.startsWith('[') && trimmed.endsWith(']') && trimmed.length > 2) {
                trimmed.substring(1, trimmed.length - 1)
            } else {
                trimmed
            }
            return unbracketed.lowercase(Locale.ROOT).trimEnd('.')
        }

        internal fun parseIpv4(host: String): Long? {
            val parts = host.split('.')
            if (parts.size != 4) return null
            var result = 0L
            for (part in parts) {
                if (part.isEmpty() || part.length > 3) return null
                if (part.length > 1 && part.startsWith('0')) return null
                var value = 0
                for (ch in part) {
                    if (ch !in '0'..'9') return null
                    value = value * 10 + (ch - '0')
                }
                if (value > 255) return null
                result = (result shl 8) or value.toLong()
            }
            return result
        }

        internal fun parseIpv6Bytes(rawHost: String): ByteArray? {
            val host = if (rawHost.startsWith('[') && rawHost.endsWith(']') && rawHost.length > 2) {
                rawHost.substring(1, rawHost.length - 1)
            } else {
                rawHost
            }
            if (host.count { it == ':' } < 2) return null
            val doubleColonCount = host.windowed(2).count { it == "::" }
            if (doubleColonCount > 1 || ":::" in host) return null

            val halves = host.split("::", limit = 2)
            val leftParts = if (halves[0].isEmpty()) emptyList() else halves[0].split(':')
            val rightParts = if (halves.size == 2 && halves[1].isNotEmpty()) halves[1].split(':') else emptyList()

            val ipv4Tail: Long?
            val leftHextets: List<String>
            val rightHextets: List<String>

            if (halves.size == 1) {
                val last = leftParts.lastOrNull()
                if (last != null && '.' in last) {
                    ipv4Tail = parseIpv4(last) ?: return null
                    leftHextets = leftParts.dropLast(1)
                } else {
                    ipv4Tail = null
                    leftHextets = leftParts
                }
                rightHextets = emptyList()
            } else {
                val last = rightParts.lastOrNull()
                if (last != null && '.' in last) {
                    ipv4Tail = parseIpv4(last) ?: return null
                    leftHextets = leftParts
                    rightHextets = rightParts.dropLast(1)
                } else {
                    ipv4Tail = null
                    leftHextets = leftParts
                    rightHextets = rightParts
                }
            }

            val tailHextetCount = if (ipv4Tail != null) 2 else 0
            val explicitHextets = leftHextets.size + rightHextets.size + tailHextetCount
            if (doubleColonCount == 0 && explicitHextets != 8) return null
            if (doubleColonCount == 1 && explicitHextets >= 8) return null

            val zeroFillHextets = 8 - explicitHextets
            val bytes = ByteArray(16)
            var outIdx = 0

            for (group in leftHextets) {
                val hextet = parseHextet(group) ?: return null
                bytes[outIdx++] = (hextet ushr 8).toByte()
                bytes[outIdx++] = (hextet and 0xFF).toByte()
            }
            outIdx += zeroFillHextets * 2
            for (group in rightHextets) {
                val hextet = parseHextet(group) ?: return null
                bytes[outIdx++] = (hextet ushr 8).toByte()
                bytes[outIdx++] = (hextet and 0xFF).toByte()
            }
            if (ipv4Tail != null) {
                bytes[outIdx++] = ((ipv4Tail ushr 24) and 0xFF).toByte()
                bytes[outIdx++] = ((ipv4Tail ushr 16) and 0xFF).toByte()
                bytes[outIdx++] = ((ipv4Tail ushr 8) and 0xFF).toByte()
                bytes[outIdx] = (ipv4Tail and 0xFF).toByte()
            }
            return bytes
        }

        private fun parseHextet(group: String): Int? {
            if (group.isEmpty() || group.length > 4) return null
            var value = 0
            for (ch in group) {
                val digit = when (ch) {
                    in '0'..'9' -> ch - '0'
                    in 'a'..'f' -> ch - 'a' + 10
                    in 'A'..'F' -> ch - 'A' + 10
                    else -> return null
                }
                value = (value shl 4) or digit
            }
            return value
        }

        private fun isIpv6Loopback(bytes: ByteArray): Boolean {
            // ::1
            var allZeroPrefix = true
            for (i in 0 until 15) {
                if (bytes[i] != 0.toByte()) {
                    allZeroPrefix = false
                    break
                }
            }
            if (allZeroPrefix && bytes[15] == 1.toByte()) return true

            // IPv4-mapped ::ffff:127.0.0.0/104
            for (i in 0 until 10) {
                if (bytes[i] != 0.toByte()) return false
            }
            return bytes[10] == 0xFF.toByte() &&
                bytes[11] == 0xFF.toByte() &&
                (bytes[12].toInt() and 0xFF) == 127
        }
    }
}
