package com.galaane.litebox.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Reserved storage key holding global default WebView settings and permissions. */
const val DEFAULT_LITE_APP_KEY: String = "DEFAULT"

/** Full persisted Lite-App entity including WebView settings and runtime permissions. */
data class LiteApp(
    val id: Long = 0L,
    val key: String,
    val name: String,
    val startUrl: String,
    val sandbox: String? = null,
    val themeColorHex: String? = null,
    val displayOrder: Long? = null,
    val priority: Long? = null,
    val settings: CoreWebViewSettings = CoreWebViewSettings(),
    val permissions: Permissions = Permissions(),
)

/** Lightweight Lite-App projection used for home grids, lists, and sandbox groupings. */
data class LiteAppSummary(
    val key: String,
    val name: String,
    val startUrl: String,
    val sandbox: String? = null,
    val displayOrder: Long? = null,
    val themeColorHex: String? = null,
)

/** Queued navigation or settings-open action consumed once on Lite-App launch. */
data class PendingUrlAction(
    val liteAppKey: String,
    val url: String? = null,
    val navigateToSettings: Boolean = false,
)

/** Custom display label and enabled state for one of the 22 isolation sandboxes. */
data class SandboxMetadata(
    val sandbox: Sandbox,
    val label: String? = null,
    val enabled: Boolean = true,
)

/** User-defined Lite-App tag used for home library grouping and ordering. */
data class Tag(
    val id: Long = 0L,
    val name: String,
    val displayOrder: Long? = null,
)

/** User-defined Home folder grouping Lite-Apps into a single launcher card. */
data class Folder(
    val id: Long = 0L,
    val name: String,
    val displayOrder: Long? = null,
)

/** One-to-one membership assigning a Lite-App to at most one [Folder] with per-folder ordering. */
data class LiteAppFolderMembership(
    val liteAppKey: String,
    val folderId: Long,
    val displayOrder: Long? = null,
)

/** Reference to an installed `.user.js` file attached to a Lite-App. */
@Serializable
data class UserScriptRef(
    @SerialName("file_name")
    val fileName: String,
)
