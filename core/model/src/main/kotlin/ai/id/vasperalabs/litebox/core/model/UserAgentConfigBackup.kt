package ai.id.vasperalabs.litebox.core.model

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.intOrNull

/** Portable JSON backup payload for User-Agent defaults, custom presets, and per-domain rules. */
@Serializable
data class UserAgentConfigBackup(
    @SerialName("schema_version")
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    @SerialName("exported_at_ms")
    val exportedAtMs: Long = 0L,
    @SerialName("default_user_agent")
    val defaultUserAgent: String = CoreWebViewSettings.USER_AGENT_MOBILE,
    @SerialName("default_desktop_mode")
    val defaultDesktopMode: Boolean = false,
    @SerialName("oauth_ua_compat_enabled")
    val oauthUaCompatEnabled: Boolean = true,
    @SerialName("custom_presets")
    val customPresets: List<BundledUserAgentItem> = emptyList(),
    @SerialName("domain_rules")
    val domainRules: List<DomainUserAgentRule> = emptyList(),
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION: Int = 1
        const val MAX_BACKUP_BYTES: Int = 1_048_576
        const val MAX_IMPORT_PRESETS: Int = 200
    }
}

/** Normalized [UserAgentConfigBackup] decode result including counts of skipped invalid or excess entries. */
data class ParsedUserAgentConfigBackup(
    val backup: UserAgentConfigBackup,
    val skippedPresets: Int,
    val skippedRules: Int,
)

/** Encoder and bounded normalizing decoder for [UserAgentConfigBackup] JSON payloads. */
object UserAgentConfigBackupCodec {
    private val codecJson = Json {
        prettyPrint = true
        encodeDefaults = true
        ignoreUnknownKeys = true
        isLenient = false
    }

    /** Serializes [backup] to pretty-printed JSON including default fields and `schema_version`. */
    fun encode(backup: UserAgentConfigBackup): String =
        codecJson.encodeToString(UserAgentConfigBackup.serializer(), backup)

    /**
     * Validates payload byte size (`<= 1 MiB`), JSON structure, and `schema_version = 1`, then
     * normalizes defaults, custom presets (deduped by UA, capped at 200), and domain rules
     * (deduped by normalized host pattern, capped at 200).
     */
    fun decodeAndNormalize(rawJson: String): Result<ParsedUserAgentConfigBackup> = runCatching {
        val byteSize = rawJson.toByteArray(Charsets.UTF_8).size
        if (byteSize > UserAgentConfigBackup.MAX_BACKUP_BYTES) {
            throw IllegalArgumentException(
                "Backup payload exceeds ${UserAgentConfigBackup.MAX_BACKUP_BYTES} UTF-8 bytes",
            )
        }
        if (rawJson.isBlank()) {
            throw IllegalArgumentException("Backup payload is blank")
        }

        val root = codecJson.parseToJsonElement(rawJson) as? JsonObject
            ?: throw IllegalArgumentException("Backup JSON root must be an object")

        val versionElement = root["schema_version"] as? JsonPrimitive
            ?: throw IllegalArgumentException("Backup JSON is missing schema_version")
        val version = if (!versionElement.isString) versionElement.intOrNull else null
        if (version != UserAgentConfigBackup.CURRENT_SCHEMA_VERSION) {
            throw IllegalArgumentException("Unsupported backup schema_version: $versionElement")
        }

        val presetsArray = root["custom_presets"]?.let { element ->
            element as? JsonArray ?: throw IllegalArgumentException("custom_presets must be a JSON array")
        }
        val rulesArray = root["domain_rules"]?.let { element ->
            element as? JsonArray ?: throw IllegalArgumentException("domain_rules must be a JSON array")
        }

        // Decode top-level scalar fields without array elements so one malformed entry does not abort valid entries.
        val scalarObject = JsonObject(
            root.filterKeys { key -> key != "custom_presets" && key != "domain_rules" },
        )
        val scalarBackup = codecJson.decodeFromJsonElement(UserAgentConfigBackup.serializer(), scalarObject)

        val normalizedDefaultUa = DomainUserAgentRuleValidator
            .sanitizeAndValidateUserAgent(scalarBackup.defaultUserAgent)
            .getOrElse { CoreWebViewSettings.USER_AGENT_MOBILE }

        val (normalizedPresets, skippedPresets) = normalizeBoundedArray<BundledUserAgentItem, BundledUserAgentItem>(
            array = presetsArray,
            limit = UserAgentConfigBackup.MAX_IMPORT_PRESETS,
            dedupeKey = { it.userAgent },
            transform = ::normalizePresetItem,
        )
        val (normalizedRules, skippedRules) = normalizeBoundedArray<DomainUserAgentRule, DomainUserAgentRule>(
            array = rulesArray,
            limit = DomainUserAgentRuleValidator.MAX_RULES,
            dedupeKey = { it.hostPattern },
            transform = ::normalizeRuleItem,
        )

        ParsedUserAgentConfigBackup(
            backup = scalarBackup.copy(
                schemaVersion = UserAgentConfigBackup.CURRENT_SCHEMA_VERSION,
                defaultUserAgent = normalizedDefaultUa,
                customPresets = normalizedPresets,
                domainRules = normalizedRules,
            ),
            skippedPresets = skippedPresets,
            skippedRules = skippedRules,
        )
    }

    private fun normalizePresetItem(rawItem: BundledUserAgentItem): BundledUserAgentItem? {
        val sanitizedTitle = DomainUserAgentRuleValidator.sanitizeHeaderText(rawItem.title)
        val sanitizedUa = DomainUserAgentRuleValidator
            .sanitizeAndValidateUserAgent(rawItem.userAgent)
            .getOrNull()
        if (sanitizedTitle.isEmpty() || sanitizedUa == null) return null
        return BundledUserAgentItem(title = sanitizedTitle, userAgent = sanitizedUa)
    }

    private fun normalizeRuleItem(rawRule: DomainUserAgentRule): DomainUserAgentRule? {
        val normalizedHost = DomainUserAgentRuleValidator
            .normalizeAndValidateHostPattern(rawRule.hostPattern)
            .getOrNull()
        val sanitizedUa = DomainUserAgentRuleValidator
            .sanitizeAndValidateUserAgent(rawRule.userAgent)
            .getOrNull()
        if (normalizedHost == null || sanitizedUa == null) return null
        return DomainUserAgentRule(
            hostPattern = normalizedHost,
            userAgent = sanitizedUa,
            enabled = rawRule.enabled,
        )
    }

    private inline fun <reified T, R> normalizeBoundedArray(
        array: JsonArray?,
        limit: Int,
        dedupeKey: (R) -> String,
        transform: (T) -> R?,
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
            if (item == null || !seenKeys.add(dedupeKey(item))) {
                skipped++
                continue
            }

            normalized.add(item)
        }

        return normalized to skipped
    }
}
