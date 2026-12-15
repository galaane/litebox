package ai.id.vasperalabs.litebox.core.domain.userscripts

import ai.id.vasperalabs.litebox.core.rustbridge.RustCoreBridge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.withContext
import uniffi.litebox_core.UserScriptRecord
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.StandardCopyOption
import java.nio.file.attribute.BasicFileAttributes
import java.util.concurrent.ConcurrentHashMap

/** Parsed UserScript paired with its canonical single-segment `.user.js` filename under `filesDir/userscripts/`. */
data class StoredUserScript(
    val fileName: String,
    val record: UserScriptRecord,
)

/**
 * Hardened disk store for `.user.js` scripts under `<filesDir>/userscripts/`.
 *
 * Enforces canonical path containment, `<= 1 MiB` byte size limits, Rust header/compatibility validation
 * (no `@require`, `@grant none` only), atomic temp-file writes, and bounded collision suffixing.
 */
class UserScriptDiskStore(
    private val filesDir: File,
    private val parseUserscriptFn: suspend (String, String?) -> UserScriptRecord = RustCoreBridge::parseUserscript,
    private val sanitizeFilenameFn: (String) -> String = RustCoreBridge::sanitizeFilename,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private data class CachedParsedScript(
        val fileKey: Any?,
        val lastModifiedNanos: Long,
        val sizeBytes: Long,
        val stored: StoredUserScript,
    )

    private val parsedCache = ConcurrentHashMap<String, CachedParsedScript>()

    private val _mutationRevision = MutableStateFlow(0L)

    /** Monotonic revision counter bumped after each successful disk save, overwrite, or delete. */
    val mutationRevision: StateFlow<Long> = _mutationRevision.asStateFlow()

    private val userscriptsDir: File
        get() = File(filesDir, USERSCRIPTS_DIR_NAME)

    /**
     * Resolves a single-segment `*.user.js` filename inside `<filesDir>/userscripts/`, returning `null`
     * for blank names, overlength names, dotfiles, path separators, traversal tokens, or non-`.user.js` names.
     */
    fun resolveScriptFile(fileName: String): File? {
        val trimmed = fileName.trim()
        if (!isValidScriptFileName(trimmed)) return null

        return try {
            val canonicalDir = userscriptsDir.canonicalFile
            val candidate = File(canonicalDir, trimmed).canonicalFile
            if (candidate.parentFile == canonicalDir) candidate else null
        } catch (_: IOException) {
            null
        }
    }

    /** Lists all valid `*.user.js` scripts on disk, skipping corrupt or oversized entries cleanly. */
    suspend fun listScripts(): List<StoredUserScript> = withContext(ioDispatcher) {
        val dir = userscriptsDir
        if (!dir.isDirectory) {
            parsedCache.clear()
            return@withContext emptyList()
        }

        val files = dir.listFiles().orEmpty()
        val scripts = ArrayList<StoredUserScript>(files.size)
        val seenNames = HashSet<String>(files.size)
        for (file in files) {
            val validatedFile = resolveScriptFile(file.name) ?: continue
            val attrs = try {
                Files.readAttributes(
                    validatedFile.toPath(),
                    BasicFileAttributes::class.java,
                    LinkOption.NOFOLLOW_LINKS,
                )
            } catch (_: Exception) {
                continue
            }
            if (!attrs.isRegularFile || attrs.isSymbolicLink) continue
            val sizeBytes = attrs.size()
            if (sizeBytes !in 1L..MAX_USERSCRIPT_BYTES) continue

            val fileKey = attrs.fileKey()
            val lastModifiedNanos = attrs.lastModifiedTime().to(java.util.concurrent.TimeUnit.NANOSECONDS)
            val fileName = validatedFile.name
            seenNames.add(fileName)

            val cached = parsedCache[fileName]
            if (cached != null &&
                cached.sizeBytes == sizeBytes &&
                cached.lastModifiedNanos == lastModifiedNanos &&
                cached.fileKey == fileKey
            ) {
                scripts += cached.stored
                continue
            }

            val rawSource = try {
                validatedFile.readText(Charsets.UTF_8)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                continue
            }

            val parsed = try {
                parseUserscriptFn(rawSource, fileName)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Exception) {
                continue
            }

            val stored = StoredUserScript(
                fileName = fileName,
                record = parsed.copy(fileName = fileName),
            )
            parsedCache[fileName] = CachedParsedScript(
                fileKey = fileKey,
                lastModifiedNanos = lastModifiedNanos,
                sizeBytes = sizeBytes,
                stored = stored,
            )
            scripts += stored
        }

        val keysToRemove = parsedCache.keys.filter { it !in seenNames }
        for (staleKey in keysToRemove) {
            parsedCache.remove(staleKey)
        }

        scripts.sortedWith(
            compareBy<StoredUserScript, String>(String.CASE_INSENSITIVE_ORDER) { it.record.displayName }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.fileName },
        )
    }

    /** Reads the raw UTF-8 source of [fileName] after canonical containment and size validation. */
    suspend fun readRawSource(fileName: String): Result<String> = withContext(ioDispatcher) {
        val file = resolveScriptFile(fileName)
            ?: return@withContext Result.failure(IllegalArgumentException("Invalid UserScript filename: $fileName"))
        if (!file.isFile) {
            return@withContext Result.failure(FileNotFoundException("UserScript not found: $fileName"))
        }
        if (file.length() > MAX_USERSCRIPT_BYTES) {
            return@withContext Result.failure(IllegalArgumentException("UserScript exceeds $MAX_USERSCRIPT_BYTES bytes"))
        }

        try {
            Result.success(file.readText(Charsets.UTF_8))
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    /**
     * Validates, parses, checks compatibility, and atomically writes [rawSource] as a `.user.js` file.
     * When [overwriteExisting] is `false`, resolves naming collisions using `-1`, `-2`, ... within [MAX_FILENAME_LENGTH].
     * When [preferSuggestedFileName] is `true`, derives the stem from [suggestedFileName] before `@name`.
     */
    suspend fun saveScript(
        rawSource: String,
        suggestedFileName: String? = null,
        overwriteExisting: Boolean = false,
        preferSuggestedFileName: Boolean = false,
    ): Result<StoredUserScript> = withContext(ioDispatcher) {
        val (payloadBytes, parsed) = validateAndParseSource(
            rawSource = rawSource,
            fileNameHint = suggestedFileName,
        ).getOrElse { return@withContext Result.failure(it) }

        val stem = buildSanitizedStem(
            displayName = parsed.displayName,
            suggestedFileName = suggestedFileName,
            preferSuggestedFileName = preferSuggestedFileName,
        )
        val targetFile = resolveTargetFile(stem = stem, overwriteExisting = overwriteExisting)
            ?: return@withContext Result.failure(IOException("Unable to allocate unique UserScript filename"))

        writeAtomically(
            dir = userscriptsDir,
            targetFile = targetFile,
            payloadBytes = payloadBytes,
            parsed = parsed,
        )
    }

    /**
     * Validates, parses, checks compatibility, and atomically overwrites the exact [fileName] on disk
     * without re-deriving its filename if `@name` changed inside [rawSource].
     */
    suspend fun overwriteScript(
        fileName: String,
        rawSource: String,
    ): Result<StoredUserScript> = withContext(ioDispatcher) {
        val targetFile = resolveScriptFile(fileName)
            ?: return@withContext Result.failure(IllegalArgumentException("Invalid UserScript filename: $fileName"))

        val (payloadBytes, parsed) = validateAndParseSource(
            rawSource = rawSource,
            fileNameHint = targetFile.name,
        ).getOrElse { return@withContext Result.failure(it) }

        writeAtomically(
            dir = userscriptsDir,
            targetFile = targetFile,
            payloadBytes = payloadBytes,
            parsed = parsed,
        )
    }

    /** Deletes the validated `.user.js` file identified by [fileName]; returns `false` when already absent. */
    suspend fun deleteScript(fileName: String): Result<Boolean> = withContext(ioDispatcher) {
        val file = resolveScriptFile(fileName)
            ?: return@withContext Result.failure(IllegalArgumentException("Invalid UserScript filename: $fileName"))
        if (file.exists() && !file.isFile) {
            return@withContext Result.failure(IllegalStateException("Target is not a regular file: $fileName"))
        }

        try {
            val deleted = Files.deleteIfExists(file.toPath())
            parsedCache.remove(file.name)
            if (deleted) {
                _mutationRevision.update { it + 1L }
            }
            Result.success(deleted)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private suspend fun validateAndParseSource(
        rawSource: String,
        fileNameHint: String?,
    ): Result<Pair<ByteArray, UserScriptRecord>> {
        if (rawSource.isBlank()) {
            return Result.failure(IllegalArgumentException("UserScript source cannot be blank"))
        }
        val payloadBytes = rawSource.toByteArray(Charsets.UTF_8)
        if (payloadBytes.size.toLong() > MAX_USERSCRIPT_BYTES) {
            return Result.failure(
                IllegalArgumentException("UserScript exceeds $MAX_USERSCRIPT_BYTES bytes"),
            )
        }

        val parsed = try {
            parseUserscriptFn(rawSource, fileNameHint)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            return Result.failure(e)
        }

        if (!parsed.isCompatible) {
            return Result.failure(
                IllegalArgumentException("Incompatible UserScript: @require and non-'none' @grant are disallowed"),
            )
        }
        return Result.success(payloadBytes to parsed)
    }

    private fun writeAtomically(
        dir: File,
        targetFile: File,
        payloadBytes: ByteArray,
        parsed: UserScriptRecord,
    ): Result<StoredUserScript> {
        if (!dir.isDirectory && !dir.mkdirs()) {
            return Result.failure(IOException("Unable to create userscripts directory"))
        }
        if (targetFile.exists() && !targetFile.isFile) {
            return Result.failure(IllegalStateException("Target is not a regular file: ${targetFile.name}"))
        }

        val tempFile = try {
            File.createTempFile(TEMP_PREFIX, TEMP_SUFFIX, dir)
        } catch (e: Exception) {
            return Result.failure(e)
        }

        return try {
            tempFile.writeBytes(payloadBytes)
            moveReplacing(tempFile, targetFile)
            val finalName = targetFile.name
            val stored = StoredUserScript(
                fileName = finalName,
                record = parsed.copy(fileName = finalName),
            )
            parsedCache.remove(finalName)
            try {
                val attrs = Files.readAttributes(
                    targetFile.toPath(),
                    BasicFileAttributes::class.java,
                    LinkOption.NOFOLLOW_LINKS,
                )
                parsedCache[finalName] = CachedParsedScript(
                    fileKey = attrs.fileKey(),
                    lastModifiedNanos = attrs.lastModifiedTime().to(java.util.concurrent.TimeUnit.NANOSECONDS),
                    sizeBytes = attrs.size(),
                    stored = stored,
                )
            } catch (_: Throwable) {
            }
            _mutationRevision.update { it + 1L }
            Result.success(stored)
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: Exception) {
            Result.failure(e)
        } finally {
            if (tempFile.exists()) {
                try {
                    tempFile.delete()
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun buildSanitizedStem(
        displayName: String,
        suggestedFileName: String?,
        preferSuggestedFileName: Boolean,
    ): String {
        val primary = if (preferSuggestedFileName) {
            suggestedFileName?.trim().orEmpty()
        } else {
            displayName.trim()
        }
        val secondary = if (preferSuggestedFileName) {
            displayName.trim()
        } else {
            suggestedFileName?.trim().orEmpty()
        }
        val rawCandidate = primary
            .ifEmpty { secondary }
            .ifEmpty { DEFAULT_SCRIPT_STEM }
        val withoutExt = if (rawCandidate.endsWith(SCRIPT_SUFFIX, ignoreCase = true)) {
            rawCandidate.dropLast(SCRIPT_SUFFIX.length)
        } else {
            rawCandidate
        }
        val sanitized = sanitizeFilenameFn(withoutExt)
            .replace('/', ' ')
            .replace('\\', ' ')
            .replace('\u0000', ' ')
            .filterNot { Character.isISOControl(it) }
            .replace(CONSECUTIVE_DOTS_REGEX, ".")
            .trim()
            .trim('.')
            .trim()
        return sanitized.ifEmpty { DEFAULT_SCRIPT_STEM }
    }

    private fun resolveTargetFile(stem: String, overwriteExisting: Boolean): File? {
        for (attempt in 0..MAX_COLLISION_ATTEMPTS) {
            val suffix = if (attempt == 0) "" else "-$attempt"
            val maxStemLength = MAX_FILENAME_LENGTH - suffix.length - SCRIPT_SUFFIX.length
            if (maxStemLength <= 0) return null

            val boundedStem = stem.take(maxStemLength)
                .trimEnd('.', ' ')
                .ifEmpty { DEFAULT_SCRIPT_STEM.take(maxStemLength) }
            val candidateName = "$boundedStem$suffix$SCRIPT_SUFFIX"
            val candidateFile = resolveScriptFile(candidateName) ?: continue
            if (overwriteExisting || !candidateFile.exists()) {
                return candidateFile
            }
        }
        return null
    }

    private fun moveReplacing(source: File, target: File) {
        try {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.ATOMIC_MOVE,
                StandardCopyOption.REPLACE_EXISTING,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(
                source.toPath(),
                target.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
        }
    }

    companion object {
        const val USERSCRIPTS_DIR_NAME: String = "userscripts"
        const val SCRIPT_SUFFIX: String = ".user.js"
        const val MAX_USERSCRIPT_BYTES: Long = 1_048_576L
        const val MAX_FILENAME_LENGTH: Int = 128

        private const val DEFAULT_SCRIPT_STEM: String = "userscript"
        private const val TEMP_PREFIX: String = ".userscript-"
        private const val TEMP_SUFFIX: String = ".tmp"
        private const val MAX_COLLISION_ATTEMPTS: Int = 10_000
        private val CONSECUTIVE_DOTS_REGEX: Regex = Regex("\\.{2,}")

        /**
         * Returns `true` when [fileName] is a trimmed, single-segment, non-hidden `*.user.js` filename
         * within [MAX_FILENAME_LENGTH] with no path separators, traversal tokens, or ISO control chars.
         */
        fun isValidScriptFileName(fileName: String): Boolean {
            if (fileName.isEmpty()) return false
            if (fileName != fileName.trim()) return false
            if (fileName.length > MAX_FILENAME_LENGTH) return false
            if (fileName.startsWith('.')) return false
            if ('/' in fileName || '\\' in fileName || '\u0000' in fileName) return false
            if (".." in fileName) return false
            if (fileName.any { Character.isISOControl(it) }) return false
            return fileName.endsWith(SCRIPT_SUFFIX, ignoreCase = true)
        }
    }
}
