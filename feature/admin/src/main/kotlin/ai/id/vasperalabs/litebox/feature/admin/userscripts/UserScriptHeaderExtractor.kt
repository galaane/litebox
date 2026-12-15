package ai.id.vasperalabs.litebox.feature.admin.userscripts

import uniffi.litebox_core.UserScriptHeaderEntry

/** Helpers for extracting normalized UserScript header metadata values across Admin VMs. */
internal object UserScriptHeaderExtractor {
    fun extractMatchPatterns(headers: List<UserScriptHeaderEntry>): List<String> {
        val matches = collectNonBlankValues(headers, "@match")
        if (matches.isNotEmpty()) return matches
        return collectNonBlankValues(headers, "@include")
    }

    fun firstNonBlankValue(headers: List<UserScriptHeaderEntry>, key: String): String? =
        headers.firstOrNull { it.key.equals(key, ignoreCase = true) }
            ?.values
            ?.firstOrNull { it.isNotBlank() }
            ?.trim()

    fun collectNonBlankValues(headers: List<UserScriptHeaderEntry>, key: String): List<String> =
        headers.filter { it.key.equals(key, ignoreCase = true) }
            .flatMap { it.values }
            .map { it.trim() }
            .filter { it.isNotEmpty() }
}
