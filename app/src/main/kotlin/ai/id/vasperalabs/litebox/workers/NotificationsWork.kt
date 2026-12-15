package ai.id.vasperalabs.litebox.workers

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import ai.id.vasperalabs.litebox.LiteBoxApplication
import ai.id.vasperalabs.litebox.core.rustbridge.ProcessGuard

/** Periodic [CoroutineWorker] synchronizing RSS/Atom feeds and CSS web monitors via [FeedSyncCoordinator]. */
class NotificationsWork @JvmOverloads constructor(
    appContext: Context,
    params: WorkerParameters,
    private val feedSyncCoordinatorProvider: () -> FeedSyncCoordinator = {
        (appContext.applicationContext as LiteBoxApplication).appContainer.feedSyncCoordinator
    },
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        if (ProcessGuard.isCurrentProcessPhoenix()) return Result.success()
        return mapOutcomeToResult(feedSyncCoordinatorProvider().sync())
    }

    companion object {
        const val KEY_INSERTED_COUNT = "inserted_count"
        const val KEY_NOTIFIED_COUNT = "notified_count"

        internal fun mapOutcomeToResult(outcome: FeedSyncOutcome): Result = when (outcome) {
            FeedSyncOutcome.Disabled,
            FeedSyncOutcome.AlreadyRunning,
            -> Result.success()

            is FeedSyncOutcome.Completed -> Result.success(
                workDataOf(
                    KEY_INSERTED_COUNT to outcome.insertedCount,
                    KEY_NOTIFIED_COUNT to outcome.notifiedCount,
                ),
            )
        }
    }
}
