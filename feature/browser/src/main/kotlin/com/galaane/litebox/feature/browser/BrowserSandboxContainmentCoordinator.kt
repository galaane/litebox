package com.galaane.litebox.feature.browser

import com.galaane.litebox.core.database.LiteAppRepository
import com.galaane.litebox.core.database.SandboxPolicyRepository
import com.galaane.litebox.core.domain.sandbox.SandboxUiSnapshot
import com.galaane.litebox.core.domain.sandbox.SandboxUiSnapshotLoader
import com.galaane.litebox.core.model.BrowserDestination
import com.galaane.litebox.core.model.CustomSandboxProfile
import com.galaane.litebox.core.model.DomainUserAgentRuleValidator
import com.galaane.litebox.core.model.LiteApp
import com.galaane.litebox.core.model.LiteAppLaunchRequest
import com.galaane.litebox.core.model.PendingUrlAction
import com.galaane.litebox.core.model.Sandbox
import com.galaane.litebox.core.model.SandboxAuthTimeout
import com.galaane.litebox.core.model.SandboxDomainRule
import com.galaane.litebox.core.model.SandboxId
import com.galaane.litebox.core.model.SandboxPolicy
import com.galaane.litebox.core.model.SandboxPolicyValidator
import com.galaane.litebox.core.model.UserAgentRuleMatcher
import com.galaane.litebox.core.webview.ExternalIntentSanitizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Locale

internal data class ResolvedBrowserSandboxState(
    val sandboxSnapshot: SandboxUiSnapshot,
    val effectiveSandbox: Sandbox,
    val effectiveSandboxId: SandboxId,
    val customSandboxProfile: CustomSandboxProfile?,
    val sandboxPolicy: SandboxPolicy,
    val domainRuleCount: Int,
    val requiresIncognitoReroute: Boolean,
)

/**
 * Coordinates sandbox snapshot loading, process/profile containment selection, domain containment
 * prompts/persistence, ephemeral wipes, and biometric lock overlays.
 */
internal class BrowserSandboxContainmentCoordinator(
    private val scope: CoroutineScope,
    private val liteAppRepository: LiteAppRepository,
    private val sandboxPolicyRepository: SandboxPolicyRepository?,
    private val isIncognitoProcess: Boolean,
    private val processSandbox: Sandbox,
    private val effectiveTldPlusOneFn: (String) -> String?,
    private val supportsMultiProfileFn: () -> Boolean,
    private val evaluateForegroundUnlockFn: (SandboxId, Boolean, SandboxAuthTimeout) -> Boolean,
    private val ioDispatcher: CoroutineDispatcher,
    private val state: MutableStateFlow<BrowserUiState>,
    private val emitEffect: (BrowserEffect) -> Unit,
    private val showDialog: (BrowserDialogState) -> Unit,
    private val dismissActiveDialog: () -> Unit,
    private val awaitPendingPersistenceWrites: suspend () -> Unit,
    private val onLiteAppSandboxUpdated: (String?) -> Unit,
) {
    private val snapshotLoader = SandboxUiSnapshotLoader(
        liteAppRepository = liteAppRepository,
        sandboxPolicyRepository = sandboxPolicyRepository,
        ioDispatcher = ioDispatcher,
    )

    suspend fun loadSandboxState(
        liteApp: LiteApp?,
        sandboxIdOverride: SandboxId?,
    ): ResolvedBrowserSandboxState {
        val sandboxSnapshot = snapshotLoader.loadUiSnapshot(
            supportsMultiProfileProvider = supportsMultiProfileFn,
            ignoreCustomProfileErrors = false,
        )
        val candidateSandboxId = resolveEffectiveSandboxId(
            liteApp = liteApp,
            sandboxIdOverride = sandboxIdOverride,
        )
        val matchedCustomProfile = (candidateSandboxId as? SandboxId.CustomProfile)?.let { customId ->
            sandboxSnapshot.customProfilesById[customId.profileId]
        }
        val customProfileDeleted = sandboxPolicyRepository != null &&
            candidateSandboxId is SandboxId.CustomProfile &&
            matchedCustomProfile == null

        val resolvedAfterDeletion = if (customProfileDeleted) {
            SandboxId.BuiltIn(Sandbox.DEFAULT)
        } else {
            candidateSandboxId
        }
        val requiresIncognitoReroute =
            resolvedAfterDeletion is SandboxId.CustomProfile && !sandboxSnapshot.supportsMultiProfile
        val effectiveSandboxId = if (requiresIncognitoReroute) {
            SandboxId.BuiltIn(Sandbox.INCOGNITO)
        } else {
            resolvedAfterDeletion
        }
        val effectiveSandbox = (effectiveSandboxId as? SandboxId.BuiltIn)?.sandbox ?: processSandbox
        val customSandboxProfile = if (effectiveSandboxId is SandboxId.CustomProfile) {
            matchedCustomProfile
        } else {
            null
        }
        val sandboxPolicy = sandboxPolicyRepository?.getPolicy(effectiveSandboxId)
            ?: SandboxPolicyValidator.normalizePolicy(SandboxPolicy(sandboxId = effectiveSandboxId))
        val domainRuleCount = sandboxPolicyRepository
            ?.getAllDomainRules()
            ?.count { it.enabled && it.sandboxId == effectiveSandboxId }
            ?: 0

        return ResolvedBrowserSandboxState(
            sandboxSnapshot = sandboxSnapshot,
            effectiveSandbox = effectiveSandbox,
            effectiveSandboxId = effectiveSandboxId,
            customSandboxProfile = customSandboxProfile,
            sandboxPolicy = sandboxPolicy,
            domainRuleCount = domainRuleCount,
            requiresIncognitoReroute = requiresIncognitoReroute,
        )
    }

    fun resolveNextSandboxLocked(
        currentState: BrowserUiState,
        refreshedEffectiveSandboxId: SandboxId,
        refreshedPolicy: SandboxPolicy,
        consumePendingUrl: Boolean,
        evaluateForegroundLock: Boolean,
    ): Boolean {
        if (!evaluateForegroundLock) return currentState.isSandboxLocked
        if (!refreshedPolicy.requireAuth) return false
        val shouldEvaluateUnlock = consumePendingUrl ||
            !currentState.sandboxPolicy.requireAuth ||
            refreshedPolicy.authTimeout != currentState.sandboxPolicy.authTimeout
        if (!shouldEvaluateUnlock) return currentState.isSandboxLocked
        val unlocked = evaluateForegroundUnlockFn(
            refreshedEffectiveSandboxId,
            true,
            refreshedPolicy.authTimeout,
        )
        return !unlocked
    }

    fun onBiometricUnlockSucceeded() {
        state.update { it.copy(isSandboxLocked = false, isBiometricHardwareUnavailable = false) }
    }

    fun onBiometricHardwareUnavailable() {
        state.update { it.copy(isBiometricHardwareUnavailable = true) }
        emitEffect(BrowserEffect.ShowToastMessageRes(BrowserToastKey.BIOMETRIC_LOCK_REQUIRED))
    }

    fun onBiometricHardwareAvailable() {
        state.update { it.copy(isBiometricHardwareUnavailable = false) }
    }

    fun setSandboxLocked(locked: Boolean) {
        state.update {
            it.copy(
                isSandboxLocked = locked,
                isUrlBarEditing = if (locked) false else it.isUrlBarEditing,
            )
        }
    }

    fun handleOpenSandboxPicker() {
        val current = state.value
        if (!current.canSwitchSandbox) return
        emitEffect(BrowserEffect.CloseDrawers)
        showDialog(
            BrowserDialogState.SandboxPicker(
                currentSandbox = current.sandbox,
                customLabels = current.sandboxLabels,
                disabledSandboxes = current.disabledSandboxes,
                currentSandboxId = current.sandboxId,
                customProfiles = current.customProfiles,
                supportsMultiProfile = current.supportsMultiProfile,
            ),
        )
    }

    fun handleSelectSandboxId(targetSandboxId: SandboxId) {
        dismissActiveDialog()
        val current = state.value
        val key = current.liteAppKey
        if (!current.canSwitchSandbox || key == null) return
        if (targetSandboxId == current.sandboxId) return
        if (targetSandboxId is SandboxId.CustomProfile && !supportsMultiProfileFn()) {
            emitEffect(BrowserEffect.ShowToastMessageRes(BrowserToastKey.MULTI_PROFILE_UNSUPPORTED_INCOGNITO))
            return
        }

        val activeUrl = resolveActiveNavigableUrl(current)
        emitEffect(BrowserEffect.CloseDrawers)

        scope.launch {
            awaitPendingPersistenceWrites()
            relaunchLiteAppInSandbox(
                liteAppKey = key,
                targetSandboxId = targetSandboxId,
                activeUrl = activeUrl,
            )
        }
    }

    fun handleOpenBlockedUrlInIncognito() {
        val current = state.value
        val candidateUrl = current.activeBlockedUrl?.trim().orEmpty()
        if (!ExternalIntentSanitizer.isAllowedHttpRedirectFallback(candidateUrl)) {
            emitEffect(BrowserEffect.ShowToastMessageRes(BrowserToastKey.INVALID_URL))
            return
        }
        emitEffect(BrowserEffect.RelaunchUrlInIncognito(candidateUrl))
    }

    fun handleOpenSandboxPolicySettings() {
        emitEffect(BrowserEffect.CloseDrawers)
        emitEffect(BrowserEffect.OpenAdminSandboxPolicy(state.value.sandboxId.routeKey))
    }

    fun handleRequestContainCurrentSite() {
        val current = state.value
        val host = UserAgentRuleMatcher.extractNormalizedHttpHost(current.displayedUrl) ?: run {
            emitEffect(BrowserEffect.ShowToastMessageRes(BrowserToastKey.INVALID_URL))
            return
        }
        val etld = effectiveTldPlusOneFn(host)
            ?.trim()
            ?.lowercase(Locale.ROOT)
            ?.takeIf { it.isNotEmpty() }
            ?: host
        val wildcardPattern = DomainUserAgentRuleValidator
            .normalizeAndValidateHostPattern("*.$etld")
            .getOrNull()
        val canContainTogether = canContainActiveLiteAppTogether(current, host)
        emitEffect(BrowserEffect.CloseDrawers)
        showDialog(
            BrowserDialogState.ContainSitePrompt(
                hostPattern = host,
                currentSandboxId = current.sandboxId,
                canContainLiteAppTogether = canContainTogether,
                customLabels = current.sandboxLabels,
                disabledSandboxes = current.disabledSandboxes,
                customProfiles = current.customProfiles,
                supportsMultiProfile = current.supportsMultiProfile,
                wildcardPattern = wildcardPattern,
            ),
        )
    }

    fun handleConfirmContainCurrentSite(
        hostPattern: String,
        targetSandboxId: SandboxId,
    ) {
        val normalizedHost = DomainUserAgentRuleValidator
            .normalizeAndValidateHostPattern(hostPattern)
            .getOrNull()
        if (normalizedHost == null || !SandboxPolicyValidator.isAllowedDomainRuleTarget(targetSandboxId)) {
            emitEffect(BrowserEffect.ShowToastMessageRes(BrowserToastKey.INVALID_URL))
            return
        }
        dismissActiveDialog()
        emitEffect(BrowserEffect.CloseDrawers)

        val current = state.value
        val key = current.liteAppKey
        val canContainTogether = canContainActiveLiteAppTogether(current, normalizedHost)
        val activeUrl = resolveActiveNavigableUrl(current)

        scope.launch {
            awaitPendingPersistenceWrites()
            val repo = sandboxPolicyRepository
            if (repo != null) {
                try {
                    withContext(ioDispatcher) {
                        repo.upsertDomainRule(
                            SandboxDomainRule(
                                hostPattern = normalizedHost,
                                sandboxId = targetSandboxId,
                                enabled = true,
                            ),
                        )
                    }
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    emitEffect(BrowserEffect.ShowToastMessageRes(BrowserToastKey.INVALID_URL))
                    return@launch
                }
                val updatedCount = withContext(ioDispatcher) {
                    repo.getAllDomainRules().count { it.enabled && it.sandboxId == current.sandboxId }
                }
                state.update { it.copy(domainRuleCount = updatedCount) }
            }

            emitEffect(BrowserEffect.ShowToastMessageRes(BrowserToastKey.SITE_CONTAINED, normalizedHost))

            if (canContainTogether) {
                val liteAppKey = key ?: return@launch
                if (targetSandboxId != current.sandboxId) {
                    relaunchLiteAppInSandbox(
                        liteAppKey = liteAppKey,
                        targetSandboxId = targetSandboxId,
                        activeUrl = activeUrl,
                    )
                } else {
                    withContext(ioDispatcher) {
                        persistLiteAppSandboxId(liteAppKey, targetSandboxId)
                    }
                }
            }
        }
    }

    fun handleWipeEphemeralSessionNow() {
        val current = state.value
        if (!current.sandboxPolicy.ephemeral && !current.isIncognito) return
        emitEffect(BrowserEffect.CloseDrawers)
        emitEffect(BrowserEffect.WipeActiveEphemeralSession)
        emitEffect(BrowserEffect.ShowToastMessageRes(BrowserToastKey.SESSION_WIPED))
    }

    fun handleLockSandboxNow() {
        val current = state.value
        if (!current.sandboxPolicy.requireAuth) return
        emitEffect(BrowserEffect.CloseDrawers)
        state.update { it.copy(isSandboxLocked = true) }
    }

    fun handleRequestUnlockSandbox() {
        val current = state.value
        if (current.isBiometricHardwareUnavailable) {
            emitEffect(BrowserEffect.ShowToastMessageRes(BrowserToastKey.BIOMETRIC_LOCK_REQUIRED))
            return
        }
        emitEffect(BrowserEffect.TriggerBiometricUnlock)
    }

    private suspend fun relaunchLiteAppInSandbox(
        liteAppKey: String,
        targetSandboxId: SandboxId,
        activeUrl: String?,
    ) {
        withContext(ioDispatcher) {
            persistLiteAppSandboxId(liteAppKey, targetSandboxId)
            liteAppRepository.putPendingUrl(
                PendingUrlAction(
                    liteAppKey = liteAppKey,
                    url = activeUrl,
                    navigateToSettings = false,
                ),
            )
        }
        onLiteAppSandboxUpdated(targetSandboxId.storageKey.ifEmpty { null })
        emitEffect(
            BrowserEffect.RelaunchInSandbox(
                LiteAppLaunchRequest(
                    liteAppKey = liteAppKey,
                    url = activeUrl,
                    destination = BrowserDestination.WEB,
                    forceIncognito = false,
                    sandboxIdOverride = (targetSandboxId as? SandboxId.CustomProfile)?.profileId,
                ),
            ),
        )
        emitEffect(BrowserEffect.FinishTask)
    }

    private suspend fun persistLiteAppSandboxId(
        liteAppKey: String,
        targetSandboxId: SandboxId,
    ) {
        when (targetSandboxId) {
            is SandboxId.BuiltIn -> liteAppRepository.updateSandbox(liteAppKey, targetSandboxId.sandbox)
            is SandboxId.CustomProfile -> {
                val latest = liteAppRepository.getByKey(liteAppKey) ?: return
                liteAppRepository.upsertLiteApp(latest.copy(sandbox = targetSandboxId.storageKey))
            }
        }
    }

    private fun resolveActiveNavigableUrl(state: BrowserUiState): String? =
        BrowserLaunchParamsParser.normalizeNavigableOrBlankUrl(state.main.url)
            ?: BrowserLaunchParamsParser.normalizeNavigableOrBlankUrl(state.startUrl.orEmpty())

    private fun canContainActiveLiteAppTogether(
        state: BrowserUiState,
        hostOrPattern: String,
    ): Boolean {
        if (state.isIncognito || !state.hasSavedLiteApp || state.liteAppKey == null) return false
        val primaryEtld = state.primaryHostEtldPlusOne?.trim()?.lowercase(Locale.ROOT)?.takeIf { it.isNotEmpty() }
            ?: return false
        val cleanHost = hostOrPattern.trim().removePrefix("*.").lowercase(Locale.ROOT)
        if (cleanHost.isEmpty()) return false
        val candidateEtld = effectiveTldPlusOneFn(cleanHost)
            ?.trim()
            ?.lowercase(Locale.ROOT)
            ?.takeIf { it.isNotEmpty() }
            ?: cleanHost
        return candidateEtld == primaryEtld
    }

    private fun resolveEffectiveSandboxId(
        liteApp: LiteApp?,
        sandboxIdOverride: SandboxId?,
    ): SandboxId {
        if (isIncognitoProcess || processSandbox == Sandbox.INCOGNITO) {
            return SandboxId.BuiltIn(Sandbox.INCOGNITO)
        }
        val candidate = sandboxIdOverride ?: liteApp?.sandbox?.let { SandboxId.parse(it) }
        return if (processSandbox == Sandbox.DEFAULT) {
            when (candidate) {
                is SandboxId.CustomProfile -> candidate
                is SandboxId.BuiltIn -> {
                    if (candidate.sandbox == Sandbox.DEFAULT) candidate else SandboxId.BuiltIn(Sandbox.DEFAULT)
                }
                null -> SandboxId.BuiltIn(Sandbox.DEFAULT)
            }
        } else {
            SandboxId.BuiltIn(processSandbox)
        }
    }
}
