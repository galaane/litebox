package ai.id.vasperalabs.litebox

import android.content.Intent
import ai.id.vasperalabs.litebox.admin.AdminSafLauncherDelegate
import ai.id.vasperalabs.litebox.feature.admin.AdminToastKey
import ai.id.vasperalabs.litebox.feature.admin.backup.BackupRestoreEvent
import ai.id.vasperalabs.litebox.feature.admin.create.CreateLiteAppEvent
import ai.id.vasperalabs.litebox.feature.admin.settings.GlobalSettingsEvent
import ai.id.vasperalabs.litebox.feature.admin.useragent.UserAgentAdminEvent
import ai.id.vasperalabs.litebox.feature.admin.userscripts.UserScriptsSettingsEvent
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AdminSafLauncherDelegateTest {
    private val testDispatcher = StandardTestDispatcher()

    @Test
    fun preInitHost_ignoresAll11LauncherCallbacksWithoutTouchOrToasts() = runTest(testDispatcher) {
        val harness = TestHarness(scope = this, initialized = false)

        harness.delegate.onIconPickedResult("content://icon.png")
        harness.delegate.onUserScriptFileResult("content://script.user.js")
        harness.delegate.onSingleBackupResult(null)
        harness.delegate.onBackupTreeResult(null)
        harness.delegate.onRestoreArchivesResult(listOf("content://a.litebox"))
        harness.delegate.onUserAgentExportResult(null)
        harness.delegate.onUserAgentImportResult(null)
        harness.delegate.onSandboxConfigExportResult(null)
        harness.delegate.onSandboxConfigImportResult(null)
        harness.delegate.onBrowserRoleResult()
        harness.delegate.onNotificationPermissionResult(true)
        advanceUntilIdle()

        assertTrue(harness.createEvents.isEmpty())
        assertTrue(harness.scriptEvents.isEmpty())
        assertTrue(harness.backupEvents.isEmpty())
        assertTrue(harness.uaEvents.isEmpty())
        assertTrue(harness.settingsEvents.isEmpty())
        assertEquals(0, harness.refreshedSettingsCount)
        assertTrue(harness.toasts.isEmpty())
    }

    @Test
    fun iconAndScriptAndRestorePickers_enforceNullEmptyDecodeCancelAndThrowContracts() =
        runTest(testDispatcher) {
            val firstGate = CompletableDeferred<ByteArray?>()
            val validPng = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47)
            var throwOnLaunch = false

            val harness = TestHarness(
                scope = this,
                initialized = true,
                decodeIconPngFn = { uri ->
                    when (uri) {
                        "content://icon/slow" -> firstGate.await()
                        "content://icon/good" -> validPng
                        else -> null
                    }
                },
                shouldThrowOnLaunch = { throwOnLaunch },
            )

            // Pick icon: null ignored, overlapping decode cancels prior job
            harness.delegate.onIconPickedResult(null)
            harness.delegate.onIconPickedResult("content://icon/slow")
            runCurrent()
            harness.delegate.onIconPickedResult("content://icon/good")
            advanceUntilIdle()
            firstGate.complete(byteArrayOf(1, 2, 3))
            advanceUntilIdle()

            assertEquals(1, harness.createEvents.size)
            val picked = harness.createEvents.single() as CreateLiteAppEvent.OnLocalIconPicked
            assertArrayEquals(validPng, picked.pngBytes)

            // Corrupt icon -> OnLocalIconPickFailed, no toast
            harness.createEvents.clear()
            harness.delegate.onIconPickedResult("content://icon/bad")
            advanceUntilIdle()
            assertEquals(listOf(CreateLiteAppEvent.OnLocalIconPickFailed), harness.createEvents)
            assertTrue(harness.toasts.isEmpty())

            // Null/empty ignored on userScript and restore archives pickers
            harness.delegate.onUserScriptFileResult(null)
            harness.delegate.onRestoreArchivesResult(emptyList())
            assertTrue(harness.scriptEvents.isEmpty())
            assertTrue(harness.backupEvents.isEmpty())

            // Valid script + restore archives delivered cleanly
            harness.delegate.onUserScriptFileResult("content://scripts/ok.user.js")
            harness.delegate.onRestoreArchivesResult(listOf("content://b/1.litebox", "content://b/2.litebox"))
            assertEquals(
                listOf(UserScriptsSettingsEvent.ImportExternalUri("content://scripts/ok.user.js")),
                harness.scriptEvents,
            )
            assertEquals(
                listOf(
                    BackupRestoreEvent.OnRestoreArchivesPicked(
                        listOf("content://b/1.litebox", "content://b/2.litebox"),
                    ),
                ),
                harness.backupEvents,
            )

            // Launch throws: icon emits failure event with no toast; userscript & restore emit toasts only
            harness.createEvents.clear()
            harness.backupEvents.clear()
            harness.toasts.clear()
            throwOnLaunch = true

            harness.delegate.launchIconPicker()
            harness.delegate.launchUserScriptPicker()
            harness.delegate.launchRestoreArchivesPicker()

            assertEquals(listOf(CreateLiteAppEvent.OnLocalIconPickFailed), harness.createEvents)
            assertTrue(harness.backupEvents.isEmpty())
            assertEquals(
                listOf(AdminToastKey.USERSCRIPT_READ_FAILED, AdminToastKey.BACKUP_RESTORE_FAILED),
                harness.toasts,
            )
        }

    @Test
    fun backupUserAgentAndSandboxLaunchers_forwardNullOnCancelAndEmitNullPlusToastOnThrow() =
        runTest(testDispatcher) {
            var throwOnLaunch = false
            val harness = TestHarness(
                scope = this,
                initialized = true,
                shouldThrowOnLaunch = { throwOnLaunch },
            )

            // User cancel forwards null to VM without failure toast
            harness.delegate.onSingleBackupResult(null)
            harness.delegate.onBackupTreeResult(null)
            harness.delegate.onUserAgentExportResult(null)
            harness.delegate.onUserAgentImportResult(null)
            harness.delegate.onSandboxConfigExportResult(null)
            harness.delegate.onSandboxConfigImportResult(null)

            assertEquals(
                listOf(
                    BackupRestoreEvent.OnSingleBackupUriSelected(null),
                    BackupRestoreEvent.OnBackupDirectorySelected(null),
                ),
                harness.backupEvents,
            )
            assertEquals(
                listOf(
                    UserAgentAdminEvent.OnExportUriSelected(null),
                    UserAgentAdminEvent.OnImportUriSelected(null),
                ),
                harness.uaEvents,
            )
            assertEquals(
                listOf(
                    GlobalSettingsEvent.OnExportSandboxConfigUriSelected(null),
                    GlobalSettingsEvent.OnImportSandboxConfigUriSelected(null),
                ),
                harness.settingsEvents,
            )
            assertTrue(harness.toasts.isEmpty())

            // Launch throw emits null to VM AND exact failure toast for all 6 launchers
            harness.backupEvents.clear()
            harness.uaEvents.clear()
            harness.settingsEvents.clear()
            throwOnLaunch = true

            harness.delegate.launchSingleBackupCreator("app.litebox")
            harness.delegate.launchBackupDirectoryPicker()
            harness.delegate.launchUserAgentExportCreator("ua.json")
            harness.delegate.launchUserAgentImportPicker()
            harness.delegate.launchSandboxConfigExportCreator("sandbox.json")
            harness.delegate.launchSandboxConfigImportPicker()

            assertEquals(2, harness.backupEvents.size)
            assertEquals(2, harness.uaEvents.size)
            assertEquals(2, harness.settingsEvents.size)
            assertEquals(
                listOf(
                    AdminToastKey.BACKUP_EXPORT_FAILED,
                    AdminToastKey.BACKUP_EXPORT_FAILED,
                    AdminToastKey.UA_BACKUP_FAILED,
                    AdminToastKey.UA_BACKUP_FAILED,
                    AdminToastKey.SANDBOX_BACKUP_FAILED,
                    AdminToastKey.SANDBOX_BACKUP_FAILED,
                ),
                harness.toasts,
            )
        }

    @Test
    fun browserRoleAndNotificationPermission_handleSdkLevelsGrantedThrowAndCancelJobs() =
        runTest(testDispatcher) {
            // 1. SDK < 33 short-circuits granted=true without calling launcher
            val legacyHarness = TestHarness(scope = this, initialized = true, sdkInt = 32)
            legacyHarness.delegate.requestNotificationPermissionIfNeeded()
            assertEquals(
                listOf(GlobalSettingsEvent.OnNotificationPermissionResult(true)),
                legacyHarness.settingsEvents,
            )
            assertEquals(0, legacyHarness.notificationLaunchCount)

            // 2. SDK >= 33 already granted short-circuits true
            val grantedHarness = TestHarness(
                scope = this,
                initialized = true,
                sdkInt = 33,
                hasNotificationPermission = true,
            )
            grantedHarness.delegate.requestNotificationPermissionIfNeeded()
            assertEquals(
                listOf(GlobalSettingsEvent.OnNotificationPermissionResult(true)),
                grantedHarness.settingsEvents,
            )
            assertEquals(0, grantedHarness.notificationLaunchCount)

            // 3. SDK >= 33 needs prompt: launches cleanly, forwards callback, and emits false on throw
            var throwOnLaunch = false
            val promptHarness = TestHarness(
                scope = this,
                initialized = true,
                sdkInt = 33,
                hasNotificationPermission = false,
                shouldThrowOnLaunch = { throwOnLaunch },
            )
            promptHarness.delegate.requestNotificationPermissionIfNeeded()
            assertEquals(1, promptHarness.notificationLaunchCount)
            promptHarness.delegate.onNotificationPermissionResult(false)
            assertEquals(
                listOf(GlobalSettingsEvent.OnNotificationPermissionResult(false)),
                promptHarness.settingsEvents,
            )

            assertTrue(promptHarness.delegate.launchBrowserRoleIntent(Intent()))
            promptHarness.delegate.onBrowserRoleResult()
            assertEquals(1, promptHarness.refreshedSettingsCount)

            throwOnLaunch = true
            assertFalse(promptHarness.delegate.launchBrowserRoleIntent(Intent()))
            promptHarness.delegate.requestNotificationPermissionIfNeeded()
            assertEquals(
                listOf(
                    GlobalSettingsEvent.OnNotificationPermissionResult(false),
                    GlobalSettingsEvent.OnNotificationPermissionResult(false),
                ),
                promptHarness.settingsEvents,
            )

            // 4. cancelJobs aborts in-flight icon decode cleanly
            val hangingGate = CompletableDeferred<ByteArray?>()
            val cancelHarness = TestHarness(
                scope = this,
                initialized = true,
                decodeIconPngFn = { hangingGate.await() },
            )
            cancelHarness.delegate.onIconPickedResult("content://icon/hanging")
            runCurrent()
            cancelHarness.delegate.cancelJobs()
            hangingGate.complete(byteArrayOf(1, 2, 3))
            advanceUntilIdle()
            assertTrue(cancelHarness.createEvents.isEmpty())
        }

    private class TestHarness(
        scope: TestScope,
        initialized: Boolean,
        sdkInt: Int = 34,
        hasNotificationPermission: Boolean = false,
        decodeIconPngFn: suspend (String) -> ByteArray? = { null },
        shouldThrowOnLaunch: () -> Boolean = { false },
    ) {
        val createEvents = mutableListOf<CreateLiteAppEvent>()
        val scriptEvents = mutableListOf<UserScriptsSettingsEvent>()
        val backupEvents = mutableListOf<BackupRestoreEvent>()
        val uaEvents = mutableListOf<UserAgentAdminEvent>()
        val settingsEvents = mutableListOf<GlobalSettingsEvent>()
        val toasts = mutableListOf<AdminToastKey>()
        var refreshedSettingsCount = 0
        var notificationLaunchCount = 0

        val delegate = AdminSafLauncherDelegate(
            isHostInitialized = { initialized },
            sdkInt = sdkInt,
            hasNotificationPermission = { hasNotificationPermission },
            decodeIconPng = decodeIconPngFn,
            scope = scope,
            launchIconPickerFn = { if (shouldThrowOnLaunch()) throw IllegalStateException("no handler") },
            launchUserScriptPickerFn = { if (shouldThrowOnLaunch()) throw IllegalStateException("no handler") },
            launchSingleBackupCreatorFn = { if (shouldThrowOnLaunch()) throw IllegalStateException("no handler") },
            launchBackupDirectoryPickerFn = { if (shouldThrowOnLaunch()) throw IllegalStateException("no handler") },
            launchRestoreArchivesPickerFn = { if (shouldThrowOnLaunch()) throw IllegalStateException("no handler") },
            launchUserAgentExportCreatorFn = { if (shouldThrowOnLaunch()) throw IllegalStateException("no handler") },
            launchUserAgentImportPickerFn = { if (shouldThrowOnLaunch()) throw IllegalStateException("no handler") },
            launchSandboxConfigExportCreatorFn = { if (shouldThrowOnLaunch()) throw IllegalStateException("no handler") },
            launchSandboxConfigImportPickerFn = { if (shouldThrowOnLaunch()) throw IllegalStateException("no handler") },
            launchBrowserRoleIntentFn = { if (shouldThrowOnLaunch()) throw IllegalStateException("no handler") },
            launchNotificationPermissionFn = {
                if (shouldThrowOnLaunch()) throw IllegalStateException("no handler")
                notificationLaunchCount++
            },
            onCreateLiteAppEvent = { createEvents += it },
            onUserScriptsSettingsEvent = { scriptEvents += it },
            onBackupRestoreEvent = { backupEvents += it },
            onUserAgentAdminEvent = { uaEvents += it },
            onGlobalSettingsEvent = { settingsEvents += it },
            onRefreshGlobalSettingsOnHostStart = { refreshedSettingsCount++ },
            onShowToast = { toasts += it },
        )
    }
}
