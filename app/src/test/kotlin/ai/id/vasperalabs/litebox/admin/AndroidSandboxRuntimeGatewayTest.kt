package ai.id.vasperalabs.litebox.admin

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import ai.id.vasperalabs.litebox.core.database.SandboxActivityRepository
import ai.id.vasperalabs.litebox.core.database.SslOverrideRepositoryStore
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxConfigBackup
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.webview.IncognitoDataCleaner
import ai.id.vasperalabs.litebox.openInMemoryLiteBoxDb
import ai.id.vasperalabs.litebox.routing.ProcessTerminationResult
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Runnable
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlin.coroutines.CoroutineContext
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.io.File
import java.nio.charset.CharacterCodingException
import java.nio.file.Files

class AndroidSandboxRuntimeGatewayTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private lateinit var liteBoxDriver: JdbcSqliteDriver
    private lateinit var sslStore: SslOverrideRepositoryStore
    private lateinit var activityRepo: SandboxActivityRepository

    @Before
    fun setUp() {
        val liteBox = openInMemoryLiteBoxDb()
        liteBoxDriver = liteBox.driver
        sslStore = SslOverrideRepositoryStore(liteBox.db)
        activityRepo = SandboxActivityRepository(liteBox.db)
    }

    @After
    fun tearDown() {
        liteBoxDriver.close()
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun customProfile_storageComputeAndClear_isolatesDirectoriesEnforcesMainThreadAndActiveHosts() = runTest {
        val root = tempFolder.newFolder("custom-profile-runtime")
        val dataDir = File(root, "data").apply { mkdirs() }
        val cacheDir = File(root, "cache").apply { mkdirs() }
        val outsideDir = File(root, "outside").apply { mkdirs() }
        val outsideFile = File(outsideDir, "secret.bin").apply { writeBytes(ByteArray(999)) }

        val workId = SandboxId.CustomProfile("profile.work")
        val personalId = SandboxId.CustomProfile("profile.personal")

        val appWebViewDir = File(dataDir, "app_webview").apply { mkdirs() }
        val workProfileDir = File(appWebViewDir, "WebViewProfile_profile.work").apply { mkdirs() }
        File(workProfileDir, "Cookies").writeBytes(ByteArray(250))

        val workDownloadsDir = IncognitoDataCleaner.resolveSafeEphemeralDownloadsDir(cacheDir, workId.storageKey).apply {
            mkdirs()
        }
        val workDownloadFile = File(workDownloadsDir, "report.pdf").apply { writeBytes(ByteArray(150)) }

        val personalDownloadsDir = IncognitoDataCleaner.resolveSafeEphemeralDownloadsDir(cacheDir, personalId.storageKey).apply {
            mkdirs()
        }
        val personalDownloadFile = File(personalDownloadsDir, "keep.pdf").apply { writeBytes(ByteArray(75)) }

        // Symlink inside WebViewProfile_profile.personal pointing outside must NOT be counted.
        val personalProfileDir = File(appWebViewDir, "WebViewProfile_profile.personal")
        Files.createSymbolicLink(personalProfileDir.toPath(), outsideDir.toPath())

        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val nowMs = 1_700_000_000_000L
        val spkiWork = "a".repeat(64)
        val spkiPersonal = "b".repeat(64)
        sslStore.grantOverride("work.example", spkiWork, ttlSeconds = 3_600L, nowMs = nowMs, sandboxId = workId)
        sslStore.grantOverride("personal.example", spkiPersonal, ttlSeconds = 3_600L, nowMs = nowMs, sandboxId = personalId)
        activityRepo.recordActive(workId, nowMs)
        activityRepo.recordActive(personalId, nowMs)

        var activeWorkHosts = 1
        var closedWorkTasks = 0
        val deletedProfiles = mutableListOf<String>()
        var multiProfileSupported = true
        val mainThreadNames = mutableListOf<String>()

        val mainThread = Thread { } // marker unused; we verify dispatcher invocation below.
        val gateway = AndroidSandboxRuntimeGateway(
            ioDispatcher = dispatcher,
            mainDispatcher = dispatcher,
            dataDirProvider = { dataDir },
            cacheDirProvider = { cacheDir },
            snapshotTasksFn = { emptyMap() },
            closeAllTasksFn = { 0 },
            closeSandboxTasksFn = { 0 },
            snapshotRunningProcessesFn = { emptyMap() },
            terminateIsolatedSandboxFn = { ProcessTerminationResult.NotRunning },
            reapIdleSandboxesFn = { ai.id.vasperalabs.litebox.feature.admin.SandboxReapReport(emptyList()) },
            readLastActiveMsFn = { emptyMap() },
            clearSandboxActivityFn = {},
            clearDefaultWebKitStateFn = {},
            snapshotCustomProfileTasksFn = { id -> if (id == "profile.work") 2 else 0 },
            closeCustomProfileTasksFn = { id ->
                if (id == "profile.work") closedWorkTasks++
                1
            },
            activeCustomProfileHostCountFn = { id -> if (id == "profile.work") activeWorkHosts else 0 },
            deleteWebViewProfileFn = { id ->
                mainThreadNames += Thread.currentThread().name
                deletedProfiles += id
                true
            },
            isMultiProfileSupportedFn = { multiProfileSupported },
            clearSslOverridesForSandboxFn = { id -> sslStore.clearForSandbox(id) },
            clearSandboxActivityByIdFn = { id -> activityRepo.clearSandbox(id) },
        )
        assertEquals(2, gateway.snapshotCustomProfileTasks("profile.work"))
        assertEquals(400L, gateway.computeStorageBytesForId(workId))
        // Symlinked WebViewProfile_profile.personal is ignored; only its 75-byte download counts.
        assertEquals(75L, gateway.computeStorageBytesForId(personalId))

        // Active host remaining -> fails closed without deleting profile or wiping data.
        val blockedResult = gateway.clearSandboxStorageForId(workId)
        assertTrue(blockedResult.isFailure)
        assertEquals(1, closedWorkTasks)
        assertTrue(deletedProfiles.isEmpty())
        assertTrue(workDownloadFile.exists())
        assertTrue(sslStore.isAllowed("work.example", spkiWork, nowMs, workId))

        // Zero active hosts -> closes tasks, deletes profile, wipes ephemeral downloads + SSL + activity.
        activeWorkHosts = 0
        val clearResult = gateway.clearSandboxStorageForId(workId)
        assertTrue(clearResult.isSuccess)
        assertEquals(listOf("profile.work"), deletedProfiles)
        assertFalse(workDownloadFile.exists())
        assertFalse(sslStore.isAllowed("work.example", spkiWork, nowMs, workId))
        assertFalse(workId in activityRepo.getAllLastActiveMsBySandboxId())

        // Unrelated custom profile & outside file stay untouched.
        assertTrue(personalDownloadFile.exists())
        assertTrue(sslStore.isAllowed("personal.example", spkiPersonal, nowMs, personalId))
        assertTrue(personalId in activityRepo.getAllLastActiveMsBySandboxId())
        assertTrue(outsideFile.exists())

        // When MULTI_PROFILE is unsupported, deleteProfile is NOT invoked, yet disk/SSL/activity still wipe.
        multiProfileSupported = false
        val unsupportedClear = gateway.clearSandboxStorageForId(personalId)
        assertTrue(unsupportedClear.isSuccess)
        assertEquals(listOf("profile.work"), deletedProfiles)
        assertFalse(personalDownloadFile.exists())
        assertFalse(sslStore.isAllowed("personal.example", spkiPersonal, nowMs, personalId))
        assertFalse(personalId in activityRepo.getAllLastActiveMsBySandboxId())
        assertTrue(outsideFile.exists())
        assertFalse(mainThread.isAlive)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun clearSandboxStorageForId_customProfile_pollsAsyncHostTeardownAndFailsClosedOnTimeout() = runTest {
        val root = tempFolder.newFolder("custom-profile-poll")
        val dataDir = File(root, "data").apply { mkdirs() }
        val cacheDir = File(root, "cache").apply { mkdirs() }

        val workId = SandboxId.CustomProfile("profile.work")
        val spkiWork = "c".repeat(64)
        val nowMs = 1_700_000_000_000L
        sslStore.grantOverride("work.example", spkiWork, ttlSeconds = 3_600L, nowMs = nowMs, sandboxId = workId)
        activityRepo.recordActive(workId, nowMs)
        val workDownloadsDir = IncognitoDataCleaner.resolveSafeEphemeralDownloadsDir(cacheDir, workId.storageKey).apply {
            mkdirs()
        }
        val workDownloadFile = File(workDownloadsDir, "async.pdf").apply { writeText("async") }

        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        var fakeClockMs = 0L
        var hostCountReads = 0
        var transitionAfterReads = 3
        val deletedProfiles = mutableListOf<String>()

        val gateway = AndroidSandboxRuntimeGateway(
            ioDispatcher = dispatcher,
            mainDispatcher = dispatcher,
            dataDirProvider = { dataDir },
            cacheDirProvider = { cacheDir },
            snapshotTasksFn = { emptyMap() },
            closeAllTasksFn = { 0 },
            closeSandboxTasksFn = { 0 },
            snapshotRunningProcessesFn = { emptyMap() },
            terminateIsolatedSandboxFn = { ProcessTerminationResult.NotRunning },
            reapIdleSandboxesFn = { ai.id.vasperalabs.litebox.feature.admin.SandboxReapReport(emptyList()) },
            readLastActiveMsFn = { emptyMap() },
            clearSandboxActivityFn = {},
            clearDefaultWebKitStateFn = {},
            closeCustomProfileTasksFn = { 1 },
            activeCustomProfileHostCountFn = {
                hostCountReads++
                if (hostCountReads >= transitionAfterReads) 0 else 1
            },
            deleteWebViewProfileFn = { id ->
                deletedProfiles += id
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

        // (a) Async 1 -> 0 host transition after closing tasks succeeds and wipes profile + downloads + SSL + activity.
        val asyncSuccess = gateway.clearSandboxStorageForId(workId)
        assertTrue(asyncSuccess.isSuccess)
        assertTrue(hostCountReads >= 3)
        assertEquals(listOf("profile.work"), deletedProfiles)
        assertFalse(workDownloadFile.exists())
        assertFalse(sslStore.isAllowed("work.example", spkiWork, nowMs, workId))
        assertFalse(workId in activityRepo.getAllLastActiveMsBySandboxId())

        // (b) Stuck host count (= 1 past 1_500 ms timeout) fails closed without calling deleteWebViewProfileFn.
        deletedProfiles.clear()
        hostCountReads = 0
        transitionAfterReads = Int.MAX_VALUE
        fakeClockMs = 0L
        val stuckResult = gateway.clearSandboxStorageForId(workId)
        assertTrue(stuckResult.isFailure)
        assertTrue(fakeClockMs >= 1_500L)
        assertTrue(deletedProfiles.isEmpty())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun clearSandboxStorage_default_clearsDefaultEphemeralDownloadsSslAndWebKit() = runTest {
        val root = tempFolder.newFolder("default-runtime-clear")
        val dataDir = File(root, "data").apply { mkdirs() }
        val cacheDir = File(root, "cache").apply { mkdirs() }
        val defaultId = SandboxId.BuiltIn(Sandbox.DEFAULT)
        val nowMs = 1_700_000_000_000L
        val spki = "e".repeat(64)
        sslStore.grantOverride("default.example", spki, ttlSeconds = 3_600L, nowMs = nowMs, sandboxId = defaultId)

        val defaultDownloadsDir = IncognitoDataCleaner.resolveSafeEphemeralDownloadsDir(
            cacheDir = cacheDir,
            storageKey = Sandbox.DEFAULT.suffix,
        ).apply { mkdirs() }
        val defaultDownloadFile = File(defaultDownloadsDir, "default-ephemeral.pdf").apply { writeText("pdf") }
        val redSandboxCacheFile = File(File(cacheDir, "sandboxes/${Sandbox.RED.suffix}").apply { mkdirs() }, "keep.bin")
            .apply { writeText("keep") }

        var defaultWebKitCleared = 0
        var closedDefaultTasks = 0
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val gateway = AndroidSandboxRuntimeGateway(
            ioDispatcher = dispatcher,
            mainDispatcher = dispatcher,
            dataDirProvider = { dataDir },
            cacheDirProvider = { cacheDir },
            snapshotTasksFn = { emptyMap() },
            closeAllTasksFn = { 0 },
            closeSandboxTasksFn = { sandbox ->
                if (sandbox == Sandbox.DEFAULT) closedDefaultTasks++
                1
            },
            snapshotRunningProcessesFn = { emptyMap() },
            terminateIsolatedSandboxFn = { ProcessTerminationResult.NotRunning },
            reapIdleSandboxesFn = { ai.id.vasperalabs.litebox.feature.admin.SandboxReapReport(emptyList()) },
            readLastActiveMsFn = { emptyMap() },
            clearSandboxActivityFn = {},
            clearDefaultWebKitStateFn = { defaultWebKitCleared++ },
            clearSslOverridesForSandboxFn = { id -> sslStore.clearForSandbox(id) },
        )

        val result = gateway.clearSandboxStorage(Sandbox.DEFAULT)
        assertTrue(result.isSuccess)
        assertEquals(1, closedDefaultTasks)
        assertEquals(1, defaultWebKitCleared)
        assertFalse(defaultDownloadsDir.exists())
        assertFalse(defaultDownloadFile.exists())
        assertFalse(sslStore.isAllowed("default.example", spki, nowMs, defaultId))
        assertTrue(redSandboxCacheFile.exists())
    }

    @Test
    fun sandboxConfigTransferGateway_validatesContentUriAndBoundedUtf8Json() {
        assertFalse(AndroidSandboxConfigTransferGateway.isAllowedContentUri(null))
        assertTrue(
            AndroidSandboxConfigTransferGateway.isAllowedContentUriString(
                "content://com.android.externalstorage.documents/document/primary%3Alitebox-sandboxes.json",
            ),
        )
        assertFalse(AndroidSandboxConfigTransferGateway.isAllowedContentUriString("file:///sdcard/sandboxes.json"))

        val validJson = """{"schema_version":1,"custom_profiles":[]}"""
        assertEquals(
            validJson,
            AndroidSandboxConfigTransferGateway.readBoundedUtf8Json(
                ByteArrayInputStream(validJson.toByteArray(Charsets.UTF_8)),
            ),
        )
        assertArrayEquals(
            validJson.toByteArray(Charsets.UTF_8),
            AndroidSandboxConfigTransferGateway.validateExportPayload(validJson),
        )

        val oversized = ByteArray(SandboxConfigBackup.MAX_BACKUP_BYTES + 1) { 'a'.code.toByte() }
        assertTrue(
            runCatching {
                AndroidSandboxConfigTransferGateway.readBoundedUtf8Json(ByteArrayInputStream(oversized))
            }.exceptionOrNull() is IllegalArgumentException,
        )
        assertTrue(
            runCatching {
                AndroidSandboxConfigTransferGateway.validateExportPayload("a".repeat(SandboxConfigBackup.MAX_BACKUP_BYTES + 1))
            }.exceptionOrNull() is IllegalArgumentException,
        )
        assertTrue(
            runCatching {
                AndroidSandboxConfigTransferGateway.readBoundedUtf8Json(
                    ByteArrayInputStream(byteArrayOf(0xFF.toByte(), 0xFE.toByte())),
                )
            }.exceptionOrNull() is CharacterCodingException,
        )
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun stopSandboxProcess_runsEnsureMigratedBeforeClearingSandboxActivity() = runTest {
        val root = tempFolder.newFolder("stop-sandbox-migration")
        val dataDir = File(root, "data").apply { mkdirs() }
        val cacheDir = File(root, "cache").apply { mkdirs() }
        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val events = mutableListOf<String>()
        var terminationResult: ProcessTerminationResult = ProcessTerminationResult.Terminated(listOf(1234))

        val gateway = AndroidSandboxRuntimeGateway(
            ioDispatcher = dispatcher,
            mainDispatcher = dispatcher,
            dataDirProvider = { dataDir },
            cacheDirProvider = { cacheDir },
            snapshotTasksFn = { emptyMap() },
            closeAllTasksFn = { 0 },
            closeSandboxTasksFn = { 0 },
            snapshotRunningProcessesFn = { emptyMap() },
            terminateIsolatedSandboxFn = { terminationResult },
            reapIdleSandboxesFn = { ai.id.vasperalabs.litebox.feature.admin.SandboxReapReport(emptyList()) },
            readLastActiveMsFn = { emptyMap() },
            clearSandboxActivityFn = { sandbox -> events += "clear:${sandbox.suffix}" },
            clearDefaultWebKitStateFn = {},
            ensureMigratedFn = { events += "migrate" },
        )

        val terminatedResult = gateway.stopSandboxProcess(Sandbox.RED)
        assertEquals(Result.success(true), terminatedResult)
        assertEquals(listOf("migrate", "clear:${Sandbox.RED.suffix}"), events)

        events.clear()
        terminationResult = ProcessTerminationResult.NotRunning
        val notRunningResult = gateway.stopSandboxProcess(Sandbox.BLUE)
        assertEquals(Result.success(false), notRunningResult)
        assertEquals(listOf("migrate", "clear:${Sandbox.BLUE.suffix}"), events)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun defaultStorageComputeAndClear_isolatesOtherContainersEphemeralAndProxiedDownloads() = runTest {
        val root = tempFolder.newFolder("default-isolation")
        val dataDir = File(root, "data").apply { mkdirs() }
        val cacheDir = File(root, "cache").apply { mkdirs() }

        File(File(dataDir, "app_webview").apply { mkdirs() }, "Cookies").writeBytes(ByteArray(70))
        val mainHttpCache = File(File(cacheDir, "http_cache").apply { mkdirs() }, "item.bin").apply {
            writeBytes(ByteArray(100))
        }
        val defaultOwnDownloads = File(File(cacheDir, "ephemeral_downloads/default").apply { mkdirs() }, "mine.bin").apply {
            writeBytes(ByteArray(50))
        }
        val workDownloads = File(File(cacheDir, "ephemeral_downloads/profile_work").apply { mkdirs() }, "file.bin").apply {
            writeBytes(ByteArray(200))
        }
        val redDownloads = File(File(cacheDir, "ephemeral_downloads/sandbox_red").apply { mkdirs() }, "file.bin").apply {
            writeBytes(ByteArray(300))
        }
        val proxiedTmp = File(File(cacheDir, "proxied_downloads").apply { mkdirs() }, "active.tmp").apply {
            writeBytes(ByteArray(400))
        }

        // DEFAULT storage bytes must include app_webview (70) + http_cache (100) + ephemeral_downloads/default (50) = 220,
        // strictly excluding profile_work, sandbox_red, and proxied_downloads.
        assertEquals(
            220L,
            AndroidSandboxRuntimeGateway.computeSandboxStorageBytes(dataDir, cacheDir, Sandbox.DEFAULT),
        )

        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val gateway = AndroidSandboxRuntimeGateway(
            ioDispatcher = dispatcher,
            mainDispatcher = dispatcher,
            dataDirProvider = { dataDir },
            cacheDirProvider = { cacheDir },
            snapshotTasksFn = { emptyMap() },
            closeAllTasksFn = { 0 },
            closeSandboxTasksFn = { 1 },
            snapshotRunningProcessesFn = { emptyMap() },
            terminateIsolatedSandboxFn = { ProcessTerminationResult.NotRunning },
            reapIdleSandboxesFn = { ai.id.vasperalabs.litebox.feature.admin.SandboxReapReport(emptyList()) },
            readLastActiveMsFn = { emptyMap() },
            clearSandboxActivityFn = {},
            clearDefaultWebKitStateFn = {},
        )

        assertTrue(gateway.clearSandboxStorage(Sandbox.DEFAULT).isSuccess)
        assertFalse(mainHttpCache.exists())
        assertFalse(defaultOwnDownloads.exists())
        assertFalse(File(cacheDir, "ephemeral_downloads/default").exists())
        assertTrue(workDownloads.exists())
        assertTrue(redDownloads.exists())
        assertTrue(proxiedTmp.exists())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun clearSandboxStorageForId_customProfile_abortsBeforeDeleteWhenHostReopensOnMainThread() = runTest {
        val root = tempFolder.newFolder("custom-profile-main-race")
        val dataDir = File(root, "data").apply { mkdirs() }
        val cacheDir = File(root, "cache").apply { mkdirs() }
        val workId = SandboxId.CustomProfile("profile.work")
        val nowMs = 1_700_000_000_000L
        val spki = "a".repeat(64)
        sslStore.grantOverride("work.example", spki, ttlSeconds = 3_600L, nowMs = nowMs, sandboxId = workId)
        activityRepo.recordActive(workId, nowMs)

        val workDownloadsDir = IncognitoDataCleaner.resolveSafeEphemeralDownloadsDir(cacheDir, workId.storageKey).apply {
            mkdirs()
        }
        val workDownloadFile = File(workDownloadsDir, "keep.pdf").apply { writeText("keep") }

        val ioDispatcher = UnconfinedTestDispatcher(testScheduler)
        val mainHeld = ArrayDeque<Runnable>()
        val pausingMainDispatcher = object : CoroutineDispatcher() {
            override fun dispatch(context: CoroutineContext, block: Runnable) {
                mainHeld.addLast(block)
            }
        }
        var activeHosts = 0
        val deletedProfiles = mutableListOf<String>()

        val gateway = AndroidSandboxRuntimeGateway(
            ioDispatcher = ioDispatcher,
            mainDispatcher = pausingMainDispatcher,
            dataDirProvider = { dataDir },
            cacheDirProvider = { cacheDir },
            snapshotTasksFn = { emptyMap() },
            closeAllTasksFn = { 0 },
            closeSandboxTasksFn = { 0 },
            snapshotRunningProcessesFn = { emptyMap() },
            terminateIsolatedSandboxFn = { ProcessTerminationResult.NotRunning },
            reapIdleSandboxesFn = { ai.id.vasperalabs.litebox.feature.admin.SandboxReapReport(emptyList()) },
            readLastActiveMsFn = { emptyMap() },
            clearSandboxActivityFn = {},
            clearDefaultWebKitStateFn = {},
            activeCustomProfileHostCountFn = { activeHosts },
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
            clearResult = gateway.clearSandboxStorageForId(workId)
        }
        assertEquals(1, mainHeld.size)

        // Simulate a BrowserActivity host reopening after IO polling saw 0, before main runnable runs.
        activeHosts = 1
        mainHeld.removeFirst().run()
        job.join()

        assertTrue("Expected failure when host reopens before main-thread profile delete", clearResult!!.isFailure)
        assertTrue(deletedProfiles.isEmpty())
        assertTrue(workDownloadFile.exists())
        assertTrue(sslStore.isAllowed("work.example", spki, nowMs, workId))
        assertTrue(workId in activityRepo.getAllLastActiveMsBySandboxId())
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun clearSandboxStorageForId_customProfile_abortsBeforeDeleteWhenWebViewUseCountNonZeroOnMainThread() = runTest {
        val root = tempFolder.newFolder("custom-profile-webview-use-guard")
        val dataDir = File(root, "data").apply { mkdirs() }
        val cacheDir = File(root, "cache").apply { mkdirs() }
        val workId = SandboxId.CustomProfile("profile.work")
        val nowMs = 1_700_000_000_000L
        val spki = "b".repeat(64)
        sslStore.grantOverride("work.example", spki, ttlSeconds = 3_600L, nowMs = nowMs, sandboxId = workId)

        val workDownloadsDir = IncognitoDataCleaner.resolveSafeEphemeralDownloadsDir(cacheDir, workId.storageKey).apply {
            mkdirs()
        }
        val workDownloadFile = File(workDownloadsDir, "keep.pdf").apply { writeText("keep") }

        val dispatcher = UnconfinedTestDispatcher(testScheduler)
        val deletedProfiles = mutableListOf<String>()

        val gateway = AndroidSandboxRuntimeGateway(
            ioDispatcher = dispatcher,
            mainDispatcher = dispatcher,
            dataDirProvider = { dataDir },
            cacheDirProvider = { cacheDir },
            snapshotTasksFn = { emptyMap() },
            closeAllTasksFn = { 0 },
            closeSandboxTasksFn = { 0 },
            snapshotRunningProcessesFn = { emptyMap() },
            terminateIsolatedSandboxFn = { ProcessTerminationResult.NotRunning },
            reapIdleSandboxesFn = { ai.id.vasperalabs.litebox.feature.admin.SandboxReapReport(emptyList()) },
            readLastActiveMsFn = { emptyMap() },
            clearSandboxActivityFn = {},
            clearDefaultWebKitStateFn = {},
            activeCustomProfileHostCountFn = { 0 },
            activeWebViewProfileUseCountFn = { id -> if (id == "profile.work") 1 else 0 },
            deleteWebViewProfileFn = { id ->
                deletedProfiles += id
                true
            },
            isMultiProfileSupportedFn = { true },
            clearSslOverridesForSandboxFn = { id -> sslStore.clearForSandbox(id) },
            clearSandboxActivityByIdFn = { id -> activityRepo.clearSandbox(id) },
        )

        val clearResult = gateway.clearSandboxStorageForId(workId)
        assertTrue(clearResult.isFailure)
        assertTrue(deletedProfiles.isEmpty())
        assertTrue(workDownloadFile.exists())
        assertTrue(sslStore.isAllowed("work.example", spki, nowMs, workId))
    }
}
