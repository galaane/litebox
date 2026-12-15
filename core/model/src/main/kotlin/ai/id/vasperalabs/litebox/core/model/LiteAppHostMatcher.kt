package ai.id.vasperalabs.litebox.core.model

/** Pure-Kotlin 3-tier host/port matcher mapping an incoming HTTP(S) URL to the best installed [LiteApp]. */
object LiteAppHostMatcher {
    private data class NormalizedEndpoint(
        val host: String,
        val port: Int,
    )

    /** Returns the highest-priority [LiteApp] matching [targetUrl] (exact host -> target eTLD+1 -> shared eTLD+1), skipping `DEFAULT`. */
    fun findBestMatch(
        targetUrl: String,
        liteApps: List<LiteApp>,
        effectiveTldPlusOne: (String) -> String?,
    ): LiteApp? {
        val target = parseEndpoint(targetUrl) ?: return null
        val candidates = liteApps.mapNotNull { app ->
            if (app.key == DEFAULT_LITE_APP_KEY) return@mapNotNull null
            parseEndpoint(app.startUrl)?.let { endpoint -> app to endpoint }
        }
        if (candidates.isEmpty()) return null

        // Tier 1: exact normalized host + effective port (works for IPs and localhost too).
        candidates.firstOrNull { (_, endpoint) ->
            endpoint.port == target.port && endpoint.host == target.host
        }?.let { return it.first }

        val targetEtld = normalizeHost(effectiveTldPlusOne(target.host)) ?: return null

        // Tier 2: target's eTLD+1 equals candidate's exact host + effective port.
        candidates.firstOrNull { (_, endpoint) ->
            endpoint.port == target.port && endpoint.host == targetEtld
        }?.let { return it.first }

        // Tier 3: target's eTLD+1 equals candidate's eTLD+1 + effective port.
        return candidates.firstOrNull { (_, endpoint) ->
            endpoint.port == target.port && normalizeHost(effectiveTldPlusOne(endpoint.host)) == targetEtld
        }?.first
    }

    private fun parseEndpoint(rawUrl: String): NormalizedEndpoint? =
        HttpUrlHostParser.parseHttpHostAndPort(rawUrl)?.let { parsed ->
            NormalizedEndpoint(host = parsed.normalizedHost, port = parsed.effectivePort)
        }

    private fun normalizeHost(rawHost: String?): String? =
        HttpUrlHostParser.normalizeHost(rawHost)
}
