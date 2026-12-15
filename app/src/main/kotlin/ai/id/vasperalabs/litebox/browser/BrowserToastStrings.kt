package ai.id.vasperalabs.litebox.browser

import android.content.Context
import android.widget.Toast
import androidx.annotation.StringRes
import ai.id.vasperalabs.litebox.feature.browser.BrowserToastKey
import ai.id.vasperalabs.litebox.feature.browser.R as BrowserR
import ai.id.vasperalabs.litebox.feature.browser.settings.SettingsToastKey

/**
 * Localized string resource mapping and toast presentation helpers for [ai.id.vasperalabs.litebox.BrowserActivity].
 */
internal object BrowserToastStrings {
    /** Shows a localized short toast for [key] with optional sanitized [formatArg]. */
    fun showToast(context: Context, key: BrowserToastKey, formatArg: String? = null) {
        val cleanArg = formatArg?.trim()?.takeIf { it.isNotEmpty() }
        val resId = toastStringRes(key = key, hasFormatArg = cleanArg != null)
        displayToast(context = context, resId = resId, formatArg = cleanArg?.takeIf { supportsFormatArg(key) })
    }

    /** Shows a localized short toast for [key] with optional sanitized [formatArg]. */
    fun showSettingsToast(context: Context, key: SettingsToastKey, formatArg: String? = null) {
        val cleanArg = formatArg?.trim()?.takeIf { it.isNotEmpty() }
        val resId = settingsToastStringRes(key = key, hasFormatArg = cleanArg != null)
        displayToast(context = context, resId = resId, formatArg = cleanArg?.takeIf { supportsFormatArg(key) })
    }

    /** Displays a resolved `:feature:browser` string resource as a short toast. */
    fun displayToast(context: Context, @StringRes resId: Int, formatArg: String? = null) {
        val message = if (formatArg != null) context.getString(resId, formatArg) else context.getString(resId)
        Toast.makeText(context, message, Toast.LENGTH_SHORT).show()
    }

    /** Returns `true` when [key] formats a single `%1$s` argument when supplied. */
    fun supportsFormatArg(key: BrowserToastKey): Boolean = when (key) {
        BrowserToastKey.USERSCRIPT_INSTALLED,
        BrowserToastKey.DOWNLOAD_COMPLETED,
        BrowserToastKey.DOWNLOAD_FAILED,
        BrowserToastKey.SITE_CONTAINED,
        -> true
        else -> false
    }

    /** Returns `true` when [key] formats a single `%1$s` argument when supplied. */
    fun supportsFormatArg(key: SettingsToastKey): Boolean = when (key) {
        SettingsToastKey.TAG_ADDED,
        SettingsToastKey.ENDPOINT_SAVED,
        SettingsToastKey.ENDPOINT_DELETED,
        SettingsToastKey.BLOCKLIST_ADDED,
        SettingsToastKey.BLOCKLIST_DELETED,
        SettingsToastKey.HEX_COPIED,
        -> true
        else -> false
    }

    /** Maps a resource-free [BrowserToastKey] to its localized `:feature:browser` string resource. */
    @StringRes
    fun toastStringRes(key: BrowserToastKey, hasFormatArg: Boolean = false): Int = when (key) {
        BrowserToastKey.URL_COPIED -> BrowserR.string.toast_url_copied
        BrowserToastKey.BOOKMARK_ADDED -> BrowserR.string.toast_bookmark_added
        BrowserToastKey.BOOKMARK_ALREADY_EXISTS -> BrowserR.string.toast_bookmark_already_exists
        BrowserToastKey.BOOKMARK_INVALID -> BrowserR.string.toast_bookmark_invalid
        BrowserToastKey.BOOKMARK_INCOGNITO_DISABLED -> BrowserR.string.toast_bookmark_incognito_disabled
        BrowserToastKey.USERSCRIPT_INCOGNITO_DISABLED -> BrowserR.string.toast_userscript_incognito_disabled
        BrowserToastKey.USERSCRIPT_INSTALLED -> if (hasFormatArg) {
            BrowserR.string.toast_userscript_installed
        } else {
            BrowserR.string.toast_userscript_installed_generic
        }
        BrowserToastKey.USERSCRIPT_INSTALL_FAILED -> BrowserR.string.toast_userscript_install_failed
        BrowserToastKey.USERSCRIPT_INVALID_URL -> BrowserR.string.toast_userscript_invalid_url
        BrowserToastKey.PERMISSION_DENIED_LOCATION -> BrowserR.string.toast_permission_denied_location
        BrowserToastKey.PERMISSION_DENIED_FILES -> BrowserR.string.toast_permission_denied_files
        BrowserToastKey.PERMISSION_DENIED_AUDIO_VIDEO -> BrowserR.string.toast_permission_denied_audio_video
        BrowserToastKey.DOWNLOAD_COMPLETED -> if (hasFormatArg) {
            BrowserR.string.toast_download_completed
        } else {
            BrowserR.string.toast_download_completed_generic
        }
        BrowserToastKey.DOWNLOAD_FAILED -> if (hasFormatArg) {
            BrowserR.string.toast_download_failed
        } else {
            BrowserR.string.toast_download_failed_generic
        }
        BrowserToastKey.EXTERNAL_BROWSER_UNAVAILABLE -> BrowserR.string.toast_external_browser_unavailable
        BrowserToastKey.INVALID_URL -> BrowserR.string.toast_invalid_url
        BrowserToastKey.SEARCH_INVALID -> BrowserR.string.toast_search_invalid
        BrowserToastKey.MULTI_PROFILE_UNSUPPORTED_INCOGNITO ->
            BrowserR.string.toast_multi_profile_unsupported_incognito
        BrowserToastKey.SITE_CONTAINED -> if (hasFormatArg) {
            BrowserR.string.toast_site_contained_host
        } else {
            BrowserR.string.toast_site_contained
        }
        BrowserToastKey.SESSION_WIPED -> BrowserR.string.toast_session_wiped
        BrowserToastKey.BIOMETRIC_LOCK_REQUIRED -> BrowserR.string.toast_biometric_lock_required
        BrowserToastKey.OPERATION_FAILED -> BrowserR.string.toast_operation_failed
    }

    /** Maps a resource-free [SettingsToastKey] to its localized `:feature:browser` string resource. */
    @StringRes
    fun settingsToastStringRes(key: SettingsToastKey, hasFormatArg: Boolean = false): Int = when (key) {
        SettingsToastKey.IDENTITY_SAVED -> BrowserR.string.settings_toast_identity_saved
        SettingsToastKey.ICON_UPDATED -> BrowserR.string.settings_toast_icon_updated
        SettingsToastKey.ICON_RESET -> BrowserR.string.settings_toast_icon_reset
        SettingsToastKey.ICON_PICK_FAILED -> BrowserR.string.settings_toast_icon_pick_failed
        SettingsToastKey.USER_AGENT_PRESET_SAVED -> BrowserR.string.settings_toast_ua_preset_saved
        SettingsToastKey.USER_AGENT_PRESET_DELETED -> BrowserR.string.settings_toast_ua_preset_deleted
        SettingsToastKey.TAG_ADDED -> if (hasFormatArg) {
            BrowserR.string.settings_toast_tag_added_named
        } else {
            BrowserR.string.settings_toast_tag_added
        }
        SettingsToastKey.ENDPOINT_SAVED -> if (hasFormatArg) {
            BrowserR.string.settings_toast_endpoint_saved_named
        } else {
            BrowserR.string.settings_toast_endpoint_saved
        }
        SettingsToastKey.ENDPOINT_DELETED -> if (hasFormatArg) {
            BrowserR.string.settings_toast_endpoint_deleted_named
        } else {
            BrowserR.string.settings_toast_endpoint_deleted
        }
        SettingsToastKey.BLOCKLIST_ADDED -> if (hasFormatArg) {
            BrowserR.string.settings_toast_blocklist_added_named
        } else {
            BrowserR.string.settings_toast_blocklist_added
        }
        SettingsToastKey.BLOCKLIST_DELETED -> if (hasFormatArg) {
            BrowserR.string.settings_toast_blocklist_deleted_named
        } else {
            BrowserR.string.settings_toast_blocklist_deleted
        }
        SettingsToastKey.BLOCKLIST_REFRESHED -> BrowserR.string.settings_toast_blocklist_refreshed
        SettingsToastKey.HEX_COPIED -> if (hasFormatArg) {
            BrowserR.string.settings_toast_hex_copied_value
        } else {
            BrowserR.string.settings_toast_hex_copied
        }
        SettingsToastKey.INCOGNITO_LOCKED -> BrowserR.string.settings_toast_incognito_locked
        SettingsToastKey.INVALID_INPUT -> BrowserR.string.settings_toast_invalid_input
        SettingsToastKey.OPERATION_FAILED -> BrowserR.string.toast_operation_failed
    }
}
