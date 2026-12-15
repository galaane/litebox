package ai.id.vasperalabs.litebox.core.database

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import ai.id.vasperalabs.litebox.core.database.litebox.LiteBoxDatabase
import ai.id.vasperalabs.litebox.core.database.litebox.UserAgentPreset as DbUserAgentPreset
import ai.id.vasperalabs.litebox.core.model.BundledUserAgentItem
import ai.id.vasperalabs.litebox.core.model.DomainUserAgentRuleValidator
import ai.id.vasperalabs.litebox.core.model.UserAgentPreset
import ai.id.vasperalabs.litebox.core.model.UserAgentSource
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/** Repository managing `BUNDLED` and `USER` User-Agent presets in `litebox.db`. */
class UserAgentPresetRepository(
    private val database: LiteBoxDatabase,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    /** Result of an atomic User-Agent preset update and cross-table propagation. */
    data class AtomicPresetUpdateResult(
        val updatedPreset: Boolean,
        val previousUserAgent: String?,
        val updatedLiteAppsCount: Int,
        val updatedDomainRulesCount: Int,
    )

    /** Result of an atomic User-Agent preset deletion and Lite-App fallback reset. */
    data class AtomicPresetDeleteResult(
        val deletedPreset: Boolean,
        val deletedUserAgent: String?,
        val resetLiteAppsCount: Int,
    )

    private val queries get() = database.userAgentPresetQueries

    /** Emits all User-Agent presets sorted with `USER` entries before `BUNDLED` entries. */
    fun observeAllPresets(): Flow<List<UserAgentPreset>> =
        queries.selectAll()
            .asFlow()
            .mapToList(ioDispatcher)
            .map { rows -> rows.map { it.toDomain() } }

    /** Returns all User-Agent presets sorted with `USER` entries before `BUNDLED` entries. */
    suspend fun getAllPresets(): List<UserAgentPreset> = withContext(ioDispatcher) {
        queries.selectAll().executeAsList().map { it.toDomain() }
    }

    /** Returns the count of currently stored `BUNDLED` User-Agent presets. */
    suspend fun getBundledPresetCount(): Int = withContext(ioDispatcher) {
        queries.getBundledPresetCount().executeAsOne().toInt()
    }

    /** Transactionally synchronizes `BUNDLED` presets with [items], removing stale bundled rows and preserving all `USER` rows. */
    suspend fun syncBundledPresets(items: List<BundledUserAgentItem>) {
        withContext(ioDispatcher) {
            val validItems = items.mapNotNull { item ->
                val ua = item.userAgent.trim()
                val title = item.title.trim()
                if (ua.isEmpty() || title.isEmpty()) null else BundledUserAgentItem(title = title, userAgent = ua)
            }.distinctBy { it.userAgent }
            val desiredUserAgents = validItems.mapTo(HashSet(validItems.size)) { it.userAgent }

            database.transaction {
                val existingBundled = queries.getBundledPresets().executeAsList()
                for (row in existingBundled) {
                    if (row.userAgent !in desiredUserAgents) {
                        queries.deleteBundledById(row._id)
                    }
                }
                for (item in validItems) {
                    queries.insertIgnore(
                        userAgent = item.userAgent,
                        title = item.title,
                        source = UserAgentSource.BUNDLED,
                    )
                    queries.updateBundledTitle(
                        title = item.title,
                        userAgent = item.userAgent,
                    )
                }
            }
        }
    }

    /** Inserts or promotes a custom `USER` preset for trimmed non-blank [userAgent] and [title]. */
    suspend fun addUserPreset(title: String, userAgent: String) {
        withContext(ioDispatcher) {
            val (trimmedTitle, trimmedUserAgent) = requirePresetFields(title, userAgent)
            queries.insertUserPreset(userAgent = trimmedUserAgent, title = trimmedTitle)
        }
    }

    /** Updates trimmed non-blank [title] and [userAgent] of preset [id], ignoring `UNIQUE` collisions. */
    suspend fun updatePreset(id: Long, title: String, userAgent: String) {
        withContext(ioDispatcher) {
            val (trimmedTitle, trimmedUserAgent) = requirePresetFields(title, userAgent)
            queries.updatePreset(title = trimmedTitle, userAgent = trimmedUserAgent, id = id)
        }
    }

    /** Deletes preset [id]. */
    suspend fun deletePreset(id: Long) {
        withContext(ioDispatcher) {
            queries.deletePresetById(id)
        }
    }

    /**
     * Atomically updates `USER` preset [id] and propagates any User-Agent change to matching
     * `LiteApp` rows and v2 `DomainUserAgentRule` rows inside a single `litebox.db` transaction.
     */
    suspend fun updatePresetAtomically(
        id: Long,
        title: String,
        newUserAgent: String,
        propagateToLiteApps: Boolean = true,
        propagateToV2DomainRules: Boolean = true,
    ): AtomicPresetUpdateResult {
        val trimmedTitle = title.trim()
        require(trimmedTitle.isNotEmpty()) { "User-Agent preset title must not be blank" }
        val sanitizedNewUa = DomainUserAgentRuleValidator
            .sanitizeAndValidateUserAgent(newUserAgent)
            .getOrThrow()

        return withContext(ioDispatcher) {
            database.transactionWithResult {
                val target = queries.selectById(id).executeAsOneOrNull()
                if (target == null || target.source != UserAgentSource.USER) {
                    return@transactionWithResult AtomicPresetUpdateResult(
                        updatedPreset = false,
                        previousUserAgent = null,
                        updatedLiteAppsCount = 0,
                        updatedDomainRulesCount = 0,
                    )
                }

                queries.updatePreset(title = trimmedTitle, userAgent = sanitizedNewUa, id = id)
                if (queries.changes().executeAsOne() != 1L) {
                    return@transactionWithResult AtomicPresetUpdateResult(
                        updatedPreset = false,
                        previousUserAgent = null,
                        updatedLiteAppsCount = 0,
                        updatedDomainRulesCount = 0,
                    )
                }

                val previousUa = target.userAgent
                val updatedAppsCount = if (propagateToLiteApps && previousUa != sanitizedNewUa) {
                    LiteAppRepository.replaceUserAgentInTransaction(
                        database = database,
                        oldUserAgent = previousUa,
                        sanitizedNewUserAgent = sanitizedNewUa,
                    )
                } else {
                    0
                }
                val updatedRulesCount = if (propagateToV2DomainRules && previousUa != sanitizedNewUa) {
                    DomainUserAgentRuleRepository.replaceUserAgentInRulesInTransaction(
                        database = database,
                        oldUserAgent = previousUa,
                        sanitizedNewUserAgent = sanitizedNewUa,
                        nowMs = clockMs(),
                    )
                } else {
                    0
                }

                AtomicPresetUpdateResult(
                    updatedPreset = true,
                    previousUserAgent = previousUa,
                    updatedLiteAppsCount = updatedAppsCount,
                    updatedDomainRulesCount = updatedRulesCount,
                )
            }
        }
    }

    /**
     * Atomically deletes `USER` preset [id] and optionally resets matching `LiteApp` rows to
     * `USER_AGENT_MOBILE` inside a single `litebox.db` transaction while leaving
     * `DomainUserAgentRule` rows untouched.
     */
    suspend fun deletePresetAtomically(
        id: Long,
        resetLiteApps: Boolean = true,
    ): AtomicPresetDeleteResult = withContext(ioDispatcher) {
        database.transactionWithResult {
            val target = queries.selectById(id).executeAsOneOrNull()
            if (target == null || target.source != UserAgentSource.USER) {
                return@transactionWithResult AtomicPresetDeleteResult(
                    deletedPreset = false,
                    deletedUserAgent = null,
                    resetLiteAppsCount = 0,
                )
            }

            queries.deletePresetById(id)
            if (queries.changes().executeAsOne() != 1L) {
                return@transactionWithResult AtomicPresetDeleteResult(
                    deletedPreset = false,
                    deletedUserAgent = null,
                    resetLiteAppsCount = 0,
                )
            }

            val resetCount = if (resetLiteApps) {
                LiteAppRepository.resetDeletedUserAgentInTransaction(
                    database = database,
                    deletedUserAgent = target.userAgent,
                )
            } else {
                0
            }

            AtomicPresetDeleteResult(
                deletedPreset = true,
                deletedUserAgent = target.userAgent,
                resetLiteAppsCount = resetCount,
            )
        }
    }

    private fun requirePresetFields(title: String, userAgent: String): Pair<String, String> {
        val trimmedTitle = title.trim()
        val trimmedUserAgent = userAgent.trim()
        require(trimmedTitle.isNotEmpty()) { "User-Agent preset title must not be blank" }
        require(trimmedUserAgent.isNotEmpty()) { "User-Agent preset string must not be blank" }
        return trimmedTitle to trimmedUserAgent
    }
}

private fun DbUserAgentPreset.toDomain(): UserAgentPreset = UserAgentPreset(
    id = _id,
    userAgent = userAgent,
    title = title,
    source = source,
)
