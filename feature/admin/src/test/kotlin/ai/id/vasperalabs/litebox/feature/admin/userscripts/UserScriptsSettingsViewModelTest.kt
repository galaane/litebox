package ai.id.vasperalabs.litebox.feature.admin.userscripts

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import ai.id.vasperalabs.litebox.core.database.LiteAppRepository
import ai.id.vasperalabs.litebox.core.domain.userscripts.UserScriptDiskStore
import ai.id.vasperalabs.litebox.core.model.DEFAULT_LITE_APP_KEY
import ai.id.vasperalabs.litebox.core.model.LiteApp
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.UserScriptRef
import ai.id.vasperalabs.litebox.core.network.HttpFetchResult
import ai.id.vasperalabs.litebox.core.prefs.PrefsRepository
import ai.id.vasperalabs.litebox.feature.admin.AdminToastKey
import ai.id.vasperalabs.litebox.feature.admin.ReadExternalScriptResult
import ai.id.vasperalabs.litebox.feature.admin.TestHttpFetcher
import ai.id.vasperalabs.litebox.feature.admin.UserScriptTransferGateway
import ai.id.vasperalabs.litebox.feature.admin.collectFlow
import ai.id.vasperalabs.litebox.feature.admin.openInMemoryLiteBoxDb
import ai.id.vasperalabs.litebox.feature.admin.openInMemoryPrefsDb
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import uniffi.litebox_core.UserScriptRunAt
import uniffi.litebox_core.parseUserscript
import uniffi.litebox_core.sanitizeFilename
import java.io.File
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class UserScriptsSettingsViewModelTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var liteBoxDriver: JdbcSqliteDriver
    private lateinit var prefsDriver: JdbcSqliteDriver
    private lateinit var liteAppRepository: LiteAppRepository
    private lateinit var prefsRepository: PrefsRepository
    private lateinit var filesDir: File
    private lateinit var userScriptDiskStore: UserScriptDiskStore
    private lateinit var fakeHttpFetcher: TestHttpFetcher
    private lateinit var fakeTransferGateway: FakeTransferGateway
    private val activeStores = mutableListOf<ViewModelStore>()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        val liteBox = openInMemoryLiteBoxDb()
        val prefs = openInMemoryPrefsDb()
        liteBoxDriver = liteBox.driver
        prefsDriver = prefs.driver

        liteAppRepository = LiteAppRepository(liteBox.db, liteBoxDriver, testDispatcher)
        prefsRepository = PrefsRepository(prefs.db, ioDispatcher = testDispatcher)
        filesDir = tempFolder.newFolder("litebox-userscripts-settings-files")
        userScriptDiskStore = UserScriptDiskStore(
            filesDir = filesDir,
            parseUserscriptFn = { raw, name -> parseUserscript(raw, name) },
            sanitizeFilenameFn = ::sanitizeFilename,
            ioDispatcher = testDispatcher,
        )
        fakeHttpFetcher = TestHttpFetcher()
        fakeTransferGateway = FakeTransferGateway()
    }

    @After
    fun tearDown() {
        activeStores.forEach { it.clear() }
        activeStores.clear()
        Dispatchers.resetMain()
        liteBoxDriver.close()
        prefsDriver.close()
    }

    @Test
    fun initAndToggleVisibility_loadsScriptsIncludingIncompatibleFlagAndPersistsToggle() =
        runTest(testDispatcher) {
            seedLiteApp("app-1", "Reader App", "https://reader.example/")
            val compatSource = compatibleScript(
                name = "Alpha Clean",
                version = "2.1",
                match = "https://reader.example/*",
            )
            userScriptDiskStore.saveScript(compatSource).getOrThrow().let { }
            liteAppRepository.addUserScriptToLiteApp("app-1", UserScriptRef("Alpha Clean.user.js"))

            val userscriptsDir = File(filesDir, UserScriptDiskStore.USERSCRIPTS_DIR_NAME).apply { mkdirs() }
            val incompatSource = """
                // ==UserScript==
                // @name Beta Incompatible
                // @version 1.0
                // @require https://cdn.example/lib.js
                // @match https://*/*
                // ==/UserScript==
                console.log('blocked');
            """.trimIndent()
            File(userscriptsDir, "Beta Incompatible.user.js").writeText(incompatSource, Charsets.UTF_8)

            val vm = createViewModel()
            advanceUntilIdle()

            val state = vm.state.value
            assertFalse(state.isLoading)
            assertTrue(state.userscriptsVisible)
            assertEquals(listOf("app-1"), state.allLiteApps.map { it.key })
            assertEquals(2, state.scripts.size)

            val compat = state.scripts[0]
            assertEquals("Alpha Clean.user.js", compat.fileName)
            assertEquals("Alpha Clean", compat.displayName)
            assertEquals("2.1", compat.version)
            assertEquals(UserScriptRunAt.DOCUMENT_IDLE, compat.runAt)
            assertEquals(listOf("https://reader.example/*"), compat.matchPatterns)
            assertTrue(compat.isCompatible)
            assertEquals(setOf("app-1"), compat.assignedLiteAppKeys)

            val incompat = state.scripts[1]
            assertEquals("Beta Incompatible.user.js", incompat.fileName)
            assertEquals("Beta Incompatible", incompat.displayName)
            assertFalse(incompat.isCompatible)
            assertTrue(incompat.assignedLiteAppKeys.isEmpty())

            vm.onEvent(UserScriptsSettingsEvent.ToggleUserscriptsVisible(false))
            advanceUntilIdle()
            assertFalse(vm.state.value.userscriptsVisible)
            assertFalse(prefsRepository.isUserscriptsVisible())

            vm.onEvent(UserScriptsSettingsEvent.ToggleUserscriptsVisible(true))
            advanceUntilIdle()
            assertTrue(vm.state.value.userscriptsVisible)
            assertTrue(prefsRepository.isUserscriptsVisible())
        }

    @Test
    fun manageAssignments_compatibleUpdatesDbWhileIncompatibleBlocksAttachAndShowsToast() =
        runTest(testDispatcher) {
            seedLiteApp("app-1", "One", "https://one.example/")
            seedLiteApp("app-2", "Two", "https://two.example/")
            val savedCompat = userScriptDiskStore.saveScript(compatibleScript(name = "Safe Helper")).getOrThrow()

            val userscriptsDir = File(filesDir, UserScriptDiskStore.USERSCRIPTS_DIR_NAME).apply { mkdirs() }
            File(userscriptsDir, "Unsafe Grant.user.js").writeText(
                """
                    // ==UserScript==
                    // @name Unsafe Grant
                    // @grant GM_setValue
                    // @match https://*/*
                    // ==/UserScript==
                    console.log('nope');
                """.trimIndent(),
                Charsets.UTF_8,
            )

            val vm = createViewModel()
            val effects = mutableListOf<UserScriptsSettingsEffect>()
            val collectJob = collectEffects(vm, effects)
            advanceUntilIdle()

            // Attach compatible script to app-1
            vm.onEvent(UserScriptsSettingsEvent.OpenManageAssignments(savedCompat.fileName))
            val modal = vm.state.value.activeModal as? UserScriptsSettingsModal.ManageLiteAppAssignments
            assertNotNull(modal)
            assertEquals(emptySet<String>(), modal!!.selectedKeys)

            vm.onEvent(UserScriptsSettingsEvent.ToggleAssignmentTarget("app-1"))
            vm.onEvent(UserScriptsSettingsEvent.SaveAssignments)
            advanceUntilIdle()

            assertNull(vm.state.value.activeModal)
            assertEquals(
                listOf(UserScriptRef(savedCompat.fileName)),
                liteAppRepository.getUserScriptsForLiteApp("app-1"),
            )
            assertTrue(
                effects.any {
                    it is UserScriptsSettingsEffect.ShowToast && it.key == AdminToastKey.USERSCRIPT_ASSIGNMENTS_SAVED
                },
            )
            assertEquals(
                setOf("app-1"),
                vm.state.value.scripts.first { it.fileName == savedCompat.fileName }.assignedLiteAppKeys,
            )

            // Re-open, switch app-1 off and app-2 on
            effects.clear()
            vm.onEvent(UserScriptsSettingsEvent.OpenManageAssignments(savedCompat.fileName))
            vm.onEvent(UserScriptsSettingsEvent.ToggleAssignmentTarget("app-1"))
            vm.onEvent(UserScriptsSettingsEvent.ToggleAssignmentTarget("app-2"))
            vm.onEvent(UserScriptsSettingsEvent.SaveAssignments)
            advanceUntilIdle()

            assertTrue(liteAppRepository.getUserScriptsForLiteApp("app-1").isEmpty())
            assertEquals(
                listOf(UserScriptRef(savedCompat.fileName)),
                liteAppRepository.getUserScriptsForLiteApp("app-2"),
            )

            // Incompatible script blocks attach and emits USERSCRIPT_INCOMPATIBLE
            effects.clear()
            vm.onEvent(UserScriptsSettingsEvent.OpenManageAssignments("Unsafe Grant.user.js"))
            vm.onEvent(UserScriptsSettingsEvent.ToggleAssignmentTarget("app-1"))
            vm.onEvent(UserScriptsSettingsEvent.SaveAssignments)
            advanceUntilIdle()

            assertTrue(liteAppRepository.getUserScriptsForLiteApp("app-1").isEmpty())
            assertTrue(
                effects.any {
                    it is UserScriptsSettingsEffect.ShowToast && it.key == AdminToastKey.USERSCRIPT_INCOMPATIBLE
                },
            )

            collectJob.cancel()
        }

    @Test
    fun createScript_validTemplateSavesAndEmitsNavigateToEditorAndInvalidRejects() =
        runTest(testDispatcher) {
            val vm = createViewModel()
            val effects = mutableListOf<UserScriptsSettingsEffect>()
            val collectJob = collectEffects(vm, effects)
            advanceUntilIdle()

            vm.onEvent(UserScriptsSettingsEvent.OpenCreateScript)
            assertTrue(vm.state.value.activeModal is UserScriptsSettingsModal.CreateScript)

            // Blank name rejected
            vm.onEvent(UserScriptsSettingsEvent.UpdateCreateScriptDraft(name = "   "))
            vm.onEvent(UserScriptsSettingsEvent.ConfirmCreateScript)
            advanceUntilIdle()
            val blankErr = vm.state.value.activeModal as? UserScriptsSettingsModal.CreateScript
            assertNotNull(blankErr?.error)
            assertTrue(userScriptDiskStore.listScripts().isEmpty())
            assertTrue(effects.none { it is UserScriptsSettingsEffect.NavigateToEditor })

            // Control-char injection rejected
            vm.onEvent(
                UserScriptsSettingsEvent.UpdateCreateScriptDraft(
                    name = "Evil\nName",
                    matchPattern = "https://*/*",
                ),
            )
            vm.onEvent(UserScriptsSettingsEvent.ConfirmCreateScript)
            advanceUntilIdle()
            assertNotNull((vm.state.value.activeModal as? UserScriptsSettingsModal.CreateScript)?.error)
            assertTrue(userScriptDiskStore.listScripts().isEmpty())

            // Non-HTTP(S)/* match pattern rejected
            vm.onEvent(
                UserScriptsSettingsEvent.UpdateCreateScriptDraft(
                    name = "Good Name",
                    matchPattern = "javascript:alert(1)",
                ),
            )
            vm.onEvent(UserScriptsSettingsEvent.ConfirmCreateScript)
            advanceUntilIdle()
            assertNotNull((vm.state.value.activeModal as? UserScriptsSettingsModal.CreateScript)?.error)
            assertTrue(userScriptDiskStore.listScripts().isEmpty())

            // Valid script with openEditorAfterCreate = true saves & emits NavigateToEditor + NotifyScriptsChanged
            vm.onEvent(
                UserScriptsSettingsEvent.UpdateCreateScriptDraft(
                    name = "Night Dimmer",
                    matchPattern = "https://*.example.com/*",
                    openEditorAfterCreate = true,
                ),
            )
            vm.onEvent(UserScriptsSettingsEvent.ConfirmCreateScript)
            advanceUntilIdle()

            assertNull(vm.state.value.activeModal)
            val saved = userScriptDiskStore.listScripts().single()
            assertEquals("Night Dimmer.user.js", saved.fileName)
            assertTrue(saved.record.isCompatible)
            assertEquals(
                listOf("https://*.example.com/*"),
                vm.state.value.scripts.single().matchPatterns,
            )
            assertTrue(UserScriptsSettingsEffect.NotifyScriptsChanged in effects)
            assertTrue(
                effects.any {
                    it == UserScriptsSettingsEffect.ShowToast(AdminToastKey.USERSCRIPT_CREATED, "Night Dimmer")
                },
            )
            assertTrue(UserScriptsSettingsEffect.NavigateToEditor("Night Dimmer.user.js") in effects)

            // Valid script with blank matchPattern defaults to *://*/* and openEditorAfterCreate = false
            effects.clear()
            vm.onEvent(UserScriptsSettingsEvent.OpenCreateScript)
            vm.onEvent(
                UserScriptsSettingsEvent.UpdateCreateScriptDraft(
                    name = "Global Helper",
                    matchPattern = "   ",
                    openEditorAfterCreate = false,
                ),
            )
            vm.onEvent(UserScriptsSettingsEvent.ConfirmCreateScript)
            advanceUntilIdle()

            assertEquals(2, userScriptDiskStore.listScripts().size)
            assertEquals(
                listOf("*://*/*"),
                vm.state.value.scripts.first { it.fileName == "Global Helper.user.js" }.matchPatterns,
            )
            assertTrue(effects.none { it is UserScriptsSettingsEffect.NavigateToEditor })

            collectJob.cancel()
        }

    @Test
    fun deleteScript_removesDiskFileAndAllLiteAppAttachments() = runTest(testDispatcher) {
        seedLiteApp(DEFAULT_LITE_APP_KEY, "Defaults", "")
        seedLiteApp("app-1", "One", "https://one.example/")
        seedLiteApp("app-2", "Two", "https://two.example/")
        val saved = userScriptDiskStore.saveScript(compatibleScript(name = "Delete Me")).getOrThrow()
        val scriptRef = UserScriptRef(saved.fileName)
        liteAppRepository.addUserScriptToLiteApp("app-1", scriptRef)
        liteAppRepository.addUserScriptToLiteApp("app-2", scriptRef)
        liteAppRepository.addUserScriptToLiteApp(DEFAULT_LITE_APP_KEY, scriptRef)

        val vm = createViewModel()
        val effects = mutableListOf<UserScriptsSettingsEffect>()
        val collectJob = collectEffects(vm, effects)
        advanceUntilIdle()

        vm.onEvent(UserScriptsSettingsEvent.RequestDeleteScript(saved.fileName))
        val confirmModal = vm.state.value.activeModal as? UserScriptsSettingsModal.ConfirmDeleteScript
        assertNotNull(confirmModal)
        assertEquals(saved.fileName, confirmModal!!.fileName)
        assertEquals(2, confirmModal.attachedCount)

        vm.onEvent(UserScriptsSettingsEvent.ConfirmDeleteScript)
        advanceUntilIdle()

        assertNull(vm.state.value.activeModal)
        assertTrue(userScriptDiskStore.listScripts().isEmpty())
        assertTrue(userScriptDiskStore.readRawSource(saved.fileName).isFailure)
        assertTrue(liteAppRepository.getUserScriptsForLiteApp("app-1").isEmpty())
        assertTrue(liteAppRepository.getUserScriptsForLiteApp("app-2").isEmpty())
        assertTrue(liteAppRepository.getUserScriptsForLiteApp(DEFAULT_LITE_APP_KEY).isEmpty())
        assertTrue(vm.state.value.scripts.isEmpty())
        assertTrue(UserScriptsSettingsEffect.NotifyScriptsChanged in effects)
        assertTrue(
            effects.any {
                it == UserScriptsSettingsEffect.ShowToast(AdminToastKey.USERSCRIPT_DELETED, "Delete Me")
            },
        )

        collectJob.cancel()
    }

    @Test
    fun externalScriptReview_safImportAndActionViewInspectCompatibilityAndAttach() =
        runTest(testDispatcher) {
            seedLiteApp("app-1", "Social", "https://social.example/")
            val goodSource = compatibleScript(name = "SAF Helper", version = "3.0")
            val incompatSource = """
                // ==UserScript==
                // @name Evil GM Script
                // @grant GM_setValue
                // @match https://*/*
                // ==/UserScript==
                GM_setValue('k', 'v');
            """.trimIndent()

            fakeTransferGateway.onRead = { uri ->
                when (uri) {
                    "content://docs/good.user.js" -> Result.success(
                        ReadExternalScriptResult("good-helper.user.js", goodSource),
                    )
                    else -> Result.failure(IOException("Unreadable URI"))
                }
            }

            val vm = createViewModel()
            val effects = mutableListOf<UserScriptsSettingsEffect>()
            val collectJob = collectEffects(vm, effects)
            advanceUntilIdle()

            // Request local SAF picker emits OpenLocalScriptPicker
            vm.onEvent(UserScriptsSettingsEvent.RequestImportLocalScript)
            runCurrent()
            assertTrue(UserScriptsSettingsEffect.OpenLocalScriptPicker in effects)

            // Failed SAF read emits USERSCRIPT_READ_FAILED without opening modal
            effects.clear()
            vm.onEvent(UserScriptsSettingsEvent.ImportExternalUri("content://docs/broken.user.js"))
            advanceUntilIdle()
            assertNull(vm.state.value.activeModal)
            assertTrue(
                effects.any {
                    it is UserScriptsSettingsEffect.ShowToast && it.key == AdminToastKey.USERSCRIPT_READ_FAILED
                },
            )

            // Successful SAF read opens ReviewExternalScript, attaches selected Lite-App, and saves
            effects.clear()
            vm.onEvent(UserScriptsSettingsEvent.ImportExternalUri("content://docs/good.user.js"))
            advanceUntilIdle()

            val reviewModal = vm.state.value.activeModal as? UserScriptsSettingsModal.ReviewExternalScript
            assertNotNull(reviewModal)
            assertEquals("SAF Helper", reviewModal!!.parsedDisplayName)
            assertEquals("3.0", reviewModal.parsedVersion)
            assertTrue(reviewModal.isCompatible)
            assertNull(reviewModal.error)
            assertEquals(listOf("app-1"), reviewModal.attachTargets.map { it.key })

            vm.onEvent(UserScriptsSettingsEvent.ToggleExternalReviewTarget("app-1"))
            vm.onEvent(UserScriptsSettingsEvent.ConfirmReviewInstall)
            advanceUntilIdle()

            assertNull(vm.state.value.activeModal)
            val installed = userScriptDiskStore.listScripts().single()
            assertEquals("SAF Helper", installed.record.displayName)
            assertEquals(
                listOf(UserScriptRef(installed.fileName)),
                liteAppRepository.getUserScriptsForLiteApp("app-1"),
            )
            assertTrue(UserScriptsSettingsEffect.NotifyScriptsChanged in effects)
            assertTrue(
                effects.any {
                    it == UserScriptsSettingsEffect.ShowToast(AdminToastKey.USERSCRIPT_IMPORTED, "SAF Helper")
                },
            )

            // Direct ACTION_VIEW PresentExternalScriptReview with @grant GM_setValue refuses Confirm Install
            effects.clear()
            vm.onEvent(
                UserScriptsSettingsEvent.PresentExternalScriptReview(
                    suggestedFileName = "evil.user.js",
                    rawSource = incompatSource,
                ),
            )
            advanceUntilIdle()

            val blockedReview = vm.state.value.activeModal as? UserScriptsSettingsModal.ReviewExternalScript
            assertNotNull(blockedReview)
            assertEquals("Evil GM Script", blockedReview!!.parsedDisplayName)
            assertFalse(blockedReview.isCompatible)
            assertNotNull(blockedReview.error)

            vm.onEvent(UserScriptsSettingsEvent.ConfirmReviewInstall)
            advanceUntilIdle()

            assertEquals(1, userScriptDiskStore.listScripts().size)
            assertTrue(
                effects.any {
                    it is UserScriptsSettingsEffect.ShowToast && it.key == AdminToastKey.USERSCRIPT_INCOMPATIBLE
                },
            )

            collectJob.cancel()
        }

    @Test
    fun installFromUrl_enforcesHttpsOrLoopbackRejectsCleartextAndOpensReviewModal() =
        runTest(testDispatcher) {
            seedLiteApp("app-1", "Dev Target", "https://dev.example/")
            val loopbackScript = compatibleScript(name = "Dev Helper", version = "0.9")

            fakeHttpFetcher.onFetch = { url, _, _, _ ->
                when (url) {
                    "https://scripts.example/redirect-downgrade.user.js" -> Result.success(
                        HttpFetchResult(
                            statusCode = 200,
                            finalUrl = "http://insecure.example/downgraded.user.js",
                            bodyBytes = loopbackScript.toByteArray(Charsets.UTF_8),
                            contentType = "application/javascript",
                        ),
                    )
                    "http://127.0.0.1:8080/dev-helper.user.js" -> Result.success(
                        HttpFetchResult(
                            statusCode = 200,
                            finalUrl = url,
                            bodyBytes = loopbackScript.toByteArray(Charsets.UTF_8),
                            contentType = "application/javascript",
                        ),
                    )
                    else -> Result.failure(IOException("Unexpected fetch: $url"))
                }
            }

            val vm = createViewModel()
            advanceUntilIdle()

            // Cleartext remote HTTP rejected before hitting fetcher
            vm.onEvent(UserScriptsSettingsEvent.OpenInstallFromUrl)
            vm.onEvent(UserScriptsSettingsEvent.UpdateInstallUrlDraft("http://remote.example/script.user.js"))
            vm.onEvent(UserScriptsSettingsEvent.ConfirmFetchInstallFromUrl)
            advanceUntilIdle()
            assertNotNull((vm.state.value.activeModal as? UserScriptsSettingsModal.InstallFromUrl)?.error)
            assertTrue(fakeHttpFetcher.recordedCalls.isEmpty())

            // Non-HTTP scheme rejected before hitting fetcher
            vm.onEvent(UserScriptsSettingsEvent.UpdateInstallUrlDraft("javascript:alert(1)"))
            vm.onEvent(UserScriptsSettingsEvent.ConfirmFetchInstallFromUrl)
            advanceUntilIdle()
            assertNotNull((vm.state.value.activeModal as? UserScriptsSettingsModal.InstallFromUrl)?.error)
            assertTrue(fakeHttpFetcher.recordedCalls.isEmpty())

            // Redirect downgrade to external cleartext HTTP rejected
            vm.onEvent(
                UserScriptsSettingsEvent.UpdateInstallUrlDraft("https://scripts.example/redirect-downgrade.user.js"),
            )
            vm.onEvent(UserScriptsSettingsEvent.ConfirmFetchInstallFromUrl)
            advanceUntilIdle()
            assertNotNull((vm.state.value.activeModal as? UserScriptsSettingsModal.InstallFromUrl)?.error)
            assertTrue(vm.state.value.activeModal is UserScriptsSettingsModal.InstallFromUrl)

            // Loopback HTTP allowed, fetches with 1 MiB cap, and transitions into ReviewExternalScript
            vm.onEvent(UserScriptsSettingsEvent.UpdateInstallUrlDraft("http://127.0.0.1:8080/dev-helper.user.js"))
            vm.onEvent(UserScriptsSettingsEvent.ConfirmFetchInstallFromUrl)
            advanceUntilIdle()

            assertEquals(UserScriptDiskStore.MAX_USERSCRIPT_BYTES, fakeHttpFetcher.recordedCalls.last().maxBytes)
            val review = vm.state.value.activeModal as? UserScriptsSettingsModal.ReviewExternalScript
            assertNotNull(review)
            assertEquals("dev-helper.user.js", review!!.suggestedFileName)
            assertEquals("Dev Helper", review.parsedDisplayName)
            assertTrue(review.isCompatible)

            vm.onEvent(UserScriptsSettingsEvent.ToggleExternalReviewTarget("app-1"))
            vm.onEvent(UserScriptsSettingsEvent.ConfirmReviewInstall)
            advanceUntilIdle()

            assertNull(vm.state.value.activeModal)
            val saved = userScriptDiskStore.listScripts().single()
            assertEquals("Dev Helper", saved.record.displayName)
            assertEquals(
                listOf(UserScriptRef(saved.fileName)),
                liteAppRepository.getUserScriptsForLiteApp("app-1"),
            )
        }

    @Test
    fun refreshOnHostStart_updatesScriptsWhilePreservingOpenCreateModal() = runTest(testDispatcher) {
        val firstSource = compatibleScript(name = "First Script")
        userScriptDiskStore.saveScript(firstSource).getOrThrow().let { }

        val vm = createViewModel()
        advanceUntilIdle()

        vm.onEvent(UserScriptsSettingsEvent.OpenCreateScript)
        vm.onEvent(UserScriptsSettingsEvent.UpdateCreateScriptDraft(name = "Draft In Progress"))

        // External disk + DB additions before host resume
        userScriptDiskStore.saveScript(compatibleScript(name = "Second Script")).getOrThrow().let { }
        seedLiteApp("new-app", "New App", "https://new.example/")

        vm.refreshOnHostStart()
        advanceUntilIdle()

        assertEquals(2, vm.state.value.scripts.size)
        assertEquals(listOf("new-app"), vm.state.value.allLiteApps.map { it.key })

        val preservedModal = vm.state.value.activeModal as? UserScriptsSettingsModal.CreateScript
        assertNotNull(preservedModal)
        assertEquals("Draft In Progress", preservedModal!!.nameDraft)
    }

    @Test
    fun dismissMidFetch_cancelsInFlightUrlFetchWithoutOpeningReviewModal() = runTest(testDispatcher) {
        val gate = CompletableDeferred<Unit>()
        fakeHttpFetcher.onFetch = { url, _, _, _ ->
            gate.await()
            Result.success(
                HttpFetchResult(
                    statusCode = 200,
                    finalUrl = url,
                    bodyBytes = compatibleScript(name = "Late Script").toByteArray(Charsets.UTF_8),
                    contentType = "application/javascript",
                ),
            )
        }

        val vm = createViewModel()
        advanceUntilIdle()

        vm.onEvent(UserScriptsSettingsEvent.OpenInstallFromUrl)
        vm.onEvent(UserScriptsSettingsEvent.UpdateInstallUrlDraft("https://slow.example/late.user.js"))
        vm.onEvent(UserScriptsSettingsEvent.ConfirmFetchInstallFromUrl)
        runCurrent()
        assertTrue((vm.state.value.activeModal as? UserScriptsSettingsModal.InstallFromUrl)?.isFetching == true)

        vm.onEvent(UserScriptsSettingsEvent.DismissModal)
        assertNull(vm.state.value.activeModal)

        gate.complete(Unit)
        advanceUntilIdle()
        assertNull(vm.state.value.activeModal)
        assertTrue(userScriptDiskStore.listScripts().isEmpty())
    }

    @Test
    fun dismissModal_whileExternalImportInFlight_cancelsJobAndPreventsStaleModal() =
        runTest(testDispatcher) {
            val externalScript = compatibleScript(name = "External Slow", body = "console.log('ext');")
            val importGate = CompletableDeferred<Unit>()

            fakeTransferGateway.onRead = { uri ->
                if (uri == "content://docs/slow-import.user.js") {
                    importGate.await()
                    Result.success(ReadExternalScriptResult("slow-import.user.js", externalScript))
                } else {
                    Result.failure(IOException("Unexpected URI: $uri"))
                }
            }

            val vm = createViewModel()
            val effects = mutableListOf<UserScriptsSettingsEffect>()
            val collectJob = collectEffects(vm, effects)
            advanceUntilIdle()

            // External content:// import in-flight while activeModal == null
            vm.onEvent(UserScriptsSettingsEvent.ImportExternalUri("content://docs/slow-import.user.js"))
            runCurrent()
            assertNull(vm.state.value.activeModal)

            vm.dismissModal()
            importGate.complete(Unit)
            advanceUntilIdle()
            assertNull(vm.state.value.activeModal)
            assertTrue(effects.isEmpty())
            assertTrue(userScriptDiskStore.listScripts().isEmpty())

            collectJob.cancel()
        }

    @Test
    fun refreshIfStale_andOpenLibrary_handleDiskRevisionChangesAndNavigation() = runTest(testDispatcher) {
        val vm = createViewModel()
        val effects = mutableListOf<UserScriptsSettingsEffect>()
        val collectJob = collectEffects(vm, effects)
        advanceUntilIdle()
        assertTrue(vm.state.value.scripts.isEmpty())

        // External write increments UserScriptDiskStore.mutationRevision without calling markStale()
        userScriptDiskStore.saveScript(compatibleScript(name = "Sibling Installed")).getOrThrow().let { }
        vm.refreshIfStale()
        advanceUntilIdle()
        assertEquals(listOf("Sibling Installed.user.js"), vm.state.value.scripts.map { it.fileName })

        vm.onEvent(UserScriptsSettingsEvent.OpenLibrary)
        runCurrent()
        assertTrue(UserScriptsSettingsEffect.NavigateToLibrary in effects)

        collectJob.cancel()
    }

    private fun createViewModel(): UserScriptsSettingsViewModel {
        val store = ViewModelStore().also { activeStores += it }
        val factory = object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                require(modelClass.isAssignableFrom(UserScriptsSettingsViewModel::class.java))
                return requireNotNull(
                    modelClass.cast(
                        UserScriptsSettingsViewModel(
                            userScriptDiskStore = userScriptDiskStore,
                            liteAppRepository = liteAppRepository,
                            prefsRepository = prefsRepository,
                            httpFetcher = fakeHttpFetcher,
                            userScriptTransferGateway = fakeTransferGateway,
                            parseUserscriptFn = { raw, name -> parseUserscript(raw, name) },
                            ioDispatcher = testDispatcher,
                            defaultDispatcher = testDispatcher,
                        ),
                    ),
                )
            }
        }
        return ViewModelProvider(store, factory)[UserScriptsSettingsViewModel::class.java]
    }

    private fun TestScope.collectEffects(
        vm: UserScriptsSettingsViewModel,
        target: MutableList<UserScriptsSettingsEffect>,
    ): Job = collectFlow(vm.effects, target)

    private suspend fun seedLiteApp(key: String, name: String, startUrl: String) {
        liteAppRepository.upsertLiteApp(
            LiteApp(
                key = key,
                name = name,
                startUrl = startUrl,
                sandbox = Sandbox.DEFAULT.suffix,
                displayOrder = 0L,
            ),
        )
    }

    private class FakeTransferGateway : UserScriptTransferGateway {
        var onRead: suspend (String) -> Result<ReadExternalScriptResult> = {
            Result.failure(IOException("Unconfigured FakeTransferGateway"))
        }

        override suspend fun readExternalScriptUri(uriString: String): Result<ReadExternalScriptResult> =
            onRead(uriString)
    }

    companion object {
        private fun compatibleScript(
            name: String,
            version: String = "1.0",
            match: String = "https://*/*",
            body: String = "console.log('ok');",
        ): String = """
            // ==UserScript==
            // @name $name
            // @version $version
            // @run-at document-idle
            // @match $match
            // @grant none
            // ==/UserScript==
            $body
        """.trimIndent()
    }
}
