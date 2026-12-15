package ai.id.vasperalabs.litebox.core.prefs

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToOneOrNull
import ai.id.vasperalabs.litebox.core.database.prefs.PrefsDatabase
import ai.id.vasperalabs.litebox.core.model.DayNightMode
import ai.id.vasperalabs.litebox.core.model.LiteAppsSortOrder
import ai.id.vasperalabs.litebox.core.model.LiteAppsViewMode
import ai.id.vasperalabs.litebox.core.model.ReaderColorTheme
import ai.id.vasperalabs.litebox.core.model.SandboxReaperConfig
import ai.id.vasperalabs.litebox.core.model.ToolbarPosition
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/** Repository owning typed runtime preferences, custom config URLs, and throttle state in `prefs.db`. */
class PrefsRepository(
    private val database: PrefsDatabase,
    private val legacyFallback: LegacyPrefsFallback? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val queries get() = database.prefQueries

    /** Returns whether feed notifications are enabled (default `true`). */
    suspend fun isFeedNotificationsEnabled(): Boolean =
        getBoolean(PrefsKeys.FEED_NOTIFICATIONS_ENABLED, LegacyPrefsKeys.FEED_NOTIFICATIONS_ENABLED, true)

    /** Persists whether feed notifications are enabled. */
    suspend fun setFeedNotificationsEnabled(enabled: Boolean) =
        setBoolean(PrefsKeys.FEED_NOTIFICATIONS_ENABLED, enabled)

    /** Emits updates to [PrefsKeys.FEED_NOTIFICATIONS_ENABLED]. */
    fun observeFeedNotificationsEnabled(): Flow<Boolean> =
        observeBoolean(PrefsKeys.FEED_NOTIFICATIONS_ENABLED, LegacyPrefsKeys.FEED_NOTIFICATIONS_ENABLED, true)

    /** Returns periodic notification sync frequency in seconds (default `10800L`). */
    suspend fun getNotificationsSyncFrequencySec(): Long =
        getLong(
            PrefsKeys.NOTIFICATIONS_SYNC_FREQUENCY_SEC,
            LegacyPrefsKeys.NOTIFICATIONS_SYNC_FREQUENCY_SEC,
            PrefsKeys.DEFAULT_NOTIFICATIONS_SYNC_FREQUENCY_SEC,
        )

    /** Persists periodic notification sync frequency in seconds. */
    suspend fun setNotificationsSyncFrequencySec(frequencySec: Long) =
        setLong(PrefsKeys.NOTIFICATIONS_SYNC_FREQUENCY_SEC, frequencySec)

    /** Emits updates to [PrefsKeys.NOTIFICATIONS_SYNC_FREQUENCY_SEC]. */
    fun observeNotificationsSyncFrequencySec(): Flow<Long> =
        observeLong(
            PrefsKeys.NOTIFICATIONS_SYNC_FREQUENCY_SEC,
            LegacyPrefsKeys.NOTIFICATIONS_SYNC_FREQUENCY_SEC,
            PrefsKeys.DEFAULT_NOTIFICATIONS_SYNC_FREQUENCY_SEC,
        )

    /** Returns whether downloaded files open automatically (default `true`). */
    suspend fun isOpenAfterDownloading(): Boolean =
        getBoolean(PrefsKeys.OPEN_AFTER_DOWNLOADING, LegacyPrefsKeys.OPEN_AFTER_DOWNLOADING, true)

    /** Persists whether downloaded files open automatically. */
    suspend fun setOpenAfterDownloading(enabled: Boolean) =
        setBoolean(PrefsKeys.OPEN_AFTER_DOWNLOADING, enabled)

    /** Returns whether home screen icons are created automatically (default `true`). */
    suspend fun isCreateHomeScreenIcons(): Boolean =
        getBoolean(PrefsKeys.CREATE_HOME_SCREEN_ICONS, LegacyPrefsKeys.CREATE_HOME_SCREEN_ICONS, true)

    /** Persists whether home screen icons are created automatically. */
    suspend fun setCreateHomeScreenIcons(enabled: Boolean) =
        setBoolean(PrefsKeys.CREATE_HOME_SCREEN_ICONS, enabled)

    /** Returns whether browser swipe gestures are enabled (default `false`). */
    suspend fun isGesturesEnabled(): Boolean =
        getBoolean(PrefsKeys.GESTURES_ENABLED, LegacyPrefsKeys.GESTURES_ENABLED, false)

    /** Persists whether browser swipe gestures are enabled. */
    suspend fun setGesturesEnabled(enabled: Boolean) =
        setBoolean(PrefsKeys.GESTURES_ENABLED, enabled)

    /** Returns the browser toolbar placement (default [ToolbarPosition.TOP]). */
    suspend fun getToolbarPosition(): ToolbarPosition =
        ToolbarPosition.fromWireValue(
            getString(PrefsKeys.TOOLBAR_POSITION, legacyKey = null, defaultValue = ToolbarPosition.TOP.wireValue),
        )

    /** Persists the browser toolbar placement. */
    suspend fun setToolbarPosition(position: ToolbarPosition) =
        setString(PrefsKeys.TOOLBAR_POSITION, position.wireValue)

    /** Returns whether URL tracking parameter stripping is enabled (default `false`). */
    suspend fun isTrackingProtectionEnabled(): Boolean =
        getBoolean(PrefsKeys.TRACKING_PROTECTION_ENABLED, LegacyPrefsKeys.TRACKING_PROTECTION_ENABLED, false)

    /** Persists whether URL tracking parameter stripping is enabled. */
    suspend fun setTrackingProtectionEnabled(enabled: Boolean) =
        setBoolean(PrefsKeys.TRACKING_PROTECTION_ENABLED, enabled)

    /** Emits updates to [PrefsKeys.TRACKING_PROTECTION_ENABLED]. */
    fun observeTrackingProtectionEnabled(): Flow<Boolean> =
        observeBoolean(PrefsKeys.TRACKING_PROTECTION_ENABLED, LegacyPrefsKeys.TRACKING_PROTECTION_ENABLED, false)

    /** Returns the default search engine query URL prefix (default `"https://google.com/search?q="`). */
    suspend fun getSearchQueryUrl(): String =
        getString(
            PrefsKeys.SEARCH_QUERY_URL,
            LegacyPrefsKeys.SEARCH_QUERY_URL,
            PrefsKeys.DEFAULT_SEARCH_QUERY_URL,
        )

    /** Persists the default search engine query URL prefix. */
    suspend fun setSearchQueryUrl(url: String) =
        setString(PrefsKeys.SEARCH_QUERY_URL, url)

    /** Emits updates to [PrefsKeys.SEARCH_QUERY_URL]. */
    fun observeSearchQueryUrl(): Flow<String> =
        observeString(
            PrefsKeys.SEARCH_QUERY_URL,
            LegacyPrefsKeys.SEARCH_QUERY_URL,
            PrefsKeys.DEFAULT_SEARCH_QUERY_URL,
        )

    /** Returns the cumulative count of stripped tracking URLs/parameters (default `0L`). */
    suspend fun getTrackingUrlsRemovedCount(): Long =
        getLong(PrefsKeys.TRACKING_URLS_REMOVED_COUNT, LegacyPrefsKeys.TRACKING_URLS_REMOVED_COUNT, 0L)

    /** Emits updates to [PrefsKeys.TRACKING_URLS_REMOVED_COUNT]. */
    fun observeTrackingUrlsRemovedCount(): Flow<Long> =
        observeLong(PrefsKeys.TRACKING_URLS_REMOVED_COUNT, LegacyPrefsKeys.TRACKING_URLS_REMOVED_COUNT, 0L)

    /** Atomically adds non-negative [delta] to the stripped tracking counter inside one transaction. */
    suspend fun incrementTrackingUrlsRemovedCount(delta: Long): Long = withContext(ioDispatcher) {
        require(delta >= 0L) { "delta must be non-negative, was $delta" }
        database.transactionWithResult {
            val current = readLongLocked(
                key = PrefsKeys.TRACKING_URLS_REMOVED_COUNT,
                legacyKey = LegacyPrefsKeys.TRACKING_URLS_REMOVED_COUNT,
                defaultValue = 0L,
            )
            val updated = current + delta
            queries.upsert(PrefsKeys.TRACKING_URLS_REMOVED_COUNT, updated.toString())
            updated
        }
    }

    /** Returns the configured app dark mode (default [DayNightMode.SYSTEM]). */
    suspend fun getDarkMode(): DayNightMode =
        parseDayNightMode(
            getString(PrefsKeys.DARK_MODE, LegacyPrefsKeys.DARK_MODE, DayNightMode.SYSTEM.toWireValue()),
        )

    /** Persists the configured app dark mode. */
    suspend fun setDarkMode(mode: DayNightMode) =
        setString(PrefsKeys.DARK_MODE, mode.toWireValue())

    /** Emits updates to the configured app dark mode (default [DayNightMode.SYSTEM]). */
    fun observeDarkMode(): Flow<DayNightMode> =
        observeString(PrefsKeys.DARK_MODE, LegacyPrefsKeys.DARK_MODE, DayNightMode.SYSTEM.toWireValue())
            .map(::parseDayNightMode)
            .distinctUntilChanged()

    /** Returns Reader Mode text zoom percentage (default `100L`). */
    suspend fun getReaderTextZoomPercent(): Long =
        getLong(
            PrefsKeys.READER_TEXT_ZOOM_PERCENT,
            LegacyPrefsKeys.READER_TEXT_ZOOM_PERCENT,
            PrefsKeys.DEFAULT_READER_TEXT_ZOOM_PERCENT,
        )

    /** Persists Reader Mode text zoom percentage. */
    suspend fun setReaderTextZoomPercent(zoomPercent: Long) =
        setLong(PrefsKeys.READER_TEXT_ZOOM_PERCENT, zoomPercent)

    /** Returns Reader Mode color theme (default [ReaderColorTheme.DARK]). */
    suspend fun getReaderColor(): ReaderColorTheme =
        ReaderColorTheme.fromWireValue(
            getString(PrefsKeys.READER_COLOR, LegacyPrefsKeys.READER_COLOR, ReaderColorTheme.DARK.wireValue),
        )

    /** Persists Reader Mode color theme. */
    suspend fun setReaderColor(theme: ReaderColorTheme) =
        setString(PrefsKeys.READER_COLOR, theme.wireValue)

    /** Returns the optional Reader Mode custom font file path, or `null`. */
    suspend fun getReaderFontFile(): String? =
        getNullableString(PrefsKeys.READER_FONT_FILE)

    /** Persists or clears (`null`) the Reader Mode custom font file path. */
    suspend fun setReaderFontFile(fontFilePath: String?) =
        setNullableString(PrefsKeys.READER_FONT_FILE, fontFilePath)

    /** Returns the home Lite-Apps layout mode (default [LiteAppsViewMode.LIST]). */
    suspend fun getLiteAppsViewMode(): LiteAppsViewMode =
        LiteAppsViewMode.fromWireValue(
            getString(PrefsKeys.LITE_APPS_VIEW, LegacyPrefsKeys.LITE_APPS_VIEW, LiteAppsViewMode.LIST.wireValue),
        )

    /** Persists the home Lite-Apps layout mode. */
    suspend fun setLiteAppsViewMode(viewMode: LiteAppsViewMode) =
        setString(PrefsKeys.LITE_APPS_VIEW, viewMode.wireValue)

    /** Returns the home Lite-Apps sort order (default [LiteAppsSortOrder.MANUAL]). */
    suspend fun getLiteAppsSortOrder(): LiteAppsSortOrder =
        LiteAppsSortOrder.fromWireValue(
            getString(PrefsKeys.LITE_APPS_SORT_ORDER, legacyKey = null, defaultValue = LiteAppsSortOrder.MANUAL.wireValue),
        )

    /** Persists the home Lite-Apps sort order. */
    suspend fun setLiteAppsSortOrder(order: LiteAppsSortOrder) =
        setString(PrefsKeys.LITE_APPS_SORT_ORDER, order.wireValue)

    /** Returns whether UserScripts UI controls are visible (default `true`). */
    suspend fun isUserscriptsVisible(): Boolean =
        getBoolean(PrefsKeys.USERSCRIPTS_VISIBLE, LegacyPrefsKeys.USERSCRIPTS_VISIBLE, true)

    /** Persists whether UserScripts UI controls are visible. */
    suspend fun setUserscriptsVisible(visible: Boolean) =
        setBoolean(PrefsKeys.USERSCRIPTS_VISIBLE, visible)

    /** Returns the epoch ms timestamp of the last content-blocker sync (default `0L`). */
    suspend fun getContentBlockerLastFetchedMs(): Long =
        getLong(PrefsKeys.CONTENT_BLOCKER_LAST_FETCHED_MS, LegacyPrefsKeys.CONTENT_BLOCKER_LAST_FETCHED_MS, 0L)

    /** Persists the epoch ms timestamp of the last content-blocker sync. */
    suspend fun setContentBlockerLastFetchedMs(timestampMs: Long) =
        setLong(PrefsKeys.CONTENT_BLOCKER_LAST_FETCHED_MS, timestampMs)

    /** Returns the epoch ms timestamp of the last User-Agent preset sync (default `0L`). */
    suspend fun getUserAgentPresetsLastSyncedMs(): Long =
        getLong(PrefsKeys.USER_AGENT_PRESETS_LAST_SYNCED_MS, legacyKey = null, defaultValue = 0L)

    /** Persists the epoch ms timestamp of the last User-Agent preset sync. */
    suspend fun setUserAgentPresetsLastSyncedMs(timestampMs: Long) =
        setLong(PrefsKeys.USER_AGENT_PRESETS_LAST_SYNCED_MS, timestampMs)

    /** Returns the completed bundled User-Agent upgrade migration version (default `0L`). */
    suspend fun getUserAgentBundledMigrationVersion(): Long =
        getLong(PrefsKeys.UA_BUNDLED_MIGRATION_VERSION, legacyKey = null, defaultValue = 0L)

    /** Persists the completed bundled User-Agent upgrade migration version. */
    suspend fun setUserAgentBundledMigrationVersion(version: Long) =
        setLong(PrefsKeys.UA_BUNDLED_MIGRATION_VERSION, version)

    /** Returns whether automatic OAuth User-Agent compatibility is enabled (default `true`). */
    suspend fun isOAuthUaCompatEnabled(): Boolean =
        getBoolean(PrefsKeys.OAUTH_UA_COMPAT_ENABLED, legacyKey = null, defaultValue = true)

    /** Persists whether automatic OAuth User-Agent compatibility is enabled. */
    suspend fun setOAuthUaCompatEnabled(enabled: Boolean) =
        setBoolean(PrefsKeys.OAUTH_UA_COMPAT_ENABLED, enabled)

    /** Emits updates to [PrefsKeys.OAUTH_UA_COMPAT_ENABLED]. */
    fun observeOAuthUaCompatEnabled(): Flow<Boolean> =
        observeBoolean(PrefsKeys.OAUTH_UA_COMPAT_ENABLED, legacyKey = null, defaultValue = true)

    /** Returns the normalized maximum concurrent colored sandbox process cap (default `4`). */
    suspend fun getSandboxMaxConcurrentProcesses(): Int {
        val raw = getLong(
            PrefsKeys.SANDBOX_MAX_CONCURRENT_PROCESSES,
            legacyKey = null,
            defaultValue = PrefsKeys.DEFAULT_SANDBOX_MAX_CONCURRENT_PROCESSES.toLong(),
        )
        return SandboxReaperConfig.normalizeMaxConcurrentProcesses(
            raw.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt(),
        )
    }

    /** Persists the normalized maximum concurrent colored sandbox process cap. */
    suspend fun setSandboxMaxConcurrentProcesses(limit: Int) =
        setLong(
            PrefsKeys.SANDBOX_MAX_CONCURRENT_PROCESSES,
            SandboxReaperConfig.normalizeMaxConcurrentProcesses(limit).toLong(),
        )

    /** Returns the normalized idle timeout in minutes for background colored sandboxes (default `30`). */
    suspend fun getSandboxIdleTimeoutMinutes(): Int {
        val raw = getLong(
            PrefsKeys.SANDBOX_IDLE_TIMEOUT_MINUTES,
            legacyKey = null,
            defaultValue = PrefsKeys.DEFAULT_SANDBOX_IDLE_TIMEOUT_MINUTES.toLong(),
        )
        return SandboxReaperConfig.normalizeIdleTimeoutMinutes(
            raw.coerceIn(Int.MIN_VALUE.toLong(), Int.MAX_VALUE.toLong()).toInt(),
        )
    }

    /** Persists the normalized idle timeout in minutes for background colored sandboxes. */
    suspend fun setSandboxIdleTimeoutMinutes(minutes: Int) =
        setLong(
            PrefsKeys.SANDBOX_IDLE_TIMEOUT_MINUTES,
            SandboxReaperConfig.normalizeIdleTimeoutMinutes(minutes).toLong(),
        )

    /** Returns the last recorded app `versionCode` (default `0L`). */
    suspend fun getInstalledVersion(): Long =
        getLong(PrefsKeys.INSTALLED_VERSION, LegacyPrefsKeys.INSTALLED_VERSION, 0L)

    /** Persists the installed app `versionCode`. */
    suspend fun setInstalledVersion(versionCode: Long) =
        setLong(PrefsKeys.INSTALLED_VERSION, versionCode)

    /** Returns the epoch ms timestamp when terms were agreed (default `0L`). */
    suspend fun getTermsOfUseAgreedMs(): Long =
        getLong(PrefsKeys.TERMS_OF_USE_AGREED_MS, LegacyPrefsKeys.TERMS_OF_USE_AGREED_MS, 0L)

    /** Persists the epoch ms timestamp when terms were agreed. */
    suspend fun setTermsOfUseAgreedMs(timestampMs: Long) =
        setLong(PrefsKeys.TERMS_OF_USE_AGREED_MS, timestampMs)

    /** Returns the cumulative launch count (default `0L`). */
    suspend fun getTimesLaunched(): Long =
        getLong(PrefsKeys.TIMES_LAUNCHED, LegacyPrefsKeys.TIMES_LAUNCHED, 0L)

    /** Atomically increments and returns the cumulative launch count inside one transaction. */
    suspend fun incrementTimesLaunched(): Long = withContext(ioDispatcher) {
        database.transactionWithResult {
            val current = readLongLocked(
                key = PrefsKeys.TIMES_LAUNCHED,
                legacyKey = LegacyPrefsKeys.TIMES_LAUNCHED,
                defaultValue = 0L,
            )
            val updated = current + 1L
            queries.upsert(PrefsKeys.TIMES_LAUNCHED, updated.toString())
            updated
        }
    }

    /** Returns the optional custom content-blockers catalog URL, or `null` for bundled defaults. */
    suspend fun getCustomContentBlockersUrl(): String? =
        getNullableString(PrefsKeys.CUSTOM_CONTENT_BLOCKERS_URL)

    /** Sets or clears (`null`) the optional custom content-blockers catalog URL. */
    suspend fun setCustomContentBlockersUrl(url: String?) =
        setNullableString(PrefsKeys.CUSTOM_CONTENT_BLOCKERS_URL, url)

    /** Returns the optional custom User-Agent presets JSON URL, or `null` for bundled defaults. */
    suspend fun getCustomUserAgentsUrl(): String? =
        getNullableString(PrefsKeys.CUSTOM_USER_AGENTS_URL)

    /** Sets or clears (`null`) the optional custom User-Agent presets JSON URL. */
    suspend fun setCustomUserAgentsUrl(url: String?) =
        setNullableString(PrefsKeys.CUSTOM_USER_AGENTS_URL, url)

    /** Returns the optional custom OAuth hosts JSON URL, or `null` for bundled defaults. */
    suspend fun getCustomOAuthHostsUrl(): String? =
        getNullableString(PrefsKeys.CUSTOM_OAUTH_HOSTS_URL)

    /** Sets or clears (`null`) the optional custom OAuth hosts JSON URL. */
    suspend fun setCustomOAuthHostsUrl(url: String?) =
        setNullableString(PrefsKeys.CUSTOM_OAUTH_HOSTS_URL, url)

    /** Returns the optional custom Lite-Apps library catalog JSON URL, or `null` for bundled defaults. */
    suspend fun getCustomLiteAppsLibraryUrl(): String? =
        getNullableString(PrefsKeys.CUSTOM_LITEAPPS_LIBRARY_URL)

    /** Sets or clears (`null`) the optional custom Lite-Apps library catalog JSON URL. */
    suspend fun setCustomLiteAppsLibraryUrl(url: String?) =
        setNullableString(PrefsKeys.CUSTOM_LITEAPPS_LIBRARY_URL, url)

    /** Returns the optional custom UserScripts library catalog JSON URL, or `null` for bundled defaults. */
    suspend fun getCustomUserScriptsLibraryUrl(): String? =
        getNullableString(PrefsKeys.CUSTOM_USERSCRIPTS_LIBRARY_URL)

    /** Sets or clears (`null`) the optional custom UserScripts library catalog JSON URL. */
    suspend fun setCustomUserScriptsLibraryUrl(url: String?) =
        setNullableString(PrefsKeys.CUSTOM_USERSCRIPTS_LIBRARY_URL, url)

    /** Returns whether the throttled prompt [id] was dismissed permanently by the user. */
    suspend fun isThrottleDisabled(id: String): Boolean =
        getBoolean(PrefsKeys.throttleDisabledByUserKey(id), legacyKey = null, defaultValue = false)

    /** Persists whether the throttled prompt [id] is disabled by the user. */
    suspend fun setThrottleDisabled(id: String, disabled: Boolean) =
        setBoolean(PrefsKeys.throttleDisabledByUserKey(id), disabled)

    /** Clears persisted tooltip throttle keys so tooltips can appear again. */
    suspend fun resetTooltips() {
        deleteByPrefix(PrefsKeys.throttlePrefix(PrefsKeys.THROTTLE_TOOLTIPS))
    }

    /** Clears all persisted `throttle.*` warning/prompt keys. */
    suspend fun resetWarnings() {
        deleteByPrefix(PrefsKeys.THROTTLE_PREFIX)
    }

    /** Deletes all preference keys starting literally with [prefix], escaping SQL `LIKE` wildcards. */
    internal suspend fun deleteByPrefix(prefix: String) {
        withContext(ioDispatcher) {
            require(prefix.isNotEmpty()) { "Prefix must not be empty" }
            queries.deleteByPrefix(escapeLikePrefix(prefix))
        }
    }

    private suspend fun getBoolean(key: String, legacyKey: String?, defaultValue: Boolean): Boolean =
        withContext(ioDispatcher) {
            readBooleanWithFallback(key, legacyKey, defaultValue)
        }

    private suspend fun setBoolean(key: String, value: Boolean) {
        withContext(ioDispatcher) {
            queries.upsert(key, encodeBoolean(value))
        }
    }

    private fun observeBoolean(key: String, legacyKey: String?, defaultValue: Boolean): Flow<Boolean> =
        queries.getByKey(key)
            .asFlow()
            .mapToOneOrNull(ioDispatcher)
            .map { row ->
                if (row != null) {
                    decodeBoolean(row.value_, defaultValue)
                } else {
                    readBooleanWithFallback(key, legacyKey, defaultValue)
                }
            }
            .flowOn(ioDispatcher)
            .distinctUntilChanged()

    private suspend fun getLong(key: String, legacyKey: String?, defaultValue: Long): Long =
        withContext(ioDispatcher) {
            readLongWithFallback(key, legacyKey, defaultValue)
        }

    private suspend fun setLong(key: String, value: Long) {
        withContext(ioDispatcher) {
            queries.upsert(key, value.toString())
        }
    }

    private fun observeLong(key: String, legacyKey: String?, defaultValue: Long): Flow<Long> =
        queries.getByKey(key)
            .asFlow()
            .mapToOneOrNull(ioDispatcher)
            .map { row ->
                if (row != null) {
                    row.value_?.toLongOrNull() ?: defaultValue
                } else {
                    readLongWithFallback(key, legacyKey, defaultValue)
                }
            }
            .flowOn(ioDispatcher)
            .distinctUntilChanged()

    private suspend fun getString(key: String, legacyKey: String?, defaultValue: String): String =
        withContext(ioDispatcher) {
            readStringWithFallback(key, legacyKey, defaultValue)
        }

    private suspend fun setString(key: String, value: String) {
        withContext(ioDispatcher) {
            queries.upsert(key, value)
        }
    }

    private fun observeString(key: String, legacyKey: String?, defaultValue: String): Flow<String> =
        queries.getByKey(key)
            .asFlow()
            .mapToOneOrNull(ioDispatcher)
            .map { row ->
                if (row != null) {
                    row.value_ ?: defaultValue
                } else {
                    readStringWithFallback(key, legacyKey, defaultValue)
                }
            }
            .flowOn(ioDispatcher)
            .distinctUntilChanged()

    private fun readStringWithFallback(key: String, legacyKey: String?, defaultValue: String): String {
        val existing = queries.getByKey(key).executeAsOneOrNull()
        if (existing != null) {
            return existing.value_ ?: defaultValue
        }
        if (legacyFallback == null || legacyKey == null) {
            return defaultValue
        }
        return database.transactionWithResult {
            val rechecked = queries.getByKey(key).executeAsOneOrNull()
            if (rechecked != null) {
                rechecked.value_ ?: defaultValue
            } else {
                val migrated = legacyFallback.getString(legacyKey)
                if (migrated != null) {
                    queries.upsert(key, migrated)
                    migrated
                } else {
                    defaultValue
                }
            }
        }
    }

    private suspend fun getNullableString(key: String): String? = withContext(ioDispatcher) {
        queries.getByKey(key).executeAsOneOrNull()?.value_
    }

    private suspend fun setNullableString(key: String, value: String?) {
        withContext(ioDispatcher) {
            if (value == null) {
                queries.deleteByKey(key)
            } else {
                queries.upsert(key, value)
            }
        }
    }

    private fun readBooleanWithFallback(key: String, legacyKey: String?, defaultValue: Boolean): Boolean {
        val existing = queries.getByKey(key).executeAsOneOrNull()
        if (existing != null) {
            return decodeBoolean(existing.value_, defaultValue)
        }
        if (legacyFallback == null || legacyKey == null) {
            return defaultValue
        }
        return database.transactionWithResult {
            val rechecked = queries.getByKey(key).executeAsOneOrNull()
            if (rechecked != null) {
                decodeBoolean(rechecked.value_, defaultValue)
            } else {
                val migrated = legacyFallback.getBoolean(legacyKey)
                if (migrated != null) {
                    queries.upsert(key, encodeBoolean(migrated))
                    migrated
                } else {
                    defaultValue
                }
            }
        }
    }

    private fun readLongWithFallback(key: String, legacyKey: String?, defaultValue: Long): Long {
        val existing = queries.getByKey(key).executeAsOneOrNull()
        if (existing != null) {
            return existing.value_?.toLongOrNull() ?: defaultValue
        }
        if (legacyFallback == null || legacyKey == null) {
            return defaultValue
        }
        return database.transactionWithResult {
            readLongLocked(key, legacyKey, defaultValue)
        }
    }

    private fun readLongLocked(key: String, legacyKey: String?, defaultValue: Long): Long {
        val existing = queries.getByKey(key).executeAsOneOrNull()
        if (existing != null) {
            return existing.value_?.toLongOrNull() ?: defaultValue
        }
        if (legacyFallback != null && legacyKey != null) {
            val migrated = legacyFallback.getLong(legacyKey)
            if (migrated != null) {
                queries.upsert(key, migrated.toString())
                return migrated
            }
        }
        return defaultValue
    }

    private fun encodeBoolean(value: Boolean): String = if (value) "1" else "0"

    private fun decodeBoolean(raw: String?, defaultValue: Boolean): Boolean =
        when (raw) {
            "1" -> true
            "0" -> false
            else -> defaultValue
        }

    private fun escapeLikePrefix(prefix: String): String = buildString(prefix.length + 1) {
        for (ch in prefix) {
            if (ch == '\\' || ch == '%' || ch == '_') {
                append('\\')
            }
            append(ch)
        }
        append('%')
    }

    private fun DayNightMode.toWireValue(): String = name.lowercase()

    private fun parseDayNightMode(raw: String?): DayNightMode {
        val trimmed = raw?.trim() ?: return DayNightMode.SYSTEM
        return DayNightMode.entries.firstOrNull { it.name.equals(trimmed, ignoreCase = true) }
            ?: DayNightMode.SYSTEM
    }

    companion object {
        /** Valid periodic sync intervals in seconds (`-1L` disables periodic sync). */
        val VALID_SYNC_FREQUENCIES_SEC: List<Long> = PrefsKeys.VALID_SYNC_FREQUENCIES_SEC
    }
}
