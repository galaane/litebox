package ai.id.vasperalabs.litebox.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** JSON catalog schema for `assets/content-blockers.json` and compatible remote catalogs. */
@Serializable
data class ContentBlockerConfig(
    val lists: List<BlockListConfigItem>? = null,
)

/** Single hosts-file entry inside [ContentBlockerConfig]. */
@Serializable
data class BlockListConfigItem(
    val name: String? = null,
    val info: String? = null,
    val url: String? = null,
    val enabled: Boolean = true,
)

/** JSON index schema for downloadable asset directories (e.g., `fonts/v1/index.json`). */
@Serializable
data class AssetsContainer(
    val assets: List<AssetDirectory> = emptyList(),
)

/** Target subdirectory under `filesDir` and its downloadable [AssetFile] entries. */
@Serializable
data class AssetDirectory(
    @SerialName("directory_name")
    val directoryName: String,
    val files: List<AssetFile> = emptyList(),
)

/** Downloadable asset descriptor with optional MD5/SHA-256 hex digest and target filename. */
@Serializable
data class AssetFile(
    val url: String,
    val md5: String? = null,
    val sha256: String? = null,
    val filename: String? = null,
)

/** JSON host allowlist schema for `assets/oauth-hosts.json`. */
@Serializable
data class OAuthHostsConfig(
    val hosts: List<String> = emptyList(),
)

/** JSON catalog schema for `assets/user-agents.json`. */
@Serializable
data class BundledUserAgentsConfig(
    @SerialName("user_agents")
    val userAgents: List<BundledUserAgentItem> = emptyList(),
)

/** Single preset definition inside [BundledUserAgentsConfig]. */
@Serializable
data class BundledUserAgentItem(
    val title: String,
    @SerialName("user_agent")
    val userAgent: String,
)

/** JSON catalog schema for bundled or custom Lite-Apps library recipes. */
@Serializable
data class LiteAppsLibraryCatalog(
    val apps: List<LiteAppsLibraryItem> = emptyList(),
)

/** Single curated Lite-App recipe inside [LiteAppsLibraryCatalog]. */
@Serializable
data class LiteAppsLibraryItem(
    val name: String,
    @SerialName("start_url")
    val startUrl: String,
    val category: String = "General",
    @SerialName("theme_color")
    val themeColorHex: String? = null,
    val description: String? = null,
    @SerialName("search_url")
    val searchUrl: String? = null,
    @SerialName("feed_url")
    val feedUrl: String? = null,
)

/** JSON catalog schema for bundled or custom UserScript library recipes. */
@Serializable
data class UserScriptLibraryCatalog(
    val scripts: List<UserScriptLibraryItem> = emptyList(),
)

/** Single curated UserScript recipe inside [UserScriptLibraryCatalog]. */
@Serializable
data class UserScriptLibraryItem(
    val id: String,
    val name: String,
    val description: String = "",
    val category: String = "General",
    val version: String = "1.0",
    val author: String? = null,
    @SerialName("file_name")
    val fileName: String,
    @SerialName("match_summary")
    val matchSummary: String = "*://*/*",
    val source: String? = null,
    val url: String? = null,
    val sha256: String? = null,
    val md5: String? = null,
)
