package ai.id.vasperalabs.litebox.workers

import ai.id.vasperalabs.litebox.core.database.DomainUserAgentRuleRepository
import ai.id.vasperalabs.litebox.core.model.CoreWebViewSettings
import ai.id.vasperalabs.litebox.core.model.UserAgentRuleMatcher
import ai.id.vasperalabs.litebox.core.network.OAuthHostsMatcher
import ai.id.vasperalabs.litebox.core.prefs.PrefsRepository
import ai.id.vasperalabs.litebox.core.rustbridge.RustCoreBridge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uniffi.litebox_core.UserAgentResolution

/**
 * Resolves the effective `User-Agent` header for background feed/monitor syncs and endpoint tests
 * using owning Lite-App base settings, global per-domain rules, and OAuth auto-fallback.
 */
class EndpointUserAgentResolver(
    private val prefsRepository: PrefsRepository,
    private val oAuthHostsMatcher: OAuthHostsMatcher,
    private val chromeMajorVersionProvider: () -> String,
    private val resolveUserAgentFn: (
        chromeMajorVersion: String,
        settingValue: String?,
        desktopMode: Boolean,
    ) -> UserAgentResolution = RustCoreBridge::resolveUserAgent,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val domainUserAgentRuleRepository: DomainUserAgentRuleRepository? = null,
    private val ensureMigratedFn: (suspend () -> Unit)? = null,
) {
    /** Resolves and control-char-sanitizes the effective `User-Agent` string for endpoint [url] and [baseSettings]. */
    suspend fun resolveForUrl(
        url: String,
        baseSettings: CoreWebViewSettings,
    ): String = withContext(ioDispatcher) {
        val rules = if (domainUserAgentRuleRepository != null) {
            try {
                ensureMigratedFn?.invoke()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Best-effort migration before reading v2 UA rules.
            }
            domainUserAgentRuleRepository.getAllRules()
        } else {
            emptyList()
        }
        val oauthCompatEnabled = prefsRepository.isOAuthUaCompatEnabled()
        if (oauthCompatEnabled) {
            try {
                oAuthHostsMatcher.warmUp()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Best-effort warm-up: bundled OAuth baseline remains available on fetch/cache failure.
            }
        }
        val effective = UserAgentRuleMatcher.resolve(
            url = url,
            baseSettings = baseSettings,
            rules = rules,
            oauthCompatEnabled = oauthCompatEnabled,
            isOAuthUrl = oAuthHostsMatcher::isOAuthUrlCached,
        )
        val resolved = resolveUserAgentFn(
            chromeMajorVersionProvider(),
            effective.userAgent,
            effective.desktopMode,
        )
        resolved.userAgent.replace(HEADER_CONTROL_CHAR_REGEX, " ").trim()
    }

    private companion object {
        private val HEADER_CONTROL_CHAR_REGEX = Regex("[\\u0000-\\u001F\\u007F-\\u009F]+")
    }
}
