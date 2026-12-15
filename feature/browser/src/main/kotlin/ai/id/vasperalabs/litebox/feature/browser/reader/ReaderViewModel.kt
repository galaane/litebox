package ai.id.vasperalabs.litebox.feature.browser.reader

import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import ai.id.vasperalabs.litebox.core.model.ReaderColorTheme
import ai.id.vasperalabs.litebox.core.network.HttpFetcher
import ai.id.vasperalabs.litebox.core.prefs.PrefsRepository
import ai.id.vasperalabs.litebox.core.rustbridge.RustCoreBridge
import ai.id.vasperalabs.litebox.core.ui.fonts.FontDiskStore
import ai.id.vasperalabs.litebox.core.ui.fonts.InstalledFont
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import uniffi.litebox_core.ExtractedArticle
import uniffi.litebox_core.LiteBoxCoreException
import java.io.File
import kotlin.coroutines.coroutineContext

/** Load lifecycle state for Reader Mode article extraction. */
enum class ReaderLoadStatus {
    LOADING,
    READY,
    INVALID_URL,
    FETCH_OR_EMPTY_ERROR,
    PARSE_ERROR,
}

/** Immutable UI state rendered by [ReaderScreen]. */
@Immutable
data class ReaderUiState(
    val url: String = "",
    val status: ReaderLoadStatus = ReaderLoadStatus.LOADING,
    val article: ExtractedArticle? = null,
    val colorTheme: ReaderColorTheme = ReaderColorTheme.DARK,
    val textZoomPercent: Int = 100,
    val selectedFontPath: String? = null,
    val installedFonts: List<InstalledFont> = emptyList(),
    val showFontPicker: Boolean = false,
    val isDownloadingFonts: Boolean = false,
    val fontDownloadError: String? = null,
    val allowFontDownload: Boolean = false,
    val isIncognito: Boolean = false,
)

/**
 * Coordinates Reader Mode HTML fetching, Rust Readability extraction, font validation, and theme/zoom prefs.
 * Never persists preferences or allows bundled font downloads when [isIncognito] is `true`.
 */
class ReaderViewModel(
    private val prefsRepository: PrefsRepository,
    private val httpFetcher: HttpFetcher,
    private val filesDir: File,
    private val isIncognito: Boolean,
    private val onDownloadBundledFonts: suspend () -> Result<Unit>,
    private val extractArticleFn: suspend (html: String, baseUrl: String) -> ExtractedArticle = RustCoreBridge::extractArticle,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
    private val resolveUserAgentFn: suspend (url: String) -> String? = { null },
) : ViewModel() {
    private val _state = MutableStateFlow(
        ReaderUiState(
            isIncognito = isIncognito,
            allowFontDownload = !isIncognito,
        ),
    )

    /** Observable Reader Mode UI state. */
    val state: StateFlow<ReaderUiState> = _state.asStateFlow()

    private var fetchJob: Job? = null
    private var fontSelectJob: Job? = null
    private var fontSelectionToken: Long = 0L
    private val fontPersistMutex = Mutex()
    private var prefsLoaded: Boolean = false

    override fun onCleared() {
        super.onCleared()
        fetchJob?.cancel()
        fetchJob = null
        fontSelectJob?.cancel()
        fontSelectJob = null
    }

    /**
     * Opens [url] in Reader Mode, using [preExtractedArticle] immediately when it matches [url] and is non-empty,
     * otherwise fetching up to `5_000_000` chars and extracting via Rust Readability.
     */
    fun openArticle(url: String, preExtractedArticle: ExtractedArticle?) {
        val trimmedUrl = url.trim()
        fetchJob?.cancel()
        _state.update {
            it.copy(
                url = trimmedUrl,
                status = ReaderLoadStatus.LOADING,
                article = null,
                isIncognito = isIncognito,
                allowFontDownload = !isIncognito,
            )
        }

        fetchJob = viewModelScope.launch {
            loadPreferencesAndFonts()
            coroutineContext.ensureActive()

            if (
                preExtractedArticle != null &&
                preExtractedArticle.url == trimmedUrl &&
                preExtractedArticle.wordCount > 0u &&
                preExtractedArticle.blocks.isNotEmpty()
            ) {
                _state.update {
                    it.copy(
                        url = trimmedUrl,
                        status = ReaderLoadStatus.READY,
                        article = preExtractedArticle,
                    )
                }
                return@launch
            }

            val parsedUrl = trimmedUrl.toHttpUrlOrNull()
            if (parsedUrl == null || parsedUrl.host.isBlank()) {
                _state.update { it.copy(status = ReaderLoadStatus.INVALID_URL, article = null) }
                return@launch
            }

            val resolvedUserAgent = try {
                resolveUserAgentFn(trimmedUrl)
                    ?.replace(HEADER_CONTROL_CHAR_REGEX, " ")
                    ?.trim()
                    ?.takeIf { it.isNotEmpty() }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                null
            }
            coroutineContext.ensureActive()

            val fetchOutcome = try {
                httpFetcher.fetchBytes(
                    url = trimmedUrl,
                    userAgent = resolvedUserAgent,
                    maxBytes = MAX_HTML_BYTES,
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Result.failure(t)
            }
            coroutineContext.ensureActive()

            val fetchResult = fetchOutcome.getOrNull()
            if (fetchResult == null || fetchResult.statusCode !in 200..299 || fetchResult.bodyBytes.isEmpty()) {
                _state.update { it.copy(status = ReaderLoadStatus.FETCH_OR_EMPTY_ERROR, article = null) }
                return@launch
            }

            val html = withContext(defaultDispatcher) {
                fetchResult.bodyBytes.toString(Charsets.UTF_8)
            }
            if (html.isBlank() || html.length > MAX_HTML_CHARS) {
                _state.update { it.copy(status = ReaderLoadStatus.FETCH_OR_EMPTY_ERROR, article = null) }
                return@launch
            }

            val baseUrl = fetchResult.finalUrl.trim().ifBlank { trimmedUrl }
            val extracted = try {
                withContext(defaultDispatcher) {
                    extractArticleFn(html, baseUrl)
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: LiteBoxCoreException.InvalidUrl) {
                _state.update { it.copy(status = ReaderLoadStatus.INVALID_URL, article = null) }
                return@launch
            } catch (_: Throwable) {
                _state.update { it.copy(status = ReaderLoadStatus.PARSE_ERROR, article = null) }
                return@launch
            }
            coroutineContext.ensureActive()

            if (extracted.wordCount == 0u || extracted.blocks.isEmpty()) {
                _state.update { it.copy(status = ReaderLoadStatus.PARSE_ERROR, article = null) }
                return@launch
            }

            _state.update {
                it.copy(
                    url = extracted.url.ifBlank { baseUrl },
                    status = ReaderLoadStatus.READY,
                    article = extracted,
                )
            }
        }
    }

    /** Selects [theme] for Reader Mode, persisting to `PrefsRepository` only outside Incognito. */
    fun selectTheme(theme: ReaderColorTheme) {
        _state.update { it.copy(colorTheme = theme) }
        if (!isIncognito) {
            viewModelScope.launch {
                prefsRepository.setReaderColor(theme)
            }
        }
    }

    /** Adjusts Reader text zoom by [deltaPercent] clamped to `50..250%`, persisting outside Incognito. */
    fun stepTextZoom(deltaPercent: Int) {
        val updated = (_state.value.textZoomPercent + deltaPercent)
            .coerceIn(MIN_TEXT_ZOOM_PERCENT, MAX_TEXT_ZOOM_PERCENT)
        if (updated == _state.value.textZoomPercent) return
        _state.update { it.copy(textZoomPercent = updated) }
        if (!isIncognito) {
            viewModelScope.launch {
                prefsRepository.setReaderTextZoomPercent(updated.toLong())
            }
        }
    }

    /** Opens the custom font picker sheet and refreshes installed fonts from `<filesDir>/fonts/`. */
    fun openFontPicker() {
        _state.update { it.copy(showFontPicker = true, fontDownloadError = null) }
        viewModelScope.launch {
            val fonts = FontDiskStore.listInstalledFonts(filesDir, ioDispatcher)
            _state.update { it.copy(installedFonts = fonts) }
        }
    }

    /** Dismisses the custom font picker sheet. */
    fun dismissFontPicker() {
        _state.update { it.copy(showFontPicker = false, fontDownloadError = null) }
    }

    /** Selects a validated font at [canonicalPath] (or `null` for System Default), persisting outside Incognito. */
    fun selectFont(canonicalPath: String?) {
        val token = ++fontSelectionToken
        fontSelectJob?.cancel()
        if (canonicalPath == null) {
            _state.update { it.copy(selectedFontPath = null, showFontPicker = false) }
            if (isIncognito) {
                fontSelectJob = null
                return
            }
            fontSelectJob = viewModelScope.launch {
                coroutineContext.ensureActive()
                if (fontSelectionToken != token) return@launch
                fontPersistMutex.withLock {
                    coroutineContext.ensureActive()
                    if (fontSelectionToken != token) return@withLock
                    prefsRepository.setReaderFontFile(null)
                }
            }
            return
        }
        fontSelectJob = viewModelScope.launch {
            val validFile = FontDiskStore.resolveValidFontFileOrNull(filesDir, canonicalPath, ioDispatcher)
            coroutineContext.ensureActive()
            if (fontSelectionToken != token) return@launch
            val resolvedPath = validFile?.path
            _state.update {
                it.copy(
                    selectedFontPath = resolvedPath,
                    showFontPicker = false,
                )
            }
            if (!isIncognito) {
                fontPersistMutex.withLock {
                    coroutineContext.ensureActive()
                    if (fontSelectionToken != token) return@withLock
                    prefsRepository.setReaderFontFile(resolvedPath)
                }
            }
        }
    }

    /** Downloads bundled Reader fonts on non-Incognito sessions and refreshes installed fonts. */
    fun downloadBundledFonts() {
        if (isIncognito || _state.value.isDownloadingFonts) return
        _state.update { it.copy(isDownloadingFonts = true, fontDownloadError = null) }
        viewModelScope.launch {
            val result = try {
                onDownloadBundledFonts()
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Result.failure(t)
            }
            val fonts = FontDiskStore.listInstalledFonts(filesDir, ioDispatcher)
            _state.update {
                it.copy(
                    installedFonts = fonts,
                    isDownloadingFonts = false,
                    fontDownloadError = result.exceptionOrNull()?.message
                        ?: if (result.isFailure) DEFAULT_FONT_DOWNLOAD_ERROR else null,
                )
            }
        }
    }

    private suspend fun loadPreferencesAndFonts() {
        val fonts = FontDiskStore.listInstalledFonts(filesDir, ioDispatcher)
        if (!prefsLoaded) {
            val colorTheme = prefsRepository.getReaderColor()
            val zoomPercent = prefsRepository.getReaderTextZoomPercent()
                .toInt()
                .coerceIn(MIN_TEXT_ZOOM_PERCENT, MAX_TEXT_ZOOM_PERCENT)
            val storedFontPath = prefsRepository.getReaderFontFile()
            val validFontFile = FontDiskStore.resolveValidFontFileOrNull(filesDir, storedFontPath, ioDispatcher)
            if (storedFontPath != null && validFontFile == null && !isIncognito) {
                prefsRepository.setReaderFontFile(null)
            }
            prefsLoaded = true
            _state.update {
                it.copy(
                    colorTheme = colorTheme,
                    textZoomPercent = zoomPercent,
                    selectedFontPath = validFontFile?.path,
                    installedFonts = fonts,
                )
            }
        } else {
            val currentFont = _state.value.selectedFontPath
            val validatedCurrent = if (currentFont != null) {
                FontDiskStore.resolveValidFontFileOrNull(filesDir, currentFont, ioDispatcher)?.path
            } else {
                null
            }
            if (currentFont != null && validatedCurrent == null && !isIncognito) {
                prefsRepository.setReaderFontFile(null)
            }
            _state.update {
                it.copy(
                    selectedFontPath = validatedCurrent,
                    installedFonts = fonts,
                )
            }
        }
    }

    companion object {
        /** Upper bound on fetched Reader HTML characters (`5_000_000`). */
        const val MAX_HTML_CHARS: Int = 5_000_000

        /** Upper bound on fetched Reader HTML payload bytes (`5_000_000`). */
        const val MAX_HTML_BYTES: Long = 5_000_000L

        /** Minimum Reader text zoom percentage (`50%`). */
        const val MIN_TEXT_ZOOM_PERCENT: Int = 50

        /** Maximum Reader text zoom percentage (`250%`). */
        const val MAX_TEXT_ZOOM_PERCENT: Int = 250

        /** Increment per zoom step (`10%`). */
        const val TEXT_ZOOM_STEP_PERCENT: Int = 10

        private const val DEFAULT_FONT_DOWNLOAD_ERROR: String = "Unable to download bundled fonts."
        private val HEADER_CONTROL_CHAR_REGEX = Regex("[\\u0000-\\u001F\\u007F-\\u009F]+")
    }
}
