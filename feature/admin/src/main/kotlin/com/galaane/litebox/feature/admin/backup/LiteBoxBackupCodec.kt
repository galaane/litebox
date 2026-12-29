package com.galaane.litebox.feature.admin.backup

import com.galaane.litebox.core.database.LiteAppExportBundle
import com.galaane.litebox.core.database.LiteAppRestoreBundle
import com.galaane.litebox.core.model.CoreWebViewSettings
import com.galaane.litebox.core.model.CustomSandboxProfile
import com.galaane.litebox.core.model.DomainUserAgentRuleValidator
import com.galaane.litebox.core.model.Endpoint
import com.galaane.litebox.core.model.EndpointRole
import com.galaane.litebox.core.model.LiteApp
import com.galaane.litebox.core.model.LiteAppValidators
import com.galaane.litebox.core.model.LiteBoxManifest
import com.galaane.litebox.core.model.ManifestCustomSandboxProfile
import com.galaane.litebox.core.model.ManifestEndpoint
import com.galaane.litebox.core.model.ManifestSandboxMetadata
import com.galaane.litebox.core.model.ManifestSandboxPolicy
import com.galaane.litebox.core.model.Permissions
import com.galaane.litebox.core.model.Sandbox
import com.galaane.litebox.core.model.SandboxAuthTimeout
import com.galaane.litebox.core.model.SandboxDomainRule
import com.galaane.litebox.core.model.SandboxId
import com.galaane.litebox.core.model.SandboxMetadata
import com.galaane.litebox.core.model.SandboxPolicy
import com.galaane.litebox.core.model.SandboxPolicyValidator
import com.galaane.litebox.core.model.SandboxProfileValidator
import com.galaane.litebox.core.model.SandboxProxyConfig
import com.galaane.litebox.core.model.UserScriptRef
import com.galaane.litebox.core.domain.userscripts.UserScriptDiskStore
import com.galaane.litebox.feature.admin.create.AdminUrlValidators
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.intOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.Locale

/** Validated `.litebox` restore payload paired with tag-filtering and skipped-endpoint counts. */
data class ParsedRestoreManifest(
    val bundle: LiteAppRestoreBundle,
    val rawTagCount: Int,
    val skippedEndpointCount: Int,
)

/** Pure-Kotlin `.litebox` backup manifest codec, filename allocator, and hardened restore normalizer. */
object LiteBoxBackupCodec {
    private const val BACKUP_EXTENSION: String = ".litebox"
    private const val MAX_EXPORT_FILENAME_LENGTH: Int = 128
    private const val MAX_STORAGE_KEY_LENGTH: Int = 128
    private const val MAX_SELECTOR_LENGTH: Int = 256
    private const val MAX_COLLISION_ATTEMPTS: Int = 10_000
    private const val FALLBACK_EXPORT_STEM: String = "liteapp"
    private const val FALLBACK_APP_NAME: String = "Lite-App"

    private val SEARCH_PLACEHOLDERS: Set<Char> = setOf('s')
    private val SHARE_PLACEHOLDERS: Set<Char> = setOf('s', 'u', 't')
    private val CONSECUTIVE_DOTS_REGEX: Regex = Regex("\\.{2,}")
    private val COPY_SUFFIX_REGEX: Regex = Regex("^(.*)\\s+\\(Copy (\\d+)\\)$")

    private val ENCRYPTED_MAGIC: ByteArray = byteArrayOf(
        'L'.code.toByte(),
        'B'.code.toByte(),
        'E'.code.toByte(),
        'N'.code.toByte(),
        'C'.code.toByte(),
        '1'.code.toByte(),
        0,
        0,
    )

    @OptIn(ExperimentalSerializationApi::class)
    private val BACKUP_JSON: Json = Json {
        prettyPrint = true
        prettyPrintIndent = "  "
        ignoreUnknownKeys = true
        isLenient = true
        decodeEnumsCaseInsensitive = true
        allowTrailingComma = true
        encodeDefaults = false
        coerceInputValues = true
    }

    /** Returns `true` when [bytes] starts with the 8-byte `LBENC1\0\0` encrypted container magic. */
    fun isEncryptedLiteboxArchive(bytes: ByteArray): Boolean {
        if (bytes.size < ENCRYPTED_MAGIC.size) return false
        for (i in ENCRYPTED_MAGIC.indices) {
            if (bytes[i] != ENCRYPTED_MAGIC[i]) return false
        }
        return true
    }

    /** Builds a `manifest_version = 6` [LiteBoxManifest] from an exported Lite-App snapshot. */
    fun buildExportManifest(bundle: LiteAppExportBundle): LiteBoxManifest {
        val app = bundle.liteApp
        val endpointsByRole = bundle.endpoints.groupBy { it.role }
        val resolvedSandboxId = SandboxId.parseOrDefault(app.sandbox)
        val sandboxMetadata = bundle.sandboxMetadata
            ?.takeIf { it.sandbox.colorName != null && (it.label?.isNotBlank() == true || !it.enabled) }
            ?.let { meta ->
                ManifestSandboxMetadata(
                    label = meta.label?.trim()?.takeIf(String::isNotEmpty),
                    enabled = meta.enabled,
                )
            }
        val customSandboxProfile = if (resolvedSandboxId is SandboxId.CustomProfile) {
            bundle.customSandboxProfile
                ?.takeIf { it.profileId == resolvedSandboxId.profileId }
                ?.let { profile ->
                    val cleanName = SandboxProfileValidator.validateDisplayName(profile.displayName).getOrNull()
                        ?: return@let null
                    val cleanColor = SandboxProfileValidator.normalizeHexColor(profile.colorHex).getOrNull()
                        ?: return@let null
                    ManifestCustomSandboxProfile(
                        profileId = profile.profileId,
                        displayName = cleanName,
                        colorHex = cleanColor,
                        enabled = profile.enabled,
                    )
                }
        } else {
            null
        }
        val sandboxPolicy = bundle.sandboxPolicy
            ?.let { rawPolicy ->
                val normalized = SandboxPolicyValidator.normalizePolicy(rawPolicy.copy(sandboxId = resolvedSandboxId))
                val defaults = SandboxPolicyValidator.normalizePolicy(SandboxPolicy(sandboxId = resolvedSandboxId))
                if (normalized.copy(updatedAtMs = 0L) == defaults.copy(updatedAtMs = 0L)) {
                    null
                } else {
                    ManifestSandboxPolicy(
                        proxyScheme = normalized.proxy?.scheme,
                        proxyHost = normalized.proxy?.host,
                        proxyPort = normalized.proxy?.port,
                        proxyBypassRules = normalized.proxy?.bypassRules.orEmpty(),
                        proxyReverseBypass = normalized.proxy?.reverseBypass == true,
                        ephemeral = normalized.ephemeral,
                        flagSecure = normalized.flagSecure,
                        requireAuth = normalized.requireAuth,
                        authTimeoutSec = normalized.authTimeout.seconds,
                        outboundMode = normalized.outboundMode,
                    )
                }
            }
        val sandboxDomainRules = if (SandboxPolicyValidator.isAllowedDomainRuleTarget(resolvedSandboxId)) {
            bundle.sandboxDomainRules
                .filter { it.enabled }
                .mapNotNull { rule ->
                    DomainUserAgentRuleValidator.normalizeAndValidateHostPattern(rule.hostPattern).getOrNull()
                }
                .distinct()
                .take(SandboxDomainRule.MAX_RULES_PER_SANDBOX)
        } else {
            emptyList()
        }

        return LiteBoxManifest(
            manifestVersion = LiteBoxManifest.CURRENT_MANIFEST_VERSION,
            key = app.key,
            name = app.name,
            startUrl = app.startUrl,
            sandbox = app.sandbox?.trim()?.takeIf { it.isNotEmpty() },
            themeColor = LiteAppValidators.normalizeThemeColorHex(app.themeColorHex),
            displayOrder = null,
            icons = emptyList(),
            tags = bundle.tagNames
                .mapNotNull { normalizeBackupTagName(it) }
                .distinct(),
            folder = normalizeBackupFolderName(bundle.folderName),
            display = null,
            userScripts = bundle.userScripts
                .mapNotNull { ref ->
                    ref.fileName.trim()
                        .takeIf { UserScriptDiskStore.isValidScriptFileName(it) }
                        ?.let(::UserScriptRef)
                }
                .toSet(),
            settings = app.settings,
            permissions = app.permissions,
            bookmarks = endpointsByRole[EndpointRole.BOOKMARK].orEmpty().map { it.toManifestEndpoint() },
            feeds = endpointsByRole[EndpointRole.FEED].orEmpty().map { it.toManifestEndpoint() },
            monitors = endpointsByRole[EndpointRole.MONITOR].orEmpty().map { it.toManifestEndpoint() },
            search = endpointsByRole[EndpointRole.SEARCH].orEmpty().map { it.toManifestEndpoint() },
            share = endpointsByRole[EndpointRole.SHARE].orEmpty().map { it.toManifestEndpoint() },
            sandboxMetadata = sandboxMetadata,
            customSandboxProfile = customSandboxProfile,
            sandboxPolicy = sandboxPolicy,
            sandboxDomainRules = sandboxDomainRules,
        )
    }

    /** Encodes [manifest] using LiteBox's pretty-printed 2-space backup JSON schema. */
    fun encodeManifestJson(manifest: LiteBoxManifest): String =
        BACKUP_JSON.encodeToString(manifest)

    /**
     * Generates a sanitized, length-bounded (`<= 128`), case-insensitively deduplicated `.litebox`
     * filename inside [existingNames].
     */
    fun buildExportFilename(
        appName: String,
        key: String,
        sanitizeFn: (String) -> String,
        existingNames: MutableSet<String>,
    ): String {
        val stem = sanitizeExportStem(appName, sanitizeFn)
            .ifEmpty { sanitizeExportStem(key, sanitizeFn) }
            .ifEmpty { FALLBACK_EXPORT_STEM }

        for (attempt in 0..MAX_COLLISION_ATTEMPTS) {
            val suffix = if (attempt == 0) "" else "-$attempt"
            val maxStemLen = (MAX_EXPORT_FILENAME_LENGTH - suffix.length - BACKUP_EXTENSION.length)
                .coerceAtLeast(1)
            val boundedStem = stem.take(maxStemLen)
                .trimEnd('.', ' ')
                .ifEmpty { FALLBACK_EXPORT_STEM.take(maxStemLen) }
            val candidate = "$boundedStem$suffix$BACKUP_EXTENSION"
            if (existingNames.none { it.equals(candidate, ignoreCase = true) }) {
                existingNames += candidate
                return candidate
            }
        }
        error("Unable to allocate unique .litebox export filename")
    }

    /**
     * Decodes and normalizes a v3..v6 `manifest.json` payload, rejecting reserved `DEFAULT` or
     * invalid keys, unsafe `start_url`s, and unsupported versions while skipping unsafe endpoints.
     */
    fun parseAndNormalizeRestoreManifest(manifestJson: String): Result<ParsedRestoreManifest> {
        if (manifestJson.isBlank()) {
            return Result.failure(IllegalArgumentException("Manifest JSON cannot be blank"))
        }

        val jsonObject = runCatching {
            BACKUP_JSON.parseToJsonElement(manifestJson) as? JsonObject
        }.getOrElse { return Result.failure(it) }
            ?: return Result.failure(IllegalArgumentException("Manifest root must be a JSON object"))

        val versionPrimitive = jsonObject["manifest_version"] as? JsonPrimitive
        val version = versionPrimitive
            ?.takeUnless { it.isString }
            ?.intOrNull
            ?: return Result.failure(IllegalArgumentException("Missing integer manifest_version"))
        if (version !in LiteBoxManifest.MIN_SUPPORTED_VERSION..LiteBoxManifest.CURRENT_MANIFEST_VERSION) {
            return Result.failure(
                IllegalArgumentException(
                    "Unsupported manifest_version: $version (expected ${LiteBoxManifest.MIN_SUPPORTED_VERSION}..${LiteBoxManifest.CURRENT_MANIFEST_VERSION})",
                ),
            )
        }

        val cleanKey = jsonStringOrNull(jsonObject, "key")?.trim().orEmpty()
        if (!LiteAppValidators.isValidStorageKey(cleanKey)) {
            return Result.failure(IllegalArgumentException("Invalid or reserved Lite-App storage key"))
        }

        val cleanName = jsonStringOrNull(jsonObject, "name")
            ?.trim()
            ?.takeIf { it.isNotEmpty() && it.none(Char::isISOControl) }
            ?: return Result.failure(IllegalArgumentException("Manifest name must be non-blank"))

        val rawStartUrl = jsonStringOrNull(jsonObject, "start_url")?.trim().orEmpty()
        val normalizedStartUrl = AdminUrlValidators.normalizeStartUrl(rawStartUrl)
            .getOrElse { return Result.failure(it) }
            .takeIf { LiteAppValidators.isNavigableStartUrl(it) }
            ?: return Result.failure(IllegalArgumentException("Manifest start_url is not navigable"))

        val resolvedSandboxId = resolveSandboxId(jsonStringOrNull(jsonObject, "sandbox"))
        val normalizedSandboxSuffix = resolvedSandboxId.storageKey.takeIf { it.isNotEmpty() }
        val normalizedThemeColor = LiteAppValidators.normalizeThemeColorHex(jsonStringOrNull(jsonObject, "theme_color"))
        val decodedDisplayOrder = (jsonObject["display_order"] as? JsonPrimitive)
            ?.takeUnless { it.isString }
            ?.intOrNull
        val decodedSettings = decodeObjectOrDefault(jsonObject["settings"], CoreWebViewSettings())
        val decodedPermissions = decodeObjectOrDefault(jsonObject["permissions"], Permissions())
        val rawSandboxMetadata = decodeObjectOrNull<ManifestSandboxMetadata>(jsonObject["sandbox_metadata"])
        val builtInSandbox = (resolvedSandboxId as? SandboxId.BuiltIn)?.sandbox
        val restoredSandboxMetadata = if (builtInSandbox?.colorName != null && rawSandboxMetadata != null) {
            val cleanLabel = rawSandboxMetadata.label
                ?.let { raw -> AdminUrlValidators.normalizeSandboxLabel(raw).getOrNull() }
            val enabled = rawSandboxMetadata.enabled ?: true
            SandboxMetadata(
                sandbox = builtInSandbox,
                label = cleanLabel,
                enabled = enabled,
            )
        } else {
            null
        }
        val rawCustomProfile = decodeObjectOrNull<ManifestCustomSandboxProfile>(jsonObject["custom_sandbox_profile"])
        val restoredCustomProfile = if (resolvedSandboxId is SandboxId.CustomProfile) {
            rawCustomProfile
                ?.takeIf { it.profileId == resolvedSandboxId.profileId }
                ?.let { rawProfile ->
                    val validName = SandboxProfileValidator.validateDisplayName(rawProfile.displayName).getOrNull()
                        ?: return@let null
                    val validColor = SandboxProfileValidator.normalizeHexColor(rawProfile.colorHex).getOrNull()
                        ?: return@let null
                    CustomSandboxProfile(
                        profileId = resolvedSandboxId.profileId,
                        displayName = validName,
                        colorHex = validColor,
                        enabled = rawProfile.enabled,
                    )
                }
        } else {
            null
        }
        val rawSandboxPolicy = decodeObjectOrNull<ManifestSandboxPolicy>(jsonObject["sandbox_policy"])
        val restoredSandboxPolicy = rawSandboxPolicy?.let { rawPolicy ->
            val rawProxy = if (
                rawPolicy.proxyScheme != null &&
                !rawPolicy.proxyHost.isNullOrBlank() &&
                rawPolicy.proxyPort != null
            ) {
                SandboxProxyConfig(
                    scheme = rawPolicy.proxyScheme!!,
                    host = rawPolicy.proxyHost!!,
                    port = rawPolicy.proxyPort!!,
                    bypassRules = rawPolicy.proxyBypassRules,
                    reverseBypass = rawPolicy.proxyReverseBypass,
                )
            } else {
                null
            }
            SandboxPolicyValidator.normalizePolicy(
                SandboxPolicy(
                    sandboxId = resolvedSandboxId,
                    proxy = rawProxy,
                    ephemeral = rawPolicy.ephemeral,
                    flagSecure = rawPolicy.flagSecure,
                    requireAuth = rawPolicy.requireAuth,
                    authTimeout = SandboxAuthTimeout.fromSeconds(rawPolicy.authTimeoutSec),
                    outboundMode = rawPolicy.outboundMode,
                ),
            )
        }
        val rawDomainRuleHosts = (jsonObject["sandbox_domain_rules"] as? JsonArray)
            .orEmpty()
            .mapNotNull { elem -> (elem as? JsonPrimitive)?.takeIf { it.isString }?.content }
        val restoredDomainRules = if (SandboxPolicyValidator.isAllowedDomainRuleTarget(resolvedSandboxId)) {
            rawDomainRuleHosts
                .mapNotNull { rawHost ->
                    DomainUserAgentRuleValidator.normalizeAndValidateHostPattern(rawHost).getOrNull()
                }
                .distinct()
                .take(SandboxDomainRule.MAX_RULES_PER_SANDBOX)
                .map { pattern ->
                    SandboxDomainRule(
                        hostPattern = pattern,
                        sandboxId = resolvedSandboxId,
                        enabled = true,
                    )
                }
        } else {
            emptyList()
        }

        val tagsArray = jsonObject["tags"] as? JsonArray
        val rawTagCount = tagsArray?.size ?: 0
        val normalizedTags = tagsArray
            .orEmpty()
            .mapNotNull { elem ->
                (elem as? JsonPrimitive)
                    ?.takeIf { it.isString }
                    ?.content
                    ?.let(::normalizeBackupTagName)
            }
            .distinctBy { it.lowercase(Locale.ROOT) }

        val normalizedScripts = (jsonObject["user_scripts"] as? JsonArray)
            .orEmpty()
            .mapNotNull { elem ->
                (elem as? JsonObject)
                    ?.let { obj -> runCatching { BACKUP_JSON.decodeFromJsonElement<UserScriptRef>(obj) }.getOrNull() }
                    ?.fileName
                    ?.trim()
                    ?.takeIf { UserScriptDiskStore.isValidScriptFileName(it) }
                    ?.let(::UserScriptRef)
            }
            .distinctBy { it.fileName.lowercase(Locale.ROOT) }

        val normalizedEndpoints = ArrayList<Endpoint>()
        val seenEndpointTuples = HashSet<Pair<EndpointRole, String>>()
        var skippedEndpoints = 0

        val roleFields = listOf(
            EndpointRole.BOOKMARK to "bookmarks",
            EndpointRole.SEARCH to "search",
            EndpointRole.SHARE to "share",
            EndpointRole.FEED to "feeds",
            EndpointRole.MONITOR to "monitors",
        )
        for ((role, fieldName) in roleFields) {
            val array = jsonObject[fieldName] as? JsonArray ?: continue
            for (elem in array) {
                val rawEndpoint = (elem as? JsonObject)?.let { obj ->
                    val urlElem = obj["url"]
                    val validUrlType = urlElem == null ||
                        urlElem is JsonNull ||
                        (urlElem as? JsonPrimitive)?.isString == true
                    if (!validUrlType) {
                        null
                    } else {
                        runCatching { BACKUP_JSON.decodeFromJsonElement<ManifestEndpoint>(obj) }.getOrNull()
                    }
                }
                if (rawEndpoint == null) {
                    skippedEndpoints++
                    continue
                }
                val normalized = normalizeManifestEndpoint(
                    liteAppKey = cleanKey,
                    role = role,
                    rawEndpoint = rawEndpoint,
                )
                if (normalized == null) {
                    skippedEndpoints++
                    continue
                }
                if (seenEndpointTuples.add(role to normalized.url)) {
                    normalizedEndpoints += normalized
                }
            }
        }

        val restoredApp = LiteApp(
            id = 0L,
            key = cleanKey,
            name = cleanName,
            startUrl = normalizedStartUrl,
            sandbox = normalizedSandboxSuffix,
            themeColorHex = normalizedThemeColor,
            displayOrder = decodedDisplayOrder?.toLong(),
            settings = decodedSettings,
            permissions = decodedPermissions,
        )

        val normalizedFolderName = jsonStringOrNull(jsonObject, "folder")
            ?.let(::normalizeBackupFolderName)

        return Result.success(
            ParsedRestoreManifest(
                bundle = LiteAppRestoreBundle(
                    liteApp = restoredApp,
                    endpoints = normalizedEndpoints,
                    tagNames = normalizedTags,
                    userScripts = normalizedScripts,
                    sandboxMetadata = restoredSandboxMetadata,
                    customSandboxProfile = restoredCustomProfile,
                    sandboxPolicy = restoredSandboxPolicy,
                    sandboxDomainRules = restoredDomainRules,
                    folderName = normalizedFolderName,
                ),
                rawTagCount = rawTagCount,
                skippedEndpointCount = skippedEndpoints,
            ),
        )
    }

    /**
     * Clones [source] with a non-colliding valid storage key (recording it in [existingKeys]), a
     * non-redundant `" (Copy)"` / `" (Copy N)"` display name, `displayOrder = null`, and re-bound
     * child endpoint keys.
     */
    fun allocateCopyBundle(
        source: LiteAppRestoreBundle,
        existingKeys: MutableSet<String>,
        keyGenerator: (String) -> String,
    ): LiteAppRestoreBundle {
        val newKey = allocateUniqueStorageKey(
            startUrl = source.liteApp.startUrl,
            existingKeys = existingKeys,
            keyGenerator = keyGenerator,
        )
        existingKeys += newKey

        val copyName = buildCopyDisplayName(source.liteApp.name)
        return source.copy(
            liteApp = source.liteApp.copy(
                id = 0L,
                key = newKey,
                name = copyName,
                displayOrder = null,
            ),
            endpoints = source.endpoints.map { endpoint ->
                endpoint.copy(
                    id = 0L,
                    liteAppKey = newKey,
                )
            },
        )
    }

    private fun Endpoint.toManifestEndpoint(): ManifestEndpoint = ManifestEndpoint(
        name = name,
        url = url,
        enabled = enabled,
        displayOrder = displayOrder?.toInt(),
        selector = selector?.takeIf { it.isNotBlank() },
    )

    private fun sanitizeExportStem(raw: String, sanitizeFn: (String) -> String): String {
        var cleaned = sanitizeFn(raw)
            .replace('/', ' ')
            .replace('\\', ' ')
            .replace('\u0000', ' ')
            .filterNot { Character.isISOControl(it) }
            .replace(CONSECUTIVE_DOTS_REGEX, ".")
            .trim()
        while (cleaned.endsWith(BACKUP_EXTENSION, ignoreCase = true)) {
            cleaned = cleaned.dropLast(BACKUP_EXTENSION.length).trim()
        }
        return cleaned.trim('.').trim()
    }

    private fun resolveSandboxId(rawSandbox: String?): SandboxId {
        val trimmed = rawSandbox?.trim().orEmpty()
        if (trimmed.isEmpty()) return SandboxId.BuiltIn(Sandbox.DEFAULT)
        Sandbox.entries.firstOrNull { it.suffix.equals(trimmed, ignoreCase = true) }?.let {
            return SandboxId.BuiltIn(it)
        }
        val lower = trimmed.lowercase(Locale.ROOT)
        if (SandboxId.isValidCustomProfileId(lower)) {
            return SandboxId.CustomProfile(lower)
        }
        return SandboxId.BuiltIn(Sandbox.DEFAULT)
    }

    private fun normalizeManifestEndpoint(
        liteAppKey: String,
        role: EndpointRole,
        rawEndpoint: ManifestEndpoint,
    ): Endpoint? {
        val rawUrl = rawEndpoint.url?.trim().orEmpty()
        val normalizedUrl = normalizeEndpointUrlForRole(role, rawUrl) ?: return null

        val cleanName = rawEndpoint.name
            ?.trim()
            ?.takeIf { it.isNotEmpty() && it.none(Char::isISOControl) }
            ?: deriveFallbackEndpointName(role, normalizedUrl)

        val cleanSelector = if (role == EndpointRole.MONITOR) {
            rawEndpoint.selector
                ?.trim()
                ?.takeIf {
                    it.isNotEmpty() &&
                        it.none(Char::isISOControl) &&
                        it.length <= MAX_SELECTOR_LENGTH
                }
        } else {
            null
        }

        return Endpoint(
            id = 0L,
            liteAppKey = liteAppKey,
            role = role,
            url = normalizedUrl,
            enabled = rawEndpoint.enabled ?: true,
            name = cleanName,
            selector = cleanSelector,
            displayOrder = rawEndpoint.displayOrder?.toLong(),
        )
    }

    private fun normalizeEndpointUrlForRole(role: EndpointRole, rawUrl: String): String? =
        when (role) {
            EndpointRole.BOOKMARK -> {
                AdminUrlValidators.normalizeStartUrl(rawUrl)
                    .getOrNull()
                    ?.takeIf { LiteAppValidators.isNavigableStartUrl(it) }
            }

            EndpointRole.SEARCH -> {
                AdminUrlValidators.normalizeUrlTemplate(rawUrl, SEARCH_PLACEHOLDERS).getOrNull()
            }

            EndpointRole.SHARE -> {
                AdminUrlValidators.normalizeUrlTemplate(rawUrl, SHARE_PLACEHOLDERS).getOrNull()
            }

            EndpointRole.FEED,
            EndpointRole.MONITOR,
            -> {
                AdminUrlValidators.normalizeStartUrl(rawUrl)
                    .getOrNull()
                    ?.takeIf {
                        AdminUrlValidators.isAllowedHttpsOrLoopbackUrl(it) &&
                            LiteAppValidators.isNavigableStartUrl(it)
                    }
            }
        }

    private fun deriveFallbackEndpointName(role: EndpointRole, url: String): String {
        val host = url.toHttpUrlOrNull()?.host?.removePrefix("[")?.removeSuffix("]")
        if (!host.isNullOrBlank()) return host
        return role.name.lowercase(Locale.ROOT).replaceFirstChar { it.titlecase(Locale.ROOT) }
    }

    private fun allocateUniqueStorageKey(
        startUrl: String,
        existingKeys: Set<String>,
        keyGenerator: (String) -> String,
    ): String {
        val rawCandidate = keyGenerator(startUrl)
        val base = sanitizeStorageKeyBase(rawCandidate)
        if (LiteAppValidators.isValidStorageKey(base) &&
            existingKeys.none { it.equals(base, ignoreCase = true) }
        ) {
            return base
        }

        for (suffixIndex in 2..MAX_COLLISION_ATTEMPTS) {
            val suffix = "-$suffixIndex"
            val maxPrefixLen = (MAX_STORAGE_KEY_LENGTH - suffix.length).coerceAtLeast(1)
            val prefix = base.take(maxPrefixLen)
                .trimEnd('.')
                .ifBlank { FALLBACK_EXPORT_STEM.take(maxPrefixLen) }
            val candidate = "$prefix$suffix"
            if (LiteAppValidators.isValidStorageKey(candidate) &&
                existingKeys.none { it.equals(candidate, ignoreCase = true) }
            ) {
                return candidate
            }
        }
        error("Unable to allocate unique Lite-App storage key")
    }

    private fun sanitizeStorageKeyBase(rawKey: String): String {
        var sanitized = rawKey.trim()
            .filterNot { it == '/' || it == '\\' || it == '\u0000' || it.isISOControl() }
            .replace("..", "-")
            .trimStart('.')
            .lowercase(Locale.ROOT)
        if (!LiteAppValidators.isValidStorageKey(sanitized)) {
            sanitized = FALLBACK_EXPORT_STEM
        }
        return sanitized.take(MAX_STORAGE_KEY_LENGTH)
    }

    private fun buildCopyDisplayName(rawName: String): String {
        val base = rawName.trim().ifEmpty { FALLBACK_APP_NAME }
        if (base.endsWith(" (Copy)")) {
            val stem = base.removeSuffix(" (Copy)").trimEnd()
            return "$stem (Copy 2)"
        }
        val match = COPY_SUFFIX_REGEX.matchEntire(base)
        if (match != null) {
            val stem = match.groupValues[1].trimEnd()
            val nextNum = (match.groupValues[2].toIntOrNull() ?: 1) + 1
            return "$stem (Copy $nextNum)"
        }
        return "$base (Copy)"
    }

    private fun jsonStringOrNull(root: JsonObject, key: String): String? =
        (root[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun normalizeBackupTagName(rawTag: String): String? =
        (LiteAppValidators.validateTagName(rawTag, maxLength = LiteAppValidators.MAX_TAG_LENGTH)
            as? LiteAppValidators.TagValidationResult.Valid)
            ?.normalized

    private fun normalizeBackupFolderName(rawFolder: String?): String? =
        rawFolder?.let { AdminUrlValidators.normalizeFolderName(it).getOrNull() }

    private inline fun <reified T : Any> decodeObjectOrNull(element: JsonElement?): T? {
        val obj = element as? JsonObject ?: return null
        return runCatching { BACKUP_JSON.decodeFromJsonElement<T>(obj) }.getOrNull()
    }

    private inline fun <reified T : Any> decodeObjectOrDefault(element: JsonElement?, default: T): T =
        decodeObjectOrNull<T>(element) ?: default
}
