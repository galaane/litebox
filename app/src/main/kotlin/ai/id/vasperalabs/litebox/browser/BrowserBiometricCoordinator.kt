package ai.id.vasperalabs.litebox.browser

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import ai.id.vasperalabs.litebox.BrowserActivity.BiometricAvailabilitySync
import ai.id.vasperalabs.litebox.core.model.CustomSandboxProfile
import ai.id.vasperalabs.litebox.core.model.SandboxAuthTimeout
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.model.SandboxPolicy
import ai.id.vasperalabs.litebox.feature.browser.BrowserUiState
import ai.id.vasperalabs.litebox.routing.BiometricAuthOutcome

/** Pure abstraction over system biometric availability checks and prompt cancellation. */
internal interface BiometricAuthPort {
    fun canAuthenticate(): Boolean

    /**
     * Starts an authentication prompt and returns an idempotent cancellation callback.
     * Note [onOutcome] may be invoked either synchronously or asynchronously.
     */
    fun authenticate(
        title: String,
        subtitle: String,
        onOutcome: (BiometricAuthOutcome) -> Unit,
    ): () -> Unit
}

/** Pure abstraction over `Window` `FLAG_SECURE` manipulation. */
internal interface WindowSecureFlagPort {
    fun applyInitialFlagSecure()
    fun setFlagSecure(enabled: Boolean)
}

/** Pure abstraction over launching Android Security Settings for credential enrollment. */
internal interface SecuritySettingsLauncherPort {
    fun launchSecuritySettings()
}

/** Pure abstraction over container auth session tracking. */
internal interface SandboxAuthSessionPort {
    fun isUnlocked(sandboxId: SandboxId, timeout: SandboxAuthTimeout): Boolean
    fun peekForegroundUnlock(sandboxId: SandboxId, requireAuth: Boolean, timeout: SandboxAuthTimeout): Boolean
    fun recordForegrounded(sandboxId: SandboxId, requireAuth: Boolean, timeout: SandboxAuthTimeout): Boolean
    fun recordBackgrounded(
        sandboxId: SandboxId,
        timeout: SandboxAuthTimeout,
        isChangingConfigurations: Boolean,
        isSystemPromptActive: Boolean,
    )
    fun markUnlocked(sandboxId: SandboxId)
    fun markLocked(sandboxId: SandboxId)
    fun setSystemPromptActive(sandboxId: SandboxId, active: Boolean)
}

/** Sink forwarding lock-state and hardware availability transitions to the browser ViewModel. */
internal interface BiometricLockSink {
    fun setSandboxLocked(locked: Boolean)
    fun onBiometricUnlockSucceeded()
    fun onBiometricHardwareUnavailable()
    fun onBiometricHardwareAvailable()
}

/**
 * Coordinates biometric lock overlays, `FLAG_SECURE`, foreground/background auth transitions,
 * and aggregate 5-flag system-prompt suppression for `BrowserActivity`.
 */
internal class BrowserBiometricCoordinator(
    private val appName: String,
    private val lockTitle: String,
    private val subtitleFormatter: (containerLabel: String) -> String,
    private val biometricAuth: BiometricAuthPort,
    private val windowSecureFlag: WindowSecureFlagPort,
    private val securitySettingsLauncher: SecuritySettingsLauncherPort,
    private val authSession: SandboxAuthSessionPort,
    private val lockSink: BiometricLockSink,
) {
    var initialSandboxId: SandboxId = SandboxId.BuiltIn(ai.id.vasperalabs.litebox.core.model.Sandbox.DEFAULT)
        private set

    var initialPolicySnapshot: SandboxPolicy = SandboxPolicy(sandboxId = initialSandboxId)
        private set

    var initialCustomProfileSnapshot: CustomSandboxProfile? = null
        private set

    var initialOverlayLocked: Boolean by mutableStateOf(false)
        private set

    var initialOverlayHardwareUnavailable: Boolean by mutableStateOf(false)
        private set

    var isSystemPromptActive: Boolean = false
        private set

    private var lastFlagSecureApplied: Boolean = false
    private var hasSyncedInitialLockState: Boolean = false
    private var awaitingHostStartLockEvaluation: Boolean = false
    private var lastObservedSandboxLocked: Boolean = false
    private var securitySettingsInFlight: Boolean = false
    private var biometricPromptInFlight: Boolean = false
    private var fileChooserInFlight: Boolean = false
    private var permissionPromptInFlight: Boolean = false
    private var iconPickerInFlight: Boolean = false
    private var activeBiometricCancel: (() -> Unit)? = null

    /** Applies initial lock-shield and `FLAG_SECURE` state synchronously during `onCreate`. */
    fun initializeOnCreate(
        sandboxId: SandboxId,
        policySnapshot: SandboxPolicy,
        customProfileSnapshot: CustomSandboxProfile?,
    ) {
        initialSandboxId = sandboxId
        initialPolicySnapshot = policySnapshot
        initialCustomProfileSnapshot = customProfileSnapshot

        if (BrowserActivityPolicy.shouldApplyFlagSecure(policySnapshot.flagSecure)) {
            windowSecureFlag.applyInitialFlagSecure()
            lastFlagSecureApplied = true
        }

        val isUnlockedInSession = authSession.isUnlocked(
            sandboxId = sandboxId,
            timeout = policySnapshot.authTimeout,
        )
        initialOverlayLocked = BrowserActivityPolicy.resolveInitialLockState(
            requireAuth = policySnapshot.requireAuth,
            isUnlockedInSession = isUnlockedInSession,
        )
        initialOverlayHardwareUnavailable = initialOverlayLocked && !biometricAuth.canAuthenticate()
    }

    /** Records whether `onStart` will perform initial lock evaluation before `super.onStart`. */
    fun prepareForHostStart(isStateInitialized: Boolean) {
        if (!hasSyncedInitialLockState && isStateInitialized) {
            awaitingHostStartLockEvaluation = true
        }
    }

    /** Refreshes prompt availability and peeks foreground unlock on `onStart`. */
    fun onHostStart(state: BrowserUiState) {
        securitySettingsInFlight = false
        val sync = syncBiometricAvailabilityAndPromptState(state)
        if (state.isInitialized) {
            val unlocked = authSession.peekForegroundUnlock(
                sandboxId = state.sandboxId,
                requireAuth = state.sandboxPolicy.requireAuth,
                timeout = state.sandboxPolicy.authTimeout,
            )
            lastObservedSandboxLocked = !unlocked
            lockSink.setSandboxLocked(!unlocked)
            if (!unlocked && sync.hardwareUnavailable) {
                lockSink.onBiometricHardwareUnavailable()
            }
        }
    }

    /** Records backgrounding in `SandboxAuthSessionManager` while preserving in-flight system prompt exemptions. */
    fun onHostStop(state: BrowserUiState, isChangingConfigurations: Boolean) {
        val activeId = if (state.isInitialized) state.sandboxId else initialSandboxId
        val activeTimeout = if (state.isInitialized) {
            state.sandboxPolicy.authTimeout
        } else {
            initialPolicySnapshot.authTimeout
        }
        authSession.recordBackgrounded(
            sandboxId = activeId,
            timeout = activeTimeout,
            isChangingConfigurations = isChangingConfigurations,
            isSystemPromptActive = isSystemPromptActive,
        )
    }

    /** Synchronizes initial and subsequent UI state lock transitions and `FLAG_SECURE`. */
    fun syncOnUiState(state: BrowserUiState) {
        if (state.isInitialized && !hasSyncedInitialLockState) {
            hasSyncedInitialLockState = true
            val deferMutation = awaitingHostStartLockEvaluation
            awaitingHostStartLockEvaluation = false
            val canAuth = biometricAuth.canAuthenticate()
            val unlocked = BrowserActivityPolicy.evaluateInitialSyncUnlock(
                deferMutationToHostStart = deferMutation,
                peekUnlock = {
                    authSession.peekForegroundUnlock(
                        sandboxId = state.sandboxId,
                        requireAuth = state.sandboxPolicy.requireAuth,
                        timeout = state.sandboxPolicy.authTimeout,
                    )
                },
                recordUnlock = {
                    authSession.recordForegrounded(
                        sandboxId = state.sandboxId,
                        requireAuth = state.sandboxPolicy.requireAuth,
                        timeout = state.sandboxPolicy.authTimeout,
                    )
                },
            )
            lastObservedSandboxLocked = !unlocked
            if (state.isSandboxLocked != !unlocked) {
                lockSink.setSandboxLocked(!unlocked)
            }
            initialOverlayHardwareUnavailable = !unlocked && !canAuth
            if (canAuth && state.isBiometricHardwareUnavailable) {
                lockSink.onBiometricHardwareAvailable()
            } else if (!unlocked && !canAuth) {
                lockSink.onBiometricHardwareUnavailable()
            }
        } else if (state.isInitialized) {
            if (!lastObservedSandboxLocked && state.isSandboxLocked) {
                authSession.markLocked(state.sandboxId)
                val sync = syncBiometricAvailabilityAndPromptState(state)
                if (sync.hardwareUnavailable) {
                    lockSink.onBiometricHardwareUnavailable()
                }
            }
            lastObservedSandboxLocked = state.isSandboxLocked
        }

        val effectiveFlagSecure = if (state.isInitialized) {
            state.sandboxPolicy.flagSecure
        } else {
            initialPolicySnapshot.flagSecure
        }
        syncFlagSecure(effectiveFlagSecure)
    }

    /** Launches biometric authentication unless a prompt is already active or hardware is unavailable. */
    fun launchBiometricUnlock(state: BrowserUiState) {
        if (activeBiometricCancel != null) return
        if (!biometricAuth.canAuthenticate()) {
            initialOverlayHardwareUnavailable = true
            lockSink.onBiometricHardwareUnavailable()
            return
        }
        val activeSandboxId = if (state.isInitialized) state.sandboxId else initialSandboxId
        val containerLabel = resolveContainerDisplayLabel(state, activeSandboxId)
        biometricPromptInFlight = true
        refreshSystemPromptActive(state)

        var completedInline = false
        // Guard against synchronous re-entrant calls before authenticate() returns a cancel handle.
        activeBiometricCancel = {}
        val cancelHandle = biometricAuth.authenticate(
            title = lockTitle,
            subtitle = subtitleFormatter(containerLabel),
            onOutcome = { outcome ->
                completedInline = true
                activeBiometricCancel = null
                biometricPromptInFlight = false
                refreshSystemPromptActive(state)
                when (outcome) {
                    BiometricAuthOutcome.Succeeded -> {
                        authSession.markUnlocked(activeSandboxId)
                        initialOverlayLocked = false
                        initialOverlayHardwareUnavailable = false
                        lockSink.onBiometricUnlockSucceeded()
                    }
                    BiometricAuthOutcome.NoCredentialEnrolled -> {
                        initialOverlayHardwareUnavailable = true
                        lockSink.onBiometricHardwareUnavailable()
                    }
                    BiometricAuthOutcome.Cancelled,
                    is BiometricAuthOutcome.Failed,
                    -> Unit
                }
            },
        )
        activeBiometricCancel = if (completedInline) null else cancelHandle
    }

    /** Marks Security Settings in flight and launches system enrollment settings safely. */
    fun openSecuritySettings(state: BrowserUiState) {
        securitySettingsInFlight = true
        refreshSystemPromptActive(state)
        try {
            securitySettingsLauncher.launchSecuritySettings()
        } catch (_: Throwable) {
            securitySettingsInFlight = false
            refreshSystemPromptActive(state)
        }
    }

    /** Clears Security Settings prompt tracking on return and updates credential availability. */
    fun onSecuritySettingsResult(state: BrowserUiState): BiometricAvailabilitySync {
        securitySettingsInFlight = false
        return syncBiometricAvailabilityAndPromptState(state)
    }

    fun setFileChooserInFlight(active: Boolean, state: BrowserUiState) {
        fileChooserInFlight = active
        refreshSystemPromptActive(state)
    }

    fun setPermissionPromptInFlight(active: Boolean, state: BrowserUiState) {
        permissionPromptInFlight = active
        refreshSystemPromptActive(state)
    }

    fun setIconPickerInFlight(active: Boolean, state: BrowserUiState) {
        iconPickerInFlight = active
        refreshSystemPromptActive(state)
    }

    /** Recomputes aggregate system-prompt exemption and biometric availability against live hardware state. */
    fun syncBiometricAvailabilityAndPromptState(state: BrowserUiState): BiometricAvailabilitySync {
        val sync = BrowserActivityPolicy.resolveSecuritySettingsReturnState(
            canAuthenticateNow = biometricAuth.canAuthenticate(),
            biometricPromptInFlight = biometricPromptInFlight,
            fileChooserInFlight = fileChooserInFlight,
            permissionPromptInFlight = permissionPromptInFlight,
            iconPickerInFlight = iconPickerInFlight,
        )
        applySystemPromptActive(securitySettingsInFlight || sync.systemPromptActive, state)
        initialOverlayHardwareUnavailable = initialOverlayLocked && sync.hardwareUnavailable
        if (state.isInitialized && !sync.hardwareUnavailable && state.isBiometricHardwareUnavailable) {
            lockSink.onBiometricHardwareAvailable()
        }
        return sync
    }

    /** Returns `true` when the opaque lock shield currently gates interaction and Back navigation. */
    fun isEffectivelyLocked(state: BrowserUiState): Boolean =
        BrowserActivityPolicy.resolveEffectiveSandboxLocked(
            isInitialized = state.isInitialized,
            isSandboxLocked = state.isSandboxLocked,
            initialOverlayLocked = initialOverlayLocked,
        )

    /** Resolves effective hardware-unavailable status before and after ViewModel initialization. */
    fun isEffectivelyHardwareUnavailable(state: BrowserUiState): Boolean =
        if (state.isInitialized) state.isBiometricHardwareUnavailable else initialOverlayHardwareUnavailable

    /** Resolves human-readable container label for biometric prompts. */
    fun resolveContainerDisplayLabel(state: BrowserUiState, sandboxId: SandboxId): String = when (sandboxId) {
        is SandboxId.CustomProfile -> {
            (if (state.isInitialized) state.customSandboxProfile else initialCustomProfileSnapshot)
                ?.displayName
                ?: sandboxId.profileId.removePrefix(SandboxId.CUSTOM_PROFILE_PREFIX)
        }
        is SandboxId.BuiltIn -> {
            if (state.isInitialized) {
                state.sandboxLabels[sandboxId.sandbox]
                    ?: sandboxId.sandbox.colorName
                    ?: appName
            } else {
                sandboxId.sandbox.colorName ?: appName
            }
        }
    }

    /** Cancels active biometric prompt and clears all 5 system-prompt flags on destroy. */
    fun clearOnDestroy(state: BrowserUiState?) {
        activeBiometricCancel?.invoke()
        activeBiometricCancel = null
        securitySettingsInFlight = false
        biometricPromptInFlight = false
        fileChooserInFlight = false
        permissionPromptInFlight = false
        iconPickerInFlight = false
        if (state != null) {
            applySystemPromptActive(false, state)
        } else {
            isSystemPromptActive = false
        }
    }

    private fun syncFlagSecure(flagSecure: Boolean) {
        val shouldApply = BrowserActivityPolicy.shouldApplyFlagSecure(flagSecure)
        if (lastFlagSecureApplied == shouldApply) return
        lastFlagSecureApplied = shouldApply
        windowSecureFlag.setFlagSecure(shouldApply)
    }

    private fun refreshSystemPromptActive(state: BrowserUiState) {
        applySystemPromptActive(
            active = securitySettingsInFlight ||
                biometricPromptInFlight ||
                fileChooserInFlight ||
                permissionPromptInFlight ||
                iconPickerInFlight,
            state = state,
        )
    }

    private fun applySystemPromptActive(active: Boolean, state: BrowserUiState) {
        isSystemPromptActive = active
        val activeId = if (state.isInitialized) state.sandboxId else initialSandboxId
        authSession.setSystemPromptActive(activeId, active)
    }
}
