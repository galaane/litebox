package ai.id.vasperalabs.litebox.feature.admin.backup

import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStore
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import ai.id.vasperalabs.litebox.core.database.DatabaseFactory
import ai.id.vasperalabs.litebox.core.database.LiteAppExportBundle
import ai.id.vasperalabs.litebox.core.database.LiteAppRepository
import ai.id.vasperalabs.litebox.core.database.SandboxPolicyRepository
import ai.id.vasperalabs.litebox.core.model.CoreWebViewSettings
import ai.id.vasperalabs.litebox.core.model.CustomSandboxProfile
import ai.id.vasperalabs.litebox.core.model.DayNightMode
import ai.id.vasperalabs.litebox.core.model.Endpoint
import ai.id.vasperalabs.litebox.core.model.EndpointRole
import ai.id.vasperalabs.litebox.core.model.LiteApp
import ai.id.vasperalabs.litebox.core.model.OpenLinksMode
import ai.id.vasperalabs.litebox.core.model.OutboundContainmentMode
import ai.id.vasperalabs.litebox.core.model.PermissionState
import ai.id.vasperalabs.litebox.core.model.Permissions
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxDomainRule
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.model.SandboxPolicy
import ai.id.vasperalabs.litebox.core.model.UserScriptRef
import kotlinx.coroutines.flow.first
import ai.id.vasperalabs.litebox.core.rustbridge.RustCoreBridge
import ai.id.vasperalabs.litebox.core.ui.icons.LiteAppIconStore
import ai.id.vasperalabs.litebox.core.domain.userscripts.UserScriptDiskStore
import ai.id.vasperalabs.litebox.feature.admin.AdminToastKey
import ai.id.vasperalabs.litebox.feature.admin.BackupArchiveGateway
import ai.id.vasperalabs.litebox.feature.admin.BatchWriteReport
import ai.id.vasperalabs.litebox.feature.admin.IconDecodeGateway
import ai.id.vasperalabs.litebox.feature.admin.NamedArchivePayload
import ai.id.vasperalabs.litebox.feature.admin.ReadArchiveEntry
import ai.id.vasperalabs.litebox.feature.admin.collectFlow
import ai.id.vasperalabs.litebox.feature.admin.openInMemoryLiteBoxDb
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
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
import uniffi.litebox_core.ArchiveExtractOptions
import uniffi.litebox_core.ExtractedLiteBoxArchive
import uniffi.litebox_core.LiteBoxCoreException
import uniffi.litebox_core.createLiteboxArchive
import uniffi.litebox_core.extractLiteboxArchive
import uniffi.litebox_core.generateLiteAppKey
import uniffi.litebox_core.parseUserscript
import uniffi.litebox_core.sanitizeFilename
import java.io.File
import java.io.IOException

@OptIn(ExperimentalCoroutinesApi::class)
class BackupRestoreViewModelTest {
    @get:Rule
    val tempFolder = TemporaryFolder()

    private val testDispatcher = StandardTestDispatcher()
    private lateinit var liteBoxDriver: JdbcSqliteDriver
    private lateinit var liteAppRepository: LiteAppRepository
    private lateinit var filesDir: File
    private lateinit var userScriptDiskStore: UserScriptDiskStore
    private lateinit var fakeBackupGateway: FakeBackupArchiveGateway
    private lateinit var fakeIconDecodeGateway: FakeIconDecodeGateway
    private val activeStores = mutableListOf<ViewModelStore>()

    @Before
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
        val liteBox = openInMemoryLiteBoxDb()
        liteBoxDriver = liteBox.driver
        liteAppRepository = LiteAppRepository(liteBox.db, liteBoxDriver, testDispatcher)
        filesDir = tempFolder.newFolder("litebox-backup-files")
        userScriptDiskStore = UserScriptDiskStore(
            filesDir = filesDir,
            parseUserscriptFn = { raw, name -> parseUserscript(raw, name) },
            sanitizeFilenameFn = ::sanitizeFilename,
            ioDispatcher = testDispatcher,
        )
        fakeBackupGateway = FakeBackupArchiveGateway()
        fakeIconDecodeGateway = FakeIconDecodeGateway()
    }

    @After
    fun tearDown() {
        activeStores.forEach { it.clear() }
        activeStores.clear()
        Dispatchers.resetMain()
        liteBoxDriver.close()
    }

    @Test
    fun singleExport_plainAndEncrypted_validatesPassphraseMatchWritesArchiveAndClearsPassphrase() =
        runTest(testDispatcher) {
            val iconPng = samplePng(tagByte = 0x11)
            seedLiteApp(
                key = "news-1234",
                name = "My: News / App",
                startUrl = "https://news.example/",
                sandbox = Sandbox.BLUE,
                themeColorHex = "#112233",
                iconPng = iconPng,
                tags = listOf("News", "Daily"),
                userScripts = listOf("reader.user.js"),
            )
            liteAppRepository.insertEndpoint(
                Endpoint(
                    liteAppKey = "news-1234",
                    role = EndpointRole.BOOKMARK,
                    url = "https://news.example/saved",
                    name = "Saved",
                ),
            )
            liteAppRepository.insertEndpoint(
                Endpoint(
                    liteAppKey = "news-1234",
                    role = EndpointRole.SEARCH,
                    url = "https://news.example/search?q=%s",
                    name = "Search",
                ),
            )

            val vm = createViewModel()
            val effects = mutableListOf<BackupRestoreEffect>()
            val collectJob = collectEffects(vm, effects)

            // 1. Plain single export
            vm.onEvent(BackupRestoreEvent.OpenSingleExport("news-1234", "My: News / App"))
            val openOptions = vm.state.value.activeModal as? BackupRestoreModal.ExportOptions
            assertNotNull(openOptions)
            assertEquals("news-1234", openOptions!!.targetKey)
            assertEquals("My: News / App", openOptions.targetName)
            assertEquals(1, openOptions.totalCount)
            assertFalse(openOptions.encryptWithPassphrase)

            vm.onEvent(BackupRestoreEvent.ConfirmExportOptions)
            advanceUntilIdle()
            assertNull(vm.state.value.activeModal)
            assertEquals(
                listOf(BackupRestoreEffect.LaunchCreateSingleBackupDocument("My News App.litebox")),
                effects,
            )

            effects.clear()
            vm.onEvent(BackupRestoreEvent.OnSingleBackupUriSelected("content://backup/plain.litebox"))
            advanceUntilIdle()

            assertFalse(vm.state.value.isBusy)
            val plainBytes = fakeBackupGateway.writtenSingleArchives["content://backup/plain.litebox"]
            assertNotNull(plainBytes)
            assertFalse(LiteBoxBackupCodec.isEncryptedLiteboxArchive(plainBytes!!))
            assertTrue(
                effects.any { it == BackupRestoreEffect.ShowToast(AdminToastKey.BACKUP_EXPORTED, "My: News / App") },
            )

            val extractedPlain = extractHostArchive(plainBytes, null)
            assertArrayEquals(iconPng, extractedPlain.iconPngBytes)
            val parsedPlain = LiteBoxBackupCodec.parseAndNormalizeRestoreManifest(extractedPlain.manifestJson).getOrThrow()
            assertEquals("news-1234", parsedPlain.bundle.liteApp.key)
            assertEquals(listOf("News", "Daily"), parsedPlain.bundle.tagNames)
            assertEquals(listOf(UserScriptRef("reader.user.js")), parsedPlain.bundle.userScripts)
            assertEquals(2, parsedPlain.bundle.endpoints.size)

            // 2. Encrypted single export + passphrase validation + state draft clearing
            effects.clear()
            vm.onEvent(BackupRestoreEvent.OpenSingleExport("news-1234", "My: News / App"))
            vm.onEvent(BackupRestoreEvent.ToggleEncryptExport(true))
            vm.onEvent(BackupRestoreEvent.ConfirmExportOptions)
            advanceUntilIdle()
            assertNotNull((vm.state.value.activeModal as? BackupRestoreModal.ExportOptions)?.error)
            assertTrue(effects.isEmpty())

            vm.onEvent(BackupRestoreEvent.UpdateExportPassphrase("vault-pass-99"))
            vm.onEvent(BackupRestoreEvent.UpdateExportConfirmPassphrase("vault-pass-mismatch"))
            vm.onEvent(BackupRestoreEvent.ConfirmExportOptions)
            advanceUntilIdle()
            val mismatchModal = vm.state.value.activeModal as? BackupRestoreModal.ExportOptions
            assertNotNull(mismatchModal?.error)
            assertTrue(effects.isEmpty())

            vm.onEvent(BackupRestoreEvent.UpdateExportConfirmPassphrase("vault-pass-99"))
            vm.onEvent(BackupRestoreEvent.ConfirmExportOptions)
            advanceUntilIdle()
            assertNull(vm.state.value.activeModal)
            assertEquals(
                listOf(BackupRestoreEffect.LaunchCreateSingleBackupDocument("My News App.litebox")),
                effects,
            )

            effects.clear()
            vm.onEvent(BackupRestoreEvent.OnSingleBackupUriSelected("content://backup/encrypted.litebox"))
            advanceUntilIdle()

            assertFalse(vm.state.value.isBusy)
            val encryptedBytes = fakeBackupGateway.writtenSingleArchives["content://backup/encrypted.litebox"]
            assertNotNull(encryptedBytes)
            assertTrue(LiteBoxBackupCodec.isEncryptedLiteboxArchive(encryptedBytes!!))
            assertTrue(
                effects.any { it == BackupRestoreEffect.ShowToast(AdminToastKey.BACKUP_EXPORTED, "My: News / App") },
            )

            // Wrong passphrase fails decryption; correct passphrase succeeds
            var decryptionFailed = false
            try {
                extractHostArchive(encryptedBytes, "wrong-pass")
            } catch (_: LiteBoxCoreException.DecryptionFailed) {
                decryptionFailed = true
            }
            assertTrue(decryptionFailed)

            val extractedEncrypted = extractHostArchive(encryptedBytes, "vault-pass-99")
            assertArrayEquals(iconPng, extractedEncrypted.iconPngBytes)

            // Stale SAF callback after completion must not reuse cleared pending passphrase/target
            vm.onEvent(BackupRestoreEvent.OnSingleBackupUriSelected("content://backup/stale.litebox"))
            advanceUntilIdle()
            assertFalse("content://backup/stale.litebox" in fakeBackupGateway.writtenSingleArchives)

            collectJob.cancel()
        }

    @Test
    fun batchExport_writesCollisionSafeFilenamesPreservesIconsAndReportsSummary() =
        runTest(testDispatcher) {
            val vm = createViewModel()
            val effects = mutableListOf<BackupRestoreEffect>()
            val collectJob = collectEffects(vm, effects)

            // Empty DB blocks batch confirm cleanly without launching SAF tree picker
            vm.onEvent(BackupRestoreEvent.OpenBatchExport)
            advanceUntilIdle()
            val emptyModal = vm.state.value.activeModal as? BackupRestoreModal.ExportOptions
            assertNotNull(emptyModal)
            assertNull(emptyModal!!.targetKey)
            assertEquals(0, emptyModal.totalCount)
            vm.onEvent(BackupRestoreEvent.ConfirmExportOptions)
            advanceUntilIdle()
            assertTrue(vm.state.value.activeModal is BackupRestoreModal.ExportOptions)
            assertNotNull((vm.state.value.activeModal as BackupRestoreModal.ExportOptions).error)
            assertTrue(effects.none { it is BackupRestoreEffect.LaunchSelectBackupDirectory })

            vm.onEvent(BackupRestoreEvent.DismissModal)
            assertNull(vm.state.value.activeModal)

            // Seed 3 Lite-Apps: 2 with colliding sanitized names + icons, 1 without icon
            val iconA = samplePng(tagByte = 0x21)
            val iconB = samplePng(tagByte = 0x22)
            seedLiteApp(
                key = "app-a",
                name = "Daily: News",
                startUrl = "https://a.example/",
                iconPng = iconA,
            )
            seedLiteApp(
                key = "app-b",
                name = "Daily / News",
                startUrl = "https://b.example/",
                iconPng = iconB,
            )
            seedLiteApp(
                key = "app-c",
                name = "Reader",
                startUrl = "https://c.example/",
                iconPng = null,
            )

            effects.clear()
            vm.onEvent(BackupRestoreEvent.OpenBatchExport)
            advanceUntilIdle()
            val readyModal = vm.state.value.activeModal as? BackupRestoreModal.ExportOptions
            assertNotNull(readyModal)
            assertNull(readyModal!!.targetKey)
            assertEquals(3, readyModal.totalCount)

            vm.onEvent(BackupRestoreEvent.ConfirmExportOptions)
            advanceUntilIdle()
            assertNull(vm.state.value.activeModal)
            assertTrue(BackupRestoreEffect.LaunchSelectBackupDirectory in effects)

            effects.clear()
            vm.onEvent(BackupRestoreEvent.OnBackupDirectorySelected("content://tree/backups"))
            advanceUntilIdle()

            val batchWritten = fakeBackupGateway.writtenBatchTrees["content://tree/backups"]
            assertNotNull(batchWritten)
            assertEquals(3, batchWritten!!.size)

            val fileNames = batchWritten.map { it.suggestedFileName }
            assertEquals(listOf("Daily News.litebox", "Daily News-1.litebox", "Reader.litebox"), fileNames)

            val extractedByKey = batchWritten.associate { payload ->
                val extracted = extractHostArchive(payload.bytes, null)
                val parsed = LiteBoxBackupCodec.parseAndNormalizeRestoreManifest(extracted.manifestJson).getOrThrow()
                parsed.bundle.liteApp.key to extracted
            }
            assertArrayEquals(iconA, extractedByKey.getValue("app-a").iconPngBytes)
            assertArrayEquals(iconB, extractedByKey.getValue("app-b").iconPngBytes)
            assertNull(extractedByKey.getValue("app-c").iconPngBytes)

            val summary = vm.state.value.activeModal as? BackupRestoreModal.BackupResultSummary
            assertNotNull(summary)
            assertFalse(summary!!.isRestore)
            assertEquals(3, summary.succeededCount)
            assertEquals(0, summary.skippedCount)
            assertTrue(summary.failedNames.isEmpty())
            assertTrue(summary.missingUserScripts.isEmpty())
            assertTrue(
                effects.any { it is BackupRestoreEffect.ShowToast && it.key == AdminToastKey.BACKUP_BATCH_EXPORTED },
            )

            collectJob.cancel()
        }

    @Test
    fun restoreMixedPlainAndEncrypted_wrongPassphrasePreservesDecodedMultiPassphraseAndSkipEncryptedWorks() =
        runTest(testDispatcher) {
            val plainBytes = buildHostArchive(
                key = "plain-1",
                name = "Plain One",
                startUrl = "https://plain.example/",
                passphrase = null,
            )
            val encBytesA = buildHostArchive(
                key = "enc-a",
                name = "Encrypted A",
                startUrl = "https://enca.example/",
                passphrase = "pass-A",
            )
            val encBytesB = buildHostArchive(
                key = "enc-b",
                name = "Encrypted B",
                startUrl = "https://encb.example/",
                passphrase = "pass-B",
            )

            fakeBackupGateway.entriesByUri["uri://plain-1"] = ReadArchiveEntry("plain-1.litebox", plainBytes.copyOf())
            fakeBackupGateway.entriesByUri["uri://enc-a"] = ReadArchiveEntry("enc-a.litebox", encBytesA.copyOf())
            fakeBackupGateway.entriesByUri["uri://enc-b"] = ReadArchiveEntry("enc-b.litebox", encBytesB.copyOf())

            val vm = createViewModel()
            val effects = mutableListOf<BackupRestoreEffect>()
            val collectJob = collectEffects(vm, effects)

            vm.onEvent(BackupRestoreEvent.RequestStartRestore)
            runCurrent()
            assertTrue(BackupRestoreEffect.LaunchPickRestoreArchives in effects)

            // Pick mixed plain + passphrase-A + passphrase-B batch
            vm.onEvent(BackupRestoreEvent.OnRestoreArchivesPicked(listOf("uri://plain-1", "uri://enc-a", "uri://enc-b")))
            advanceUntilIdle()

            val prompt1 = vm.state.value.activeModal as? BackupRestoreModal.RestorePassphrasePrompt
            assertNotNull(prompt1)
            assertEquals(2, prompt1!!.lockedCount)
            assertEquals(1, prompt1.decodedSoFarCount)
            assertNull(prompt1.error)

            // Wrong passphrase keeps decodedSoFarCount == 1 and lockedCount == 2 with inline error
            vm.onEvent(BackupRestoreEvent.UpdateRestorePassphrase("wrong-pass"))
            vm.onEvent(BackupRestoreEvent.SubmitRestorePassphrase)
            advanceUntilIdle()

            val promptWrong = vm.state.value.activeModal as? BackupRestoreModal.RestorePassphrasePrompt
            assertNotNull(promptWrong)
            assertEquals(2, promptWrong!!.lockedCount)
            assertEquals(1, promptWrong.decodedSoFarCount)
            assertEquals("", promptWrong.passphraseDraft)
            assertNotNull(promptWrong.error)

            // Entering pass-A unlocks enc-a and reduces lockedCount to 1 while preserving decodedSoFarCount == 2
            vm.onEvent(BackupRestoreEvent.UpdateRestorePassphrase("pass-A"))
            vm.onEvent(BackupRestoreEvent.SubmitRestorePassphrase)
            advanceUntilIdle()

            val promptAfterA = vm.state.value.activeModal as? BackupRestoreModal.RestorePassphrasePrompt
            assertNotNull(promptAfterA)
            assertEquals(1, promptAfterA!!.lockedCount)
            assertEquals(2, promptAfterA.decodedSoFarCount)
            assertEquals("", promptAfterA.passphraseDraft)
            assertNull(promptAfterA.error)

            // Entering pass-B unlocks final archive and transitions to RestorePreview with all 3 apps
            vm.onEvent(BackupRestoreEvent.UpdateRestorePassphrase("pass-B"))
            vm.onEvent(BackupRestoreEvent.SubmitRestorePassphrase)
            advanceUntilIdle()

            val previewAll = vm.state.value.activeModal as? BackupRestoreModal.RestorePreview
            assertNotNull(previewAll)
            assertEquals(listOf("plain-1", "enc-a", "enc-b"), previewAll!!.items.map { it.key })
            assertTrue(previewAll.skippedFileNames.isEmpty())

            // Test Skip Encrypted & Continue on mixed batch (plain + corrupt + locked enc-b)
            vm.onEvent(BackupRestoreEvent.DismissModal)
            val corruptBuf = "not-a-valid-zip".toByteArray(Charsets.UTF_8)
            val lockedBuf = encBytesB.copyOf()
            fakeBackupGateway.entriesByUri["uri://plain-only"] = ReadArchiveEntry("plain-1.litebox", plainBytes.copyOf())
            fakeBackupGateway.entriesByUri["uri://corrupt-only"] = ReadArchiveEntry("corrupt.litebox", corruptBuf)
            fakeBackupGateway.entriesByUri["uri://locked-only"] = ReadArchiveEntry("enc-b.litebox", lockedBuf)

            vm.onEvent(
                BackupRestoreEvent.OnRestoreArchivesPicked(
                    listOf("uri://plain-only", "uri://corrupt-only", "uri://locked-only"),
                ),
            )
            advanceUntilIdle()
            assertTrue(corruptBuf.all { it == 0.toByte() })
            val skipPrompt = vm.state.value.activeModal as? BackupRestoreModal.RestorePassphrasePrompt
            assertNotNull(skipPrompt)
            assertEquals(1, skipPrompt!!.lockedCount)
            assertEquals(1, skipPrompt.decodedSoFarCount)

            vm.onEvent(BackupRestoreEvent.SkipEncryptedAndContinue)
            advanceUntilIdle()

            // Locked buffer must be wiped and skipped/failed filenames surfaced in RestorePreview
            assertTrue(lockedBuf.all { it == 0.toByte() })
            val partialPreview = vm.state.value.activeModal as? BackupRestoreModal.RestorePreview
            assertNotNull(partialPreview)
            assertEquals(listOf("plain-1"), partialPreview!!.items.map { it.key })
            assertEquals(listOf("corrupt.litebox", "enc-b.litebox"), partialPreview.skippedFileNames)

            vm.onEvent(BackupRestoreEvent.ConfirmApplyRestore)
            advanceUntilIdle()

            assertNotNull(liteAppRepository.getByKey("plain-1"))
            assertNull(liteAppRepository.getByKey("enc-b"))
            assertTrue(BackupRestoreEffect.NotifyLiteAppsRestored in effects)
            val summary = vm.state.value.activeModal as? BackupRestoreModal.BackupResultSummary
            assertNotNull(summary)
            assertTrue(summary!!.isRestore)
            assertEquals(1, summary.succeededCount)
            assertEquals(1, summary.skippedCount)
            assertEquals(listOf("corrupt.litebox"), summary.failedNames)

            // Skip Encrypted when 0 decoded items transitions straight to BackupResultSummary
            val onlyLockedBuf = encBytesA.copyOf()
            fakeBackupGateway.entriesByUri["uri://only-locked"] = ReadArchiveEntry("enc-a.litebox", onlyLockedBuf)
            vm.onEvent(BackupRestoreEvent.OnRestoreArchivesPicked(listOf("uri://only-locked")))
            advanceUntilIdle()
            vm.onEvent(BackupRestoreEvent.SkipEncryptedAndContinue)
            advanceUntilIdle()
            val zeroSummary = vm.state.value.activeModal as? BackupRestoreModal.BackupResultSummary
            assertNotNull(zeroSummary)
            assertEquals(0, zeroSummary!!.succeededCount)
            assertEquals(1, zeroSummary.skippedCount)
            assertTrue(onlyLockedBuf.all { it == 0.toByte() })

            collectJob.cancel()
        }

    @Test
    fun restoreConflicts_skipOverwriteAndImportAsCopyIncludingIntraBatchDuplicates() =
        runTest(testDispatcher) {
            val oldIcon = samplePng(tagByte = 0x31)
            val newExistingIcon = samplePng(tagByte = 0x32)
            val dup1Icon = samplePng(tagByte = 0x33)
            val dup2Icon = samplePng(tagByte = 0x34)

            seedLiteApp(
                key = "existing-1",
                name = "Old Existing",
                startUrl = "https://old.example/",
                sandbox = Sandbox.DEFAULT,
                iconPng = oldIcon,
                tags = listOf("OldTag"),
                userScripts = listOf("old.user.js"),
            )
            liteAppRepository.insertEndpoint(
                Endpoint(
                    liteAppKey = "existing-1",
                    role = EndpointRole.BOOKMARK,
                    url = "https://old.example/b",
                    name = "Old Bookmark",
                ),
            )

            val archiveExistingUpdate = buildHostArchive(
                key = "existing-1",
                name = "Updated Existing",
                startUrl = "https://updated.example/",
                sandbox = Sandbox.GREEN,
                iconPngBytes = newExistingIcon,
                tags = listOf("FreshTag"),
                userScripts = listOf("fresh.user.js"),
                bookmarks = listOf("Fresh Bookmark" to "https://updated.example/new"),
            )
            val archiveDup1 = buildHostArchive(
                key = "dup-batch",
                name = "Dup App",
                startUrl = "https://dup.example/",
                iconPngBytes = dup1Icon,
            )
            val archiveDup2 = buildHostArchive(
                key = "dup-batch",
                name = "Dup App",
                startUrl = "https://dup.example/v2",
                iconPngBytes = dup2Icon,
            )

            val vm = createViewModel()
            val effects = mutableListOf<BackupRestoreEffect>()
            val collectJob = collectEffects(vm, effects)

            // 1. SKIP policy: leaves existing-1 untouched, inserts first dup-batch, skips second dup-batch
            fakeBackupGateway.entriesByUri["uri://ex"] = ReadArchiveEntry("ex.litebox", archiveExistingUpdate.copyOf())
            fakeBackupGateway.entriesByUri["uri://d1"] = ReadArchiveEntry("d1.litebox", archiveDup1.copyOf())
            fakeBackupGateway.entriesByUri["uri://d2"] = ReadArchiveEntry("d2.litebox", archiveDup2.copyOf())

            vm.onEvent(BackupRestoreEvent.OnRestoreArchivesPicked(listOf("uri://ex", "uri://d1", "uri://d2")))
            advanceUntilIdle()

            val skipPreview = vm.state.value.activeModal as? BackupRestoreModal.RestorePreview
            assertNotNull(skipPreview)
            assertEquals(RestoreConflictPolicy.SKIP, skipPreview!!.conflictPolicy)
            assertEquals(listOf(true, false, true), skipPreview.items.map { it.conflictsWithExisting })

            vm.onEvent(BackupRestoreEvent.ConfirmApplyRestore)
            advanceUntilIdle()

            val skipSummary = vm.state.value.activeModal as? BackupRestoreModal.BackupResultSummary
            assertNotNull(skipSummary)
            assertEquals(1, skipSummary!!.succeededCount)
            assertEquals(2, skipSummary.skippedCount)

            assertEquals("Old Existing", liteAppRepository.getByKey("existing-1")!!.name)
            assertArrayEquals(oldIcon, LiteAppIconStore.existingIconFileOrNull(filesDir, "existing-1")!!.readBytes())
            assertEquals("Dup App", liteAppRepository.getByKey("dup-batch")!!.name)
            assertArrayEquals(dup1Icon, LiteAppIconStore.existingIconFileOrNull(filesDir, "dup-batch")!!.readBytes())

            // 2. OVERWRITE policy: replaces existing-1 fields, children, and icon
            vm.onEvent(BackupRestoreEvent.DismissModal)
            fakeBackupGateway.entriesByUri["uri://ex2"] = ReadArchiveEntry("ex.litebox", archiveExistingUpdate.copyOf())
            vm.onEvent(BackupRestoreEvent.OnRestoreArchivesPicked(listOf("uri://ex2")))
            advanceUntilIdle()
            vm.onEvent(BackupRestoreEvent.SelectConflictPolicy(RestoreConflictPolicy.OVERWRITE))
            vm.onEvent(BackupRestoreEvent.ConfirmApplyRestore)
            advanceUntilIdle()

            val overwritten = liteAppRepository.getByKey("existing-1")!!
            assertEquals("Updated Existing", overwritten.name)
            assertEquals("https://updated.example/", overwritten.startUrl)
            assertEquals(Sandbox.GREEN.suffix, overwritten.sandbox)
            assertEquals(
                listOf("https://updated.example/new"),
                liteAppRepository.getAllEndpoints("existing-1").map { it.url },
            )
            assertEquals(listOf("FreshTag"), liteAppRepository.getTagNamesForLiteApp("existing-1"))
            assertEquals(listOf(UserScriptRef("fresh.user.js")), liteAppRepository.getUserScriptsForLiteApp("existing-1"))
            assertArrayEquals(
                newExistingIcon,
                LiteAppIconStore.existingIconFileOrNull(filesDir, "existing-1")!!.readBytes(),
            )

            // 3. IMPORT_AS_COPY: preserves existing-1 & dup-batch and allocates distinct keys for intra-batch duplicates
            vm.onEvent(BackupRestoreEvent.DismissModal)
            fakeBackupGateway.entriesByUri["uri://copy-ex"] = ReadArchiveEntry("ex.litebox", archiveExistingUpdate.copyOf())
            fakeBackupGateway.entriesByUri["uri://copy-d1"] = ReadArchiveEntry("d1.litebox", archiveDup1.copyOf())
            fakeBackupGateway.entriesByUri["uri://copy-d2"] = ReadArchiveEntry("d2.litebox", archiveDup2.copyOf())

            vm.onEvent(
                BackupRestoreEvent.OnRestoreArchivesPicked(
                    listOf("uri://copy-ex", "uri://copy-d1", "uri://copy-d2"),
                ),
            )
            advanceUntilIdle()
            vm.onEvent(BackupRestoreEvent.SelectConflictPolicy(RestoreConflictPolicy.IMPORT_AS_COPY))
            vm.onEvent(BackupRestoreEvent.ConfirmApplyRestore)
            advanceUntilIdle()

            val copySummary = vm.state.value.activeModal as? BackupRestoreModal.BackupResultSummary
            assertNotNull(copySummary)
            assertEquals(3, copySummary!!.succeededCount)
            assertEquals(0, copySummary.skippedCount)

            val allApps = liteAppRepository.getAllLiteApps()
            // Original 2 + 3 copied = 5 distinct keys
            assertEquals(5, allApps.size)
            assertEquals(5, allApps.map { it.key }.distinct().size)
            assertEquals("Updated Existing", liteAppRepository.getByKey("existing-1")!!.name)
            assertEquals("Dup App", liteAppRepository.getByKey("dup-batch")!!.name)

            val copiedDups = allApps.filter { it.key != "dup-batch" && it.name == "Dup App (Copy)" }
            assertEquals(2, copiedDups.size)
            assertNotEquals(copiedDups[0].key, copiedDups[1].key)
            assertNotNull(LiteAppIconStore.existingIconFileOrNull(filesDir, copiedDups[0].key))
            assertNotNull(LiteAppIconStore.existingIconFileOrNull(filesDir, copiedDups[1].key))

            // Also verify intra-batch duplicate where key is NOT in DB yet under IMPORT_AS_COPY
            vm.onEvent(BackupRestoreEvent.DismissModal)
            val freshDupA = buildHostArchive(key = "fresh-dup", name = "Fresh", startUrl = "https://fresh.example/")
            val freshDupB = buildHostArchive(key = "fresh-dup", name = "Fresh", startUrl = "https://fresh.example/")
            fakeBackupGateway.entriesByUri["uri://f1"] = ReadArchiveEntry("f1.litebox", freshDupA)
            fakeBackupGateway.entriesByUri["uri://f2"] = ReadArchiveEntry("f2.litebox", freshDupB)

            vm.onEvent(BackupRestoreEvent.OnRestoreArchivesPicked(listOf("uri://f1", "uri://f2")))
            advanceUntilIdle()
            vm.onEvent(BackupRestoreEvent.SelectConflictPolicy(RestoreConflictPolicy.IMPORT_AS_COPY))
            vm.onEvent(BackupRestoreEvent.ConfirmApplyRestore)
            advanceUntilIdle()

            val freshApps = liteAppRepository.getAllLiteApps()
                .filter { it.key == "fresh-dup" || it.name == "Fresh (Copy)" }
            assertEquals(2, freshApps.size)
            assertEquals(1, freshApps.count { it.key == "fresh-dup" && it.name == "Fresh" })
            assertEquals(1, freshApps.count { it.key != "fresh-dup" && it.name == "Fresh (Copy)" })

            collectJob.cancel()
        }

    @Test
    fun restoreIconHandling_corruptIconFallsBackToMonogramAndOverwriteNoIconDeletesStaleIcon() =
        runTest(testDispatcher) {
            val staleIcon = samplePng(tagByte = 0x41)
            val staleCorruptTargetIcon = samplePng(tagByte = 0x42)

            seedLiteApp(
                key = "app-stale-noicon",
                name = "Stale NoIcon",
                startUrl = "https://stale1.example/",
                iconPng = staleIcon,
            )
            seedLiteApp(
                key = "app-stale-badicon",
                name = "Stale BadIcon",
                startUrl = "https://stale2.example/",
                iconPng = staleCorruptTargetIcon,
            )

            // 1. Fresh app with corrupt icon still restores DB row cleanly with monogram fallback (no icon file)
            val corruptNewArchive = buildHostArchive(
                key = "new-corrupt-icon",
                name = "Corrupt Icon App",
                startUrl = "https://corrupt.example/",
                iconPngBytes = byteArrayOf(0x01, 0x02, 0x03, 0x04),
            )
            // 2. Existing app overwritten without icon -> deletes stale icon
            val overwriteNoIconArchive = buildHostArchive(
                key = "app-stale-noicon",
                name = "Refreshed NoIcon",
                startUrl = "https://stale1.example/v2",
                iconPngBytes = null,
            )
            // 3. Existing app overwritten with corrupt icon -> DB updated and stale icon deleted
            val overwriteCorruptIconArchive = buildHostArchive(
                key = "app-stale-badicon",
                name = "Refreshed BadIcon",
                startUrl = "https://stale2.example/v2",
                iconPngBytes = byteArrayOf(0x7F, 0x7E, 0x7D),
            )

            fakeBackupGateway.entriesByUri["uri://c1"] = ReadArchiveEntry("c1.litebox", corruptNewArchive)
            fakeBackupGateway.entriesByUri["uri://c2"] = ReadArchiveEntry("c2.litebox", overwriteNoIconArchive)
            fakeBackupGateway.entriesByUri["uri://c3"] = ReadArchiveEntry("c3.litebox", overwriteCorruptIconArchive)

            val vm = createViewModel()
            vm.onEvent(BackupRestoreEvent.OnRestoreArchivesPicked(listOf("uri://c1", "uri://c2", "uri://c3")))
            advanceUntilIdle()
            vm.onEvent(BackupRestoreEvent.SelectConflictPolicy(RestoreConflictPolicy.OVERWRITE))
            vm.onEvent(BackupRestoreEvent.ConfirmApplyRestore)
            advanceUntilIdle()

            val summary = vm.state.value.activeModal as? BackupRestoreModal.BackupResultSummary
            assertNotNull(summary)
            assertEquals(3, summary!!.succeededCount)
            assertTrue(summary.failedNames.isEmpty())

            assertEquals("Corrupt Icon App", liteAppRepository.getByKey("new-corrupt-icon")!!.name)
            assertNull(LiteAppIconStore.existingIconFileOrNull(filesDir, "new-corrupt-icon"))

            assertEquals("Refreshed NoIcon", liteAppRepository.getByKey("app-stale-noicon")!!.name)
            assertNull(LiteAppIconStore.existingIconFileOrNull(filesDir, "app-stale-noicon"))

            assertEquals("Refreshed BadIcon", liteAppRepository.getByKey("app-stale-badicon")!!.name)
            assertNull(LiteAppIconStore.existingIconFileOrNull(filesDir, "app-stale-badicon"))
        }

    @Test
    fun restoreMissingUserScripts_surfacesMissingScriptNamesInPreviewAndSummary() =
        runTest(testDispatcher) {
            userScriptDiskStore.saveScript(
                rawSource = """
                    // ==UserScript==
                    // @name Installed Helper
                    // @match https://*/*
                    // @grant none
                    // ==/UserScript==
                    console.log('installed');
                """.trimIndent(),
                suggestedFileName = "installed.user.js",
                preferSuggestedFileName = true,
            ).getOrThrow().let { }

            val archiveBytes = buildHostArchive(
                key = "scripted-app",
                name = "Scripted App",
                startUrl = "https://scripted.example/",
                userScripts = listOf("installed.user.js", "missing-helper.user.js", "missing-theme.user.js"),
            )
            fakeBackupGateway.entriesByUri["uri://scripted"] = ReadArchiveEntry("scripted.litebox", archiveBytes)

            val vm = createViewModel()
            vm.onEvent(BackupRestoreEvent.OnRestoreArchivesPicked(listOf("uri://scripted")))
            advanceUntilIdle()

            val preview = vm.state.value.activeModal as? BackupRestoreModal.RestorePreview
            assertNotNull(preview)
            assertEquals(
                listOf("missing-helper.user.js", "missing-theme.user.js"),
                preview!!.items.single().missingUserScripts,
            )

            vm.onEvent(BackupRestoreEvent.ConfirmApplyRestore)
            advanceUntilIdle()

            val summary = vm.state.value.activeModal as? BackupRestoreModal.BackupResultSummary
            assertNotNull(summary)
            assertEquals(1, summary!!.succeededCount)
            assertEquals(
                listOf("missing-helper.user.js", "missing-theme.user.js"),
                summary.missingUserScripts,
            )
            assertEquals(
                listOf(
                    UserScriptRef("installed.user.js"),
                    UserScriptRef("missing-helper.user.js"),
                    UserScriptRef("missing-theme.user.js"),
                ),
                liteAppRepository.getUserScriptsForLiteApp("scripted-app"),
            )
        }

    @Test
    fun dismissOrCancelModal_clearsPassphrasesAndPendingArchiveBuffers() =
        runTest(testDispatcher) {
            seedLiteApp(key = "sec-app", name = "Secret App", startUrl = "https://sec.example/")
            val vmStore = ViewModelStore()
            val vm = createViewModel(vmStore)

            // 1. Export options: toggle off clears draft; SAF cancel clears pending passphrase
            vm.onEvent(BackupRestoreEvent.OpenSingleExport("sec-app", "Secret App"))
            vm.onEvent(BackupRestoreEvent.ToggleEncryptExport(true))
            vm.onEvent(BackupRestoreEvent.UpdateExportPassphrase("export-secret"))
            vm.onEvent(BackupRestoreEvent.UpdateExportConfirmPassphrase("export-secret"))
            vm.onEvent(BackupRestoreEvent.ToggleEncryptExport(false))
            val disabledModal = vm.state.value.activeModal as BackupRestoreModal.ExportOptions
            assertEquals("", disabledModal.passphraseDraft)
            assertEquals("", disabledModal.confirmPassphraseDraft)

            vm.onEvent(BackupRestoreEvent.ToggleEncryptExport(true))
            vm.onEvent(BackupRestoreEvent.UpdateExportPassphrase("export-secret-2"))
            vm.onEvent(BackupRestoreEvent.UpdateExportConfirmPassphrase("export-secret-2"))
            vm.onEvent(BackupRestoreEvent.ConfirmExportOptions)
            advanceUntilIdle()
            assertNull(vm.state.value.activeModal)

            // User cancels SAF CreateDocument -> stale URI callback does nothing
            vm.onEvent(BackupRestoreEvent.OnSingleBackupUriSelected(null))
            advanceUntilIdle()
            vm.onEvent(BackupRestoreEvent.OnSingleBackupUriSelected("content://backup/should-not-write.litebox"))
            advanceUntilIdle()
            assertTrue(fakeBackupGateway.writtenSingleArchives.isEmpty())

            // 2. Encrypted restore DismissModal wipes raw encrypted ByteArray buffer & clears draft
            val encBuf1 = buildHostArchive(
                key = "locked-1",
                name = "Locked 1",
                startUrl = "https://locked1.example/",
                passphrase = "secret-restore-1",
            )
            assertTrue(encBuf1.any { it != 0.toByte() })
            fakeBackupGateway.entriesByUri["uri://locked-1"] = ReadArchiveEntry("locked-1.litebox", encBuf1)

            vm.onEvent(BackupRestoreEvent.OnRestoreArchivesPicked(listOf("uri://locked-1")))
            advanceUntilIdle()
            vm.onEvent(BackupRestoreEvent.UpdateRestorePassphrase("typed-secret"))
            assertTrue(vm.state.value.activeModal is BackupRestoreModal.RestorePassphrasePrompt)

            vm.onEvent(BackupRestoreEvent.DismissModal)
            assertNull(vm.state.value.activeModal)
            assertTrue(encBuf1.all { it == 0.toByte() })

            // 3. ViewModelStore.clear() (onCleared) wipes pending encrypted & decoded icon buffers and clears state
            val plainBuf = buildHostArchive(
                key = "plain-wipe",
                name = "Plain Wipe",
                startUrl = "https://wipe.example/",
                iconPngBytes = samplePng(tagByte = 0x55),
            )
            val encBuf2 = buildHostArchive(
                key = "locked-2",
                name = "Locked 2",
                startUrl = "https://locked2.example/",
                passphrase = "secret-restore-2",
            )
            fakeBackupGateway.entriesByUri["uri://plain-wipe"] = ReadArchiveEntry("plain.litebox", plainBuf)
            fakeBackupGateway.entriesByUri["uri://locked-2"] = ReadArchiveEntry("locked-2.litebox", encBuf2)

            vm.onEvent(BackupRestoreEvent.OnRestoreArchivesPicked(listOf("uri://plain-wipe", "uri://locked-2")))
            advanceUntilIdle()
            vm.onEvent(BackupRestoreEvent.UpdateRestorePassphrase("draft-before-clear"))
            assertTrue(vm.state.value.activeModal is BackupRestoreModal.RestorePassphrasePrompt)

            vmStore.clear()

            assertNull(vm.state.value.activeModal)
            assertFalse(vm.state.value.isBusy)
            assertTrue(plainBuf.all { it == 0.toByte() })
            assertTrue(encBuf2.all { it == 0.toByte() })
        }

    @Test
    fun dismissModal_whileDecryptInFlight_preservesWorkerBufferAndDoesNotClobberReplacementRestore() =
        runTest(testDispatcher) {
            val enc1Buf = buildHostArchive(
                key = "enc-slow",
                name = "Slow Encrypted",
                startUrl = "https://slow.example/",
                passphrase = "slow-pass",
            )
            val enc1Snapshot = enc1Buf.copyOf()
            val enc2Buf = buildHostArchive(
                key = "enc-fast",
                name = "Fast Encrypted",
                startUrl = "https://fast.example/",
                passphrase = "fast-pass",
            )
            fakeBackupGateway.entriesByUri["uri://enc-slow"] = ReadArchiveEntry("slow.litebox", enc1Buf)
            fakeBackupGateway.entriesByUri["uri://enc-fast"] = ReadArchiveEntry("fast.litebox", enc2Buf)

            val decryptEntered = CompletableDeferred<Unit>()
            val decryptRelease = CompletableDeferred<Unit>()
            var observedWorkerBytes: ByteArray? = null
            var observedBytesAfterRelease: ByteArray? = null

            val vm = createViewModel(
                extractFnOverride = { bytes, passphrase ->
                    if (passphrase == "slow-pass") {
                        observedWorkerBytes = bytes
                        withContext(NonCancellable) {
                            decryptEntered.complete(Unit)
                            decryptRelease.await()
                        }
                        observedBytesAfterRelease = bytes.copyOf()
                    }
                    extractHostArchive(bytes, passphrase)
                },
            )

            vm.onEvent(BackupRestoreEvent.OnRestoreArchivesPicked(listOf("uri://enc-slow")))
            advanceUntilIdle()
            assertTrue(vm.state.value.activeModal is BackupRestoreModal.RestorePassphrasePrompt)

            vm.onEvent(BackupRestoreEvent.UpdateRestorePassphrase("slow-pass"))
            vm.onEvent(BackupRestoreEvent.SubmitRestorePassphrase)
            runCurrent()
            assertTrue(decryptEntered.isCompleted)
            assertTrue((vm.state.value.activeModal as BackupRestoreModal.RestorePassphrasePrompt).isDecrypting)

            // Cancel via DismissModal while worker is still executing extractLiteboxArchiveFn
            vm.onEvent(BackupRestoreEvent.DismissModal)
            assertNull(vm.state.value.activeModal)
            assertFalse(vm.state.value.isBusy)
            assertTrue(enc1Buf.all { it == 0.toByte() })
            assertNotNull(observedWorkerBytes)
            assertTrue(observedWorkerBytes!!.contentEquals(enc1Snapshot))

            // Start replacement restore before the cancelled worker unwinds
            val job2ReadGate = CompletableDeferred<Unit>()
            fakeBackupGateway.readGate = job2ReadGate
            vm.onEvent(BackupRestoreEvent.OnRestoreArchivesPicked(listOf("uri://enc-fast")))
            runCurrent()
            assertTrue(vm.state.value.isBusy)

            // Let cancelled worker finish and unwind on Main while replacement restore is still suspended
            decryptRelease.complete(Unit)
            runCurrent()

            assertNotNull(observedBytesAfterRelease)
            assertTrue(observedBytesAfterRelease!!.contentEquals(enc1Snapshot))
            assertTrue(observedWorkerBytes.all { it == 0.toByte() })
            assertTrue(vm.state.value.isBusy)

            // Complete replacement restore and verify its buffers & state survived intact
            job2ReadGate.complete(Unit)
            advanceUntilIdle()
            val job2Prompt = vm.state.value.activeModal as? BackupRestoreModal.RestorePassphrasePrompt
            assertNotNull(job2Prompt)
            assertEquals(1, job2Prompt!!.lockedCount)
            assertTrue(enc2Buf.any { it != 0.toByte() })

            vm.onEvent(BackupRestoreEvent.UpdateRestorePassphrase("fast-pass"))
            vm.onEvent(BackupRestoreEvent.SubmitRestorePassphrase)
            advanceUntilIdle()
            assertTrue(vm.state.value.activeModal is BackupRestoreModal.RestorePreview)

            vm.onEvent(BackupRestoreEvent.ConfirmApplyRestore)
            advanceUntilIdle()
            assertNotNull(liteAppRepository.getByKey("enc-fast"))
        }

    @Test
    fun dismissModal_whileIconDecodeInFlight_preservesWorkerIconBufferAndDoesNotClobberReplacementExport() =
        runTest(testDispatcher) {
            seedLiteApp(
                key = "export-app",
                name = "Export App",
                startUrl = "https://export.example/",
                iconPng = samplePng(tagByte = 0x61),
            )
            val restoreIcon = samplePng(tagByte = 0x77)
            val restoreArchive = buildHostArchive(
                key = "restore-icon-app",
                name = "Restore Icon App",
                startUrl = "https://restoreicon.example/",
                iconPngBytes = restoreIcon,
            )
            fakeBackupGateway.entriesByUri["uri://restore-icon"] =
                ReadArchiveEntry("restore-icon.litebox", restoreArchive)

            val decodeEntered = CompletableDeferred<Unit>()
            val decodeRelease = CompletableDeferred<Unit>()
            fakeIconDecodeGateway.decodeEntered = decodeEntered
            fakeIconDecodeGateway.decodeRelease = decodeRelease

            val vm = createViewModel()
            vm.onEvent(BackupRestoreEvent.OnRestoreArchivesPicked(listOf("uri://restore-icon")))
            advanceUntilIdle()
            assertTrue(vm.state.value.activeModal is BackupRestoreModal.RestorePreview)

            vm.onEvent(BackupRestoreEvent.ConfirmApplyRestore)
            runCurrent()
            assertTrue(decodeEntered.isCompleted)
            assertTrue(vm.state.value.isBusy)

            // Cancel via DismissModal while decodeIconBytesToPng is still running on ioDispatcher
            vm.onEvent(BackupRestoreEvent.DismissModal)
            assertNull(vm.state.value.activeModal)
            assertFalse(vm.state.value.isBusy)
            val workerIconBytes = fakeIconDecodeGateway.observedInputBytes
            assertNotNull(workerIconBytes)
            assertTrue(workerIconBytes!!.contentEquals(restoreIcon))

            // Start replacement batch export before cancelled icon decode finishes unwinding
            vm.onEvent(BackupRestoreEvent.OpenBatchExport)
            advanceUntilIdle()
            assertTrue(vm.state.value.activeModal is BackupRestoreModal.ExportOptions)

            vm.onEvent(BackupRestoreEvent.ConfirmExportOptions)
            runCurrent()
            val batchWriteGate = CompletableDeferred<Unit>()
            fakeBackupGateway.writeBatchGate = batchWriteGate
            vm.onEvent(BackupRestoreEvent.OnBackupDirectorySelected("content://tree/replacement-export"))
            runCurrent()
            assertTrue(vm.state.value.isBusy)

            // Release cancelled icon decode so it finishes and unwinds while batch export is active
            decodeRelease.complete(Unit)
            runCurrent()

            assertNotNull(fakeIconDecodeGateway.observedInputAfterWait)
            assertTrue(fakeIconDecodeGateway.observedInputAfterWait!!.contentEquals(restoreIcon))
            assertTrue(workerIconBytes.all { it == 0.toByte() })
            assertTrue(vm.state.value.isBusy)

            // Finish replacement batch export cleanly
            batchWriteGate.complete(Unit)
            advanceUntilIdle()

            val summary = vm.state.value.activeModal as? BackupRestoreModal.BackupResultSummary
            assertNotNull(summary)
            assertFalse(summary!!.isRestore)
            assertEquals(2, summary.succeededCount)
            assertFalse(vm.state.value.isBusy)
            assertEquals(2, fakeBackupGateway.writtenBatchTrees["content://tree/replacement-export"]?.size)
            assertNull(LiteAppIconStore.existingIconFileOrNull(filesDir, "restore-icon-app"))
        }

    @Test
    fun restoreCaseSensitiveKeys_treatsMixedCaseKeyAsDistinctWhileExactCaseOverwritesAndCopiesAvoidCaseCollision() =
        runTest(testDispatcher) {
            seedLiteApp(
                key = "MyApp",
                name = "Original MyApp",
                startUrl = "https://myapp.example/",
            )

            val lowercaseArchive = buildHostArchive(
                key = "myapp",
                name = "Lowercase App",
                startUrl = "https://lower.example/",
            )
            val exactCaseArchive = buildHostArchive(
                key = "MyApp",
                name = "Updated MyApp",
                startUrl = "https://myapp.example/v2",
            )

            val vm = createViewModel(generateLiteAppKeyFnOverride = { "myapp" })

            // 1. Mixed-case "myapp" does NOT conflict under SKIP, while exact "MyApp" DOES conflict
            fakeBackupGateway.entriesByUri["uri://lower"] = ReadArchiveEntry("lower.litebox", lowercaseArchive.copyOf())
            fakeBackupGateway.entriesByUri["uri://exact"] = ReadArchiveEntry("exact.litebox", exactCaseArchive.copyOf())

            vm.onEvent(BackupRestoreEvent.OnRestoreArchivesPicked(listOf("uri://lower", "uri://exact")))
            advanceUntilIdle()

            val skipPreview = vm.state.value.activeModal as? BackupRestoreModal.RestorePreview
            assertNotNull(skipPreview)
            assertEquals(listOf(false, true), skipPreview!!.items.map { it.conflictsWithExisting })

            vm.onEvent(BackupRestoreEvent.ConfirmApplyRestore)
            advanceUntilIdle()

            val skipSummary = vm.state.value.activeModal as? BackupRestoreModal.BackupResultSummary
            assertNotNull(skipSummary)
            assertEquals(1, skipSummary!!.succeededCount)
            assertEquals(1, skipSummary.skippedCount)
            assertEquals("Original MyApp", liteAppRepository.getByKey("MyApp")?.name)
            assertEquals("Lowercase App", liteAppRepository.getByKey("myapp")?.name)

            // 2. Fresh mixed-case "myapp" under OVERWRITE inserts cleanly without clobbering "MyApp"
            vm.onEvent(BackupRestoreEvent.DismissModal)
            liteAppRepository.deleteLiteAppByKey("myapp")
            fakeBackupGateway.entriesByUri["uri://lower-ow"] = ReadArchiveEntry("lower.litebox", lowercaseArchive.copyOf())
            vm.onEvent(BackupRestoreEvent.OnRestoreArchivesPicked(listOf("uri://lower-ow")))
            advanceUntilIdle()

            val owLowerPreview = vm.state.value.activeModal as? BackupRestoreModal.RestorePreview
            assertNotNull(owLowerPreview)
            assertFalse(owLowerPreview!!.items.single().conflictsWithExisting)

            vm.onEvent(BackupRestoreEvent.SelectConflictPolicy(RestoreConflictPolicy.OVERWRITE))
            vm.onEvent(BackupRestoreEvent.ConfirmApplyRestore)
            advanceUntilIdle()

            assertEquals("Original MyApp", liteAppRepository.getByKey("MyApp")?.name)
            assertEquals("Lowercase App", liteAppRepository.getByKey("myapp")?.name)
            assertEquals(2, liteAppRepository.getAllLiteApps().size)

            // 3. Exact "MyApp" under OVERWRITE matches and overwrites "MyApp" without touching "myapp"
            vm.onEvent(BackupRestoreEvent.DismissModal)
            fakeBackupGateway.entriesByUri["uri://exact-ow"] = ReadArchiveEntry("exact.litebox", exactCaseArchive.copyOf())
            vm.onEvent(BackupRestoreEvent.OnRestoreArchivesPicked(listOf("uri://exact-ow")))
            advanceUntilIdle()

            val owExactPreview = vm.state.value.activeModal as? BackupRestoreModal.RestorePreview
            assertNotNull(owExactPreview)
            assertTrue(owExactPreview!!.items.single().conflictsWithExisting)

            vm.onEvent(BackupRestoreEvent.SelectConflictPolicy(RestoreConflictPolicy.OVERWRITE))
            vm.onEvent(BackupRestoreEvent.ConfirmApplyRestore)
            advanceUntilIdle()

            assertEquals("Updated MyApp", liteAppRepository.getByKey("MyApp")?.name)
            assertEquals("Lowercase App", liteAppRepository.getByKey("myapp")?.name)
            assertEquals(2, liteAppRepository.getAllLiteApps().size)

            // 4. IMPORT_AS_COPY on exact conflict still prevents case-insensitive copy-key collision
            vm.onEvent(BackupRestoreEvent.DismissModal)
            liteAppRepository.deleteLiteAppByKey("myapp")
            fakeBackupGateway.entriesByUri["uri://copy-exact"] = ReadArchiveEntry("exact.litebox", exactCaseArchive.copyOf())
            vm.onEvent(BackupRestoreEvent.OnRestoreArchivesPicked(listOf("uri://copy-exact")))
            advanceUntilIdle()

            vm.onEvent(BackupRestoreEvent.SelectConflictPolicy(RestoreConflictPolicy.IMPORT_AS_COPY))
            vm.onEvent(BackupRestoreEvent.ConfirmApplyRestore)
            advanceUntilIdle()

            val allKeysAfterCopy = liteAppRepository.getAllLiteApps().map { it.key }.toSet()
            assertEquals(setOf("MyApp", "myapp-2"), allKeysAfterCopy)
        }

    @Test
    fun requestStartRestore_clearsPendingExportPassphraseAndModeAfterAbandonedExport() =
        runTest(testDispatcher) {
            seedLiteApp(key = "sec-app", name = "Secret App", startUrl = "https://sec.example/")
            val vm = createViewModel()
            val effects = mutableListOf<BackupRestoreEffect>()
            val collectJob = collectEffects(vm, effects)

            // Single export confirmed with passphrase, then SAF picker abandoned without callback
            vm.onEvent(BackupRestoreEvent.OpenSingleExport("sec-app", "Secret App"))
            vm.onEvent(BackupRestoreEvent.ToggleEncryptExport(true))
            vm.onEvent(BackupRestoreEvent.UpdateExportPassphrase("abandoned-secret"))
            vm.onEvent(BackupRestoreEvent.UpdateExportConfirmPassphrase("abandoned-secret"))
            vm.onEvent(BackupRestoreEvent.ConfirmExportOptions)
            advanceUntilIdle()
            assertTrue(effects.any { it is BackupRestoreEffect.LaunchCreateSingleBackupDocument })

            effects.clear()
            vm.onEvent(BackupRestoreEvent.RequestStartRestore)
            runCurrent()
            assertTrue(BackupRestoreEffect.LaunchPickRestoreArchives in effects)

            // Even if user cancels restore picker and stale single SAF URI callback later fires, export is cleared
            vm.onEvent(BackupRestoreEvent.OnRestoreArchivesPicked(emptyList()))
            vm.onEvent(BackupRestoreEvent.OnSingleBackupUriSelected("content://backup/stale-single.litebox"))
            advanceUntilIdle()
            assertTrue(fakeBackupGateway.writtenSingleArchives.isEmpty())

            // Same check for abandoned batch export SAF tree picker
            vm.onEvent(BackupRestoreEvent.OpenBatchExport)
            advanceUntilIdle()
            vm.onEvent(BackupRestoreEvent.ToggleEncryptExport(true))
            vm.onEvent(BackupRestoreEvent.UpdateExportPassphrase("abandoned-batch-secret"))
            vm.onEvent(BackupRestoreEvent.UpdateExportConfirmPassphrase("abandoned-batch-secret"))
            vm.onEvent(BackupRestoreEvent.ConfirmExportOptions)
            advanceUntilIdle()

            vm.onEvent(BackupRestoreEvent.RequestStartRestore)
            runCurrent()
            vm.onEvent(BackupRestoreEvent.OnBackupDirectorySelected("content://tree/stale-batch"))
            advanceUntilIdle()
            assertTrue(fakeBackupGateway.writtenBatchTrees.isEmpty())

            collectJob.cancel()
        }

    @Test
    fun restorePreviewAndApply_v6ArchiveWithCustomProfilePolicyAndRules_restoresFullMetadata() =
        runTest(testDispatcher) {
            val liteBoxDb = DatabaseFactory.createLiteBoxDatabase(liteBoxDriver)
            val policyRepo = SandboxPolicyRepository(liteBoxDb, testDispatcher)
            val profileId = "profile.work"
            val sandboxId = SandboxId.CustomProfile(profileId)
            val bundle = LiteAppExportBundle(
                liteApp = LiteApp(
                    key = "work-app-1234",
                    name = "Work App",
                    startUrl = "https://work.example/",
                    sandbox = profileId,
                ),
                endpoints = emptyList(),
                tagNames = emptyList(),
                userScripts = emptyList(),
                customSandboxProfile = CustomSandboxProfile(
                    profileId = profileId,
                    displayName = "Work Container",
                    colorHex = "#2979FF",
                    enabled = true,
                ),
                sandboxPolicy = SandboxPolicy(
                    sandboxId = sandboxId,
                    flagSecure = true,
                    outboundMode = OutboundContainmentMode.ROUTE_TO_INCOGNITO,
                ),
                sandboxDomainRules = listOf(
                    SandboxDomainRule(hostPattern = "work.example", sandboxId = sandboxId, enabled = true),
                ),
            )
            val manifestJson = LiteBoxBackupCodec.encodeManifestJson(LiteBoxBackupCodec.buildExportManifest(bundle))
            val archiveBytes = createLiteboxArchive(manifestJson, null, null)
            fakeBackupGateway.entriesByUri["content://restore/work.litebox"] =
                ReadArchiveEntry("work.litebox", archiveBytes)

            val vm = createViewModel()
            vm.onEvent(BackupRestoreEvent.OnRestoreArchivesPicked(listOf("content://restore/work.litebox")))
            advanceUntilIdle()

            val preview = vm.state.value.activeModal as? BackupRestoreModal.RestorePreview
            assertNotNull(preview)
            val candidate = preview!!.items.single()
            assertEquals(sandboxId, candidate.sandboxId)
            assertEquals("Work Container", candidate.customProfile?.displayName)

            vm.onEvent(BackupRestoreEvent.ConfirmApplyRestore)
            advanceUntilIdle()

            assertEquals(profileId, liteAppRepository.getByKey("work-app-1234")?.sandbox)
            assertEquals(1, policyRepo.getCustomProfiles().size)
            assertTrue(policyRepo.getPolicy(sandboxId).flagSecure)
            assertEquals(listOf("work.example"), policyRepo.observeAllDomainRules().first().map { it.hostPattern })
        }

    @Test
    fun batchExport_validatesTreeUriFailFastAndStreamsOneArchiveAtATime() =
        runTest(testDispatcher) {
            seedLiteApp(key = "stream-1", name = "Stream One", startUrl = "https://one.example/")
            seedLiteApp(key = "stream-2", name = "Stream Two", startUrl = "https://two.example/")
            seedLiteApp(key = "stream-3", name = "Stream Three", startUrl = "https://three.example/")

            val producedBuffers = mutableListOf<ByteArray>()
            val peakLiveNonZeroAtWrite = mutableListOf<Int>()
            val vm = createViewModel(
                createFnOverride = { manifestJson, iconPngBytes, passphrase ->
                    val created = createLiteboxArchive(manifestJson, iconPngBytes, passphrase)
                    producedBuffers += created
                    created
                },
            )
            val effects = mutableListOf<BackupRestoreEffect>()
            val collectJob = collectEffects(vm, effects)

            // 1. Invalid tree URI fails fast before creating any archives or files
            fakeBackupGateway.validateTreeResult = Result.failure(IllegalArgumentException("Not a tree URI"))
            vm.onEvent(BackupRestoreEvent.OpenBatchExport)
            advanceUntilIdle()
            vm.onEvent(BackupRestoreEvent.ConfirmExportOptions)
            advanceUntilIdle()
            vm.onEvent(BackupRestoreEvent.OnBackupDirectorySelected("content://bad/not-a-tree"))
            advanceUntilIdle()

            assertEquals(listOf("content://bad/not-a-tree"), fakeBackupGateway.validateTreeCalls)
            assertTrue(producedBuffers.isEmpty())
            assertEquals(0, fakeBackupGateway.writeSingleToTreeCalls)
            assertEquals(0, fakeBackupGateway.writeBatchCalls)
            assertTrue(BackupRestoreEffect.ShowToast(AdminToastKey.BACKUP_EXPORT_FAILED) in effects)

            // 2. Valid tree URI streams one archive at a time and zeroes each buffer immediately after write
            effects.clear()
            fakeBackupGateway.validateTreeCalls.clear()
            fakeBackupGateway.validateTreeResult = Result.success(Unit)
            fakeBackupGateway.onBeforeWriteSingleToTree = {
                val liveCount = producedBuffers.count { buf -> buf.any { it != 0.toByte() } }
                peakLiveNonZeroAtWrite += liveCount
            }

            vm.onEvent(BackupRestoreEvent.OpenBatchExport)
            advanceUntilIdle()
            vm.onEvent(BackupRestoreEvent.ConfirmExportOptions)
            advanceUntilIdle()
            vm.onEvent(BackupRestoreEvent.OnBackupDirectorySelected("content://tree/stream"))
            advanceUntilIdle()

            assertEquals(listOf("content://tree/stream"), fakeBackupGateway.validateTreeCalls)
            assertEquals(0, fakeBackupGateway.writeBatchCalls)
            assertEquals(3, fakeBackupGateway.writeSingleToTreeCalls)
            assertEquals(listOf(1, 1, 1), peakLiveNonZeroAtWrite)
            assertTrue(producedBuffers.all { buf -> buf.all { it == 0.toByte() } })
            assertEquals(3, fakeBackupGateway.writtenBatchTrees["content://tree/stream"]?.size)

            collectJob.cancel()
        }

    @Test
    fun restoreBatch_streamsUriByUri_enforcesCountAndCumulativeEncryptedBytesAndWipesBuffers() =
        runTest(testDispatcher) {
            assertEquals(48L * 1024L * 1024L, BackupRestoreViewModel.MAX_CUMULATIVE_RESTORE_BYTES)
            assertEquals(64, BackupRestoreViewModel.MAX_BATCH_RESTORE_ARCHIVE_COUNT)

            val vm = createViewModel()
            val effects = mutableListOf<BackupRestoreEffect>()
            val collectJob = collectEffects(vm, effects)

            // 1. > MAX_BATCH_RESTORE_ARCHIVE_COUNT (64) rejected before reading any URI
            val oversizedUriBatch = List(65) { index -> "uri://too-many-$index" }
            vm.onEvent(BackupRestoreEvent.OnRestoreArchivesPicked(oversizedUriBatch))
            advanceUntilIdle()

            assertEquals(0, fakeBackupGateway.readSingleCalls.size)
            assertEquals(0, fakeBackupGateway.readBatchCalls)
            assertNull(vm.state.value.activeModal)
            assertTrue(BackupRestoreEffect.ShowToast(AdminToastKey.BACKUP_RESTORE_FAILED) in effects)

            // 2. Plain archives are decoded and zeroed URI-by-URI before reading the next URI
            effects.clear()
            val plain1 = buildHostArchive("p1", "Plain 1", "https://p1.example/")
            val plain2 = buildHostArchive("p2", "Plain 2", "https://p2.example/")
            val enc1 = buildHostArchive("e1", "Enc 1", "https://e1.example/", passphrase = "secret")
            fakeBackupGateway.entriesByUri["uri://p1"] = ReadArchiveEntry("p1.litebox", plain1)
            fakeBackupGateway.entriesByUri["uri://p2"] = ReadArchiveEntry("p2.litebox", plain2)
            fakeBackupGateway.entriesByUri["uri://e1"] = ReadArchiveEntry("e1.litebox", enc1)

            var plain1ZeroedBeforeReadP2 = false
            var plain2ZeroedBeforeReadE1 = false
            fakeBackupGateway.onBeforeReadSingle = { uri ->
                if (uri == "uri://p2") {
                    plain1ZeroedBeforeReadP2 = plain1.all { it == 0.toByte() }
                } else if (uri == "uri://e1") {
                    plain2ZeroedBeforeReadE1 = plain2.all { it == 0.toByte() }
                }
            }

            vm.onEvent(BackupRestoreEvent.OnRestoreArchivesPicked(listOf("uri://p1", "uri://p2", "uri://e1")))
            advanceUntilIdle()

            assertEquals(0, fakeBackupGateway.readBatchCalls)
            assertEquals(listOf("uri://p1", "uri://p2", "uri://e1"), fakeBackupGateway.readSingleCalls)
            assertTrue(plain1ZeroedBeforeReadP2)
            assertTrue(plain2ZeroedBeforeReadE1)
            val prompt = vm.state.value.activeModal as? BackupRestoreModal.RestorePassphrasePrompt
            assertNotNull(prompt)
            assertEquals(1, prompt!!.lockedCount)
            assertEquals(2, prompt.decodedSoFarCount)

            vm.onEvent(BackupRestoreEvent.DismissModal)
            assertTrue(enc1.all { it == 0.toByte() })

            // 3. Cumulative encrypted buffer limit (48 MiB): 3 x 16 MiB succeeds, 48 MiB + 16 bytes aborts and wipes all
            val magic = byteArrayOf('L'.code.toByte(), 'B'.code.toByte(), 'E'.code.toByte(), 'N'.code.toByte(), 'C'.code.toByte(), '1'.code.toByte(), 0, 0)
            fun fakeEncryptedBytes(size: Int): ByteArray = ByteArray(size).also { buf ->
                magic.copyInto(buf)
                buf[size - 1] = 0x7F
            }

            val sixteenMiB = 16 * 1024 * 1024
            val encA = fakeEncryptedBytes(sixteenMiB)
            val encB = fakeEncryptedBytes(sixteenMiB)
            val encC = fakeEncryptedBytes(sixteenMiB)
            val encOverflow = fakeEncryptedBytes(16)
            fakeBackupGateway.onBeforeReadSingle = null
            fakeBackupGateway.readSingleCalls.clear()
            fakeBackupGateway.entriesByUri["uri://16a"] = ReadArchiveEntry("16a.litebox", encA)
            fakeBackupGateway.entriesByUri["uri://16b"] = ReadArchiveEntry("16b.litebox", encB)
            fakeBackupGateway.entriesByUri["uri://16c"] = ReadArchiveEntry("16c.litebox", encC)
            fakeBackupGateway.entriesByUri["uri://overflow"] = ReadArchiveEntry("overflow.litebox", encOverflow)

            // Exact 48 MiB succeeds
            effects.clear()
            vm.onEvent(BackupRestoreEvent.OnRestoreArchivesPicked(listOf("uri://16a", "uri://16b", "uri://16c")))
            advanceUntilIdle()
            val exactPrompt = vm.state.value.activeModal as? BackupRestoreModal.RestorePassphrasePrompt
            assertNotNull(exactPrompt)
            assertEquals(3, exactPrompt!!.lockedCount)
            vm.onEvent(BackupRestoreEvent.DismissModal)
            assertTrue(encA.all { it == 0.toByte() })
            assertTrue(encB.all { it == 0.toByte() })
            assertTrue(encC.all { it == 0.toByte() })

            // 48 MiB + 16 bytes exceeds MAX_CUMULATIVE_RESTORE_BYTES -> fails and wipes all buffers
            val encA2 = fakeEncryptedBytes(sixteenMiB)
            val encB2 = fakeEncryptedBytes(sixteenMiB)
            val encC2 = fakeEncryptedBytes(sixteenMiB)
            val encOverflow2 = fakeEncryptedBytes(16)
            fakeBackupGateway.entriesByUri["uri://16a2"] = ReadArchiveEntry("16a2.litebox", encA2)
            fakeBackupGateway.entriesByUri["uri://16b2"] = ReadArchiveEntry("16b2.litebox", encB2)
            fakeBackupGateway.entriesByUri["uri://16c2"] = ReadArchiveEntry("16c2.litebox", encC2)
            fakeBackupGateway.entriesByUri["uri://overflow2"] = ReadArchiveEntry("overflow2.litebox", encOverflow2)

            effects.clear()
            vm.onEvent(
                BackupRestoreEvent.OnRestoreArchivesPicked(
                    listOf("uri://16a2", "uri://16b2", "uri://16c2", "uri://overflow2"),
                ),
            )
            advanceUntilIdle()

            assertNull(vm.state.value.activeModal)
            assertTrue(BackupRestoreEffect.ShowToast(AdminToastKey.BACKUP_RESTORE_FAILED) in effects)
            assertTrue(encA2.all { it == 0.toByte() })
            assertTrue(encB2.all { it == 0.toByte() })
            assertTrue(encC2.all { it == 0.toByte() })
            assertTrue(encOverflow2.all { it == 0.toByte() })

            collectJob.cancel()
        }

    @Test
    fun dismissModal_whileReadSingleArchiveReturning_wipesReadBytesOnCancellation() =
        runTest(testDispatcher) {
            val slowReadBuf = buildHostArchive(
                key = "slow-read-app",
                name = "Slow Read App",
                startUrl = "https://slowread.example/",
                passphrase = "secret",
            )
            assertTrue(slowReadBuf.any { it != 0.toByte() })

            val readEntered = CompletableDeferred<Unit>()
            val readRelease = CompletableDeferred<Unit>()
            fakeBackupGateway.entriesByUri["uri://slow-read"] = ReadArchiveEntry("slow-read.litebox", slowReadBuf)
            fakeBackupGateway.readNonCancellableEntered = readEntered
            fakeBackupGateway.readGate = readRelease

            val vm = createViewModel()
            vm.onEvent(BackupRestoreEvent.OnRestoreArchivesPicked(listOf("uri://slow-read")))
            runCurrent()
            assertTrue(readEntered.isCompleted)
            assertTrue(vm.state.value.isBusy)

            // DismissModal cancels activeJob while readSingleArchiveFromUri is mid-flight
            vm.onEvent(BackupRestoreEvent.DismissModal)
            assertNull(vm.state.value.activeModal)
            assertFalse(vm.state.value.isBusy)

            // Gateway returns slowReadBuf after cancellation; inner guard must wipe it immediately
            readRelease.complete(Unit)
            advanceUntilIdle()
            assertTrue(slowReadBuf.all { it == 0.toByte() })
        }

    private fun createViewModel(
        store: ViewModelStore = ViewModelStore().also { activeStores += it },
        createFnOverride: (suspend (String, ByteArray?, String?) -> ByteArray)? = null,
        extractFnOverride: (suspend (ByteArray, String?) -> ExtractedLiteBoxArchive)? = null,
        generateLiteAppKeyFnOverride: ((String) -> String)? = null,
    ): BackupRestoreViewModel {
        val factory = object : ViewModelProvider.Factory {
            override fun <T : ViewModel> create(modelClass: Class<T>): T {
                require(modelClass.isAssignableFrom(BackupRestoreViewModel::class.java))
                return requireNotNull(
                    modelClass.cast(
                        BackupRestoreViewModel(
                            liteAppRepository = liteAppRepository,
                            userScriptDiskStore = userScriptDiskStore,
                            backupArchiveGateway = fakeBackupGateway,
                            iconDecodeGateway = fakeIconDecodeGateway,
                            filesDir = filesDir,
                            createLiteboxArchiveFn = createFnOverride ?: { manifest, icon, pass ->
                                createLiteboxArchive(manifest, icon, pass)
                            },
                            extractLiteboxArchiveFn = extractFnOverride ?: { bytes, passphrase ->
                                extractHostArchive(bytes, passphrase)
                            },
                            generateLiteAppKeyFn = generateLiteAppKeyFnOverride ?: ::generateLiteAppKey,
                            sanitizeFilenameFn = ::sanitizeFilename,
                            ioDispatcher = testDispatcher,
                            defaultDispatcher = testDispatcher,
                        ),
                    ),
                )
            }
        }
        return ViewModelProvider(store, factory)[BackupRestoreViewModel::class.java]
    }

    private fun TestScope.collectEffects(
        vm: BackupRestoreViewModel,
        target: MutableList<BackupRestoreEffect>,
    ): Job = collectFlow(vm.effects, target)

    private suspend fun seedLiteApp(
        key: String,
        name: String,
        startUrl: String,
        sandbox: Sandbox = Sandbox.DEFAULT,
        themeColorHex: String? = null,
        iconPng: ByteArray? = null,
        tags: List<String> = emptyList(),
        userScripts: List<String> = emptyList(),
    ) {
        liteAppRepository.upsertLiteApp(
            LiteApp(
                key = key,
                name = name,
                startUrl = startUrl,
                sandbox = sandbox.suffix.takeIf { it.isNotEmpty() },
                themeColorHex = themeColorHex,
                displayOrder = 0L,
                settings = CoreWebViewSettings(
                    dayNightMode = DayNightMode.DAY,
                    openLinks = OpenLinksMode.IN_APP,
                ),
                permissions = Permissions(location = PermissionState.GRANTED),
            ),
        )
        for ((idx, tagName) in tags.withIndex()) {
            liteAppRepository.insertTag(tagName, idx.toLong())
            val tag = liteAppRepository.getAllTags().first { it.name.equals(tagName, ignoreCase = true) }
            liteAppRepository.addTagToLiteApp(key, tag.id)
        }
        for (script in userScripts) {
            liteAppRepository.addUserScriptToLiteApp(key, UserScriptRef(script))
        }
        if (iconPng != null) {
            LiteAppIconStore.writeIconPng(filesDir, key, iconPng, testDispatcher).getOrThrow().let { }
        }
    }

    private fun extractHostArchive(bytes: ByteArray, passphrase: String?) = extractLiteboxArchive(
        bytes,
        ArchiveExtractOptions(
            passphrase = passphrase,
            maxEntries = RustCoreBridge.DEFAULT_ARCHIVE_MAX_ENTRIES,
            maxUncompressedBytes = RustCoreBridge.DEFAULT_ARCHIVE_MAX_UNCOMPRESSED_BYTES,
        ),
    )

    private fun buildHostArchive(
        key: String,
        name: String,
        startUrl: String,
        sandbox: Sandbox = Sandbox.DEFAULT,
        iconPngBytes: ByteArray? = null,
        passphrase: String? = null,
        tags: List<String> = emptyList(),
        userScripts: List<String> = emptyList(),
        bookmarks: List<Pair<String, String>> = emptyList(),
    ): ByteArray {
        val bundle = LiteAppExportBundle(
            liteApp = LiteApp(
                key = key,
                name = name,
                startUrl = startUrl,
                sandbox = sandbox.suffix.takeIf { it.isNotEmpty() },
            ),
            endpoints = bookmarks.mapIndexed { idx, (label, url) ->
                Endpoint(
                    liteAppKey = key,
                    role = EndpointRole.BOOKMARK,
                    url = url,
                    name = label,
                    displayOrder = idx.toLong(),
                )
            },
            tagNames = tags,
            userScripts = userScripts.map(::UserScriptRef),
        )
        val manifestJson = LiteBoxBackupCodec.encodeManifestJson(LiteBoxBackupCodec.buildExportManifest(bundle))
        return createLiteboxArchive(manifestJson, iconPngBytes, passphrase)
    }

    private fun samplePng(tagByte: Byte): ByteArray = byteArrayOf(
        0x89.toByte(),
        0x50,
        0x4E,
        0x47,
        0x0D,
        0x0A,
        0x1A,
        0x0A,
        tagByte,
        0x01,
        0x02,
    )

    private class FakeBackupArchiveGateway : BackupArchiveGateway {
        val writtenSingleArchives = linkedMapOf<String, ByteArray>()
        val writtenBatchTrees = linkedMapOf<String, MutableList<NamedArchivePayload>>()
        val entriesByUri = linkedMapOf<String, ReadArchiveEntry>()
        val validateTreeCalls = mutableListOf<String>()
        var validateTreeResult: Result<Unit> = Result.success(Unit)
        var writeSingleToTreeCalls: Int = 0
        var writeBatchCalls: Int = 0
        val readSingleCalls = mutableListOf<String>()
        var readBatchCalls: Int = 0
        var onBeforeWriteSingleToTree: ((NamedArchivePayload) -> Unit)? = null
        var onBeforeReadSingle: ((String) -> Unit)? = null
        var readNonCancellableEntered: CompletableDeferred<Unit>? = null
        var readGate: CompletableDeferred<Unit>? = null
        var writeBatchGate: CompletableDeferred<Unit>? = null

        override suspend fun writeSingleArchiveToUri(
            uriString: String,
            payloadBytes: ByteArray,
        ): Result<Unit> {
            writtenSingleArchives[uriString] = payloadBytes.copyOf()
            return Result.success(Unit)
        }

        override suspend fun validateBackupTreeUri(treeUriString: String): Result<Unit> {
            validateTreeCalls += treeUriString
            return validateTreeResult
        }

        override suspend fun writeSingleArchiveToTree(
            treeUriString: String,
            archive: NamedArchivePayload,
        ): Result<Unit> {
            writeBatchGate?.await()
            writeSingleToTreeCalls++
            onBeforeWriteSingleToTree?.invoke(archive)
            writtenBatchTrees.getOrPut(treeUriString) { mutableListOf() } +=
                NamedArchivePayload(archive.suggestedFileName, archive.bytes.copyOf())
            return Result.success(Unit)
        }

        override suspend fun writeBatchArchivesToTree(
            treeUriString: String,
            archives: List<NamedArchivePayload>,
        ): Result<BatchWriteReport> {
            writeBatchCalls++
            writeBatchGate?.await()
            writtenBatchTrees[treeUriString] = archives.mapTo(mutableListOf()) {
                NamedArchivePayload(it.suggestedFileName, it.bytes.copyOf())
            }
            return Result.success(BatchWriteReport(writtenCount = archives.size, failedNames = emptyList()))
        }

        override suspend fun readSingleArchiveFromUri(uriString: String): Result<ReadArchiveEntry> {
            readSingleCalls += uriString
            onBeforeReadSingle?.invoke(uriString)
            val gate = readGate
            if (gate != null) {
                val entered = readNonCancellableEntered
                if (entered != null) {
                    withContext(NonCancellable) {
                        entered.complete(Unit)
                        gate.await()
                    }
                } else {
                    gate.await()
                }
            }
            val entry = entriesByUri[uriString]
            return if (entry == null) {
                Result.failure(IOException("No matching archive: $uriString"))
            } else {
                Result.success(entry)
            }
        }

        override suspend fun readArchivesFromUris(uriStrings: List<String>): Result<List<ReadArchiveEntry>> {
            readBatchCalls++
            readGate?.await()
            val resolved = uriStrings.mapNotNull { entriesByUri[it] }
            return if (resolved.isEmpty()) {
                Result.failure(IOException("No matching archives"))
            } else {
                Result.success(resolved)
            }
        }
    }

    private class FakeIconDecodeGateway : IconDecodeGateway {
        var decodeEntered: CompletableDeferred<Unit>? = null
        var decodeRelease: CompletableDeferred<Unit>? = null
        var observedInputBytes: ByteArray? = null
        var observedInputAfterWait: ByteArray? = null

        override suspend fun fetchRemoteIconPng(url: String): Result<ByteArray> =
            Result.failure(UnsupportedOperationException("Not used in BackupRestoreViewModelTest"))

        override suspend fun decodeIconBytesToPng(rawBytes: ByteArray): Result<ByteArray> {
            observedInputBytes = rawBytes
            val releaseGate = decodeRelease
            if (releaseGate != null) {
                withContext(NonCancellable) {
                    decodeEntered?.complete(Unit)
                    releaseGate.await()
                }
            }
            observedInputAfterWait = rawBytes.copyOf()
            val pngMagic = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
            val validPng = rawBytes.size >= pngMagic.size &&
                pngMagic.indices.all { idx -> rawBytes[idx] == pngMagic[idx] }
            return if (validPng) {
                Result.success(rawBytes.copyOf())
            } else {
                Result.failure(IllegalArgumentException("Invalid or corrupt icon payload"))
            }
        }
    }
}
