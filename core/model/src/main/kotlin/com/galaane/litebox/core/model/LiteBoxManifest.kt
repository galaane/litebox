package com.galaane.litebox.core.model

import kotlinx.serialization.EncodeDefault
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

/** Icon entry inside a `.litebox` archive `manifest.json`. */
@Serializable
data class ManifestIcon(
    val src: String? = null,
    val sizes: String? = null,
    val type: String? = null,
)

/** Role-bound endpoint entry serialized inside a `.litebox` archive `manifest.json`. */
@Serializable
data class ManifestEndpoint(
    val name: String? = null,
    val url: String? = null,
    val key: String? = null,
    val enabled: Boolean? = null,
    @SerialName("display_order")
    val displayOrder: Int? = null,
    val selector: String? = null,
)

/** Additive v5 metadata describing the Lite-App's assigned sandbox label and enabled state. */
@Serializable
data class ManifestSandboxMetadata(
    val label: String? = null,
    val enabled: Boolean? = null,
)

/** Additive v6 custom WebView Multi-Profile container definition carried in a `.litebox` manifest. */
@Serializable
data class ManifestCustomSandboxProfile(
    @SerialName("profile_id")
    val profileId: String,
    @SerialName("display_name")
    val displayName: String,
    @SerialName("color_hex")
    val colorHex: String,
    val enabled: Boolean = true,
)

/** Additive v6 per-sandbox security, proxy, ephemeral, and containment policy carried in a `.litebox` manifest. */
@Serializable
data class ManifestSandboxPolicy(
    @SerialName("proxy_scheme")
    val proxyScheme: ProxyScheme? = null,
    @SerialName("proxy_host")
    val proxyHost: String? = null,
    @SerialName("proxy_port")
    val proxyPort: Int? = null,
    @SerialName("proxy_bypass_rules")
    val proxyBypassRules: List<String> = emptyList(),
    @SerialName("proxy_reverse_bypass")
    val proxyReverseBypass: Boolean = false,
    val ephemeral: Boolean = false,
    @SerialName("flag_secure")
    val flagSecure: Boolean = false,
    @SerialName("require_auth")
    val requireAuth: Boolean = false,
    @SerialName("auth_timeout_sec")
    val authTimeoutSec: Int = SandboxAuthTimeout.FIVE_MINUTES.seconds,
    @SerialName("outbound_mode")
    val outboundMode: OutboundContainmentMode = OutboundContainmentMode.ALLOW_ALL,
)

/** Portable `.litebox` backup manifest schema supporting versions 3 through 6. */
@OptIn(ExperimentalSerializationApi::class)
@Serializable
data class LiteBoxManifest(
    @EncodeDefault(EncodeDefault.Mode.ALWAYS)
    @SerialName("manifest_version")
    val manifestVersion: Int = CURRENT_MANIFEST_VERSION,
    val key: String? = null,
    val name: String? = null,
    @SerialName("start_url")
    val startUrl: String? = null,
    val sandbox: String? = null,
    @SerialName("theme_color")
    val themeColor: String? = null,
    @SerialName("display_order")
    val displayOrder: Int? = null,
    val icons: List<ManifestIcon> = emptyList(),
    val tags: List<String> = emptyList(),
    val folder: String? = null,
    val display: String? = null,
    @SerialName("user_scripts")
    val userScripts: Set<UserScriptRef> = emptySet(),
    val settings: CoreWebViewSettings = CoreWebViewSettings(),
    val permissions: Permissions = Permissions(),
    val bookmarks: List<ManifestEndpoint> = emptyList(),
    val feeds: List<ManifestEndpoint> = emptyList(),
    val monitors: List<ManifestEndpoint> = emptyList(),
    val search: List<ManifestEndpoint> = emptyList(),
    val share: List<ManifestEndpoint> = emptyList(),
    @SerialName("sandbox_metadata")
    val sandboxMetadata: ManifestSandboxMetadata? = null,
    @SerialName("custom_sandbox_profile")
    val customSandboxProfile: ManifestCustomSandboxProfile? = null,
    @SerialName("sandbox_policy")
    val sandboxPolicy: ManifestSandboxPolicy? = null,
    @SerialName("sandbox_domain_rules")
    val sandboxDomainRules: List<String> = emptyList(),
) {
    /** Supported `.litebox` manifest format constants. */
    companion object {
        const val MIN_SUPPORTED_VERSION: Int = 3
        const val CURRENT_MANIFEST_VERSION: Int = 6
    }
}
