package ai.id.vasperalabs.litebox.core.rustbridge

import android.content.Context
import java.io.File
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import uniffi.litebox_core.ArchiveExtractOptions
import uniffi.litebox_core.CleanedUrlResult
import uniffi.litebox_core.ContentBlockerEngine
import uniffi.litebox_core.ExtractedArticle
import uniffi.litebox_core.ExtractedLiteBoxArchive
import uniffi.litebox_core.FeedArticleItem
import uniffi.litebox_core.LiteBoxCoreException
import uniffi.litebox_core.PageMetadata
import uniffi.litebox_core.PageSourceBundle
import uniffi.litebox_core.ParsedHostsResult
import uniffi.litebox_core.UserAgentResolution
import uniffi.litebox_core.UserScriptHeaderEntry
import uniffi.litebox_core.UserScriptMatchDescriptor
import uniffi.litebox_core.UserScriptRecord
import uniffi.litebox_core.UserScriptRunAt
import uniffi.litebox_core.WebManifestResult

/** Process-guarded Kotlin facade over all 7 `litebox-core` Rust subsystems via UniFFI. */
object RustCoreBridge {
    /** Default `.litebox` archive maximum entry count (`64`). */
    const val DEFAULT_ARCHIVE_MAX_ENTRIES: UInt = 64u

    /** Default `.litebox` archive maximum uncompressed payload budget (`16 MiB`). */
    const val DEFAULT_ARCHIVE_MAX_UNCOMPRESSED_BYTES: ULong = 16_777_216uL

    /** Filename under `filesDir` for the shared read-only `mmap` content-blocker snapshot. */
    const val CONTENT_BLOCKER_SNAPSHOT_FILENAME: String = "content-blocker.bin"

    @Volatile
    private var defaultDispatcher: CoroutineDispatcher = Dispatchers.Default

    @Volatile
    private var ioDispatcher: CoroutineDispatcher = Dispatchers.IO

    private const val NULL_ETLD_SENTINEL = "\u0000"
    private const val MAX_CACHEABLE_URL_LENGTH = 512
    private const val MAX_CACHEABLE_CLEAN_URL_LENGTH = 2048
    private const val MAX_CACHEABLE_UA_SETTING_LENGTH = 512

    private data class UaResolutionCacheKey(
        val chromeMajorVersion: String,
        val settingValue: String?,
        val desktopMode: Boolean,
    )

    private class BoundedLruCache<K : Any, V : Any>(
        private val maxEntries: Int,
    ) {
        private val lock = Any()
        private val map = object : LinkedHashMap<K, V>(maxEntries.coerceAtMost(64), 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<K, V>): Boolean =
                size > maxEntries
        }

        fun get(key: K): V? = synchronized(lock) { map[key] }

        fun put(key: K, value: V) {
            synchronized(lock) {
                map[key] = value
            }
        }

        fun putIf(key: K, value: V, condition: () -> Boolean) {
            synchronized(lock) {
                if (condition()) {
                    map[key] = value
                }
            }
        }

        fun clear() {
            synchronized(lock) {
                map.clear()
            }
        }
    }

    private val blockerResetEpoch = AtomicLong(0L)
    private val blockerWriteEpoch = AtomicLong(0L)
    private val activeBlockerWrites = AtomicInteger(0)

    private val etldCache = BoundedLruCache<String, String>(512)
    private val hostBlockedCache = BoundedLruCache<String, Boolean>(1024)
    private val urlBlockedCache = BoundedLruCache<String, Boolean>(512)
    private val cleanUrlCache = BoundedLruCache<String, CleanedUrlResult>(512)
    private val uaResolutionCache = BoundedLruCache<UaResolutionCacheKey, UserAgentResolution>(64)

    internal fun onBlockerEngineReset() {
        blockerResetEpoch.incrementAndGet()
        blockerWriteEpoch.incrementAndGet()
        etldCache.clear()
        hostBlockedCache.clear()
        urlBlockedCache.clear()
    }

    private fun invalidateBlockerLookupCaches() {
        hostBlockedCache.clear()
        urlBlockedCache.clear()
    }

    private inline fun <T> withBlockerCacheInvalidation(block: () -> T): T {
        activeBlockerWrites.incrementAndGet()
        blockerWriteEpoch.incrementAndGet()
        invalidateBlockerLookupCaches()
        return try {
            block()
        } finally {
            blockerWriteEpoch.incrementAndGet()
            invalidateBlockerLookupCaches()
            activeBlockerWrites.decrementAndGet()
        }
    }

    private fun asciiHostCacheKey(raw: String): String? {
        val len = raw.length
        if (len == 0 || len > 253) return null
        var hasUppercase = false
        for (i in 0 until len) {
            val ch = raw[i]
            if (ch !in '\u0021'..'\u007E') return null
            if (ch in 'A'..'Z') hasUppercase = true
        }
        val lower = if (!hasUppercase) {
            raw
        } else {
            buildString(len) {
                for (i in 0 until len) {
                    val ch = raw[i]
                    append(if (ch in 'A'..'Z') (ch.code + 32).toChar() else ch)
                }
            }
        }
        // Strip at most ONE trailing root '.' to match Rust's FQDN normalization without masking "example.com..".
        val stripped = if (lower.endsWith('.')) lower.substring(0, lower.length - 1) else lower
        return stripped.takeIf { it.isNotEmpty() }
    }

    internal fun setDispatchersForTests(
        default: CoroutineDispatcher,
        io: CoroutineDispatcher,
    ) {
        defaultDispatcher = default
        ioDispatcher = io
    }

    internal fun resetForTests() {
        defaultDispatcher = Dispatchers.Default
        ioDispatcher = Dispatchers.IO
        BlockerEngineHolder.resetForTests()
        cleanUrlCache.clear()
        uaResolutionCache.clear()
        ProcessGuard.resetForTests()
    }

    /** Returns the semantic version of the compiled `litebox-core` Rust crate. */
    fun coreVersion(): String {
        ProcessGuard.requireNonPhoenix("coreVersion")
        return uniffi.litebox_core.liteboxCoreVersion()
    }

    /** Returns or initializes the shared process-wide [ContentBlockerEngine] singleton from raw Mozilla or binary [pslBytes]; callers must not call `.close()` or `.destroy()`. */
    @Throws(LiteBoxCoreException::class)
    fun initBlockerFromPslBytes(pslBytes: ByteArray): ContentBlockerEngine {
        ProcessGuard.requireNonPhoenix("initBlockerFromPslBytes")
        return BlockerEngineHolder.getOrInit { pslBytes }
    }

    /** Returns the shared process-wide [ContentBlockerEngine] singleton if already initialized, or `null`; callers must not call `.close()` or `.destroy()`. */
    fun currentBlockerOrNull(): ContentBlockerEngine? {
        ProcessGuard.requireNonPhoenix("currentBlockerOrNull")
        return BlockerEngineHolder.peekOrNull()
    }

    /** Checks if [host] is blocked (with optional parent-domain matching up to eTLD+1) after initializing from [context]. */
    @Throws(LiteBoxCoreException::class)
    fun isRequestHostBlocked(
        context: Context,
        host: String?,
        checkEtld: Boolean = true,
    ): Boolean {
        ProcessGuard.requireNonPhoenix("isRequestHostBlocked")
        if (host.isNullOrEmpty()) return false
        val normalizedKey = asciiHostCacheKey(host)?.let { if (checkEtld) "1:$it" else "0:$it" }
        val writesBeforeLookup = activeBlockerWrites.get()
        val epochBeforeLookup = blockerWriteEpoch.get()
        if (normalizedKey != null && writesBeforeLookup == 0) {
            hostBlockedCache.get(normalizedKey)?.let { cached ->
                if (activeBlockerWrites.get() == 0 && blockerWriteEpoch.get() == epochBeforeLookup) {
                    return cached
                }
            }
        }
        val engine = BlockerEngineHolder.getOrInit(context)
        val writesBefore = activeBlockerWrites.get()
        val epochBefore = blockerWriteEpoch.get()
        val blocked = engine.isHostBlocked(host, checkEtld)
        if (normalizedKey != null && writesBefore == 0) {
            hostBlockedCache.putIf(normalizedKey, blocked) {
                activeBlockerWrites.get() == 0 && blockerWriteEpoch.get() == epochBefore
            }
        }
        return blocked
    }

    /** Checks if [url]'s host is blocked (with optional parent-domain matching up to eTLD+1) after initializing from [context]. */
    @Throws(LiteBoxCoreException::class)
    fun isUrlBlocked(
        context: Context,
        url: String,
        checkEtld: Boolean = true,
    ): Boolean {
        ProcessGuard.requireNonPhoenix("isUrlBlocked")
        val cacheKey = if (url.length <= MAX_CACHEABLE_URL_LENGTH) {
            if (checkEtld) "1:$url" else "0:$url"
        } else {
            null
        }
        val writesBeforeLookup = activeBlockerWrites.get()
        val epochBeforeLookup = blockerWriteEpoch.get()
        if (cacheKey != null && writesBeforeLookup == 0) {
            urlBlockedCache.get(cacheKey)?.let { cached ->
                if (activeBlockerWrites.get() == 0 && blockerWriteEpoch.get() == epochBeforeLookup) {
                    return cached
                }
            }
        }
        val engine = BlockerEngineHolder.getOrInit(context)
        val writesBefore = activeBlockerWrites.get()
        val epochBefore = blockerWriteEpoch.get()
        val blocked = engine.isBlocked(url, checkEtld)
        if (cacheKey != null && writesBefore == 0) {
            urlBlockedCache.putIf(cacheKey, blocked) {
                activeBlockerWrites.get() == 0 && blockerWriteEpoch.get() == epochBefore
            }
        }
        return blocked
    }

    /** Computes the registrable eTLD+1 domain for [host] using the PSL engine initialized from [context]. */
    @Throws(LiteBoxCoreException::class)
    fun effectiveTldPlusOne(context: Context, host: String): String? {
        ProcessGuard.requireNonPhoenix("effectiveTldPlusOne")
        val cacheKey = asciiHostCacheKey(host)
        val resetEpochBeforeLookup = blockerResetEpoch.get()
        if (cacheKey != null) {
            etldCache.get(cacheKey)?.let { cached ->
                if (blockerResetEpoch.get() == resetEpochBeforeLookup) {
                    return if (cached == NULL_ETLD_SENTINEL) null else cached
                }
            }
        }
        val engine = BlockerEngineHolder.getOrInit(context)
        val resetEpochBefore = blockerResetEpoch.get()
        val result = engine.effectiveTldPlusOne(host)
        if (cacheKey != null) {
            etldCache.putIf(cacheKey, result ?: NULL_ETLD_SENTINEL) {
                blockerResetEpoch.get() == resetEpochBefore
            }
        }
        return result
    }

    /** Parses and normalizes hosts-file lines on `Dispatchers.Default`, filtering excluded local hosts. */
    @Throws(LiteBoxCoreException::class)
    suspend fun parseHostsText(context: Context, rawHostsText: String): ParsedHostsResult {
        ProcessGuard.requireNonPhoenix("parseHostsText")
        return withContext(defaultDispatcher) {
            BlockerEngineHolder.getOrInit(context).parseHostsText(rawHostsText)
        }
    }

    /** Atomically replaces the active blocked-host table on `Dispatchers.IO`. */
    @Throws(LiteBoxCoreException::class)
    suspend fun replaceBlockedHosts(context: Context, mergedHostsNewlineSeparated: String) {
        ProcessGuard.requireNonPhoenix("replaceBlockedHosts")
        withContext(ioDispatcher) {
            withBlockerCacheInvalidation {
                BlockerEngineHolder.getOrInit(context).replaceHosts(mergedHostsNewlineSeparated)
            }
        }
    }

    /** Replaces the active host allowlist exceptions in the shared [ContentBlockerEngine]. */
    @Throws(LiteBoxCoreException::class)
    fun setExceptionHosts(context: Context, exceptionHosts: List<String>) {
        ProcessGuard.requireNonPhoenix("setExceptionHosts")
        withBlockerCacheInvalidation {
            BlockerEngineHolder.getOrInit(context).setExceptionHosts(exceptionHosts)
        }
    }

    /** Returns the number of normalized blocked hosts currently loaded in [ContentBlockerEngine]. */
    @Throws(LiteBoxCoreException::class)
    fun blockedHostCount(context: Context): ULong {
        ProcessGuard.requireNonPhoenix("blockedHostCount")
        return BlockerEngineHolder.getOrInit(context).hostCount()
    }

    /** Compiles normalized blocked and exception hosts atomically to [snapshotFile] and maps it into [ContentBlockerEngine] on `Dispatchers.IO`. */
    @Throws(LiteBoxCoreException::class)
    suspend fun compileAndWriteBlockedSnapshot(
        context: Context,
        snapshotFile: File,
        mergedHostsNewlineSeparated: String,
        exceptionHosts: List<String> = emptyList(),
    ): ULong {
        ProcessGuard.requireNonPhoenix("compileAndWriteBlockedSnapshot")
        return withContext(ioDispatcher) {
            withBlockerCacheInvalidation {
                BlockerEngineHolder.getOrInit(context).compileAndWriteSnapshot(
                    snapshotFile.absolutePath,
                    mergedHostsNewlineSeparated,
                    exceptionHosts,
                )
            }
        }
    }

    /** Memory-maps a compiled content-blocker snapshot from [snapshotFile] into [ContentBlockerEngine] on `Dispatchers.IO`. */
    @Throws(LiteBoxCoreException::class)
    suspend fun loadBlockedSnapshot(context: Context, snapshotFile: File) {
        ProcessGuard.requireNonPhoenix("loadBlockedSnapshot")
        withContext(ioDispatcher) {
            withBlockerCacheInvalidation {
                BlockerEngineHolder.getOrInit(context).loadSnapshot(snapshotFile.absolutePath)
            }
        }
    }

    /** Returns `true` when the active [ContentBlockerEngine] is backed by a `MAP_SHARED` snapshot. */
    @Throws(LiteBoxCoreException::class)
    fun isBlockerSnapshotBacked(context: Context): Boolean {
        ProcessGuard.requireNonPhoenix("isBlockerSnapshotBacked")
        return BlockerEngineHolder.getOrInit(context).isSnapshotBacked()
    }

    /** Unwraps Google/Facebook redirects and strips the 88 tracked query parameters from [rawUrl]. */
    fun cleanUrl(rawUrl: String): CleanedUrlResult {
        ProcessGuard.requireNonPhoenix("cleanUrl")
        return cleanUrlCached(rawUrl)
    }

    /** Convenience wrapper returning only the cleaned URL string produced by [cleanUrl]. */
    fun stripTrackingParams(rawUrl: String): String {
        ProcessGuard.requireNonPhoenix("stripTrackingParams")
        return cleanUrlCached(rawUrl).cleanedUrl
    }

    private fun cleanUrlCached(rawUrl: String): CleanedUrlResult {
        if (rawUrl.length > MAX_CACHEABLE_CLEAN_URL_LENGTH) {
            return uniffi.litebox_core.cleanUrl(rawUrl)
        }
        cleanUrlCache.get(rawUrl)?.let { return it }
        return uniffi.litebox_core.cleanUrl(rawUrl).also { cleanUrlCache.put(rawUrl, it) }
    }

    /** Parses a UserScript source string and optional [fileName] into a [UserScriptRecord] on `Dispatchers.Default`. */
    @Throws(LiteBoxCoreException::class)
    suspend fun parseUserscript(rawSource: String, fileName: String? = null): UserScriptRecord {
        ProcessGuard.requireNonPhoenix("parseUserscript")
        return withContext(defaultDispatcher) {
            uniffi.litebox_core.parseUserscript(rawSource, fileName)
        }
    }

    /** Serializes [script] back to canonical LF-delimited `// ==UserScript==` format. */
    fun serializeUserscript(script: UserScriptRecord): String {
        ProcessGuard.requireNonPhoenix("serializeUserscript")
        return uniffi.litebox_core.serializeUserscript(script)
    }

    /** Returns `true` when [headers] contain no `@require` and only `"none"` `@grant` directives. */
    fun validateUserscriptCompatibility(headers: List<UserScriptHeaderEntry>): Boolean {
        ProcessGuard.requireNonPhoenix("validateUserscriptCompatibility")
        return uniffi.litebox_core.validateUserscriptCompatibility(headers)
    }

    /** Matches an HTTP(S) [url] against a UserScript `@match`, `@include`, or `@exclude` [pattern]. */
    fun matchUserscriptUrl(url: String, pattern: String): Boolean {
        ProcessGuard.requireNonPhoenix("matchUserscriptUrl")
        return uniffi.litebox_core.matchUserscriptUrl(url, pattern)
    }

    /** Filters compatible [scripts] matching [pageUrl] and injection phase [runAt]. */
    fun selectMatchingScripts(
        scripts: List<UserScriptRecord>,
        pageUrl: String,
        runAt: UserScriptRunAt,
    ): List<UserScriptRecord> {
        ProcessGuard.requireNonPhoenix("selectMatchingScripts")
        return uniffi.litebox_core.selectMatchingScripts(scripts, pageUrl, runAt)
    }

    /** Returns zero-based indices of compatible [descriptors] matching [pageUrl] and optional [runAt] (or all phases when `null`) without marshaling script bodies. */
    fun selectMatchingScriptIndices(
        descriptors: List<UserScriptMatchDescriptor>,
        pageUrl: String,
        runAt: UserScriptRunAt? = null,
    ): List<Int> {
        ProcessGuard.requireNonPhoenix("selectMatchingScriptIndices")
        if (descriptors.isEmpty()) return emptyList()
        return uniffi.litebox_core.selectMatchingScriptIndices(descriptors, pageUrl, runAt)
            .map { it.toInt() }
    }

    /** Extracts Reader Mode blocks and `275` WPM reading time from [html] resolved against [baseUrl] on `Dispatchers.Default`. */
    @Throws(LiteBoxCoreException::class)
    suspend fun extractArticle(html: String, baseUrl: String): ExtractedArticle {
        ProcessGuard.requireNonPhoenix("extractArticle")
        return withContext(defaultDispatcher) {
            uniffi.litebox_core.extractArticle(html, baseUrl)
        }
    }

    /** Extracts page metadata and optionally Reader Mode content in a single HTML DOM parse on `Dispatchers.Default`. */
    suspend fun extractPageSourceBundle(
        html: String,
        baseUrl: String,
        extractReaderArticle: Boolean,
    ): PageSourceBundle {
        ProcessGuard.requireNonPhoenix("extractPageSourceBundle")
        return withContext(defaultDispatcher) {
            uniffi.litebox_core.extractPageSourceBundle(html, baseUrl, extractReaderArticle)
        }
    }

    /** Extracts page title, feeds, favicon, and manifest links from [html] resolved against [baseUrl] on `Dispatchers.Default`. */
    suspend fun extractPageMetadata(html: String, baseUrl: String): PageMetadata {
        ProcessGuard.requireNonPhoenix("extractPageMetadata")
        return withContext(defaultDispatcher) {
            uniffi.litebox_core.extractPageMetadata(html, baseUrl)
        }
    }

    /** Parses a W3C Web App Manifest JSON payload resolved against [manifestUrl] on `Dispatchers.Default`. */
    @Throws(LiteBoxCoreException::class)
    suspend fun parseWebManifest(manifestJson: String, manifestUrl: String): WebManifestResult {
        ProcessGuard.requireNonPhoenix("parseWebManifest")
        return withContext(defaultDispatcher) {
            uniffi.litebox_core.parseWebManifest(manifestJson, manifestUrl)
        }
    }

    /** Parses an RSS, Atom, or JSON Feed byte payload into normalized [FeedArticleItem] entries on `Dispatchers.Default`. */
    @Throws(LiteBoxCoreException::class)
    suspend fun parseSyndicationFeed(
        feedBytes: ByteArray,
        sourceUrl: String,
        nowMs: Long,
    ): List<FeedArticleItem> {
        ProcessGuard.requireNonPhoenix("parseSyndicationFeed")
        return withContext(defaultDispatcher) {
            uniffi.litebox_core.parseSyndicationFeed(feedBytes, sourceUrl, nowMs)
        }
    }

    /** Extracts web monitor entries from [html] using [cssSelector] (default `"*"`) on `Dispatchers.Default`. */
    @Throws(LiteBoxCoreException::class)
    suspend fun extractMonitorEntries(
        html: String,
        pageUrl: String,
        cssSelector: String? = null,
        nowMs: Long,
    ): List<FeedArticleItem> {
        ProcessGuard.requireNonPhoenix("extractMonitorEntries")
        return withContext(defaultDispatcher) {
            uniffi.litebox_core.extractMonitorEntries(html, pageUrl, cssSelector, nowMs)
        }
    }

    /** Deduplicates [candidates] against [existingTitles] using bounded Levenshtein title matching on `Dispatchers.Default`. */
    suspend fun deduplicateEntries(
        candidates: List<FeedArticleItem>,
        existingTitles: List<String>,
    ): List<FeedArticleItem> {
        ProcessGuard.requireNonPhoenix("deduplicateEntries")
        return withContext(defaultDispatcher) {
            uniffi.litebox_core.deduplicateEntries(candidates, existingTitles)
        }
    }

    /** Returns surviving zero-based indices from [candidateTitles] after bounded Levenshtein deduplication against [existingTitles] on `Dispatchers.Default`. */
    suspend fun deduplicateTitleIndices(
        candidateTitles: List<String>,
        existingTitles: List<String>,
    ): List<Int> {
        ProcessGuard.requireNonPhoenix("deduplicateTitleIndices")
        if (candidateTitles.isEmpty()) return emptyList()
        return withContext(defaultDispatcher) {
            uniffi.litebox_core.deduplicateTitleIndices(candidateTitles, existingTitles)
                .map { it.toInt() }
        }
    }

    /** Builds hardened [ArchiveExtractOptions] capped at `64` entries and `16 MiB` by default. */
    fun defaultArchiveExtractOptions(
        passphrase: String? = null,
        maxEntries: UInt = DEFAULT_ARCHIVE_MAX_ENTRIES,
        maxUncompressedBytes: ULong = DEFAULT_ARCHIVE_MAX_UNCOMPRESSED_BYTES,
    ): ArchiveExtractOptions {
        ProcessGuard.requireNonPhoenix("defaultArchiveExtractOptions")
        return ArchiveExtractOptions(
            passphrase = passphrase,
            maxEntries = maxEntries,
            maxUncompressedBytes = maxUncompressedBytes,
        )
    }

    /** Creates a `.litebox` ZIP (or `LBENC1\0\0` Argon2id+AES-256-GCM encrypted) archive on `Dispatchers.Default`. */
    @Throws(LiteBoxCoreException::class)
    suspend fun createLiteboxArchive(
        manifestJson: String,
        iconPngBytes: ByteArray? = null,
        passphrase: String? = null,
    ): ByteArray {
        ProcessGuard.requireNonPhoenix("createLiteboxArchive")
        return withContext(defaultDispatcher) {
            uniffi.litebox_core.createLiteboxArchive(manifestJson, iconPngBytes, passphrase)
        }
    }

    /** Validates, optionally decrypts, and extracts a `.litebox` archive enforcing [options] limits on `Dispatchers.Default`. */
    @Throws(LiteBoxCoreException::class)
    suspend fun extractLiteboxArchive(
        archiveBytes: ByteArray,
        options: ArchiveExtractOptions = defaultArchiveExtractOptions(),
    ): ExtractedLiteBoxArchive {
        ProcessGuard.requireNonPhoenix("extractLiteboxArchive")
        return withContext(defaultDispatcher) {
            uniffi.litebox_core.extractLiteboxArchive(archiveBytes, options)
        }
    }

    /** Verifies [data] against optional SHA-256 and/or MD5 hex digests in a single FFI call. */
    fun verifyChecksums(
        data: ByteArray,
        expectedSha256Hex: String?,
        expectedMd5Hex: String?,
    ): Boolean {
        ProcessGuard.requireNonPhoenix("verifyChecksums")
        return uniffi.litebox_core.verifyChecksums(data, expectedSha256Hex, expectedMd5Hex)
    }

    /** Streams a regular file at [filePath] in native code to verify optional SHA-256 and/or MD5 digests without heap-buffering the file. */
    fun verifyFileChecksums(
        filePath: String,
        expectedSha256Hex: String?,
        expectedMd5Hex: String?,
    ): Boolean {
        ProcessGuard.requireNonPhoenix("verifyFileChecksums")
        return uniffi.litebox_core.verifyFileChecksums(filePath, expectedSha256Hex, expectedMd5Hex)
    }

    /** Verifies [data] against [expectedHexLowercase] using constant-time SHA-256 comparison. */
    fun verifySha256(data: ByteArray, expectedHexLowercase: String): Boolean {
        ProcessGuard.requireNonPhoenix("verifySha256")
        return uniffi.litebox_core.verifySha256(data, expectedHexLowercase)
    }

    /** Verifies [data] against [expectedHexLowercase] using constant-time MD5 comparison. */
    fun verifyMd5(data: ByteArray, expectedHexLowercase: String): Boolean {
        ProcessGuard.requireNonPhoenix("verifyMd5")
        return uniffi.litebox_core.verifyMd5(data, expectedHexLowercase)
    }

    /** Generates a unique Lite-App storage key from [startUrl]. */
    fun generateLiteAppKey(startUrl: String): String {
        ProcessGuard.requireNonPhoenix("generateLiteAppKey")
        return uniffi.litebox_core.generateLiteAppKey(startUrl)
    }

    /** Sanitizes [name] into a safe filename capped at 128 Unicode scalar values. */
    fun sanitizeFilename(name: String): String {
        ProcessGuard.requireNonPhoenix("sanitizeFilename")
        return uniffi.litebox_core.sanitizeFilename(name)
    }

    /** Extracts the first `http://` or `https://` URL substring from [text], or `null`. */
    fun extractFirstUrl(text: String): String? {
        ProcessGuard.requireNonPhoenix("extractFirstUrl")
        return uniffi.litebox_core.extractFirstUrl(text)
    }

    /** Normalizes omnibox [input] into a navigable URL or search query URL using [searchTemplate]. */
    fun normalizeUrlOrSearch(
        input: String,
        searchTemplate: String,
        blocker: ContentBlockerEngine? = currentBlockerOrNull(),
    ): String? {
        ProcessGuard.requireNonPhoenix("normalizeUrlOrSearch")
        return uniffi.litebox_core.normalizeUrlOrSearch(input, searchTemplate, blocker)
    }

    /** Returns the 32-character lowercase hexadecimal MD5 digest of [url]. */
    fun urlCacheMd532(url: String): String {
        ProcessGuard.requireNonPhoenix("urlCacheMd532")
        return uniffi.litebox_core.urlCacheMd532(url)
    }

    /** Parses `<link sizes="...">` tokens in [sizesAttr] and returns the largest pixel edge length. */
    fun parseIconSize(sizesAttr: String?): UInt {
        ProcessGuard.requireNonPhoenix("parseIconSize")
        return uniffi.litebox_core.parseIconSize(sizesAttr)
    }

    /** Resolves `User-Agent`, `Sec-CH-UA*`, and adaptive JS sync metadata for [chromeMajorVersion], optional [settingValue], and [desktopMode]. */
    fun resolveUserAgent(
        chromeMajorVersion: String,
        settingValue: String? = null,
        desktopMode: Boolean = false,
    ): UserAgentResolution {
        ProcessGuard.requireNonPhoenix("resolveUserAgent")
        if (chromeMajorVersion.length > 32 || (settingValue != null && settingValue.length > MAX_CACHEABLE_UA_SETTING_LENGTH)) {
            return uniffi.litebox_core.resolveUserAgentWithMode(chromeMajorVersion, settingValue, desktopMode)
        }
        val key = UaResolutionCacheKey(chromeMajorVersion, settingValue, desktopMode)
        uaResolutionCache.get(key)?.let { return it }
        return uniffi.litebox_core.resolveUserAgentWithMode(chromeMajorVersion, settingValue, desktopMode)
            .also { uaResolutionCache.put(key, it) }
    }
}
