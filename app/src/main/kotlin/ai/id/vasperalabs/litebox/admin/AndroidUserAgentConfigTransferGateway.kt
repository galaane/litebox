package ai.id.vasperalabs.litebox.admin

import android.content.Context
import android.net.Uri
import ai.id.vasperalabs.litebox.core.model.UserAgentConfigBackup
import ai.id.vasperalabs.litebox.feature.admin.UserAgentConfigTransferGateway
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import java.io.InputStream

/**
 * Android [UserAgentConfigTransferGateway] reading and writing bounded (`<= 1 MiB`) strict-UTF-8
 * JSON User-Agent configuration backups via `content://` SAF URIs on [ioDispatcher].
 */
class AndroidUserAgentConfigTransferGateway(
    context: Context,
    ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) : UserAgentConfigTransferGateway {
    private val helper = AndroidJsonConfigTransferHelper(
        context = context,
        label = LABEL,
        maxBytes = UserAgentConfigBackup.MAX_BACKUP_BYTES,
        ioDispatcher = ioDispatcher,
    )

    override suspend fun writeJsonToUri(uriString: String, jsonPayload: String): Result<Unit> =
        helper.writeJsonToUri(uriString, jsonPayload)

    override suspend fun readJsonFromUri(uriString: String): Result<String> =
        helper.readJsonFromUri(uriString)

    internal companion object {
        private const val LABEL: String = "User-Agent backup"

        /** Returns `true` only when [uri] uses the `content://` scheme. */
        internal fun isAllowedContentUri(uri: Uri?): Boolean =
            ContentUriSafIo.isAllowedContentUri(uri)

        /** Pure-JVM check enforcing `content://` scheme, non-blank authority prefix, and no control characters. */
        internal fun isAllowedContentUriString(uriString: String?): Boolean =
            ContentUriSafIo.isAllowedContentUriString(uriString)

        /** Reads at most [maxBytes] (default `1 MiB`) from [input] with strict UTF-8 validation. */
        internal fun readBoundedUtf8Json(
            input: InputStream,
            maxBytes: Long = UserAgentConfigBackup.MAX_BACKUP_BYTES.toLong(),
        ): String = ContentUriSafIo.readBoundedUtf8Text(
            input = input,
            maxBytes = maxBytes,
            emptyMessage = "$LABEL file is empty",
            oversizedMessage = "$LABEL exceeds $maxBytes bytes",
        )

        /** Validates export payload is non-blank and `<= 1_048_576` UTF-8 bytes, returning encoded bytes. */
        internal fun validateExportPayload(jsonPayload: String): ByteArray =
            AndroidJsonConfigTransferHelper.validateExportPayload(
                jsonPayload = jsonPayload,
                label = LABEL,
                maxBytes = UserAgentConfigBackup.MAX_BACKUP_BYTES,
            )
    }
}
