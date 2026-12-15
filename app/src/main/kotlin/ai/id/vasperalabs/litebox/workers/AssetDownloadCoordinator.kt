package ai.id.vasperalabs.litebox.workers

import ai.id.vasperalabs.litebox.core.model.AssetsContainer
import ai.id.vasperalabs.litebox.core.network.HttpFetcher
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.Path
import java.nio.file.StandardCopyOption
import java.util.Locale
import java.util.UUID

/** Verifies downloaded asset payloads against expected lowercase hex digests via Rust FFI. */
interface ChecksumVerifier {
    /** Returns `true` when [data] matches [expectedHexLowercase] SHA-256 digest. */
    fun verifySha256(data: ByteArray, expectedHexLowercase: String): Boolean

    /** Returns `true` when [data] matches [expectedHexLowercase] MD5 digest. */
    fun verifyMd5(data: ByteArray, expectedHexLowercase: String): Boolean

    /** Verifies optional SHA-256 and/or MD5 digests on [file] (streaming natively in production). */
    fun verifyFileChecksums(
        file: File,
        expectedSha256Hex: String?,
        expectedMd5Hex: String?,
    ): Boolean {
        if (expectedSha256Hex == null && expectedMd5Hex == null) return true
        val bytes = file.readBytes()
        val shaOk = expectedSha256Hex == null || verifySha256(bytes, expectedSha256Hex)
        val md5Ok = expectedMd5Hex == null || verifyMd5(bytes, expectedMd5Hex)
        return shaOk && md5Ok
    }
}

/** Downloads and verifies asset bundles into validated subdirectories under `filesDir`. */
class AssetDownloadCoordinator(
    private val filesDir: File,
    private val httpFetcher: HttpFetcher,
    private val checksumVerifier: ChecksumVerifier,
    private val bundledAssetProvider: (String) -> String,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    /** Downloads missing assets declared in [assetsJsonUrl] or [bundledAssetPath] with strict path and checksum guards. */
    suspend fun downloadAssets(
        assetsJsonUrl: String? = null,
        bundledAssetPath: String? = null,
    ): SyncOutcome {
        val manifestResult = loadContainer(assetsJsonUrl, bundledAssetPath)
        val container = when (manifestResult) {
            is ManifestLoadResult.Loaded -> manifestResult.container
            is ManifestLoadResult.Failed -> return manifestResult.outcome
        }

        return withContext(ioDispatcher) {
            val resolvedTargets = resolveAllTargets(container)
            val targets = when (resolvedTargets) {
                is TargetResolutionResult.Valid -> resolvedTargets.targets
                is TargetResolutionResult.Invalid -> return@withContext SyncOutcome.Failure(resolvedTargets.reason)
            }

            for (target in targets) {
                if (target.targetFile.exists()) continue

                target.targetDir.mkdirs()
                if (!target.targetDir.isDirectory) {
                    return@withContext SyncOutcome.Retry("Failed to create directory ${target.targetDir.name}")
                }

                val tempFile = File(target.targetDir, "${target.targetFile.name}.tmp.${UUID.randomUUID()}")
                try {
                    val downloadResult = httpFetcher.downloadToFile(
                        url = target.url,
                        targetFile = tempFile,
                        maxBytes = HttpFetcher.DEFAULT_ASSET_MAX_BYTES,
                    )
                    val statusCode = downloadResult.getOrElse { error ->
                        return@withContext SyncOutcome.Retry(
                            error.message ?: "Failed to download ${target.targetFile.name}",
                        )
                    }
                    if (statusCode !in 200..299) {
                        return@withContext SyncOutcome.Retry("HTTP $statusCode downloading ${target.targetFile.name}")
                    }
                    if (tempFile.length() > HttpFetcher.DEFAULT_ASSET_MAX_BYTES) {
                        return@withContext SyncOutcome.Retry("Downloaded file exceeds 16 MiB cap: ${target.targetFile.name}")
                    }

                    try {
                        if (!verifyChecksumsIfPresent(tempFile, target)) {
                            return@withContext SyncOutcome.Retry("Checksum mismatch for ${target.targetFile.name}")
                        }
                        moveAtomically(tempFile, target.targetFile)
                    } catch (e: IOException) {
                        return@withContext SyncOutcome.Retry(
                            e.message ?: "Failed to finalize ${target.targetFile.name}",
                        )
                    }
                } finally {
                    if (tempFile.exists()) {
                        tempFile.delete()
                    }
                }
            }
            SyncOutcome.Success
        }
    }

    private suspend fun loadContainer(
        assetsJsonUrl: String?,
        bundledAssetPath: String?,
    ): ManifestLoadResult {
        val trimmedUrl = assetsJsonUrl?.trim()?.takeIf { it.isNotEmpty() }
        if (trimmedUrl != null) {
            if (!trimmedUrl.isAllowedHttpsOrLoopbackUrl()) {
                return ManifestLoadResult.Failed(SyncOutcome.Failure("Unsafe or invalid assets JSON URL: $trimmedUrl"))
            }
            val fetchResult = httpFetcher.fetchBytes(url = trimmedUrl)
            val response = fetchResult.getOrElse { error ->
                return ManifestLoadResult.Failed(
                    SyncOutcome.Retry(error.message ?: "Failed to fetch assets JSON"),
                )
            }
            if (response.statusCode !in 200..299) {
                return ManifestLoadResult.Failed(
                    SyncOutcome.Retry("HTTP ${response.statusCode} fetching $trimmedUrl"),
                )
            }
            val parsed = parseContainer(response.bodyBytes.toString(Charsets.UTF_8))
                ?: return ManifestLoadResult.Failed(SyncOutcome.Failure("Malformed assets JSON from $trimmedUrl"))
            return ManifestLoadResult.Loaded(parsed)
        }

        val trimmedPath = bundledAssetPath?.trim()?.takeIf { it.isNotEmpty() }
            ?: return ManifestLoadResult.Failed(
                SyncOutcome.Failure("Either assetsJsonUrl or bundledAssetPath must be provided"),
            )

        val rawJson = try {
            withContext(ioDispatcher) { bundledAssetProvider(trimmedPath) }
        } catch (e: CancellationException) {
            throw e
        } catch (t: Throwable) {
            return ManifestLoadResult.Failed(
                SyncOutcome.Failure(t.message ?: "Unable to read bundled asset manifest $trimmedPath"),
            )
        }
        val parsed = parseContainer(rawJson)
            ?: return ManifestLoadResult.Failed(SyncOutcome.Failure("Malformed bundled asset manifest $trimmedPath"))
        return ManifestLoadResult.Loaded(parsed)
    }

    private fun parseContainer(rawJson: String): AssetsContainer? {
        val element = try {
            json.parseToJsonElement(rawJson)
        } catch (_: Exception) {
            return null
        }
        if (element !is JsonObject || !element.containsKey("assets")) {
            return null
        }
        return try {
            json.decodeFromJsonElement(AssetsContainer.serializer(), element)
        } catch (_: Exception) {
            null
        }
    }

    private fun resolveAllTargets(container: AssetsContainer): TargetResolutionResult {
        val canonicalFilesDir: Path = filesDir.canonicalFile.toPath().normalize()
        val resolved = mutableListOf<ResolvedAssetTarget>()

        for (directory in container.assets) {
            val dirName = directory.directoryName
            if (!DIRECTORY_NAME_REGEX.matches(dirName)) {
                return TargetResolutionResult.Invalid("Invalid asset directory_name: '$dirName'")
            }

            val resolvedDir = canonicalFilesDir.resolve(dirName).normalize()
            val canonicalDir = resolvedDir.toFile().canonicalFile.toPath()
            if (!resolvedDir.startsWith(canonicalFilesDir) ||
                resolvedDir == canonicalFilesDir ||
                !canonicalDir.startsWith(canonicalFilesDir) ||
                canonicalDir == canonicalFilesDir
            ) {
                return TargetResolutionResult.Invalid("Asset directory escapes filesDir: '$dirName'")
            }

            for (file in directory.files) {
                val trimmedUrl = file.url.trim()
                if (!trimmedUrl.isAllowedHttpsOrLoopbackUrl()) {
                    return TargetResolutionResult.Invalid("Rejected unsafe or cleartext asset URL: '${file.url}'")
                }
                val parsedUrl = trimmedUrl.toHttpUrlOrNull()
                    ?: return TargetResolutionResult.Invalid("Invalid asset URL: '${file.url}'")

                val resolvedFilename = file.filename?.trim()?.takeIf { it.isNotEmpty() }
                    ?: parsedUrl.pathSegments.lastOrNull()?.takeIf { it.isNotEmpty() }
                    ?: return TargetResolutionResult.Invalid("Unable to resolve filename for URL: '$trimmedUrl'")

                if (!isValidSingleSegmentFilename(resolvedFilename)) {
                    return TargetResolutionResult.Invalid("Invalid asset filename: '$resolvedFilename'")
                }

                val targetPath = resolvedDir.resolve(resolvedFilename).normalize()
                val canonicalTargetPath = targetPath.toFile().canonicalFile.toPath()
                if (!targetPath.startsWith(resolvedDir) ||
                    targetPath == resolvedDir ||
                    !canonicalTargetPath.startsWith(canonicalDir) ||
                    canonicalTargetPath == canonicalDir
                ) {
                    return TargetResolutionResult.Invalid("Asset target escapes subdirectory: '$resolvedFilename'")
                }

                resolved += ResolvedAssetTarget(
                    url = trimmedUrl,
                    targetDir = canonicalDir.toFile(),
                    targetFile = canonicalTargetPath.toFile(),
                    sha256 = file.sha256?.trim()?.lowercase(Locale.ROOT),
                    md5 = file.md5?.trim()?.lowercase(Locale.ROOT),
                )
            }
        }

        return TargetResolutionResult.Valid(resolved)
    }

    private fun isValidSingleSegmentFilename(filename: String): Boolean {
        if (filename.isEmpty() || filename == "." || filename == "..") return false
        if (filename.startsWith('.')) return false
        if ('/' in filename || '\\' in filename || '\u0000' in filename || ".." in filename) return false
        if (filename.any { it.isISOControl() }) return false
        return true
    }

    private fun verifyChecksumsIfPresent(tempFile: File, target: ResolvedAssetTarget): Boolean =
        checksumVerifier.verifyFileChecksums(
            file = tempFile,
            expectedSha256Hex = target.sha256,
            expectedMd5Hex = target.md5,
        )

    private fun moveAtomically(source: File, destination: File) {
        try {
            Files.move(
                source.toPath(),
                destination.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
                StandardCopyOption.ATOMIC_MOVE,
            )
        } catch (_: AtomicMoveNotSupportedException) {
            Files.move(
                source.toPath(),
                destination.toPath(),
                StandardCopyOption.REPLACE_EXISTING,
            )
        }
    }

    private sealed interface ManifestLoadResult {
        data class Loaded(val container: AssetsContainer) : ManifestLoadResult
        data class Failed(val outcome: SyncOutcome) : ManifestLoadResult
    }

    private sealed interface TargetResolutionResult {
        data class Valid(val targets: List<ResolvedAssetTarget>) : TargetResolutionResult
        data class Invalid(val reason: String) : TargetResolutionResult
    }

    private data class ResolvedAssetTarget(
        val url: String,
        val targetDir: File,
        val targetFile: File,
        val sha256: String?,
        val md5: String?,
    )

    private companion object {
        val DIRECTORY_NAME_REGEX = Regex("^[a-zA-Z0-9_-]{1,64}$")
    }
}
