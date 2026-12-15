package ai.id.vasperalabs.litebox.admin

import android.app.Activity
import android.app.role.RoleManager
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.view.autofill.AutofillManager
import androidx.core.net.toUri
import androidx.work.WorkInfo
import androidx.work.WorkManager
import ai.id.vasperalabs.litebox.core.model.LiteApp
import ai.id.vasperalabs.litebox.feature.admin.BrowserRoleGateway
import ai.id.vasperalabs.litebox.feature.admin.ManualFeedSyncResult
import ai.id.vasperalabs.litebox.feature.admin.PeriodicWorkStatusUi
import ai.id.vasperalabs.litebox.feature.admin.PinShortcutOutcome
import ai.id.vasperalabs.litebox.feature.admin.ShortcutPinGateway
import ai.id.vasperalabs.litebox.feature.admin.WorkScheduleGateway
import ai.id.vasperalabs.litebox.feature.shortcuts.AppShortcutsHelper
import ai.id.vasperalabs.litebox.feature.shortcuts.PinShortcutResult
import ai.id.vasperalabs.litebox.workers.FeedSyncCoordinator
import ai.id.vasperalabs.litebox.workers.FeedSyncOutcome
import ai.id.vasperalabs.litebox.workers.WorkScheduler
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.lang.ref.WeakReference

/**
 * Android [BrowserRoleGateway] delegating Activity-bound launchers (`ROLE_BROWSER` and Autofill
 * settings) through an updated weak host reference so ViewModels never leak `AdminActivity`.
 */
class AndroidBrowserRoleGateway(
    context: Context,
) : BrowserRoleGateway {
    private val appContext: Context = context.applicationContext ?: context

    @Volatile
    private var hostActivityRef: WeakReference<Activity>? = null

    @Volatile
    private var launchRoleIntentFn: ((Intent) -> Boolean)? = null

    /** Binds the currently active foreground host [activity] and its role-request launcher. */
    fun attachHost(activity: Activity, launchRoleIntent: (Intent) -> Boolean) {
        hostActivityRef = WeakReference(activity)
        launchRoleIntentFn = launchRoleIntent
    }

    /** Clears Activity references when the host `AdminActivity` is destroyed. */
    fun detachHost(activity: Activity) {
        if (hostActivityRef?.get() === activity) {
            hostActivityRef = null
            launchRoleIntentFn = null
        }
    }

    override fun isDefaultBrowser(): Boolean {
        val roleManager = appContext.getSystemService(RoleManager::class.java)
        if (roleManager != null && runCatching { roleManager.isRoleAvailable(RoleManager.ROLE_BROWSER) }.getOrDefault(false)) {
            return runCatching { roleManager.isRoleHeld(RoleManager.ROLE_BROWSER) }.getOrDefault(false)
        }
        val browserIntent = Intent(Intent.ACTION_VIEW, "https://example.com".toUri()).apply {
            addCategory(Intent.CATEGORY_BROWSABLE)
        }
        val resolved = runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.packageManager.resolveActivity(
                    browserIntent,
                    PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()),
                )
            } else {
                @Suppress("DEPRECATION")
                appContext.packageManager.resolveActivity(browserIntent, PackageManager.MATCH_DEFAULT_ONLY)
            }
        }.getOrNull()
        return resolved?.activityInfo?.packageName == appContext.packageName
    }

    override fun canRequestDefaultBrowserRole(): Boolean {
        val roleManager = appContext.getSystemService(RoleManager::class.java)
        val roleAvailable = roleManager != null &&
            runCatching { roleManager.isRoleAvailable(RoleManager.ROLE_BROWSER) }.getOrDefault(false)
        if (roleAvailable) return true
        val fallbackIntent = Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS)
        return resolveActivityExists(fallbackIntent)
    }

    override fun requestDefaultBrowserRole(): Boolean {
        val roleManager = appContext.getSystemService(RoleManager::class.java)
        if (roleManager != null && runCatching { roleManager.isRoleAvailable(RoleManager.ROLE_BROWSER) }.getOrDefault(false)) {
            val roleIntent = runCatching {
                roleManager.createRequestRoleIntent(RoleManager.ROLE_BROWSER)
            }.getOrNull()
            if (roleIntent != null && launchRoleIntentFn?.invoke(roleIntent) == true) {
                return true
            }
        }
        return startSettingsIntent(Intent(Settings.ACTION_MANAGE_DEFAULT_APPS_SETTINGS))
    }

    override fun isAutofillSupported(): Boolean {
        val autofillManager = appContext.getSystemService(AutofillManager::class.java) ?: return false
        return runCatching { autofillManager.isAutofillSupported }.getOrDefault(false)
    }

    override fun openAutofillSettings(): Boolean {
        if (!isAutofillSupported()) return false
        val packageIntent = Intent(Settings.ACTION_REQUEST_SET_AUTOFILL_SERVICE).apply {
            data = Uri.fromParts("package", appContext.packageName, null)
        }
        if (startSettingsIntent(packageIntent)) return true
        return startSettingsIntent(Intent(Settings.ACTION_REQUEST_SET_AUTOFILL_SERVICE))
    }

    private fun startSettingsIntent(intent: Intent): Boolean {
        val hostActivity = hostActivityRef?.get()
        return try {
            if (hostActivity != null) {
                hostActivity.startActivity(intent)
            } else {
                intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                appContext.startActivity(intent)
            }
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: SecurityException) {
            false
        } catch (_: RuntimeException) {
            false
        }
    }

    private fun resolveActivityExists(intent: Intent): Boolean = runCatching {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            appContext.packageManager.resolveActivity(
                intent,
                PackageManager.ResolveInfoFlags.of(PackageManager.MATCH_DEFAULT_ONLY.toLong()),
            ) != null
        } else {
            @Suppress("DEPRECATION")
            appContext.packageManager.resolveActivity(intent, PackageManager.MATCH_DEFAULT_ONLY) != null
        }
    }.getOrDefault(false)
}

/** Android [ShortcutPinGateway] delegating launcher shortcut pinning to [AppShortcutsHelper]. */
class AndroidShortcutPinGateway(
    context: Context,
    private val appShortcutsHelper: AppShortcutsHelper,
) : ShortcutPinGateway {
    private val appContext: Context = context.applicationContext ?: context

    override suspend fun requestPinShortcut(liteApp: LiteApp): PinShortcutOutcome = try {
        when (appShortcutsHelper.requestPinShortcut(appContext, liteApp)) {
            PinShortcutResult.Requested -> PinShortcutOutcome.REQUESTED
            PinShortcutResult.Unsupported -> PinShortcutOutcome.UNSUPPORTED
            is PinShortcutResult.Failed -> PinShortcutOutcome.FAILED
        }
    } catch (ce: CancellationException) {
        throw ce
    } catch (_: Throwable) {
        PinShortcutOutcome.FAILED
    }
}

/** Android [WorkScheduleGateway] backed by [WorkScheduler], [FeedSyncCoordinator], and [WorkManager]. */
class AndroidWorkScheduleGateway(
    context: Context,
    private val workScheduler: WorkScheduler,
    private val feedSyncCoordinator: FeedSyncCoordinator,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : WorkScheduleGateway {
    private val appContext: Context = context.applicationContext ?: context

    override suspend fun rescheduleNotifications(enabled: Boolean, frequencySec: Long) {
        withContext(ioDispatcher) {
            workScheduler.scheduleOrCancelNotificationsSync(
                enabled = enabled,
                frequencySec = frequencySec,
                replace = true,
            )
        }
    }

    override suspend fun triggerManualFeedSync(): ManualFeedSyncResult = withContext(ioDispatcher) {
        try {
            when (val outcome = feedSyncCoordinator.sync()) {
                FeedSyncOutcome.Disabled -> ManualFeedSyncResult.Disabled
                FeedSyncOutcome.AlreadyRunning -> ManualFeedSyncResult.AlreadyRunning
                is FeedSyncOutcome.Completed -> ManualFeedSyncResult.Completed(
                    insertedCount = outcome.insertedCount,
                    notifiedCount = outcome.notifiedCount,
                )
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            ManualFeedSyncResult.Failed(t.message ?: t::class.simpleName ?: "Feed sync failed")
        }
    }

    override suspend fun getPeriodicWorkSummaries(): List<PeriodicWorkStatusUi> = withContext(ioDispatcher) {
        val workManager = runCatching { WorkManager.getInstance(appContext) }.getOrNull()
            ?: return@withContext emptyList()
        PERIODIC_WORK_NAMES.map { workName ->
            val stateLabel = runCatching {
                val infos = workManager.getWorkInfosForUniqueWork(workName).get()
                formatWorkInfosState(infos)
            }.getOrDefault(STATE_UNAVAILABLE)
            PeriodicWorkStatusUi(
                workName = workName,
                stateLabel = stateLabel,
            )
        }
    }

    internal companion object {
        private val PERIODIC_WORK_NAMES = listOf(
            WorkScheduler.WORK_CONTENT_BLOCKER,
            WorkScheduler.WORK_USER_AGENT_PRESETS,
            WorkScheduler.WORK_NOTIFICATIONS,
        )
        private const val STATE_NOT_SCHEDULED = "NOT_SCHEDULED"
        private const val STATE_UNAVAILABLE = "UNAVAILABLE"

        internal fun formatWorkInfosState(infos: List<WorkInfo>?): String {
            if (infos.isNullOrEmpty()) return STATE_NOT_SCHEDULED
            val active = infos.firstOrNull { !it.state.isFinished } ?: infos.first()
            return active.state.name
        }
    }
}
