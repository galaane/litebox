package ai.id.vasperalabs.litebox.core.model

import kotlinx.serialization.Serializable

/** Functional role of a URL endpoint attached to a Lite-App. */
@Serializable
enum class EndpointRole {
    BOOKMARK,
    SEARCH,
    FEED,
    SHARE,
    MONITOR,
}

/** Configured URL endpoint (bookmark, search, feed, share target, or CSS monitor) for a Lite-App. */
data class Endpoint(
    val id: Long = 0L,
    val liteAppKey: String,
    val role: EndpointRole,
    val url: String,
    val enabled: Boolean = true,
    val name: String,
    val selector: String? = null,
    val displayOrder: Long? = null,
)

/** Joined projection of an enabled endpoint and its owning Lite-App metadata for background sync. */
data class EnabledEndpoint(
    val endpointId: Long,
    val liteAppKey: String,
    val role: EndpointRole,
    val url: String,
    val selector: String? = null,
    val endpointName: String,
    val liteAppName: String,
    val startUrl: String,
    val themeColorHex: String? = null,
    val liteAppSettings: CoreWebViewSettings = CoreWebViewSettings(),
    val liteAppSandbox: String? = null,
)
