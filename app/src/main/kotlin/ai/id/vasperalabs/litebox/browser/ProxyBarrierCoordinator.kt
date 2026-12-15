package ai.id.vasperalabs.litebox.browser

import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.model.SandboxProxyConfig
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Serializes startup and live sandbox proxy updates and provides a suspendable startup barrier
 * so WebView and Reader requests never run before the container's proxy policy takes effect.
 */
internal class ProxyBarrierCoordinator(
    private val scope: CoroutineScope,
    private val applyFn: suspend (SandboxId, SandboxProxyConfig?) -> Unit,
    initialCompleted: Boolean = false,
) {
    private val mutex = Mutex()
    private val stateLock = Any()

    @Volatile
    var hasCompletedInitialApply: Boolean = initialCompleted
        private set

    @Volatile
    var lastAppliedConfig: SandboxProxyConfig? = null
        private set

    @Volatile
    private var activeJob: Job? = null

    @Volatile
    private var activeTargetConfig: SandboxProxyConfig? = null

    @Volatile
    private var cancelled: Boolean = false

    fun startInitial(sandboxId: SandboxId, proxy: SandboxProxyConfig?) {
        synchronized(stateLock) {
            if (cancelled || hasCompletedInitialApply || activeJob?.isActive == true) return
            launchApplyLocked(sandboxId = sandboxId, proxy = proxy, isInitial = true)
        }
    }

    fun scheduleLiveUpdate(sandboxId: SandboxId, proxy: SandboxProxyConfig?) {
        synchronized(stateLock) {
            if (cancelled || !hasCompletedInitialApply) return
            if (activeJob?.isActive == true && activeTargetConfig == proxy) return
            if (activeJob?.isActive != true && lastAppliedConfig == proxy) return
            launchApplyLocked(sandboxId = sandboxId, proxy = proxy, isInitial = false)
        }
    }

    suspend fun awaitBarrier(sandboxId: SandboxId, targetProxy: SandboxProxyConfig?) {
        while (true) {
            if (cancelled) {
                throw CancellationException("ProxyBarrierCoordinator cancelled")
            }
            val job = synchronized(stateLock) { activeJob }
            if (job != null && job.isActive) {
                job.join()
                continue
            }
            if (!hasCompletedInitialApply || lastAppliedConfig != targetProxy) {
                mutex.withLock {
                    if (cancelled) {
                        throw CancellationException("ProxyBarrierCoordinator cancelled")
                    }
                    if (!hasCompletedInitialApply || lastAppliedConfig != targetProxy) {
                        applyFn(sandboxId, targetProxy)
                        lastAppliedConfig = targetProxy
                        hasCompletedInitialApply = true
                    }
                }
                continue
            }
            break
        }
    }

    fun cancel() {
        val jobToCancel = synchronized(stateLock) {
            cancelled = true
            activeJob.also { activeJob = null }
        }
        jobToCancel?.cancel()
    }

    private fun launchApplyLocked(
        sandboxId: SandboxId,
        proxy: SandboxProxyConfig?,
        isInitial: Boolean,
    ) {
        activeTargetConfig = proxy
        val launched = scope.launch {
            mutex.withLock {
                if (cancelled) return@withLock
                try {
                    applyFn(sandboxId, proxy)
                    lastAppliedConfig = proxy
                    if (isInitial) {
                        hasCompletedInitialApply = true
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    // Leave lastAppliedConfig unchanged so subsequent barriers retry fail-closed.
                }
            }
        }
        activeJob = launched
    }
}
