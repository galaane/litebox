package ai.id.vasperalabs.litebox.core.database

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import ai.id.vasperalabs.litebox.core.database.litebox.DomainUserAgentRule as DbDomainUserAgentRule
import ai.id.vasperalabs.litebox.core.database.litebox.LiteBoxDatabase
import ai.id.vasperalabs.litebox.core.model.DomainUserAgentRule
import ai.id.vasperalabs.litebox.core.model.DomainUserAgentRuleValidator
import ai.id.vasperalabs.litebox.core.model.MergeDomainRulesResult
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/** Bounded global per-domain User-Agent rule repository backed by `litebox.db` v2. */
class DomainUserAgentRuleRepository(
    private val database: LiteBoxDatabase,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
) {
    private val queries get() = database.sandboxPoliciesQueries

    /** Returns all normalized persisted [DomainUserAgentRule] entries. */
    suspend fun getAllRules(): List<DomainUserAgentRule> = withContext(ioDispatcher) {
        queries.getAllDomainUserAgentRules().executeAsList().map { it.toDomain() }
    }

    /** Emits normalized [DomainUserAgentRule] updates across processes backed by `litebox.db`. */
    fun observeAllRules(): Flow<List<DomainUserAgentRule>> =
        queries.getAllDomainUserAgentRules()
            .asFlow()
            .mapToList(ioDispatcher)
            .map { rows -> rows.map { it.toDomain() } }
            .distinctUntilChanged()

    /**
     * Validates and saves [rule], replacing any matching normalized host pattern or renaming
     * [editingHostPattern], and throws [IllegalStateException] if adding would exceed
     * [DomainUserAgentRuleValidator.MAX_RULES].
     */
    suspend fun upsertRule(rule: DomainUserAgentRule, editingHostPattern: String? = null) {
        val normalizedRule = normalizeAndValidateRuleOrThrow(rule)
        val normalizedEditingHost = normalizeEditingHostPattern(editingHostPattern)

        withContext(ioDispatcher) {
            database.transaction {
                if (normalizedEditingHost != null && normalizedEditingHost != normalizedRule.hostPattern) {
                    queries.deleteDomainUserAgentRule(normalizedEditingHost)
                }
                val existing = queries.getDomainUserAgentRuleByHost(normalizedRule.hostPattern).executeAsOneOrNull()
                if (existing == null) {
                    check(queries.countDomainUserAgentRules().executeAsOne() < DomainUserAgentRuleValidator.MAX_RULES) {
                        "Cannot store more than ${DomainUserAgentRuleValidator.MAX_RULES} domain User-Agent rules"
                    }
                }
                queries.upsertDomainUserAgentRule(
                    hostPattern = normalizedRule.hostPattern,
                    userAgent = normalizedRule.userAgent,
                    enabled = if (normalizedRule.enabled) 1L else 0L,
                    updatedAtMs = clockMs(),
                )
            }
        }
    }

    /** Toggles [enabled] for the rule matching normalized [hostPattern], returning `true` if found. */
    suspend fun setRuleEnabled(hostPattern: String, enabled: Boolean): Boolean {
        val normalizedHost = DomainUserAgentRuleValidator
            .normalizeAndValidateHostPattern(hostPattern)
            .getOrNull()
            ?: return false

        return withContext(ioDispatcher) {
            database.transactionWithResult {
                val existing = queries.getDomainUserAgentRuleByHost(normalizedHost).executeAsOneOrNull()
                    ?: return@transactionWithResult false
                if ((existing.enabled != 0L) != enabled) {
                    queries.setDomainUserAgentRuleEnabled(
                        enabled = if (enabled) 1L else 0L,
                        updatedAtMs = clockMs(),
                        hostPattern = normalizedHost,
                    )
                }
                true
            }
        }
    }

    /** Deletes the rule matching normalized [hostPattern], returning `true` if removed. */
    suspend fun deleteRule(hostPattern: String): Boolean {
        val normalizedHost = DomainUserAgentRuleValidator
            .normalizeAndValidateHostPattern(hostPattern)
            .getOrNull()
            ?: return false

        return withContext(ioDispatcher) {
            database.transactionWithResult {
                val existed = queries.getDomainUserAgentRuleByHost(normalizedHost).executeAsOneOrNull() != null
                if (existed) {
                    queries.deleteDomainUserAgentRule(normalizedHost)
                }
                existed
            }
        }
    }

    /** Rewrites rules matching [oldUserAgent] to [newUserAgent] inside one transaction and returns the updated count. */
    suspend fun replaceUserAgentInRules(oldUserAgent: String, newUserAgent: String): Int {
        if (oldUserAgent.isBlank()) return 0
        val sanitizedNew = DomainUserAgentRuleValidator
            .sanitizeAndValidateUserAgent(newUserAgent)
            .getOrThrow()
        val sanitizedOld = DomainUserAgentRuleValidator
            .sanitizeAndValidateUserAgent(oldUserAgent)
            .getOrNull()
        if (oldUserAgent == sanitizedNew || sanitizedOld == sanitizedNew) return 0

        return withContext(ioDispatcher) {
            database.transactionWithResult {
                replaceUserAgentInRulesInTransaction(
                    database = database,
                    oldUserAgent = oldUserAgent,
                    sanitizedNewUserAgent = sanitizedNew,
                    sanitizedOldUserAgent = sanitizedOld,
                    nowMs = clockMs(),
                )
            }
        }
    }

    /** Validates and merges [rules] by normalized host pattern up to [DomainUserAgentRuleValidator.MAX_RULES]. */
    suspend fun mergeImportedRules(rules: List<DomainUserAgentRule>): MergeDomainRulesResult {
        val normalizedIncoming = normalizeValidRules(rules)
        if (normalizedIncoming.isEmpty()) {
            return MergeDomainRulesResult(addedCount = 0, updatedCount = 0, droppedDueToLimitCount = 0)
        }

        return withContext(ioDispatcher) {
            database.transactionWithResult {
                val existingHosts = queries.getAllDomainUserAgentRules()
                    .executeAsList()
                    .mapTo(HashSet()) { it.hostPattern }
                val nowMs = clockMs()
                var addedCount = 0
                var updatedCount = 0
                var droppedDueToLimitCount = 0

                for (incoming in normalizedIncoming) {
                    if (incoming.hostPattern in existingHosts) {
                        queries.upsertDomainUserAgentRule(
                            hostPattern = incoming.hostPattern,
                            userAgent = incoming.userAgent,
                            enabled = if (incoming.enabled) 1L else 0L,
                            updatedAtMs = nowMs,
                        )
                        updatedCount++
                    } else if (existingHosts.size < DomainUserAgentRuleValidator.MAX_RULES) {
                        queries.upsertDomainUserAgentRule(
                            hostPattern = incoming.hostPattern,
                            userAgent = incoming.userAgent,
                            enabled = if (incoming.enabled) 1L else 0L,
                            updatedAtMs = nowMs,
                        )
                        existingHosts.add(incoming.hostPattern)
                        addedCount++
                    } else {
                        droppedDueToLimitCount++
                    }
                }

                MergeDomainRulesResult(
                    addedCount = addedCount,
                    updatedCount = updatedCount,
                    droppedDueToLimitCount = droppedDueToLimitCount,
                )
            }
        }
    }

    /** Clears every stored per-domain User-Agent rule from `litebox.db`. */
    suspend fun clearAll() {
        withContext(ioDispatcher) {
            queries.deleteAllDomainUserAgentRules()
        }
    }

    /**
     * Merges legacy [rules] using `INSERT OR IGNORE` inside an active [LiteBoxDatabase] transaction
     * so newer v2 rows are never overwritten on retry while honoring [DomainUserAgentRuleValidator.MAX_RULES].
     */
    fun mergeLegacyRulesIfAbsentLocked(rules: List<DomainUserAgentRule>, nowMs: Long) {
        val normalizedIncoming = normalizeValidRules(rules)
        if (normalizedIncoming.isEmpty()) return

        val existingHosts = queries.getAllDomainUserAgentRules()
            .executeAsList()
            .mapTo(HashSet()) { it.hostPattern }
        for (rule in normalizedIncoming) {
            if (rule.hostPattern in existingHosts) continue
            if (existingHosts.size >= DomainUserAgentRuleValidator.MAX_RULES) break
            queries.insertIgnoreDomainUserAgentRule(
                hostPattern = rule.hostPattern,
                userAgent = rule.userAgent,
                enabled = if (rule.enabled) 1L else 0L,
                updatedAtMs = nowMs,
            )
            existingHosts.add(rule.hostPattern)
        }
    }

    private fun normalizeAndValidateRuleOrThrow(rule: DomainUserAgentRule): DomainUserAgentRule {
        val normalizedHost = DomainUserAgentRuleValidator
            .normalizeAndValidateHostPattern(rule.hostPattern)
            .getOrThrow()
        val sanitizedUa = DomainUserAgentRuleValidator
            .sanitizeAndValidateUserAgent(rule.userAgent)
            .getOrThrow()
        return DomainUserAgentRule(
            hostPattern = normalizedHost,
            userAgent = sanitizedUa,
            enabled = rule.enabled,
        )
    }

    private fun normalizeValidRules(entries: List<DomainUserAgentRule>): List<DomainUserAgentRule> {
        val result = ArrayList<DomainUserAgentRule>(entries.size)
        val seenHosts = HashSet<String>()
        for (entry in entries) {
            val normalizedHost = DomainUserAgentRuleValidator
                .normalizeAndValidateHostPattern(entry.hostPattern)
                .getOrNull() ?: continue
            val sanitizedUa = DomainUserAgentRuleValidator
                .sanitizeAndValidateUserAgent(entry.userAgent)
                .getOrNull() ?: continue
            if (!seenHosts.add(normalizedHost)) continue
            result.add(
                DomainUserAgentRule(
                    hostPattern = normalizedHost,
                    userAgent = sanitizedUa,
                    enabled = entry.enabled,
                ),
            )
        }
        return result
    }

    internal companion object {
        internal fun replaceUserAgentInRulesInTransaction(
            database: LiteBoxDatabase,
            oldUserAgent: String,
            sanitizedNewUserAgent: String,
            sanitizedOldUserAgent: String? = DomainUserAgentRuleValidator
                .sanitizeAndValidateUserAgent(oldUserAgent)
                .getOrNull(),
            nowMs: Long,
        ): Int {
            if (oldUserAgent.isBlank() ||
                oldUserAgent == sanitizedNewUserAgent ||
                sanitizedOldUserAgent == sanitizedNewUserAgent
            ) {
                return 0
            }
            val queries = database.sandboxPoliciesQueries
            val current = queries.getAllDomainUserAgentRules().executeAsList()
            if (current.isEmpty()) return 0
            var updatedCount = 0
            for (row in current) {
                if (row.userAgent == oldUserAgent ||
                    (sanitizedOldUserAgent != null && row.userAgent == sanitizedOldUserAgent)
                ) {
                    queries.upsertDomainUserAgentRule(
                        hostPattern = row.hostPattern,
                        userAgent = sanitizedNewUserAgent,
                        enabled = row.enabled,
                        updatedAtMs = nowMs,
                    )
                    updatedCount++
                }
            }
            return updatedCount
        }
    }
}

private fun DbDomainUserAgentRule.toDomain(): DomainUserAgentRule = DomainUserAgentRule(
    hostPattern = hostPattern,
    userAgent = userAgent,
    enabled = enabled != 0L,
)
