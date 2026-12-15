package ai.id.vasperalabs.litebox

import android.app.ActivityManager
import android.service.quicksettings.Tile
import android.service.quicksettings.TileService
import ai.id.vasperalabs.litebox.core.rustbridge.ProcessGuard
import ai.id.vasperalabs.litebox.routing.SandboxActivityMapper

/** Quick Settings tile reporting active browser/sandbox tasks and closing all active Lite-App tasks on tap. */
class QuickSettingsTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        if (ProcessGuard.isCurrentProcessPhoenix()) return
        refreshTileState()
    }

    override fun onClick() {
        super.onClick()
        if (ProcessGuard.isCurrentProcessPhoenix()) return
        val activityManager = getSystemService(ActivityManager::class.java)
        if (activityManager != null) {
            SandboxActivityMapper.closeActiveBrowserTasks(activityManager)
        }
        updateTile(activeCount = 0)
    }

    private fun refreshTileState() {
        val activityManager = getSystemService(ActivityManager::class.java)
        val activeCount = if (activityManager != null) {
            SandboxActivityMapper.countActiveBrowserTasks(activityManager)
        } else {
            0
        }
        updateTile(activeCount)
    }

    private fun updateTile(activeCount: Int) {
        val tile = qsTile ?: return
        if (activeCount > 0) {
            tile.state = Tile.STATE_ACTIVE
            tile.subtitle = resources.getQuantityString(
                R.plurals.active_lite_apps_count,
                activeCount,
                activeCount,
            )
        } else {
            tile.state = Tile.STATE_INACTIVE
            tile.subtitle = getString(R.string.no_active_lite_apps)
        }
        tile.updateTile()
    }
}
