package com.galaane.litebox.browser

import android.content.Intent
import com.galaane.litebox.AdminActivity
import com.galaane.litebox.BrowserActivity.BiometricAvailabilitySync
import com.galaane.litebox.BrowserActivity.EphemeralWipePlan
import com.galaane.litebox.BrowserActivity.MainWebViewBindingAction
import com.galaane.litebox.BrowserActivity.UninitializedDestroyCleanupPlan
import com.galaane.litebox.BrowserActivity.UninitializedDestroyIoAction
import com.galaane.litebox.BrowserActivity.UninitializedDestroyMainAction
import com.galaane.litebox.BrowserActivity.WebViewHostTransition
import com.galaane.litebox.BuildConfig
import com.galaane.litebox.core.domain.userscripts.UserScriptDiskStore
import com.galaane.litebox.core.model.AdminDestination
import com.galaane.litebox.core.model.ColorContrast
import com.galaane.litebox.core.model.LaunchIntentExtras
import com.galaane.litebox.core.model.Sandbox
import com.galaane.litebox.core.model.SandboxId
import com.galaane.litebox.core.model.SandboxPalette
import com.galaane.litebox.core.webview.CoreWebViewConfig
import com.galaane.litebox.core.webview.EphemeralCleanupCoordinator
import com.galaane.litebox.core.webview.IncognitoDataCleaner
import com.galaane.litebox.core.webview.SslOverrideRepository
import com.galaane.litebox.core.webview.WebViewProfileRegistry
import com.galaane.litebox.core.webview.WebViewProfileStoreOps
import com.galaane.litebox.core.webview.deleteProfileIfUnused
import com.galaane.litebox.core.webview.runEphemeralStorageCleanup
import com.galaane.litebox.feature.browser.BrowserLaunchParams
import com.galaane.litebox.feature.browser.BrowserLaunchParamsParser
import com.galaane.litebox.feature.browser.BrowserUiState
import com.galaane.litebox.workers.SyncOutcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.io.IOException
import java.net.URI

/** Pure lifecycle, cleanup, lock-state, WebView-binding, and theming policy helpers for [com.galaane.litebox.BrowserActivity]. */
internal object BrowserActivityPolicy {
    val MORE_SETTINGS_DESTINATION: String = AdminDestination.MAIN_SETTINGS.wireValue
    val MINIMIZE_HOME_DESTINATION: String = AdminDestination.HOME.wireValue

    /** Pure-JVM launch specification for routing from a LiteApp window to [AdminActivity]. */
    internal data class AdminLaunchSpec(
        val targetClass: Class<AdminActivity>,
        val action: String,
        val destinationExtraKey: String,
        val destinationWireValue: String,
    )

    /** Resolves an [AdminActivity] `ACTION_MAIN` launch spec targeting [destination]. */
    fun resolveAdminLaunchSpec(destination: AdminDestination): AdminLaunchSpec = AdminLaunchSpec(
        targetClass = AdminActivity::class.java,
        action = Intent.ACTION_MAIN,
        destinationExtraKey = LaunchIntentExtras.EXTRA_DESTINATION,
        destinationWireValue = when (destination) {
            AdminDestination.HOME -> MINIMIZE_HOME_DESTINATION
            AdminDestination.MAIN_SETTINGS -> MORE_SETTINGS_DESTINATION
            else -> destination.wireValue
        },
    )

    private const val INCOGNITO_TOOLBAR_ARGB: Int = 0xFF202124.toInt()
    private const val PURE_BLACK_INK_ARGB: Int = 0xFF000000.toInt()
    private const val OPAQUE_ALPHA_MASK: Int = 0xFF000000.toInt()

    /** Returns power-of-two subsampling factor down to [reqWidth]x[reqHeight]. */
    fun computeInSampleSize(
        srcWidth: Int,
        srcHeight: Int,
        reqWidth: Int,
        reqHeight: Int,
    ): Int {
        if (srcWidth <= 0 || srcHeight <= 0 || reqWidth <= 0 || reqHeight <= 0) return 1
        var inSampleSize = 1
        if (srcHeight > reqHeight || srcWidth > reqWidth) {
            val halfHeight = srcHeight / 2
            val halfWidth = srcWidth / 2
            while (halfHeight / inSampleSize >= reqHeight && halfWidth / inSampleSize >= reqWidth) {
                inSampleSize *= 2
            }
        }
        return inSampleSize
    }

    /** Resolves Main and IO cleanup actions when `BrowserActivity.onDestroy` runs before `CoreWebView.initialize`. */
    fun resolveUninitializedDestroyCleanupAction(
        mainWebViewInitialized: Boolean,
        clearIncognitoStorage: Boolean,
        clearEphemeralStorage: Boolean,
        effectiveSandboxId: SandboxId,
        activeCustomProfileUseCount: Int = 0,
    ): UninitializedDestroyCleanupPlan {
        if (mainWebViewInitialized || (!clearIncognitoStorage && !clearEphemeralStorage)) {
            return UninitializedDestroyCleanupPlan()
        }
        if (clearIncognitoStorage) {
            return UninitializedDestroyCleanupPlan(
                mainAction = UninitializedDestroyMainAction.NONE,
                ioAction = UninitializedDestroyIoAction.SWEEP_INCOGNITO_STORAGE,
            )
        }
        return when (effectiveSandboxId) {
            is SandboxId.CustomProfile -> {
                if (activeCustomProfileUseCount > 0) {
                    UninitializedDestroyCleanupPlan()
                } else {
                    UninitializedDestroyCleanupPlan(
                        mainAction = UninitializedDestroyMainAction.DELETE_CUSTOM_PROFILE,
                        ioAction = UninitializedDestroyIoAction.RUN_EPHEMERAL_STORAGE_CLEANUP,
                    )
                }
            }
            is SandboxId.BuiltIn -> when {
                effectiveSandboxId.sandbox == Sandbox.INCOGNITO -> UninitializedDestroyCleanupPlan()
                effectiveSandboxId.sandbox == Sandbox.DEFAULT -> UninitializedDestroyCleanupPlan(
                    mainAction = UninitializedDestroyMainAction.CLEAR_DEFAULT_WEB_STORAGE_AND_COOKIES,
                    ioAction = UninitializedDestroyIoAction.RUN_EPHEMERAL_STORAGE_CLEANUP,
                )
                effectiveSandboxId.sandbox.colorName != null -> UninitializedDestroyCleanupPlan(
                    mainAction = UninitializedDestroyMainAction.NONE,
                    ioAction = UninitializedDestroyIoAction.RUN_EPHEMERAL_STORAGE_CLEANUP,
                )
                else -> UninitializedDestroyCleanupPlan()
            }
        }
    }

    /**
     * Executes Main-thread WebKit/ProfileStore cleanup followed by IO disk/SSL cleanup when
     * `BrowserActivity` destroys before `mainCoreWebView` was initialized.
     */
    fun executeUninitializedDestroyCleanup(
        mainWebViewInitialized: Boolean,
        clearIncognitoStorage: Boolean,
        clearEphemeralStorage: Boolean,
        effectiveSandboxId: SandboxId,
        storeOps: WebViewProfileStoreOps,
        dataDir: File,
        cacheDir: File,
        sslOverrides: SslOverrideRepository?,
        activeUseCountProvider: (String) -> Int = WebViewProfileRegistry::activeUseCount,
        sweepIncognitoStorageFn: (File, File) -> Unit = IncognitoDataCleaner::sweepStaleIncognitoStorageSync,
        runEphemeralCleanupFn: (suspend (SandboxId, File, File, SslOverrideRepository?) -> Unit)? = null,
        dispatchIo: ((suspend () -> Unit) -> Unit)? = null,
        isContainerStillInactive: () -> Boolean = { true },
    ): UninitializedDestroyCleanupPlan {
        if (!isContainerStillInactive()) {
            return UninitializedDestroyCleanupPlan()
        }
        val activeCustomUses = if (effectiveSandboxId is SandboxId.CustomProfile) {
            activeUseCountProvider(effectiveSandboxId.profileId)
        } else {
            0
        }
        val plan = resolveUninitializedDestroyCleanupAction(
            mainWebViewInitialized = mainWebViewInitialized,
            clearIncognitoStorage = clearIncognitoStorage,
            clearEphemeralStorage = clearEphemeralStorage,
            effectiveSandboxId = effectiveSandboxId,
            activeCustomProfileUseCount = activeCustomUses,
        )
        when (plan.mainAction) {
            UninitializedDestroyMainAction.NONE -> Unit
            UninitializedDestroyMainAction.DELETE_CUSTOM_PROFILE -> {
                val profileId = (effectiveSandboxId as? SandboxId.CustomProfile)?.profileId
                if (profileId != null && isContainerStillInactive()) {
                    deleteProfileIfUnused(profileId, storeOps)
                }
            }
            UninitializedDestroyMainAction.CLEAR_DEFAULT_WEB_STORAGE_AND_COOKIES -> {
                if (isContainerStillInactive()) {
                    storeOps.clearDefaultWebStorageAndCookies()
                }
            }
        }
        val launchOnIo: (suspend (isStillInactive: () -> Boolean) -> Unit) -> Unit = { action ->
            if (dispatchIo != null) {
                dispatchIo { action(isContainerStillInactive) }
            } else {
                EphemeralCleanupCoordinator.Default.launchCleanup(
                    routeKey = effectiveSandboxId.routeKey,
                    isContainerStillInactive = isContainerStillInactive,
                    block = action,
                )
            }
        }
        when (plan.ioAction) {
            UninitializedDestroyIoAction.NONE -> Unit
            UninitializedDestroyIoAction.SWEEP_INCOGNITO_STORAGE -> {
                launchOnIo { isStillInactive ->
                    if (!isStillInactive()) return@launchOnIo
                    sweepIncognitoStorageFn(dataDir, cacheDir)
                    if (!isStillInactive()) return@launchOnIo
                    sslOverrides?.clearForSandbox(effectiveSandboxId)
                }
            }
            UninitializedDestroyIoAction.RUN_EPHEMERAL_STORAGE_CLEANUP -> {
                launchOnIo { isStillInactive ->
                    if (!isStillInactive()) return@launchOnIo
                    if (runEphemeralCleanupFn != null) {
                        runEphemeralCleanupFn(effectiveSandboxId, dataDir, cacheDir, sslOverrides)
                    } else {
                        runEphemeralStorageCleanup(
                            shouldRun = true,
                            sandboxId = effectiveSandboxId,
                            boundProfileName = null,
                            dataDir = dataDir,
                            cacheDir = cacheDir,
                            sslOverrides = sslOverrides,
                            shouldContinue = isStillInactive,
                        )
                    }
                }
            }
        }
        return plan
    }

    /**
     * Awaits startup ephemeral SSL cleanup and storage v2 migration barriers before clearing
     * [sandboxId]'s persisted SSL overrides on an uninitialized ephemeral/incognito host path.
     */
    suspend fun clearUninitializedEphemeralSslOverridesWithBarriers(
        sandboxId: SandboxId,
        awaitStartupCleanup: suspend () -> Unit,
        migrateV2IfNeeded: suspend () -> Unit,
        clearForSandbox: suspend (SandboxId) -> Unit,
    ) {
        try {
            awaitStartupCleanup()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Best-effort startup barrier before v2 SSL clear.
        }
        try {
            migrateV2IfNeeded()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Best-effort migration before v2 SSL clear.
        }
        clearForSandbox(sandboxId)
    }

    /** Clears Incognito storage on destroy only when the last non-restarting, non-recreating Incognito host closes. */
    fun shouldClearIncognitoStorageOnDestroy(
        isIncognitoProcess: Boolean,
        remainingActiveHosts: Int,
        isRestartingWindow: Boolean,
        isChangingConfigurations: Boolean = false,
    ): Boolean = isIncognitoProcess && remainingActiveHosts <= 0 && !isRestartingWindow && !isChangingConfigurations

    /** Clears ephemeral storage on destroy when Incognito or policy-ephemeral container closes its last non-restarting, non-rotating host. */
    fun shouldClearEphemeralStorageOnDestroy(
        isIncognitoProcess: Boolean,
        isEphemeralPolicy: Boolean,
        remainingActiveHosts: Int,
        isRestartingWindow: Boolean,
        isChangingConfigurations: Boolean = false,
    ): Boolean = (isIncognitoProcess || isEphemeralPolicy) &&
        remainingActiveHosts <= 0 &&
        !isRestartingWindow &&
        !isChangingConfigurations

    /** Returns `true` when `FLAG_SECURE` must be set synchronously on the Activity window. */
    fun shouldApplyFlagSecure(flagSecure: Boolean): Boolean = flagSecure

    /** Returns `true` when the opaque lock shield must cover WebView before initial frame reveal. */
    fun resolveInitialLockState(
        requireAuth: Boolean,
        isUnlockedInSession: Boolean,
    ): Boolean = requireAuth && !isUnlockedInSession

    /**
     * Resolves post-Security-Settings foreground state: clears Security Settings prompt tracking
     * (preserving only genuinely active in-flight prompts) and updates credential availability.
     */
    fun resolveSecuritySettingsReturnState(
        canAuthenticateNow: Boolean,
        biometricPromptInFlight: Boolean = false,
        fileChooserInFlight: Boolean = false,
        permissionPromptInFlight: Boolean = false,
        iconPickerInFlight: Boolean = false,
    ): BiometricAvailabilitySync = BiometricAvailabilitySync(
        systemPromptActive = biometricPromptInFlight ||
            fileChooserInFlight ||
            permissionPromptInFlight ||
            iconPickerInFlight,
        hardwareUnavailable = !canAuthenticateNow,
    )

    /** Returns `true` only when the Activity is resumed, on `BrowserRoute.Web`, and unlocked. */
    fun shouldWebViewBeResumed(
        isActivityResumed: Boolean,
        isOnWebRoute: Boolean,
        isSandboxLocked: Boolean,
    ): Boolean = isActivityResumed && isOnWebRoute && !isSandboxLocked

    /**
     * Computes whether initialized WebViews must transition to `onHostResume()` or `onHostPause()`,
     * ensuring unlocking from `SandboxLockShieldOverlay` resumes frozen WebViews and locking in-place pauses them.
     */
    fun resolveWebViewHostTransition(
        currentlyResumed: Boolean,
        isActivityResumed: Boolean,
        isOnWebRoute: Boolean,
        isSandboxLocked: Boolean,
    ): WebViewHostTransition {
        val shouldBeResumed = shouldWebViewBeResumed(
            isActivityResumed = isActivityResumed,
            isOnWebRoute = isOnWebRoute,
            isSandboxLocked = isSandboxLocked,
        )
        return when {
            shouldBeResumed && !currentlyResumed -> WebViewHostTransition.RESUME
            !shouldBeResumed && currentlyResumed -> WebViewHostTransition.PAUSE
            else -> WebViewHostTransition.NONE
        }
    }

    /**
     * Destroys popup and main `CoreWebView` instances in strict order before any `ProfileStore`
     * deletion runs, preventing Chromium's active-WebView profile deletion failure.
     */
    fun destroyMainAndPopupWebViewsInOrder(
        popupInitialized: Boolean,
        mainInitialized: Boolean,
        destroyPopup: () -> Unit,
        destroyMain: () -> Unit,
        onAfterWebViewsDestroyed: () -> Unit = {},
    ) {
        if (popupInitialized) {
            destroyPopup()
        }
        if (mainInitialized) {
            destroyMain()
        }
        onAfterWebViewsDestroyed()
    }

    /** Resolves initial [SandboxId] synchronously from launch intent parameters and persisted Lite-App assignment, clamped to [processSandbox]. */
    fun resolveInitialSandboxId(
        isIncognitoProcess: Boolean,
        processSandbox: Sandbox,
        params: BrowserLaunchParams,
        lookupLiteAppSandbox: (String) -> String?,
    ): SandboxId {
        if (isIncognitoProcess || processSandbox == Sandbox.INCOGNITO) {
            return SandboxId.BuiltIn(Sandbox.INCOGNITO)
        }
        if (processSandbox != Sandbox.DEFAULT) {
            return SandboxId.BuiltIn(processSandbox)
        }
        val candidate = params.sandboxIdOverride
            ?: params.liteAppKey?.let(lookupLiteAppSandbox)?.let(SandboxId::parse)
        return when (candidate) {
            is SandboxId.CustomProfile -> candidate
            is SandboxId.BuiltIn -> {
                if (candidate.sandbox == Sandbox.DEFAULT) candidate else SandboxId.BuiltIn(Sandbox.DEFAULT)
            }
            null -> SandboxId.BuiltIn(Sandbox.DEFAULT)
        }
    }

    /** Returns `true` for colored built-in sandboxes and persistent `CustomProfile`s (strictly excluding `DEFAULT`, `INCOGNITO`, and ephemeral custom profiles). */
    fun shouldRecordSandboxActivity(
        sandboxId: SandboxId,
        isEphemeral: Boolean,
        isIncognitoProcess: Boolean,
    ): Boolean {
        if (isIncognitoProcess) return false
        return when (sandboxId) {
            is SandboxId.BuiltIn -> sandboxId.sandbox.colorName != null
            is SandboxId.CustomProfile -> !isEphemeral
        }
    }

    /** Dispatches best-effort last-active timestamp persistence for eligible containers. */
    fun recordSandboxActivity(
        sandboxId: SandboxId,
        isEphemeral: Boolean,
        isIncognitoProcess: Boolean,
        timestampMs: Long,
        scope: CoroutineScope,
        recordFn: suspend (SandboxId, Long) -> Unit,
    ) {
        if (!shouldRecordSandboxActivity(sandboxId, isEphemeral, isIncognitoProcess)) return
        scope.launch(Dispatchers.IO) {
            try {
                recordFn(sandboxId, timestampMs)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Best-effort activity tracking must never disrupt browser lifecycle.
            }
        }
    }

    /** Unlocks the Start (Bookmarks) drawer only when gestures, a saved Lite-App, and Web route are active. */
    fun shouldEnableStartDrawer(
        gesturesEnabled: Boolean,
        hasSavedLiteApp: Boolean,
        isOnWebRoute: Boolean,
    ): Boolean = gesturesEnabled && hasSavedLiteApp && isOnWebRoute

    /** Unlocks the End (Quick Settings) drawer only when gestures and Web route are active. */
    fun shouldEnableEndDrawer(
        gesturesEnabled: Boolean,
        isOnWebRoute: Boolean,
    ): Boolean = gesturesEnabled && isOnWebRoute

    /** Enables Pull-to-Refresh only on the Web route with setting enabled and no popup/fullscreen overlay. */
    fun shouldEnablePullToRefresh(
        pullToRefreshSetting: Boolean,
        popupVisible: Boolean,
        html5Fullscreen: Boolean,
        isOnWebRoute: Boolean,
    ): Boolean = pullToRefreshSetting && !popupVisible && !html5Fullscreen && isOnWebRoute

    /** Keeps the progress ComposeView mounted whenever HTML5 fullscreen video is inactive so exit fade-outs complete smoothly. */
    fun shouldMountProgressHost(html5Fullscreen: Boolean): Boolean = !html5Fullscreen

    /** Returns `true` when system bars should hide in immersive mode for video or Lite-App full-screen. */
    fun shouldUseImmersiveFullscreen(
        html5Fullscreen: Boolean,
        settingsFullScreen: Boolean,
    ): Boolean = html5Fullscreen || settingsFullScreen

    /** Never wipes shared Incognito WebView storage when closing only the secondary popup window. */
    fun shouldClearPopupIncognitoStorage(): Boolean = false

    /** Plans popup/main WebView vs container-level disk/SSL wipes so shared container cleanup runs once. */
    fun planActiveEphemeralSessionWipe(
        mainInitialized: Boolean,
        popupInitialized: Boolean,
    ): EphemeralWipePlan = EphemeralWipePlan(
        wipePopupWebView = popupInitialized,
        wipePopupContainerDiskAndSsl = popupInitialized && !mainInitialized,
        wipeMainWebView = mainInitialized,
        wipeMainContainerDiskAndSsl = mainInitialized,
        runUninitializedFallback = !mainInitialized && !popupInitialized,
    )

    /** Preserves normalized [activeUrl] across window restarts for non-saved-Lite-App sessions. */
    fun resolveRestartWindowUrlUpdate(
        hasSavedLiteApp: Boolean,
        liteAppKey: String?,
        activeUrl: String?,
    ): String? {
        if (hasSavedLiteApp && liteAppKey != null) return null
        return BrowserLaunchParamsParser.parseRaw(
            intentDataString = activeUrl,
            pageExtra = null,
            urlExtra = null,
            explicitKeyExtra = null,
            destinationExtra = null,
        ).initialUrl
    }

    /** Returns `true` when dark `#000000` system-bar icons provide higher WCAG contrast over [toolbarArgb]. */
    fun isLightSystemBarInk(toolbarArgb: Int): Boolean =
        ColorContrast.pickHigherContrastForeground(
            backgroundArgb = toolbarArgb,
            darkCandidateArgb = PURE_BLACK_INK_ARGB,
        ) == PURE_BLACK_INK_ARGB

    /** Resolves the effective toolbar container ARGB color matching `BrowserToolbar`. */
    fun resolveBrowserToolbarArgb(
        isIncognito: Boolean,
        hasSavedLiteApp: Boolean,
        themeColorHex: String?,
        defaultSurfaceArgb: Int,
    ): Int = when {
        isIncognito -> INCOGNITO_TOOLBAR_ARGB
        hasSavedLiteApp || !themeColorHex.isNullOrBlank() ->
            SandboxPalette.parseThemeColorOrDefault(themeColorHex)
        else -> defaultSurfaceArgb
    }

    /** Resolves the opaque `ActivityManager.TaskDescription` primary color from [toolbarArgb]. */
    fun resolveTaskPrimaryColor(toolbarArgb: Int): Int =
        toolbarArgb or OPAQUE_ALPHA_MASK

    /** Resolves whether the sandbox lock shield is currently gating interaction and Back handling. */
    fun resolveEffectiveSandboxLocked(
        isInitialized: Boolean,
        isSandboxLocked: Boolean,
        initialOverlayLocked: Boolean,
    ): Boolean = if (isInitialized) isSandboxLocked else initialOverlayLocked

    /** Blocks bundled font downloads strictly inside `:incognito` and adapts [SyncOutcome] to `Result`. */
    suspend fun downloadBundledFontsGuarded(
        isIncognito: Boolean,
        downloadAssetsFn: suspend () -> SyncOutcome,
    ): Result<Unit> {
        if (isIncognito) {
            return Result.failure(IllegalStateException("Font downloads are disabled in Incognito mode."))
        }
        return syncOutcomeToResult(downloadAssetsFn())
    }

    /** Converts a coordinator [SyncOutcome] into `Result<Unit>` for ViewModel callbacks. */
    fun syncOutcomeToResult(outcome: SyncOutcome): Result<Unit> = when (outcome) {
        SyncOutcome.Success, SyncOutcome.SkippedFresh -> Result.success(Unit)
        is SyncOutcome.Retry -> Result.failure(IOException(outcome.reason))
        is SyncOutcome.Failure -> Result.failure(IllegalStateException(outcome.reason))
    }

    /** Returns `true` only for `content://` URIs without control characters and with a non-blank authority. */
    fun isAllowedContentShareUri(rawUri: String?): Boolean {
        if (rawUri == null) return false
        if (rawUri.any { it.isISOControl() }) return false
        val trimmed = rawUri.trim()
        if (trimmed.isEmpty()) return false
        if (!trimmed.startsWith("content://")) return false
        val parsed = try {
            URI(trimmed)
        } catch (_: Throwable) {
            return false
        }
        return parsed.scheme == "content" &&
            !parsed.rawAuthority.isNullOrBlank()
    }

    /** Returns `true` only for HTTP(S) URLs whose path ends with `.user.js` (case-insensitive). */
    fun isUserScriptUrl(url: String): Boolean {
        val parsed = url.trim().toHttpUrlOrNull() ?: return false
        return parsed.encodedPath.endsWith(UserScriptDiskStore.SCRIPT_SUFFIX, ignoreCase = true)
    }

    /** Prefers [pendingRestoredUrl] over any stale `Intent` initial URL when web state restoration is allowed. */
    fun resolveLaunchParamsForCreate(
        initialLaunchParams: BrowserLaunchParams,
        canRestoreSavedWebState: Boolean,
        pendingRestoredUrl: String?,
    ): BrowserLaunchParams {
        val restored = pendingRestoredUrl?.trim()?.takeIf { it.isNotEmpty() }
        return if (canRestoreSavedWebState && restored != null) {
            initialLaunchParams.copy(initialUrl = restored)
        } else {
            initialLaunchParams
        }
    }

    /** Returns `true` when [requestedUrl] matches the URL whose WebView state was already restored. */
    fun shouldSkipLoadAfterWebStateRestore(
        restoredWebStateUrl: String?,
        requestedUrl: String,
    ): Boolean {
        val restored = restoredWebStateUrl?.trim()?.takeIf { it.isNotEmpty() } ?: return false
        return restored == requestedUrl.trim()
    }

    /** Evaluates initial lock state via non-mutating peek when host-start refresh is pending, or records foregrounding on cold start. */
    fun evaluateInitialSyncUnlock(
        deferMutationToHostStart: Boolean,
        peekUnlock: () -> Boolean,
        recordUnlock: () -> Boolean,
    ): Boolean = if (deferMutationToHostStart) peekUnlock() else recordUnlock()

    /** Returns `true` when `onResume()` ran without a preceding `onStart()` on an initialized host so `PendingUrl` should be consumed. */
    fun shouldConsumePendingUrlOnResume(
        coveredByHostStart: Boolean,
        isInitialized: Boolean,
    ): Boolean = !coveredByHostStart && isInitialized

    /** Decides whether main `CoreWebView` needs cold initialization, in-place policy update, or full container/profile rebind. */
    fun decideMainWebViewBindingAction(
        mainWebViewInitialized: Boolean,
        boundSandboxId: SandboxId?,
        boundEphemeral: Boolean,
        boundProfileName: String?,
        desiredSandboxId: SandboxId,
        desiredEphemeral: Boolean,
        desiredProfileName: String?,
    ): MainWebViewBindingAction = when {
        !mainWebViewInitialized -> MainWebViewBindingAction.INITIALIZE
        boundSandboxId != desiredSandboxId ||
            boundEphemeral != desiredEphemeral ||
            boundProfileName != desiredProfileName -> MainWebViewBindingAction.REBIND_AND_RELOAD
        else -> MainWebViewBindingAction.UPDATE_IN_PLACE
    }

    /** Builds a live [CoreWebViewConfig] snapshot from [state] for main or popup `CoreWebView` initialization. */
    fun buildCoreWebViewConfig(
        tag: String,
        state: BrowserUiState,
        isIncognitoProcess: Boolean,
        supportsPopupWindows: Boolean,
        isDebugBuild: Boolean = BuildConfig.DEBUG,
    ): CoreWebViewConfig = CoreWebViewConfig(
        tag = tag,
        incognito = isIncognitoProcess,
        primaryHostEtldPlusOne = state.primaryHostEtldPlusOne,
        supportsPopupWindows = supportsPopupWindows,
        initialSettings = state.settings.copy(dayNightMode = state.effectiveDayNightMode),
        initialPermissions = state.permissions,
        shouldFetchFaviconsAggressively = !isIncognitoProcess && state.hasSavedLiteApp,
        isDebugBuild = isDebugBuild,
        sandboxId = state.sandboxId,
        webViewProfileName = (state.sandboxId as? SandboxId.CustomProfile)?.profileId,
        isEphemeralContainer = isIncognitoProcess || state.sandboxPolicy.ephemeral,
        outboundContainmentMode = state.sandboxPolicy.outboundMode,
        isLaunchedExplicitlyByKey = state.launchedExplicitlyByKey,
        assignedLiteAppSandboxKey = if (state.hasSavedLiteApp) state.sandboxId.storageKey else null,
    )
}
