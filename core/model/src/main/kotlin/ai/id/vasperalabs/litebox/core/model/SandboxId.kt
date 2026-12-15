package ai.id.vasperalabs.litebox.core.model

import kotlinx.serialization.Serializable

/**
 * Canonical container identifier covering the 22 built-in process sandboxes and up to 64
 * WebView Multi-Profile custom containers (`profile.<slug>`).
 */
@Serializable
sealed interface SandboxId {
    val storageKey: String
    val routeKey: String
    val isBuiltIn: Boolean
    val isCustomProfile: Boolean

    /** Built-in Android process-isolated sandbox (`DEFAULT`, `INCOGNITO`, or colored `:sandbox.<color>`). */
    @Serializable
    data class BuiltIn(val sandbox: Sandbox) : SandboxId {
        override val storageKey: String get() = sandbox.suffix
        override val routeKey: String get() = if (sandbox == Sandbox.DEFAULT) DEFAULT_ROUTE_KEY else sandbox.suffix
        override val isBuiltIn: Boolean get() = true
        override val isCustomProfile: Boolean get() = false
    }

    /** WebView Multi-Profile custom container stored in `:main` (`profile.<slug>`). */
    @Serializable
    data class CustomProfile(val profileId: String) : SandboxId {
        init {
            require(isValidCustomProfileId(profileId)) {
                "Invalid custom profileId: $profileId"
            }
        }

        override val storageKey: String get() = profileId
        override val routeKey: String get() = profileId
        override val isBuiltIn: Boolean get() = false
        override val isCustomProfile: Boolean get() = true
    }

    companion object {
        const val DEFAULT_ROUTE_KEY: String = "default"
        const val CUSTOM_PROFILE_PREFIX: String = "profile."
        const val MAX_CUSTOM_PROFILES: Int = 64
        val CUSTOM_PROFILE_ID_REGEX: Regex = Regex("^profile\\.[a-z0-9][a-z0-9_-]{1,31}$")

        /** Returns `true` when [raw] matches the strict `profile.<slug>` custom container ID grammar. */
        fun isValidCustomProfileId(raw: String): Boolean = CUSTOM_PROFILE_ID_REGEX.matches(raw)

        /** Parses a storage key or route key into a [SandboxId], returning `null` if invalid. */
        fun parse(raw: String?): SandboxId? {
            if (raw == null) return null
            if (raw.isEmpty() || raw == DEFAULT_ROUTE_KEY || raw == DEFAULT_LITE_APP_KEY) {
                return BuiltIn(Sandbox.DEFAULT)
            }
            Sandbox.entries.firstOrNull { it.suffix == raw }?.let { return BuiltIn(it) }
            if (isValidCustomProfileId(raw)) {
                return CustomProfile(raw)
            }
            return null
        }

        /** Parses [raw] into a [SandboxId], falling back to [BuiltIn] [Sandbox.DEFAULT] when invalid. */
        fun parseOrDefault(raw: String?): SandboxId = parse(raw) ?: BuiltIn(Sandbox.DEFAULT)

        /** Wraps a built-in [Sandbox] in [SandboxId.BuiltIn]. */
        fun fromBuiltIn(sandbox: Sandbox): BuiltIn = BuiltIn(sandbox)
    }
}
