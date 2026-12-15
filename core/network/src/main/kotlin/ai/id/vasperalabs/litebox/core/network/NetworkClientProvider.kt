package ai.id.vasperalabs.litebox.core.network

import okhttp3.Cache
import okhttp3.OkHttpClient
import java.io.File
import java.io.IOException
import java.net.ProxySelector
import java.util.concurrent.TimeUnit
import javax.net.SocketFactory

/** Factory for bounded [OkHttpClient] instances with optional on-disk HTTP caching and proxy routing. */
object NetworkClientProvider {
    /** Maximum on-disk OkHttp HTTP cache capacity (`10 MiB`). */
    const val HTTP_CACHE_MAX_BYTES: Long = 10L * 1024L * 1024L

    private val HEADER_CONTROL_CHAR_REGEX = Regex("[\\u0000-\\u001F\\u007F-\\u009F]+")

    /**
     * Creates an [OkHttpClient] with 60s connect/write, 120s read timeouts, optional `http_cache` under
     * [cacheDir], optional dynamic [proxySelector] / [socketFactory] hooks, a fail-closed [proxyBlockedProvider]
     * interceptor, and an optional sanitized [defaultUserAgentProvider] fallback applied when `User-Agent` is absent.
     */
    @JvmOverloads
    fun createClient(
        cacheDir: File? = null,
        proxySelector: ProxySelector? = null,
        socketFactory: SocketFactory? = null,
        proxyBlockedProvider: () -> Boolean = { false },
        defaultUserAgentProvider: (() -> String?)? = null,
    ): OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(60, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .writeTimeout(60, TimeUnit.SECONDS)
        .apply {
            addInterceptor { chain ->
                if (proxyBlockedProvider()) {
                    throw IOException("Sandbox proxy unavailable (fail-closed)")
                }
                val request = chain.request()
                val nextRequest = if (defaultUserAgentProvider != null && request.header("User-Agent") == null) {
                    val defaultUserAgent = try {
                        defaultUserAgentProvider()
                    } catch (_: Exception) {
                        null
                    }
                        ?.replace(HEADER_CONTROL_CHAR_REGEX, " ")
                        ?.trim()
                        ?.takeIf { it.isNotEmpty() }
                    if (defaultUserAgent != null) {
                        request.newBuilder().header("User-Agent", defaultUserAgent).build()
                    } else {
                        request
                    }
                } else {
                    request
                }
                chain.proceed(nextRequest)
            }
            if (cacheDir != null) {
                cache(Cache(File(cacheDir, "http_cache"), HTTP_CACHE_MAX_BYTES))
            }
            if (proxySelector != null) {
                proxySelector(proxySelector)
            }
            if (socketFactory != null) {
                socketFactory(socketFactory)
            }
        }
        .build()
}
