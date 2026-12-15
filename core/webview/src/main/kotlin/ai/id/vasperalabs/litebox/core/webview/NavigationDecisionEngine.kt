package ai.id.vasperalabs.litebox.core.webview

import ai.id.vasperalabs.litebox.core.model.CoreWebViewSettings
import ai.id.vasperalabs.litebox.core.model.DomainContainmentMatch
import ai.id.vasperalabs.litebox.core.model.OpenLinksMode
import ai.id.vasperalabs.litebox.core.model.OutboundContainmentMode
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxId
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.Locale

/** Result of evaluating a WebView navigation or subframe request against LiteBox security and routing policies. */
sealed interface NavigationDecision {
    /** Invoke a matching main-frame [SpecialUrlHandler] instead of loading [url]. */
    data class InvokeSpecialHandler(val handler: SpecialUrlHandler, val url: String) : NavigationDecision

    /** Block a top-level navigation to [url] with [reason]. */
    data class Blocked(val url: String, val reason: PageBlockReason) : NavigationDecision

    /** Silently suppress a subframe load to [url] with [reason] without replacing the top-level page. */
    data class BlockSubframe(val url: String, val reason: PageBlockReason) : NavigationDecision

    /** Launch a sanitized non-HTTP(S) external intent for [url]. */
    data class LaunchNonHttpIntent(val url: String) : NavigationDecision

    /** Reload main-frame navigation with tracking-stripped [cleanedUrl] and [removedParamCount]. */
    data class ReloadCleanedUrl(val cleanedUrl: String, val removedParamCount: Int) : NavigationDecision

    /** Allow main-frame HTTP(S) navigation to [url] inside `CoreWebView`. */
    data class AllowInApp(val url: String) : NavigationDecision

    /** Allow subframe HTTP(S) or `about:blank` navigation to [url] inside Chromium. */
    data class AllowSubframe(val url: String) : NavigationDecision

    /** Route main-frame third-party HTTP(S) navigation to [url] in an external browser. */
    data class RouteExternalBrowser(val url: String) : NavigationDecision

    /** Route main-frame HTTP(S) navigation to [url] in owning container [targetSandboxId]. */
    data class RouteToSandbox(
        val url: String,
        val targetSandboxId: SandboxId,
        val matchedPattern: String,
    ) : NavigationDecision

    /** Route main-frame outbound HTTP(S) navigation to [url] in `:incognito`. */
    data class RouteToIncognito(val url: String) : NavigationDecision
}

/** Evaluates `shouldOverrideUrlLoading` decisions with strict main-frame vs subframe and scheme hardening. */
class NavigationDecisionEngine(
    private val contentBlocker: ContentBlockerEvaluator,
    private val trackingCleaner: TrackingUrlCleaner,
    private val oAuthAllowlist: OAuthAllowlistEvaluator,
) {
    /** Evaluates [url] for [isForMainFrame] and [hasGesture] using [settings], [incognito], containment, and proxy state. */
    fun evaluate(
        url: String,
        settings: CoreWebViewSettings,
        incognito: Boolean,
        primaryHostEtldPlusOne: String?,
        specialUrlHandlers: List<SpecialUrlHandler>,
        isForMainFrame: Boolean = true,
        hasGesture: Boolean = true,
        currentSandboxId: SandboxId = SandboxId.BuiltIn(if (incognito) Sandbox.INCOGNITO else Sandbox.DEFAULT),
        outboundContainmentMode: OutboundContainmentMode = OutboundContainmentMode.ALLOW_ALL,
        isExplicitLiteAppHomeHost: Boolean = false,
        domainContainmentResolver: (url: String) -> DomainContainmentMatch? = { null },
        isProxyBlocked: Boolean = false,
        domainContainmentHostResolver: ((normalizedHost: String, fallbackUrl: String) -> DomainContainmentMatch?)? = null,
    ): NavigationDecision {
        val trimmedUrl = url.trim()

        // 1. Special handlers run only for main-frame navigations.
        if (isForMainFrame) {
            val matchedHandler = specialUrlHandlers.firstOrNull { it.matches(trimmedUrl) }
            if (matchedHandler != null) {
                return NavigationDecision.InvokeSpecialHandler(matchedHandler, trimmedUrl)
            }
        }

        // 2. Allow about:blank cleanly without blocker or external routing.
        if (trimmedUrl.equals("about:blank", ignoreCase = true)) {
            return if (isForMainFrame) {
                NavigationDecision.AllowInApp(trimmedUrl)
            } else {
                NavigationDecision.AllowSubframe(trimmedUrl)
            }
        }

        val scheme = extractScheme(trimmedUrl)
        val isHttpOrHttps = scheme.isHttpOrHttpsScheme()

        // 3. Proxy fail-closed gate blocks both main-frame and subframe HTTP(S) loads before any routing.
        if (isProxyBlocked && isHttpOrHttps) {
            return blockForFrame(trimmedUrl, PageBlockReason.PROXY_UNAVAILABLE, isForMainFrame)
        }

        // 4. Content blocker check on raw URL first (so blocked redirector hosts reject immediately).
        if (settings.blockMalware && isUrlBlockedSafe(trimmedUrl)) {
            return blockForFrame(trimmedUrl, PageBlockReason.CONTENT_BLOCKER, isForMainFrame)
        }

        val rawParsedHttpUrl = if (isHttpOrHttps) trimmedUrl.toHttpUrlOrNull() else null

        // Non-HTTP(S) and subframe navigations bypass main-frame tracking cleaning and browser/sandbox routing.
        if (!isForMainFrame || !isHttpOrHttps) {
            evaluateSchemeAndInstallGuards(
                targetUrl = trimmedUrl,
                scheme = scheme,
                isHttpOrHttps = isHttpOrHttps,
                parsedHttpUrl = rawParsedHttpUrl,
                settings = settings,
                incognito = incognito,
                primaryHostEtldPlusOne = primaryHostEtldPlusOne,
                isForMainFrame = isForMainFrame,
                hasGesture = hasGesture,
                currentSandboxId = currentSandboxId,
                outboundContainmentMode = outboundContainmentMode,
                isExplicitLiteAppHomeHost = isExplicitLiteAppHomeHost,
                domainContainmentResolver = domainContainmentResolver,
                domainContainmentHostResolver = domainContainmentHostResolver,
                isProxyBlocked = isProxyBlocked,
            )?.let { return it }

            return NavigationDecision.AllowSubframe(trimmedUrl)
        }

        // 5. Main-frame HTTP(S) tracking redirect/parameter stripping before containment and target guards.
        var effectiveUrl = trimmedUrl
        var cleanedChanged = false
        var removedParamCount = 0
        if (runCatching { trackingCleaner.isEnabled() }.getOrDefault(false)) {
            val cleaned = runCatching { trackingCleaner.cleanUrl(trimmedUrl) }.getOrNull()
            if (cleaned != null && cleaned.changed) {
                effectiveUrl = cleaned.cleanedUrl.trim()
                cleanedChanged = true
                removedParamCount = cleaned.removedParamCount.toInt()
            }
        }

        val effectiveScheme = if (cleanedChanged) extractScheme(effectiveUrl) else scheme
        val effectiveIsHttpOrHttps = if (cleanedChanged) effectiveScheme.isHttpOrHttpsScheme() else true

        // 6. Re-evaluate proxy & malware on unwrapped/cleaned target, then Play Store & unsafe scheme guards.
        if (cleanedChanged) {
            if (isProxyBlocked && effectiveIsHttpOrHttps) {
                return finishCleanedNonReload(
                    decision = NavigationDecision.Blocked(effectiveUrl, PageBlockReason.PROXY_UNAVAILABLE),
                    cleanedChanged = true,
                    removedParamCount = removedParamCount,
                )
            }
            if (settings.blockMalware && isUrlBlockedSafe(effectiveUrl)) {
                return finishCleanedNonReload(
                    decision = NavigationDecision.Blocked(effectiveUrl, PageBlockReason.CONTENT_BLOCKER),
                    cleanedChanged = true,
                    removedParamCount = removedParamCount,
                )
            }
        }

        val effectiveParsedHttpUrl = when {
            !effectiveIsHttpOrHttps -> null
            cleanedChanged -> effectiveUrl.toHttpUrlOrNull()
            else -> rawParsedHttpUrl
        }
        evaluateSchemeAndInstallGuards(
            targetUrl = effectiveUrl,
            scheme = effectiveScheme,
            isHttpOrHttps = effectiveIsHttpOrHttps,
            parsedHttpUrl = effectiveParsedHttpUrl,
            settings = settings,
            incognito = incognito,
            primaryHostEtldPlusOne = primaryHostEtldPlusOne,
            isForMainFrame = true,
            hasGesture = hasGesture,
            currentSandboxId = currentSandboxId,
            outboundContainmentMode = outboundContainmentMode,
            isExplicitLiteAppHomeHost = isExplicitLiteAppHomeHost,
            domainContainmentResolver = domainContainmentResolver,
            domainContainmentHostResolver = domainContainmentHostResolver,
            isProxyBlocked = isProxyBlocked,
        )?.let { guardDecision ->
            return finishCleanedNonReload(
                decision = guardDecision,
                cleanedChanged = cleanedChanged,
                removedParamCount = removedParamCount,
            )
        }

        val normalizedHost = normalizeHttpHost(effectiveParsedHttpUrl?.host)
        val targetEtld = normalizedHost?.let { host ->
            runCatching { contentBlocker.effectiveTldPlusOne(host) }.getOrNull() ?: host
        }
        val normalizedPrimaryHost = normalizeHttpHost(primaryHostEtldPlusOne)
        val isSamePrimarySite = normalizedPrimaryHost != null &&
            targetEtld != null &&
            normalizedPrimaryHost.equals(targetEtld, ignoreCase = true)
        val effectiveExplicitLiteAppHomeHost = isExplicitLiteAppHomeHost && isSamePrimarySite
        val isOAuth = runCatching {
            if (normalizedHost != null) {
                oAuthAllowlist.isOAuthHostImmediate(normalizedHost, effectiveUrl)
            } else {
                oAuthAllowlist.isOAuthUrlImmediate(effectiveUrl)
            }
        }.getOrDefault(false)

        // 7. Target container handoff (main-frame, non-incognito, OAuth & explicit Lite-App home host exempt).
        val ownerMatch = if (!incognito && !isOAuth && !effectiveExplicitLiteAppHomeHost) {
            runCatching {
                if (normalizedHost != null && domainContainmentHostResolver != null) {
                    domainContainmentHostResolver(normalizedHost, effectiveUrl)
                } else {
                    domainContainmentResolver(effectiveUrl)
                }
            }.getOrNull()
        } else {
            null
        }
        if (ownerMatch != null && ownerMatch.ownerSandboxId != currentSandboxId) {
            return finishCleanedNonReload(
                decision = NavigationDecision.RouteToSandbox(
                    url = effectiveUrl,
                    targetSandboxId = ownerMatch.ownerSandboxId,
                    matchedPattern = ownerMatch.matchedPattern,
                ),
                cleanedChanged = cleanedChanged,
                removedParamCount = removedParamCount,
            )
        }

        // 8. Source outbound policy for non-incognito links outside primary eTLD+1, rules, and OAuth.
        if (!incognito && ownerMatch == null && !isSamePrimarySite && !isOAuth && !effectiveExplicitLiteAppHomeHost) {
            when (outboundContainmentMode) {
                OutboundContainmentMode.ALLOW_ALL -> Unit
                OutboundContainmentMode.ROUTE_TO_INCOGNITO ->
                    return finishCleanedNonReload(
                        decision = NavigationDecision.RouteToIncognito(effectiveUrl),
                        cleanedChanged = cleanedChanged,
                        removedParamCount = removedParamCount,
                    )
                OutboundContainmentMode.ROUTE_EXTERNAL_BROWSER ->
                    return finishCleanedNonReload(
                        decision = NavigationDecision.RouteExternalBrowser(effectiveUrl),
                        cleanedChanged = cleanedChanged,
                        removedParamCount = removedParamCount,
                    )
                OutboundContainmentMode.BLOCK ->
                    return finishCleanedNonReload(
                        decision = NavigationDecision.Blocked(effectiveUrl, PageBlockReason.DOMAIN_CONTAINMENT),
                        cleanedChanged = cleanedChanged,
                        removedParamCount = removedParamCount,
                    )
            }
        }

        // 9. Main-frame in-app vs external browser routing; ReloadCleanedUrl only when staying in-app.
        val isOwnedByCurrentSandbox = ownerMatch?.ownerSandboxId == currentSandboxId
        val stayInApp = settings.openLinks == OpenLinksMode.IN_APP ||
            incognito ||
            isSamePrimarySite ||
            isOAuth ||
            isOwnedByCurrentSandbox

        return if (!stayInApp) {
            finishCleanedNonReload(
                decision = NavigationDecision.RouteExternalBrowser(effectiveUrl),
                cleanedChanged = cleanedChanged,
                removedParamCount = removedParamCount,
            )
        } else if (cleanedChanged) {
            NavigationDecision.ReloadCleanedUrl(effectiveUrl, removedParamCount)
        } else {
            NavigationDecision.AllowInApp(effectiveUrl)
        }
    }

    private fun evaluateSchemeAndInstallGuards(
        targetUrl: String,
        scheme: String?,
        isHttpOrHttps: Boolean,
        parsedHttpUrl: okhttp3.HttpUrl?,
        settings: CoreWebViewSettings,
        incognito: Boolean,
        primaryHostEtldPlusOne: String?,
        isForMainFrame: Boolean,
        hasGesture: Boolean,
        currentSandboxId: SandboxId,
        outboundContainmentMode: OutboundContainmentMode,
        isExplicitLiteAppHomeHost: Boolean,
        domainContainmentResolver: (url: String) -> DomainContainmentMatch?,
        domainContainmentHostResolver: ((normalizedHost: String, fallbackUrl: String) -> DomainContainmentMatch?)?,
        isProxyBlocked: Boolean,
    ): NavigationDecision? {
        // App Store install guard (market://, play.app.goo.gl, play.google.com).
        val normalizedHost = normalizeHttpHost(parsedHttpUrl?.host)
        val isPlayStoreTarget = scheme.equals("market", ignoreCase = true) ||
            normalizedHost in PLAY_STORE_HOSTS
        if (isPlayStoreTarget && !settings.allowAppInstalls) {
            return blockForFrame(targetUrl, PageBlockReason.APP_INSTALL_ATTEMPT, isForMainFrame)
        }

        if (scheme.equals("intent", ignoreCase = true)) {
            evaluateIntentUriGuard(
                targetUrl = targetUrl,
                settings = settings,
                incognito = incognito,
                primaryHostEtldPlusOne = primaryHostEtldPlusOne,
                isForMainFrame = isForMainFrame,
                currentSandboxId = currentSandboxId,
                outboundContainmentMode = outboundContainmentMode,
                isExplicitLiteAppHomeHost = isExplicitLiteAppHomeHost,
                domainContainmentResolver = domainContainmentResolver,
                domainContainmentHostResolver = domainContainmentHostResolver,
                isProxyBlocked = isProxyBlocked,
            )?.let { return it }
        }

        // Non-HTTP(S) scheme guard.
        if (!isHttpOrHttps) {
            val normalizedScheme = scheme?.lowercase(Locale.US)
            if (normalizedScheme == null || normalizedScheme in UNSAFE_WEB_SCHEMES) {
                return blockForFrame(targetUrl, PageBlockReason.NON_HTTP_URL, isForMainFrame)
            }
            return if (settings.allowAppLaunches && (isForMainFrame || hasGesture)) {
                NavigationDecision.LaunchNonHttpIntent(targetUrl)
            } else {
                blockForFrame(targetUrl, PageBlockReason.NON_HTTP_URL, isForMainFrame)
            }
        }
        return null
    }

    private fun evaluateIntentUriGuard(
        targetUrl: String,
        settings: CoreWebViewSettings,
        incognito: Boolean,
        primaryHostEtldPlusOne: String?,
        isForMainFrame: Boolean,
        currentSandboxId: SandboxId,
        outboundContainmentMode: OutboundContainmentMode,
        isExplicitLiteAppHomeHost: Boolean,
        domainContainmentResolver: (url: String) -> DomainContainmentMatch?,
        domainContainmentHostResolver: ((normalizedHost: String, fallbackUrl: String) -> DomainContainmentMatch?)?,
        isProxyBlocked: Boolean,
    ): NavigationDecision? {
        val parsed = IntentUriInspector.parse(targetUrl) ?: return null

        if (parsed.innerScheme != null && parsed.innerScheme in UNSAFE_INTENT_INNER_SCHEMES) {
            return blockForFrame(targetUrl, PageBlockReason.NON_HTTP_URL, isForMainFrame)
        }
        val fallbackScheme = parsed.fallbackUrl?.let(::extractScheme)?.lowercase(Locale.US)
        if (fallbackScheme != null && fallbackScheme in UNSAFE_INTENT_INNER_SCHEMES) {
            return blockForFrame(targetUrl, PageBlockReason.NON_HTTP_URL, isForMainFrame)
        }

        val reconstructedIsHttp = parsed.reconstructedUrl?.let { extractScheme(it).isHttpOrHttpsScheme() } == true
        val fallbackIsHttp = parsed.fallbackUrl?.let { extractScheme(it).isHttpOrHttpsScheme() } == true
        if (isProxyBlocked && (reconstructedIsHttp || fallbackIsHttp)) {
            return blockForFrame(targetUrl, PageBlockReason.PROXY_UNAVAILABLE, isForMainFrame)
        }

        if (settings.blockMalware) {
            val blockedByContentBlocker = parsed.reconstructedUrl?.let(::isUrlBlockedSafe) == true ||
                parsed.fallbackUrl?.let(::isUrlBlockedSafe) == true ||
                parsed.authorityHost?.let(::isHostBlockedSafe) == true
            if (blockedByContentBlocker) {
                return blockForFrame(targetUrl, PageBlockReason.CONTENT_BLOCKER, isForMainFrame)
            }
        }

        if (!settings.allowAppInstalls) {
            val targetsPlayStore = parsed.packageName.equals(PLAY_STORE_PACKAGE, ignoreCase = true) ||
                parsed.innerScheme.equals("market", ignoreCase = true) ||
                parsed.reconstructedUrl?.let(::isPlayStoreTargetUrl) == true ||
                parsed.fallbackUrl?.let(::isPlayStoreTargetUrl) == true
            if (targetsPlayStore) {
                return blockForFrame(targetUrl, PageBlockReason.APP_INSTALL_ATTEMPT, isForMainFrame)
            }
        }

        if (!incognito && outboundContainmentMode == OutboundContainmentMode.BLOCK) {
            val reconstructedHttpUrl = if (reconstructedIsHttp) parsed.reconstructedUrl.toHttpUrlOrNull() else null
            val fallbackHttpUrl = if (fallbackIsHttp) parsed.fallbackUrl.toHttpUrlOrNull() else null
            if ((reconstructedIsHttp && reconstructedHttpUrl == null) || (fallbackIsHttp && fallbackHttpUrl == null)) {
                return blockForFrame(targetUrl, PageBlockReason.DOMAIN_CONTAINMENT, isForMainFrame)
            }
            val normalizedPrimary = normalizeHttpHost(primaryHostEtldPlusOne)
            for (httpUrl in listOfNotNull(reconstructedHttpUrl, fallbackHttpUrl)) {
                val host = normalizeHttpHost(httpUrl.host)
                val targetEtld = host?.let { h ->
                    runCatching { contentBlocker.effectiveTldPlusOne(h) }.getOrNull() ?: h
                }
                val isSamePrimarySite = normalizedPrimary != null &&
                    targetEtld != null &&
                    normalizedPrimary.equals(targetEtld, ignoreCase = true)
                if (isSamePrimarySite) continue

                val candidateUrlString = httpUrl.toString()
                val isOAuth = runCatching {
                    if (host != null) {
                        oAuthAllowlist.isOAuthHostImmediate(host, candidateUrlString)
                    } else {
                        oAuthAllowlist.isOAuthUrlImmediate(candidateUrlString)
                    }
                }.getOrDefault(false)
                if (isOAuth) continue

                val ownerMatch = runCatching {
                    if (host != null && domainContainmentHostResolver != null) {
                        domainContainmentHostResolver(host, candidateUrlString)
                    } else {
                        domainContainmentResolver(candidateUrlString)
                    }
                }.getOrNull()
                if (ownerMatch?.ownerSandboxId == currentSandboxId) continue

                return blockForFrame(targetUrl, PageBlockReason.DOMAIN_CONTAINMENT, isForMainFrame)
            }
        }

        return null
    }

    private fun isPlayStoreTargetUrl(url: String): Boolean {
        val scheme = extractScheme(url)
        if (scheme.equals("market", ignoreCase = true)) return true
        if (!scheme.isHttpOrHttpsScheme()) return false
        val host = normalizeHttpHost(url.toHttpUrlOrNull()?.host) ?: return false
        return host in PLAY_STORE_HOSTS
    }

    private fun isUrlBlockedSafe(url: String): Boolean =
        runCatching { contentBlocker.isUrlBlocked(url, checkEtld = true) }.getOrDefault(false)

    private fun isHostBlockedSafe(host: String): Boolean =
        runCatching { contentBlocker.isHostBlocked(host, checkEtld = true) }.getOrDefault(false)

    private fun finishCleanedNonReload(
        decision: NavigationDecision,
        cleanedChanged: Boolean,
        removedParamCount: Int,
    ): NavigationDecision {
        // ReloadCleanedUrl accounts in CoreWebViewClient.dispatchNavigationDecision; notify here only for
        // routed/blocked/intent decisions so cleaned parameters are counted once without double-counting.
        if (cleanedChanged && removedParamCount > 0) {
            try {
                trackingCleaner.onTrackingParamsRemoved(removedParamCount)
            } catch (_: Throwable) {
            }
        }
        return decision
    }

    private fun String?.isHttpOrHttpsScheme(): Boolean =
        equals("http", ignoreCase = true) || equals("https", ignoreCase = true)

    private fun blockForFrame(
        url: String,
        reason: PageBlockReason,
        isForMainFrame: Boolean,
    ): NavigationDecision = if (isForMainFrame) {
        NavigationDecision.Blocked(url, reason)
    } else {
        NavigationDecision.BlockSubframe(url, reason)
    }

    private fun extractScheme(trimmedUrl: String): String? {
        val colonIndex = trimmedUrl.indexOf(':')
        if (colonIndex <= 0) return null
        val candidate = trimmedUrl.substring(0, colonIndex)
        if (!candidate[0].isLetter()) return null
        for (index in 1 until candidate.length) {
            val ch = candidate[index]
            if (!ch.isLetterOrDigit() && ch != '+' && ch != '-' && ch != '.') {
                return null
            }
        }
        return candidate
    }

    internal companion object {
        const val PLAY_STORE_PACKAGE: String = "com.android.vending"
        val PLAY_STORE_HOSTS: Set<String> = setOf("play.app.goo.gl", "play.google.com")
        val UNSAFE_WEB_SCHEMES: Set<String> = setOf("file", "content", "javascript", "data", "blob", "about")
        val UNSAFE_INTENT_INNER_SCHEMES: Set<String> = UNSAFE_WEB_SCHEMES + "intent"

        internal fun normalizeHttpHost(rawHost: String?): String? {
            val trimmed = rawHost?.trim()?.lowercase(Locale.ROOT)?.trimEnd('.') ?: return null
            if (trimmed.isEmpty()) return null
            return if (trimmed.startsWith('[') && trimmed.endsWith(']') && trimmed.length > 2) {
                trimmed.substring(1, trimmed.length - 1).takeIf { it.isNotEmpty() }
            } else {
                trimmed
            }
        }
    }
}
