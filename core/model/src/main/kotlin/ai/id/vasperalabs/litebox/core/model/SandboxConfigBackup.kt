package ai.id.vasperalabs.litebox.core.model

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.intOrNull

/** Scoped metadata entry for a built-in colored sandbox inside [SandboxConfigBackup]. */
@Serializable
data class ManifestScopedSandboxMetadata(
    val sandbox: Sandbox,
    val label: String? = null,
    val enabled: Boolean = true,
)

/** Portable JSON backup payload for custom profiles, sandbox metadata, policies, and domain containment rules. */
@Serializable
data class SandboxConfigBackup(
    @SerialName("schema_version")
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    @SerialName("custom_profiles")
    val customProfiles: List<CustomSandboxProfile> = emptyList(),
    @SerialName("sandbox_metadata")
    val sandboxMetadata: List<ManifestScopedSandboxMetadata> = emptyList(),
    val policies: List<SandboxPolicy> = emptyList(),
    @SerialName("domain_rules")
    val domainRules: List<SandboxDomainRule> = emptyList(),
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION: Int = 1
        const val MAX_BACKUP_BYTES: Int = 1_048_576
        const val MAX_SANDBOX_METADATA: Int = 22
        const val MAX_POLICIES: Int = 128
    }
}

/** Summary report returned after an additive [SandboxConfigBackup] import. */
data class SandboxConfigImportReport(
    val importedProfiles: Int,
    val updatedPolicies: Int,
    val importedRules: Int,
    val skippedDueToLimitCount: Int,
)

/** Normalized [SandboxConfigBackup] decode result including counts of skipped invalid or excess entries. */
data class ParsedSandboxConfigBackup(
    val backup: SandboxConfigBackup,
    val skippedProfiles: Int,
    val skippedMetadata: Int,
    val skippedPolicies: Int,
    val skippedRules: Int,
) {
    val totalSkipped: Int
        get() = skippedProfiles + skippedMetadata + skippedPolicies + skippedRules
}

/** Encoder and bounded normalizing decoder for [SandboxConfigBackup] JSON payloads. */
object SandboxConfigBackupCodec {
    @OptIn(ExperimentalSerializationApi::class)
    private val codecJson = Json {
        prettyPrint = true
        encodeDefaults = true
        ignoreUnknownKeys = true
        isLenient = false
        decodeEnumsCaseInsensitive = true
    }

    /**
     * Serializes [backup] to pretty-printed JSON with `schema_version = 1`, normalizing policies so
     * credentialed or invalid proxy configurations are never emitted.
     */
    fun encode(backup: SandboxConfigBackup): String {
        val sanitized = backup.copy(
            schemaVersion = SandboxConfigBackup.CURRENT_SCHEMA_VERSION,
            policies = backup.policies.map(SandboxPolicyValidator::normalizePolicy),
        )
        return codecJson.encodeToString(SandboxConfigBackup.serializer(), sanitized)
    }

    /**
     * Validates payload byte size (`<= 1 MiB`), JSON structure, and `schema_version = 1`, then
     * normalizes custom profiles, sandbox metadata, policies (stripping proxy credentials/invalid
     * hosts), and domain containment rules.
     */
    fun decodeAndNormalize(rawJson: String): Result<ParsedSandboxConfigBackup> = runCatching {
        val byteSize = rawJson.toByteArray(Charsets.UTF_8).size
        if (byteSize > SandboxConfigBackup.MAX_BACKUP_BYTES) {
            throw IllegalArgumentException(
                "Sandbox backup payload exceeds ${SandboxConfigBackup.MAX_BACKUP_BYTES} UTF-8 bytes",
            )
        }
        if (rawJson.isBlank()) {
            throw IllegalArgumentException("Sandbox backup payload is blank")
        }

        val root = codecJson.parseToJsonElement(rawJson) as? JsonObject
            ?: throw IllegalArgumentException("Sandbox backup JSON root must be an object")

        val versionElement = root["schema_version"] as? JsonPrimitive
            ?: throw IllegalArgumentException("Sandbox backup JSON is missing schema_version")
        val version = if (!versionElement.isString) versionElement.intOrNull else null
        if (version != SandboxConfigBackup.CURRENT_SCHEMA_VERSION) {
            throw IllegalArgumentException("Unsupported sandbox backup schema_version: $versionElement")
        }

        val profilesArray = root.requireArrayOrNull("custom_profiles")
        val metadataArray = root.requireArrayOrNull("sandbox_metadata")
        val policiesArray = root.requireArrayOrNull("policies")
        val rulesArray = root.requireArrayOrNull("domain_rules")

        val (profiles, skippedProfiles) = normalizeBoundedArray<CustomSandboxProfile, CustomSandboxProfile>(
            array = profilesArray,
            limit = SandboxId.MAX_CUSTOM_PROFILES,
            dedupeKey = { it.profileId },
            transform = ::normalizeCustomProfile,
        )
        val (metadata, skippedMetadata) = normalizeBoundedArray<ManifestScopedSandboxMetadata, ManifestScopedSandboxMetadata>(
            array = metadataArray,
            limit = SandboxConfigBackup.MAX_SANDBOX_METADATA,
            dedupeKey = { it.sandbox.suffix },
            transform = ::normalizeMetadata,
        )
        val (policies, skippedPolicies) = normalizeBoundedArray<SandboxPolicy, SandboxPolicy>(
            array = policiesArray,
            limit = SandboxConfigBackup.MAX_POLICIES,
            dedupeKey = { it.sandboxId.routeKey },
            transform = { SandboxPolicyValidator.normalizePolicy(it) },
        )

        val perSandboxRuleCounts = HashMap<String, Int>()
        val (rules, skippedRules) = normalizeBoundedArray<SandboxDomainRule, SandboxDomainRule>(
            array = rulesArray,
            limit = SandboxDomainRule.MAX_DOMAIN_RULES,
            dedupeKey = { it.hostPattern },
            transform = { SandboxPolicyValidator.normalizeAndValidateDomainRule(it).getOrNull() },
            accept = { rule ->
                val rk = rule.sandboxId.routeKey
                val c = perSandboxRuleCounts[rk] ?: 0
                if (c >= SandboxDomainRule.MAX_RULES_PER_SANDBOX) {
                    false
                } else {
                    perSandboxRuleCounts[rk] = c + 1
                    true
                }
            },
        )

        ParsedSandboxConfigBackup(
            backup = SandboxConfigBackup(
                schemaVersion = SandboxConfigBackup.CURRENT_SCHEMA_VERSION,
                customProfiles = profiles,
                sandboxMetadata = metadata,
                policies = policies,
                domainRules = rules,
            ),
            skippedProfiles = skippedProfiles,
            skippedMetadata = skippedMetadata,
            skippedPolicies = skippedPolicies,
            skippedRules = skippedRules,
        )
    }

    private fun JsonObject.requireArrayOrNull(key: String): JsonArray? =
        this[key]?.let { element ->
            element as? JsonArray ?: throw IllegalArgumentException("$key must be a JSON array")
        }

    private fun normalizeCustomProfile(raw: CustomSandboxProfile): CustomSandboxProfile? {
        if (!SandboxId.isValidCustomProfileId(raw.profileId)) return null
        val displayName = SandboxProfileValidator.validateDisplayName(raw.displayName).getOrNull() ?: return null
        val colorHex = SandboxProfileValidator.normalizeHexColor(raw.colorHex).getOrNull() ?: return null
        return raw.copy(
            displayName = displayName,
            colorHex = colorHex,
        )
    }

    private fun normalizeMetadata(raw: ManifestScopedSandboxMetadata): ManifestScopedSandboxMetadata? {
        if (raw.sandbox.colorName == null) return null
        return raw.copy(label = SandboxProfileValidator.sanitizeSandboxLabel(raw.label))
    }

    private inline fun <reified T, R> normalizeBoundedArray(
        array: JsonArray?,
        limit: Int,
        dedupeKey: (R) -> String,
        transform: (T) -> R?,
        accept: (R) -> Boolean = { true },
    ): Pair<List<R>, Int> {
        if (array == null) return emptyList<R>() to 0
        val normalized = ArrayList<R>(minOf(array.size, limit))
        val seenKeys = HashSet<String>()
        var skipped = 0

        for (element in array) {
            val rawItem = try {
                codecJson.decodeFromJsonElement<T>(element)
            } catch (_: SerializationException) {
                skipped++
                continue
            } catch (_: IllegalArgumentException) {
                skipped++
                continue
            }

            if (normalized.size >= limit) {
                skipped++
                continue
            }

            val item = transform(rawItem)
            if (item == null) {
                skipped++
                continue
            }

            val key = dedupeKey(item)
            if (key in seenKeys || !accept(item)) {
                skipped++
                continue
            }

            seenKeys.add(key)
            normalized.add(item)
        }

        return normalized to skipped
    }
}
