package ai.id.vasperalabs.litebox.admin

import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.feature.admin.SandboxProcessInfo
import ai.id.vasperalabs.litebox.feature.admin.SandboxReapReport
import ai.id.vasperalabs.litebox.routing.ProcessTerminationResult
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.coroutines.CoroutineContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.nio.file.Files

class WebDataCleanerPolicyTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun resolveColoredSandboxCacheTargets_returns20CanonicalDirsInsideCacheDir() {
        val root = tempFolder.newFolder("cache-root")
        val cacheDir = File(root, "cache").apply { mkdirs() }
        val outsideDir = File(root, "outside").apply { mkdirs() }

        val targets = AndroidWebDataCleanerGateway.resolveColoredSandboxCacheTargets(cacheDir)
        assertEquals(20, targets.size)

        val canonicalCacheDir = cacheDir.canonicalFile
        val canonicalSandboxesDir = File(canonicalCacheDir, "sandboxes").canonicalFile
        val expectedSuffixes = Sandbox.entries.filter { it.colorName != null }.map { it.suffix }.toSet()
        assertEquals(20, expectedSuffixes.size)

        assertEquals(expectedSuffixes, targets.map { it.name }.toSet())
        for (target in targets) {
            assertEquals(canonicalSandboxesDir, target.parentFile)
            assertTrue(AndroidWebDataCleanerGateway.isStrictlyInside(target, cacheDir))
            assertFalse(target.name.isEmpty())
            assertFalse(target.name == Sandbox.INCOGNITO.suffix)
        }

        // Reject traversal & equal path
        assertFalse(AndroidWebDataCleanerGateway.isStrictlyInside(cacheDir, cacheDir))
        assertFalse(AndroidWebDataCleanerGateway.isStrictlyInside(File(cacheDir, "../outside"), cacheDir))

        // Reject symlink escape pointing outside cacheDir
        val sandboxesDir = File(cacheDir, "sandboxes").apply { mkdirs() }
        val symlinkEscape = File(sandboxesDir, Sandbox.BLUE.suffix)
        Files.createSymbolicLink(symlinkEscape.toPath(), outsideDir.toPath())

        assertFalse(AndroidWebDataCleanerGateway.isStrictlyInside(symlinkEscape, cacheDir))
        val targetsWithSymlink = AndroidWebDataCleanerGateway.resolveColoredSandboxCacheTargets(cacheDir)
        assertFalse(targetsWithSymlink.any { it == symlinkEscape.canonicalFile || it.name == Sandbox.BLUE.suffix })
        assertEquals(19, targetsWithSymlink.size)
    }

    @Test
    fun resolveColoredSandboxWebViewTargets_returns20CanonicalAppWebViewDirsAndNeverMain() {
        val root = tempFolder.newFolder("data-root")
        val dataDir = File(root, "data").apply { mkdirs() }
        val mainWebViewDir = File(dataDir, "app_webview").apply { mkdirs() }
        val outsideDir = File(root, "outside").apply { mkdirs() }

        val targets = AndroidWebDataCleanerGateway.resolveColoredSandboxWebViewTargets(dataDir)
        assertEquals(20, targets.size)

        val canonicalDataDir = dataDir.canonicalFile
        val expectedNames = Sandbox.entries
            .filter { it.colorName != null }
            .map { "app_webview_${it.suffix}" }
            .toSet()

        assertEquals(expectedNames, targets.map { it.name }.toSet())
        for (target in targets) {
            assertEquals(canonicalDataDir, target.parentFile)
            assertTrue(AndroidWebDataCleanerGateway.isStrictlyInside(target, dataDir))
            assertFalse(target == mainWebViewDir.canonicalFile)
            assertFalse(target.name == "app_webview")
            assertFalse(target.name == "app_webview_incognito")
        }

        // Reject symlink inside dataDir pointing to :main's app_webview or outsideDir
        val symlinkToMain = File(dataDir, "app_webview_${Sandbox.RED.suffix}")
        Files.createSymbolicLink(symlinkToMain.toPath(), mainWebViewDir.toPath())
        val symlinkToOutside = File(dataDir, "app_webview_${Sandbox.GREEN.suffix}")
        Files.createSymbolicLink(symlinkToOutside.toPath(), outsideDir.toPath())

        val filteredTargets = AndroidWebDataCleanerGateway.resolveColoredSandboxWebViewTargets(dataDir)
        assertEquals(18, filteredTargets.size)
        assertFalse(filteredTargets.any { it.name == "app_webview" })
        assertFalse(filteredTargets.any { it.name == "app_webview_${Sandbox.RED.suffix}" })
        assertFalse(filteredTargets.any { it.name == "app_webview_${Sandbox.GREEN.suffix}" })
    }

    @Test
    fun deleteCacheAndComputeSize_clearsMainAndColoredSandboxCachesWithoutTouchingDatabases() {
        val dataDir = tempFolder.newFolder("app-data")
        val cacheDir = File(dataDir, "cache").apply { mkdirs() }

        val oauthFile = File(File(cacheDir, "oauth_hosts_cache").apply { mkdirs() }, "hosts.json").apply {
            writeBytes(ByteArray(120))
        }
        val coilFile = File(File(cacheDir, "coil_cache").apply { mkdirs() }, "img.bin").apply {
            writeBytes(ByteArray(300))
        }
        val httpFile = File(File(cacheDir, "http_cache").apply { mkdirs() }, "resp.0").apply {
            writeBytes(ByteArray(80))
        }
        val blueCacheFile = File(File(cacheDir, "sandboxes/${Sandbox.BLUE.suffix}").apply { mkdirs() }, "file.bin").apply {
            writeBytes(ByteArray(500))
        }

        val mainWebViewFile = File(File(dataDir, "app_webview").apply { mkdirs() }, "Cookies").apply {
            writeBytes(ByteArray(64))
        }
        val blueWebViewFile = File(File(dataDir, "app_webview_${Sandbox.BLUE.suffix}").apply { mkdirs() }, "Cookies").apply {
            writeBytes(ByteArray(128))
        }
        val dbFile = File(File(dataDir, "databases").apply { mkdirs() }, "litebox.db").apply {
            writeBytes(ByteArray(1024))
        }

        assertEquals(1000L, AndroidWebDataCleanerGateway.computeDirectoryBytes(cacheDir))

        AndroidWebDataCleanerGateway.clearGlobalCacheDirectories(cacheDir)

        assertFalse(oauthFile.exists())
        assertFalse(coilFile.exists())
        assertFalse(httpFile.exists())
        assertFalse(blueCacheFile.exists())
        assertEquals(0L, AndroidWebDataCleanerGateway.computeDirectoryBytes(cacheDir))
        assertTrue(mainWebViewFile.exists())
        assertTrue(blueWebViewFile.exists())
        assertTrue(dbFile.exists())

        AndroidWebDataCleanerGateway.clearColoredSandboxWebViewDirs(dataDir)

        assertFalse(blueWebViewFile.exists())
        assertFalse(File(dataDir, "app_webview_${Sandbox.BLUE.suffix}").exists())
        assertTrue(mainWebViewFile.exists())
        assertTrue(dbFile.exists())
    }

    @Test
    fun sandboxRuntimeHelpers_clearColoredAndMainCachesWithoutDeletingMainAppWebViewOrDatabases() {
        val dataDir = tempFolder.newFolder("sandbox-runtime-data")
        val cacheDir = File(dataDir, "cache").apply { mkdirs() }

        val mainWebViewCookies = File(File(dataDir, "app_webview").apply { mkdirs() }, "Cookies").apply {
            writeBytes(ByteArray(111))
        }
        val mainOauthFile = File(File(cacheDir, "oauth_hosts_cache").apply { mkdirs() }, "oauth.json").apply {
            writeBytes(ByteArray(22))
        }
        val blueWebViewCookies = File(File(dataDir, "app_webview_${Sandbox.BLUE.suffix}").apply { mkdirs() }, "Cookies").apply {
            writeBytes(ByteArray(333))
        }
        val blueCacheFile = File(File(cacheDir, "sandboxes/${Sandbox.BLUE.suffix}").apply { mkdirs() }, "cache.bin").apply {
            writeBytes(ByteArray(44))
        }
        val redCacheFile = File(File(cacheDir, "sandboxes/${Sandbox.RED.suffix}").apply { mkdirs() }, "cache.bin").apply {
            writeBytes(ByteArray(55))
        }
        val incognitoWebViewCookies = File(File(dataDir, "app_webview_incognito").apply { mkdirs() }, "Cookies").apply {
            writeBytes(ByteArray(77))
        }
        val incognitoCacheFile = File(File(cacheDir, "sandboxes/incognito").apply { mkdirs() }, "blob.tmp").apply {
            writeBytes(ByteArray(11))
        }
        val dbFile = File(File(dataDir, "databases").apply { mkdirs() }, "litebox.db").apply {
            writeBytes(ByteArray(999))
        }

        assertEquals(88L, AndroidSandboxRuntimeGateway.computeSandboxStorageBytes(dataDir, cacheDir, Sandbox.INCOGNITO))
        assertEquals(133L, AndroidSandboxRuntimeGateway.computeSandboxStorageBytes(dataDir, cacheDir, Sandbox.DEFAULT))
        assertEquals(377L, AndroidSandboxRuntimeGateway.computeSandboxStorageBytes(dataDir, cacheDir, Sandbox.BLUE))
        assertEquals(55L, AndroidSandboxRuntimeGateway.computeSandboxStorageBytes(dataDir, cacheDir, Sandbox.RED))

        // Clearing colored sandbox BLUE deletes only BLUE's WebView & cache dirs
        AndroidSandboxRuntimeGateway.clearIsolatedSandboxFiles(dataDir, cacheDir, Sandbox.BLUE)
        assertFalse(blueWebViewCookies.exists())
        assertFalse(blueCacheFile.exists())
        assertTrue(redCacheFile.exists())
        assertTrue(incognitoWebViewCookies.exists())
        assertTrue(incognitoCacheFile.exists())
        assertTrue(mainWebViewCookies.exists())
        assertTrue(mainOauthFile.exists())
        assertTrue(dbFile.exists())

        // Clearing DEFAULT clears :main caches while leaving app_webview, sandboxes/, and databases/ intact
        AndroidSandboxRuntimeGateway.clearDefaultMainCaches(cacheDir)
        assertFalse(mainOauthFile.exists())
        assertTrue(redCacheFile.exists())
        assertTrue(incognitoCacheFile.exists())
        assertTrue(mainWebViewCookies.exists())
        assertTrue(dbFile.exists())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun clearSandboxStorage_incognito_isolatesCleanupFromMainWebViewAndRejectsSymlinkEscapes() = runTest {
        val root = tempFolder.newFolder("incognito-isolation")
        val dataDir = File(root, "data").apply { mkdirs() }
        val cacheDir = File(root, "cache").apply { mkdirs() }
        val outsideDir = File(root, "outside").apply { mkdirs() }
        val outsideSecret = File(outsideDir, "secret.txt").apply { writeText("keep") }

        val mainWebViewCookies = File(File(dataDir, "app_webview").apply { mkdirs() }, "Cookies").apply {
            writeText("main-cookies")
        }
        val mainOauthFile = File(File(cacheDir, "oauth_hosts_cache").apply { mkdirs() }, "oauth.json").apply {
            writeText("{}")
        }
        val dbFile = File(File(dataDir, "databases").apply { mkdirs() }, "litebox.db").apply {
            writeText("sqlite")
        }

        val incognitoWebViewDir = File(dataDir, "app_webview_incognito").apply { mkdirs() }
        val incognitoCookies = File(incognitoWebViewDir, "Cookies").apply { writeText("incognito") }
        val incognitoCacheDir = File(cacheDir, "sandboxes/incognito").apply { mkdirs() }
        val incognitoCacheFile = File(incognitoCacheDir, "blob.tmp").apply { writeText("temp") }

        // Target resolution maps Sandbox.INCOGNITO to canonical app_webview_incognito and sandboxes/incognito
        assertEquals(
            incognitoWebViewDir.canonicalFile,
            AndroidWebDataCleanerGateway.resolveIsolatedSandboxWebViewTarget(dataDir, Sandbox.INCOGNITO),
        )
        assertEquals(
            incognitoCacheDir.canonicalFile,
            AndroidWebDataCleanerGateway.resolveIsolatedSandboxCacheTarget(cacheDir, Sandbox.INCOGNITO),
        )
        assertNull(AndroidWebDataCleanerGateway.resolveIsolatedSandboxWebViewTarget(dataDir, Sandbox.DEFAULT))
        assertNull(AndroidWebDataCleanerGateway.resolveIsolatedSandboxCacheTarget(cacheDir, Sandbox.DEFAULT))

        val terminatedSandboxes = mutableListOf<Sandbox>()
        val clearedActivitySandboxes = mutableListOf<Sandbox>()
        var defaultWebKitClearedCount = 0
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val gateway = AndroidSandboxRuntimeGateway(
            ioDispatcher = dispatcher,
            mainDispatcher = dispatcher,
            dataDirProvider = { dataDir },
            cacheDirProvider = { cacheDir },
            snapshotTasksFn = { emptyMap() },
            closeAllTasksFn = { 0 },
            closeSandboxTasksFn = { 0 },
            snapshotRunningProcessesFn = { emptyMap() },
            terminateIsolatedSandboxFn = { sandbox ->
                terminatedSandboxes.add(sandbox)
                ProcessTerminationResult.Terminated(listOf(42))
            },
            reapIdleSandboxesFn = { SandboxReapReport(emptyList()) },
            readLastActiveMsFn = { emptyMap() },
            clearSandboxActivityFn = { sandbox -> clearedActivitySandboxes.add(sandbox) },
            clearDefaultWebKitStateFn = { defaultWebKitClearedCount++ },
        )

        val result = gateway.clearSandboxStorage(Sandbox.INCOGNITO)
        assertTrue(result.isSuccess)
        assertEquals(listOf(Sandbox.INCOGNITO), terminatedSandboxes)
        assertEquals(listOf(Sandbox.INCOGNITO), clearedActivitySandboxes)
        assertEquals(0, defaultWebKitClearedCount)

        assertFalse(incognitoCookies.exists())
        assertFalse(incognitoWebViewDir.exists())
        assertFalse(incognitoCacheFile.exists())
        assertFalse(incognitoCacheDir.exists())
        assertTrue(mainWebViewCookies.exists())
        assertTrue(mainOauthFile.exists())
        assertTrue(dbFile.exists())

        // Symlink escape at app_webview_incognito -> app_webview or sandboxes/incognito -> outsideDir must be rejected
        Files.createSymbolicLink(incognitoWebViewDir.toPath(), File(dataDir, "app_webview").toPath())
        Files.createSymbolicLink(incognitoCacheDir.toPath(), outsideDir.toPath())

        assertNull(AndroidWebDataCleanerGateway.resolveIsolatedSandboxWebViewTarget(dataDir, Sandbox.INCOGNITO))
        assertNull(AndroidWebDataCleanerGateway.resolveIsolatedSandboxCacheTarget(cacheDir, Sandbox.INCOGNITO))

        val symlinkResult = gateway.clearSandboxStorage(Sandbox.INCOGNITO)
        assertTrue(symlinkResult.isSuccess)
        assertEquals(0, defaultWebKitClearedCount)
        assertTrue(mainWebViewCookies.exists())
        assertTrue(outsideSecret.exists())
        assertTrue(dbFile.exists())

        // Colored sandbox cleanup also avoids :main WebKit singletons; only Sandbox.DEFAULT clears them
        val redSandboxCacheFile = File(File(cacheDir, "sandboxes/${Sandbox.RED.suffix}").apply { mkdirs() }, "x.bin").apply {
            writeText("red")
        }
        assertTrue(gateway.clearSandboxStorage(Sandbox.RED).isSuccess)
        assertEquals(0, defaultWebKitClearedCount)
        assertFalse(redSandboxCacheFile.exists())
        assertTrue(mainWebViewCookies.exists())

        assertTrue(gateway.clearSandboxStorage(Sandbox.DEFAULT).isSuccess)
        assertEquals(1, defaultWebKitClearedCount)
        assertFalse(mainOauthFile.exists())
        assertTrue(mainWebViewCookies.exists())
        assertTrue(dbFile.exists())
    }

    @Test
    fun computeTotalCacheBytes_includesDistinctCodeCacheWithoutDoubleCountingNestedOrSymlinks() {
        val root = tempFolder.newFolder("code-cache-root")
        val cacheDir = File(root, "cache").apply { mkdirs() }
        val distinctCodeCacheDir = File(root, "code_cache").apply { mkdirs() }
        val nestedCodeCacheDir = File(cacheDir, "code_cache").apply { mkdirs() }
        val outsideDir = File(root, "outside").apply { mkdirs() }

        File(cacheDir, "http.bin").writeBytes(ByteArray(1_000))
        File(nestedCodeCacheDir, "shader.bin").writeBytes(ByteArray(200))
        File(distinctCodeCacheDir, "jit.bin").writeBytes(ByteArray(250))
        File(outsideDir, "secret.bin").writeBytes(ByteArray(500))

        // Distinct non-symlink codeCacheDir is summed alongside cacheDir (1000 + 200 + 250 = 1450)
        assertEquals(
            1_450L,
            AndroidWebDataCleanerGateway.computeTotalCacheBytes(cacheDir, distinctCodeCacheDir),
        )

        // Same directory or nested directory inside cacheDir is never double-counted (1200)
        assertEquals(
            1_200L,
            AndroidWebDataCleanerGateway.computeTotalCacheBytes(cacheDir, cacheDir),
        )
        assertEquals(
            1_200L,
            AndroidWebDataCleanerGateway.computeTotalCacheBytes(cacheDir, nestedCodeCacheDir),
        )

        // Symlink codeCacheDir pointing outside is skipped (1200)
        val symlinkCodeCacheDir = File(root, "symlink_code_cache")
        Files.createSymbolicLink(symlinkCodeCacheDir.toPath(), outsideDir.toPath())
        assertEquals(
            1_200L,
            AndroidWebDataCleanerGateway.computeTotalCacheBytes(cacheDir, symlinkCodeCacheDir),
        )

        // Null or missing codeCacheDir falls back to cacheDir bytes (1200)
        assertEquals(
            1_200L,
            AndroidWebDataCleanerGateway.computeTotalCacheBytes(cacheDir, null),
        )
        assertEquals(
            1_200L,
            AndroidWebDataCleanerGateway.computeTotalCacheBytes(cacheDir, File(root, "missing_code_cache")),
        )
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun clearSandboxStorage_timedOutTermination_failsClosedWithoutDeletingDirectories() = runTest {
        val root = tempFolder.newFolder("timed-out-clear")
        val dataDir = File(root, "data").apply { mkdirs() }
        val cacheDir = File(root, "cache").apply { mkdirs() }

        val redWebViewDir = File(dataDir, "app_webview_${Sandbox.RED.suffix}").apply { mkdirs() }
        val redCookies = File(redWebViewDir, "Cookies").apply { writeText("must-preserve") }
        val redCacheDir = File(cacheDir, "sandboxes/${Sandbox.RED.suffix}").apply { mkdirs() }
        val redCacheFile = File(redCacheDir, "cache.bin").apply { writeText("must-preserve-cache") }

        val incognitoWebViewDir = File(dataDir, "app_webview_incognito").apply { mkdirs() }
        val incognitoCookies = File(incognitoWebViewDir, "Cookies").apply { writeText("keep-incognito") }
        val incognitoCacheDir = File(cacheDir, "sandboxes/incognito").apply { mkdirs() }
        val incognitoDownload = File(incognitoCacheDir, "downloads/ephemeral.bin").apply {
            parentFile?.mkdirs()
            writeText("keep-download")
        }

        val clearedActivitySandboxes = mutableListOf<Sandbox>()
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val gateway = AndroidSandboxRuntimeGateway(
            ioDispatcher = dispatcher,
            mainDispatcher = dispatcher,
            dataDirProvider = { dataDir },
            cacheDirProvider = { cacheDir },
            snapshotTasksFn = { mapOf(Sandbox.RED to 1, Sandbox.INCOGNITO to 1) },
            closeAllTasksFn = { 0 },
            closeSandboxTasksFn = { 0 },
            snapshotRunningProcessesFn = {
                mapOf(
                    Sandbox.RED to SandboxProcessInfo(Sandbox.RED, pid = 501, isForeground = false, rssBytes = 1024L),
                    Sandbox.INCOGNITO to SandboxProcessInfo(Sandbox.INCOGNITO, pid = 502, isForeground = false, rssBytes = 2048L),
                )
            },
            terminateIsolatedSandboxFn = { sandbox ->
                val pid = if (sandbox == Sandbox.RED) 501 else 502
                ProcessTerminationResult.TimedOut(listOf(pid))
            },
            reapIdleSandboxesFn = { SandboxReapReport(emptyList()) },
            readLastActiveMsFn = { mapOf(Sandbox.RED to 123_456L) },
            clearSandboxActivityFn = { sandbox -> clearedActivitySandboxes.add(sandbox) },
            clearDefaultWebKitStateFn = {},
        )

        // TimedOut refuses to delete directories or clear activity timestamps.
        assertTrue(gateway.clearSandboxStorage(Sandbox.RED).isFailure)
        assertTrue(redCookies.exists())
        assertTrue(redCacheFile.exists())
        assertTrue(clearedActivitySandboxes.isEmpty())

        assertTrue(gateway.clearSandboxStorage(Sandbox.INCOGNITO).isFailure)
        assertTrue(incognitoCookies.exists())
        assertTrue(incognitoDownload.exists())

        // snapshotRuntimeState merges tasks, running processes, and lastActiveMs.
        val snapshot = gateway.snapshotRuntimeState()
        assertEquals(2, snapshot.tasks.totalBrowserTasks)
        assertEquals(3072L, snapshot.totalRssBytes)
        assertEquals(123_456L, snapshot.runningProcesses.getValue(Sandbox.RED).lastActiveMs)
        assertNull(snapshot.runningProcesses.getValue(Sandbox.INCOGNITO).lastActiveMs)

        // stopSandboxProcess refuses DEFAULT and fails on TimedOut.
        assertTrue(gateway.stopSandboxProcess(Sandbox.DEFAULT).isFailure)
        assertTrue(gateway.stopSandboxProcess(Sandbox.RED).isFailure)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun stopSandboxProcess_handlesTerminatedAndNotRunning() = runTest {
        val cleared = mutableListOf<Sandbox>()
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val gateway = AndroidSandboxRuntimeGateway(
            ioDispatcher = dispatcher,
            mainDispatcher = dispatcher,
            dataDirProvider = { tempFolder.root },
            cacheDirProvider = { tempFolder.root },
            snapshotTasksFn = { emptyMap() },
            closeAllTasksFn = { 0 },
            closeSandboxTasksFn = { 0 },
            snapshotRunningProcessesFn = { emptyMap() },
            terminateIsolatedSandboxFn = { sandbox ->
                if (sandbox == Sandbox.BLUE) {
                    ProcessTerminationResult.Terminated(listOf(777))
                } else {
                    ProcessTerminationResult.NotRunning
                }
            },
            reapIdleSandboxesFn = { SandboxReapReport(reapedSandboxes = listOf(Sandbox.GREEN)) },
            readLastActiveMsFn = { emptyMap() },
            clearSandboxActivityFn = { cleared += it },
            clearDefaultWebKitStateFn = {},
        )

        assertEquals(Result.success(true), gateway.stopSandboxProcess(Sandbox.BLUE))
        assertEquals(Result.success(false), gateway.stopSandboxProcess(Sandbox.RED))
        assertEquals(listOf(Sandbox.BLUE, Sandbox.RED), cleared)
        assertEquals(
            Result.success(SandboxReapReport(reapedSandboxes = listOf(Sandbox.GREEN))),
            gateway.reapIdleSandboxProcesses(),
        )
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun clearGlobalCookiesAndSiteData_preservesTimedOutColoredSandboxesDeletesExitedOnesAndFails() = runTest {
        val root = tempFolder.newFolder("global-cookies-timeout")
        val dataDir = File(root, "data").apply { mkdirs() }
        val cacheDir = File(root, "cache").apply { mkdirs() }
        val mainCookies = File(File(dataDir, "app_webview").apply { mkdirs() }, "Cookies").apply {
            writeText("main-keep")
        }
        val redCookies = File(File(dataDir, "app_webview_${Sandbox.RED.suffix}").apply { mkdirs() }, "Cookies").apply {
            writeText("red-exited")
        }
        val blueCookies = File(File(dataDir, "app_webview_${Sandbox.BLUE.suffix}").apply { mkdirs() }, "Cookies").apply {
            writeText("blue-timed-out")
        }

        val clearedActivity = mutableListOf<Sandbox>()
        var defaultWebKitCleared = 0
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val gateway = AndroidWebDataCleanerGateway(
            ioDispatcher = dispatcher,
            mainDispatcher = dispatcher,
            dataDirProvider = { dataDir },
            cacheDirProvider = { cacheDir },
            codeCacheDirProvider = { null },
            clearDefaultWebKitStateFn = { defaultWebKitCleared++ },
            terminateIsolatedSandboxFn = { sandbox ->
                when (sandbox) {
                    Sandbox.BLUE -> ProcessTerminationResult.TimedOut(listOf(909))
                    Sandbox.RED -> ProcessTerminationResult.Terminated(listOf(901))
                    else -> ProcessTerminationResult.NotRunning
                }
            },
            clearSandboxActivityFn = { clearedActivity += it },
        )

        val result = gateway.clearGlobalCookiesAndSiteData()
        assertTrue(result.isFailure)
        assertEquals(1, defaultWebKitCleared)
        assertTrue(mainCookies.exists())
        // Exited RED is deleted and its activity timestamp cleared; timed-out BLUE is preserved intact.
        assertFalse(redCookies.exists())
        assertTrue(blueCookies.exists())
        assertTrue(Sandbox.RED in clearedActivity)
        assertFalse(Sandbox.BLUE in clearedActivity)

        // When all sandboxes exit cleanly, clearGlobalCookiesAndSiteData succeeds.
        val cleanGateway = AndroidWebDataCleanerGateway(
            ioDispatcher = dispatcher,
            mainDispatcher = dispatcher,
            dataDirProvider = { dataDir },
            cacheDirProvider = { cacheDir },
            codeCacheDirProvider = { null },
            clearDefaultWebKitStateFn = { defaultWebKitCleared++ },
            terminateIsolatedSandboxFn = { ProcessTerminationResult.NotRunning },
            clearSandboxActivityFn = { clearedActivity += it },
        )
        assertTrue(cleanGateway.clearGlobalCookiesAndSiteData().isSuccess)
        assertFalse(blueCookies.exists())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun clearGlobalCookiesAndSiteData_wipesCustomProfilesDownloadsSslAndActivityWhilePreservingPoliciesAndRules() =
        runTest {
            val root = tempFolder.newFolder("global-clear-custom-profiles")
            val dataDir = File(root, "data").apply { mkdirs() }
            val cacheDir = File(root, "cache").apply { mkdirs() }

            val liteBoxDriver = app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver(
                app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver.IN_MEMORY,
            )
            ai.id.vasperalabs.litebox.core.database.litebox.LiteBoxDatabase.Schema.create(liteBoxDriver)
            liteBoxDriver.execute(null, "PRAGMA foreign_keys = ON", 0)
            val liteBoxDb = ai.id.vasperalabs.litebox.core.database.DatabaseFactory.createLiteBoxDatabase(liteBoxDriver)
            val policyRepo = ai.id.vasperalabs.litebox.core.database.SandboxPolicyRepository(liteBoxDb)
            val sslStore = ai.id.vasperalabs.litebox.core.database.SslOverrideRepositoryStore(liteBoxDb)
            val activityRepo = ai.id.vasperalabs.litebox.core.database.SandboxActivityRepository(liteBoxDb)

            try {
                val createdProfile = policyRepo.createCustomProfile("Work Container", "#1976D2")
                val workId = ai.id.vasperalabs.litebox.core.model.SandboxId.CustomProfile(createdProfile.profileId)
                val redId = ai.id.vasperalabs.litebox.core.model.SandboxId.BuiltIn(Sandbox.RED)

                policyRepo.upsertPolicy(
                    ai.id.vasperalabs.litebox.core.model.SandboxPolicy(
                        sandboxId = workId,
                        ephemeral = false,
                        flagSecure = true,
                        requireAuth = true,
                    ),
                )
                policyRepo.upsertDomainRule(
                    ai.id.vasperalabs.litebox.core.model.SandboxDomainRule(
                        hostPattern = "work.example.com",
                        sandboxId = workId,
                    ),
                )

                val nowMs = 1_700_000_000_000L
                val spki = "d".repeat(64)
                sslStore.grantOverride("main.example", spki, 3_600L, nowMs, Sandbox.DEFAULT)
                sslStore.grantOverride("red.example", spki, 3_600L, nowMs, redId)
                sslStore.grantOverride("work.example", spki, 3_600L, nowMs, workId)
                activityRepo.recordActive(redId, nowMs)
                activityRepo.recordActive(workId, nowMs)

                val defaultEphemeralFile = File(
                    ai.id.vasperalabs.litebox.core.webview.IncognitoDataCleaner.resolveSafeEphemeralDownloadsDir(
                        cacheDir,
                        Sandbox.DEFAULT.suffix,
                    ).apply { mkdirs() },
                    "default.bin",
                ).apply { writeText("default") }
                val redEphemeralFile = File(
                    ai.id.vasperalabs.litebox.core.webview.IncognitoDataCleaner.resolveSafeEphemeralDownloadsDir(
                        cacheDir,
                        redId.storageKey,
                    ).apply { mkdirs() },
                    "red.bin",
                ).apply { writeText("red") }
                val workEphemeralFile = File(
                    ai.id.vasperalabs.litebox.core.webview.IncognitoDataCleaner.resolveSafeEphemeralDownloadsDir(
                        cacheDir,
                        workId.storageKey,
                    ).apply { mkdirs() },
                    "work.bin",
                ).apply { writeText("work") }

                val closedCustomProfiles = mutableListOf<String>()
                val deletedProfiles = mutableListOf<String>()
                var multiProfileSupported = true
                var activeCustomHosts = 0
                val dispatcher = UnconfinedTestDispatcher(testScheduler)

                val gateway = AndroidWebDataCleanerGateway(
                    ioDispatcher = dispatcher,
                    mainDispatcher = dispatcher,
                    dataDirProvider = { dataDir },
                    cacheDirProvider = { cacheDir },
                    codeCacheDirProvider = { null },
                    clearDefaultWebKitStateFn = {},
                    terminateIsolatedSandboxFn = { ProcessTerminationResult.NotRunning },
                    clearSandboxActivityFn = {},
                    getCustomProfileIdsFn = { policyRepo.getCustomProfiles().map { it.profileId } },
                    closeCustomProfileTasksFn = { profileId ->
                        closedCustomProfiles += profileId
                        1
                    },
                    activeCustomProfileHostCountFn = { activeCustomHosts },
                    deleteWebViewProfileFn = { profileId ->
                        deletedProfiles += profileId
                        true
                    },
                    isMultiProfileSupportedFn = { multiProfileSupported },
                    clearSslOverridesForSandboxFn = { id -> sslStore.clearForSandbox(id) },
                    clearSandboxActivityByIdFn = { id -> activityRepo.clearSandbox(id) },
                )

                // Active host remaining fails cleanly without calling deleteProfile or deleting profile defs.
                activeCustomHosts = 1
                assertTrue(gateway.clearGlobalCookiesAndSiteData().isFailure)
                assertTrue(deletedProfiles.isEmpty())
                assertTrue(workEphemeralFile.exists())

                // Zero active hosts -> closes tasks, deletes WebView profile, clears downloads/SSL/activity.
                activeCustomHosts = 0
                assertTrue(gateway.clearGlobalCookiesAndSiteData().isSuccess)
                assertTrue(createdProfile.profileId in closedCustomProfiles)
                assertEquals(listOf(createdProfile.profileId), deletedProfiles)
                assertFalse(defaultEphemeralFile.exists())
                assertFalse(redEphemeralFile.exists())
                assertFalse(workEphemeralFile.exists())
                assertFalse(sslStore.isAllowed("main.example", spki, nowMs, Sandbox.DEFAULT))
                assertFalse(sslStore.isAllowed("red.example", spki, nowMs, redId))
                assertFalse(sslStore.isAllowed("work.example", spki, nowMs, workId))
                assertTrue(activityRepo.getAllLastActiveMsBySandboxId().isEmpty())

                // CustomSandboxProfile, SandboxPolicy, and SandboxDomainRule rows MUST be preserved!
                assertEquals(1, policyRepo.getCustomProfiles().size)
                assertTrue(policyRepo.getPolicy(workId).flagSecure)
                assertEquals(
                    workId,
                    ai.id.vasperalabs.litebox.core.model.CompiledDomainContainmentIndex(
                        policyRepo.observeAllDomainRules().first(),
                    ).resolveOwner("https://work.example.com/")?.ownerSandboxId,
                )

                // When MULTI_PROFILE unsupported, deleteWebViewProfileFn is NOT called.
                multiProfileSupported = false
                deletedProfiles.clear()
                assertTrue(gateway.clearGlobalCookiesAndSiteData().isSuccess)
                assertTrue(deletedProfiles.isEmpty())

                // (a) Async 1 -> 0 host transition after closing tasks succeeds and deletes profile + downloads + SSL + activity.
                var fakeClockMs = 0L
                var hostCountReads = 0
                var transitionAfterReads = 3
                val polledDeletedProfiles = mutableListOf<String>()
                sslStore.grantOverride("work.example", spki, 3_600L, nowMs, workId)
                activityRepo.recordActive(workId, nowMs)
                val asyncWorkFile = File(
                    ai.id.vasperalabs.litebox.core.webview.IncognitoDataCleaner.resolveSafeEphemeralDownloadsDir(
                        cacheDir,
                        workId.storageKey,
                    ).apply { mkdirs() },
                    "async-work.bin",
                ).apply { writeText("async-work") }

                val pollingGateway = AndroidWebDataCleanerGateway(
                    ioDispatcher = dispatcher,
                    mainDispatcher = dispatcher,
                    dataDirProvider = { dataDir },
                    cacheDirProvider = { cacheDir },
                    codeCacheDirProvider = { null },
                    clearDefaultWebKitStateFn = {},
                    terminateIsolatedSandboxFn = { ProcessTerminationResult.NotRunning },
                    clearSandboxActivityFn = {},
                    getCustomProfileIdsFn = { policyRepo.getCustomProfiles().map { it.profileId } },
                    closeCustomProfileTasksFn = { 1 },
                    activeCustomProfileHostCountFn = {
                        hostCountReads++
                        if (hostCountReads >= transitionAfterReads) 0 else 1
                    },
                    deleteWebViewProfileFn = { profileId ->
                        polledDeletedProfiles += profileId
                        true
                    },
                    isMultiProfileSupportedFn = { true },
                    clearSslOverridesForSandboxFn = { id -> sslStore.clearForSandbox(id) },
                    clearSandboxActivityByIdFn = { id -> activityRepo.clearSandbox(id) },
                    hostExitTimeoutMs = 1_500L,
                    hostExitPollIntervalMs = 50L,
                    monotonicClockMs = { fakeClockMs },
                    delayFn = { stepMs -> fakeClockMs += stepMs },
                )

                assertTrue(pollingGateway.clearGlobalCookiesAndSiteData().isSuccess)
                assertTrue(hostCountReads >= 3)
                assertEquals(listOf(createdProfile.profileId), polledDeletedProfiles)
                assertFalse(asyncWorkFile.exists())
                assertFalse(sslStore.isAllowed("work.example", spki, nowMs, workId))
                assertTrue(activityRepo.getAllLastActiveMsBySandboxId().isEmpty())

                // (b) Stuck host count (= 1 past 1_500 ms timeout) fails closed without calling deleteWebViewProfileFn.
                polledDeletedProfiles.clear()
                hostCountReads = 0
                transitionAfterReads = Int.MAX_VALUE
                fakeClockMs = 0L
                assertTrue(pollingGateway.clearGlobalCookiesAndSiteData().isFailure)
                assertTrue(fakeClockMs >= 1_500L)
                assertTrue(polledDeletedProfiles.isEmpty())
            } finally {
                liteBoxDriver.close()
            }
        }

    @Test
    fun clearGlobalCacheAndMainCacheEntries_preserveEphemeralAndProxiedDownloads() {
        val root = tempFolder.newFolder("global-cache-preserve-downloads")
        val cacheDir = File(root, "cache").apply { mkdirs() }

        val mainCacheFile = File(File(cacheDir, "oauth_hosts_cache").apply { mkdirs() }, "hosts.json").apply {
            writeBytes(ByteArray(100))
        }
        val blueCacheFile = File(File(cacheDir, "sandboxes/${Sandbox.BLUE.suffix}").apply { mkdirs() }, "cache.bin").apply {
            writeBytes(ByteArray(200))
        }
        val workDownload = File(File(cacheDir, "ephemeral_downloads/profile_work").apply { mkdirs() }, "file.bin").apply {
            writeBytes(ByteArray(300))
        }
        val redDownload = File(File(cacheDir, "ephemeral_downloads/sandbox_red").apply { mkdirs() }, "file.bin").apply {
            writeBytes(ByteArray(400))
        }
        val defaultDownload = File(File(cacheDir, "ephemeral_downloads/default").apply { mkdirs() }, "mine.bin").apply {
            writeBytes(ByteArray(50))
        }
        val proxiedTmp = File(File(cacheDir, "proxied_downloads").apply { mkdirs() }, "active.tmp").apply {
            writeBytes(ByteArray(500))
        }

        AndroidWebDataCleanerGateway.clearMainCacheEntries(cacheDir)
        assertFalse(mainCacheFile.exists())
        assertTrue(blueCacheFile.exists())
        assertTrue(workDownload.exists())
        assertTrue(redDownload.exists())
        assertTrue(defaultDownload.exists())
        assertTrue(proxiedTmp.exists())

        mainCacheFile.parentFile?.mkdirs()
        mainCacheFile.writeBytes(ByteArray(100))
        AndroidWebDataCleanerGateway.clearGlobalCacheDirectories(cacheDir)
        assertFalse(mainCacheFile.exists())
        assertFalse(blueCacheFile.exists())
        assertTrue(workDownload.exists())
        assertTrue(redDownload.exists())
        assertTrue(defaultDownload.exists())
        assertTrue(proxiedTmp.exists())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun clearGlobalCookiesAndSiteData_abortsReopenedCustomProfileOnMainThreadWhileClearingOthers() = runTest {
        val root = tempFolder.newFolder("global-clear-main-race")
        val dataDir = File(root, "data").apply { mkdirs() }
        val cacheDir = File(root, "cache").apply { mkdirs() }

        val liteBoxDriver = app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver(
            app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver.IN_MEMORY,
        )
        ai.id.vasperalabs.litebox.core.database.litebox.LiteBoxDatabase.Schema.create(liteBoxDriver)
        liteBoxDriver.execute(null, "PRAGMA foreign_keys = ON", 0)
        val ioDispatcher = UnconfinedTestDispatcher(testScheduler)
        val liteBoxDb = ai.id.vasperalabs.litebox.core.database.DatabaseFactory.createLiteBoxDatabase(liteBoxDriver)
        val policyRepo = ai.id.vasperalabs.litebox.core.database.SandboxPolicyRepository(liteBoxDb, ioDispatcher = ioDispatcher)
        val sslStore = ai.id.vasperalabs.litebox.core.database.SslOverrideRepositoryStore(liteBoxDb, ioDispatcher = ioDispatcher)
        val activityRepo = ai.id.vasperalabs.litebox.core.database.SandboxActivityRepository(liteBoxDb, ioDispatcher = ioDispatcher)

        try {
            val reopenedProfile = policyRepo.createCustomProfile("Reopened", "#1976D2")
            val inUseProfile = policyRepo.createCustomProfile("InUse", "#F57C00")
            val idleProfile = policyRepo.createCustomProfile("Idle", "#388E3C")
            val reopenedId = ai.id.vasperalabs.litebox.core.model.SandboxId.CustomProfile(reopenedProfile.profileId)
            val inUseId = ai.id.vasperalabs.litebox.core.model.SandboxId.CustomProfile(inUseProfile.profileId)
            val idleId = ai.id.vasperalabs.litebox.core.model.SandboxId.CustomProfile(idleProfile.profileId)

            val nowMs = 1_700_000_000_000L
            val spki = "e".repeat(64)
            for (id in listOf(reopenedId, inUseId, idleId)) {
                sslStore.grantOverride("site.example", spki, 3_600L, nowMs, id)
                activityRepo.recordActive(id, nowMs)
            }

            val reopenedFile = File(
                ai.id.vasperalabs.litebox.core.webview.IncognitoDataCleaner.resolveSafeEphemeralDownloadsDir(
                    cacheDir,
                    reopenedId.storageKey,
                ).apply { mkdirs() },
                "reopened.bin",
            ).apply { writeText("keep") }
            val inUseFile = File(
                ai.id.vasperalabs.litebox.core.webview.IncognitoDataCleaner.resolveSafeEphemeralDownloadsDir(
                    cacheDir,
                    inUseId.storageKey,
                ).apply { mkdirs() },
                "inuse.bin",
            ).apply { writeText("keep") }
            val idleFile = File(
                ai.id.vasperalabs.litebox.core.webview.IncognitoDataCleaner.resolveSafeEphemeralDownloadsDir(
                    cacheDir,
                    idleId.storageKey,
                ).apply { mkdirs() },
                "idle.bin",
            ).apply { writeText("wipe") }

            val mainHeld = ArrayDeque<Runnable>()
            val pausingMainDispatcher = object : CoroutineDispatcher() {
                override fun dispatch(context: CoroutineContext, block: Runnable) {
                    mainHeld.addLast(block)
                }
            }
            val activeHosts = mutableMapOf<String, Int>()
            val deletedProfiles = mutableListOf<String>()

            val gateway = AndroidWebDataCleanerGateway(
                ioDispatcher = ioDispatcher,
                mainDispatcher = pausingMainDispatcher,
                dataDirProvider = { dataDir },
                cacheDirProvider = { cacheDir },
                codeCacheDirProvider = { null },
                clearDefaultWebKitStateFn = {},
                terminateIsolatedSandboxFn = { ProcessTerminationResult.NotRunning },
                clearSandboxActivityFn = {},
                getCustomProfileIdsFn = { listOf(reopenedProfile.profileId, inUseProfile.profileId, idleProfile.profileId) },
                closeCustomProfileTasksFn = { 0 },
                activeCustomProfileHostCountFn = { id -> activeHosts[id] ?: 0 },
                activeWebViewProfileUseCountFn = { id -> if (id == inUseProfile.profileId) 1 else 0 },
                deleteWebViewProfileFn = { id ->
                    deletedProfiles += id
                    true
                },
                isMultiProfileSupportedFn = { true },
                clearSslOverridesForSandboxFn = { id -> sslStore.clearForSandbox(id) },
                clearSandboxActivityByIdFn = { id -> activityRepo.clearSandbox(id) },
            )

            var clearResult: Result<Unit>? = null
            val job = launch(ioDispatcher) {
                clearResult = gateway.clearGlobalCookiesAndSiteData()
            }

            // 1. Default WebKit state wipe on mainDispatcher runs first.
            testScheduler.runCurrent()
            assertEquals(1, mainHeld.size)
            mainHeld.removeFirst().run()
            testScheduler.runCurrent()

            // 2. Reopened profile dispatched to mainDispatcher after IO poll saw 0; reopen it before running.
            assertEquals(1, mainHeld.size)
            activeHosts[reopenedProfile.profileId] = 1
            mainHeld.removeFirst().run()
            testScheduler.runCurrent()

            // 3. Drain remaining mainDispatcher dispatches (inUseProfile + idleProfile).
            while (mainHeld.isNotEmpty()) {
                mainHeld.removeFirst().run()
                testScheduler.runCurrent()
            }
            job.join()

            assertTrue(clearResult!!.isFailure)
            val errorMsg = clearResult.exceptionOrNull()?.message.orEmpty()
            assertTrue("Expected reopened profile in error message, got: $errorMsg", reopenedProfile.profileId in errorMsg)
            assertTrue("Expected in-use profile in error message, got: $errorMsg", inUseProfile.profileId in errorMsg)
            assertFalse(reopenedProfile.profileId in deletedProfiles)
            assertFalse(inUseProfile.profileId in deletedProfiles)
            assertEquals(listOf(idleProfile.profileId), deletedProfiles)

            assertTrue(reopenedFile.exists())
            assertTrue(sslStore.isAllowed("site.example", spki, nowMs, reopenedId))
            assertTrue(reopenedId in activityRepo.getAllLastActiveMsBySandboxId())

            assertTrue(inUseFile.exists())
            assertTrue(sslStore.isAllowed("site.example", spki, nowMs, inUseId))
            assertTrue(inUseId in activityRepo.getAllLastActiveMsBySandboxId())

            assertFalse(idleFile.exists())
            assertFalse(sslStore.isAllowed("site.example", spki, nowMs, idleId))
            assertFalse(idleId in activityRepo.getAllLastActiveMsBySandboxId())
        } finally {
            liteBoxDriver.close()
        }
    }
}
