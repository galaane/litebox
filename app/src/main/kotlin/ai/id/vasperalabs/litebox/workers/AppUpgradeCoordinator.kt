package ai.id.vasperalabs.litebox.workers

import ai.id.vasperalabs.litebox.core.database.LiteAppRepository
import ai.id.vasperalabs.litebox.core.model.DEFAULT_LITE_APP_KEY
import ai.id.vasperalabs.litebox.core.prefs.PrefsRepository
import ai.id.vasperalabs.litebox.core.prefs.StorageV2Migrator
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Result returned by [AppUpgradeCoordinator.handleAppUpgrade] summarizing version transitions. */
data class UpgradeResult(
    val previousVersion: Long,
    val currentVersion: Long,
    val upgraded: Boolean,
)

/**
 * Tracks installed `versionCode` transitions in `prefs.db`, emits debug diagnostics on change,
 * and runs idempotent one-time upgrade migrations.
 */
class AppUpgradeCoordinator(
    private val prefsRepository: PrefsRepository,
    private val debugLogger: (String) -> Unit = {},
    private val liteAppRepository: LiteAppRepository? = null,
    private val refreshBundledUserAgentsFn: (suspend () -> Boolean)? = null,
    private val storageV2Migrator: StorageV2Migrator? = null,
) {
    private val uaMigrationMutex = Mutex()

    /**
     * Compares stored `installed_version` against [currentVersionCode], persists updates, logs
     * transitions, and triggers best-effort storage v2 & bundled User-Agent upgrade migrations.
     */
    suspend fun handleAppUpgrade(currentVersionCode: Long): UpgradeResult {
        require(currentVersionCode >= 0L) { "currentVersionCode must be non-negative: $currentVersionCode" }
        val previousVersion = prefsRepository.getInstalledVersion()
        val upgraded = if (previousVersion != currentVersionCode) {
            prefsRepository.setInstalledVersion(currentVersionCode)
            debugLogger("lastVersion: $previousVersion; thisVersion: $currentVersionCode")
            currentVersionCode > previousVersion
        } else {
            false
        }
        try {
            migrateStorageV2IfNeeded()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // Upgrade tracking must remain reliable; v2 readers also retry migration lazily off Main thread.
        }
        try {
            migrateBundledUserAgentsIfNeeded()
        } catch (e: CancellationException) {
            throw e
        } catch (_: Throwable) {
            // Upgrade tracking must remain reliable even if best-effort UA migration fails; startup retries.
        }
        return UpgradeResult(
            previousVersion = previousVersion,
            currentVersion = currentVersionCode,
            upgraded = upgraded,
        )
    }

    /** Idempotently migrates legacy Track 2/3 JSON blobs from `prefs.db` into indexed `litebox.db` v2 tables. */
    suspend fun migrateStorageV2IfNeeded(): Boolean = storageV2Migrator?.migrateIfNeeded() ?: false

    /**
     * Runs idempotent bundled User-Agent catalog refreshes and v1.0.0 template migrations up to
     * [TARGET_UA_BUNDLED_MIGRATION_VERSION], returning `true` if migration executed and `false` if
     * already at target version or deferred due to bundled refresh failure.
     */
    suspend fun migrateBundledUserAgentsIfNeeded(): Boolean = uaMigrationMutex.withLock {
        if (prefsRepository.getUserAgentBundledMigrationVersion() >= TARGET_UA_BUNDLED_MIGRATION_VERSION) {
            return false
        }
        if (prefsRepository.getCustomUserAgentsUrl().isNullOrBlank()) {
            val refreshed = refreshBundledUserAgentsFn?.invoke()
            if (refreshed == false) {
                return false
            }
        }
        if (liteAppRepository != null) {
            val apps = (liteAppRepository.getAllLiteApps() +
                listOfNotNull(liteAppRepository.getByKey(DEFAULT_LITE_APP_KEY)))
                .distinctBy { it.key }
            for (app in apps) {
                val replacement = V1_BUNDLED_UA_MIGRATION_MAP[app.settings.userAgent] ?: continue
                liteAppRepository.updateSettings(
                    key = app.key,
                    settings = app.settings.copy(userAgent = replacement),
                )
            }
        }
        prefsRepository.setUserAgentBundledMigrationVersion(TARGET_UA_BUNDLED_MIGRATION_VERSION)
        true
    }

    companion object {
        const val TARGET_UA_BUNDLED_MIGRATION_VERSION: Long = 2L

        val V1_BUNDLED_UA_MIGRATION_MAP: Map<String, String> = mapOf(
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36" to
                "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/{CHROME_MAJOR}.0.0.0 Safari/537.36",
            "Mozilla/5.0 (X11; Linux x86_64; rv:133.0) Gecko/20100101 Firefox/133.0" to
                "Mozilla/5.0 (X11; Linux x86_64; rv:136.0) Gecko/20100101 Firefox/136.0",
            "Mozilla/5.0 (Linux; Android 15; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36" to
                "Mozilla/5.0 (Linux; Android 10; K) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/{CHROME_MAJOR}.0.0.0 Mobile Safari/537.36",
        )
    }
}
