package ai.id.vasperalabs.litebox.workers

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import ai.id.vasperalabs.litebox.LiteBoxApplication
import ai.id.vasperalabs.litebox.core.rustbridge.ProcessGuard

/** Periodic [CoroutineWorker] synchronizing bundled/custom User-Agent presets via [UserAgentSyncCoordinator]. */
class UserAgentPresetsFetcher @JvmOverloads constructor(
    appContext: Context,
    params: WorkerParameters,
    private val syncCoordinatorProvider: () -> UserAgentSyncCoordinator = {
        (appContext.applicationContext as LiteBoxApplication).appContainer.userAgentSyncCoordinator
    },
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        if (ProcessGuard.isCurrentProcessPhoenix()) return Result.success()
        val force = inputData.getBoolean(KEY_FORCE_SYNC, false)
        return mapOutcomeToResult(syncCoordinatorProvider().sync(force = force))
    }

    companion object {
        const val KEY_FORCE_SYNC = "force_sync"
        const val KEY_ERROR = "user_agent_presets_error"

        internal fun mapOutcomeToResult(outcome: SyncOutcome): Result = when (outcome) {
            SyncOutcome.SkippedFresh,
            SyncOutcome.Success,
            -> Result.success()

            is SyncOutcome.Retry -> Result.retry()
            is SyncOutcome.Failure -> Result.failure(workDataOf(KEY_ERROR to outcome.reason))
        }
    }
}
