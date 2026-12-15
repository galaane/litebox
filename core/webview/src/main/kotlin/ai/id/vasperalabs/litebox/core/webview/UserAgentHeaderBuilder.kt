package ai.id.vasperalabs.litebox.core.webview

import ai.id.vasperalabs.litebox.core.model.CoreWebViewSettings
import ai.id.vasperalabs.litebox.core.rustbridge.RustCoreBridge
import uniffi.litebox_core.UserAgentResolution

/** Resolved User-Agent string, request headers, full Rust resolution, and optional document-start JS sync script. */
data class ResolvedWebHeaders(
    val userAgentString: String,
    val requestHeaders: Map<String, String>,
    val resolution: UserAgentResolution,
    val navigatorSyncScript: String?,
)

/** Builds sanitized `User-Agent`, legacy fallback `Sec-CH-UA*` / `Save-Data` headers, and JS sync scripts via Rust FFI. */
class UserAgentHeaderBuilder(
    private val resolveUserAgent: (
        chromeMajorVersion: String,
        settingValue: String?,
        desktopMode: Boolean,
    ) -> UserAgentResolution = RustCoreBridge::resolveUserAgent,
) {
    /** Resolves [ResolvedWebHeaders] from [chromeMajorVersion], [settings], and [supportsUserAgentMetadata]. */
    fun build(
        chromeMajorVersion: String,
        settings: CoreWebViewSettings,
        supportsUserAgentMetadata: Boolean = false,
    ): ResolvedWebHeaders {
        val resolution = resolveUserAgent(chromeMajorVersion, settings.userAgent, settings.desktopMode)
        val headers = buildMap {
            if (resolution.sendClientHints && !supportsUserAgentMetadata) {
                if (resolution.secChUaMobile.isNotBlank()) {
                    put("Sec-CH-UA-Mobile", resolution.secChUaMobile)
                }
                if (resolution.secChUaPlatform.isNotBlank()) {
                    put("Sec-CH-UA-Platform", resolution.secChUaPlatform)
                }
                if (resolution.secChUa.isNotBlank()) {
                    put("Sec-CH-UA", resolution.secChUa)
                }
            }
            if (settings.saveData) {
                put("Save-Data", "on")
            }
        }
        return ResolvedWebHeaders(
            userAgentString = resolution.userAgent,
            requestHeaders = headers,
            resolution = resolution,
            navigatorSyncScript = JsInjectionScripts.buildNavigatorSyncScript(resolution),
        )
    }
}
