package ai.id.vasperalabs.litebox.core.database

import app.cash.sqldelight.coroutines.asFlow
import app.cash.sqldelight.coroutines.mapToList
import ai.id.vasperalabs.litebox.core.database.litebox.CustomSandboxProfile as DbCustomSandboxProfile
import ai.id.vasperalabs.litebox.core.database.litebox.LiteBoxDatabase
import ai.id.vasperalabs.litebox.core.database.litebox.SandboxDomainRule as DbSandboxDomainRule
import ai.id.vasperalabs.litebox.core.database.litebox.SandboxPoliciesQueries
import ai.id.vasperalabs.litebox.core.database.litebox.SandboxPolicy as DbSandboxPolicy
import ai.id.vasperalabs.litebox.core.model.CustomSandboxProfile
import ai.id.vasperalabs.litebox.core.model.DomainUserAgentRuleValidator
import ai.id.vasperalabs.litebox.core.model.OutboundContainmentMode
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxAuthTimeout
import ai.id.vasperalabs.litebox.core.model.SandboxConfigBackup
import ai.id.vasperalabs.litebox.core.model.SandboxConfigImportReport
import ai.id.vasperalabs.litebox.core.model.SandboxDomainRule
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.model.SandboxPolicy
import ai.id.vasperalabs.litebox.core.model.SandboxPolicyValidator
import ai.id.vasperalabs.litebox.core.model.SandboxProfileValidator
import ai.id.vasperalabs.litebox.core.model.SandboxProxyConfig
import java.util.Locale
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext

/**
 * Repository owning custom WebView Multi-Profile containers (`CustomSandboxProfile`),
 * per-sandbox policies (`SandboxPolicy`), and domain containment rules (`SandboxDomainRule`)
 * in `litebox.db`.
 */
class SandboxPolicyRepository(
    private val database: LiteBoxDatabase,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val onPolicyMutated: () -> Unit = {},
) {
    private val queries get() = database.sandboxPoliciesQueries
    private val metadataQueries get() = database.sandboxMetadataQueries

    /** Emits all persisted [CustomSandboxProfile] entries ordered by creation timestamp. */
    fun observeCustomProfiles(): Flow<List<CustomSandboxProfile>> =
        queries.getAllCustomProfiles()
            .asFlow()
            .mapToList(ioDispatcher)
            .map { rows -> rows.map { it.toDomain() } }

    /** Emits all persisted [SandboxPolicy] records with capability normalization applied. */
    fun observeAllPolicies(): Flow<List<SandboxPolicy>> =
        queries.getAllPolicies()
            .asFlow()
            .mapToList(ioDispatcher)
            .map { rows -> rows.mapNotNull { it.toDomainOrNull() } }

    /** Emits all persisted [SandboxDomainRule] records ordered by creation timestamp. */
    fun observeAllDomainRules(): Flow<List<SandboxDomainRule>> =
        queries.getAllDomainRules()
            .asFlow()
            .mapToList(ioDispatcher)
            .map { rows -> rows.mapNotNull { it.toDomainOrNull() } }

    /** Returns all persisted [SandboxPolicy] records with capability normalization applied. */
    suspend fun getAllPolicies(): List<SandboxPolicy> = withContext(ioDispatcher) {
        queries.getAllPolicies().executeAsList().mapNotNull { it.toDomainOrNull() }
    }

    /** Returns all persisted [SandboxDomainRule] records ordered by creation timestamp. */
    suspend fun getAllDomainRules(): List<SandboxDomainRule> = withContext(ioDispatcher) {
        queries.getAllDomainRules().executeAsList().mapNotNull { it.toDomainOrNull() }
    }

    /** Returns all persisted [CustomSandboxProfile] entries ordered by creation timestamp. */
    suspend fun getCustomProfiles(): List<CustomSandboxProfile> = withContext(ioDispatcher) {
        queries.getAllCustomProfiles().executeAsList().map { it.toDomain() }
    }

    /** Returns the persisted [SandboxPolicy] for [sandboxId], or normalized defaults when absent. */
    suspend fun getPolicy(sandboxId: SandboxId): SandboxPolicy = withContext(ioDispatcher) {
        queries.getPolicyBySandboxId(sandboxId.storageKey)
            .executeAsOneOrNull()
            ?.toDomainOrNull()
            ?: SandboxPolicyValidator.normalizePolicy(SandboxPolicy(sandboxId = sandboxId))
    }

    /**
     * Synchronously returns whether [sandboxId] is configured for ephemeral storage.
     *
     * Always returns `true` for [Sandbox.INCOGNITO].
     */
    fun isEphemeralSync(sandboxId: SandboxId): Boolean {
        if (sandboxId == SandboxId.BuiltIn(Sandbox.INCOGNITO)) return true
        return queries.getPolicyBySandboxId(sandboxId.storageKey).executeAsOneOrNull()?.ephemeral == 1L
    }

    /**
     * Creates and persists a new [CustomSandboxProfile], allocating a non-colliding `profile.<slug>` ID.
     *
     * Throws [IllegalArgumentException] on invalid name/color or [IllegalStateException] when
     * [SandboxId.MAX_CUSTOM_PROFILES] is reached.
     */
    suspend fun createCustomProfile(displayName: String, colorHex: String): CustomSandboxProfile {
        val validName = SandboxProfileValidator.validateDisplayName(displayName).getOrThrow()
        val validColor = SandboxProfileValidator.normalizeHexColor(colorHex).getOrThrow()
        return withContext(ioDispatcher) {
            database.transactionWithResult {
                val count = queries.countCustomProfiles().executeAsOne()
                check(count < SandboxId.MAX_CUSTOM_PROFILES) {
                    "Cannot create more than ${SandboxId.MAX_CUSTOM_PROFILES} custom sandbox profiles"
                }
                val existingIds = queries.getAllCustomProfileIds().executeAsList().toSet()
                val profileId = SandboxProfileValidator.allocateProfileId(validName, existingIds)
                val nowMs = clockMs()
                queries.upsertCustomProfile(
                    profileId = profileId,
                    displayName = validName,
                    colorHex = validColor,
                    enabled = 1L,
                    createdAtMs = nowMs,
                    updatedAtMs = nowMs,
                )
                CustomSandboxProfile(
                    profileId = profileId,
                    displayName = validName,
                    colorHex = validColor,
                    enabled = true,
                    createdAtMs = nowMs,
                    updatedAtMs = nowMs,
                )
            }.also { onPolicyMutated() }
        }
    }

    /** Updates [displayName], [colorHex], and optionally [enabled] for [profileId], returning `null` if absent. */
    suspend fun updateCustomProfile(
        profileId: String,
        displayName: String,
        colorHex: String,
        enabled: Boolean? = null,
    ): CustomSandboxProfile? {
        require(SandboxId.isValidCustomProfileId(profileId)) { "Invalid custom profileId: $profileId" }
        val validName = SandboxProfileValidator.validateDisplayName(displayName).getOrThrow()
        val validColor = SandboxProfileValidator.normalizeHexColor(colorHex).getOrThrow()
        return withContext(ioDispatcher) {
            database.transactionWithResult {
                val existing = queries.getCustomProfileById(profileId).executeAsOneOrNull()
                    ?: return@transactionWithResult null
                val nowMs = clockMs()
                val resolvedEnabled = enabled ?: (existing.enabled != 0L)
                queries.updateCustomProfileDetails(
                    displayName = validName,
                    colorHex = validColor,
                    enabled = if (resolvedEnabled) 1L else 0L,
                    updatedAtMs = nowMs,
                    profileId = profileId,
                )
                CustomSandboxProfile(
                    profileId = profileId,
                    displayName = validName,
                    colorHex = validColor,
                    enabled = resolvedEnabled,
                    createdAtMs = existing.createdAtMs,
                    updatedAtMs = nowMs,
                )
            }.also { updated ->
                if (updated != null) {
                    onPolicyMutated()
                }
            }
        }
    }

    /** Sets [enabled] on [profileId], returning `true` when the profile existed. */
    suspend fun setCustomProfileEnabled(profileId: String, enabled: Boolean): Boolean {
        if (!SandboxId.isValidCustomProfileId(profileId)) return false
        return withContext(ioDispatcher) {
            database.transactionWithResult {
                queries.getCustomProfileById(profileId).executeAsOneOrNull()
                    ?: return@transactionWithResult false
                queries.setCustomProfileEnabled(
                    enabled = if (enabled) 1L else 0L,
                    updatedAtMs = clockMs(),
                    profileId = profileId,
                )
                true
            }.also { existed ->
                if (existed) {
                    onPolicyMutated()
                }
            }
        }
    }

    /**
     * Atomically deletes custom container [profileId], resetting `LiteApp.sandbox = NULL` on
     * assigned Lite-Apps and removing its policy, domain rules, TLS overrides, and activity row.
     */
    suspend fun deleteCustomProfile(profileId: String): Boolean {
        if (!SandboxId.isValidCustomProfileId(profileId)) return false
        return withContext(ioDispatcher) {
            database.transactionWithResult {
                val existed = queries.getCustomProfileById(profileId).executeAsOneOrNull() != null
                queries.clearLiteAppSandbox(profileId)
                queries.deletePolicyBySandboxId(profileId)
                queries.deleteDomainRulesBySandboxId(profileId)
                queries.deleteSslOverridesForSandbox(profileId)
                queries.deleteSandboxActivity(profileId)
                if (existed) {
                    queries.deleteCustomProfile(profileId)
                }
                existed
            }.also { existed ->
                if (existed) {
                    onPolicyMutated()
                }
            }
        }
    }

    /**
     * Validates and persists [policy], clearing proxy fields when `!supportsPerSandboxProxy`
     * and keeping `ephemeral = true` on [Sandbox.INCOGNITO].
     */
    suspend fun upsertPolicy(policy: SandboxPolicy) {
        val validatedProxy = if (policy.proxy != null && SandboxPolicyValidator.supportsPerSandboxProxy(policy.sandboxId)) {
            SandboxPolicyValidator.validateProxy(policy.proxy!!).getOrThrow()
        } else {
            null
        }
        val normalized = SandboxPolicyValidator.normalizePolicy(policy.copy(proxy = validatedProxy))
        withContext(ioDispatcher) {
            queries.upsertPolicyDomain(normalized, updatedAtMs = clockMs())
        }
        onPolicyMutated()
    }

    /**
     * Validates and saves [rule], optionally renaming [editingHostPattern], while enforcing
     * [SandboxDomainRule.MAX_DOMAIN_RULES] (`500`) global and [SandboxDomainRule.MAX_RULES_PER_SANDBOX] (`100`) caps.
     */
    suspend fun upsertDomainRule(rule: SandboxDomainRule, editingHostPattern: String? = null) {
        val normalizedEditingHost = normalizeEditingHostPattern(editingHostPattern)
        withContext(ioDispatcher) {
            database.transaction {
                val existingCustomIds = queries.getAllCustomProfileIds().executeAsList().toSet()
                val normalizedRule = SandboxPolicyValidator
                    .normalizeAndValidateDomainRule(rule, existingCustomIds)
                    .getOrThrow()
                if (normalizedEditingHost != null && normalizedEditingHost != normalizedRule.hostPattern) {
                    queries.deleteDomainRule(normalizedEditingHost)
                }

                val existingRow = queries.getDomainRuleByHost(normalizedRule.hostPattern).executeAsOneOrNull()
                val targetKey = normalizedRule.sandboxId.storageKey
                if (existingRow == null) {
                    check(queries.countAllDomainRules().executeAsOne() < SandboxDomainRule.MAX_DOMAIN_RULES) {
                        "Cannot store more than ${SandboxDomainRule.MAX_DOMAIN_RULES} domain containment rules"
                    }
                    check(queries.countDomainRulesForSandbox(targetKey).executeAsOne() < SandboxDomainRule.MAX_RULES_PER_SANDBOX) {
                        "Cannot store more than ${SandboxDomainRule.MAX_RULES_PER_SANDBOX} domain rules for $targetKey"
                    }
                } else if (existingRow.sandboxId != targetKey) {
                    check(queries.countDomainRulesForSandbox(targetKey).executeAsOne() < SandboxDomainRule.MAX_RULES_PER_SANDBOX) {
                        "Cannot store more than ${SandboxDomainRule.MAX_RULES_PER_SANDBOX} domain rules for $targetKey"
                    }
                }

                val nowMs = clockMs()
                queries.upsertDomainRule(
                    hostPattern = normalizedRule.hostPattern,
                    sandboxId = targetKey,
                    enabled = if (normalizedRule.enabled) 1L else 0L,
                    createdAtMs = existingRow?.createdAtMs ?: nowMs,
                    updatedAtMs = nowMs,
                )
            }
        }
    }

    /** Toggles [enabled] for the domain containment rule matching [hostPattern], returning `true` if found. */
    suspend fun setDomainRuleEnabled(hostPattern: String, enabled: Boolean): Boolean {
        val normalizedHost = DomainUserAgentRuleValidator
            .normalizeAndValidateHostPattern(hostPattern)
            .getOrNull()
            ?: return false
        return withContext(ioDispatcher) {
            database.transactionWithResult {
                val existing = queries.getDomainRuleByHost(normalizedHost).executeAsOneOrNull()
                    ?: return@transactionWithResult false
                if ((existing.enabled != 0L) != enabled) {
                    queries.setDomainRuleEnabled(
                        enabled = if (enabled) 1L else 0L,
                        updatedAtMs = clockMs(),
                        hostPattern = normalizedHost,
                    )
                }
                true
            }
        }
    }

    /** Deletes the domain containment rule matching [hostPattern], returning `true` if removed. */
    suspend fun deleteDomainRule(hostPattern: String): Boolean {
        val normalizedHost = DomainUserAgentRuleValidator
            .normalizeAndValidateHostPattern(hostPattern)
            .getOrNull()
            ?: return false
        return withContext(ioDispatcher) {
            database.transactionWithResult {
                val existed = queries.getDomainRuleByHost(normalizedHost).executeAsOneOrNull() != null
                if (existed) {
                    queries.deleteDomainRule(normalizedHost)
                }
                existed
            }
        }
    }

    /**
     * Atomically performs an additive upsert/merge of [backup] into `litebox.db` without wiping
     * unlisted local custom profiles, metadata, policies, or domain containment rules.
     */
    suspend fun importConfigBackup(backup: SandboxConfigBackup): SandboxConfigImportReport =
        withContext(ioDispatcher) {
            database.transactionWithResult {
                val nowMs = clockMs()
                var importedProfiles = 0
                var updatedPolicies = 0
                var importedRules = 0
                var skippedDueToLimitCount = 0

                val existingProfileIds = queries.getAllCustomProfileIds().executeAsList().toMutableSet()
                val limitSkippedProfileIds = HashSet<String>()
                for (rawProfile in backup.customProfiles) {
                    if (!SandboxId.isValidCustomProfileId(rawProfile.profileId)) continue
                    val validName = SandboxProfileValidator.validateDisplayName(rawProfile.displayName).getOrNull() ?: continue
                    val validColor = SandboxProfileValidator.normalizeHexColor(rawProfile.colorHex).getOrNull() ?: continue

                    if (rawProfile.profileId !in existingProfileIds && existingProfileIds.size >= SandboxId.MAX_CUSTOM_PROFILES) {
                        limitSkippedProfileIds.add(rawProfile.profileId)
                        skippedDueToLimitCount++
                        continue
                    }
                    val createdAtMs = if (rawProfile.createdAtMs > 0L) rawProfile.createdAtMs else nowMs
                    val updatedAtMs = if (rawProfile.updatedAtMs > 0L) rawProfile.updatedAtMs else nowMs
                    queries.upsertCustomProfile(
                        profileId = rawProfile.profileId,
                        displayName = validName,
                        colorHex = validColor,
                        enabled = if (rawProfile.enabled) 1L else 0L,
                        createdAtMs = createdAtMs,
                        updatedAtMs = updatedAtMs,
                    )
                    existingProfileIds.add(rawProfile.profileId)
                    importedProfiles++
                }

                for (meta in backup.sandboxMetadata) {
                    if (meta.sandbox.colorName == null) continue
                    val cleanLabel = SandboxProfileValidator.sanitizeSandboxLabel(meta.label)
                    metadataQueries.upsert(
                        sandboxName = meta.sandbox.suffix,
                        label = cleanLabel,
                        enabled = if (meta.enabled) 1L else 0L,
                    )
                }

                for (rawPolicy in backup.policies) {
                    val policySandboxId = rawPolicy.sandboxId
                    if (policySandboxId is SandboxId.CustomProfile &&
                        policySandboxId.profileId !in existingProfileIds
                    ) {
                        if (policySandboxId.profileId in limitSkippedProfileIds) {
                            skippedDueToLimitCount++
                        }
                        continue
                    }
                    val normalized = SandboxPolicyValidator.normalizePolicy(rawPolicy)
                    val updatedAtMs = if (normalized.updatedAtMs > 0L) normalized.updatedAtMs else nowMs
                    queries.upsertPolicyDomain(normalized, updatedAtMs = updatedAtMs)
                    updatedPolicies++
                }

                val existingRules = queries.getAllDomainRules().executeAsList()
                val ownerByHost = HashMap<String, Pair<String, Long>>(existingRules.size)
                val perSandboxCounts = HashMap<String, Int>()
                for (row in existingRules) {
                    ownerByHost[row.hostPattern] = row.sandboxId to row.createdAtMs
                    perSandboxCounts[row.sandboxId] = (perSandboxCounts[row.sandboxId] ?: 0) + 1
                }
                var totalRules = existingRules.size

                for (rawRule in backup.domainRules) {
                    val ruleSandboxId = rawRule.sandboxId
                    if (ruleSandboxId is SandboxId.CustomProfile &&
                        ruleSandboxId.profileId in limitSkippedProfileIds
                    ) {
                        skippedDueToLimitCount++
                        continue
                    }
                    val normalized = SandboxPolicyValidator
                        .normalizeAndValidateDomainRule(rawRule, existingProfileIds)
                        .getOrNull() ?: continue
                    val targetKey = normalized.sandboxId.storageKey
                    val existing = ownerByHost[normalized.hostPattern]

                    if (existing != null) {
                        val (oldOwner, existingCreatedAt) = existing
                        if (oldOwner != targetKey) {
                            if ((perSandboxCounts[targetKey] ?: 0) >= SandboxDomainRule.MAX_RULES_PER_SANDBOX) {
                                skippedDueToLimitCount++
                                continue
                            }
                            perSandboxCounts[oldOwner] = ((perSandboxCounts[oldOwner] ?: 1) - 1).coerceAtLeast(0)
                            perSandboxCounts[targetKey] = (perSandboxCounts[targetKey] ?: 0) + 1
                        }
                        val updatedAtMs = if (normalized.updatedAtMs > 0L) normalized.updatedAtMs else nowMs
                        queries.upsertDomainRule(
                            hostPattern = normalized.hostPattern,
                            sandboxId = targetKey,
                            enabled = if (normalized.enabled) 1L else 0L,
                            createdAtMs = existingCreatedAt,
                            updatedAtMs = updatedAtMs,
                        )
                        ownerByHost[normalized.hostPattern] = targetKey to existingCreatedAt
                        importedRules++
                    } else {
                        if (totalRules >= SandboxDomainRule.MAX_DOMAIN_RULES ||
                            (perSandboxCounts[targetKey] ?: 0) >= SandboxDomainRule.MAX_RULES_PER_SANDBOX
                        ) {
                            skippedDueToLimitCount++
                            continue
                        }
                        val createdAtMs = if (normalized.createdAtMs > 0L) normalized.createdAtMs else nowMs
                        val updatedAtMs = if (normalized.updatedAtMs > 0L) normalized.updatedAtMs else nowMs
                        queries.upsertDomainRule(
                            hostPattern = normalized.hostPattern,
                            sandboxId = targetKey,
                            enabled = if (normalized.enabled) 1L else 0L,
                            createdAtMs = createdAtMs,
                            updatedAtMs = updatedAtMs,
                        )
                        totalRules++
                        perSandboxCounts[targetKey] = (perSandboxCounts[targetKey] ?: 0) + 1
                        ownerByHost[normalized.hostPattern] = targetKey to createdAtMs
                        importedRules++
                    }
                }

                SandboxConfigImportReport(
                    importedProfiles = importedProfiles,
                    updatedPolicies = updatedPolicies,
                    importedRules = importedRules,
                    skippedDueToLimitCount = skippedDueToLimitCount,
                )
            }.also { report ->
                if (report.importedProfiles > 0 || report.updatedPolicies > 0) {
                    onPolicyMutated()
                }
            }
        }
}

internal fun normalizeEditingHostPattern(raw: String?): String? =
    raw?.let { input ->
        DomainUserAgentRuleValidator.normalizeAndValidateHostPattern(input).getOrNull()
            ?: input.trim().removeSuffix(".").lowercase(Locale.ROOT).takeIf { it.isNotEmpty() }
    }

internal fun DbCustomSandboxProfile.toDomain(): CustomSandboxProfile = CustomSandboxProfile(
    profileId = profileId,
    displayName = displayName,
    colorHex = colorHex,
    enabled = enabled != 0L,
    createdAtMs = createdAtMs,
    updatedAtMs = updatedAtMs,
)

internal fun DbSandboxPolicy.toDomainOrNull(): SandboxPolicy? {
    val parsedId = SandboxId.parse(sandboxId) ?: return null
    val rawProxy = if (proxyScheme != null && !proxyHost.isNullOrBlank() && proxyPort != null) {
        SandboxProxyConfig(
            scheme = proxyScheme,
            host = proxyHost,
            port = proxyPort.toInt(),
            bypassRules = proxyBypassRules,
            reverseBypass = proxyReverseBypass != 0L,
        )
    } else {
        null
    }
    return SandboxPolicyValidator.normalizePolicy(
        SandboxPolicy(
            sandboxId = parsedId,
            proxy = rawProxy,
            ephemeral = ephemeral != 0L,
            flagSecure = flagSecure != 0L,
            requireAuth = requireAuth != 0L,
            authTimeout = SandboxAuthTimeout.fromSeconds(authTimeoutSec.toInt()),
            outboundMode = outboundMode,
            updatedAtMs = updatedAtMs,
        ),
    )
}

internal fun DbSandboxDomainRule.toDomainOrNull(): SandboxDomainRule? {
    val parsedId = SandboxId.parse(sandboxId) ?: return null
    return SandboxDomainRule(
        hostPattern = hostPattern,
        sandboxId = parsedId,
        enabled = enabled != 0L,
        createdAtMs = createdAtMs,
        updatedAtMs = updatedAtMs,
    )
}

internal fun SandboxPoliciesQueries.upsertPolicyDomain(
    normalized: SandboxPolicy,
    updatedAtMs: Long,
) {
    upsertPolicy(
        sandboxId = normalized.sandboxId.storageKey,
        proxyScheme = normalized.proxy?.scheme,
        proxyHost = normalized.proxy?.host,
        proxyPort = normalized.proxy?.port?.toLong(),
        proxyBypassRules = normalized.proxy?.bypassRules ?: emptyList(),
        proxyReverseBypass = if (normalized.proxy?.reverseBypass == true) 1L else 0L,
        ephemeral = if (normalized.ephemeral) 1L else 0L,
        flagSecure = if (normalized.flagSecure) 1L else 0L,
        requireAuth = if (normalized.requireAuth) 1L else 0L,
        authTimeoutSec = normalized.authTimeout.seconds.toLong(),
        outboundMode = normalized.outboundMode,
        updatedAtMs = updatedAtMs,
    )
}
