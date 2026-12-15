package ai.id.vasperalabs.litebox.core.webview

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/**
 * Coordinates asynchronous ephemeral/incognito storage teardown per container [routeKey],
 * serializing cleanups per key, aborting destructive steps when a container becomes active
 * again, and allowing reopening sessions to await in-flight teardown before initializing WebView.
 */
class EphemeralCleanupCoordinator {
    private data class TrackedJob(
        val job: Job,
        val cancellableOnReopen: Boolean,
    )

    private val defaultIoScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val keyMutexes = ConcurrentHashMap<String, Mutex>()
    private val activeJobs = HashMap<String, MutableList<TrackedJob>>()
    private val jobsLock = Any()

    /**
     * Launches a serialized cleanup coroutine for [routeKey] on [scope], gating execution on
     * [isContainerStillInactive] before and during [block].
     */
    fun launchCleanup(
        routeKey: String,
        isContainerStillInactive: () -> Boolean,
        scope: CoroutineScope = defaultIoScope,
        block: suspend (isStillInactive: () -> Boolean) -> Unit,
    ): Job = launchWithKeyLock(
        routeKey = routeKey,
        scope = scope,
        cancellableOnReopen = true,
    ) {
        if (!isContainerStillInactive()) {
            return@launchWithKeyLock
        }
        block(isContainerStillInactive)
    }

    /**
     * Launches serialized work for [routeKey] on [scope] sharing the per-key mutex without
     * inactive-container gating or reopen cancellation.
     */
    fun launchSerializedWork(
        routeKey: String,
        scope: CoroutineScope = defaultIoScope,
        block: suspend () -> Unit,
    ): Job = launchWithKeyLock(
        routeKey = routeKey,
        scope = scope,
        cancellableOnReopen = false,
        action = block,
    )

    private fun launchWithKeyLock(
        routeKey: String,
        scope: CoroutineScope,
        cancellableOnReopen: Boolean,
        action: suspend () -> Unit,
    ): Job {
        val keyMutex = keyMutexes.computeIfAbsent(routeKey) { Mutex() }
        val job = scope.launch(start = CoroutineStart.LAZY) {
            keyMutex.withLock {
                action()
            }
        }
        val tracked = TrackedJob(job = job, cancellableOnReopen = cancellableOnReopen)
        synchronized(jobsLock) {
            activeJobs.getOrPut(routeKey) { mutableListOf() }.add(tracked)
        }
        job.invokeOnCompletion {
            synchronized(jobsLock) {
                val list = activeJobs[routeKey]
                if (list != null) {
                    val idx = list.indexOfFirst { it.job === job }
                    if (idx >= 0) {
                        list.removeAt(idx)
                    }
                    if (list.isEmpty()) {
                        activeJobs.remove(routeKey)
                    }
                }
            }
        }
        job.start()
        return job
    }

    /** Suspends until all currently pending cleanup or serialized jobs for [routeKey] have finished. */
    suspend fun awaitPendingCleanup(routeKey: String) {
        while (true) {
            val pending = synchronized(jobsLock) {
                activeJobs[routeKey]?.map { it.job }.orEmpty()
            }
            if (pending.isEmpty()) return
            for (job in pending) {
                job.join()
            }
        }
    }

    /** Cancels any in-flight teardown cleanup jobs for [routeKey] if present. */
    fun cancelPendingCleanupIfActive(routeKey: String) {
        val pending = synchronized(jobsLock) {
            activeJobs[routeKey]?.filter { it.cancellableOnReopen }?.map { it.job }.orEmpty()
        }
        for (job in pending) {
            job.cancel()
        }
    }

    companion object {
        val Default: EphemeralCleanupCoordinator = EphemeralCleanupCoordinator()
    }
}
