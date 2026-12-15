package ai.id.vasperalabs.litebox.infra

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import ai.id.vasperalabs.litebox.BuildConfig
import ai.id.vasperalabs.litebox.LiteBoxApplication
import ai.id.vasperalabs.litebox.core.rustbridge.ProcessGuard
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Handles `ACTION_MY_PACKAGE_REPLACED` broadcasts to record `installed_version` upgrades in `prefs.db`. */
class AppPackageReplacedReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        if (ProcessGuard.isCurrentProcessPhoenix()) return

        val app = context.applicationContext as? LiteBoxApplication ?: return
        val pendingResult = goAsync() ?: return
        app.applicationScope.launch(Dispatchers.IO) {
            try {
                withTimeoutOrNull(UPGRADE_TIMEOUT_MS) {
                    app.appContainer.appUpgradeCoordinator.handleAppUpgrade(
                        currentVersionCode = BuildConfig.VERSION_CODE.toLong(),
                    )
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Throwable) {
                // Upgrade tracking is best-effort and must never crash the broadcast receiver.
            } finally {
                pendingResult.finish()
            }
        }
    }

    private companion object {
        const val UPGRADE_TIMEOUT_MS = 8_000L
    }
}
