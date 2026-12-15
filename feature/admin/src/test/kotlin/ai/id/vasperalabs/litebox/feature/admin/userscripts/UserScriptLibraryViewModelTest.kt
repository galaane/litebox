package ai.id.vasperalabs.litebox.feature.admin.userscripts

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import ai.id.vasperalabs.litebox.core.database.LiteAppRepository
import ai.id.vasperalabs.litebox.core.domain.userscripts.UserScriptDiskStore
import ai.id.vasperalabs.litebox.core.model.LiteApp
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.UserScriptRef
import ai.id.vasperalabs.litebox.core.network.HttpFetchResult
import ai.id.vasperalabs.litebox.core.prefs.PrefsRepository
import ai.id.vasperalabs.litebox.feature.admin.AdminToastKey
import ai.id.vasperalabs.litebox.feature.admin.TestHttpFetcher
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
import uniffi.litebox_core.UserScriptRecord
import uniffi.litebox_core.parseUserscript
import uniffi.litebox_core.sanitizeFilename
import uniffi.litebox_core.verifyChecksums
import java.io.File
import java.io.IOException
import java.security.MessageDigest

@OptIn(ExperimentalCoroutinesApi::class)
class UserScriptLibraryViewModelTest {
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
    private val activeStores = mutableListOf<ViewModelStore>()
    private var bundledCatalogJson: String = DEFAULT_BUNDLED_USERSCRIPTS_JSON

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        val liteBox = openInMemoryLiteBoxDb()
        val prefs = openInMemoryPrefsDb()
        liteBoxDriver = liteBox.driver
        prefsDriver = prefs.driver

        liteAppRepository = LiteAppRepository(liteBox.db, liteBoxDriver, testDispatcher)
        prefsRepository = PrefsRepository(prefs.db, ioDispatcher = testDispatcher)
        filesDir = tempFolder.newFolder("litebox-userscript-library-files")
        userScriptDiskStore = UserScriptDiskStore(
            filesDir = filesDir,
            parseUserscriptFn = { raw, name -> parseUserscript(raw, name) },
            sanitizeFilenameFn = ::sanitizeFilename,
            ioDispatcher = testDispatcher,
        )
        fakeHttpFetcher = TestHttpFetcher()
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
    fun libraryCatalog_bundledInstallUsesSlug_reinstallOverwritesInPlacePreservingAttachments() =
        runTest(testDispatcher) {
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = "app-1",
                    name = "Docs",
                    startUrl = "https://docs.example/",
                    sandbox = Sandbox.DEFAULT.suffix,
                    displayOrder = 0L,
                ),
            )
            val vm = createViewModel()
            val effects = mutableListOf<UserScriptLibraryEffect>()
            val collectJob = collectEffects(vm, effects)
            advanceUntilIdle()

            vm.onEvent(UserScriptLibraryEvent.LoadLibrary())
            advanceUntilIdle()

            val lib = vm.state.value
            assertFalse(lib.isLoading)
            assertFalse(lib.usingCustomCatalog)
            assertEquals(listOf("Navigation", "Appearance"), lib.categories)
            assertEquals(2, lib.items.size)

            // Category & search filters
            vm.onEvent(UserScriptLibraryEvent.SelectLibraryCategory("Appearance"))
            assertEquals(listOf("night-reader"), vm.state.value.visibleItems.map { it.item.id })
            vm.onEvent(UserScriptLibraryEvent.SelectLibraryCategory(null))
            vm.onEvent(UserScriptLibraryEvent.UpdateLibrarySearchQuery("scroll"))
            assertEquals(listOf("scroll-to-top"), vm.state.value.visibleItems.map { it.item.id })
            vm.onEvent(UserScriptLibraryEvent.UpdateLibrarySearchQuery(""))

            // Bundled install preserves catalog slug filename ("scroll-to-top.user.js"), NOT @name
            vm.onEvent(UserScriptLibraryEvent.PreviewLibraryScript("scroll-to-top"))
            advanceUntilIdle()
            val preview = vm.state.value.activeModal as? UserScriptLibraryModal.PreviewLibraryScript
            assertNotNull(preview)
            assertTrue(preview!!.isCompatible)
            assertFalse(preview.isInstalled)

            vm.onEvent(UserScriptLibraryEvent.ConfirmInstallLibraryScript)
            advanceUntilIdle()

            assertNull(vm.state.value.activeModal)
            val saved = userScriptDiskStore.listScripts().single()
            assertEquals("scroll-to-top.user.js", saved.fileName)
            assertEquals(
                "scroll-to-top.user.js",
                vm.state.value.items.first { it.item.id == "scroll-to-top" }.installedFileName,
            )
            assertTrue(UserScriptLibraryEffect.NotifyScriptsChanged in effects)
            assertTrue(
                effects.any {
                    it == UserScriptLibraryEffect.ShowToast(
                        AdminToastKey.USERSCRIPT_INSTALLED,
                        "Scroll to Top Button",
                    )
                },
            )

            // Attach script to app-1, update catalog script source, and Reinstall -> overwrites in-place!
            liteAppRepository.addUserScriptToLiteApp("app-1", UserScriptRef("scroll-to-top.user.js"))
            val updatedSource = compatibleScript(
                name = "Scroll Top V2",
                version = "2.0",
                body = "console.log('reinstalled-v2');",
            )
            bundledCatalogJson = buildBundledCatalogJson(scrollSource = updatedSource)
            vm.onEvent(UserScriptLibraryEvent.LoadLibrary())
            advanceUntilIdle()
            assertEquals(
                "scroll-to-top.user.js",
                vm.state.value.items.first { it.item.id == "scroll-to-top" }.installedFileName,
            )

            vm.onEvent(UserScriptLibraryEvent.PreviewLibraryScript("scroll-to-top"))
            advanceUntilIdle()
            val reinstallPreview = vm.state.value.activeModal as? UserScriptLibraryModal.PreviewLibraryScript
            assertNotNull(reinstallPreview)
            assertTrue(reinstallPreview!!.isInstalled)
            vm.onEvent(UserScriptLibraryEvent.ConfirmInstallLibraryScript)
            advanceUntilIdle()

            assertEquals(1, userScriptDiskStore.listScripts().size)
            assertEquals(updatedSource, userScriptDiskStore.readRawSource("scroll-to-top.user.js").getOrThrow())
            assertEquals(
                listOf(UserScriptRef("scroll-to-top.user.js")),
                liteAppRepository.getUserScriptsForLiteApp("app-1"),
            )

            collectJob.cancel()
        }

    @Test
    fun libraryCustomCatalog_replacesBundledFallsBackOnErrorAndResetsToBundled() =
        runTest(testDispatcher) {
            var remoteCatalogResponse: Result<HttpFetchResult> = Result.success(
                HttpFetchResult(
                    statusCode = 200,
                    finalUrl = "https://custom.example/userscripts.json",
                    bodyBytes = """
                        {
                          "scripts": [
                            {
                              "id": "custom-only",
                              "name": "Custom Remote Script",
                              "category": "Custom",
                              "file_name": "custom-remote.user.js",
                              "url": "https://custom.example/custom-remote.user.js"
                            }
                          ]
                        }
                    """.trimIndent().toByteArray(Charsets.UTF_8),
                    contentType = "application/json",
                ),
            )
            fakeHttpFetcher.onFetch = { _, _, _, _ -> remoteCatalogResponse }

            val vm = createViewModel()
            val effects = mutableListOf<UserScriptLibraryEffect>()
            val collectJob = collectEffects(vm, effects)

            vm.onEvent(UserScriptLibraryEvent.LoadLibrary())
            advanceUntilIdle()
            assertEquals(2, vm.state.value.items.size)

            // Reject external cleartext URL without touching prefs or network
            vm.onEvent(UserScriptLibraryEvent.OpenCustomCatalogModal)
            vm.onEvent(UserScriptLibraryEvent.UpdateCustomCatalogUrlDraft("http://evil.example/catalog.json"))
            vm.onEvent(UserScriptLibraryEvent.SaveCustomCatalogUrl)
            advanceUntilIdle()

            val modalWithError = vm.state.value.activeModal as? UserScriptLibraryModal.CustomUserScriptCatalogUrl
            assertNotNull(modalWithError?.error)
            assertNull(prefsRepository.getCustomUserScriptsLibraryUrl())
            assertTrue(fakeHttpFetcher.recordedCalls.isEmpty())

            // Valid HTTPS URL replaces bundled catalog
            vm.onEvent(
                UserScriptLibraryEvent.UpdateCustomCatalogUrlDraft("https://custom.example/userscripts.json"),
            )
            vm.onEvent(UserScriptLibraryEvent.SaveCustomCatalogUrl)
            advanceUntilIdle()

            assertNull(vm.state.value.activeModal)
            assertEquals(
                "https://custom.example/userscripts.json",
                prefsRepository.getCustomUserScriptsLibraryUrl(),
            )
            assertTrue(vm.state.value.usingCustomCatalog)
            assertNull(vm.state.value.bannerMessage)
            assertEquals(listOf("custom-only"), vm.state.value.items.map { it.item.id })
            assertTrue(
                effects.any { it == UserScriptLibraryEffect.ShowToast(AdminToastKey.CATALOG_UPDATED) },
            )

            // Valid empty custom catalog also replaces bundled catalog (doesn't fall back)
            remoteCatalogResponse = Result.success(
                HttpFetchResult(
                    statusCode = 200,
                    finalUrl = "https://custom.example/userscripts.json",
                    bodyBytes = """{"scripts":[]}""".toByteArray(Charsets.UTF_8),
                    contentType = "application/json",
                ),
            )
            vm.onEvent(UserScriptLibraryEvent.LoadLibrary(forceNetwork = true))
            advanceUntilIdle()
            assertTrue(vm.state.value.usingCustomCatalog)
            assertTrue(vm.state.value.items.isEmpty())
            assertNull(vm.state.value.bannerMessage)

            // Remote HTTP 500 falls back to bundled catalog with non-blocking banner
            remoteCatalogResponse = Result.success(
                HttpFetchResult(
                    statusCode = 500,
                    finalUrl = "https://custom.example/userscripts.json",
                    bodyBytes = "Server Error".toByteArray(Charsets.UTF_8),
                    contentType = "text/plain",
                ),
            )
            vm.onEvent(UserScriptLibraryEvent.LoadLibrary(forceNetwork = true))
            advanceUntilIdle()
            assertFalse(vm.state.value.usingCustomCatalog)
            assertNotNull(vm.state.value.bannerMessage)
            assertEquals(2, vm.state.value.items.size)

            // Reset to bundled clears pref & banner and emits CATALOG_RESET
            effects.clear()
            vm.onEvent(UserScriptLibraryEvent.ResetCustomCatalogUrl)
            advanceUntilIdle()
            assertNull(prefsRepository.getCustomUserScriptsLibraryUrl())
            assertNull(vm.state.value.customCatalogUrl)
            assertFalse(vm.state.value.usingCustomCatalog)
            assertNull(vm.state.value.bannerMessage)
            assertEquals(2, vm.state.value.items.size)
            assertTrue(
                effects.any { it == UserScriptLibraryEffect.ShowToast(AdminToastKey.CATALOG_RESET) },
            )

            collectJob.cancel()
        }

    @Test
    fun libraryRemoteInstall_enforcesSha256AndMd5ViaRustWhenPresentAndBlocksMismatch() =
        runTest(testDispatcher) {
            val goodSource = compatibleScript(name = "Verified Both", body = "console.log('verified');")
            val goodBytes = goodSource.toByteArray(Charsets.UTF_8)
            val goodSha256 = sha256Hex(goodBytes)
            val goodMd5 = md5Hex(goodBytes)
            val wrongSha256 = "0".repeat(64)
            val wrongMd5 = "0".repeat(32)

            val remoteCatalog = """
                {
                  "scripts": [
                    {
                      "id": "good-both",
                      "name": "Verified Both",
                      "file_name": "good-both.user.js",
                      "url": "https://cdn.example/good-both.user.js",
                      "sha256": "$goodSha256",
                      "md5": "$goodMd5"
                    },
                    {
                      "id": "bad-sha",
                      "name": "Bad Sha",
                      "file_name": "bad-sha.user.js",
                      "url": "https://cdn.example/bad-sha.user.js",
                      "sha256": "$wrongSha256",
                      "md5": "$goodMd5"
                    },
                    {
                      "id": "bad-md5",
                      "name": "Bad Md5",
                      "file_name": "bad-md5.user.js",
                      "url": "https://cdn.example/bad-md5.user.js",
                      "sha256": "$goodSha256",
                      "md5": "$wrongMd5"
                    },
                    {
                      "id": "binary-payload",
                      "name": "Binary Payload",
                      "file_name": "binary.user.js",
                      "url": "https://cdn.example/binary.user.js"
                    }
                  ]
                }
            """.trimIndent()

            prefsRepository.setCustomUserScriptsLibraryUrl("https://cdn.example/catalog.json")
            fakeHttpFetcher.onFetch = { url, _, _, _ ->
                when (url) {
                    "https://cdn.example/catalog.json" -> Result.success(
                        HttpFetchResult(200, url, remoteCatalog.toByteArray(Charsets.UTF_8), "application/json"),
                    )
                    "https://cdn.example/good-both.user.js",
                    "https://cdn.example/bad-sha.user.js",
                    "https://cdn.example/bad-md5.user.js",
                    -> Result.success(
                        HttpFetchResult(200, url, goodBytes, "application/javascript"),
                    )
                    "https://cdn.example/binary.user.js" -> Result.success(
                        HttpFetchResult(
                            200,
                            url,
                            byteArrayOf(0xFF.toByte(), 0xFE.toByte(), 0x00, 0x01),
                            "application/octet-stream",
                        ),
                    )
                    else -> Result.failure(IOException("Unexpected URL: $url"))
                }
            }

            val vm = createViewModel()
            val effects = mutableListOf<UserScriptLibraryEffect>()
            val collectJob = collectEffects(vm, effects)

            vm.onEvent(UserScriptLibraryEvent.LoadLibrary())
            advanceUntilIdle()
            assertEquals(4, vm.state.value.items.size)

            // SHA-256 mismatch blocked even when MD5 matches
            vm.onEvent(UserScriptLibraryEvent.PreviewLibraryScript("bad-sha"))
            advanceUntilIdle()
            assertNull(vm.state.value.activeModal)
            assertTrue(userScriptDiskStore.listScripts().isEmpty())
            assertTrue(effects.any { it == UserScriptLibraryEffect.ShowToast(AdminToastKey.OPERATION_FAILED) })

            // MD5 mismatch blocked even when SHA-256 matches
            effects.clear()
            vm.onEvent(UserScriptLibraryEvent.PreviewLibraryScript("bad-md5"))
            advanceUntilIdle()
            assertNull(vm.state.value.activeModal)
            assertTrue(userScriptDiskStore.listScripts().isEmpty())
            assertTrue(effects.any { it == UserScriptLibraryEffect.ShowToast(AdminToastKey.OPERATION_FAILED) })

            // Invalid UTF-8 binary payload rejected cleanly
            effects.clear()
            vm.onEvent(UserScriptLibraryEvent.PreviewLibraryScript("binary-payload"))
            advanceUntilIdle()
            assertNull(vm.state.value.activeModal)
            assertTrue(userScriptDiskStore.listScripts().isEmpty())
            assertTrue(effects.any { it == UserScriptLibraryEffect.ShowToast(AdminToastKey.USERSCRIPT_READ_FAILED) })

            // Matching SHA-256 + MD5 opens preview and installs cleanly with slug filename
            effects.clear()
            vm.onEvent(UserScriptLibraryEvent.PreviewLibraryScript("good-both"))
            advanceUntilIdle()
            val preview = vm.state.value.activeModal as? UserScriptLibraryModal.PreviewLibraryScript
            assertNotNull(preview)
            assertEquals(goodSource, preview!!.rawSource)
            assertTrue(preview.isCompatible)

            vm.onEvent(UserScriptLibraryEvent.ConfirmInstallLibraryScript)
            advanceUntilIdle()
            assertNull(vm.state.value.activeModal)
            val saved = userScriptDiskStore.listScripts().single()
            assertEquals("good-both.user.js", saved.fileName)
            assertEquals(goodSource, userScriptDiskStore.readRawSource("good-both.user.js").getOrThrow())

            collectJob.cancel()
        }

    @Test
    fun libraryCustomCatalog_assetsContainerSchema_parsesAndInstallsWithChecksum() =
        runTest(testDispatcher) {
            val remoteSource = compatibleScript(name = "Asset Scroll Helper", body = "console.log('asset');")
            val remoteBytes = remoteSource.toByteArray(Charsets.UTF_8)
            val digest = sha256Hex(remoteBytes)
            val assetsCatalogJson = """
                {
                  "assets": [
                    {
                      "directory_name": "fonts",
                      "files": [
                        {
                          "url": "https://cdn.example/fonts/mono.woff2",
                          "filename": "mono.woff2"
                        }
                      ]
                    },
                    {
                      "directory_name": "userscripts",
                      "files": [
                        {
                          "url": "https://cdn.example/scripts/asset-scroll.user.js",
                          "filename": "asset-scroll.user.js",
                          "sha256": "$digest"
                        }
                      ]
                    }
                  ]
                }
            """.trimIndent()

            prefsRepository.setCustomUserScriptsLibraryUrl("https://cdn.example/index.json")
            fakeHttpFetcher.onFetch = { url, _, _, _ ->
                when (url) {
                    "https://cdn.example/index.json" -> Result.success(
                        HttpFetchResult(200, url, assetsCatalogJson.toByteArray(Charsets.UTF_8), "application/json"),
                    )
                    "https://cdn.example/scripts/asset-scroll.user.js" -> Result.success(
                        HttpFetchResult(200, url, remoteBytes, "application/javascript"),
                    )
                    else -> Result.failure(IOException("Unexpected URL: $url"))
                }
            }

            val vm = createViewModel()
            vm.onEvent(UserScriptLibraryEvent.LoadLibrary())
            advanceUntilIdle()

            assertTrue(vm.state.value.usingCustomCatalog)
            val item = vm.state.value.items.single().item
            assertEquals("asset-scroll.user.js", item.fileName)

            vm.onEvent(UserScriptLibraryEvent.PreviewLibraryScript(item.id))
            advanceUntilIdle()
            assertTrue((vm.state.value.activeModal as? UserScriptLibraryModal.PreviewLibraryScript)?.isCompatible == true)

            vm.onEvent(UserScriptLibraryEvent.ConfirmInstallLibraryScript)
            advanceUntilIdle()
            assertEquals(listOf("asset-scroll.user.js"), userScriptDiskStore.listScripts().map { it.fileName })
        }

    @Test
    fun dismissModal_whileLibraryPreviewInFlight_cancelsJobClearsActiveInstallIdAndPreventsStaleModal() =
        runTest(testDispatcher) {
            val slowScript = compatibleScript(name = "Slow Remote", body = "console.log('slow');")
            val fastScript = compatibleScript(name = "Fast Remote", body = "console.log('fast');")
            val remoteCatalog = """
                {
                  "scripts": [
                    {
                      "id": "slow-preview",
                      "name": "Slow Remote",
                      "category": "Utility",
                      "file_name": "slow-preview.user.js",
                      "url": "https://cdn.example/slow-preview.user.js"
                    },
                    {
                      "id": "fast-preview",
                      "name": "Fast Remote",
                      "category": "Utility",
                      "file_name": "fast-preview.user.js",
                      "url": "https://cdn.example/fast-preview.user.js"
                    }
                  ]
                }
            """.trimIndent()

            val previewGate = CompletableDeferred<Unit>()
            prefsRepository.setCustomUserScriptsLibraryUrl("https://cdn.example/catalog.json")
            fakeHttpFetcher.onFetch = { url, _, _, _ ->
                when (url) {
                    "https://cdn.example/catalog.json" -> Result.success(
                        HttpFetchResult(200, url, remoteCatalog.toByteArray(Charsets.UTF_8), "application/json"),
                    )
                    "https://cdn.example/slow-preview.user.js" -> {
                        previewGate.await()
                        Result.success(
                            HttpFetchResult(200, url, slowScript.toByteArray(Charsets.UTF_8), "application/javascript"),
                        )
                    }
                    "https://cdn.example/fast-preview.user.js" -> Result.success(
                        HttpFetchResult(200, url, fastScript.toByteArray(Charsets.UTF_8), "application/javascript"),
                    )
                    else -> Result.failure(IOException("Unexpected URL: $url"))
                }
            }

            val vm = createViewModel()
            vm.onEvent(UserScriptLibraryEvent.LoadLibrary())
            advanceUntilIdle()
            assertEquals(2, vm.state.value.items.size)
            assertTrue(vm.state.value.usingCustomCatalog)

            // Remote library preview in-flight while activeModal == null and activeInstallId != null
            vm.onEvent(UserScriptLibraryEvent.PreviewLibraryScript("slow-preview"))
            runCurrent()
            assertNull(vm.state.value.activeModal)
            assertEquals("slow-preview", vm.state.value.activeInstallId)

            vm.dismissModal()
            assertNull(vm.state.value.activeModal)
            assertNull(vm.state.value.activeInstallId)
            assertEquals(2, vm.state.value.items.size)
            assertTrue(vm.state.value.usingCustomCatalog)

            previewGate.complete(Unit)
            advanceUntilIdle()
            assertNull(vm.state.value.activeModal)
            assertNull(vm.state.value.activeInstallId)

            // Confirm activeInstallId is unstuck and subsequent preview works
            vm.onEvent(UserScriptLibraryEvent.PreviewLibraryScript("fast-preview"))
            advanceUntilIdle()
            assertEquals(
                "fast-preview",
                (vm.state.value.activeModal as? UserScriptLibraryModal.PreviewLibraryScript)?.item?.id,
            )
            vm.dismissModal()
            assertNull(vm.state.value.activeModal)
        }

    @Test
    fun loadLibrary_awaitsPendingMutationQueueBeforeReadingDiskInstalledStatus() =
        runTest(testDispatcher) {
            val installParseGate = CompletableDeferred<Unit>()
            var blockParseForInstall = false

            val vm = createViewModel(
                parseUserscriptOverride = { raw, name ->
                    if (blockParseForInstall) {
                        installParseGate.await()
                    }
                    parseUserscript(raw, name)
                },
            )
            vm.onEvent(UserScriptLibraryEvent.LoadLibrary())
            advanceUntilIdle()
            assertNull(vm.state.value.items.first { it.item.id == "scroll-to-top" }.installedFileName)

            vm.onEvent(UserScriptLibraryEvent.PreviewLibraryScript("scroll-to-top"))
            advanceUntilIdle()
            assertTrue(vm.state.value.activeModal is UserScriptLibraryModal.PreviewLibraryScript)

            blockParseForInstall = true
            vm.onEvent(UserScriptLibraryEvent.ConfirmInstallLibraryScript)
            runCurrent()

            // Trigger LoadLibrary while the queued install mutation has not yet written to disk.
            vm.onEvent(UserScriptLibraryEvent.LoadLibrary())
            advanceUntilIdle()
            assertTrue(vm.state.value.isLoading)

            installParseGate.complete(Unit)
            advanceUntilIdle()

            assertFalse(vm.state.value.isLoading)
            assertEquals(
                "scroll-to-top.user.js",
                vm.state.value.items.first { it.item.id == "scroll-to-top" }.installedFileName,
            )
        }

    @Test
    fun refreshIfStale_updatesInstalledStatusWhenDiskMutationRevisionChanges() =
        runTest(testDispatcher) {
            val vm = createViewModel()
            vm.onEvent(UserScriptLibraryEvent.LoadLibrary())
            advanceUntilIdle()
            assertNull(vm.state.value.items.first { it.item.id == "scroll-to-top" }.installedFileName)

            // Open preview before external disk write
            vm.onEvent(UserScriptLibraryEvent.PreviewLibraryScript("scroll-to-top"))
            advanceUntilIdle()
            assertFalse(
                (vm.state.value.activeModal as UserScriptLibraryModal.PreviewLibraryScript).isInstalled,
            )

            // External disk write via UserScriptDiskStore bumps mutationRevision
            userScriptDiskStore.saveScript(
                rawSource = compatibleScript(name = "Scroll to Top Button"),
                suggestedFileName = "scroll-to-top.user.js",
                overwriteExisting = false,
                preferSuggestedFileName = true,
            ).getOrThrow().let { }

            vm.refreshIfStale()
            advanceUntilIdle()
            assertEquals(
                "scroll-to-top.user.js",
                vm.state.value.items.first { it.item.id == "scroll-to-top" }.installedFileName,
            )
            assertTrue(
                (vm.state.value.activeModal as UserScriptLibraryModal.PreviewLibraryScript).isInstalled,
            )
        }

    private fun createViewModel(
        parseUserscriptOverride: (suspend (String, String?) -> UserScriptRecord)? = null,
    ): UserScriptLibraryViewModel {
        val store = ViewModelStore().also { activeStores += it }
        val factory = object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                require(modelClass.isAssignableFrom(UserScriptLibraryViewModel::class.java))
                return requireNotNull(
                    modelClass.cast(
                        UserScriptLibraryViewModel(
                            userScriptDiskStore = userScriptDiskStore,
                            prefsRepository = prefsRepository,
                            httpFetcher = fakeHttpFetcher,
                            bundledLibraryJsonProvider = { bundledCatalogJson },
                            parseUserscriptFn = parseUserscriptOverride ?: { raw, name -> parseUserscript(raw, name) },
                            verifyChecksumsFn = ::verifyChecksums,
                            ioDispatcher = testDispatcher,
                            defaultDispatcher = testDispatcher,
                        ),
                    ),
                )
            }
        }
        return ViewModelProvider(store, factory)[UserScriptLibraryViewModel::class.java]
    }

    private fun TestScope.collectEffects(
        vm: UserScriptLibraryViewModel,
        target: MutableList<UserScriptLibraryEffect>,
    ): Job = collectFlow(vm.effects, target)

    companion object {
        private fun compatibleScript(
            name: String,
            version: String = "1.0",
            body: String = "console.log('ok');",
        ): String = """
            // ==UserScript==
            // @name $name
            // @version $version
            // @run-at document-idle
            // @match https://*/*
            // @grant none
            // ==/UserScript==
            $body
        """.trimIndent()

        private fun sha256Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

        private fun md5Hex(bytes: ByteArray): String =
            MessageDigest.getInstance("MD5").digest(bytes).joinToString("") { "%02x".format(it) }

        private fun buildBundledCatalogJson(
            scrollSource: String = compatibleScript(
                name = "Scroll to Top Button",
                body = "console.log('scroll');",
            ),
        ): String = """
            {
              "scripts": [
                {
                  "id": "scroll-to-top",
                  "name": "Scroll to Top Button",
                  "description": "Adds a floating back-to-top button.",
                  "category": "Navigation",
                  "version": "1.0",
                  "author": "LiteBox",
                  "file_name": "scroll-to-top.user.js",
                  "match_summary": "https://*/*",
                  "source": ${quoteJson(scrollSource)}
                },
                {
                  "id": "night-reader",
                  "name": "Night Reader",
                  "description": "Applies dark styling.",
                  "category": "Appearance",
                  "version": "1.1",
                  "author": "LiteBox",
                  "file_name": "night-reader.user.js",
                  "match_summary": "https://*/*",
                  "source": ${quoteJson(compatibleScript(name = "Night Reader", version = "1.1"))}
                }
              ]
            }
        """.trimIndent()

        private fun quoteJson(value: String): String = buildString(value.length + 16) {
            append('"')
            for (ch in value) {
                when (ch) {
                    '\\' -> append("\\\\")
                    '"' -> append("\\\"")
                    '\n' -> append("\\n")
                    '\r' -> append("\\r")
                    '\t' -> append("\\t")
                    else -> append(ch)
                }
            }
            append('"')
        }

        private val DEFAULT_BUNDLED_USERSCRIPTS_JSON: String = buildBundledCatalogJson()
    }
}
