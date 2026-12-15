package ai.id.vasperalabs.litebox.workers

import android.content.Context
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.OutOfQuotaPolicy
import androidx.work.PeriodicWorkRequest
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkRequest
import ai.id.vasperalabs.litebox.core.database.FeedRepository
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.prefs.PrefsRepository
import ai.id.vasperalabs.litebox.core.rustbridge.ProcessGuard
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * Coordinates WorkManager scheduling policies across `:main` periodic syncs and one-time asset downloads.
 */
class WorkScheduler internal constructor(
    private val prefsRepository: PrefsRepository,
    private val feedRepository: FeedRepository,
    private val notificationPresenter: FeedNotificationPresenter,
    private val workOperations: WorkOperations,
    private val isPhoenixProcess: () -> Boolean = ProcessGuard::isCurrentProcessPhoenix,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    constructor(
        context: Context,
        prefsRepository: PrefsRepository,
        feedRepository: FeedRepository,
        notificationPresenter: FeedNotificationPresenter,
        clock: () -> Long = System::currentTimeMillis,
    ) : this(
        prefsRepository = prefsRepository,
        feedRepository = feedRepository,
        notificationPresenter = notificationPresenter,
        workOperations = AndroidWorkOperations(context.applicationContext ?: context),
        isPhoenixProcess = ProcessGuard::isCurrentProcessPhoenix,
        clock = clock,
    )

    internal interface WorkOperations {
        fun enqueue(request: WorkRequest)

        fun enqueueUniquePeriodicWork(
            uniqueWorkName: String,
            existingPeriodicWorkPolicy: ExistingPeriodicWorkPolicy,
            request: PeriodicWorkRequest,
        )

        fun cancelUniqueWork(uniqueWorkName: String)

        fun cancelAllWorkByTag(tag: String)
    }

    private class AndroidWorkOperations(
        private val appContext: Context,
    ) : WorkOperations {
        private val workManager: WorkManager by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
            WorkManager.getInstance(appContext)
        }

        override fun enqueue(request: WorkRequest) {
            workManager.enqueue(request)
        }

        override fun enqueueUniquePeriodicWork(
            uniqueWorkName: String,
            existingPeriodicWorkPolicy: ExistingPeriodicWorkPolicy,
            request: PeriodicWorkRequest,
        ) {
            workManager.enqueueUniquePeriodicWork(uniqueWorkName, existingPeriodicWorkPolicy, request)
        }

        override fun cancelUniqueWork(uniqueWorkName: String) {
            workManager.cancelUniqueWork(uniqueWorkName)
        }

        override fun cancelAllWorkByTag(tag: String) {
            workManager.cancelAllWorkByTag(tag)
        }
    }

    /** Scheduling parameters for [enqueueAssetDownload] guaranteeing `setExpedited` and delay stay mutually exclusive. */
    data class AssetDownloadRequestConfig(
        val expedited: Boolean,
        val initialDelayMinutes: Long,
    )

    /** Schedules periodic 7-day Content Blocker synchronization (`KEEP`, network connected). */
    fun scheduleContentBlockerSync() {
        val request = PeriodicWorkRequestBuilder<ContentBlockerFetcher>(
            PERIODIC_SYNC_INTERVAL_DAYS,
            TimeUnit.DAYS,
        )
            .setConstraints(connectedNetworkConstraints())
            .addTag(WORK_CONTENT_BLOCKER)
            .build()
        workOperations.enqueueUniquePeriodicWork(
            WORK_CONTENT_BLOCKER,
            ExistingPeriodicWorkPolicy.KEEP,
            request,
        )
    }

    /** Schedules periodic 7-day User-Agent preset synchronization (`KEEP`, network connected). */
    fun scheduleUserAgentPresetsSync() {
        val request = PeriodicWorkRequestBuilder<UserAgentPresetsFetcher>(
            PERIODIC_SYNC_INTERVAL_DAYS,
            TimeUnit.DAYS,
        )
            .setConstraints(connectedNetworkConstraints())
            .addTag(WORK_USER_AGENT_PRESETS)
            .build()
        workOperations.enqueueUniquePeriodicWork(
            WORK_USER_AGENT_PRESETS,
            ExistingPeriodicWorkPolicy.KEEP,
            request,
        )
    }

    /** Schedules periodic feed/monitor notification sync or cancels pending jobs and clears notifications when disabled. */
    suspend fun scheduleOrCancelNotificationsSync(
        enabled: Boolean,
        frequencySec: Long,
        replace: Boolean = false,
    ) {
        val clampedSec = if (enabled) clampNotificationIntervalSec(frequencySec) else null
        if (clampedSec == null) {
            workOperations.cancelUniqueWork(WORK_NOTIFICATIONS)
            workOperations.cancelAllWorkByTag(WORK_NOTIFICATIONS)
            feedRepository.markAllAcknowledged(clock())
            notificationPresenter.cancelAll()
            return
        }

        val request = PeriodicWorkRequestBuilder<NotificationsWork>(
            clampedSec,
            TimeUnit.SECONDS,
        )
            .setConstraints(connectedNetworkConstraints())
            .addTag(WORK_NOTIFICATIONS)
            .build()
        val policy = if (replace) {
            ExistingPeriodicWorkPolicy.UPDATE
        } else {
            ExistingPeriodicWorkPolicy.KEEP
        }
        workOperations.enqueueUniquePeriodicWork(
            WORK_NOTIFICATIONS,
            policy,
            request,
        )
    }

    /** Enqueues a one-time [AssetDownloadWorker] without unique name or tag, honoring WorkManager's expedited/delay rule. */
    fun enqueueAssetDownload(
        assetsJsonUrl: String? = null,
        bundledAssetPath: String? = null,
        isExpedited: Boolean = false,
    ): UUID {
        val inputData = Data.Builder().apply {
            assetsJsonUrl?.trim()?.takeIf { it.isNotEmpty() }?.let {
                putString(AssetDownloadWorker.KEY_ASSETS_JSON_URL, it)
            }
            bundledAssetPath?.trim()?.takeIf { it.isNotEmpty() }?.let {
                putString(AssetDownloadWorker.KEY_BUNDLED_ASSET_PATH, it)
            }
        }.build()

        val config = assetDownloadRequestConfig(isExpedited)
        val builder = OneTimeWorkRequestBuilder<AssetDownloadWorker>()
            .setInputData(inputData)
            .setConstraints(connectedNetworkConstraints())
        // WorkManager rejects combining setExpedited(...) with setInitialDelay(...) at build time.
        if (config.expedited) {
            builder.setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
        } else if (config.initialDelayMinutes > 0L) {
            builder.setInitialDelay(config.initialDelayMinutes, TimeUnit.MINUTES)
        }

        val request = builder.build()
        workOperations.enqueue(request)
        return request.id
    }

    /** Schedules all `:main`-process startup periodic jobs using persisted notification preferences. */
    suspend fun scheduleStartupPeriodicWork() {
        if (isPhoenixProcess()) return
        scheduleContentBlockerSync()
        scheduleUserAgentPresetsSync()
        val enabled = prefsRepository.isFeedNotificationsEnabled()
        val frequencySec = prefsRepository.getNotificationsSyncFrequencySec()
        scheduleOrCancelNotificationsSync(
            enabled = enabled,
            frequencySec = frequencySec,
            replace = false,
        )
    }

    private fun connectedNetworkConstraints(): Constraints =
        Constraints.Builder()
            .setRequiredNetworkType(NetworkType.CONNECTED)
            .build()

    companion object {
        const val WORK_CONTENT_BLOCKER = "ContentBlockerFetcher"
        const val WORK_USER_AGENT_PRESETS = "UserAgentPresetsFetcher"
        const val WORK_NOTIFICATIONS = "NotificationsWork"
        const val PERIODIC_SYNC_INTERVAL_DAYS = 7L
        const val MIN_NOTIFICATION_INTERVAL_SEC = 900L
        const val ASSET_DOWNLOAD_DELAY_MINUTES = 1L

        /** Clamps [frequencySec] to WorkManager's 900s minimum, returning `null` when disabled (`<= 0`). */
        fun clampNotificationIntervalSec(frequencySec: Long): Long? =
            if (frequencySec <= 0L) {
                null
            } else {
                frequencySec.coerceAtLeast(MIN_NOTIFICATION_INTERVAL_SEC)
            }

        /** Computes mutually exclusive expedited vs delayed request parameters. */
        fun assetDownloadRequestConfig(isExpedited: Boolean): AssetDownloadRequestConfig =
            if (isExpedited) {
                AssetDownloadRequestConfig(expedited = true, initialDelayMinutes = 0L)
            } else {
                AssetDownloadRequestConfig(expedited = false, initialDelayMinutes = ASSET_DOWNLOAD_DELAY_MINUTES)
            }

        /** Returns `true` strictly for the `:main` [Sandbox.DEFAULT] profile. */
        fun shouldSchedulePeriodicWork(sandbox: Sandbox): Boolean = sandbox == Sandbox.DEFAULT

        /** Returns `true` only when [processName] is the primary [packageName] process (not `:phoenix` or a sandbox). */
        fun shouldSchedulePeriodicWork(processName: String, packageName: String): Boolean =
            !ProcessGuard.isPhoenixProcess(processName) && processName == packageName
    }
}
