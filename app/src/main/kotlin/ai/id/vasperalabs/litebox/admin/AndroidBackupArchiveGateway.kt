package ai.id.vasperalabs.litebox.admin

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import android.provider.DocumentsContract
import ai.id.vasperalabs.litebox.feature.admin.BackupArchiveGateway
import ai.id.vasperalabs.litebox.feature.admin.BatchWriteReport
import ai.id.vasperalabs.litebox.feature.admin.NamedArchivePayload
import ai.id.vasperalabs.litebox.feature.admin.ReadArchiveEntry
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException
import java.io.IOException
import java.io.InputStream
import kotlin.coroutines.coroutineContext

/**
 * Android [BackupArchiveGateway] handling single/batch `.litebox` SAF writes via `ContentResolver`
 * and built-in [DocumentsContract], plus bounded (`<= MAX_BACKUP_ARCHIVE_BYTES`) multi-URI reads.
 */
class AndroidBackupArchiveGateway(
    context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : BackupArchiveGateway {
    private val appContext: Context = context.applicationContext ?: context

    override suspend fun writeSingleArchiveToUri(
        uriString: String,
        payloadBytes: ByteArray,
    ): Result<Unit> = withContext(ioDispatcher) {
        try {
            validateArchivePayloadBounds(payloadBytes)
            val uri = ContentUriSafIo.parseAllowedContentUri(uriString)
                ?: return@withContext Result.failure(
                    IllegalArgumentException("Backup destination URI must use content://"),
                )
            ContentUriSafIo.openTruncatingOutputStream(appContext.contentResolver, uri).use { stream ->
                stream.write(payloadBytes)
                stream.flush()
            }
            Result.success(Unit)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    override suspend fun validateBackupTreeUri(treeUriString: String): Result<Unit> =
        withContext(ioDispatcher) {
            try {
                resolveTreeParentUri(treeUriString)
                Result.success(Unit)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Result.failure(t)
            }
        }

    override suspend fun writeSingleArchiveToTree(
        treeUriString: String,
        archive: NamedArchivePayload,
    ): Result<Unit> = withContext(ioDispatcher) {
        try {
            validateArchivePayloadBounds(archive.bytes)
            val parentDocUri = resolveTreeParentUri(treeUriString)
            writeArchiveToParentDocOrThrow(appContext.contentResolver, parentDocUri, archive)
            Result.success(Unit)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    override suspend fun writeBatchArchivesToTree(
        treeUriString: String,
        archives: List<NamedArchivePayload>,
    ): Result<BatchWriteReport> = withContext(ioDispatcher) {
        try {
            val parentDocUri = resolveTreeParentUri(treeUriString)
            if (archives.isEmpty()) {
                return@withContext Result.success(BatchWriteReport(writtenCount = 0, failedNames = emptyList()))
            }
            val resolver = appContext.contentResolver

            var writtenCount = 0
            val failedNames = mutableListOf<String>()

            for (archive in archives) {
                coroutineContext.ensureActive()
                if (archive.bytes.isEmpty() || archive.bytes.size.toLong() > MAX_BACKUP_ARCHIVE_BYTES) {
                    failedNames += archive.suggestedFileName
                    continue
                }
                try {
                    writeArchiveToParentDocOrThrow(resolver, parentDocUri, archive)
                    writtenCount++
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    failedNames += archive.suggestedFileName
                }
            }

            Result.success(
                BatchWriteReport(
                    writtenCount = writtenCount,
                    failedNames = failedNames,
                ),
            )
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            Result.failure(t)
        }
    }

    override suspend fun readSingleArchiveFromUri(uriString: String): Result<ReadArchiveEntry> =
        withContext(ioDispatcher) {
            try {
                val uri = ContentUriSafIo.parseAllowedContentUri(uriString)
                    ?: return@withContext Result.failure(
                        IllegalArgumentException("Backup URI must use content://"),
                    )
                val resolver = appContext.contentResolver
                Result.success(readSingleArchiveOrThrow(resolver, uri, fallbackName = "backup-1.litebox"))
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Result.failure(t)
            }
        }

    override suspend fun readArchivesFromUris(uriStrings: List<String>): Result<List<ReadArchiveEntry>> =
        withContext(ioDispatcher) {
            if (uriStrings.isEmpty()) {
                return@withContext Result.failure(IllegalArgumentException("No backup archive URIs selected"))
            }
            if (uriStrings.size > MAX_BATCH_RESTORE_ARCHIVE_COUNT) {
                return@withContext Result.failure(
                    IllegalArgumentException(
                        "Cannot restore more than $MAX_BATCH_RESTORE_ARCHIVE_COUNT backup archives at once",
                    ),
                )
            }
            val resolver = appContext.contentResolver
            val entries = ArrayList<ReadArchiveEntry>(uriStrings.size)
            var readableCount = 0
            var cumulativeBytes = 0L
            var lastError: Throwable? = null

            try {
                for ((index, uriString) in uriStrings.withIndex()) {
                    coroutineContext.ensureActive()
                    val fallbackName = "backup-${index + 1}.litebox"
                    val uri = ContentUriSafIo.parseAllowedContentUri(uriString)
                    if (uri == null) {
                        lastError = IllegalArgumentException("Backup URI must use content://")
                        entries += ReadArchiveEntry(displayName = fallbackName, bytes = ByteArray(0))
                        continue
                    }

                    val displayName = resolveArchiveDisplayName(resolver, uri, fallbackName)
                    try {
                        val entry = readSingleArchiveOrThrow(resolver, uri, fallbackName)
                        if (cumulativeBytes + entry.bytes.size.toLong() > MAX_CUMULATIVE_RESTORE_BYTES) {
                            entry.bytes.fill(0)
                            entries.forEach { it.bytes.fill(0) }
                            return@withContext Result.failure(
                                IllegalArgumentException(
                                    "Total backup archive size exceeds $MAX_CUMULATIVE_RESTORE_BYTES bytes",
                                ),
                            )
                        }
                        cumulativeBytes += entry.bytes.size.toLong()
                        entries += entry
                        readableCount++
                    } catch (ce: CancellationException) {
                        throw ce
                    } catch (t: Throwable) {
                        lastError = t
                        // Preserve failed displayName as a 0-byte entry when mixed with readable archives so
                        // BackupRestoreViewModel surfaces it under skippedFileNames/failedNames.
                        entries += ReadArchiveEntry(displayName = displayName, bytes = ByteArray(0))
                    }
                }

                if (readableCount == 0) {
                    entries.forEach { it.bytes.fill(0) }
                    return@withContext Result.failure(
                        lastError ?: IOException("Unable to read selected backup archives"),
                    )
                }
                Result.success(entries)
            } catch (ce: CancellationException) {
                entries.forEach { it.bytes.fill(0) }
                throw ce
            }
        }

    private fun resolveTreeParentUri(treeUriString: String): Uri {
        val treeUri = ContentUriSafIo.parseAllowedContentUri(treeUriString)
            ?: throw IllegalArgumentException("Backup directory URI must use content://")
        val treeDocId = DocumentsContract.getTreeDocumentId(treeUri)
            ?.takeIf { it.isNotBlank() }
            ?: throw IllegalArgumentException("Invalid backup directory tree URI")
        val parentDocUri = DocumentsContract.buildDocumentUriUsingTree(treeUri, treeDocId)
        if (!isAllowedContentUri(parentDocUri)) {
            throw IllegalArgumentException("Backup directory document URI must use content://")
        }
        return parentDocUri
    }

    private fun writeArchiveToParentDocOrThrow(
        resolver: ContentResolver,
        parentDocUri: Uri,
        archive: NamedArchivePayload,
    ) {
        var createdUri: Uri? = null
        try {
            createdUri = DocumentsContract.createDocument(
                resolver,
                parentDocUri,
                BACKUP_ARCHIVE_MIME_TYPE,
                archive.suggestedFileName,
            )
            if (createdUri == null || !isAllowedContentUri(createdUri)) {
                throw IOException("Unable to create backup document: ${archive.suggestedFileName}")
            }
            ContentUriSafIo.openTruncatingOutputStream(resolver, createdUri).use { stream ->
                stream.write(archive.bytes)
                stream.flush()
            }
        } catch (ce: CancellationException) {
            createdUri?.let { orphan ->
                try {
                    DocumentsContract.deleteDocument(resolver, orphan)
                } catch (_: Throwable) {
                }
            }
            throw ce
        } catch (t: Throwable) {
            createdUri?.let { orphan ->
                try {
                    DocumentsContract.deleteDocument(resolver, orphan)
                } catch (_: Throwable) {
                }
            }
            throw t
        }
    }

    private fun resolveArchiveDisplayName(resolver: ContentResolver, uri: Uri, fallbackName: String): String =
        ContentUriSafIo.queryDisplayName(resolver, uri)
            ?: uri.lastPathSegment?.trim()?.takeIf { it.isNotEmpty() }
            ?: fallbackName

    private fun readSingleArchiveOrThrow(
        resolver: ContentResolver,
        uri: Uri,
        fallbackName: String,
    ): ReadArchiveEntry {
        val displayName = resolveArchiveDisplayName(resolver, uri, fallbackName)
        val bytes = resolver.openInputStream(uri)?.use { stream ->
            readBoundedArchiveBytes(stream)
        } ?: throw FileNotFoundException("Unable to open backup URI: $uri")
        return ReadArchiveEntry(displayName = displayName, bytes = bytes)
    }

    private fun validateArchivePayloadBounds(payloadBytes: ByteArray) {
        if (payloadBytes.isEmpty() || payloadBytes.size.toLong() > MAX_BACKUP_ARCHIVE_BYTES) {
            throw IllegalArgumentException(
                "Backup archive size ${payloadBytes.size} is outside 1..$MAX_BACKUP_ARCHIVE_BYTES bytes",
            )
        }
    }

    internal companion object {
        const val MAX_BACKUP_ARCHIVE_BYTES: Long = 16_777_268L
        const val MAX_CUMULATIVE_RESTORE_BYTES: Long = 48L * 1024L * 1024L
        const val MAX_BATCH_RESTORE_ARCHIVE_COUNT: Int = 64
        private const val BACKUP_ARCHIVE_MIME_TYPE: String = "application/octet-stream"

        /** Returns `true` only when [uri] uses the `content://` scheme. */
        internal fun isAllowedContentUri(uri: Uri?): Boolean =
            ContentUriSafIo.isAllowedContentUri(uri)

        /** Pure-JVM check enforcing `content://` scheme, non-blank authority prefix, and no control characters. */
        internal fun isAllowedContentUriString(uriString: String?): Boolean =
            ContentUriSafIo.isAllowedContentUriString(uriString)

        /** Reads at most [maxBytes] (default `16_777_268` bytes) from [input], rejecting empty or oversized streams. */
        internal fun readBoundedArchiveBytes(
            input: InputStream,
            maxBytes: Long = MAX_BACKUP_ARCHIVE_BYTES,
        ): ByteArray = ContentUriSafIo.readBoundedBytes(
            input = input,
            maxBytes = maxBytes,
            emptyMessage = "Backup archive file is empty",
            oversizedMessage = "Backup archive exceeds $maxBytes bytes",
        )
    }
}
