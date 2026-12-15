package ai.id.vasperalabs.litebox.core.webview

import ai.id.vasperalabs.litebox.core.rustbridge.RustCoreBridge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import uniffi.litebox_core.ExtractedArticle
import uniffi.litebox_core.PageMetadata
import uniffi.litebox_core.PageSourceBundle
import uniffi.litebox_core.WebManifestResult
import java.util.Locale
import java.util.concurrent.atomic.AtomicLong

/** Extracts page metadata, optional Web App Manifest, and Reader article off the Main thread via Rust FFI. */
class PageSourceProcessor(
    private val metadataFetcher: PageMetadataFetcher? = null,
    private val extractMetadataFn: (suspend (html: String, baseUrl: String) -> PageMetadata)? = null,
    private val parseManifestFn: suspend (manifestJson: String, manifestUrl: String) -> WebManifestResult = RustCoreBridge::parseWebManifest,
    private val extractArticleFn: (suspend (html: String, baseUrl: String) -> ExtractedArticle)? = null,
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val mainDispatcher: CoroutineDispatcher = Dispatchers.Main.immediate,
    private val extractPageBundleFn: suspend (
        html: String,
        baseUrl: String,
        extractReaderArticle: Boolean,
    ) -> PageSourceBundle = RustCoreBridge::extractPageSourceBundle,
) {
    private val jobLock = Any()
    private val generationCounter = AtomicLong(0L)
    private var activeJob: Job? = null

    /** Cancels any pending extraction job so stale page results cannot be delivered. */
    fun cancelPending() {
        synchronized(jobLock) {
            generationCounter.incrementAndGet()
            activeJob?.cancel()
            activeJob = null
        }
    }

    /** Returns `true` when [url] is an HTTP(S) document URL eligible for Readability extraction. */
    fun isReaderEligibleUrl(url: String): Boolean {
        val httpUrl = url.trim().toHttpUrlOrNull() ?: return false
        val lastSegment = httpUrl.pathSegments.lastOrNull()?.lowercase(Locale.US).orEmpty()
        val dotIndex = lastSegment.lastIndexOf('.')
        if (dotIndex < 0 || dotIndex == lastSegment.lastIndex) {
            return true
        }
        val extension = lastSegment.substring(dotIndex + 1)
        return extension !in NON_READER_EXTENSIONS
    }

    /**
     * Validates [url] and [html], cancels any prior extraction, and extracts metadata, optional manifest,
     * and optional Reader article asynchronously before invoking [onResult] on [mainDispatcher].
     */
    fun processAsync(
        scope: CoroutineScope,
        url: String,
        html: String,
        shouldFetchFaviconsAggressively: Boolean,
        onResult: (WebViewPageMetadataEvent) -> Unit,
    ): Job {
        val trimmedUrl = url.trim()
        val parsedUrl = trimmedUrl.toHttpUrlOrNull()
        val isValidPayload = parsedUrl != null && html.length <= MAX_HTML_CHARS && html.isNotBlank()

        lateinit var newJob: Job
        var generation = 0L

        synchronized(jobLock) {
            generation = generationCounter.incrementAndGet()
            activeJob?.cancel()
            if (!isValidPayload) {
                activeJob = null
                return Job(parent = scope.coroutineContext[Job]).apply { complete() }
            }
            newJob = scope.launch(defaultDispatcher, start = CoroutineStart.LAZY) {
                val readerEligible = isReaderEligibleUrl(trimmedUrl)
                val (metadata, article) = if (extractMetadataFn == null && extractArticleFn == null) {
                    val bundle = try {
                        extractPageBundleFn(html, trimmedUrl, readerEligible)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        return@launch
                    }
                    bundle.metadata to bundle.article?.takeIf { it.wordCount > 0u && it.blocks.isNotEmpty() }
                } else {
                    val resolveMetadata = extractMetadataFn ?: RustCoreBridge::extractPageMetadata
                    val meta = try {
                        resolveMetadata(html, trimmedUrl)
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (_: Throwable) {
                        return@launch
                    }
                    coroutineContext.ensureActive()
                    val art = if (readerEligible) {
                        extractReaderArticle(html, trimmedUrl)
                    } else {
                        null
                    }
                    meta to art
                }
                coroutineContext.ensureActive()

                val manifest = if (shouldFetchFaviconsAggressively) {
                    fetchAndParseManifest(metadata.manifestUrl)
                } else {
                    null
                }
                coroutineContext.ensureActive()

                withContext(mainDispatcher) {
                    ensureActive()
                    if (generationCounter.get() == generation) {
                        onResult(
                            WebViewPageMetadataEvent(
                                pageUrl = trimmedUrl,
                                metadata = metadata,
                                manifest = manifest,
                                article = article,
                            ),
                        )
                    }
                }
            }
            activeJob = newJob
            newJob.invokeOnCompletion {
                synchronized(jobLock) {
                    if (activeJob === newJob) {
                        activeJob = null
                    }
                }
            }
        }

        newJob.start()
        return newJob
    }

    private suspend fun fetchAndParseManifest(rawManifestUrl: String?): WebManifestResult? {
        val fetcher = metadataFetcher ?: return null
        val manifestUrl = rawManifestUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        if (manifestUrl.toHttpUrlOrNull() == null) {
            return null
        }
        val jsonPayload = try {
            fetcher.fetchManifestJson(manifestUrl, MANIFEST_MAX_BYTES).getOrNull()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        } ?: return null
        if (jsonPayload.isBlank()) {
            return null
        }
        return try {
            parseManifestFn(jsonPayload, manifestUrl)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        }
    }

    private suspend fun extractReaderArticle(html: String, baseUrl: String): ExtractedArticle? {
        val resolveArticle = extractArticleFn ?: RustCoreBridge::extractArticle
        val candidate = try {
            resolveArticle(html, baseUrl)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            null
        } ?: return null
        return candidate.takeIf { it.wordCount > 0u && it.blocks.isNotEmpty() }
    }

    companion object {
        /** Upper bound on outerHTML payload size accepted from Chromium (`5_000_000` chars). */
        const val MAX_HTML_CHARS: Int = 5_000_000

        /** Upper bound on fetched Web App Manifest payload size (`1 MiB`). */
        const val MANIFEST_MAX_BYTES: Long = 1_048_576L

        private val NON_READER_EXTENSIONS: Set<String> = setOf(
            // Images & graphics
            "ai", "arw", "avif", "bmp", "cr2", "dib", "eps", "gif", "heic", "heif", "ico",
            "ind", "j2k", "jfi", "jfif", "jif", "jp2", "jpe", "jpeg", "jpf", "jpg", "jxl",
            "k25", "nef", "orf", "pbm", "pcx", "pgm", "png", "pnm", "ppm", "psd", "raw",
            "svg", "svgz", "tga", "tif", "tiff", "webp", "xbm", "xpm",
            // Video
            "3g2", "3gp", "avi", "flv", "m4v", "mkv", "mov", "mp4", "mpeg", "mpg", "ogv",
            "ts", "webm", "wmv",
            // Audio
            "aac", "aiff", "alac", "flac", "m4a", "mid", "midi", "mp3", "oga", "ogg",
            "opus", "wav", "weba", "wma",
            // Archives & binaries
            "7z", "apk", "bin", "bz2", "cab", "deb", "dmg", "exe", "gz", "iso", "jar",
            "litebox", "msi", "rar", "rpm", "tar", "tgz", "wasm", "xz", "zip", "zst",
            // Non-article documents, fonts & web assets
            "atom", "css", "csv", "doc", "docx", "eot", "epub", "js", "json", "map",
            "mjs", "odp", "ods", "odt", "otf", "pdf", "ppt", "pptx", "rss", "rtf",
            "ttf", "woff", "woff2", "xls", "xlsx", "xml",
        )
    }
}
