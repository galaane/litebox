package ai.id.vasperalabs.litebox.core.prefs

import android.content.SharedPreferences

/** Optional read-only source for lazy one-time migration from legacy `SharedPreferences` into `prefs.db`. */
interface LegacyPrefsFallback {
    /** Returns the legacy boolean value for [legacyKey], or `null` if absent or unparseable. */
    fun getBoolean(legacyKey: String): Boolean?

    /** Returns the legacy long value for [legacyKey], or `null` if absent or unparseable. */
    fun getLong(legacyKey: String): Long?

    /** Returns the legacy string value for [legacyKey], or `null` if absent. */
    fun getString(legacyKey: String): String?
}

/** Legacy XML `SharedPreferences` key names mapped to `prefs.db` entries. */
internal object LegacyPrefsKeys {
    const val FEED_NOTIFICATIONS_ENABLED: String = "NOTIFICATIONS_FROM_FEEDS"
    const val NOTIFICATIONS_SYNC_FREQUENCY_SEC: String = "NOTIFICATIONS_SYNC_FREQUENCY_SEC"
    const val OPEN_AFTER_DOWNLOADING: String = "open_after_downloading"
    const val CREATE_HOME_SCREEN_ICONS: String = "CREATE_HOME_SCREEN_ICONS"
    const val GESTURES_ENABLED: String = "pref_gestures_enabled"
    const val TRACKING_PROTECTION_ENABLED: String = "pref_tracking_protection"
    const val SEARCH_QUERY_URL: String = "search_query_url"
    const val TRACKING_URLS_REMOVED_COUNT: String = "tracking_urls_removed_count"
    const val DARK_MODE: String = "dark_mode"
    const val READER_TEXT_ZOOM_PERCENT: String = "reader_text_zoom_percent"
    const val READER_COLOR: String = "reader_color"
    const val LITE_APPS_VIEW: String = "lite_apps_view"
    const val USERSCRIPTS_VISIBLE: String = "userscripts_visible"
    const val CONTENT_BLOCKER_LAST_FETCHED_MS: String = "content_blocker_last_fetched_ms"
    const val INSTALLED_VERSION: String = "installed_version"
    const val TERMS_OF_USE_AGREED_MS: String = "terms_of_use_agreed_ms"
    const val TIMES_LAUNCHED: String = "times_launched"
}

/** [LegacyPrefsFallback] backed by Android [SharedPreferences], handling mixed `Int`/`Long`/`String` legacy values. */
class SharedPreferencesLegacyFallback(
    sharedPreferencesProvider: () -> SharedPreferences,
) : LegacyPrefsFallback {
    constructor(sharedPreferences: SharedPreferences) : this(
        sharedPreferencesProvider = { sharedPreferences },
    )

    private val sharedPreferences: SharedPreferences by lazy(
        LazyThreadSafetyMode.SYNCHRONIZED,
        sharedPreferencesProvider,
    )
    override fun getBoolean(legacyKey: String): Boolean? {
        if (!sharedPreferences.contains(legacyKey)) return null
        return when (val raw = sharedPreferences.all[legacyKey]) {
            is Boolean -> raw
            is String -> parseLegacyBooleanString(raw)
            is Number -> raw.toLong() != 0L
            null -> runCatching { sharedPreferences.getBoolean(legacyKey, false) }.getOrNull()
            else -> null
        }
    }

    override fun getLong(legacyKey: String): Long? {
        if (!sharedPreferences.contains(legacyKey)) return null
        return when (val raw = sharedPreferences.all[legacyKey]) {
            is Long -> raw
            is Int -> raw.toLong()
            is Number -> raw.toLong()
            is String -> raw.trim().toLongOrNull()
            null -> {
                // Legacy versions stored counters/zoom as Int or String; try all safely.
                runCatching { sharedPreferences.getLong(legacyKey, 0L) }.getOrNull()
                    ?: runCatching { sharedPreferences.getInt(legacyKey, 0).toLong() }.getOrNull()
                    ?: runCatching { sharedPreferences.getString(legacyKey, null)?.trim()?.toLongOrNull() }
                        .getOrNull()
            }
            else -> null
        }
    }

    override fun getString(legacyKey: String): String? {
        if (!sharedPreferences.contains(legacyKey)) return null
        return when (val raw = sharedPreferences.all[legacyKey]) {
            is String -> raw
            null -> runCatching { sharedPreferences.getString(legacyKey, null) }.getOrNull()
            else -> raw.toString()
        }
    }

    private fun parseLegacyBooleanString(value: String): Boolean? =
        when (value.trim().lowercase()) {
            "1", "true" -> true
            "0", "false" -> false
            else -> null
        }
}
