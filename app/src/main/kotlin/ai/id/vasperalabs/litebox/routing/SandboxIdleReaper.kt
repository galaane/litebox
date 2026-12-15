package ai.id.vasperalabs.litebox.routing

import ai.id.vasperalabs.litebox.core.database.SandboxActivityRepository
import ai.id.vasperalabs.litebox.core.database.SandboxPolicyRepository
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.model.SandboxIdleReaperPolicy
import ai.id.vasperalabs.litebox.core.model.SandboxReapCandidate
import ai.id.vasperalabs.litebox.core.model.SandboxReapTrigger
import ai.id.vasperalabs.litebox.core.model.SandboxReaperConfig
import ai.id.vasperalabs.litebox.core.prefs.PrefsRepository
import ai.id.vasperalabs.litebox.feature.admin.SandboxReapReport
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * `Mutex`-serialized coordinator enforcing [SandboxIdleReaperPolicy] across background colored
 * sandbox processes, wiping on-disk state and SSL overrides when an ephemeral sandbox process
 * is terminated.
 */
class SandboxIdleReaper(
    private val processController: SandboxProcessController,
    private val prefsRepository: PrefsRepository,
    private val clock: () -> Long = System::currentTimeMillis,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val activityRepository: SandboxActivityRepository? = null,
    private val ensureMigratedFn: (suspend () -> Unit)? = null,
    private val sandboxPolicyRepository: SandboxPolicyRepository? = null,
    private val wipeEphemeralColoredSandboxFn: (suspend (Sandbox) -> Unit)? = null,
    private val hasActiveDownloadFn: (Sandbox) -> Boolean = { false },
) {
    private val mutex = Mutex()

    /** Evaluates live processes against configured limits for [trigger] and terminates selected idle targets. */
    suspend fun reap(trigger: SandboxReapTrigger): SandboxReapReport = mutex.withLock {
        val config = SandboxReaperConfig(
            maxConcurrentProcesses = prefsRepository.getSandboxMaxConcurrentProcesses(),
            idleTimeoutMinutes = prefsRepository.getSandboxIdleTimeoutMinutes(),
        )
        val runningProcesses = withContext(ioDispatcher) {
            processController.snapshotRunningProcesses()
        }
        val lastActiveBySandbox = if (activityRepository != null) {
            withContext(ioDispatcher) {
                try {
                    ensureMigratedFn?.invoke()
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    // Best-effort migration before reading v2 activity timestamps.
                }
                activityRepository.getAllLastActiveMs()
            }
        } else {
            emptyMap()
        }
        val candidates = withContext(ioDispatcher) {
            runningProcesses.values.map { info ->
                SandboxReapCandidate(
                    sandbox = info.sandbox,
                    pid = info.pid,
                    isForeground = info.isForeground,
                    lastActiveMs = lastActiveBySandbox[info.sandbox] ?: info.lastActiveMs,
                    hasActiveDownload = hasActiveDownloadFn(info.sandbox),
                )
            }
        }
        val targets = SandboxIdleReaperPolicy.selectReapTargets(
            candidates = candidates,
            config = config,
            trigger = trigger,
            nowMs = clock(),
        )
        if (targets.isEmpty()) {
            return@withLock SandboxReapReport(emptyList(), emptyList())
        }

        val reaped = mutableListOf<Sandbox>()
        val timedOut = mutableListOf<Sandbox>()
        for (target in targets) {
            val termination = withContext(ioDispatcher) {
                processController.terminateIsolatedSandboxProcess(target.sandbox)
            }
            when (termination) {
                is ProcessTerminationResult.Terminated -> {
                    clearActivity(target.sandbox)
                    wipeIfEphemeral(target.sandbox)
                    reaped += target.sandbox
                }
                ProcessTerminationResult.NotRunning -> {
                    clearActivity(target.sandbox)
                }
                is ProcessTerminationResult.TimedOut -> {
                    timedOut += target.sandbox
                }
            }
        }
        SandboxReapReport(
            reapedSandboxes = reaped,
            timedOutSandboxes = timedOut,
        )
    }

    private suspend fun wipeIfEphemeral(sandbox: Sandbox) {
        val policyRepo = sandboxPolicyRepository ?: return
        val wipeFn = wipeEphemeralColoredSandboxFn ?: return
        val isEphemeral = try {
            policyRepo.getPolicy(SandboxId.BuiltIn(sandbox)).ephemeral
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            false
        }
        if (!isEphemeral) return
        withContext(ioDispatcher) {
            try {
                wipeFn(sandbox)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Best-effort ephemeral sandbox wipe after idle process termination.
            }
        }
    }

    private suspend fun clearActivity(sandbox: Sandbox) {
        activityRepository?.clearSandbox(sandbox)
    }
}
