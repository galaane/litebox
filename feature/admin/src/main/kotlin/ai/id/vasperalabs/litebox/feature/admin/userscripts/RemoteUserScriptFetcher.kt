package ai.id.vasperalabs.litebox.feature.admin.userscripts

import ai.id.vasperalabs.litebox.core.domain.userscripts.UserScriptDiskStore
import ai.id.vasperalabs.litebox.core.network.HttpFetcher
import ai.id.vasperalabs.litebox.feature.admin.AdminToastKey
import ai.id.vasperalabs.litebox.feature.admin.create.AdminUrlValidators
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import uniffi.litebox_core.UserScriptRecord
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException
import java.nio.charset.CodingErrorAction

/** Result of fetching, verifying, decoding, and parsing a remote `.user.js` payload. */
internal sealed interface RemoteScriptFetchOutcome {
    data class Success(
        val suggestedFileName: String?,
        val rawSource: String,
        val parsed: UserScriptRecord,
    ) : RemoteScriptFetchOutcome

    data class Failure(
        val message: String,
        val toastKey: AdminToastKey,
    ) : RemoteScriptFetchOutcome
}

/**
 * Shared remote `.user.js` download + HTTPS/loopback redirect check + byte-cap + optional SHA-256/MD5
 * verification + strict UTF-8 decode + Rust header parsing helper.
 */
internal class RemoteUserScriptFetcher(
    private val httpFetcher: HttpFetcher,
    private val parseUserscriptFn: suspend (String, String?) -> UserScriptRecord,
    private val verifyChecksumsFn: ((ByteArray, String?, String?) -> Boolean)? = null,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
) {
    suspend fun fetchAndDecode(
        url: String,
        forceNetwork: Boolean,
        suggestedFileName: String?,
        sha256: String?,
        md5: String?,
    ): RemoteScriptFetchOutcome {
        val responseResult = withContext(ioDispatcher) {
            httpFetcher.fetchBytes(
                url = url,
                forceNetwork = forceNetwork,
                userAgent = null,
                maxBytes = UserScriptDiskStore.MAX_USERSCRIPT_BYTES,
            )
        }
        responseResult.exceptionOrNull()?.let { err ->
            if (err is CancellationException) throw err
            return RemoteScriptFetchOutcome.Failure(
                message = err.message ?: "Network error",
                toastKey = AdminToastKey.OPERATION_FAILED,
            )
        }

        val response = responseResult.getOrThrow()
        if (response.statusCode !in 200..299) {
            return RemoteScriptFetchOutcome.Failure(
                message = "HTTP ${response.statusCode}",
                toastKey = AdminToastKey.OPERATION_FAILED,
            )
        }
        if (!AdminUrlValidators.isAllowedHttpsOrLoopbackUrl(response.finalUrl)) {
            return RemoteScriptFetchOutcome.Failure(
                message = HTTPS_OR_LOOPBACK_ERROR,
                toastKey = AdminToastKey.OPERATION_FAILED,
            )
        }
        val bytes = response.bodyBytes
        if (bytes.isEmpty() || bytes.size.toLong() > UserScriptDiskStore.MAX_USERSCRIPT_BYTES) {
            return RemoteScriptFetchOutcome.Failure(
                message = "UserScript response size is invalid",
                toastKey = AdminToastKey.USERSCRIPT_READ_FAILED,
            )
        }

        if (sha256 != null || md5 != null) {
            val verifier = requireNotNull(verifyChecksumsFn) {
                "Checksum verifier is required when sha256 or md5 is provided"
            }
            val checksumOk = withContext(defaultDispatcher) {
                verifier(bytes, sha256, md5)
            }
            if (!checksumOk) {
                return RemoteScriptFetchOutcome.Failure(
                    message = "UserScript checksum verification failed",
                    toastKey = AdminToastKey.OPERATION_FAILED,
                )
            }
        }

        val rawSource = withContext(defaultDispatcher) {
            decodeStrictUtf8(bytes)
        }.getOrElse { err ->
            return RemoteScriptFetchOutcome.Failure(
                message = err.message ?: "UserScript payload is not valid UTF-8",
                toastKey = AdminToastKey.USERSCRIPT_READ_FAILED,
            )
        }

        val resolvedSuggestion = suggestedFileName ?: response.finalUrl.toHttpUrlOrNull()
            ?.pathSegments
            ?.lastOrNull { it.isNotBlank() }

        val parsed = try {
            withContext(defaultDispatcher) {
                parseUserscriptFn(rawSource, resolvedSuggestion)
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (err: Exception) {
            return RemoteScriptFetchOutcome.Failure(
                message = err.message ?: INVALID_HEADER_ERROR,
                toastKey = AdminToastKey.USERSCRIPT_READ_FAILED,
            )
        }

        return RemoteScriptFetchOutcome.Success(
            suggestedFileName = resolvedSuggestion,
            rawSource = rawSource,
            parsed = parsed,
        )
    }

    companion object {
        internal const val HTTPS_OR_LOOPBACK_ERROR: String = "URL must use https:// or loopback http://"
        internal const val INVALID_HEADER_ERROR: String = "Invalid UserScript metadata header"

        /** Decodes strict UTF-8 bytes without silent replacement characters and rejects blank payloads. */
        internal fun decodeStrictUtf8(bytes: ByteArray): Result<String> {
            val decoder = Charsets.UTF_8.newDecoder()
                .onMalformedInput(CodingErrorAction.REPORT)
                .onUnmappableCharacter(CodingErrorAction.REPORT)
            return try {
                val decoded = decoder.decode(ByteBuffer.wrap(bytes)).toString()
                if (decoded.isBlank()) {
                    Result.failure(IllegalArgumentException("UserScript payload is blank"))
                } else {
                    Result.success(decoded)
                }
            } catch (e: CharacterCodingException) {
                Result.failure(IllegalArgumentException("Payload is not valid UTF-8", e))
            }
        }
    }
}
