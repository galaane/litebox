package ai.id.vasperalabs.litebox.core.network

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

class OAuthHostsMatcherTest {
    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    private fun readBundledOAuthHostsJson(): String {
        val assetsDir = File(requireNotNull(System.getProperty("litebox.assetsDir")))
        return File(assetsDir, "oauth-hosts.json").readText(Charsets.UTF_8)
    }

    private fun noopFetcher(): HttpFetcher = object : HttpFetcher {
        override suspend fun fetchBytes(
            url: String,
            forceNetwork: Boolean,
            userAgent: String?,
            maxBytes: Long,
        ): Result<HttpFetchResult> = error("Unexpected network fetch for $url")

        override suspend fun downloadToFile(
            url: String,
            targetFile: File,
            maxBytes: Long,
        ): Result<Int> = error("Unexpected download")
    }

    @Test
    fun isOAuthUrl_bundledAsset_matchesExactHostCaseInsensitivelyAndRejectsSubdomains() = runTest {
        val matcher = OAuthHostsMatcher(
            bundledJsonProvider = ::readBundledOAuthHostsJson,
            cacheDir = tempFolder.newFolder("oauth-bundled"),
            httpFetcher = noopFetcher(),
            md5Hex32 = ::urlCacheMd532,
        )

        assertTrue(matcher.isOAuthUrl("https://ACCOUNTS.GOOGLE.COM/signin"))
        assertTrue(matcher.isOAuthUrl("https://accounts.google.com./signin"))
        assertTrue(matcher.isOAuthUrlCached("https://accounts.google.com./signin"))
        assertTrue(matcher.isOAuthHostCached("ACCOUNTS.GOOGLE.COM."))
        assertFalse(matcher.isOAuthHostCached("evil.accounts.google.com"))
        assertFalse(matcher.isOAuthHostCached(""))
        assertTrue(matcher.isOAuthUrl("https://github.com/login/oauth"))
        assertFalse(matcher.isOAuthUrl("https://evil.accounts.google.com/"))
        assertFalse(matcher.isOAuthUrl("not-a-url"))
    }

    @Test
    fun isOAuthUrl_customUrlAdditiveUnion_keepsBundledAndAddsCustomHosts() = runTest {
        val customUrl = "https://config.example.org/custom-oauth.json"
        val customFetcher = object : HttpFetcher {
            override suspend fun fetchBytes(
                url: String,
                forceNetwork: Boolean,
                userAgent: String?,
                maxBytes: Long,
            ): Result<HttpFetchResult> = Result.success(
                HttpFetchResult(
                    statusCode = 200,
                    finalUrl = url,
                    bodyBytes = """{"hosts":["sso.internal.example"]}""".toByteArray(Charsets.UTF_8),
                    contentType = "application/json",
                ),
            )

            override suspend fun downloadToFile(
                url: String,
                targetFile: File,
                maxBytes: Long,
            ): Result<Int> = error("Unused")
        }

        val matcher = OAuthHostsMatcher(
            bundledJsonProvider = ::readBundledOAuthHostsJson,
            cacheDir = tempFolder.newFolder("oauth-custom"),
            httpFetcher = customFetcher,
            customUrlProvider = { customUrl },
            md5Hex32 = ::urlCacheMd532,
        )

        assertTrue(matcher.isOAuthUrl("https://accounts.google.com/o"))
        assertTrue(matcher.isOAuthUrl("https://sso.internal.example/auth"))
        assertFalse(matcher.isOAuthUrl("https://sub.sso.internal.example/auth"))
    }

    @Test
    fun isOAuthUrl_customUrlFails_fallsBackTransparentlyToBundledBaseline() = runTest {
        var customUrl: String? = "https://config.example.org/broken-oauth.json"
        var returnMalformedJson = false
        val failingFetcher = object : HttpFetcher {
            override suspend fun fetchBytes(
                url: String,
                forceNetwork: Boolean,
                userAgent: String?,
                maxBytes: Long,
            ): Result<HttpFetchResult> = if (returnMalformedJson) {
                Result.success(
                    HttpFetchResult(
                        statusCode = 200,
                        finalUrl = url,
                        bodyBytes = """{"not_valid_json": """.toByteArray(Charsets.UTF_8),
                        contentType = "application/json",
                    ),
                )
            } else {
                Result.failure(IOException("network error"))
            }

            override suspend fun downloadToFile(
                url: String,
                targetFile: File,
                maxBytes: Long,
            ): Result<Int> = error("Unused")
        }

        val matcher = OAuthHostsMatcher(
            bundledJsonProvider = ::readBundledOAuthHostsJson,
            cacheDir = tempFolder.newFolder("oauth-fallback"),
            httpFetcher = failingFetcher,
            customUrlProvider = { customUrl },
            md5Hex32 = ::urlCacheMd532,
        )

        assertTrue(matcher.isOAuthUrl("https://accounts.google.com/o"))
        assertFalse(matcher.isOAuthUrl("https://sso.internal.example/auth"))

        returnMalformedJson = true
        customUrl = "https://config.example.org/malformed-oauth.json"
        matcher.reload()
        assertTrue(matcher.isOAuthUrl("https://github.com/login/oauth"))
    }

    @Test
    fun isOAuthUrl_nonLoopbackCleartextCustomUrl_rejectedAndLoopbackAllowed() = runTest {
        val fetchedUrls = mutableListOf<String>()
        val recordingFetcher = object : HttpFetcher {
            override suspend fun fetchBytes(
                url: String,
                forceNetwork: Boolean,
                userAgent: String?,
                maxBytes: Long,
            ): Result<HttpFetchResult> {
                fetchedUrls += url
                return Result.success(
                    HttpFetchResult(
                        statusCode = 200,
                        finalUrl = url,
                        bodyBytes = """{"hosts":["loopback.oauth.example"]}""".toByteArray(Charsets.UTF_8),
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

        var customUrl = "http://insecure.example.org/oauth.json"
        val matcher = OAuthHostsMatcher(
            bundledJsonProvider = ::readBundledOAuthHostsJson,
            cacheDir = tempFolder.newFolder("oauth-scheme-guard"),
            httpFetcher = recordingFetcher,
            customUrlProvider = { customUrl },
            md5Hex32 = ::urlCacheMd532,
        )

        assertTrue(matcher.isOAuthUrl("https://accounts.google.com/o"))
        assertTrue(fetchedUrls.isEmpty())

        customUrl = "http://127.0.0.1:8080/oauth.json"
        matcher.reload()
        assertTrue(matcher.isOAuthUrl("https://loopback.oauth.example/auth"))
        assertTrue(fetchedUrls == listOf("http://127.0.0.1:8080/oauth.json"))
    }

    @Test
    fun isOAuthUrlCached_beforeAndAfterWarmUp_usesBundledFallbackThenCustomUnion() = runTest {
        var fetchCount = 0
        val customUrl = "https://config.example.org/custom-oauth.json"
        val countingFetcher = object : HttpFetcher {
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
                        bodyBytes = """{"hosts":["sso.internal.example"]}""".toByteArray(Charsets.UTF_8),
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

        val matcher = OAuthHostsMatcher(
            bundledJsonProvider = ::readBundledOAuthHostsJson,
            cacheDir = tempFolder.newFolder("oauth-warmup"),
            httpFetcher = countingFetcher,
            customUrlProvider = { customUrl },
            md5Hex32 = ::urlCacheMd532,
        )

        assertTrue(matcher.isOAuthUrlCached("https://accounts.google.com/o"))
        assertFalse(matcher.isOAuthUrlCached("https://sso.internal.example/auth"))
        assertEquals(0, fetchCount)

        matcher.warmUp()

        assertEquals(1, fetchCount)
        assertTrue(matcher.isOAuthUrlCached("https://accounts.google.com/o"))
        assertTrue(matcher.isOAuthUrlCached("https://sso.internal.example/auth"))
        assertFalse(matcher.isOAuthUrlCached("https://sub.sso.internal.example/auth"))
    }

    @Test
    fun isOAuthUrl_nullCacheDirIncognitoMode_keepsCustomInMemoryWithZeroDiskWrites() = runTest {
        val observedUnusedDir = tempFolder.newFolder("oauth-incognito-unused")
        var fetchCount = 0
        var md5Called = false
        val customUrl = "https://config.example.org/incognito-oauth.json"
        val customFetcher = object : HttpFetcher {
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
                        bodyBytes = """{"hosts":["incognito.sso.example"]}""".toByteArray(Charsets.UTF_8),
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

        val matcher = OAuthHostsMatcher(
            bundledJsonProvider = ::readBundledOAuthHostsJson,
            cacheDir = null,
            httpFetcher = customFetcher,
            customUrlProvider = { customUrl },
            md5Hex32 = {
                md5Called = true
                urlCacheMd532(it)
            },
        )

        matcher.warmUp()

        assertEquals(1, fetchCount)
        assertFalse(md5Called)
        assertTrue(matcher.isOAuthUrlCached("https://accounts.google.com/o"))
        assertTrue(matcher.isOAuthUrlCached("https://incognito.sso.example/auth"))
        assertTrue(matcher.isOAuthUrl("https://incognito.sso.example/auth"))
        assertEquals(1, fetchCount)
        assertTrue(observedUnusedDir.listFiles().orEmpty().isEmpty())
        assertTrue(tempFolder.root.walkTopDown().none { it.isFile })
    }

    @Test
    fun isOAuthUrlCached_nonHttpAndMalformedUrls_returnsFalse() {
        val matcher = OAuthHostsMatcher(
            bundledJsonProvider = ::readBundledOAuthHostsJson,
            cacheDir = null,
            httpFetcher = noopFetcher(),
            md5Hex32 = ::urlCacheMd532,
        )

        assertFalse(matcher.isOAuthUrlCached(""))
        assertFalse(matcher.isOAuthUrlCached("not-a-url"))
        assertFalse(matcher.isOAuthUrlCached("ftp://accounts.google.com"))
    }
}
