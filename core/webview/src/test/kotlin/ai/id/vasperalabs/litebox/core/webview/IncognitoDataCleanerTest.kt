package ai.id.vasperalabs.litebox.core.webview

import ai.id.vasperalabs.litebox.core.model.Sandbox
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class IncognitoDataCleanerTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun sweepStaleIncognitoStorageSync_deletesIncognitoDirsAndPreservesNormalAndColoredSandboxes() {
        val root = tempFolder.newFolder("app-root")
        val dataDir = File(root, "data").apply { mkdirs() }
        val cacheDir = File(root, "cache").apply { mkdirs() }

        val incognitoWebViewDir = File(dataDir, IncognitoDataCleaner.INCOGNITO_WEBVIEW_DIR_NAME).apply { mkdirs() }
        File(incognitoWebViewDir, "Cookies").writeText("secret-cookie")

        val normalWebViewDir = File(dataDir, "app_webview").apply { mkdirs() }
        val normalCookieFile = File(normalWebViewDir, "Cookies").apply { writeText("normal-cookie") }

        val incognitoCacheDir = File(
            cacheDir,
            "${IncognitoDataCleaner.INCOGNITO_CACHE_SANDBOXES_DIR}/${IncognitoDataCleaner.INCOGNITO_CACHE_SUFFIX_DIR}",
        ).apply { mkdirs() }
        val incognitoDownloadsDir = File(
            incognitoCacheDir,
            IncognitoDataCleaner.INCOGNITO_DOWNLOADS_DIR_NAME,
        ).apply { mkdirs() }
        File(incognitoCacheDir, "Cache_Data").writeText("cached")
        File(incognitoDownloadsDir, "secret.pdf").writeText("pdf-bytes")

        val oauthHostsCache = File(cacheDir, "oauth_hosts_cache").apply { mkdirs() }
        val oauthCacheFile = File(oauthHostsCache, "hosts.json").apply { writeText("[]") }

        val redSandboxCache = File(
            cacheDir,
            "${IncognitoDataCleaner.INCOGNITO_CACHE_SANDBOXES_DIR}/sandbox.red",
        ).apply { mkdirs() }
        val redCacheFile = File(redSandboxCache, "Cache_Data").apply { writeText("red-data") }

        IncognitoDataCleaner.sweepStaleIncognitoStorageSync(dataDir = dataDir, cacheDir = cacheDir)

        assertFalse(incognitoWebViewDir.exists())
        assertFalse(incognitoCacheDir.exists())
        assertFalse(incognitoDownloadsDir.exists())

        assertTrue(normalCookieFile.exists())
        assertEquals("normal-cookie", normalCookieFile.readText())
        assertTrue(oauthCacheFile.exists())
        assertEquals("[]", oauthCacheFile.readText())
        assertTrue(redCacheFile.exists())
        assertEquals("red-data", redCacheFile.readText())
    }

    @Test
    fun sweepStaleIncognitoStorageSync_removesSymlinksWithoutDeletingExternalTargetContents() {
        val root = tempFolder.newFolder("symlink-root")
        val dataDir = File(root, "data").apply { mkdirs() }
        val cacheDir = File(root, "cache").apply { mkdirs() }

        val externalVictimDir = File(root, "external_victim").apply { mkdirs() }
        val victimFile = File(externalVictimDir, "do-not-delete.txt").apply { writeText("important") }

        val incognitoWebViewDir = File(dataDir, IncognitoDataCleaner.INCOGNITO_WEBVIEW_DIR_NAME).apply { mkdirs() }
        val dataSymlink = File(incognitoWebViewDir, "escaped_dir").toPath()
        Files.createSymbolicLink(dataSymlink, externalVictimDir.toPath())

        val incognitoDownloadsDir = File(
            cacheDir,
            "${IncognitoDataCleaner.INCOGNITO_CACHE_SANDBOXES_DIR}/" +
                "${IncognitoDataCleaner.INCOGNITO_CACHE_SUFFIX_DIR}/" +
                IncognitoDataCleaner.INCOGNITO_DOWNLOADS_DIR_NAME,
        ).apply { mkdirs() }
        val cacheSymlink = File(incognitoDownloadsDir, "escaped_cache").toPath()
        Files.createSymbolicLink(cacheSymlink, externalVictimDir.toPath())

        IncognitoDataCleaner.sweepStaleIncognitoStorageSync(dataDir = dataDir, cacheDir = cacheDir)

        assertFalse(Files.exists(dataSymlink, java.nio.file.LinkOption.NOFOLLOW_LINKS))
        assertFalse(Files.exists(cacheSymlink, java.nio.file.LinkOption.NOFOLLOW_LINKS))
        assertFalse(incognitoWebViewDir.exists())
        assertFalse(incognitoDownloadsDir.parentFile?.exists() == true)
        assertTrue(externalVictimDir.exists())
        assertTrue(victimFile.exists())
        assertEquals("important", victimFile.readText())
    }

    @Test
    fun sweepStaleIncognitoStorageSync_unlinksTopLevelIncognitoSymlinksWithoutDeletingExternalTargets() {
        val root = tempFolder.newFolder("top-level-symlink-root")
        val dataDir = File(root, "data").apply { mkdirs() }
        val cacheDir = File(root, "cache").apply { mkdirs() }

        val externalDataTarget = File(root, "external_data_target").apply { mkdirs() }
        val externalDataFile = File(externalDataTarget, "keep-data.txt").apply { writeText("keep-data") }

        val externalCacheTarget = File(root, "external_cache_target").apply { mkdirs() }
        val externalCacheFile = File(externalCacheTarget, "keep-cache.txt").apply { writeText("keep-cache") }

        val topLevelWebViewLink = File(dataDir, IncognitoDataCleaner.INCOGNITO_WEBVIEW_DIR_NAME).toPath()
        Files.createSymbolicLink(topLevelWebViewLink, externalDataTarget.toPath())

        val sandboxesDir = File(cacheDir, IncognitoDataCleaner.INCOGNITO_CACHE_SANDBOXES_DIR).apply { mkdirs() }
        val redSandboxFile = File(sandboxesDir, "sandbox.red/keep.txt").apply {
            parentFile?.mkdirs()
            writeText("keep-red")
        }
        val topLevelCacheLink = File(sandboxesDir, IncognitoDataCleaner.INCOGNITO_CACHE_SUFFIX_DIR).toPath()
        Files.createSymbolicLink(topLevelCacheLink, externalCacheTarget.toPath())

        IncognitoDataCleaner.sweepStaleIncognitoStorageSync(dataDir = dataDir, cacheDir = cacheDir)

        assertFalse(Files.exists(topLevelWebViewLink, java.nio.file.LinkOption.NOFOLLOW_LINKS))
        assertFalse(Files.exists(topLevelCacheLink, java.nio.file.LinkOption.NOFOLLOW_LINKS))
        assertTrue(externalDataFile.exists())
        assertEquals("keep-data", externalDataFile.readText())
        assertTrue(externalCacheFile.exists())
        assertEquals("keep-cache", externalCacheFile.readText())
        assertTrue(redSandboxFile.exists())
        assertEquals("keep-red", redSandboxFile.readText())
    }

    @Test
    fun sweepStaleIncognitoStorageSync_refusesSymlinkedSandboxesParent() {
        val root = tempFolder.newFolder("symlink-parent-root")
        val dataDir = File(root, "data").apply { mkdirs() }
        val cacheDir = File(root, "cache").apply { mkdirs() }
        val externalDir = File(root, "external_sandboxes").apply { mkdirs() }
        val externalIncognito = File(externalDir, IncognitoDataCleaner.INCOGNITO_CACHE_SUFFIX_DIR).apply { mkdirs() }
        val externalFile = File(externalIncognito, "untouched.txt").apply { writeText("untouched") }

        val sandboxesSymlink = File(cacheDir, IncognitoDataCleaner.INCOGNITO_CACHE_SANDBOXES_DIR).toPath()
        Files.createSymbolicLink(sandboxesSymlink, externalDir.toPath())

        IncognitoDataCleaner.sweepStaleIncognitoStorageSync(dataDir = dataDir, cacheDir = cacheDir)

        assertTrue(Files.isSymbolicLink(sandboxesSymlink))
        assertTrue(externalFile.exists())
        assertEquals("untouched", externalFile.readText())
    }

    @Test
    fun deleteRecursivelySafely_refusesTargetsOutsideAllowedParent() {
        val root = tempFolder.newFolder("bounds-root")
        val allowedParent = File(root, "allowed").apply { mkdirs() }
        val sibling = File(root, "allowed_sibling").apply { mkdirs() }
        val siblingFile = File(sibling, "keep.txt").apply { writeText("keep") }

        assertFalse(IncognitoDataCleaner.deleteRecursivelySafely(allowedParent, allowedParent))
        assertFalse(IncognitoDataCleaner.deleteRecursivelySafely(sibling, allowedParent))
        assertTrue(siblingFile.exists())
    }

    @Test
    fun sweepStaleEphemeralColoredSandboxSync_wipesOnlyTargetColoredPartitionAndDownloads() {
        val root = tempFolder.newFolder("colored-ephemeral-root")
        val dataDir = File(root, "data").apply { mkdirs() }
        val cacheDir = File(root, "cache").apply { mkdirs() }

        val mainWebView = File(dataDir, "app_webview/Cookies").apply {
            parentFile?.mkdirs()
            writeText("main-cookie")
        }
        val redWebView = File(dataDir, "app_webview_sandbox.red/Cookies").apply {
            parentFile?.mkdirs()
            writeText("red-cookie")
        }
        val blueWebView = File(dataDir, "app_webview_sandbox.blue/Cookies").apply {
            parentFile?.mkdirs()
            writeText("blue-cookie")
        }

        val redSandboxCache = File(cacheDir, "sandboxes/sandbox.red/Cache_Data").apply {
            parentFile?.mkdirs()
            writeText("red-cache")
        }
        val blueSandboxCache = File(cacheDir, "sandboxes/sandbox.blue/Cache_Data").apply {
            parentFile?.mkdirs()
            writeText("blue-cache")
        }
        val redDownloads = File(cacheDir, "ephemeral_downloads/sandbox_red/secret.pdf").apply {
            parentFile?.mkdirs()
            writeText("red-pdf")
        }
        val workDownloads = File(cacheDir, "ephemeral_downloads/profile_work/keep.pdf").apply {
            parentFile?.mkdirs()
            writeText("work-pdf")
        }

        // DEFAULT must never wipe :main
        IncognitoDataCleaner.sweepStaleEphemeralColoredSandboxSync(dataDir, cacheDir, Sandbox.DEFAULT)
        assertTrue(mainWebView.exists())

        IncognitoDataCleaner.sweepStaleEphemeralColoredSandboxSync(dataDir, cacheDir, Sandbox.RED)

        assertFalse(redWebView.parentFile!!.exists())
        assertFalse(redSandboxCache.parentFile!!.exists())
        assertFalse(redDownloads.parentFile!!.exists())

        assertTrue(mainWebView.exists())
        assertTrue(blueWebView.exists())
        assertTrue(blueSandboxCache.exists())
        assertTrue(workDownloads.exists())
    }

    @Test
    fun clearEphemeralDownloadsDir_removesTargetDirSafelyAndPreservesSiblingsAndSymlinkTargets() {
        val root = tempFolder.newFolder("ephemeral-dl-root")
        val cacheDir = File(root, "cache").apply { mkdirs() }
        val externalTarget = File(root, "external_keep").apply { mkdirs() }
        val externalFile = File(externalTarget, "keep.txt").apply { writeText("keep") }

        val workDir = File(cacheDir, "ephemeral_downloads/profile_work").apply { mkdirs() }
        File(workDir, "temp.bin").writeText("tmp")
        Files.createSymbolicLink(File(workDir, "link_out").toPath(), externalTarget.toPath())

        val bankingFile = File(cacheDir, "ephemeral_downloads/profile_banking/statement.pdf").apply {
            parentFile?.mkdirs()
            writeText("bank")
        }

        IncognitoDataCleaner.clearEphemeralDownloadsDir(cacheDir, "profile.work")

        assertFalse(workDir.exists())
        assertTrue(bankingFile.exists())
        assertTrue(externalFile.exists())
        assertEquals("keep", externalFile.readText())
    }
}
