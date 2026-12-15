package ai.id.vasperalabs.litebox.workers

import ai.id.vasperalabs.litebox.assetTestHttpFetcher
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import uniffi.litebox_core.verifyFileChecksums
import uniffi.litebox_core.verifyMd5
import uniffi.litebox_core.verifySha256
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors

class AssetDownloadCoordinatorTest {
    @Rule
    @JvmField
    val tempFolder = TemporaryFolder()

    private val testDispatcher = StandardTestDispatcher()

    private val rustChecksumVerifier = object : ChecksumVerifier {
        override fun verifySha256(data: ByteArray, expectedHexLowercase: String): Boolean =
            uniffi.litebox_core.verifySha256(data, expectedHexLowercase)

        override fun verifyMd5(data: ByteArray, expectedHexLowercase: String): Boolean =
            uniffi.litebox_core.verifyMd5(data, expectedHexLowercase)

        override fun verifyFileChecksums(
            file: File,
            expectedSha256Hex: String?,
            expectedMd5Hex: String?,
        ): Boolean = uniffi.litebox_core.verifyFileChecksums(
            filePath = file.absolutePath,
            expectedSha256Hex = expectedSha256Hex,
            expectedMd5Hex = expectedMd5Hex,
        )
    }

    @Test
    fun downloadAssets_validSha256AndMd5_verifiesAndWritesAtomically() = runTest(testDispatcher) {
        val filesDir = tempFolder.newFolder("files-valid")
        val fontABytes = "font-a-binary-payload".toByteArray(Charsets.UTF_8)
        val fontBBytes = "font-b-binary-payload".toByteArray(Charsets.UTF_8)
        val indexUrl = "https://cdn.example.org/fonts/index.json"
        val indexJson = """
            {
              "assets": [
                {
                  "directory_name": "fonts",
                  "files": [
                    {
                      "url": "https://cdn.example.org/fonts/download?id=1",
                      "sha256": "${sha256Hex(fontABytes)}",
                      "filename": "FontA.ttf"
                    },
                    {
                      "url": "https://cdn.example.org/fonts/FontB.otf",
                      "md5": "${md5Hex(fontBBytes)}"
                    }
                  ]
                }
              ]
            }
        """.trimIndent()

        val fakeFetcher = assetTestHttpFetcher(
            jsonPayloads = mapOf(indexUrl to indexJson),
            filePayloads = mapOf(
                "https://cdn.example.org/fonts/download?id=1" to fontABytes,
                "https://cdn.example.org/fonts/FontB.otf" to fontBBytes,
            ),
        )
        val coordinator = AssetDownloadCoordinator(
            filesDir = filesDir,
            httpFetcher = fakeFetcher,
            checksumVerifier = rustChecksumVerifier,
            bundledAssetProvider = ::readBundledAsset,
            ioDispatcher = testDispatcher,
        )

        val outcome = coordinator.downloadAssets(assetsJsonUrl = indexUrl)

        assertEquals(SyncOutcome.Success, outcome)
        val fontsDir = File(filesDir, "fonts")
        assertArrayEquals(fontABytes, File(fontsDir, "FontA.ttf").readBytes())
        assertArrayEquals(fontBBytes, File(fontsDir, "FontB.otf").readBytes())
        assertTrue(fontsDir.listFiles()?.none { ".tmp." in it.name } == true)
    }

    @Test
    fun downloadAssets_checksumMismatch_deletesTempFileAndReturnsRetry() = runTest(testDispatcher) {
        val filesDir = tempFolder.newFolder("files-mismatch")
        val payload = "corrupted-or-tampered-bytes".toByteArray(Charsets.UTF_8)
        val shaIndexUrl = "https://cdn.example.org/bad-sha.json"
        val md5IndexUrl = "https://cdn.example.org/bad-md5.json"

        val fakeFetcher = assetTestHttpFetcher(
            jsonPayloads = mapOf(
                shaIndexUrl to """
                    {
                      "assets": [
                        {
                          "directory_name": "fonts",
                          "files": [
                            {
                              "url": "https://cdn.example.org/fonts/BadSha.ttf",
                              "sha256": "${"0".repeat(64)}",
                              "filename": "BadSha.ttf"
                            }
                          ]
                        }
                      ]
                    }
                """.trimIndent(),
                md5IndexUrl to """
                    {
                      "assets": [
                        {
                          "directory_name": "fonts",
                          "files": [
                            {
                              "url": "https://cdn.example.org/fonts/BadMd5.ttf",
                              "md5": "${"f".repeat(32)}",
                              "filename": "BadMd5.ttf"
                            }
                          ]
                        }
                      ]
                    }
                """.trimIndent(),
            ),
            filePayloads = mapOf(
                "https://cdn.example.org/fonts/BadSha.ttf" to payload,
                "https://cdn.example.org/fonts/BadMd5.ttf" to payload,
            ),
        )
        val coordinator = AssetDownloadCoordinator(
            filesDir = filesDir,
            httpFetcher = fakeFetcher,
            checksumVerifier = rustChecksumVerifier,
            bundledAssetProvider = ::readBundledAsset,
            ioDispatcher = testDispatcher,
        )

        val shaRetry = coordinator.downloadAssets(assetsJsonUrl = shaIndexUrl)
        assertTrue(shaRetry is SyncOutcome.Retry)
        val fontsDir = File(filesDir, "fonts")
        assertFalse(File(fontsDir, "BadSha.ttf").exists())
        assertTrue(fontsDir.listFiles()?.none { ".tmp." in it.name } ?: true)

        val md5Retry = coordinator.downloadAssets(assetsJsonUrl = md5IndexUrl)
        assertTrue(md5Retry is SyncOutcome.Retry)
        assertFalse(File(fontsDir, "BadMd5.ttf").exists())
        assertTrue(fontsDir.listFiles()?.none { ".tmp." in it.name } ?: true)
    }

    @Test
    fun downloadAssets_nullChecksumHttps_allowsDownloadAndSkipsExistingFile() = runTest(testDispatcher) {
        val filesDir = tempFolder.newFolder("files-bundled")
        val fontsDir = File(filesDir, "fonts").apply { mkdirs() }
        val existingInter = File(fontsDir, "Inter-Regular.ttf")
        val existingContent = "already-present-inter-font".toByteArray(Charsets.UTF_8)
        existingInter.writeBytes(existingContent)

        val liberationUrl = "https://cdn.jsdelivr.net/gh/liberationfonts/liberation-fonts@2.1.5/src/LiberationSerif-Regular.ttf"
        val liberationBytes = "downloaded-liberation-serif".toByteArray(Charsets.UTF_8)
        val fakeFetcher = assetTestHttpFetcher(
            jsonPayloads = emptyMap(),
            filePayloads = mapOf(liberationUrl to liberationBytes),
        )
        val coordinator = AssetDownloadCoordinator(
            filesDir = filesDir,
            httpFetcher = fakeFetcher,
            checksumVerifier = rustChecksumVerifier,
            bundledAssetProvider = ::readBundledAsset,
            ioDispatcher = testDispatcher,
        )

        val outcome = coordinator.downloadAssets(bundledAssetPath = "fonts/v1/index.json")

        assertEquals(SyncOutcome.Success, outcome)
        assertEquals(listOf(liberationUrl), fakeFetcher.downloadedUrls)
        assertArrayEquals(existingContent, existingInter.readBytes())
        assertArrayEquals(liberationBytes, File(fontsDir, "LiberationSerif-Regular.ttf").readBytes())
    }

    @Test
    fun downloadAssets_pathTraversalAndCleartextHttp_rejectsUnsafeTargetsAndAllowsLoopback() = runTest(testDispatcher) {
        val unsafePayloads = listOf(
            """{"assets":[{"directory_name":"fonts","files":[{"url":"https://cdn.example.org/a.ttf","filename":"../evil"}]}]}""",
            """{"assets":[{"directory_name":"fonts","files":[{"url":"https://cdn.example.org/a.ttf","filename":"dir/sub"}]}]}""",
            """{"assets":[{"directory_name":"fonts","files":[{"url":"https://cdn.example.org/a.ttf","filename":".hidden"}]}]}""",
            """{"assets":[{"directory_name":"../evil","files":[{"url":"https://cdn.example.org/a.ttf","filename":"a.ttf"}]}]}""",
            """{"assets":[{"directory_name":"dir/sub","files":[{"url":"https://cdn.example.org/a.ttf","filename":"a.ttf"}]}]}""",
            """{"assets":[{"directory_name":".hidden","files":[{"url":"https://cdn.example.org/a.ttf","filename":"a.ttf"}]}]}""",
            """{"assets":[{"directory_name":"fonts","files":[{"url":"http://remote.example/a.ttf","filename":"a.ttf"}]}]}""",
        )

        unsafePayloads.forEachIndexed { index, json ->
            val filesDir = tempFolder.newFolder("files-unsafe-$index")
            val indexUrl = "https://config.example.org/unsafe-$index.json"
            val fakeFetcher = assetTestHttpFetcher(
                jsonPayloads = mapOf(indexUrl to json),
                filePayloads = emptyMap(),
            )
            val coordinator = AssetDownloadCoordinator(
                filesDir = filesDir,
                httpFetcher = fakeFetcher,
                checksumVerifier = rustChecksumVerifier,
                bundledAssetProvider = ::readBundledAsset,
                ioDispatcher = testDispatcher,
            )

            val outcome = coordinator.downloadAssets(assetsJsonUrl = indexUrl)
            assertTrue("Expected Failure for payload #$index: $json", outcome is SyncOutcome.Failure)
            assertTrue("Expected no downloads for payload #$index", fakeFetcher.downloadedUrls.isEmpty())
            assertTrue(filesDir.listFiles()?.isEmpty() == true)
        }

        // Loopback cleartext HTTP is explicitly permitted for local testing.
        val loopbackDir = tempFolder.newFolder("files-loopback")
        val loopbackIndexUrl = "http://127.0.0.1:8080/index.json"
        val loopbackAssetUrl = "http://127.0.0.1:8080/a.ttf"
        val localhostAssetUrl = "http://localhost:8080/b.ttf"
        val loopbackBytes = "loopback-font-bytes".toByteArray(Charsets.UTF_8)
        val localhostBytes = "localhost-font-bytes".toByteArray(Charsets.UTF_8)
        val loopbackFetcher = assetTestHttpFetcher(
            jsonPayloads = mapOf(
                loopbackIndexUrl to """{"assets":[{"directory_name":"fonts","files":[{"url":"$loopbackAssetUrl","filename":"a.ttf"},{"url":"$localhostAssetUrl","filename":"b.ttf"}]}]}""",
            ),
            filePayloads = mapOf(
                loopbackAssetUrl to loopbackBytes,
                localhostAssetUrl to localhostBytes,
            ),
        )
        val loopbackCoordinator = AssetDownloadCoordinator(
            filesDir = loopbackDir,
            httpFetcher = loopbackFetcher,
            checksumVerifier = rustChecksumVerifier,
            bundledAssetProvider = ::readBundledAsset,
            ioDispatcher = testDispatcher,
        )

        val loopbackOutcome = loopbackCoordinator.downloadAssets(assetsJsonUrl = loopbackIndexUrl)
        assertEquals(SyncOutcome.Success, loopbackOutcome)
        assertArrayEquals(loopbackBytes, File(loopbackDir, "fonts/a.ttf").readBytes())
        assertArrayEquals(localhostBytes, File(loopbackDir, "fonts/b.ttf").readBytes())
    }

    @Test
    fun downloadAssets_targetResolutionRunsOnIoDispatcher_notCallerDispatcher() {
        val callerExecutor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "asset-caller-thread") }
        val ioExecutor = Executors.newSingleThreadExecutor { runnable -> Thread(runnable, "asset-io-thread") }
        val callerDispatcher = callerExecutor.asCoroutineDispatcher()
        val ioDispatcher = ioExecutor.asCoroutineDispatcher()
        try {
            val ioThread = runBlocking(ioDispatcher) { Thread.currentThread() }
            val baseDir = tempFolder.newFolder("files-dispatcher")
            val recordedCanonicalThreads = CopyOnWriteArrayList<Thread>()
            val trackingFilesDir = object : File(baseDir.absolutePath) {
                override fun getCanonicalFile(): File {
                    recordedCanonicalThreads += Thread.currentThread()
                    return super.getCanonicalFile()
                }
            }
            val validIndexUrl = "https://cdn.example.org/valid-dispatch.json"
            val invalidIndexUrl = "https://cdn.example.org/invalid-dispatch.json"
            val fontUrl = "https://cdn.example.org/fonts/Dispatch.ttf"
            val fontBytes = "dispatch-font-bytes".toByteArray(Charsets.UTF_8)
            val fakeFetcher = assetTestHttpFetcher(
                jsonPayloads = mapOf(
                    validIndexUrl to """{"assets":[{"directory_name":"fonts","files":[{"url":"$fontUrl","filename":"Dispatch.ttf"}]}]}""",
                    invalidIndexUrl to """{"assets":[{"directory_name":"fonts","files":[{"url":"$fontUrl","filename":"../escape.ttf"}]}]}""",
                ),
                filePayloads = mapOf(fontUrl to fontBytes),
            )
            val coordinator = AssetDownloadCoordinator(
                filesDir = trackingFilesDir,
                httpFetcher = fakeFetcher,
                checksumVerifier = rustChecksumVerifier,
                bundledAssetProvider = ::readBundledAsset,
                ioDispatcher = ioDispatcher,
            )

            val validOutcome = runBlocking(callerDispatcher) {
                coordinator.downloadAssets(assetsJsonUrl = validIndexUrl)
            }
            assertEquals(SyncOutcome.Success, validOutcome)
            assertTrue(recordedCanonicalThreads.isNotEmpty())
            assertTrue(
                "Expected canonicalFile calls strictly on $ioThread, got $recordedCanonicalThreads",
                recordedCanonicalThreads.all { it === ioThread },
            )

            recordedCanonicalThreads.clear()
            fakeFetcher.downloadedUrls.clear()

            val invalidOutcome = runBlocking(callerDispatcher) {
                coordinator.downloadAssets(assetsJsonUrl = invalidIndexUrl)
            }
            assertTrue("Expected Failure for invalid manifest, got $invalidOutcome", invalidOutcome is SyncOutcome.Failure)
            assertTrue("Expected no network downloads on invalid manifest", fakeFetcher.downloadedUrls.isEmpty())
            assertTrue(recordedCanonicalThreads.isNotEmpty())
            assertTrue(
                "Expected canonicalFile calls strictly on $ioThread, got $recordedCanonicalThreads",
                recordedCanonicalThreads.all { it === ioThread },
            )
        } finally {
            callerExecutor.shutdownNow()
            ioExecutor.shutdownNow()
        }
    }

    private fun readBundledAsset(path: String): String {
        val assetsDir = File(requireNotNull(System.getProperty("litebox.assetsDir")))
        return File(assetsDir, path).readText(Charsets.UTF_8)
    }

    private fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun md5Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }
}
