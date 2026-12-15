package ai.id.vasperalabs.litebox.core.domain.useragent

import ai.id.vasperalabs.litebox.core.database.LiteAppRepository
import ai.id.vasperalabs.litebox.core.database.UserAgentPresetRepository
import ai.id.vasperalabs.litebox.core.domain.runCancellableCatching
import ai.id.vasperalabs.litebox.core.model.DomainUserAgentRuleValidator
import ai.id.vasperalabs.litebox.core.model.UserAgentPreset

/** Result of an atomic User-Agent preset mutation paired with refreshed presets. */
data class PresetMutationResult<T>(
    val applied: Boolean,
    val detail: T,
    val presets: List<UserAgentPreset>,
)

/** Validation error reason for [UserAgentPresetCoordinator.validatePreset]. */
enum class PresetValidationFailure {
    TITLE_BLANK,
    TITLE_TOO_LONG,
    TITLE_CONTROL_CHARS,
    USER_AGENT_BLANK,
    USER_AGENT_TOO_LONG,
    USER_AGENT_INVALID,
    USER_AGENT_DUPLICATE,
}

/** Normalized title + User-Agent pair or validation failure returned by [UserAgentPresetCoordinator.validatePreset]. */
sealed interface PresetValidationResult {
    data class Valid(val title: String, val userAgent: String) : PresetValidationResult
    data class Invalid(
        val failure: PresetValidationFailure,
        val cause: Throwable? = null,
    ) : PresetValidationResult
}

/**
 * Shared coordinator encapsulating atomic User-Agent preset CRUD, pre-mutation v2 migration hooks,
 * and parameterized preset validation across Admin and LiteApp Settings.
 */
class UserAgentPresetCoordinator(
    private val userAgentPresetRepository: UserAgentPresetRepository,
    private val liteAppRepository: LiteAppRepository,
    private val ensureMigratedFn: (suspend () -> Unit)? = null,
    private val propagateToV2DomainRules: Boolean = true,
) {
    /**
     * Validates preset [rawTitle] and [rawUserAgent] with caller-configured title/UA bounds.
     *
     * Admin rejects ISO control characters in titles (`maxTitleLength = 64`), whereas Lite-App
     * Settings sanitizes control-char runs (`maxTitleLength = 128`, `maxUserAgentLength = 512`).
     */
    fun validatePreset(
        rawTitle: String,
        rawUserAgent: String,
        existingPresets: List<UserAgentPreset>,
        editingId: Long? = null,
        maxTitleLength: Int = DEFAULT_ADMIN_MAX_TITLE_LENGTH,
        rejectTitleControlChars: Boolean = true,
        maxUserAgentLength: Int = DomainUserAgentRuleValidator.MAX_USER_AGENT_LENGTH,
    ): PresetValidationResult {
        val processedTitle = if (rejectTitleControlChars) {
            rawTitle.trim()
        } else {
            DomainUserAgentRuleValidator.sanitizeHeaderText(rawTitle)
        }
        if (processedTitle.isEmpty()) {
            return PresetValidationResult.Invalid(PresetValidationFailure.TITLE_BLANK)
        }
        if (processedTitle.length > maxTitleLength) {
            return PresetValidationResult.Invalid(PresetValidationFailure.TITLE_TOO_LONG)
        }
        if (rejectTitleControlChars && processedTitle.any { it.isISOControl() }) {
            return PresetValidationResult.Invalid(PresetValidationFailure.TITLE_CONTROL_CHARS)
        }

        val sanitizedUa = DomainUserAgentRuleValidator
            .sanitizeAndValidateUserAgent(rawUserAgent)
            .getOrElse { err ->
                val normalizedLen = DomainUserAgentRuleValidator.sanitizeHeaderText(rawUserAgent).length
                val failure = if (normalizedLen > maxUserAgentLength) {
                    PresetValidationFailure.USER_AGENT_TOO_LONG
                } else if (DomainUserAgentRuleValidator.sanitizeHeaderText(rawUserAgent).isEmpty()) {
                    PresetValidationFailure.USER_AGENT_BLANK
                } else {
                    PresetValidationFailure.USER_AGENT_INVALID
                }
                return PresetValidationResult.Invalid(failure, cause = err)
            }

        if (sanitizedUa.length > maxUserAgentLength) {
            return PresetValidationResult.Invalid(PresetValidationFailure.USER_AGENT_TOO_LONG)
        }
        if (existingPresets.any { it.userAgent == sanitizedUa && it.id != editingId }) {
            return PresetValidationResult.Invalid(PresetValidationFailure.USER_AGENT_DUPLICATE)
        }
        return PresetValidationResult.Valid(title = processedTitle, userAgent = sanitizedUa)
    }

    /** Adds a custom `USER` preset and returns the refreshed sorted preset list. */
    suspend fun addUserPreset(title: String, userAgent: String): List<UserAgentPreset> {
        userAgentPresetRepository.addUserPreset(title, userAgent)
        return userAgentPresetRepository.getAllPresets()
    }

    /**
     * Runs best-effort v1->v2 migration, atomically updates `USER` preset [id] across Lite-Apps and
     * v2 domain rules, and reloads the updated preset catalog.
     */
    suspend fun updateUserPresetAtomically(
        id: Long,
        title: String,
        newUserAgent: String,
        propagateToLiteApps: Boolean = true,
    ): PresetMutationResult<UserAgentPresetRepository.AtomicPresetUpdateResult> {
        runMigrationSafely()
        val result = userAgentPresetRepository.updatePresetAtomically(
            id = id,
            title = title,
            newUserAgent = newUserAgent,
            propagateToLiteApps = propagateToLiteApps,
            propagateToV2DomainRules = propagateToV2DomainRules,
        )
        val refreshed = userAgentPresetRepository.getAllPresets()
        return PresetMutationResult(
            applied = result.updatedPreset,
            detail = result,
            presets = refreshed,
        )
    }

    /**
     * Runs best-effort v1->v2 migration, atomically deletes `USER` preset [id] (resetting affected
     * Lite-Apps when [resetLiteApps] is `true`), and reloads the updated preset catalog.
     */
    suspend fun deleteUserPresetAtomically(
        id: Long,
        resetLiteApps: Boolean = true,
    ): PresetMutationResult<UserAgentPresetRepository.AtomicPresetDeleteResult> {
        runMigrationSafely()
        val result = userAgentPresetRepository.deletePresetAtomically(
            id = id,
            resetLiteApps = resetLiteApps,
        )
        val refreshed = userAgentPresetRepository.getAllPresets()
        return PresetMutationResult(
            applied = result.deletedPreset,
            detail = result,
            presets = refreshed,
        )
    }

    /** Returns how many saved Lite-Apps currently use [userAgent], or `0` on failure. */
    suspend fun countAffectedLiteApps(userAgent: String): Int =
        runCancellableCatching {
            liteAppRepository.countLiteAppsUsingUserAgent(userAgent)
        }.getOrDefault(0)

    /** Best-effort reload of all presets, falling back to [fallback] if DB read fails. */
    suspend fun safeGetAllPresets(fallback: List<UserAgentPreset>): List<UserAgentPreset> =
        runCancellableCatching {
            userAgentPresetRepository.getAllPresets()
        }.getOrDefault(fallback)

    /** Best-effort pre-mutation migration hook (`StorageV2Migrator.ensureMigrated`). */
    suspend fun runMigrationSafely() {
        val migrate = ensureMigratedFn ?: return
        runCancellableCatching { migrate() }
    }

    companion object {
        const val DEFAULT_ADMIN_MAX_TITLE_LENGTH: Int = 64
    }
}
