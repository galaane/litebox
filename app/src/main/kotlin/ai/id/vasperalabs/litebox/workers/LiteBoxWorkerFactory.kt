package ai.id.vasperalabs.litebox.workers

import android.content.Context
import androidx.work.ListenableWorker
import androidx.work.WorkerFactory
import androidx.work.WorkerParameters
import ai.id.vasperalabs.litebox.di.LiteBoxAppContainer

/** [WorkerFactory] instantiating LiteBox workers with lazy coordinators from [LiteBoxAppContainer]. */
class LiteBoxWorkerFactory(
    private val containerProvider: () -> LiteBoxAppContainer,
) : WorkerFactory() {
    override fun createWorker(
        appContext: Context,
        workerClassName: String,
        workerParameters: WorkerParameters,
    ): ListenableWorker? = when (workerClassName) {
        ContentBlockerFetcher::class.java.name -> ContentBlockerFetcher(
            appContext = appContext,
            params = workerParameters,
            syncCoordinatorProvider = { containerProvider().contentBlockerSyncCoordinator },
        )

        UserAgentPresetsFetcher::class.java.name -> UserAgentPresetsFetcher(
            appContext = appContext,
            params = workerParameters,
            syncCoordinatorProvider = { containerProvider().userAgentSyncCoordinator },
        )

        AssetDownloadWorker::class.java.name -> AssetDownloadWorker(
            appContext = appContext,
            params = workerParameters,
            assetDownloadCoordinatorProvider = { containerProvider().assetDownloadCoordinator },
        )

        NotificationsWork::class.java.name -> NotificationsWork(
            appContext = appContext,
            params = workerParameters,
            feedSyncCoordinatorProvider = { containerProvider().feedSyncCoordinator },
        )

        else -> null
    }
}
