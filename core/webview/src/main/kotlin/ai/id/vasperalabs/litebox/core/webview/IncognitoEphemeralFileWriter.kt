package ai.id.vasperalabs.litebox.core.webview

import ai.id.vasperalabs.litebox.core.rustbridge.RustCoreBridge
import ai.id.vasperalabs.litebox.core.webview.bridge.BlobMediaStoreWriter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.FileAlreadyExistsException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption

/**
 * Ephemeral [BlobMediaStoreWriter] and file allocator for `:incognito` and ephemeral container downloads.
 *
 * All files are written strictly inside `cacheDir/<subDirSegments>/` (defaulting to
 * `cacheDir/sandboxes/incognito/downloads/`) without touching Android's shared `MediaStore.Downloads`
 * or `DownloadManager`.
 */
class IncognitoEphemeralFileWriter(
    private val cacheDirProvider: () -> File,
    private val fileUriProvider: (File) -> String,
    private val sanitizeFilename: (String) -> String = RustCoreBridge::sanitizeFilename,
    private val maxBytes: Long = DEFAULT_MAX_EPHEMERAL_DOWNLOAD_BYTES,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val subDirSegments: List<String> = IncognitoDataCleaner.INCOGNITO_DOWNLOADS_SUBDIR_SEGMENTS,
) : BlobMediaStoreWriter {
    private val allocationLock = Any()

    private fun resolveSafeDownloadsDir(): File =
        IncognitoDataCleaner.resolveSafeSubDir(cacheDirProvider(), subDirSegments)

    /** Allocates a collision-free, sanitized target [File] strictly inside the configured ephemeral downloads directory. */
    fun allocateTargetFile(suggestedFilename: String): File = synchronized(allocationLock) {
        val downloadsDir = resolveSafeDownloadsDir()
        if (!downloadsDir.exists() && !downloadsDir.mkdirs()) {
            throw IOException("Failed to create incognito downloads directory: $downloadsDir")
        }
        require(!Files.isSymbolicLink(downloadsDir.toPath()) && downloadsDir.isDirectory) {
            "Incognito downloads path is not a safe directory: $downloadsDir"
        }

        val canonicalDownloads = downloadsDir.canonicalFile
        val canonicalDownloadsPath = canonicalDownloads.toPath()
        val safeBase = sanitizeBasename(suggestedFilename)
        val (stem, ext) = splitStemAndExtension(safeBase)

        for (attempt in 0..MAX_COLLISION_ATTEMPTS) {
            val candidateName = if (attempt == 0) safeBase else "$stem-$attempt$ext"
            val candidate = File(canonicalDownloads, candidateName)
            val partCandidate = File(canonicalDownloads, "$candidateName.part")
            if (
                !Files.exists(candidate.toPath(), LinkOption.NOFOLLOW_LINKS) &&
                !Files.exists(partCandidate.toPath(), LinkOption.NOFOLLOW_LINKS)
            ) {
                val canonicalCandidate = candidate.canonicalFile
                require(
                    !Files.isSymbolicLink(candidate.toPath()) &&
                        canonicalCandidate.parentFile == canonicalDownloads &&
                        canonicalCandidate.toPath().startsWith(canonicalDownloadsPath),
                ) {
                    "Allocated download target escaped incognito downloads directory: $canonicalCandidate"
                }
                try {
                    // Atomically reserve the slot on disk while holding allocationLock to avoid TOCTOU races.
                    Files.createFile(canonicalCandidate.toPath())
                    return@synchronized canonicalCandidate
                } catch (_: FileAlreadyExistsException) {
                    continue
                }
            }
        }
        throw IOException("Too many filename collisions for $safeBase in incognito downloads")
    }

    /** Writes [decoded] atomically via a `.part` temp file and returns its `content://` URI string. */
    override suspend fun writeToDownloads(decoded: DecodedDataUri): Result<String> = withContext(ioDispatcher) {
        if (decoded.bytes.size.toLong() > maxBytes) {
            return@withContext Result.failure(
                IllegalArgumentException("Incognito download exceeds $maxBytes byte limit"),
            )
        }

        var targetFile: File? = null
        var partFile: File? = null
        try {
            val allocated = allocateTargetFile(decoded.suggestedFilename)
            targetFile = allocated
            val tempPart = File(allocated.parentFile, "${allocated.name}.part")
            require(!Files.isSymbolicLink(tempPart.toPath())) {
                "Refusing to write through symbolic link: $tempPart"
            }
            partFile = tempPart

            FileOutputStream(tempPart).use { output ->
                output.write(decoded.bytes)
                output.flush()
            }
            Files.move(
                tempPart.toPath(),
                allocated.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
            Result.success(toContentUriString(allocated))
        } catch (ce: CancellationException) {
            partFile?.let { try {
            Files.deleteIfExists(it.toPath())
        } catch (_: Throwable) {
        } }
            targetFile?.let { try {
            Files.deleteIfExists(it.toPath())
        } catch (_: Throwable) {
        } }
            throw ce
        } catch (t: Throwable) {
            partFile?.let { try {
            Files.deleteIfExists(it.toPath())
        } catch (_: Throwable) {
        } }
            targetFile?.let { try {
            Files.deleteIfExists(it.toPath())
        } catch (_: Throwable) {
        } }
            Result.failure(t)
        }
    }

    /** Validates canonical containment of [file] inside the configured ephemeral downloads dir before invoking [fileUriProvider]. */
    fun toContentUriString(file: File): String {
        val downloadsDir = resolveSafeDownloadsDir()
        val canonicalDownloads = downloadsDir.canonicalFile
        val canonicalDownloadsPath = canonicalDownloads.toPath()
        require(!Files.isSymbolicLink(file.toPath())) {
            "Refusing to map symbolic link to content URI: $file"
        }
        val canonicalFile = file.canonicalFile
        val canonicalFilePath = canonicalFile.toPath()
        require(
            canonicalFilePath != canonicalDownloadsPath &&
                canonicalFilePath.startsWith(canonicalDownloadsPath),
        ) {
            "File escaped incognito downloads directory: $canonicalFile"
        }
        return fileUriProvider(canonicalFile)
    }

    private fun sanitizeBasename(rawFilename: String): String {
        val strippedPath = rawFilename
            .replace(CONTROL_CHAR_REGEX, "")
            .substringAfterLast('/')
            .substringAfterLast('\\')
        val sanitized = sanitizeFilename(strippedPath)
            .replace(CONTROL_CHAR_REGEX, "")
            .replace('/', '_')
            .replace('\\', '_')
            .replace("..", "")
            .trim()
            .trim('.')
            .trim()
        return if (sanitized.isEmpty() || sanitized == "." || sanitized == "..") {
            DEFAULT_FILENAME
        } else {
            sanitized
        }
    }

    private fun splitStemAndExtension(filename: String): Pair<String, String> {
        val dotIndex = filename.lastIndexOf('.')
        return if (dotIndex > 0 && dotIndex < filename.length - 1) {
            filename.substring(0, dotIndex) to filename.substring(dotIndex)
        } else {
            filename to ""
        }
    }

    companion object {
        const val DEFAULT_MAX_EPHEMERAL_DOWNLOAD_BYTES: Long = 100L * 1024L * 1024L
        private const val DEFAULT_FILENAME: String = "download"
        private const val MAX_COLLISION_ATTEMPTS: Int = 1_000
        private val CONTROL_CHAR_REGEX: Regex = Regex("[\\u0000-\\u001F\\u007F-\\u009F]+")
    }
}
