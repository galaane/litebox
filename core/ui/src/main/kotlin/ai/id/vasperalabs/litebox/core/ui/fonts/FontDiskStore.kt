package ai.id.vasperalabs.litebox.core.ui.fonts

import android.graphics.Typeface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.text.font.FontFamily
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException

/** Metadata for a custom `.ttf` / `.otf` font installed under `<filesDir>/fonts/`. */
@Immutable
data class InstalledFont(
    val fileName: String,
    val displayName: String,
    val canonicalPath: String,
)

/**
 * Loads a custom [FontFamily] off-Main and caches decoded typefaces in [FontDiskStore]'s
 * bounded LRU cache so LazyColumn items and theme recompositions never re-parse `.ttf`/`.otf`
 * files on the Main thread.
 */
@Composable
fun rememberAsyncFontFamily(canonicalPath: String?): FontFamily {
    val trimmed = canonicalPath?.trim()?.takeIf { it.isNotEmpty() } ?: return FontFamily.Default
    val cached = remember(trimmed) { FontDiskStore.peekCachedFontFamily(trimmed) }
    val loaded by produceState(
        initialValue = cached ?: FontFamily.Default,
        key1 = trimmed,
    ) {
        value = FontDiskStore.loadFontFamily(trimmed)
    }
    return loaded
}

/** Path-hardened disk reader and bounded LRU font loader for Reader Mode custom fonts. */
object FontDiskStore {
    const val MAX_FONT_BYTES: Long = 16L * 1024L * 1024L
    internal const val MAX_FONT_FAMILY_CACHE_ENTRIES: Int = 16
    private const val FONTS_DIR_NAME: String = "fonts"
    private val SUPPORTED_EXTENSIONS: Set<String> = setOf("ttf", "otf")
    private val MULTI_SPACE_REGEX: Regex = Regex("\\s+")

    private data class FontCacheKey(
        val canonicalPath: String,
        val lastModified: Long,
        val length: Long,
    )

    private val fontCacheLock = Any()
    private val latestByPath = HashMap<String, Pair<FontCacheKey, FontFamily>>()
    private val fontFamilyCache = object : LinkedHashMap<FontCacheKey, FontFamily>(
        MAX_FONT_FAMILY_CACHE_ENTRIES,
        0.75f,
        true,
    ) {
        override fun removeEldestEntry(eldest: MutableMap.MutableEntry<FontCacheKey, FontFamily>?): Boolean {
            if (size > MAX_FONT_FAMILY_CACHE_ENTRIES) {
                eldest?.key?.let { evictedKey ->
                    val latest = latestByPath[evictedKey.canonicalPath]
                    if (latest != null && latest.first == evictedKey) {
                        latestByPath.remove(evictedKey.canonicalPath)
                    }
                }
                return true
            }
            return false
        }
    }

    /** Formats a font file name by stripping its `.ttf`/`.otf` extension and normalizing `-`/`_` to spaces. */
    fun formatDisplayName(fileName: String): String {
        val baseName = fileName.substringBeforeLast('.', missingDelimiterValue = fileName)
        return baseName
            .replace('-', ' ')
            .replace('_', ' ')
            .replace(MULTI_SPACE_REGEX, " ")
            .trim()
            .ifEmpty { fileName }
    }

    /** Returns an already-cached [FontFamily] for [canonicalPath] in memory without disk I/O, or `null`. */
    fun peekCachedFontFamily(canonicalPath: String): FontFamily? {
        val trimmed = canonicalPath.trim().takeIf { it.isNotEmpty() } ?: return null
        synchronized(fontCacheLock) {
            val latest = latestByPath[trimmed] ?: return null
            // Touch access-ordered LRU entry on read.
            return fontFamilyCache[latest.first] ?: latest.second
        }
    }

    /**
     * Loads and caches [FontFamily] for [canonicalPath] off-Main (`Dispatchers.IO`), keyed by
     * `(canonicalPath, lastModified, length)`, returning [FontFamily.Default] on missing/corrupt files.
     */
    suspend fun loadFontFamily(
        canonicalPath: String,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    ): FontFamily = loadFontFamily(canonicalPath, ioDispatcher) { path ->
        FontFamily(Typeface.createFromFile(path))
    }

    internal suspend fun loadFontFamily(
        canonicalPath: String,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
        loader: (String) -> FontFamily,
    ): FontFamily {
        val trimmed = canonicalPath.trim().takeIf { it.isNotEmpty() } ?: return FontFamily.Default
        return withContext(ioDispatcher) {
            val file = File(trimmed)
            if (!file.isFile) return@withContext FontFamily.Default
            val length = file.length()
            if (length <= 0L) return@withContext FontFamily.Default
            val cacheKey = FontCacheKey(
                canonicalPath = trimmed,
                lastModified = file.lastModified(),
                length = length,
            )
            synchronized(fontCacheLock) {
                fontFamilyCache[cacheKey]?.let { cached ->
                    latestByPath[trimmed] = cacheKey to cached
                    return@withContext cached
                }
            }
            val loaded = runCatching { loader(trimmed) }.getOrNull() ?: return@withContext FontFamily.Default
            synchronized(fontCacheLock) {
                fontFamilyCache[cacheKey] = loaded
                latestByPath[trimmed] = cacheKey to loaded
            }
            loaded
        }
    }

    internal fun clearFontFamilyCache() {
        synchronized(fontCacheLock) {
            fontFamilyCache.clear()
            latestByPath.clear()
        }
    }

    /** Lists valid `.ttf`/`.otf` fonts (`1..16 MiB`) inside `<filesDir>/fonts/`, sorted by display name. */
    suspend fun listInstalledFonts(
        filesDir: File,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    ): List<InstalledFont> = withContext(ioDispatcher) {
        val fontsDir = try {
            File(filesDir, FONTS_DIR_NAME).canonicalFile
        } catch (_: IOException) {
            return@withContext emptyList()
        }
        if (!fontsDir.isDirectory) return@withContext emptyList()

        val entries = fontsDir.listFiles() ?: return@withContext emptyList()
        entries
            .mapNotNull { entry ->
                val canonical = try {
                    entry.canonicalFile
                } catch (_: IOException) {
                    return@mapNotNull null
                }
                if (!isValidFontFile(fontsDir, canonical)) return@mapNotNull null
                InstalledFont(
                    fileName = canonical.name,
                    displayName = formatDisplayName(canonical.name),
                    canonicalPath = canonical.path,
                )
            }
            .sortedWith(
                compareBy<InstalledFont> { it.displayName.lowercase() }
                    .thenBy { it.fileName.lowercase() },
            )
    }

    /**
     * Resolves [storedPath] to a canonical `.ttf`/`.otf` file inside `<filesDir>/fonts/`,
     * returning `null` if blank, missing, oversized, wrong extension, or escaping `fonts/`.
     */
    suspend fun resolveValidFontFileOrNull(
        filesDir: File,
        storedPath: String?,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    ): File? {
        val trimmed = storedPath?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return withContext(ioDispatcher) {
            try {
                val fontsDir = File(filesDir, FONTS_DIR_NAME).canonicalFile
                val candidate = File(trimmed).canonicalFile
                if (!isValidFontFile(fontsDir, candidate)) return@withContext null
                candidate
            } catch (_: IOException) {
                null
            }
        }
    }

    private fun isValidFontFile(canonicalFontsDir: File, canonicalFile: File): Boolean {
        if (canonicalFile.parentFile != canonicalFontsDir) return false
        if (!canonicalFile.isFile) return false
        if (canonicalFile.extension.lowercase() !in SUPPORTED_EXTENSIONS) return false
        return canonicalFile.length() in 1L..MAX_FONT_BYTES
    }
}
