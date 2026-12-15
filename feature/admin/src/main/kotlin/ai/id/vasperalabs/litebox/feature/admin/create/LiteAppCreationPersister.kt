package ai.id.vasperalabs.litebox.feature.admin.create

import ai.id.vasperalabs.litebox.core.database.LiteAppRepository
import ai.id.vasperalabs.litebox.core.domain.runCancellableCatching
import ai.id.vasperalabs.litebox.core.model.DEFAULT_LITE_APP_KEY
import ai.id.vasperalabs.litebox.core.model.Endpoint
import ai.id.vasperalabs.litebox.core.model.EndpointRole
import ai.id.vasperalabs.litebox.core.model.LiteApp
import ai.id.vasperalabs.litebox.core.model.LiteAppValidators
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.ui.icons.LiteAppIconStore
import ai.id.vasperalabs.litebox.feature.admin.ShortcutPinGateway
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import kotlin.coroutines.coroutineContext

/**
 * Shared Lite-App creation persistence helper used by both `CreateLiteAppViewModel` and
 * `LiteAppsLibraryViewModel` for collision-free storage-key generation, atomic DB + endpoint +
 * icon persistence with [NonCancellable] rollback, optional shortcut pinning, and URL sanitization.
 */
internal class LiteAppCreationPersister(
    private val liteAppRepository: LiteAppRepository,
    private val shortcutPinGateway: ShortcutPinGateway,
    private val filesDir: File,
    private val generateLiteAppKeyFn: (String) -> String,
    private val ioDispatcher: CoroutineDispatcher,
    private val defaultDispatcher: CoroutineDispatcher,
) {
    suspend fun createAndPersistNewLiteApp(
        existingApps: List<LiteApp>,
        name: String,
        startUrl: String,
        sandboxId: SandboxId,
        themeColorHex: String?,
        searchUrl: String?,
        feedUrls: List<String>,
        iconPngBytes: ByteArray?,
        shouldPinShortcut: Boolean,
    ): LiteApp {
        val key = generateUniqueStorageKey(startUrl)
        val nextDisplayOrder = (existingApps.mapNotNull { it.displayOrder }.maxOrNull() ?: -1L) + 1L
        val defaultSettings = liteAppRepository.getSettings(DEFAULT_LITE_APP_KEY)
        val defaultPermissions = liteAppRepository.getPermissions(DEFAULT_LITE_APP_KEY)

        val newApp = LiteApp(
            key = key,
            name = name,
            startUrl = startUrl,
            sandbox = sandboxId.storageKey,
            themeColorHex = themeColorHex,
            displayOrder = nextDisplayOrder,
            settings = defaultSettings,
            permissions = defaultPermissions,
        )

        persistLiteAppWithRollback(
            liteApp = newApp,
            searchUrl = searchUrl,
            feedUrls = feedUrls,
            iconPngBytes = iconPngBytes,
        )

        if (shouldPinShortcut) {
            requestPinShortcutBestEffort(newApp)
        }
        return newApp
    }

    fun sanitizeOptionalSearchUrl(raw: String?): String? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return AdminUrlValidators.normalizeSearchQueryUrl(trimmed).getOrNull()
    }

    fun sanitizeOptionalFeedUrl(raw: String?): String? {
        val trimmed = raw?.trim()?.takeIf { it.isNotEmpty() } ?: return null
        return AdminUrlValidators.normalizeStartUrl(trimmed)
            .getOrNull()
            ?.takeIf {
                AdminUrlValidators.isAllowedHttpsOrLoopbackUrl(it) &&
                    LiteAppValidators.isNavigableStartUrl(it)
            }
    }

    private suspend fun persistLiteAppWithRollback(
        liteApp: LiteApp,
        searchUrl: String?,
        feedUrls: List<String>,
        iconPngBytes: ByteArray?,
    ) {
        var appInserted = false
        var iconWritten = false
        try {
            liteAppRepository.upsertLiteApp(liteApp)
            appInserted = true

            if (searchUrl != null) {
                liteAppRepository.insertEndpoint(
                    Endpoint(
                        liteAppKey = liteApp.key,
                        role = EndpointRole.SEARCH,
                        url = searchUrl,
                        enabled = true,
                        name = "${liteApp.name} Search",
                        displayOrder = 0L,
                    ),
                )
            }

            feedUrls.forEachIndexed { index, feedUrl ->
                liteAppRepository.insertEndpoint(
                    Endpoint(
                        liteAppKey = liteApp.key,
                        role = EndpointRole.FEED,
                        url = feedUrl,
                        enabled = true,
                        name = if (feedUrls.size == 1) "${liteApp.name} Feed" else "Feed ${index + 1}",
                        displayOrder = index.toLong(),
                    ),
                )
            }

            if (iconPngBytes != null) {
                LiteAppIconStore.writeIconPng(
                    filesDir = filesDir,
                    liteAppKey = liteApp.key,
                    pngBytes = iconPngBytes,
                    ioDispatcher = ioDispatcher,
                ).getOrThrow().let { }
                iconWritten = true
            }
        } catch (t: Throwable) {
            withContext(NonCancellable) {
                if (iconWritten) {
                    runCancellableCatching { LiteAppIconStore.deleteIcon(filesDir, liteApp.key, ioDispatcher) }
                }
                if (appInserted) {
                    runCancellableCatching { liteAppRepository.deleteLiteAppByKey(liteApp.key) }
                }
            }
            throw t
        }
    }

    private suspend fun generateUniqueStorageKey(startUrl: String): String {
        val generated = withContext(defaultDispatcher) {
            generateLiteAppKeyFn(startUrl)
        }
        val base = sanitizeStorageKeyBase(generated)
        if (LiteAppValidators.isValidStorageKey(base) && liteAppRepository.getByKey(base) == null) {
            return base
        }

        var suffixIndex = 2
        while (true) {
            coroutineContext.ensureActive()
            val suffix = "-$suffixIndex"
            val maxPrefixLen = (MAX_STORAGE_KEY_LENGTH - suffix.length).coerceAtLeast(1)
            val prefix = base.take(maxPrefixLen).ifBlank { FALLBACK_KEY_PREFIX.take(maxPrefixLen) }
            val candidate = "$prefix$suffix"
            if (LiteAppValidators.isValidStorageKey(candidate) && liteAppRepository.getByKey(candidate) == null) {
                return candidate
            }
            suffixIndex++
        }
    }

    private fun sanitizeStorageKeyBase(rawKey: String): String {
        var sanitized = rawKey.trim()
            .filterNot { it == '/' || it == '\\' || it == '\u0000' || it.isISOControl() }
            .replace("..", "-")
            .trimStart('.')
        if (sanitized.isBlank() || sanitized.equals(DEFAULT_LITE_APP_KEY, ignoreCase = true)) {
            sanitized = FALLBACK_KEY_PREFIX
        }
        if (sanitized.length > MAX_STORAGE_KEY_LENGTH) {
            sanitized = sanitized.take(MAX_STORAGE_KEY_LENGTH)
        }
        return if (LiteAppValidators.isValidStorageKey(sanitized)) sanitized else FALLBACK_KEY_PREFIX
    }

    private suspend fun requestPinShortcutBestEffort(liteApp: LiteApp) {
        // Best-effort shortcut pin during Create/Install; failures do not roll back the saved Lite-App.
        runCancellableCatching {
            withContext(ioDispatcher) { shortcutPinGateway.requestPinShortcut(liteApp) }
        }.let { }
    }

    private companion object {
        private const val MAX_STORAGE_KEY_LENGTH: Int = 128
        private const val FALLBACK_KEY_PREFIX: String = "liteapp"
    }
}
