package ai.id.vasperalabs.litebox.core.network

import ai.id.vasperalabs.litebox.core.model.OAuthHostsConfig
import ai.id.vasperalabs.litebox.core.rustbridge.RustCoreBridge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.json.Json
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.util.Locale

/**
 * Matches OAuth sign-in URLs against bundled `oauth-hosts.json` plus an optional additive remote allowlist.
 *
 * Remote fetch or parse failures transparently fall back to the bundled host baseline.
 */
class OAuthHostsMatcher(
    private val bundledJsonProvider: () -> String,
    private val cacheDir: File?,
    private val httpFetcher: HttpFetcher,
    private val customUrlProvider: suspend () -> String? = { null },
    private val md5Hex32: (String) -> String = RustCoreBridge::urlCacheMd532,
    private val clock: () -> Long = System::currentTimeMillis,
    private val ttlMs: Long = DEFAULT_TTL_MS,
) {
    private val mutex = Mutex()
    private val bundledLock = Any()

    @Volatile
    private var cachedHosts: Set<String>? = null

    @Volatile
    private var bundledFallbackHosts: Set<String>? = null

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    /** Returns `true` when [url] is an HTTP(S) URL whose host exactly matches the active OAuth allowlist. */
    suspend fun isOAuthUrl(url: String): Boolean =
        matchesHost(url = url, hosts = getOrLoadHosts())

    /**
     * Synchronously returns `true` when [url] is an HTTP(S) URL whose host matches cached hosts or the bundled baseline.
     *
     * Never performs network or disk cache I/O; call [warmUp] off the Main thread to load custom hosts.
     */
    fun isOAuthUrlCached(url: String): Boolean =
        matchesHost(url = url, hosts = cachedHosts ?: getOrParseBundledFallbackHosts())

    /**
     * Synchronously returns `true` when an already-parsed HTTP(S) [normalizedHost] matches cached hosts or the bundled baseline
     * without re-parsing a full URL string.
     */
    fun isOAuthHostCached(normalizedHost: String): Boolean {
        val key = normalizedHost.trim().lowercase(Locale.ROOT).trimEnd('.')
        if (key.isEmpty()) return false
        val hosts = cachedHosts ?: getOrParseBundledFallbackHosts()
        return key in hosts
    }

    /** Preloads bundled and optional custom OAuth host lists into memory off the Main thread. */
    suspend fun warmUp() {
        getOrLoadHosts()
    }

    /** Reloads bundled and optional custom OAuth host lists, preserving bundled baseline on remote failure. */
    suspend fun reload() {
        mutex.withLock {
            cachedHosts = loadHostsLocked()
        }
    }

    private fun matchesHost(url: String, hosts: Set<String>): Boolean {
        val httpUrl = url.toHttpUrlOrNull() ?: return false
        val host = httpUrl.host.lowercase(Locale.ROOT).trimEnd('.')
        return host in hosts
    }

    private fun getOrParseBundledFallbackHosts(): Set<String> {
        bundledFallbackHosts?.let { return it }
        return synchronized(bundledLock) {
            bundledFallbackHosts ?: buildSet {
                parseHostsInto(bundledJsonProvider(), this)
            }.also { bundledFallbackHosts = it }
        }
    }

    private suspend fun getOrLoadHosts(): Set<String> {
        cachedHosts?.let { return it }
        return mutex.withLock {
            cachedHosts ?: loadHostsLocked().also { cachedHosts = it }
        }
    }

    private suspend fun loadHostsLocked(): Set<String> {
        val merged = LinkedHashSet(getOrParseBundledFallbackHosts())

        val customUrl = try {
            customUrlProvider()?.trim()?.takeIf { it.isNotEmpty() && isAllowedCustomUrl(it) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            null
        }

        if (customUrl != null) {
            loadCustomHostsInto(customUrl, merged)
        }

        return merged.toSet()
    }

    private suspend fun loadCustomHostsInto(customUrl: String, target: MutableSet<String>) {
        val diskCacheDir = cacheDir
        if (diskCacheDir != null) {
            val cachedTextFile = CachedTextFile(
                sourceUrl = customUrl,
                cacheDir = diskCacheDir,
                ttlMs = ttlMs,
                httpFetcher = httpFetcher,
                md5Hex32 = md5Hex32,
                clock = clock,
            )
            val remoteJson = cachedTextFile.readText().getOrNull() ?: return
            try {
                parseHostsInto(remoteJson, target)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                cachedTextFile.invalidate()
            }
            return
        }

        // Incognito mode (cacheDir == null): keep custom list in memory with zero disk writes.
        val remoteJson = try {
            val fetched = httpFetcher.fetchBytes(customUrl).getOrNull()
            if (fetched != null && fetched.statusCode in 200..299) {
                fetched.bodyBytes.toString(Charsets.UTF_8)
            } else {
                null
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        } ?: return

        try {
            parseHostsInto(remoteJson, target)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // Preserve bundled baseline on malformed remote JSON.
        }
    }

    private fun parseHostsInto(rawJson: String, target: MutableSet<String>) {
        val config = json.decodeFromString(OAuthHostsConfig.serializer(), rawJson)
        for (host in config.hosts) {
            val normalized = host.trim().lowercase(Locale.ROOT).trimEnd('.')
            if (normalized.isNotEmpty()) {
                target.add(normalized)
            }
        }
    }

    private fun isAllowedCustomUrl(rawUrl: String): Boolean {
        val parsed = rawUrl.toHttpUrlOrNull() ?: return false
        return parsed.isHttps || parsed.host in LOOPBACK_HOSTS
    }

    companion object {
        /** Default 30-day remote cache TTL (`2_592_000_000L` ms). */
        const val DEFAULT_TTL_MS: Long = 2_592_000_000L

        private val LOOPBACK_HOSTS = setOf("localhost", "127.0.0.1", "::1")
    }
}
