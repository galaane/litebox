package ai.id.vasperalabs.litebox.admin

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.FileNotFoundException

/**
 * Shared SAF JSON backup reader/writer enforcing `content://` URIs, strict UTF-8 decoding,
 * and bounded (`<= maxBytes`) payload limits on [ioDispatcher].
 */
internal class AndroidJsonConfigTransferHelper(
    context: Context,
    private val label: String,
    private val maxBytes: Int,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val appContext: Context = context.applicationContext ?: context

    suspend fun writeJsonToUri(uriString: String, jsonPayload: String): Result<Unit> =
        withContext(ioDispatcher) {
            try {
                val payloadBytes = validateExportPayload(jsonPayload, label, maxBytes)
                val uri = ContentUriSafIo.parseAllowedContentUri(uriString)
                    ?: return@withContext Result.failure(
                        IllegalArgumentException("$label URI must use content://"),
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

    suspend fun readJsonFromUri(uriString: String): Result<String> =
        withContext(ioDispatcher) {
            try {
                val uri = ContentUriSafIo.parseAllowedContentUri(uriString)
                    ?: return@withContext Result.failure(
                        IllegalArgumentException("$label URI must use content://"),
                    )
                val rawJson = appContext.contentResolver.openInputStream(uri)?.use { stream ->
                    ContentUriSafIo.readBoundedUtf8Text(
                        input = stream,
                        maxBytes = maxBytes.toLong(),
                        emptyMessage = "$label file is empty",
                        oversizedMessage = "$label exceeds $maxBytes bytes",
                    )
                } ?: throw FileNotFoundException("Unable to open $label URI: $uri")
                Result.success(rawJson)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Result.failure(t)
            }
        }

    companion object {
        /** Validates export payload is non-blank and `<= maxBytes` UTF-8 bytes, returning encoded bytes. */
        internal fun validateExportPayload(
            jsonPayload: String,
            label: String,
            maxBytes: Int,
        ): ByteArray {
            if (jsonPayload.isBlank()) {
                throw IllegalArgumentException("$label JSON payload must not be blank")
            }
            val bytes = jsonPayload.toByteArray(Charsets.UTF_8)
            if (bytes.isEmpty() || bytes.size > maxBytes) {
                throw IllegalArgumentException(
                    "$label JSON size ${bytes.size} exceeds $maxBytes bytes",
                )
            }
            return bytes
        }
    }
}
