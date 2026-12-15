package ai.id.vasperalabs.litebox.core.domain.catalog

import ai.id.vasperalabs.litebox.core.network.HttpFetchResult
import ai.id.vasperalabs.litebox.core.network.HttpFetcher
import java.io.File
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteCatalogLoaderTest {
    private val testDispatcher = StandardTestDispatcher()

    @Test
    fun fetchRemoteText_rejectsDisallowedRedirectAndMalformedStrictUtf8() = runTest(testDispatcher) {
        val loaderHttpRedirect = RemoteCatalogLoader(
            httpFetcher = FakeHttpFetcher(
                Result.success(
                    HttpFetchResult(
                        statusCode = 200,
                        finalUrl = "http://insecure.example/catalog.json",
                        bodyBytes = """{"ok":true}""".toByteArray(),
                        contentType = "application/json",
                    ),
                ),
            ),
            ioDispatcher = testDispatcher,
            defaultDispatcher = testDispatcher,
        )
        val redirectResult = loaderHttpRedirect.fetchRemoteText(
            url = "https://safe.example/catalog.json",
            forceNetwork = true,
            maxBytes = 4096L,
        )
        assertTrue(redirectResult.exceptionOrNull() is SecurityException)

        val malformedLoader = RemoteCatalogLoader(
            httpFetcher = FakeHttpFetcher(
                Result.success(
                    HttpFetchResult(
                        statusCode = 200,
                        finalUrl = "https://safe.example/script.user.js",
                        bodyBytes = byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x41),
                        contentType = "text/plain",
                    ),
                ),
            ),
            ioDispatcher = testDispatcher,
            defaultDispatcher = testDispatcher,
        )
        val strictResult = malformedLoader.fetchRemoteText(
            url = "https://safe.example/script.user.js",
            forceNetwork = true,
            maxBytes = 4096L,
            strictUtf8 = true,
        )
        assertTrue(strictResult.isFailure)
    }

    @Test
    fun loadWithBundledFallback_fallsBackCleanlyOnCustomFailureAndReportsReason() = runTest(testDispatcher) {
        val loader = RemoteCatalogLoader(
            httpFetcher = FakeHttpFetcher(Result.failure(IllegalStateException("offline"))),
            ioDispatcher = testDispatcher,
            defaultDispatcher = testDispatcher,
        )

        val result = loader.loadWithBundledFallback(
            readConfiguredUrl = { "https://custom.example/catalog.json" },
            normalizeConfiguredUrl = { it },
            forceNetwork = false,
            maxBytes = 4096L,
            parseRemote = { listOf(it) },
            loadBundledRaw = { "bundled" },
            parseBundled = { listOf(it) },
        )

        assertTrue(result is RemoteCatalogLoader.CatalogLoadResult.Loaded)
        val loaded = result as RemoteCatalogLoader.CatalogLoadResult.Loaded
        assertEquals(listOf("bundled"), loaded.items)
        assertEquals(false, loaded.usedCustomCatalog)
        assertTrue(loaded.fallbackReason is RemoteCatalogLoader.FallbackReason.CustomLoadFailed)
        assertEquals("offline", (loaded.fallbackReason as RemoteCatalogLoader.FallbackReason.CustomLoadFailed).reason)

        val directSuccess = RemoteCatalogLoader(
            httpFetcher = FakeHttpFetcher(
                Result.success(
                    HttpFetchResult(
                        statusCode = 200,
                        finalUrl = "https://custom.example/catalog.json",
                        bodyBytes = "remote-items".toByteArray(),
                        contentType = "application/json",
                    ),
                ),
            ),
            ioDispatcher = testDispatcher,
            defaultDispatcher = testDispatcher,
        ).loadWithBundledFallback(
            readConfiguredUrl = { "https://custom.example/catalog.json" },
            normalizeConfiguredUrl = { it },
            forceNetwork = true,
            maxBytes = 4096L,
            parseRemote = { listOf(it) },
            loadBundledRaw = { error("Should not read bundled") },
            parseBundled = { error("Should not parse bundled") },
        ) as RemoteCatalogLoader.CatalogLoadResult.Loaded

        assertEquals(listOf("remote-items"), directSuccess.items)
        assertTrue(directSuccess.usedCustomCatalog)
        assertNull(directSuccess.fallbackReason)
    }

    private class FakeHttpFetcher(
        private val result: Result<HttpFetchResult>,
    ) : HttpFetcher {
        override suspend fun fetchBytes(
            url: String,
            forceNetwork: Boolean,
            userAgent: String?,
            maxBytes: Long,
        ): Result<HttpFetchResult> = result

        override suspend fun downloadToFile(url: String, targetFile: File, maxBytes: Long): Result<Int> =
            Result.success(200)
    }
}
