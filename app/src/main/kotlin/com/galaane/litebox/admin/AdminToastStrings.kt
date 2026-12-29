package com.galaane.litebox.admin

import androidx.annotation.StringRes
import com.galaane.litebox.R
import com.galaane.litebox.feature.admin.AdminToastKey

/** Localized string resource resolution and format-argument metadata for [AdminToastKey] messages. */
internal object AdminToastStrings {
    /** Returns `true` when [key] formats a single `%1$s` argument when supplied. */
    fun supportsFormatArg(key: AdminToastKey): Boolean = when (key) {
        AdminToastKey.LITE_APP_CREATED,
        AdminToastKey.LITE_APP_INSTALLED,
        AdminToastKey.LITE_APP_DELETED,
        AdminToastKey.SHORTCUT_PINNED,
        AdminToastKey.SANDBOX_UPDATED,
        AdminToastKey.SANDBOX_CLEARED,
        AdminToastKey.TAG_CREATED,
        AdminToastKey.TAG_RENAMED,
        AdminToastKey.TAG_DELETED,
        AdminToastKey.FOLDER_CREATED,
        AdminToastKey.FOLDER_RENAMED,
        AdminToastKey.FOLDER_DELETED,
        AdminToastKey.FOLDER_UPDATED,
        AdminToastKey.LITE_APP_FOLDER_UPDATED,
        AdminToastKey.BLOCKLIST_ADDED,
        AdminToastKey.BLOCKLIST_DELETED,
        AdminToastKey.FEED_SYNC_COMPLETED,
        AdminToastKey.FEED_SYNC_FAILED,
        AdminToastKey.HEX_COPIED,
        AdminToastKey.USERSCRIPT_CREATED,
        AdminToastKey.USERSCRIPT_SAVED,
        AdminToastKey.USERSCRIPT_IMPORTED,
        AdminToastKey.USERSCRIPT_INSTALLED,
        AdminToastKey.USERSCRIPT_DELETED,
        AdminToastKey.USERSCRIPT_ASSIGNMENTS_SAVED,
        AdminToastKey.BACKUP_EXPORTED,
        AdminToastKey.BACKUP_BATCH_EXPORTED,
        AdminToastKey.BACKUP_RESTORED,
        AdminToastKey.UA_RULE_SAVED,
        AdminToastKey.UA_RULE_DELETED,
        AdminToastKey.UA_PRESET_SAVED,
        AdminToastKey.UA_PRESET_DELETED,
        AdminToastKey.UA_BACKUP_RESTORED,
        AdminToastKey.SANDBOX_IDLE_REAPED,
        AdminToastKey.CUSTOM_PROFILE_CREATED,
        AdminToastKey.CUSTOM_PROFILE_UPDATED,
        AdminToastKey.CUSTOM_PROFILE_DELETED,
        AdminToastKey.SANDBOX_POLICY_SAVED,
        AdminToastKey.DOMAIN_RULE_SAVED,
        AdminToastKey.DOMAIN_RULE_DELETED,
        AdminToastKey.SANDBOX_BACKUP_RESTORED,
        -> true
        else -> false
    }

    /** Maps every [AdminToastKey] exhaustively to its `:app` localized string resource ID. */
    @StringRes
    fun toastStringRes(key: AdminToastKey, hasFormatArg: Boolean = false): Int = when (key) {
        AdminToastKey.LITE_APP_CREATED -> if (hasFormatArg) {
            R.string.admin_toast_lite_app_created_named
        } else {
            R.string.admin_toast_lite_app_created
        }
        AdminToastKey.LITE_APP_INSTALLED -> if (hasFormatArg) {
            R.string.admin_toast_lite_app_installed_named
        } else {
            R.string.admin_toast_lite_app_installed
        }
        AdminToastKey.LITE_APP_DELETED -> if (hasFormatArg) {
            R.string.admin_toast_lite_app_deleted_named
        } else {
            R.string.admin_toast_lite_app_deleted
        }
        AdminToastKey.SHORTCUT_PINNED -> if (hasFormatArg) {
            R.string.admin_toast_shortcut_pinned_named
        } else {
            R.string.admin_toast_shortcut_pinned
        }
        AdminToastKey.SHORTCUT_UNSUPPORTED -> R.string.admin_toast_shortcut_unsupported
        AdminToastKey.SHORTCUT_FAILED -> R.string.admin_toast_shortcut_failed
        AdminToastKey.SANDBOX_UPDATED -> if (hasFormatArg) {
            R.string.admin_toast_sandbox_updated_named
        } else {
            R.string.admin_toast_sandbox_updated
        }
        AdminToastKey.TASKS_CLOSED -> R.string.admin_toast_tasks_closed
        AdminToastKey.SANDBOX_CLEARED -> if (hasFormatArg) {
            R.string.admin_toast_sandbox_cleared_named
        } else {
            R.string.admin_toast_sandbox_cleared
        }
        AdminToastKey.TAG_CREATED -> if (hasFormatArg) {
            R.string.admin_toast_tag_created_named
        } else {
            R.string.admin_toast_tag_created
        }
        AdminToastKey.TAG_RENAMED -> if (hasFormatArg) {
            R.string.admin_toast_tag_renamed_named
        } else {
            R.string.admin_toast_tag_renamed
        }
        AdminToastKey.TAG_DELETED -> if (hasFormatArg) {
            R.string.admin_toast_tag_deleted_named
        } else {
            R.string.admin_toast_tag_deleted
        }
        AdminToastKey.FOLDER_CREATED -> if (hasFormatArg) {
            R.string.admin_toast_folder_created_named
        } else {
            R.string.admin_toast_folder_created
        }
        AdminToastKey.FOLDER_RENAMED -> if (hasFormatArg) {
            R.string.admin_toast_folder_renamed_named
        } else {
            R.string.admin_toast_folder_renamed
        }
        AdminToastKey.FOLDER_DELETED -> if (hasFormatArg) {
            R.string.admin_toast_folder_deleted_named
        } else {
            R.string.admin_toast_folder_deleted
        }
        AdminToastKey.FOLDER_UPDATED -> if (hasFormatArg) {
            R.string.admin_toast_folder_updated_named
        } else {
            R.string.admin_toast_folder_updated
        }
        AdminToastKey.LITE_APP_FOLDER_UPDATED -> if (hasFormatArg) {
            R.string.admin_toast_lite_app_folder_updated_named
        } else {
            R.string.admin_toast_lite_app_folder_updated
        }
        AdminToastKey.PREF_UPDATED -> R.string.admin_toast_pref_updated
        AdminToastKey.CACHE_CLEARED -> R.string.admin_toast_cache_cleared
        AdminToastKey.COOKIES_CLEARED -> R.string.admin_toast_cookies_cleared
        AdminToastKey.SSL_OVERRIDES_CLEARED -> R.string.admin_toast_ssl_overrides_cleared
        AdminToastKey.TOOLTIPS_RESET -> R.string.admin_toast_tooltips_reset
        AdminToastKey.WARNINGS_RESET -> R.string.admin_toast_warnings_reset
        AdminToastKey.AUTOFILL_UNAVAILABLE -> R.string.admin_toast_autofill_unavailable
        AdminToastKey.DEFAULT_BROWSER_UNAVAILABLE -> R.string.admin_toast_default_browser_unavailable
        AdminToastKey.BLOCKLIST_ADDED -> if (hasFormatArg) {
            R.string.admin_toast_blocklist_added_named
        } else {
            R.string.admin_toast_blocklist_added
        }
        AdminToastKey.BLOCKLIST_DELETED -> if (hasFormatArg) {
            R.string.admin_toast_blocklist_deleted_named
        } else {
            R.string.admin_toast_blocklist_deleted
        }
        AdminToastKey.BLOCKLIST_SYNCED -> R.string.admin_toast_blocklist_synced
        AdminToastKey.NOTIFICATIONS_PERMISSION_DENIED -> R.string.admin_toast_notifications_permission_denied
        AdminToastKey.FEED_SYNC_COMPLETED -> if (hasFormatArg) {
            R.string.admin_toast_feed_sync_completed_count
        } else {
            R.string.admin_toast_feed_sync_completed
        }
        AdminToastKey.FEED_SYNC_DISABLED -> R.string.admin_toast_feed_sync_disabled
        AdminToastKey.FEED_SYNC_BUSY -> R.string.admin_toast_feed_sync_busy
        AdminToastKey.FEED_SYNC_FAILED -> if (hasFormatArg) {
            R.string.admin_toast_feed_sync_failed_reason
        } else {
            R.string.admin_toast_feed_sync_failed
        }
        AdminToastKey.DATABASE_COMPACTED -> R.string.admin_toast_database_compacted
        AdminToastKey.HEX_COPIED -> if (hasFormatArg) {
            R.string.admin_toast_hex_copied_value
        } else {
            R.string.admin_toast_hex_copied
        }
        AdminToastKey.CATALOG_UPDATED -> R.string.admin_toast_catalog_updated
        AdminToastKey.CATALOG_RESET -> R.string.admin_toast_catalog_reset
        AdminToastKey.ICON_PICK_FAILED -> R.string.admin_toast_icon_pick_failed
        AdminToastKey.OPERATION_FAILED -> R.string.admin_toast_operation_failed
        AdminToastKey.USERSCRIPT_CREATED -> if (hasFormatArg) {
            R.string.admin_toast_userscript_created_named
        } else {
            R.string.admin_toast_userscript_created
        }
        AdminToastKey.USERSCRIPT_SAVED -> if (hasFormatArg) {
            R.string.admin_toast_userscript_saved_named
        } else {
            R.string.admin_toast_userscript_saved
        }
        AdminToastKey.USERSCRIPT_IMPORTED -> if (hasFormatArg) {
            R.string.admin_toast_userscript_imported_named
        } else {
            R.string.admin_toast_userscript_imported
        }
        AdminToastKey.USERSCRIPT_INSTALLED -> if (hasFormatArg) {
            R.string.admin_toast_userscript_installed_named
        } else {
            R.string.admin_toast_userscript_installed
        }
        AdminToastKey.USERSCRIPT_DELETED -> if (hasFormatArg) {
            R.string.admin_toast_userscript_deleted_named
        } else {
            R.string.admin_toast_userscript_deleted
        }
        AdminToastKey.USERSCRIPT_ASSIGNMENTS_SAVED -> if (hasFormatArg) {
            R.string.admin_toast_userscript_assignments_saved_named
        } else {
            R.string.admin_toast_userscript_assignments_saved
        }
        AdminToastKey.USERSCRIPT_INCOMPATIBLE -> R.string.admin_toast_userscript_incompatible
        AdminToastKey.USERSCRIPT_READ_FAILED -> R.string.admin_toast_userscript_read_failed
        AdminToastKey.BACKUP_EXPORTED -> if (hasFormatArg) {
            R.string.admin_toast_backup_exported_named
        } else {
            R.string.admin_toast_backup_exported
        }
        AdminToastKey.BACKUP_BATCH_EXPORTED -> if (hasFormatArg) {
            R.string.admin_toast_backup_batch_exported_count
        } else {
            R.string.admin_toast_backup_batch_exported
        }
        AdminToastKey.BACKUP_EXPORT_FAILED -> R.string.admin_toast_backup_export_failed
        AdminToastKey.BACKUP_RESTORED -> if (hasFormatArg) {
            R.string.admin_toast_backup_restored_count
        } else {
            R.string.admin_toast_backup_restored
        }
        AdminToastKey.BACKUP_RESTORE_FAILED -> R.string.admin_toast_backup_restore_failed
        AdminToastKey.UA_CATALOG_UPDATED -> R.string.admin_toast_ua_catalog_updated
        AdminToastKey.UA_CATALOG_RESET -> R.string.admin_toast_ua_catalog_reset
        AdminToastKey.UA_RULE_SAVED -> if (hasFormatArg) {
            R.string.admin_toast_ua_rule_saved_named
        } else {
            R.string.admin_toast_ua_rule_saved
        }
        AdminToastKey.UA_RULE_DELETED -> if (hasFormatArg) {
            R.string.admin_toast_ua_rule_deleted_named
        } else {
            R.string.admin_toast_ua_rule_deleted
        }
        AdminToastKey.UA_PRESET_SAVED -> if (hasFormatArg) {
            R.string.admin_toast_ua_preset_saved_named
        } else {
            R.string.admin_toast_ua_preset_saved
        }
        AdminToastKey.UA_PRESET_DELETED -> if (hasFormatArg) {
            R.string.admin_toast_ua_preset_deleted_named
        } else {
            R.string.admin_toast_ua_preset_deleted
        }
        AdminToastKey.UA_BACKUP_EXPORTED -> R.string.admin_toast_ua_backup_exported
        AdminToastKey.UA_BACKUP_RESTORED -> if (hasFormatArg) {
            R.string.admin_toast_ua_backup_restored_summary
        } else {
            R.string.admin_toast_ua_backup_restored
        }
        AdminToastKey.UA_BACKUP_FAILED -> R.string.admin_toast_ua_backup_failed
        AdminToastKey.SANDBOX_PROCESS_STOPPED -> R.string.admin_toast_sandbox_process_stopped
        AdminToastKey.SANDBOX_IDLE_REAPED -> if (hasFormatArg) {
            R.string.admin_toast_sandbox_idle_reaped_count
        } else {
            R.string.admin_toast_sandbox_idle_reaped
        }
        AdminToastKey.SANDBOX_NO_IDLE_PROCESSES -> R.string.admin_toast_sandbox_no_idle_processes
        AdminToastKey.CUSTOM_PROFILE_CREATED -> if (hasFormatArg) {
            R.string.admin_toast_custom_profile_created_named
        } else {
            R.string.admin_toast_custom_profile_created
        }
        AdminToastKey.CUSTOM_PROFILE_UPDATED -> if (hasFormatArg) {
            R.string.admin_toast_custom_profile_updated_named
        } else {
            R.string.admin_toast_custom_profile_updated
        }
        AdminToastKey.CUSTOM_PROFILE_DELETED -> if (hasFormatArg) {
            R.string.admin_toast_custom_profile_deleted_named
        } else {
            R.string.admin_toast_custom_profile_deleted
        }
        AdminToastKey.CUSTOM_PROFILE_LIMIT_REACHED -> R.string.admin_toast_custom_profile_limit_reached
        AdminToastKey.SANDBOX_POLICY_SAVED -> if (hasFormatArg) {
            R.string.admin_toast_sandbox_policy_saved_named
        } else {
            R.string.admin_toast_sandbox_policy_saved
        }
        AdminToastKey.DOMAIN_RULE_SAVED -> if (hasFormatArg) {
            R.string.admin_toast_domain_rule_saved_named
        } else {
            R.string.admin_toast_domain_rule_saved
        }
        AdminToastKey.DOMAIN_RULE_DELETED -> if (hasFormatArg) {
            R.string.admin_toast_domain_rule_deleted_named
        } else {
            R.string.admin_toast_domain_rule_deleted
        }
        AdminToastKey.SANDBOX_BACKUP_EXPORTED -> R.string.admin_toast_sandbox_backup_exported
        AdminToastKey.SANDBOX_BACKUP_RESTORED -> if (hasFormatArg) {
            R.string.admin_toast_sandbox_backup_restored_summary
        } else {
            R.string.admin_toast_sandbox_backup_restored
        }
        AdminToastKey.SANDBOX_BACKUP_FAILED -> R.string.admin_toast_sandbox_backup_failed
    }
}
