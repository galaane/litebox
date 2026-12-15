package ai.id.vasperalabs.litebox.routing

import android.annotation.SuppressLint
import androidx.webkit.ProxyConfig
import androidx.webkit.ProxyController
import androidx.webkit.WebViewFeature
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.model.SandboxPolicyValidator
import ai.id.vasperalabs.litebox.core.model.SandboxProxyConfig
import ai.id.vasperalabs.litebox.core.network.DynamicSandboxProxySelector
import ai.id.vasperalabs.litebox.core.webview.ProxyGateProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import java.util.concurrent.Executor

/** Result of applying or clearing a sandbox's network proxy override. */
sealed interface ProxyApplyOutcome {
    data object IgnoredInMainProcess : ProxyApplyOutcome
    data object Cleared : ProxyApplyOutcome
    data object Applied : ProxyApplyOutcome
    data class Failed(val reason: String) : ProxyApplyOutcome
}

/** Platform adapter isolating AndroidX [ProxyController] and [WebViewFeature] for pure-JVM tests. */
internal interface WebViewProxyAdapter {
    fun isProxyOverrideSupported(): Boolean
    fun isReverseBypassSupported(): Boolean
    fun setProxyOverride(
        proxyUrl: String,
        bypassRules: List<String>,
        reverseBypass: Boolean,
        onApplied: () -> Unit,
    )

    fun clearProxyOverride(onCleared: () -> Unit)
}

/**
 * Coordinates fail-closed per-sandbox proxy startup barriers across WebView [ProxyController],
 * [DynamicSandboxProxySelector], and [OkHttpClient] connection pools.
 *
 * Strictly active only in isolated child processes (`:sandbox.<color>` and `:incognito`);
 * always a no-op / unblocked in `:main` ([Sandbox.DEFAULT]).
 */
class SandboxProxyController internal constructor(
    private val processSandbox: Sandbox,
    private val dynamicProxySelector: DynamicSandboxProxySelector,
    private val proxyAdapter: WebViewProxyAdapter,
    private val evictAllFn: () -> Unit,
    private val barrierTimeoutMs: Long = DEFAULT_BARRIER_TIMEOUT_MS,
) : ProxyGateProvider {
    constructor(
        processSandbox: Sandbox,
        dynamicProxySelector: DynamicSandboxProxySelector,
        evictAllFn: () -> Unit,
        barrierTimeoutMs: Long = DEFAULT_BARRIER_TIMEOUT_MS,
    ) : this(
        processSandbox = processSandbox,
        dynamicProxySelector = dynamicProxySelector,
        proxyAdapter = AndroidWebViewProxyAdapter,
        evictAllFn = evictAllFn,
        barrierTimeoutMs = barrierTimeoutMs,
    )

    constructor(
        processSandbox: Sandbox,
        dynamicProxySelector: DynamicSandboxProxySelector,
        okHttpClient: OkHttpClient,
        barrierTimeoutMs: Long = DEFAULT_BARRIER_TIMEOUT_MS,
    ) : this(
        processSandbox = processSandbox,
        dynamicProxySelector = dynamicProxySelector,
        proxyAdapter = AndroidWebViewProxyAdapter,
        evictAllFn = { okHttpClient.connectionPool.evictAll() },
        barrierTimeoutMs = barrierTimeoutMs,
    )

    private val mutex = Mutex()

    @Volatile
    private var proxyBlocked: Boolean = false

    /** Returns `true` when an isolated process failed to apply a configured proxy and must block HTTP(S). */
    override fun isProxyBlocked(): Boolean =
        if (processSandbox == Sandbox.DEFAULT) false else proxyBlocked

    /** Returns `true` when an isolated process currently has an active proxy configuration. */
    override fun isProxyActive(): Boolean =
        processSandbox != Sandbox.DEFAULT && currentProxyConfig() != null

    /** Returns the currently active [SandboxProxyConfig] on [DynamicSandboxProxySelector], if any. */
    fun currentProxyConfig(): SandboxProxyConfig? = dynamicProxySelector.currentConfig()

    /**
     * Applies or clears [proxy] for [sandboxId], enforcing a bounded [barrierTimeoutMs] wait on
     * WebView [ProxyController] and evicting idle OkHttp connections. Fails closed on errors.
     */
    suspend fun applyPolicyProxy(
        sandboxId: SandboxId,
        proxy: SandboxProxyConfig?,
    ): ProxyApplyOutcome {
        if (processSandbox == Sandbox.DEFAULT) {
            proxyBlocked = false
            dynamicProxySelector.setBlocked(false)
            return ProxyApplyOutcome.IgnoredInMainProcess
        }

        return mutex.withLock {
            if (proxy == null) {
                dynamicProxySelector.updateConfig(null)
                try {
            evictAllFn()
        } catch (_: Throwable) {
        }
                if (proxyAdapter.isProxyOverrideSupported()) {
                    val clearedDeferred = CompletableDeferred<Unit>()
                    try {
                        proxyAdapter.clearProxyOverride {
                            clearedDeferred.complete(Unit)
                        }
                        withTimeoutOrNull(barrierTimeoutMs) {
                            clearedDeferred.await()
                        }
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        // Best-effort clear when no proxy is configured.
                    }
                }
                proxyBlocked = false
                dynamicProxySelector.setBlocked(false)
                return@withLock ProxyApplyOutcome.Cleared
            }

            val validated = SandboxPolicyValidator.validateProxy(proxy).getOrElse { error ->
                failClosed()
                return@withLock ProxyApplyOutcome.Failed(error.message ?: "Invalid proxy configuration")
            }

            if (!proxyAdapter.isProxyOverrideSupported()) {
                failClosed()
                return@withLock ProxyApplyOutcome.Failed("PROXY_OVERRIDE unsupported on WebView")
            }
            if (validated.reverseBypass && !proxyAdapter.isReverseBypassSupported()) {
                failClosed()
                return@withLock ProxyApplyOutcome.Failed("Reverse bypass override is unavailable in this WebView")
            }

            val appliedDeferred = CompletableDeferred<Unit>()
            try {
                proxyAdapter.setProxyOverride(
                    proxyUrl = validated.toProxyRuleUrl(),
                    bypassRules = validated.bypassRules,
                    reverseBypass = validated.reverseBypass,
                ) {
                    appliedDeferred.complete(Unit)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                failClosed()
                return@withLock ProxyApplyOutcome.Failed(t.message ?: "Failed to configure WebView proxy override")
            }

            val completed = withTimeoutOrNull(barrierTimeoutMs) {
                appliedDeferred.await()
            }
            if (completed == null) {
                failClosed()
                return@withLock ProxyApplyOutcome.Failed(
                    "Timed out after ${barrierTimeoutMs}ms waiting for WebView proxy override",
                )
            }

            dynamicProxySelector.updateConfig(validated)
            try {
            evictAllFn()
        } catch (_: Throwable) {
        }
            proxyBlocked = false
            dynamicProxySelector.setBlocked(false)
            ProxyApplyOutcome.Applied
        }
    }

    private fun failClosed() {
        proxyBlocked = true
        dynamicProxySelector.setBlocked(true)
        dynamicProxySelector.updateConfig(null)
        try {
            evictAllFn()
        } catch (_: Throwable) {
        }
    }

    private object AndroidWebViewProxyAdapter : WebViewProxyAdapter {
        private val directExecutor = Executor { command -> command.run() }

        override fun isProxyOverrideSupported(): Boolean =
            WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE)

        override fun isReverseBypassSupported(): Boolean =
            WebViewFeature.isFeatureSupported(WebViewFeature.PROXY_OVERRIDE_REVERSE_BYPASS)

        @SuppressLint("RequiresFeature")
        override fun setProxyOverride(
            proxyUrl: String,
            bypassRules: List<String>,
            reverseBypass: Boolean,
            onApplied: () -> Unit,
        ) {
            val builder = ProxyConfig.Builder().addProxyRule(proxyUrl)
            for (rule in bypassRules) {
                builder.addBypassRule(rule)
            }
            if (reverseBypass && isReverseBypassSupported()) {
                builder.setReverseBypassEnabled(true)
            }
            ProxyController.getInstance().setProxyOverride(
                builder.build(),
                directExecutor,
                Runnable { onApplied() },
            )
        }

        @SuppressLint("RequiresFeature")
        override fun clearProxyOverride(onCleared: () -> Unit) {
            ProxyController.getInstance().clearProxyOverride(
                directExecutor,
                Runnable { onCleared() },
            )
        }
    }

    companion object {
        /** Default bounded startup barrier wait (`2_000L` ms). */
        const val DEFAULT_BARRIER_TIMEOUT_MS: Long = 2_000L
    }
}
