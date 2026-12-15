package ai.id.vasperalabs.litebox.feature.browser.settings

import ai.id.vasperalabs.litebox.core.domain.SerializedWriteQueue
import ai.id.vasperalabs.litebox.core.domain.runCancellableCatching
import ai.id.vasperalabs.litebox.core.model.EndpointRole
import ai.id.vasperalabs.litebox.core.model.LiteApp
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow

internal data class PendingEndpointInsert(
    val liteAppKey: String,
    val role: EndpointRole,
    val url: String,
)

/**
 * Shared single-writer FIFO queue, binding-generation epoch, fail-closed `:incognito` guard,
 * endpoint double-tap deduplication, and failure-resync coordination across Lite-App Settings coordinators.
 */
internal class LiteAppSettingsWriteSession(
    scope: CoroutineScope,
    ioDispatcher: CoroutineDispatcher,
    private val isIncognitoProcess: Boolean,
    private val state: MutableStateFlow<LiteAppSettingsUiState>,
    private val emitEffect: (LiteAppSettingsEffect) -> Unit,
    private val onResyncAfterFailure: suspend (expectedGeneration: Long, enqueueSeq: Long) -> Unit,
) {
    @Volatile
    var currentLiteApp: LiteApp? = null

    var boundActivePageUrl: String? = null

    @Volatile
    var bindingGeneration: Long = 0L
        private set

    private var pendingFailureResyncGeneration: Long? = null
    private val inFlightEndpointInserts = HashSet<PendingEndpointInsert>()

    private val persistenceQueue = SerializedWriteQueue(
        scope = scope,
        context = ioDispatcher,
        onOpFailure = { handlePersistenceWriteFailure(bindingGeneration) },
        pollIdleStepLocked = { enqueueSeq ->
            val resyncGen = pendingFailureResyncGeneration
            if (resyncGen != null) {
                pendingFailureResyncGeneration = null
                suspend { runCancellableCatching { onResyncAfterFailure(resyncGen, enqueueSeq) } }
            } else {
                null
            }
        },
        hasPendingExtraLocked = null,
        hasIdleWorkLocked = { pendingFailureResyncGeneration != null },
        onClearLocked = {
            inFlightEndpointInserts.clear()
            pendingFailureResyncGeneration = null
        },
    )

    fun incrementBindingGeneration(): Long = ++bindingGeneration

    fun guardMutable(): Boolean {
        if (isIncognitoProcess) {
            emitEffect(LiteAppSettingsEffect.ShowToast(SettingsToastKey.INCOGNITO_LOCKED))
            return false
        }
        val current = state.value
        if (current.isIncognito || current.isLoading || current.liteAppKey.isNullOrBlank() || currentLiteApp == null) {
            return false
        }
        return true
    }

    fun hasPendingPersistenceWrites(): Boolean = persistenceQueue.hasPending()

    suspend fun awaitIdle() {
        persistenceQueue.awaitIdle()
    }

    fun cancelAndClear() {
        persistenceQueue.cancelAndClear()
    }

    fun enqueuePersistenceWrite(op: suspend () -> Unit) {
        persistenceQueue.enqueue(op)
    }

    fun enqueueGuardedPersistenceWrite(
        expectedGeneration: Long,
        block: suspend () -> Unit,
    ) {
        val jobToStart = persistenceQueue.withLock {
            enqueueGuardedPersistenceWriteLocked(expectedGeneration, block)
        }
        jobToStart?.start()
    }

    fun enqueueOptimisticWrite(
        prepare: () -> Pair<Long, suspend () -> Unit>?,
    ) {
        var jobToStart: Job? = null
        persistenceQueue.withLock {
            val prepared = prepare()
            if (prepared != null) {
                val (expectedGeneration, block) = prepared
                jobToStart = enqueueGuardedPersistenceWriteLocked(expectedGeneration, block)
            }
        }
        jobToStart?.start()
    }

    fun tryClaimEndpointInsert(token: PendingEndpointInsert): Boolean =
        persistenceQueue.withLock { inFlightEndpointInserts.add(token) }

    fun releaseEndpointInsert(token: PendingEndpointInsert) {
        persistenceQueue.withLock { inFlightEndpointInserts.remove(token) }
    }

    fun handlePersistenceWriteFailure(expectedGeneration: Long) {
        persistenceQueue.withLock {
            pendingFailureResyncGeneration = expectedGeneration
        }
        if (!isIncognitoProcess && bindingGeneration == expectedGeneration) {
            emitEffect(LiteAppSettingsEffect.ShowToast(SettingsToastKey.OPERATION_FAILED))
        }
    }

    fun commitResyncIfCurrent(
        expectedGeneration: Long,
        resyncEnqueueSeq: Long,
        applyState: () -> Unit,
    ): Boolean = persistenceQueue.withLock {
        if (persistenceQueue.hasQueuedLocked() || persistenceQueue.enqueueSequenceLocked() != resyncEnqueueSeq) {
            if (bindingGeneration == expectedGeneration) {
                pendingFailureResyncGeneration = expectedGeneration
            }
            true
        } else {
            applyState()
            false
        }
    }

    private fun enqueueGuardedPersistenceWriteLocked(
        expectedGeneration: Long,
        block: suspend () -> Unit,
    ): Job? = persistenceQueue.enqueueLocked {
        runCancellableCatching {
            block()
        }.onFailure {
            handlePersistenceWriteFailure(expectedGeneration)
        }
    }
}
