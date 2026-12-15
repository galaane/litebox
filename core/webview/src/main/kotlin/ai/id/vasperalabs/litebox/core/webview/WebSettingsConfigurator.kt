package ai.id.vasperalabs.litebox.core.webview

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.Bitmap
import android.view.View
import android.webkit.CookieManager
import android.webkit.WebSettings
import android.webkit.WebView
import androidx.webkit.UserAgentMetadata
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import ai.id.vasperalabs.litebox.core.model.CoreWebViewSettings
import ai.id.vasperalabs.litebox.core.model.DayNightMode
import uniffi.litebox_core.UserAgentBrandVersion
import uniffi.litebox_core.UserAgentResolution

/** Policy action controlling how `WebSettingsCompat.setUserAgentMetadata` is applied (Option 1A). */
enum class UserAgentMetadataAction {
    APPLY_CHROMIUM_FULL,
    SKIP_COLD_START_NON_CHROMIUM,
    APPLY_ALIGNED_NON_CHROMIUM_FALLBACK,
}

/** Pure-JVM specification of `UserAgentMetadata` fields with blank strings normalized to `null`. */
data class UserAgentMetadataSpec(
    val brands: List<UserAgentBrandVersion>,
    val fullVersion: String?,
    val platform: String?,
    val platformVersion: String?,
    val architecture: String?,
    val model: String?,
    val isMobile: Boolean,
    val bitness: Int,
    val wow64: Boolean,
)

/** Result of applying dynamic [CoreWebViewSettings] to an active [WebView]. */
data class AppliedDynamicWebSettings(
    val resolvedHeaders: ResolvedWebHeaders,
    val appliedUaMetadataOverride: Boolean,
)

/** Configures hardened `WebSettings`, `WebSettingsCompat`, cookies, dark mode, and pure-Kotlin view policies. */
object WebSettingsConfigurator {
    /** Minimum allowed WebView text zoom percentage (`50%`). */
    const val MIN_TEXT_ZOOM: Int = 50

    /** Maximum allowed WebView text zoom percentage (`250%`). */
    const val MAX_TEXT_ZOOM: Int = 250

    /** Opaque black background used when web content is dark and algorithmic darkening is allowed. */
    const val COLOR_DARK_BACKGROUND: Int = -16777216

    /** Opaque white background used when web content is light or darkening is disabled. */
    const val COLOR_LIGHT_BACKGROUND: Int = -1

    /** Evaluates whether web content should render in dark mode given [dayNightMode] and [isSystemNightMode]. */
    fun isWebContentDark(dayNightMode: DayNightMode, isSystemNightMode: Boolean): Boolean = when (dayNightMode) {
        DayNightMode.DAY -> false
        DayNightMode.NIGHT -> true
        DayNightMode.SYSTEM -> isSystemNightMode
    }

    /** Returns the WebView surface background color for [isWebContentDark] and [allowDarkening]. */
    fun computeDarkBackgroundColor(isWebContentDark: Boolean, allowDarkening: Boolean): Int =
        if (isWebContentDark && allowDarkening) COLOR_DARK_BACKGROUND else COLOR_LIGHT_BACKGROUND

    /** Clamps [textZoom] into `[MIN_TEXT_ZOOM, MAX_TEXT_ZOOM]`. */
    fun clampTextZoom(textZoom: Int): Int = textZoom.coerceIn(MIN_TEXT_ZOOM, MAX_TEXT_ZOOM)

    /** Returns `true` only when clamped [textZoom] equals `100` (`TEXT_AUTOSIZING` vs `NORMAL`). */
    fun shouldUseTextAutosizing(textZoom: Int): Boolean = clampTextZoom(textZoom) == 100

    /** Requires both `!blockPopups` and host [hasPopupSupport] before enabling Chromium multi-window popups. */
    fun shouldEnableMultipleWindows(blockPopups: Boolean, hasPopupSupport: Boolean): Boolean =
        !blockPopups && hasPopupSupport

    /** Returns `true` only when [newWidth] and [newHeight] are positive and strictly exceed current dimensions. */
    fun shouldReplaceFavicon(
        currentWidth: Int,
        currentHeight: Int,
        newWidth: Int,
        newHeight: Int,
    ): Boolean {
        if (newWidth <= 0 || newHeight <= 0) return false
        if (currentWidth <= 0 || currentHeight <= 0) return true
        return newWidth > currentWidth && newHeight > currentHeight
    }

    /** Returns `true` when [candidate] has strictly greater width and height than [current]. */
    fun shouldReplaceFavicon(current: Bitmap?, candidate: Bitmap?): Boolean {
        if (candidate == null) return false
        return shouldReplaceFavicon(
            currentWidth = current?.width ?: 0,
            currentHeight = current?.height ?: 0,
            newWidth = candidate.width,
            newHeight = candidate.height,
        )
    }

    /** Returns `true` when Android's current UI mode is configured for night mode. */
    fun isSystemDarkMode(context: Context): Boolean =
        (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) ==
            Configuration.UI_MODE_NIGHT_YES

    /** Applies baseline hardened WebView and `WebSettings` defaults to [webView]. */
    fun applyDefaultSettings(
        webView: WebView,
        chromeMajorVersion: String,
        incognito: Boolean,
        isDebugBuild: Boolean,
        userAgentHeaderBuilder: UserAgentHeaderBuilder = UserAgentHeaderBuilder(),
        cookieManager: CookieManager = CookieManager.getInstance(),
    ) {
        webView.id = View.generateViewId()
        webView.setNetworkAvailable(true)
        webView.importantForAutofill = if (incognito) {
            View.IMPORTANT_FOR_AUTOFILL_NO
        } else {
            View.IMPORTANT_FOR_AUTOFILL_YES
        }
        if (isDebugBuild) {
            WebView.setWebContentsDebuggingEnabled(true)
        }
        try {
            cookieManager.setAcceptCookie(true)
        } catch (_: Throwable) {
        }

        val defaultHeaders = userAgentHeaderBuilder.build(chromeMajorVersion, CoreWebViewSettings())
        webView.settings.apply {
            userAgentString = defaultHeaders.userAgentString
            javaScriptEnabled = true
            loadsImagesAutomatically = true
            blockNetworkImage = false
            setGeolocationEnabled(true)
            mediaPlaybackRequiresUserGesture = false
            setSupportZoom(true)
            displayZoomControls = false
            builtInZoomControls = true
            useWideViewPort = true
            loadWithOverviewMode = true
            domStorageEnabled = true
            allowFileAccess = false
            allowContentAccess = false
            mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
        }

        stripRequestedWithHeaderIfSupported(webView.settings)
        if (WebViewFeature.isFeatureSupported(WebViewFeature.ATTRIBUTION_REGISTRATION_BEHAVIOR)) {
            try {
                WebSettingsCompat.setAttributionRegistrationBehavior(
                    webView.settings,
                    WebSettingsCompat.ATTRIBUTION_BEHAVIOR_DISABLED,
                )
            } catch (_: Throwable) {
            }
        }
    }

    /** Evaluates the Option 1A `UserAgentMetadata` action for [resolution] and [hasAppliedOverridePreviously]. */
    fun resolveUserAgentMetadataAction(
        resolution: UserAgentResolution,
        hasAppliedOverridePreviously: Boolean,
    ): UserAgentMetadataAction = when {
        resolution.sendClientHints -> UserAgentMetadataAction.APPLY_CHROMIUM_FULL
        !hasAppliedOverridePreviously -> UserAgentMetadataAction.SKIP_COLD_START_NON_CHROMIUM
        else -> UserAgentMetadataAction.APPLY_ALIGNED_NON_CHROMIUM_FALLBACK
    }

    /** Builds a blank-safe [UserAgentMetadataSpec] for [action], or `null` when skipping cold-start non-Chromium. */
    fun buildUserAgentMetadataSpec(
        resolution: UserAgentResolution,
        action: UserAgentMetadataAction,
    ): UserAgentMetadataSpec? {
        if (action == UserAgentMetadataAction.SKIP_COLD_START_NON_CHROMIUM) return null
        val mappedBitness = if (resolution.bitness == 0u) {
            UserAgentMetadata.BITNESS_DEFAULT
        } else {
            resolution.bitness.toInt()
        }
        return when (action) {
            UserAgentMetadataAction.APPLY_CHROMIUM_FULL -> UserAgentMetadataSpec(
                brands = resolution.brands.filter {
                    it.brand.isNotBlank() && it.majorVersion.isNotBlank() && it.fullVersion.isNotBlank()
                },
                fullVersion = resolution.fullVersion.nullIfBlank(),
                platform = resolution.platform.nullIfBlank(),
                platformVersion = resolution.platformVersion.nullIfBlank(),
                architecture = resolution.architecture.nullIfBlank(),
                model = resolution.model.nullIfBlank(),
                isMobile = resolution.isMobile,
                bitness = mappedBitness,
                wow64 = resolution.wow64,
            )

            UserAgentMetadataAction.APPLY_ALIGNED_NON_CHROMIUM_FALLBACK -> UserAgentMetadataSpec(
                brands = emptyList(),
                fullVersion = null,
                platform = resolution.platform.nullIfBlank(),
                platformVersion = resolution.platformVersion.nullIfBlank(),
                architecture = resolution.architecture.nullIfBlank(),
                model = null,
                isMobile = resolution.isMobile,
                bitness = mappedBitness,
                wow64 = resolution.wow64,
            )

            UserAgentMetadataAction.SKIP_COLD_START_NON_CHROMIUM -> null
        }
    }

    /** Maps [spec] to AndroidX [UserAgentMetadata] without calling any string setter on blank/null fields. */
    fun buildPlatformUserAgentMetadata(spec: UserAgentMetadataSpec): UserAgentMetadata {
        val builder = UserAgentMetadata.Builder()
            .setMobile(spec.isMobile)
            .setBitness(spec.bitness)
            .setWow64(spec.wow64)

        if (spec.brands.isNotEmpty()) {
            val brandVersions = spec.brands.mapNotNull { item ->
                val brand = item.brand.nullIfBlank() ?: return@mapNotNull null
                val major = item.majorVersion.nullIfBlank() ?: return@mapNotNull null
                val full = item.fullVersion.nullIfBlank() ?: return@mapNotNull null
                UserAgentMetadata.BrandVersion.Builder()
                    .setBrand(brand)
                    .setMajorVersion(major)
                    .setFullVersion(full)
                    .build()
            }
            if (brandVersions.isNotEmpty()) {
                builder.setBrandVersionList(brandVersions)
            }
        }

        spec.fullVersion.nullIfBlank()?.let(builder::setFullVersion)
        spec.platform.nullIfBlank()?.let(builder::setPlatform)
        spec.platformVersion.nullIfBlank()?.let(builder::setPlatformVersion)
        spec.architecture.nullIfBlank()?.let(builder::setArchitecture)
        spec.model.nullIfBlank()?.let(builder::setModel)

        return builder.build()
    }

    /** Applies all [CoreWebViewSettings] properties, native `UserAgentMetadata`, and returns resolved state. */
    fun applyDynamicSettings(
        webView: WebView,
        settings: CoreWebViewSettings,
        chromeMajorVersion: String,
        isSystemNightMode: Boolean,
        hasPopupSupport: Boolean,
        userAgentHeaderBuilder: UserAgentHeaderBuilder = UserAgentHeaderBuilder(),
        hasAppliedUaMetadataOverride: Boolean = false,
        cookieManager: CookieManager = CookieManager.getInstance(),
        preResolvedHeaders: ResolvedWebHeaders? = null,
    ): AppliedDynamicWebSettings {
        val supportsUaMetadata = WebViewFeature.isFeatureSupported(WebViewFeature.USER_AGENT_METADATA)
        val resolvedHeaders = preResolvedHeaders ?: userAgentHeaderBuilder.build(
            chromeMajorVersion = chromeMajorVersion,
            settings = settings,
            supportsUserAgentMetadata = supportsUaMetadata,
        )
        val clampedZoom = clampTextZoom(settings.textZoom)

        webView.settings.apply {
            textZoom = clampedZoom
            layoutAlgorithm = if (shouldUseTextAutosizing(clampedZoom)) {
                WebSettings.LayoutAlgorithm.TEXT_AUTOSIZING
            } else {
                WebSettings.LayoutAlgorithm.NORMAL
            }
            userAgentString = resolvedHeaders.userAgentString
            blockNetworkImage = !settings.loadImages
            javaScriptEnabled = settings.javascript
            setSupportMultipleWindows(shouldEnableMultipleWindows(settings.blockPopups, hasPopupSupport))
            javaScriptCanOpenWindowsAutomatically = !settings.blockPopups

            if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
                try {
                    WebSettingsCompat.setAlgorithmicDarkeningAllowed(this, settings.allowDarkening)
                } catch (_: Throwable) {
                }
            }
        }

        var appliedUaMetadataOverride = hasAppliedUaMetadataOverride
        if (supportsUaMetadata) {
            val action = resolveUserAgentMetadataAction(
                resolution = resolvedHeaders.resolution,
                hasAppliedOverridePreviously = hasAppliedUaMetadataOverride,
            )
            val spec = buildUserAgentMetadataSpec(resolvedHeaders.resolution, action)
            if (spec != null) {
                val applied = runCatching {
                    WebSettingsCompat.setUserAgentMetadata(
                        webView.settings,
                        buildPlatformUserAgentMetadata(spec),
                    )
                }.isSuccess
                if (applied) {
                    appliedUaMetadataOverride = true
                }
            }
        }

        try {
            cookieManager.setAcceptThirdPartyCookies(webView, !settings.blockThirdPartyCookies)
        } catch (_: Throwable) {
        }

        val webContentDark = isWebContentDark(settings.dayNightMode, isSystemNightMode)
        webView.setBackgroundColor(computeDarkBackgroundColor(webContentDark, settings.allowDarkening))

        return AppliedDynamicWebSettings(
            resolvedHeaders = resolvedHeaders,
            appliedUaMetadataOverride = appliedUaMetadataOverride,
        )
    }

    // WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST is @RestrictTo(LIBRARY_GROUP) in androidx.webkit:1.12.1
    // while setRequestedWithHeaderOriginAllowList is public and guarded by isFeatureSupported + runCatching.
    @SuppressLint("RestrictedApi")
    private fun stripRequestedWithHeaderIfSupported(settings: WebSettings) {
        if (WebViewFeature.isFeatureSupported(WebViewFeature.REQUESTED_WITH_HEADER_ALLOW_LIST)) {
            try {
                WebSettingsCompat.setRequestedWithHeaderOriginAllowList(settings, emptySet())
            } catch (_: Throwable) {
            }
        }
    }

    private fun String?.nullIfBlank(): String? = this?.takeIf { it.isNotBlank() }
}
