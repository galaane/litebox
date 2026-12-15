package ai.id.vasperalabs.litebox.workers

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import ai.id.vasperalabs.litebox.LiteBoxApplication
import ai.id.vasperalabs.litebox.core.rustbridge.ProcessGuard

/** One-time [CoroutineWorker] downloading and verifying asset bundles via [AssetDownloadCoordinator]. */
class AssetDownloadWorker @JvmOverloads constructor(
    appContext: Context,
    params: WorkerParameters,
    private val assetDownloadCoordinatorProvider: () -> AssetDownloadCoordinator = {
        (appContext.applicationContext as LiteBoxApplication).appContainer.assetDownloadCoordinator
    },
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        if (ProcessGuard.isCurrentProcessPhoenix()) return Result.success()
        val assetsJsonUrl = inputData.getString(KEY_ASSETS_JSON_URL)
        val bundledAssetPath = inputData.getString(KEY_BUNDLED_ASSET_PATH)
        val outcome = assetDownloadCoordinatorProvider().downloadAssets(
            assetsJsonUrl = assetsJsonUrl,
            bundledAssetPath = bundledAssetPath,
        )
        return mapOutcomeToResult(outcome = outcome, runAttemptCount = runAttemptCount)
    }

    companion object {
        const val KEY_ASSETS_JSON_URL = "ASSETS_JSON_URL"
        const val KEY_BUNDLED_ASSET_PATH = "BUNDLED_ASSET_PATH"
        const val KEY_ASSET_DOWNLOAD_ERROR = "ASSET_DOWNLOAD_ERROR"
        const val MAX_RETRY_ATTEMPTS = 3

        internal fun mapOutcomeToResult(
            outcome: SyncOutcome,
            runAttemptCount: Int,
        ): Result = when (outcome) {
            SyncOutcome.SkippedFresh,
            SyncOutcome.Success,
            -> Result.success()

            is SyncOutcome.Retry -> {
                if (runAttemptCount < MAX_RETRY_ATTEMPTS) {
                    Result.retry()
                } else {
                    Result.failure(workDataOf(KEY_ASSET_DOWNLOAD_ERROR to outcome.reason))
                }
            }

            is SyncOutcome.Failure -> {
                Result.failure(workDataOf(KEY_ASSET_DOWNLOAD_ERROR to outcome.reason))
            }
        }
    }
}
