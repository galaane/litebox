package com.galaane.litebox.core.webview

import com.galaane.litebox.core.model.CoreWebViewSettings
import uniffi.litebox_core.ContentBlockerEngine

/**
 * Outcome of evaluating deliberate manual input submitted from the inline URL bar.
 *
 * Manual URL bar navigation intentionally stays in the active sandbox/profile container
 * (bypassing domain/outbound containment and external-browser link routing) while strictly
 * enforcing HTTP(S) scheme validation, proxy fail-closed blocking, content blocking, and
 * tracking parameter stripping with post-clean re-validation.
 */
internal sealed interface OmniboxNavigationDecision {
    /** Ignore blank or whitespace-only input without triggering navigation or error feedback. */
    data object Ignore : OmniboxNavigationDecision

    /** Reject input that could not be normalized to a valid `http://` or `https://` URL with a host. */
    data class InvalidScheme(val rejectedUrl: String) : OmniboxNavigationDecision

    /** Block navigation to [url] with [reason] after enforcing security gates. */
    data class Blocked(
        val url: String,
        val reason: PageBlockReason,
        val removedTrackingParamCount: Int = 0,
    ) : OmniboxNavigationDecision

    /** Load validated HTTP(S) [url] directly inside the active container's `CoreWebView`. */
    data class LoadUrl(
        val url: String,
        val removedTrackingParamCount: Int = 0,
    ) : OmniboxNavigationDecision
}

/**
 * Evaluates raw URL bar [rawInput] strictly as a URL or search query (never raw HTML).
 *
 * Enforces HTTP(S)-only scheme validation, proxy fail-closed gating, content blocking,
 * and tracking URL cleaning with full post-clean re-validation because programmatic
 * `WebView.loadUrl` bypasses `shouldOverrideUrlLoading`.
 */
internal fun evaluateOmniboxNavigation(
    rawInput: String,
    searchTemplate: String,
    settings: CoreWebViewSettings,
    contentBlocker: ContentBlockerEvaluator,
    trackingCleaner: TrackingUrlCleaner,
    proxyGate: ProxyGateProvider,
    normalizeUrl: (String, String, ContentBlockerEngine?) -> String?,
    currentBlocker: () -> ContentBlockerEngine?,
): OmniboxNavigationDecision {
    val trimmed = rawInput.trim()
    if (trimmed.isEmpty()) return OmniboxNavigationDecision.Ignore

    val candidateUrl = runCatching {
        normalizeUrl(trimmed, searchTemplate, currentBlocker())
    }.getOrNull()?.trim()

    if (candidateUrl.isNullOrEmpty()) {
        return OmniboxNavigationDecision.InvalidScheme(trimmed)
    }

    if (!ExternalIntentSanitizer.isAllowedHttpRedirectFallback(candidateUrl)) {
        return OmniboxNavigationDecision.InvalidScheme(candidateUrl)
    }

    if (isProxyBlockedSafe(proxyGate)) {
        return OmniboxNavigationDecision.Blocked(candidateUrl, PageBlockReason.PROXY_UNAVAILABLE)
    }

    if (settings.blockMalware && isUrlBlockedSafe(contentBlocker, candidateUrl)) {
        return OmniboxNavigationDecision.Blocked(candidateUrl, PageBlockReason.CONTENT_BLOCKER)
    }

    var effectiveUrl = candidateUrl
    var cleanedChanged = false
    var removedParamCount = 0
    if (runCatching { trackingCleaner.isEnabled() }.getOrDefault(false)) {
        val cleaned = runCatching { trackingCleaner.cleanUrl(candidateUrl) }.getOrNull()
        if (cleaned != null && cleaned.changed) {
            effectiveUrl = cleaned.cleanedUrl.trim()
            cleanedChanged = true
            removedParamCount = cleaned.removedParamCount.toInt()
        }
    }

    if (cleanedChanged) {
        if (!ExternalIntentSanitizer.isAllowedHttpRedirectFallback(effectiveUrl)) {
            return OmniboxNavigationDecision.InvalidScheme(effectiveUrl)
        }
        if (isProxyBlockedSafe(proxyGate)) {
            return OmniboxNavigationDecision.Blocked(
                url = effectiveUrl,
                reason = PageBlockReason.PROXY_UNAVAILABLE,
                removedTrackingParamCount = removedParamCount,
            )
        }
        if (settings.blockMalware && isUrlBlockedSafe(contentBlocker, effectiveUrl)) {
            return OmniboxNavigationDecision.Blocked(
                url = effectiveUrl,
                reason = PageBlockReason.CONTENT_BLOCKER,
                removedTrackingParamCount = removedParamCount,
            )
        }
    }

    return OmniboxNavigationDecision.LoadUrl(
        url = effectiveUrl,
        removedTrackingParamCount = removedParamCount,
    )
}

/** Public outcome of executing a manual URL bar load inside `CoreWebView`. */
enum class OmniboxLoadResult {
    /** Valid HTTP(S) URL load was queued on the active WebView. */
    LOADED,

    /** Navigation was blocked by proxy fail-closed gate or Content Blocker (in-flight load stopped). */
    BLOCKED,

    /** Input was blank or whitespace-only and safely ignored. */
    IGNORED,

    /** Input could not be normalized to a valid `http://` or `https://` URL with a host. */
    INVALID_SCHEME,

    /** The underlying `WebView` is missing or uninitialized (e.g., before cold init or after renderer crash). */
    UNINITIALIZED,
}

/** Dispatches an evaluated [OmniboxNavigationDecision], stopping in-flight loads before reporting blocks. */
internal fun dispatchOmniboxDecision(
    decision: OmniboxNavigationDecision,
    recordTrackingParamsRemoved: (Int) -> Unit,
    stopLoading: () -> Unit,
    onPageBlocked: (String, PageBlockReason) -> Unit,
    onLoadUrl: (String) -> Unit,
): OmniboxLoadResult = when (decision) {
    OmniboxNavigationDecision.Ignore -> OmniboxLoadResult.IGNORED
    is OmniboxNavigationDecision.InvalidScheme -> OmniboxLoadResult.INVALID_SCHEME
    is OmniboxNavigationDecision.Blocked -> {
        if (decision.removedTrackingParamCount > 0) {
            recordTrackingParamsRemoved(decision.removedTrackingParamCount)
        }
        stopLoading()
        onPageBlocked(decision.url, decision.reason)
        OmniboxLoadResult.BLOCKED
    }
    is OmniboxNavigationDecision.LoadUrl -> {
        if (decision.removedTrackingParamCount > 0) {
            recordTrackingParamsRemoved(decision.removedTrackingParamCount)
        }
        onLoadUrl(decision.url)
        OmniboxLoadResult.LOADED
    }
}

private fun isProxyBlockedSafe(proxyGate: ProxyGateProvider): Boolean =
    runCatching { proxyGate.isProxyBlocked() }.getOrDefault(true)

private fun isUrlBlockedSafe(contentBlocker: ContentBlockerEvaluator, url: String): Boolean =
    runCatching { contentBlocker.isUrlBlocked(url) }.getOrDefault(false)
