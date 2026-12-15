package ai.id.vasperalabs.litebox

import ai.id.vasperalabs.litebox.browser.BiometricAuthPort
import ai.id.vasperalabs.litebox.browser.BiometricLockSink
import ai.id.vasperalabs.litebox.browser.BrowserBiometricCoordinator
import ai.id.vasperalabs.litebox.browser.SandboxAuthSessionPort
import ai.id.vasperalabs.litebox.browser.SecuritySettingsLauncherPort
import ai.id.vasperalabs.litebox.browser.WindowSecureFlagPort
import ai.id.vasperalabs.litebox.core.model.CustomSandboxProfile
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxAuthTimeout
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.model.SandboxPolicy
import ai.id.vasperalabs.litebox.feature.browser.BrowserUiState
import ai.id.vasperalabs.litebox.routing.BiometricAuthOutcome
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserBiometricCoordinatorTest {
    private val blueId = SandboxId.BuiltIn(Sandbox.BLUE)

    @Test
    fun initializeOnCreate_setsFlagSecureAndOverlayLockAndHardwareUnavailable() {
        val auth = FakeBiometricAuthPort(canAuth = false)
        val secure = FakeWindowSecureFlagPort()
        val settingsLauncher = FakeSecuritySettingsLauncherPort()
        val session = FakeSandboxAuthSessionPort(unlocked = false)
        val sink = FakeBiometricLockSink()
        val coordinator = createCoordinator(auth, secure, settingsLauncher, session, sink)

        coordinator.initializeOnCreate(
            sandboxId = blueId,
            policySnapshot = SandboxPolicy(
                sandboxId = blueId,
                flagSecure = true,
                requireAuth = true,
            ),
            customProfileSnapshot = null,
        )

        assertEquals(1, secure.initialApplyCount)
        assertTrue(coordinator.initialOverlayLocked)
        assertTrue(coordinator.initialOverlayHardwareUnavailable)
    }

    @Test
    fun fiveFlagSystemPromptSuppression_persistsUntilAllInFlightFlagsClear() {
        val auth = FakeBiometricAuthPort(canAuth = true, deferOutcome = true)
        val secure = FakeWindowSecureFlagPort()
        val settingsLauncher = FakeSecuritySettingsLauncherPort()
        val session = FakeSandboxAuthSessionPort(unlocked = false)
        val sink = FakeBiometricLockSink()
        val coordinator = createCoordinator(auth, secure, settingsLauncher, session, sink)
        val state = initializedState(requireAuth = true, locked = true)

        coordinator.setFileChooserInFlight(true, state)
        coordinator.setPermissionPromptInFlight(true, state)
        coordinator.setIconPickerInFlight(true, state)
        coordinator.openSecuritySettings(state)
        coordinator.launchBiometricUnlock(state)
        assertTrue(coordinator.isSystemPromptActive)
        assertTrue(session.lastSystemPromptActive)

        // Clearing Security Settings while other prompts remain active must preserve systemPromptActive.
        coordinator.onSecuritySettingsResult(state)
        assertTrue(coordinator.isSystemPromptActive)

        coordinator.setFileChooserInFlight(false, state)
        coordinator.setPermissionPromptInFlight(false, state)
        coordinator.setIconPickerInFlight(false, state)
        assertTrue(coordinator.isSystemPromptActive)

        // Dismissing biometric prompt finally lowers all 5 flags.
        auth.emitOutcome(BiometricAuthOutcome.Cancelled)
        assertFalse(coordinator.isSystemPromptActive)
        assertFalse(session.lastSystemPromptActive)
    }

    @Test
    fun launchBiometricUnlock_handlesInFlightDedupInlineSuccessAndClearOnDestroy() {
        val auth = FakeBiometricAuthPort(canAuth = true, deferOutcome = true)
        val secure = FakeWindowSecureFlagPort()
        val settingsLauncher = FakeSecuritySettingsLauncherPort()
        val session = FakeSandboxAuthSessionPort(unlocked = false)
        val sink = FakeBiometricLockSink()
        val coordinator = createCoordinator(auth, secure, settingsLauncher, session, sink)
        val state = initializedState(requireAuth = true, locked = true)

        coordinator.launchBiometricUnlock(state)
        coordinator.launchBiometricUnlock(state)
        assertEquals(1, auth.authenticateCalls)

        coordinator.clearOnDestroy(state)
        assertTrue(auth.cancelCalls == 1)
        assertFalse(coordinator.isSystemPromptActive)

        // Synchronous inline success unlocks session and notifies lock sink.
        auth.deferOutcome = false
        auth.inlineOutcome = BiometricAuthOutcome.Succeeded
        coordinator.launchBiometricUnlock(state)
        assertEquals(1, session.markUnlockedCalls)
        assertFalse(coordinator.initialOverlayLocked)
        assertFalse(coordinator.initialOverlayHardwareUnavailable)
        assertEquals(1, sink.unlockSucceededCalls)
    }

    @Test
    fun prepareForHostStart_usesNonMutatingPeekOnFirstUiStateSync() {
        val auth = FakeBiometricAuthPort(canAuth = true)
        val secure = FakeWindowSecureFlagPort()
        val settingsLauncher = FakeSecuritySettingsLauncherPort()
        val session = FakeSandboxAuthSessionPort(unlocked = false)
        val sink = FakeBiometricLockSink()
        val coordinator = createCoordinator(auth, secure, settingsLauncher, session, sink)
        val state = initializedState(requireAuth = true, locked = false, flagSecure = true)

        coordinator.prepareForHostStart(state.isInitialized)
        coordinator.syncOnUiState(state)

        assertEquals(1, session.peekCalls)
        assertEquals(0, session.recordForegroundedCalls)
        assertEquals(listOf(true), sink.lockedUpdates)
        assertEquals(listOf(true), secure.flagUpdates)
    }

    @Test
    fun resolveContainerDisplayLabel_prefersCustomProfileNameAndLabelsMap() {
        val coordinator = createCoordinator(
            FakeBiometricAuthPort(canAuth = true),
            FakeWindowSecureFlagPort(),
            FakeSecuritySettingsLauncherPort(),
            FakeSandboxAuthSessionPort(unlocked = true),
            FakeBiometricLockSink(),
        )
        val customId = SandboxId.CustomProfile("profile.work-1")
        val state = initializedState().copy(
            sandboxLabels = mapOf(Sandbox.BLUE to "Personal"),
            customSandboxProfile = CustomSandboxProfile(
                profileId = "profile.work-1",
                displayName = "Work Vault",
                colorHex = "#1E88E5",
            ),
        )

        assertEquals("Personal", coordinator.resolveContainerDisplayLabel(state, blueId))
        assertEquals("Work Vault", coordinator.resolveContainerDisplayLabel(state, customId))
    }

    private fun initializedState(
        requireAuth: Boolean = false,
        locked: Boolean = false,
        flagSecure: Boolean = false,
    ): BrowserUiState = BrowserUiState(
        isInitialized = true,
        sandboxId = blueId,
        sandboxPolicy = SandboxPolicy(
            sandboxId = blueId,
            requireAuth = requireAuth,
            flagSecure = flagSecure,
        ),
        isSandboxLocked = locked,
    )

    private fun createCoordinator(
        auth: BiometricAuthPort,
        secure: WindowSecureFlagPort,
        launcher: SecuritySettingsLauncherPort,
        session: SandboxAuthSessionPort,
        sink: BiometricLockSink,
    ) = BrowserBiometricCoordinator(
        appName = "LiteBox",
        lockTitle = "Unlock Sandbox",
        subtitleFormatter = { label -> "Authenticate for $label" },
        biometricAuth = auth,
        windowSecureFlag = secure,
        securitySettingsLauncher = launcher,
        authSession = session,
        lockSink = sink,
    )

    private class FakeBiometricAuthPort(
        var canAuth: Boolean,
        var deferOutcome: Boolean = false,
        var inlineOutcome: BiometricAuthOutcome = BiometricAuthOutcome.Succeeded,
    ) : BiometricAuthPort {
        var authenticateCalls = 0
        var cancelCalls = 0
        private var pendingOutcome: ((BiometricAuthOutcome) -> Unit)? = null

        override fun canAuthenticate(): Boolean = canAuth

        override fun authenticate(
            title: String,
            subtitle: String,
            onOutcome: (BiometricAuthOutcome) -> Unit,
        ): () -> Unit {
            authenticateCalls++
            if (deferOutcome) {
                pendingOutcome = onOutcome
            } else {
                onOutcome(inlineOutcome)
            }
            return { cancelCalls++ }
        }

        fun emitOutcome(outcome: BiometricAuthOutcome) {
            pendingOutcome?.invoke(outcome)
            pendingOutcome = null
        }
    }

    private class FakeWindowSecureFlagPort : WindowSecureFlagPort {
        var initialApplyCount = 0
        val flagUpdates = mutableListOf<Boolean>()

        override fun applyInitialFlagSecure() {
            initialApplyCount++
        }

        override fun setFlagSecure(enabled: Boolean) {
            flagUpdates += enabled
        }
    }

    private class FakeSecuritySettingsLauncherPort : SecuritySettingsLauncherPort {
        var launches = 0
        var shouldThrow = false

        override fun launchSecuritySettings() {
            launches++
            if (shouldThrow) error("No settings activity")
        }
    }

    private class FakeSandboxAuthSessionPort(var unlocked: Boolean) : SandboxAuthSessionPort {
        var peekCalls = 0
        var recordForegroundedCalls = 0
        var markUnlockedCalls = 0
        var lastSystemPromptActive = false

        override fun isUnlocked(sandboxId: SandboxId, timeout: SandboxAuthTimeout): Boolean = unlocked

        override fun peekForegroundUnlock(
            sandboxId: SandboxId,
            requireAuth: Boolean,
            timeout: SandboxAuthTimeout,
        ): Boolean {
            peekCalls++
            return unlocked
        }

        override fun recordForegrounded(
            sandboxId: SandboxId,
            requireAuth: Boolean,
            timeout: SandboxAuthTimeout,
        ): Boolean {
            recordForegroundedCalls++
            return unlocked
        }

        override fun recordBackgrounded(
            sandboxId: SandboxId,
            timeout: SandboxAuthTimeout,
            isChangingConfigurations: Boolean,
            isSystemPromptActive: Boolean,
        ) = Unit

        override fun markUnlocked(sandboxId: SandboxId) {
            markUnlockedCalls++
            unlocked = true
        }

        override fun markLocked(sandboxId: SandboxId) {
            unlocked = false
        }

        override fun setSystemPromptActive(sandboxId: SandboxId, active: Boolean) {
            lastSystemPromptActive = active
        }
    }

    private class FakeBiometricLockSink : BiometricLockSink {
        val lockedUpdates = mutableListOf<Boolean>()
        var unlockSucceededCalls = 0
        var unavailableCalls = 0
        var availableCalls = 0

        override fun setSandboxLocked(locked: Boolean) {
            lockedUpdates += locked
        }

        override fun onBiometricUnlockSucceeded() {
            unlockSucceededCalls++
        }

        override fun onBiometricHardwareUnavailable() {
            unavailableCalls++
        }

        override fun onBiometricHardwareAvailable() {
            availableCalls++
        }
    }
}
