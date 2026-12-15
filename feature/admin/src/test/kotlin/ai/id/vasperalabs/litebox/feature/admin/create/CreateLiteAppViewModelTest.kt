package ai.id.vasperalabs.litebox.feature.admin.create

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import ai.id.vasperalabs.litebox.core.database.LiteAppRepository
import ai.id.vasperalabs.litebox.core.database.SandboxPolicyRepository
import ai.id.vasperalabs.litebox.core.model.BrowserDestination
import ai.id.vasperalabs.litebox.core.model.EndpointRole
import ai.id.vasperalabs.litebox.core.model.LiteApp
import ai.id.vasperalabs.litebox.core.model.LiteAppLaunchRequest
import ai.id.vasperalabs.litebox.core.model.LiteAppValidators
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.model.SandboxMetadata
import ai.id.vasperalabs.litebox.core.network.HttpFetchResult
import ai.id.vasperalabs.litebox.core.prefs.PrefsRepository
import ai.id.vasperalabs.litebox.core.ui.icons.LiteAppIconStore
import ai.id.vasperalabs.litebox.feature.admin.AdminToastKey
import ai.id.vasperalabs.litebox.feature.admin.FakeShortcutPinGateway
import ai.id.vasperalabs.litebox.feature.admin.IconDecodeGateway
import ai.id.vasperalabs.litebox.feature.admin.PinShortcutOutcome
import ai.id.vasperalabs.litebox.feature.admin.SAMPLE_PNG_BYTES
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
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import uniffi.litebox_core.extractPageMetadata
import uniffi.litebox_core.generateLiteAppKey
import uniffi.litebox_core.parseWebManifest
import java.io.File
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class CreateLiteAppViewModelTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var liteBoxDriver: JdbcSqliteDriver
    private lateinit var prefsDriver: JdbcSqliteDriver
    private lateinit var liteAppRepository: LiteAppRepository
    private lateinit var sandboxPolicyRepository: SandboxPolicyRepository
    private lateinit var prefsRepository: PrefsRepository
    private lateinit var filesDir: File
    private lateinit var fakeHttpFetcher: TestHttpFetcher
    private lateinit var fakeIconGateway: FakeIconDecodeGateway
    private lateinit var fakeShortcutGateway: FakeShortcutPinGateway

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        val liteBox = openInMemoryLiteBoxDb()
        val prefs = openInMemoryPrefsDb()
        liteBoxDriver = liteBox.driver
        prefsDriver = prefs.driver

        liteAppRepository = LiteAppRepository(liteBox.db, liteBoxDriver, testDispatcher)
        sandboxPolicyRepository = SandboxPolicyRepository(liteBox.db, testDispatcher)
        prefsRepository = PrefsRepository(prefs.db, ioDispatcher = testDispatcher)
        filesDir = tempFolder.newFolder("litebox-create-files")
        fakeHttpFetcher = TestHttpFetcher()
        fakeIconGateway = FakeIconDecodeGateway()
        fakeShortcutGateway = FakeShortcutPinGateway()
    }

    @After
    fun tearDown() {
        Dispatchers.resetMain()
        liteBoxDriver.close()
        prefsDriver.close()
    }

    @Test
    fun discoverAndCreateLiteApp_persistsAppSelectedFeedsIconAndPinsShortcut() = runTest(testDispatcher) {
        liteAppRepository.upsertLiteApp(
            LiteApp(
                key = "existing-first",
                name = "Existing First",
                startUrl = "https://first.example/",
                displayOrder = 2L,
            ),
        )
        liteAppRepository.upsertSandboxMetadata(
            SandboxMetadata(sandbox = Sandbox.BLUE, label = "Reading", enabled = true),
        )
        prefsRepository.setCreateHomeScreenIcons(true)

        val html = """
            <!doctype html>
            <html>
              <head>
                <title>Fallback News Title</title>
                <meta name="theme-color" content="#123456">
                <link rel="manifest" href="/manifest.webmanifest">
                <link rel="icon" sizes="192x192" href="/favicon-192.png">
                <link rel="alternate" type="application/rss+xml" href="/rss.xml">
                <link rel="alternate" type="application/atom+xml" href="https://feeds.news.example/atom.xml">
              </head>
              <body></body>
            </html>
        """.trimIndent()
        val manifestJson = """
            {
              "name": "Daily Reader",
              "theme_color": "#0055aa",
              "icons": [
                { "src": "/icons/app-512.png", "sizes": "512x512" }
              ]
            }
        """.trimIndent()

        fakeHttpFetcher.onFetch = { url, _, _, _ ->
            when (url) {
                "https://news.example/" -> Result.success(
                    HttpFetchResult(
                        statusCode = 200,
                        finalUrl = "https://news.example/",
                        bodyBytes = html.toByteArray(Charsets.UTF_8),
                        contentType = "text/html; charset=utf-8",
                    ),
                )
                "https://news.example/manifest.webmanifest" -> Result.success(
                    HttpFetchResult(
                        statusCode = 200,
                        finalUrl = url,
                        bodyBytes = manifestJson.toByteArray(Charsets.UTF_8),
                        contentType = "application/manifest+json; charset=utf-8",
                    ),
                )
                else -> Result.failure(IOException("Unexpected URL: $url"))
            }
        }
        fakeIconGateway.onFetch = { Result.success(SAMPLE_PNG_BYTES) }

        val vm = createViewModel()
        val effects = mutableListOf<CreateLiteAppEffect>()
        val collectJob = collectEffects(vm, effects)
        advanceUntilIdle()

        vm.onEvent(CreateLiteAppEvent.PrepareCreateForm())
        advanceUntilIdle()
        assertEquals("Reading", vm.state.value.sandboxLabels[Sandbox.BLUE])
        assertTrue(vm.state.value.addToHomeScreen)

        vm.onEvent(CreateLiteAppEvent.UpdateUrlInput("news.example"))
        vm.onEvent(CreateLiteAppEvent.DiscoverPageMetadata)
        advanceUntilIdle()

        val discoveredState = vm.state.value
        assertFalse(discoveredState.isDiscovering)
        assertNull(discoveredState.discoveryNotice)
        assertEquals("https://news.example/", discoveredState.urlInput)
        assertEquals("Daily Reader", discoveredState.nameInput)
        assertEquals("#0055AA", discoveredState.themeColorHex)
        assertEquals("#0055AA", discoveredState.discoveredPageColorHex)
        assertEquals("https://news.example/icons/app-512.png", discoveredState.selectedIconUrl)
        assertArrayEquals(SAMPLE_PNG_BYTES, discoveredState.pendingIconPngBytes)
        assertEquals(
            listOf(
                DiscoveredFeedChoiceUi("https://news.example/rss.xml", selected = true),
                DiscoveredFeedChoiceUi("https://feeds.news.example/atom.xml", selected = true),
            ),
            discoveredState.discoveredFeeds,
        )

        // Customize sandbox & theme hex and uncheck the second feed before saving
        vm.onEvent(CreateLiteAppEvent.OpenSandboxPicker)
        assertEquals(CreateLiteAppModal.SandboxPicker, vm.state.value.activeModal)
        vm.onEvent(CreateLiteAppEvent.SelectSandbox(Sandbox.BLUE))
        assertNull(vm.state.value.activeModal)
        assertEquals(Sandbox.BLUE, vm.state.value.selectedSandbox)

        vm.onEvent(CreateLiteAppEvent.OpenThemeColorPicker)
        assertTrue(vm.state.value.activeModal is CreateLiteAppModal.ThemeColorPicker)
        vm.onEvent(CreateLiteAppEvent.ApplyCustomThemeColorHex("#abc"))
        assertNull(vm.state.value.activeModal)
        assertEquals("#AABBCC", vm.state.value.themeColorHex)

        vm.onEvent(CreateLiteAppEvent.ToggleDiscoveredFeed("https://feeds.news.example/atom.xml"))
        assertFalse(
            vm.state.value.discoveredFeeds
                .first { it.url == "https://feeds.news.example/atom.xml" }
                .selected,
        )

        vm.onEvent(CreateLiteAppEvent.SubmitCreate())
        advanceUntilIdle()

        val allApps = liteAppRepository.getAllLiteApps()
        val created = allApps.firstOrNull { it.key != "existing-first" }
        assertNotNull(created)
        created!!
        assertTrue(LiteAppValidators.isValidStorageKey(created.key))
        assertTrue(created.key.startsWith("news.example-"))
        assertEquals("Daily Reader", created.name)
        assertEquals("https://news.example/", created.startUrl)
        assertEquals(Sandbox.BLUE.suffix, created.sandbox)
        assertEquals("#AABBCC", created.themeColorHex)
        assertEquals(3L, created.displayOrder)

        val savedFeeds = liteAppRepository.getEndpoints(created.key, EndpointRole.FEED)
        assertEquals(listOf("https://news.example/rss.xml"), savedFeeds.map { it.url })

        val persistedIcon = LiteAppIconStore.existingIconFileOrNull(filesDir, created.key)
        assertNotNull(persistedIcon)
        assertArrayEquals(SAMPLE_PNG_BYTES, persistedIcon!!.readBytes())

        assertEquals(listOf(created.key), fakeShortcutGateway.requestedApps.map { it.key })
        assertTrue(CreateLiteAppEffect.NotifyHomeChanged in effects)
        assertTrue(CreateLiteAppEffect.NavigateBackToHome in effects)
        assertTrue(
            effects.any {
                it is CreateLiteAppEffect.ShowToast &&
                    it.key == AdminToastKey.LITE_APP_CREATED &&
                    it.arg == "Daily Reader"
            },
        )

        collectJob.cancel()
    }

    @Test
    fun submitCreate_duplicateStartUrl_showsConfirmModalAndSupportsCreateAnywayOrOpenExisting() =
        runTest(testDispatcher) {
            liteAppRepository.upsertLiteApp(
                LiteApp(
                    key = "example-existing",
                    name = "Original Example",
                    startUrl = "https://example.com/",
                    displayOrder = 0L,
                ),
            )

            val vm = createViewModel()
            val effects = mutableListOf<CreateLiteAppEffect>()
            val collectJob = collectEffects(vm, effects)
            advanceUntilIdle()

            vm.onEvent(CreateLiteAppEvent.PrepareCreateForm())
            vm.onEvent(CreateLiteAppEvent.UpdateUrlInput("example.com"))
            vm.onEvent(CreateLiteAppEvent.UpdateNameInput("Second Example"))
            vm.onEvent(CreateLiteAppEvent.SubmitCreate())
            advanceUntilIdle()

            val duplicateModal = vm.state.value.activeModal as? CreateLiteAppModal.ConfirmDuplicateUrl
            assertNotNull(duplicateModal)
            assertEquals("example-existing", duplicateModal!!.existingLiteAppKey)
            assertEquals("Original Example", duplicateModal.existingName)
            assertEquals("https://example.com/", duplicateModal.normalizedUrl)
            assertEquals(1, liteAppRepository.getAllLiteApps().size)

            // Branch 1: Open Existing
            vm.onEvent(CreateLiteAppEvent.OpenExistingDuplicate("example-existing"))
            runCurrent()
            assertNull(vm.state.value.activeModal)
            assertEquals(
                listOf(
                    CreateLiteAppEffect.LaunchLiteApp(
                        LiteAppLaunchRequest(
                            liteAppKey = "example-existing",
                            destination = BrowserDestination.WEB,
                        ),
                    ),
                ),
                effects,
            )

            // Branch 2: Create & Open -> duplicate modal -> ConfirmDuplicateCreateAnyway
            effects.clear()
            vm.onEvent(CreateLiteAppEvent.SubmitCreate(openAfterCreate = true))
            advanceUntilIdle()
            assertTrue(vm.state.value.activeModal is CreateLiteAppModal.ConfirmDuplicateUrl)

            vm.onEvent(CreateLiteAppEvent.ConfirmDuplicateCreateAnyway())
            advanceUntilIdle()

            assertNull(vm.state.value.activeModal)
            val allApps = liteAppRepository.getAllLiteApps()
            assertEquals(2, allApps.size)
            val second = allApps.first { it.key != "example-existing" }
            assertNotEquals("example-existing", second.key)
            assertEquals("Second Example", second.name)
            assertEquals("https://example.com/", second.startUrl)
            assertEquals(1L, second.displayOrder)

            assertTrue(
                effects.any {
                    it == CreateLiteAppEffect.LaunchLiteApp(
                        LiteAppLaunchRequest(
                            liteAppKey = second.key,
                            destination = BrowserDestination.WEB,
                        ),
                    )
                },
            )
            assertTrue(CreateLiteAppEffect.NotifyHomeChanged in effects)
            assertTrue(CreateLiteAppEffect.NavigateBackToHome in effects)

            collectJob.cancel()
        }

    @Test
    fun submitCreate_offlineManualFallback_createsLiteAppWithoutDiscovery() = runTest(testDispatcher) {
        // 1. External cleartext HTTP discovery skips network with polite notice
        fakeHttpFetcher.onFetch = { _, _, _, _ ->
            Result.failure(IOException("Offline"))
        }

        val vm = createViewModel()
        val effects = mutableListOf<CreateLiteAppEffect>()
        val collectJob = collectEffects(vm, effects)
        advanceUntilIdle()

        vm.onEvent(CreateLiteAppEvent.PrepareCreateForm())
        advanceUntilIdle()
        vm.onEvent(CreateLiteAppEvent.UpdateUrlInput("http://legacy.example/app"))
        vm.onEvent(CreateLiteAppEvent.DiscoverPageMetadata)
        advanceUntilIdle()

        assertEquals(0, fakeHttpFetcher.recordedCalls.size)
        assertFalse(vm.state.value.isDiscovering)
        assertNotNull(vm.state.value.discoveryNotice)

        // 2. HTTPS discovery failure does not block manual creation
        vm.onEvent(CreateLiteAppEvent.UpdateUrlInput("https://offline.example/app"))
        vm.onEvent(CreateLiteAppEvent.DiscoverPageMetadata)
        advanceUntilIdle()
        assertEquals(1, fakeHttpFetcher.recordedCalls.size)
        assertFalse(vm.state.value.isDiscovering)
        assertNotNull(vm.state.value.discoveryNotice)

        // 3. Invalid inputs show inline errors without DB write
        vm.onEvent(CreateLiteAppEvent.UpdateNameInput("   "))
        vm.onEvent(CreateLiteAppEvent.UpdateUrlInput("javascript:alert(1)"))
        vm.onEvent(CreateLiteAppEvent.SubmitCreate())
        advanceUntilIdle()
        assertNotNull(vm.state.value.nameError)
        assertTrue(liteAppRepository.getAllLiteApps().isEmpty())

        // 4. Fill name + bare host manually, disable shortcut pin, and save cleanly with monogram fallback
        vm.onEvent(CreateLiteAppEvent.UpdateNameInput("Manual Offline App"))
        vm.onEvent(CreateLiteAppEvent.UpdateUrlInput("manual.example/app"))
        vm.onEvent(CreateLiteAppEvent.ToggleAddToHomeScreen)
        vm.onEvent(CreateLiteAppEvent.ResetIconToMonogram)
        assertFalse(vm.state.value.addToHomeScreen)

        vm.onEvent(CreateLiteAppEvent.SubmitCreate())
        advanceUntilIdle()

        val saved = liteAppRepository.getAllLiteApps().single()
        assertEquals("Manual Offline App", saved.name)
        assertEquals("https://manual.example/app", saved.startUrl)
        assertNull(LiteAppIconStore.existingIconFileOrNull(filesDir, saved.key))
        assertTrue(fakeShortcutGateway.requestedApps.isEmpty())
        assertTrue(CreateLiteAppEffect.NavigateBackToHome in effects)

        collectJob.cancel()
    }

    @Test
    fun prepareCreateForm_withPrefillFields_populatesFormInputsAndFeed() = runTest(testDispatcher) {
        val vm = createViewModel()
        advanceUntilIdle()

        vm.onEvent(
            CreateLiteAppEvent.PrepareCreateForm(
                prefillName = "Planet News",
                prefillUrl = "https://planet.example/",
                prefillThemeColorHex = "#2E7D32",
                prefillSearchUrl = null,
                prefillFeedUrl = "https://planet.example/rss.xml",
            ),
        )
        advanceUntilIdle()

        assertEquals("Planet News", vm.state.value.nameInput)
        assertEquals("https://planet.example/", vm.state.value.urlInput)
        assertEquals("#2E7D32", vm.state.value.themeColorHex)
        assertEquals(
            listOf(DiscoveredFeedChoiceUi("https://planet.example/rss.xml", selected = true)),
            vm.state.value.discoveredFeeds,
        )
    }

    @Test
    fun keyCollisionTruncationAndDiscoveryCancellation_handleBoundariesSafely() = runTest(testDispatcher) {
        val longBaseKey = "a".repeat(128)
        val truncatedDashTwo = "${"a".repeat(126)}-2"
        liteAppRepository.upsertLiteApp(
            LiteApp(key = longBaseKey, name = "Long 1", startUrl = "https://one.example/", displayOrder = 0L),
        )
        liteAppRepository.upsertLiteApp(
            LiteApp(key = truncatedDashTwo, name = "Long 2", startUrl = "https://two.example/", displayOrder = 1L),
        )

        val discoverStarted = CompletableDeferred<Unit>()
        val discoverHold = CompletableDeferred<Unit>()
        fakeHttpFetcher.onFetch = { _, _, _, _ ->
            discoverStarted.complete(Unit)
            discoverHold.await()
            Result.failure(IOException("Should have been cancelled"))
        }

        val vm = createViewModel(generateLiteAppKeyFn = { longBaseKey })
        vm.onEvent(CreateLiteAppEvent.PrepareCreateForm())
        vm.onEvent(CreateLiteAppEvent.UpdateUrlInput("https://slow.example/"))
        vm.onEvent(CreateLiteAppEvent.DiscoverPageMetadata)
        runCurrent()
        discoverStarted.await()
        assertTrue(vm.state.value.isDiscovering)

        // Updating URL input must cancel active discovery job immediately
        vm.onEvent(CreateLiteAppEvent.UpdateUrlInput("https://three.example/"))
        assertFalse(vm.state.value.isDiscovering)
        discoverHold.complete(Unit)
        advanceUntilIdle()

        vm.onEvent(CreateLiteAppEvent.UpdateNameInput("Long 3"))
        vm.onEvent(CreateLiteAppEvent.SubmitCreate())
        advanceUntilIdle()

        val expectedKey = "${"a".repeat(126)}-3"
        val created = liteAppRepository.getByKey(expectedKey)
        assertNotNull(created)
        assertEquals(128, created!!.key.length)
        assertTrue(LiteAppValidators.isValidStorageKey(created.key))
    }

    @Test
    fun submitCreate_iconWriteFailure_rollsBackLiteAppAndEmitsOperationFailed() = runTest(testDispatcher) {
        // Replace filesDir with a regular file so LiteAppIconStore.writeIconPng fails atomically
        val blockingFile = tempFolder.newFile("not-a-directory")
        val vm = createViewModel(overrideFilesDir = blockingFile)
        val effects = mutableListOf<CreateLiteAppEffect>()
        val collectJob = collectEffects(vm, effects)
        advanceUntilIdle()

        vm.onEvent(CreateLiteAppEvent.PrepareCreateForm())
        vm.onEvent(CreateLiteAppEvent.UpdateUrlInput("https://rollback.example/"))
        vm.onEvent(CreateLiteAppEvent.UpdateNameInput("Rollback App"))
        vm.onEvent(CreateLiteAppEvent.OnLocalIconPicked(SAMPLE_PNG_BYTES))
        assertArrayEquals(SAMPLE_PNG_BYTES, vm.state.value.pendingIconPngBytes)

        vm.onEvent(CreateLiteAppEvent.SubmitCreate())
        advanceUntilIdle()

        assertTrue(liteAppRepository.getAllLiteApps().isEmpty())
        assertFalse(vm.state.value.isSaving)
        assertTrue(CreateLiteAppEffect.NavigateBackToHome !in effects)
        assertTrue(
            effects.any { it is CreateLiteAppEffect.ShowToast && it.key == AdminToastKey.OPERATION_FAILED },
        )

        collectJob.cancel()
    }

    @Test
    fun iconCandidateSelectionLocalIconValidationAndPersistenceRefresh_behaveSafely() =
        runTest(testDispatcher) {
            val secondPng = SAMPLE_PNG_BYTES.copyOf().also { it[it.lastIndex] = 0x1E }
            fakeIconGateway.onFetch = { url ->
                when (url) {
                    "https://icon.example/first.png" -> Result.success(secondPng)
                    else -> Result.failure(IOException("404"))
                }
            }

            val vm = createViewModel()
            val effects = mutableListOf<CreateLiteAppEffect>()
            val collectJob = collectEffects(vm, effects)

            // Valid local PNG pick sets pendingIconPngBytes and preserves immutability against caller mutation
            vm.onEvent(CreateLiteAppEvent.PrepareCreateForm())
            advanceUntilIdle()

            val mutablePick = SAMPLE_PNG_BYTES.copyOf()
            vm.onEvent(CreateLiteAppEvent.OnLocalIconPicked(mutablePick))
            mutablePick[8] = 0x7F
            assertArrayEquals(SAMPLE_PNG_BYTES, vm.state.value.pendingIconPngBytes)

            // Invalid non-PNG bytes or pick failure emits ICON_PICK_FAILED without overwriting valid icon
            vm.onEvent(CreateLiteAppEvent.OnLocalIconPicked("not-a-png".toByteArray()))
            vm.onEvent(CreateLiteAppEvent.OnLocalIconPickFailed)
            runCurrent()
            assertEquals(2, effects.count { it == CreateLiteAppEffect.ShowToast(AdminToastKey.ICON_PICK_FAILED) })
            assertArrayEquals(SAMPLE_PNG_BYTES, vm.state.value.pendingIconPngBytes)

            // Select discovered icon candidate: valid loads PNG, failed fetch clears preview & emits toast
            effects.clear()
            vm.onEvent(CreateLiteAppEvent.SelectDiscoveredIcon("https://icon.example/first.png"))
            advanceUntilIdle()
            assertEquals("https://icon.example/first.png", vm.state.value.selectedIconUrl)
            assertArrayEquals(secondPng, vm.state.value.pendingIconPngBytes)

            vm.onEvent(CreateLiteAppEvent.SelectDiscoveredIcon("https://icon.example/missing.png"))
            advanceUntilIdle()
            assertNull(vm.state.value.pendingIconPngBytes)
            assertTrue(CreateLiteAppEffect.ShowToast(AdminToastKey.ICON_PICK_FAILED) in effects)

            // External DB change reflected on refreshFromPersistence()
            liteAppRepository.upsertSandboxMetadata(
                SandboxMetadata(sandbox = Sandbox.GREEN, label = "Work", enabled = true),
            )
            vm.refreshFromPersistence()
            advanceUntilIdle()
            assertEquals("Work", vm.state.value.sandboxLabels[Sandbox.GREEN])

            collectJob.cancel()
        }

    @Test
    fun selectDiscoveredIcon_switchingCandidate_clearsStaleBytesImmediatelyBeforeFetchCompletes() =
        runTest(testDispatcher) {
            val secondPng = SAMPLE_PNG_BYTES.copyOf().also { it[it.lastIndex] = 0x2F }
            val secondGate = CompletableDeferred<Result<ByteArray>>()
            fakeIconGateway.onFetch = { url ->
                when (url) {
                    "https://icon.example/first.png" -> Result.success(SAMPLE_PNG_BYTES)
                    "https://icon.example/second.png" -> secondGate.await()
                    else -> Result.failure(IOException("Unexpected icon URL: $url"))
                }
            }

            val vm = createViewModel()
            advanceUntilIdle()
            vm.onEvent(CreateLiteAppEvent.PrepareCreateForm())
            advanceUntilIdle()

            vm.onEvent(CreateLiteAppEvent.UpdateUrlInput("https://switch-icon.example/"))
            vm.onEvent(CreateLiteAppEvent.UpdateNameInput("Switch Icon App"))
            vm.onEvent(CreateLiteAppEvent.SelectDiscoveredIcon("https://icon.example/first.png"))
            advanceUntilIdle()
            assertArrayEquals(SAMPLE_PNG_BYTES, vm.state.value.pendingIconPngBytes)

            // Switch to candidate 2 while its fetch is still in flight -> stale bytes cleared immediately
            vm.onEvent(CreateLiteAppEvent.SelectDiscoveredIcon("https://icon.example/second.png"))
            runCurrent()
            assertEquals("https://icon.example/second.png", vm.state.value.selectedIconUrl)
            assertNull(vm.state.value.pendingIconPngBytes)

            // Saving right away must not persist candidate 1's stale bytes
            vm.onEvent(CreateLiteAppEvent.SubmitCreate())
            advanceUntilIdle()
            val saved = liteAppRepository.getAllLiteApps().single()
            assertNull(LiteAppIconStore.existingIconFileOrNull(filesDir, saved.key))

            // Start fresh form and verify candidate 2 bytes apply once completed
            vm.onEvent(CreateLiteAppEvent.PrepareCreateForm())
            advanceUntilIdle()
            vm.onEvent(CreateLiteAppEvent.SelectDiscoveredIcon("https://icon.example/first.png"))
            advanceUntilIdle()
            vm.onEvent(CreateLiteAppEvent.SelectDiscoveredIcon("https://icon.example/second.png"))
            runCurrent()
            assertNull(vm.state.value.pendingIconPngBytes)

            secondGate.complete(Result.success(secondPng))
            advanceUntilIdle()
            assertEquals("https://icon.example/second.png", vm.state.value.selectedIconUrl)
            assertArrayEquals(secondPng, vm.state.value.pendingIconPngBytes)
        }

    @Test
    fun submitCreate_iconWriteFailure_cascadeDeletesFeedsAndSearchEndpointsWithLiteApp() =
        runTest(testDispatcher) {
            val blockingFile = tempFolder.newFile("not-a-directory-with-feeds")
            val vm = createViewModel(overrideFilesDir = blockingFile)
            val effects = mutableListOf<CreateLiteAppEffect>()
            val collectJob = collectEffects(vm, effects)
            advanceUntilIdle()

            vm.onEvent(
                CreateLiteAppEvent.PrepareCreateForm(
                    prefillName = "Cascade Rollback App",
                    prefillUrl = "https://cascade-rollback.example/",
                    prefillSearchUrl = "https://cascade-rollback.example/search?q=%s",
                    prefillFeedUrl = "https://cascade-rollback.example/rss.xml",
                ),
            )
            advanceUntilIdle()
            vm.onEvent(CreateLiteAppEvent.OnLocalIconPicked(SAMPLE_PNG_BYTES))
            vm.onEvent(CreateLiteAppEvent.SubmitCreate())
            advanceUntilIdle()

            assertTrue(liteAppRepository.getAllLiteApps().isEmpty())
            assertEquals(0, liteAppRepository.countAllEndpoints())
            val rawEndpointCount = liteBoxDriver.executeQuery(
                identifier = null,
                sql = "SELECT COUNT(*) FROM Endpoint",
                mapper = { cursor ->
                    QueryResult.Value(if (cursor.next().value) cursor.getLong(0) ?: 0L else 0L)
                },
                parameters = 0,
            ).value
            assertEquals(0L, rawEndpointCount)
            assertFalse(vm.state.value.isSaving)
            assertTrue(
                effects.any { it is CreateLiteAppEffect.ShowToast && it.key == AdminToastKey.OPERATION_FAILED },
            )

            collectJob.cancel()
        }

    @Test
    fun discoveryUnexpectedExceptionAndFormReset_behaveSafely() = runTest(testDispatcher) {
        fakeHttpFetcher.onFetch = { url, _, _, _ ->
            if (url == "https://crash.example/") {
                throw IllegalStateException("Unexpected discovery throw")
            } else {
                Result.failure(IOException("Unexpected URL: $url"))
            }
        }

        val vm = createViewModel()
        advanceUntilIdle()

        // 1. Unexpected throwable from discoverer resets isDiscovering = false and shows discoveryNotice
        vm.onEvent(CreateLiteAppEvent.PrepareCreateForm())
        advanceUntilIdle()
        vm.onEvent(CreateLiteAppEvent.UpdateUrlInput("https://crash.example/"))
        vm.onEvent(CreateLiteAppEvent.DiscoverPageMetadata)
        advanceUntilIdle()
        assertFalse(vm.state.value.isDiscovering)
        assertNotNull(vm.state.value.discoveryNotice)

        // 2. PrepareCreateForm resets addToHomeScreen = true even after abandoned form toggled it false
        vm.onEvent(CreateLiteAppEvent.ToggleAddToHomeScreen)
        assertFalse(vm.state.value.addToHomeScreen)
        vm.onEvent(CreateLiteAppEvent.PrepareCreateForm())
        assertTrue(vm.state.value.addToHomeScreen)
        advanceUntilIdle()
        assertTrue(vm.state.value.addToHomeScreen)
    }

    @Test
    fun disabledSandboxes_tracksDisabledColoredSandboxesOnlyAndRefreshes() = runTest(testDispatcher) {
        liteAppRepository.upsertSandboxMetadata(
            SandboxMetadata(sandbox = Sandbox.BLUE, label = "Work", enabled = false),
        )
        liteAppRepository.upsertSandboxMetadata(
            SandboxMetadata(sandbox = Sandbox.DEFAULT, label = null, enabled = false),
        )
        liteAppRepository.upsertSandboxMetadata(
            SandboxMetadata(sandbox = Sandbox.INCOGNITO, label = null, enabled = false),
        )

        val vm = createViewModel()
        advanceUntilIdle()
        assertEquals(setOf(Sandbox.BLUE), vm.state.value.disabledSandboxes)

        liteAppRepository.setSandboxEnabled(Sandbox.BLUE, true)
        liteAppRepository.setSandboxEnabled(Sandbox.PURPLE, false)
        vm.refreshFromPersistence()
        advanceUntilIdle()
        assertEquals(setOf(Sandbox.PURPLE), vm.state.value.disabledSandboxes)

        vm.onEvent(CreateLiteAppEvent.PrepareCreateForm())
        advanceUntilIdle()
        assertEquals(setOf(Sandbox.PURPLE), vm.state.value.disabledSandboxes)
    }

    @Test
    fun createLiteApp_withCustomProfileSelected_persistsCustomProfileStorageKey() = runTest(testDispatcher) {
        val workProfile = sandboxPolicyRepository.createCustomProfile("Work", "#2979FF")
        val vm = createViewModel()
        advanceUntilIdle()

        assertEquals(listOf(workProfile), vm.state.value.customProfiles)

        vm.onEvent(CreateLiteAppEvent.UpdateUrlInput("https://portal.work.example/"))
        vm.onEvent(CreateLiteAppEvent.UpdateNameInput("Work Portal"))
        vm.onEvent(CreateLiteAppEvent.SelectSandboxId(SandboxId.CustomProfile(workProfile.profileId)))
        assertEquals(SandboxId.CustomProfile(workProfile.profileId), vm.state.value.selectedSandboxId)

        vm.onEvent(CreateLiteAppEvent.SubmitCreate(openAfterCreate = false))
        advanceUntilIdle()

        val created = liteAppRepository.getAllLiteApps().single()
        assertEquals(workProfile.profileId, created.sandbox)
    }

    @Test
    fun refreshOnHostStart_updatesSandboxLabelsWhilePreservingDraftUrl() = runTest(testDispatcher) {
        liteAppRepository.upsertSandboxMetadata(
            SandboxMetadata(sandbox = Sandbox.BLUE, label = "Initial Blue", enabled = true),
        )

        val vm = createViewModel()
        vm.onEvent(CreateLiteAppEvent.PrepareCreateForm())
        advanceUntilIdle()
        assertEquals("Initial Blue", vm.state.value.sandboxLabels[Sandbox.BLUE])

        vm.onEvent(CreateLiteAppEvent.UpdateUrlInput("https://draft.example"))
        liteAppRepository.upsertSandboxMetadata(
            SandboxMetadata(sandbox = Sandbox.BLUE, label = "Updated Blue", enabled = true),
        )

        vm.refreshOnHostStart()
        advanceUntilIdle()

        assertEquals("Updated Blue", vm.state.value.sandboxLabels[Sandbox.BLUE])
        assertEquals("https://draft.example", vm.state.value.urlInput)
    }

    private fun createViewModel(
        overrideFilesDir: File = filesDir,
        overridePrefsRepository: PrefsRepository = prefsRepository,
        generateLiteAppKeyFn: (String) -> String = ::generateLiteAppKey,
    ): CreateLiteAppViewModel {
        val discoverer = LiteAppMetadataDiscoverer(
            httpFetcher = fakeHttpFetcher,
            iconDecodeGateway = fakeIconGateway,
            monitorUserAgentProvider = { "LiteBoxTest/1.0" },
            extractPageMetadataFn = { html, baseUrl -> extractPageMetadata(html, baseUrl) },
            parseWebManifestFn = { json, manifestUrl -> parseWebManifest(json, manifestUrl) },
            ioDispatcher = testDispatcher,
            defaultDispatcher = testDispatcher,
        )
        return CreateLiteAppViewModel(
            liteAppRepository = liteAppRepository,
            prefsRepository = overridePrefsRepository,
            metadataDiscoverer = discoverer,
            iconDecodeGateway = fakeIconGateway,
            shortcutPinGateway = fakeShortcutGateway,
            filesDir = overrideFilesDir,
            generateLiteAppKeyFn = generateLiteAppKeyFn,
            ioDispatcher = testDispatcher,
            defaultDispatcher = testDispatcher,
            sandboxPolicyRepository = sandboxPolicyRepository,
        )
    }

    private fun TestScope.collectEffects(
        vm: CreateLiteAppViewModel,
        target: MutableList<CreateLiteAppEffect>,
    ): Job = collectFlow(vm.effects, target)

    private class FakeIconDecodeGateway : IconDecodeGateway {
        var onFetch: suspend (String) -> Result<ByteArray> = { Result.failure(IOException("No icon")) }
        var onDecode: suspend (ByteArray) -> Result<ByteArray> = { Result.success(it) }

        override suspend fun fetchRemoteIconPng(url: String): Result<ByteArray> = onFetch(url)

        override suspend fun decodeIconBytesToPng(rawBytes: ByteArray): Result<ByteArray> = onDecode(rawBytes)
    }
}
