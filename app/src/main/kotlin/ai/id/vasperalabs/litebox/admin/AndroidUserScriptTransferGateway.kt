package ai.id.vasperalabs.litebox.admin

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import ai.id.vasperalabs.litebox.core.domain.userscripts.UserScriptDiskStore
import ai.id.vasperalabs.litebox.feature.admin.ReadExternalScriptResult
import ai.id.vasperalabs.litebox.feature.admin.UserScriptTransferGateway
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException
import java.io.InputStream

/**
 * Android [UserScriptTransferGateway] reading bounded (`<= 1 MiB`) strict-UTF-8 UserScript payloads
 * exclusively from `content://` SAF or `ACTION_VIEW` URIs on [ioDispatcher].
 */
class AndroidUserScriptTransferGateway(
    context: Context,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : UserScriptTransferGateway {
    private val appContext: Context = context.applicationContext ?: context

    override suspend fun readExternalScriptUri(uriString: String): Result<ReadExternalScriptResult> =
        withContext(ioDispatcher) {
            try {
                val uri = ContentUriSafIo.parseAllowedContentUri(uriString)
                    ?: return@withContext Result.failure(
                        IllegalArgumentException("External UserScript URI must use content://"),
                    )
                val resolver = appContext.contentResolver
                val displayName = ContentUriSafIo.queryDisplayName(resolver, uri)
                val rawSource = resolver.openInputStream(uri)?.use { stream ->
                    readBoundedUtf8Text(stream)
                } ?: throw FileNotFoundException("Unable to open UserScript URI: $uri")
                Result.success(
                    ReadExternalScriptResult(
                        suggestedFileName = displayName,
                        rawSource = rawSource,
                    ),
                )
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Result.failure(t)
            }
        }

    internal companion object {
        /** Parses [uriString] only when it passes `content://` scheme validation. */
        internal fun parseAllowedContentUri(uriString: String?): Uri? =
            ContentUriSafIo.parseAllowedContentUri(uriString)

        /** Returns `true` only when [uri] uses the `content://` scheme. */
        internal fun isAllowedContentUri(uri: Uri?): Boolean =
            ContentUriSafIo.isAllowedContentUri(uri)

        /** Pure-JVM check enforcing `content://` scheme, non-blank authority prefix, and no control characters. */
        internal fun isAllowedContentUriString(uriString: String?): Boolean =
            ContentUriSafIo.isAllowedContentUriString(uriString)

        /**
         * Reads at most [maxBytes] from [input] chunk-by-chunk (throwing before buffering unbounded payloads)
         * and decodes with strict UTF-8 validation (`CodingErrorAction.REPORT`).
         */
        internal fun readBoundedUtf8Text(
            input: InputStream,
            maxBytes: Long = UserScriptDiskStore.MAX_USERSCRIPT_BYTES,
        ): String = ContentUriSafIo.readBoundedUtf8Text(
            input = input,
            maxBytes = maxBytes,
            emptyMessage = "UserScript file is empty",
            oversizedMessage = "UserScript exceeds $maxBytes bytes",
        )

        /** Reads chunk-by-chunk from [input] up to [maxBytes], rejecting `0`-byte or `> maxBytes` streams. */
        internal fun readBoundedBytes(
            input: InputStream,
            maxBytes: Long,
            emptyMessage: String,
            oversizedMessage: String,
        ): ByteArray = ContentUriSafIo.readBoundedBytes(
            input = input,
            maxBytes = maxBytes,
            emptyMessage = emptyMessage,
            oversizedMessage = oversizedMessage,
        )

        /** Best-effort query of `OpenableColumns.DISPLAY_NAME` for a `content://` [uri]. */
        internal fun queryDisplayName(resolver: ContentResolver, uri: Uri): String? =
            ContentUriSafIo.queryDisplayName(resolver, uri)
    }
}
