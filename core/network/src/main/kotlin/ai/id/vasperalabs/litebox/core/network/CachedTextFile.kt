package ai.id.vasperalabs.litebox.core.network

import ai.id.vasperalabs.litebox.core.rustbridge.RustCoreBridge
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.UUID

/**
 * Mutex-guarded 3-tier UTF-8 text cache (`memory -> disk -> network`) keyed by 32-hex MD5 of [sourceUrl].
 */
class CachedTextFile(
    private val sourceUrl: String,
    private val cacheDir: File,
    private val ttlMs: Long,
    private val httpFetcher: HttpFetcher,
    private val md5Hex32: (String) -> String = RustCoreBridge::urlCacheMd532,
    private val clock: () -> Long = System::currentTimeMillis,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val mutex = Mutex()
    private var inMemoryText: String? = null
    private var inMemoryCachedAtMs: Long = 0L

    private val cacheFileName: String by lazy {
        md5Hex32(sourceUrl).also { hashed ->
            require(
                hashed.isNotBlank() &&
                    !hashed.contains('/') &&
                    !hashed.contains('\\') &&
                    !hashed.contains('\u0000') &&
                    hashed != "." &&
                    hashed != "..",
            ) {
                "Invalid cache filename produced by md5Hex32: $hashed"
            }
        }
    }

    /** Returns cached or freshly fetched text; invokes [fallback] when network fetch fails. */
    suspend fun readText(fallback: (() -> String)? = null): Result<String> = mutex.withLock {
        withContext(ioDispatcher) {
            val nowMs = clock()
            val memoryValue = inMemoryText
            if (memoryValue != null && isFresh(inMemoryCachedAtMs, nowMs)) {
                return@withContext Result.success(memoryValue)
            }

            val targetFile = File(cacheDir, cacheFileName)
            if (targetFile.isFile) {
                val diskTimestamp = targetFile.lastModified()
                if (isFresh(diskTimestamp, nowMs)) {
                    val diskText = try {
                        targetFile.readText(Charsets.UTF_8)
                    } catch (_: IOException) {
                        null
                    }
                    if (diskText != null) {
                        inMemoryText = diskText
                        inMemoryCachedAtMs = diskTimestamp
                        return@withContext Result.success(diskText)
                    }
                }
            }

            val fetchResult = httpFetcher.fetchBytes(sourceUrl)
            val fetched = fetchResult.getOrNull()
            if (fetched != null && fetched.statusCode in 200..299) {
                val text = fetched.bodyBytes.toString(Charsets.UTF_8)
                inMemoryText = text
                inMemoryCachedAtMs = nowMs
                try {
                    writeCacheAtomically(targetFile = targetFile, text = text, nowMs = nowMs)
                } catch (_: IOException) {
                    // Best-effort disk persistence; keep fetched text available in memory.
                }
                return@withContext Result.success(text)
            }

            val failure = fetchResult.exceptionOrNull()
                ?: IOException("HTTP ${fetched?.statusCode ?: -1} fetching $sourceUrl")
            if (fallback != null) {
                return@withContext try {
                    Result.success(fallback())
                } catch (e: CancellationException) {
                    throw e
                } catch (t: Throwable) {
                    Result.failure(t)
                }
            }
            Result.failure(failure)
        }
    }

    /** Evicts both in-memory and on-disk cached representations for [sourceUrl]. */
    suspend fun invalidate() {
        mutex.withLock {
            withContext(ioDispatcher) {
                inMemoryText = null
                inMemoryCachedAtMs = 0L
                val targetFile = File(cacheDir, cacheFileName)
                if (targetFile.exists()) {
                    targetFile.delete()
                }
            }
        }
    }

    private fun isFresh(cachedAtMs: Long, nowMs: Long): Boolean {
        if (ttlMs <= 0L) return false
        val elapsed = nowMs - cachedAtMs
        return elapsed in 0L..ttlMs
    }

    private fun writeCacheAtomically(targetFile: File, text: String, nowMs: Long) {
        cacheDir.mkdirs()
        val tempFile = File(cacheDir, "$cacheFileName.tmp.${UUID.randomUUID()}")
        try {
            tempFile.writeText(text, Charsets.UTF_8)
            tempFile.setLastModified(nowMs)
            try {
                Files.move(
                    tempFile.toPath(),
                    targetFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE,
                )
            } catch (_: AtomicMoveNotSupportedException) {
                Files.move(
                    tempFile.toPath(),
                    targetFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                )
            }
            targetFile.setLastModified(nowMs)
        } finally {
            if (tempFile.exists()) {
                tempFile.delete()
            }
        }
    }
}
