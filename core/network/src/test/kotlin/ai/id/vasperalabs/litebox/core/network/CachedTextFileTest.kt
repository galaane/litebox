package ai.id.vasperalabs.litebox.core.network

import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import uniffi.litebox_core.urlCacheMd532
import java.io.File
import java.io.IOException

class CachedTextFileTest {
    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    @Test
    fun readText_threeTierCache_usesRealRustMd5FilenameAndRespectsTtl() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val cacheDir = tempFolder.newFolder("text-cache")
        val sourceUrl = "https://config.example.org/oauth-hosts.json"
        val ttlMs = 60_000L
        var nowMs = 1_700_000_000_000L
        var fetchCount = 0

        val fakeFetcher = object : HttpFetcher {
            override suspend fun fetchBytes(
                url: String,
                forceNetwork: Boolean,
                userAgent: String?,
                maxBytes: Long,
            ): Result<HttpFetchResult> {
                fetchCount += 1
                return Result.success(
                    HttpFetchResult(
                        statusCode = 200,
                        finalUrl = url,
                        bodyBytes = """{"fetch":$fetchCount}""".toByteArray(Charsets.UTF_8),
                        contentType = "application/json",
                    ),
                )
            }

            override suspend fun downloadToFile(
                url: String,
                targetFile: File,
                maxBytes: Long,
            ): Result<Int> = error("Unused in CachedTextFileTest")
        }

        val expectedFilename = urlCacheMd532(sourceUrl)
        assertTrue(expectedFilename.matches(Regex("^[0-9a-f]{32}$")))
        val expectedFile = File(cacheDir, expectedFilename)

        val firstCache = CachedTextFile(
            sourceUrl = sourceUrl,
            cacheDir = cacheDir,
            ttlMs = ttlMs,
            httpFetcher = fakeFetcher,
            md5Hex32 = ::urlCacheMd532,
            clock = { nowMs },
            ioDispatcher = dispatcher,
        )

        // Tier 3: network fetch populates disk + memory.
        val firstRead = firstCache.readText()
        assertEquals(Result.success("""{"fetch":1}"""), firstRead)
        assertEquals(1, fetchCount)
        assertTrue(expectedFile.isFile)
        assertEquals("""{"fetch":1}""", expectedFile.readText(Charsets.UTF_8))

        // Tier 1: second read within TTL hits memory without refetching.
        nowMs += 10_000L
        assertEquals(Result.success("""{"fetch":1}"""), firstCache.readText())
        assertEquals(1, fetchCount)

        // Tier 2: fresh instance on same directory within TTL hits disk without refetching.
        val secondInstance = CachedTextFile(
            sourceUrl = sourceUrl,
            cacheDir = cacheDir,
            ttlMs = ttlMs,
            httpFetcher = fakeFetcher,
            md5Hex32 = ::urlCacheMd532,
            clock = { nowMs },
            ioDispatcher = dispatcher,
        )
        assertEquals(Result.success("""{"fetch":1}"""), secondInstance.readText())
        assertEquals(1, fetchCount)

        // Past TTL: refetches from network and updates disk file.
        nowMs += ttlMs + 1_000L
        assertEquals(Result.success("""{"fetch":2}"""), secondInstance.readText())
        assertEquals(2, fetchCount)
        assertEquals("""{"fetch":2}""", expectedFile.readText(Charsets.UTF_8))

        // Invalidate removes both memory and disk cache.
        secondInstance.invalidate()
        assertFalse(expectedFile.exists())
        assertEquals(Result.success("""{"fetch":3}"""), secondInstance.readText())
        assertEquals(3, fetchCount)
    }

    @Test
    fun readText_networkFailureWithFallback_returnsFallbackText() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val cacheDir = tempFolder.newFolder("fallback-cache")
        val sourceUrl = "https://config.example.org/failing.json"
        var returnHttp500 = false

        val failingFetcher = object : HttpFetcher {
            override suspend fun fetchBytes(
                url: String,
                forceNetwork: Boolean,
                userAgent: String?,
                maxBytes: Long,
            ): Result<HttpFetchResult> = if (returnHttp500) {
                Result.success(
                    HttpFetchResult(
                        statusCode = 500,
                        finalUrl = url,
                        bodyBytes = "Server Error".toByteArray(Charsets.UTF_8),
                        contentType = "text/plain",
                    ),
                )
            } else {
                Result.failure(IOException("offline"))
            }

            override suspend fun downloadToFile(
                url: String,
                targetFile: File,
                maxBytes: Long,
            ): Result<Int> = error("Unused")
        }

        val cached = CachedTextFile(
            sourceUrl = sourceUrl,
            cacheDir = cacheDir,
            ttlMs = 60_000L,
            httpFetcher = failingFetcher,
            md5Hex32 = ::urlCacheMd532,
            clock = { 1_700_000_000_000L },
            ioDispatcher = dispatcher,
        )

        val withFallback = cached.readText(fallback = { """{"hosts":[]}""" })
        assertEquals(Result.success("""{"hosts":[]}"""), withFallback)
        val expectedFile = File(cacheDir, urlCacheMd532(sourceUrl))
        assertFalse(expectedFile.exists())

        returnHttp500 = true
        val httpErrorWithFallback = cached.readText(fallback = { """{"hosts":["fallback"]}""" })
        assertEquals(Result.success("""{"hosts":["fallback"]}"""), httpErrorWithFallback)
        assertFalse(expectedFile.exists())

        val withoutFallback = cached.readText()
        assertTrue(withoutFallback.isFailure)
    }

    @Test
    fun readText_unwritableCacheDir_returnsFetchedTextWithoutThrowing() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val blockedCacheDir = tempFolder.newFile("not-a-directory")
        val sourceUrl = "https://config.example.org/unwritable.json"
        var fetchCount = 0

        val fetcher = object : HttpFetcher {
            override suspend fun fetchBytes(
                url: String,
                forceNetwork: Boolean,
                userAgent: String?,
                maxBytes: Long,
            ): Result<HttpFetchResult> {
                fetchCount += 1
                return Result.success(
                    HttpFetchResult(
                        statusCode = 200,
                        finalUrl = url,
                        bodyBytes = """{"ok":true}""".toByteArray(Charsets.UTF_8),
                        contentType = "application/json",
                    ),
                )
            }

            override suspend fun downloadToFile(
                url: String,
                targetFile: File,
                maxBytes: Long,
            ): Result<Int> = error("Unused")
        }

        val cached = CachedTextFile(
            sourceUrl = sourceUrl,
            cacheDir = blockedCacheDir,
            ttlMs = 60_000L,
            httpFetcher = fetcher,
            md5Hex32 = ::urlCacheMd532,
            clock = { 1_700_000_000_000L },
            ioDispatcher = dispatcher,
        )

        assertEquals(Result.success("""{"ok":true}"""), cached.readText())
        assertEquals(Result.success("""{"ok":true}"""), cached.readText())
        assertEquals(1, fetchCount)
    }
}
