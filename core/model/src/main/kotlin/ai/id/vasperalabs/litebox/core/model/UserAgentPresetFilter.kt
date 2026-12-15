package ai.id.vasperalabs.litebox.core.model

/** Category filter tabs for User-Agent preset browsers and pickers. */
enum class UserAgentCategoryFilter {
    ALL,
    MOBILE,
    DESKTOP,
    CUSTOM,
}

/** Pure-Kotlin classifier and filter for [UserAgentPreset] collections. */
object UserAgentPresetClassifier {
    /**
     * Mirrors `rust/litebox-core/src/utils.rs::parse_os_info` mobile classification:
     * iPhone/iPod -> `true`; iPad -> `false`; otherwise `contains("Mobile")`.
     */
    fun isMobileUserAgent(userAgent: String): Boolean =
        "iPhone" in userAgent ||
            "iPod" in userAgent ||
            ("iPad" !in userAgent && "Mobile" in userAgent)

    /** Classifies [preset] into [UserAgentCategoryFilter.MOBILE] or [UserAgentCategoryFilter.DESKTOP]. */
    fun classifyCategory(preset: UserAgentPreset): UserAgentCategoryFilter =
        if (isMobileUserAgent(preset.userAgent)) {
            UserAgentCategoryFilter.MOBILE
        } else {
            UserAgentCategoryFilter.DESKTOP
        }

    /** Filters [presets] by [category] and case-insensitive substring [query] across title and User-Agent. */
    fun filterPresets(
        presets: List<UserAgentPreset>,
        category: UserAgentCategoryFilter,
        query: String,
    ): List<UserAgentPreset> {
        val trimmedQuery = query.trim()
        return presets.filter { preset ->
            val categoryMatches = when (category) {
                UserAgentCategoryFilter.ALL -> true
                UserAgentCategoryFilter.MOBILE -> isMobileUserAgent(preset.userAgent)
                UserAgentCategoryFilter.DESKTOP -> !isMobileUserAgent(preset.userAgent)
                UserAgentCategoryFilter.CUSTOM -> preset.source == UserAgentSource.USER
            }
            if (!categoryMatches) return@filter false
            if (trimmedQuery.isEmpty()) return@filter true
            preset.title.contains(trimmedQuery, ignoreCase = true) ||
                preset.userAgent.contains(trimmedQuery, ignoreCase = true)
        }
    }
}
