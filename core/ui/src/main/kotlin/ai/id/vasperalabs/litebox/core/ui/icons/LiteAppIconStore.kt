package ai.id.vasperalabs.litebox.core.ui.icons

import androidx.compose.runtime.Immutable
import ai.id.vasperalabs.litebox.core.model.LiteAppValidators
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** Safe canonical path resolution and atomic PNG persistence for per-Lite-App icons under `<filesDir>/icons/`. */
object LiteAppIconStore {
    private const val ICONS_DIRECTORY_NAME: String = "icons"
    const val MAX_ICON_BYTES: Long = 4L * 1024L * 1024L

    private val PNG_MAGIC_HEADER: ByteArray = byteArrayOf(
        0x89.toByte(),
        0x50,
        0x4E,
        0x47,
        0x0D,
        0x0A,
        0x1A,
        0x0A,
    )

    /** Snapshot metadata for a persisted Lite-App PNG icon file. */
    @Immutable
    data class IconFileInfo(
        val file: File,
        val lastModifiedMs: Long,
    )

    /** Resolves `<filesDir>/icons/<liteAppKey>.png` or returns `null` if [liteAppKey] fails validation or escapes `icons/`. */
    fun resolveIconFile(filesDir: File, liteAppKey: String): File? {
        if (!LiteAppValidators.isValidStorageKey(liteAppKey)) return null
        return try {
            val canonicalIconsDir = File(filesDir, ICONS_DIRECTORY_NAME).canonicalFile
            val candidate = File(canonicalIconsDir, "$liteAppKey.png").canonicalFile
            if (candidate.parentFile != canonicalIconsDir) null else candidate
        } catch (_: IOException) {
            null
        }
    }

    /** Returns the resolved icon [File] only if it exists as a regular non-empty file. */
    fun existingIconFileOrNull(filesDir: File, liteAppKey: String): File? {
        val file = resolveIconFile(filesDir, liteAppKey) ?: return null
        return file.takeIf { it.isFile && it.length() > 0L }
    }

    /** Resolves the persisted icon file and reads its modification timestamp on [ioDispatcher]. */
    suspend fun existingIconInfoOrNull(
        filesDir: File,
        liteAppKey: String,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    ): IconFileInfo? = withContext(ioDispatcher) {
        val file = existingIconFileOrNull(filesDir, liteAppKey) ?: return@withContext null
        IconFileInfo(file = file, lastModifiedMs = file.lastModified())
    }

    /**
     * Validates PNG magic bytes and size bounds (`1..MAX_ICON_BYTES`), then writes [pngBytes] atomically
     * via a sibling `.tmp` file inside `<filesDir>/icons/`.
     */
    suspend fun writeIconPng(
        filesDir: File,
        liteAppKey: String,
        pngBytes: ByteArray,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    ): Result<IconFileInfo> = withContext(ioDispatcher) {
        try {
            val targetFile = resolveIconFile(filesDir, liteAppKey)
                ?: return@withContext Result.failure(IllegalArgumentException("Invalid Lite-App storage key"))
            if (pngBytes.isEmpty() || pngBytes.size.toLong() > MAX_ICON_BYTES) {
                return@withContext Result.failure(
                    IllegalArgumentException("Icon payload size ${pngBytes.size} is outside 1..$MAX_ICON_BYTES bytes"),
                )
            }
            if (!hasPngMagicHeader(pngBytes)) {
                return@withContext Result.failure(IllegalArgumentException("Payload does not have a valid PNG header"))
            }

            val iconsDir = targetFile.parentFile
                ?: return@withContext Result.failure(IOException("Missing icons parent directory"))
            if (!iconsDir.exists() && !iconsDir.mkdirs() && !iconsDir.isDirectory) {
                return@withContext Result.failure(IOException("Failed to create icons directory: ${iconsDir.path}"))
            }

            val priorModifiedMs = if (targetFile.isFile) targetFile.lastModified() else 0L
            val tempFile = Files.createTempFile(iconsDir.toPath(), "$liteAppKey-", ".tmp").toFile()
            try {
                FileOutputStream(tempFile).use { stream ->
                    stream.write(pngBytes)
                    stream.flush()
                }
                try {
                    Files.move(
                        tempFile.toPath(),
                        targetFile.toPath(),
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(
                        tempFile.toPath(),
                        targetFile.toPath(),
                        StandardCopyOption.REPLACE_EXISTING,
                    )
                }
                var modifiedMs = targetFile.lastModified()
                if (priorModifiedMs > 0L && modifiedMs in 1L..priorModifiedMs) {
                    targetFile.setLastModified(priorModifiedMs + 1L)
                    modifiedMs = targetFile.lastModified()
                }
                val effectiveModifiedMs = modifiedMs.takeIf { it > 0L } ?: System.currentTimeMillis()
                Result.success(IconFileInfo(file = targetFile, lastModifiedMs = effectiveModifiedMs))
            } finally {
                if (tempFile.exists()) {
                    tempFile.delete()
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }

    /** Deletes the persisted icon PNG for [liteAppKey], returning `true` if deleted or `false` if absent. */
    suspend fun deleteIcon(
        filesDir: File,
        liteAppKey: String,
        ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    ): Result<Boolean> = withContext(ioDispatcher) {
        try {
            val targetFile = resolveIconFile(filesDir, liteAppKey)
                ?: return@withContext Result.failure(IllegalArgumentException("Invalid Lite-App storage key"))
            Result.success(Files.deleteIfExists(targetFile.toPath()))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }

    private fun hasPngMagicHeader(bytes: ByteArray): Boolean {
        if (bytes.size < PNG_MAGIC_HEADER.size) return false
        for (index in PNG_MAGIC_HEADER.indices) {
            if (bytes[index] != PNG_MAGIC_HEADER[index]) return false
        }
        return true
    }
}
