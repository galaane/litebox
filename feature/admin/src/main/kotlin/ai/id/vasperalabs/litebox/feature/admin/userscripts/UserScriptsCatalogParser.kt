package ai.id.vasperalabs.litebox.feature.admin.userscripts

import ai.id.vasperalabs.litebox.core.model.AssetFile
import ai.id.vasperalabs.litebox.core.model.UserScriptLibraryItem
import ai.id.vasperalabs.litebox.core.domain.userscripts.UserScriptDiskStore
import ai.id.vasperalabs.litebox.feature.admin.create.AdminUrlValidators
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.decodeFromJsonElement
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.util.Locale

/** Pure-Kotlin parser and template builder for UserScript catalogs and new scripts. */
object UserScriptsCatalogParser {
    const val MAX_USERSCRIPTS_CATALOG_BYTES: Long = 1_048_576L
    const val MAX_USERSCRIPT_BYTES: Long = UserScriptDiskStore.MAX_USERSCRIPT_BYTES

    private const val DEFAULT_CATEGORY: String = "General"
    private const val DEFAULT_VERSION: String = "1.0"
    private const val DEFAULT_MATCH_SUMMARY: String = "*://*/*"
    private const val DEFAULT_SCRIPT_NAME: String = "New UserScript"
    private const val DEFAULT_SCRIPT_STEM: String = "userscript"

    private val INVALID_FILENAME_CHARS_REGEX: Regex = Regex("""[&|\\?*<":>\[\]/'\u0000]+""")
    private val WHITESPACE_RUN_REGEX: Regex = Regex("\\s+")
    private val CONSECUTIVE_DOTS_REGEX: Regex = Regex("\\.{2,}")
    private val HEADER_MARKER_REGEX: Regex = Regex("==/?UserScript==", RegexOption.IGNORE_CASE)
    private val CONTROL_CHARS_REGEX: Regex = Regex("[\\r\\n]+")

    @OptIn(ExperimentalSerializationApi::class)
    private val CATALOG_JSON: Json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        decodeEnumsCaseInsensitive = true
        allowTrailingComma = true
    }

    /**
     * Parses either a `UserScriptLibraryCatalog` (`{"scripts": [...]}`) or an `AssetsContainer`
     * (`{"assets": [{"directory_name": "userscripts", "files": [...]}]}`) payload.
     *
     * Inline `source` is retained only when [isBundled] is `true`. Remote catalogs (`isBundled = false`)
     * strip inline `source` and require a validated `https://` or loopback `http://` URL. Individual
     * malformed or unsafe entries are skipped cleanly, whereas malformed/empty JSON throws cleanly.
     */
    fun parseCatalogJson(rawJson: String, isBundled: Boolean): List<UserScriptLibraryItem> {
        require(rawJson.isNotBlank()) { "UserScripts catalog JSON cannot be blank" }
        val byteSize = rawJson.toByteArray(Charsets.UTF_8).size.toLong()
        require(byteSize <= MAX_USERSCRIPTS_CATALOG_BYTES) {
            "UserScripts catalog JSON exceeds $MAX_USERSCRIPTS_CATALOG_BYTES bytes"
        }

        val root = CATALOG_JSON.parseToJsonElement(rawJson)
        val obj = root as? JsonObject
            ?: throw IllegalArgumentException("UserScripts catalog root must be a JSON object")

        val rawItems = when {
            "scripts" in obj -> decodeScriptsArray(obj)
            "assets" in obj -> decodeAssetsArray(obj)
            else -> throw IllegalArgumentException("UserScripts catalog missing 'scripts' or 'assets'")
        }

        val seenIds = HashSet<String>(rawItems.size)
        val sanitized = ArrayList<UserScriptLibraryItem>(rawItems.size)
        for (item in rawItems) {
            val clean = sanitizeCatalogItem(item, isBundled) ?: continue
            if (seenIds.add(clean.id.lowercase(Locale.ROOT))) {
                sanitized += clean
            }
        }
        return sanitized
    }

    /** Builds a clean LF-delimited `@grant none` UserScript template with header injection stripped. */
    fun buildNewUserScriptTemplate(
        scriptName: String,
        matchPattern: String = DEFAULT_MATCH_SUMMARY,
    ): String {
        val cleanName = sanitizeHeaderLineValue(scriptName).ifEmpty { DEFAULT_SCRIPT_NAME }
        val cleanMatch = sanitizeHeaderLineValue(matchPattern).ifEmpty { DEFAULT_MATCH_SUMMARY }
        return buildString {
            append("// ==UserScript==\n")
            append("// @name ").append(cleanName).append('\n')
            append("// @version ").append(DEFAULT_VERSION).append('\n')
            append("// @run-at document-idle\n")
            append("// @match ").append(cleanMatch).append('\n')
            append("// @grant none\n")
            append("// ==/UserScript==\n\n")
            append("(function () {\n")
            append("    'use strict';\n\n")
            append("})();\n")
        }
    }

    private fun decodeScriptsArray(obj: JsonObject): List<UserScriptLibraryItem> {
        val array = obj["scripts"] as? JsonArray
            ?: throw IllegalArgumentException("UserScripts catalog 'scripts' field must be an array")
        return array.mapNotNull { element ->
            if (element !is JsonObject) return@mapNotNull null
            runCatching { CATALOG_JSON.decodeFromJsonElement<UserScriptLibraryItem>(element) }.getOrNull()
        }
    }

    private fun decodeAssetsArray(obj: JsonObject): List<UserScriptLibraryItem> {
        val array = obj["assets"] as? JsonArray
            ?: throw IllegalArgumentException("UserScripts catalog 'assets' field must be an array")

        val items = ArrayList<UserScriptLibraryItem>()
        val seenAssetIds = HashSet<String>()
        for (groupElement in array) {
            if (groupElement !is JsonObject) continue
            val directoryName = (groupElement["directory_name"] as? JsonPrimitive)
                ?.takeIf { it.isString }
                ?.content
                ?.trim()
                ?: continue
            if (directoryName != UserScriptDiskStore.USERSCRIPTS_DIR_NAME) {
                continue
            }
            val filesArray = groupElement["files"] as? JsonArray ?: continue

            for (fileElement in filesArray) {
                if (fileElement !is JsonObject) continue
                val urlPrimitive = fileElement["url"] as? JsonPrimitive
                if (urlPrimitive == null || !urlPrimitive.isString) continue
                val assetFile = runCatching {
                    CATALOG_JSON.decodeFromJsonElement<AssetFile>(fileElement)
                }.getOrNull() ?: continue
                val validUrl = normalizeSafeRemoteUrl(assetFile.url) ?: continue
                val fileName = resolveAssetFileName(assetFile.filename, validUrl) ?: continue
                val baseId = fileName.lowercase(Locale.ROOT)
                var uniqueId = fileName
                var suffix = 2
                while (!seenAssetIds.add(uniqueId.lowercase(Locale.ROOT))) {
                    uniqueId = "$baseId-$suffix"
                    suffix++
                }
                val displayName = fileName
                    .dropLast(UserScriptDiskStore.SCRIPT_SUFFIX.length)
                    .ifBlank { fileName }
                items += UserScriptLibraryItem(
                    id = uniqueId,
                    name = displayName,
                    fileName = fileName,
                    url = validUrl,
                    sha256 = assetFile.sha256?.trim()?.takeIf { it.isNotEmpty() },
                    md5 = assetFile.md5?.trim()?.takeIf { it.isNotEmpty() },
                )
            }
        }
        return items
    }

    private fun sanitizeCatalogItem(
        item: UserScriptLibraryItem,
        isBundled: Boolean,
    ): UserScriptLibraryItem? {
        val cleanId = item.id.trim()
        if (cleanId.isEmpty() || cleanId.any { it.isISOControl() }) return null

        val cleanName = item.name.trim()
        if (cleanName.isEmpty() || cleanName.any { it.isISOControl() }) return null

        val trimmedUrl = item.url?.trim()?.takeIf { it.isNotEmpty() }
        val validUrl = if (trimmedUrl != null) {
            normalizeSafeRemoteUrl(trimmedUrl) ?: return null
        } else {
            null
        }

        val validSource = if (isBundled) {
            item.source?.takeIf {
                it.isNotBlank() && it.toByteArray(Charsets.UTF_8).size.toLong() <= MAX_USERSCRIPT_BYTES
            }
        } else {
            null
        }

        if (!isBundled && validUrl == null) return null
        if (validSource == null && validUrl == null) return null

        val validFileName = resolveCatalogFileName(
            rawFileName = item.fileName,
            fallbackUrl = validUrl,
            fallbackLabel = cleanName,
            fallbackId = cleanId,
        ) ?: return null

        val cleanCategory = item.category.trim()
            .filterNot { it.isISOControl() }
            .ifEmpty { DEFAULT_CATEGORY }
        val cleanVersion = item.version.trim()
            .filterNot { it.isISOControl() }
            .ifEmpty { DEFAULT_VERSION }
        val cleanMatchSummary = item.matchSummary.trim()
            .filterNot { it.isISOControl() }
            .ifEmpty { DEFAULT_MATCH_SUMMARY }

        return UserScriptLibraryItem(
            id = cleanId,
            name = cleanName,
            description = item.description.trim(),
            category = cleanCategory,
            version = cleanVersion,
            author = item.author?.trim()?.takeIf { it.isNotEmpty() },
            fileName = validFileName,
            matchSummary = cleanMatchSummary,
            source = validSource,
            url = validUrl,
            sha256 = item.sha256?.trim()?.takeIf { it.isNotEmpty() },
            md5 = item.md5?.trim()?.takeIf { it.isNotEmpty() },
        )
    }

    private fun resolveAssetFileName(explicitName: String?, validUrl: String): String? {
        if (explicitName != null) {
            val trimmed = explicitName.trim()
            if (hasUnsafePathChars(trimmed)) return null
            if (UserScriptDiskStore.isValidScriptFileName(trimmed)) return trimmed
            return synthesizeScriptFileName(trimmed, lastUrlSegment(validUrl))
        }
        val segment = lastUrlSegment(validUrl)
        if (segment != null && UserScriptDiskStore.isValidScriptFileName(segment)) {
            return segment
        }
        return synthesizeScriptFileName(segment)
    }

    private fun resolveCatalogFileName(
        rawFileName: String,
        fallbackUrl: String?,
        fallbackLabel: String,
        fallbackId: String,
    ): String? {
        val trimmed = rawFileName.trim()
        if (trimmed.isNotEmpty()) {
            if (hasUnsafePathChars(trimmed)) return null
            if (UserScriptDiskStore.isValidScriptFileName(trimmed)) return trimmed
        }
        val urlSegment = fallbackUrl?.let(::lastUrlSegment)
        if (urlSegment != null && UserScriptDiskStore.isValidScriptFileName(urlSegment)) {
            return urlSegment
        }
        return synthesizeScriptFileName(trimmed, urlSegment, fallbackLabel, fallbackId)
    }

    private fun hasUnsafePathChars(fileName: String): Boolean =
        fileName.startsWith('.') ||
            '/' in fileName ||
            '\\' in fileName ||
            '\u0000' in fileName ||
            ".." in fileName ||
            fileName.any { Character.isISOControl(it) }

    private fun synthesizeScriptFileName(vararg candidates: String?): String? {
        val suffix = UserScriptDiskStore.SCRIPT_SUFFIX
        val maxStemLength = UserScriptDiskStore.MAX_FILENAME_LENGTH - suffix.length
        for (raw in candidates) {
            val trimmed = raw?.trim().orEmpty()
            if (trimmed.isEmpty() || hasUnsafePathChars(trimmed)) continue
            val withoutExt = when {
                trimmed.endsWith(suffix, ignoreCase = true) -> trimmed.dropLast(suffix.length)
                trimmed.endsWith(".js", ignoreCase = true) -> trimmed.dropLast(3)
                else -> trimmed
            }
            val cleaned = withoutExt
                .replace(INVALID_FILENAME_CHARS_REGEX, " ")
                .filterNot { Character.isISOControl(it) }
                .replace(CONSECUTIVE_DOTS_REGEX, ".")
                .trim()
                .replace(WHITESPACE_RUN_REGEX, "-")
                .trim('.', '-')
                .take(maxStemLength)
                .trimEnd('.', '-')
            if (cleaned.isNotEmpty()) {
                val candidate = "$cleaned$suffix"
                if (UserScriptDiskStore.isValidScriptFileName(candidate)) {
                    return candidate
                }
            }
        }
        val fallback = "${DEFAULT_SCRIPT_STEM.take(maxStemLength)}$suffix"
        return fallback.takeIf { UserScriptDiskStore.isValidScriptFileName(it) }
    }

    private fun lastUrlSegment(url: String): String? =
        url.toHttpUrlOrNull()
            ?.pathSegments
            ?.lastOrNull { it.isNotBlank() }
            ?.trim()

    private fun normalizeSafeRemoteUrl(rawUrl: String): String? =
        AdminUrlValidators.normalizeStartUrl(rawUrl)
            .getOrNull()
            ?.takeIf { AdminUrlValidators.isAllowedHttpsOrLoopbackUrl(it) }

    private fun sanitizeHeaderLineValue(raw: String): String =
        raw.replace(CONTROL_CHARS_REGEX, " ")
            .replace(HEADER_MARKER_REGEX, " ")
            .map { if (it.isISOControl()) ' ' else it }
            .joinToString("")
            .replace(WHITESPACE_RUN_REGEX, " ")
            .trim()
}
