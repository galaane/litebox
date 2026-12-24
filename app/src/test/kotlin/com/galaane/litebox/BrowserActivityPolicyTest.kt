package com.galaane.litebox

import android.content.Intent
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import com.galaane.litebox.core.database.LiteAppRepository
import com.galaane.litebox.core.database.SandboxPolicyRepository
import com.galaane.litebox.core.model.AdminDestination
import com.galaane.litebox.core.model.BrowserDestination
import com.galaane.litebox.core.model.CoreWebViewSettings
import com.galaane.litebox.core.model.DayNightMode
import com.galaane.litebox.core.model.LaunchIntentExtras
import com.galaane.litebox.core.model.OutboundContainmentMode
import com.galaane.litebox.core.model.PermissionState
import com.galaane.litebox.core.model.Permissions
import com.galaane.litebox.core.model.ProxyScheme
import com.galaane.litebox.core.model.Sandbox
import com.galaane.litebox.core.model.SandboxAuthTimeout
import com.galaane.litebox.core.model.SandboxId
import com.galaane.litebox.core.model.SandboxPalette
import com.galaane.litebox.core.model.SandboxPolicy
import com.galaane.litebox.core.model.SandboxProxyConfig
import com.galaane.litebox.core.prefs.PrefsRepository
import com.galaane.litebox.core.webview.CoreWebView
import com.galaane.litebox.core.webview.IncognitoDataCleaner
import com.galaane.litebox.core.webview.SslOverrideRepository
import com.galaane.litebox.core.webview.WebViewProfileStoreOps
import com.galaane.litebox.core.domain.userscripts.UserScriptDiskStore
import com.galaane.litebox.feature.admin.AdminRoute
import com.galaane.litebox.feature.browser.BrowserLaunchParams
import com.galaane.litebox.feature.browser.BrowserToastKey
import com.galaane.litebox.feature.browser.BrowserUiState
import com.galaane.litebox.feature.browser.BrowserViewModel
import com.galaane.litebox.feature.browser.R as BrowserR
import com.galaane.litebox.feature.browser.settings.SettingsToastKey
import com.galaane.litebox.routing.SandboxAuthSessionManager
import com.galaane.litebox.workers.SyncOutcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import uniffi.litebox_core.parseUserscript
import uniffi.litebox_core.sanitizeFilename
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

class BrowserActivityPolicyTest {
    @get:Rule
    val tempFolder = TemporaryFolder()
    @Test
    fun drawerLockAndPullToRefreshPolicies_enforceGesturesSavedStatePopupAndRoute() {
        val booleans = listOf(false, true)

        for (gesturesEnabled in booleans) {
            for (hasSavedLiteApp in booleans) {
                for (isOnWebRoute in booleans) {
                    val expectedStart = gesturesEnabled && hasSavedLiteApp && isOnWebRoute
                    assertEquals(
                        "Start drawer mismatch for gestures=$gesturesEnabled, saved=$hasSavedLiteApp, web=$isOnWebRoute",
                        expectedStart,
                        BrowserActivity.shouldEnableStartDrawer(
                            gesturesEnabled = gesturesEnabled,
                            hasSavedLiteApp = hasSavedLiteApp,
                            isOnWebRoute = isOnWebRoute,
                        ),
                    )
                }
            }
        }

        assertFalse(BrowserActivity.shouldEnableStartDrawer(gesturesEnabled = true, hasSavedLiteApp = false, isOnWebRoute = true))
        assertFalse(BrowserActivity.shouldEnableStartDrawer(gesturesEnabled = false, hasSavedLiteApp = true, isOnWebRoute = true))
        assertFalse(BrowserActivity.shouldEnableStartDrawer(gesturesEnabled = true, hasSavedLiteApp = true, isOnWebRoute = false))
        assertTrue(BrowserActivity.shouldEnableStartDrawer(gesturesEnabled = true, hasSavedLiteApp = true, isOnWebRoute = true))

        for (gesturesEnabled in booleans) {
            for (isOnWebRoute in booleans) {
                val expectedEnd = gesturesEnabled && isOnWebRoute
                assertEquals(
                    "End drawer mismatch for gestures=$gesturesEnabled, web=$isOnWebRoute",
                    expectedEnd,
                    BrowserActivity.shouldEnableEndDrawer(
                        gesturesEnabled = gesturesEnabled,
                        isOnWebRoute = isOnWebRoute,
                    ),
                )
            }
        }

        for (pullToRefresh in booleans) {
            for (popupVisible in booleans) {
                for (html5Fullscreen in booleans) {
                    for (isOnWebRoute in booleans) {
                        val expectedPtr = pullToRefresh && !popupVisible && !html5Fullscreen && isOnWebRoute
                        assertEquals(
                            "PTR mismatch for ptr=$pullToRefresh, popup=$popupVisible, fs=$html5Fullscreen, web=$isOnWebRoute",
                            expectedPtr,
                            BrowserActivity.shouldEnablePullToRefresh(
                                pullToRefreshSetting = pullToRefresh,
                                popupVisible = popupVisible,
                                html5Fullscreen = html5Fullscreen,
                                isOnWebRoute = isOnWebRoute,
                            ),
                        )
                    }
                }
            }
        }
    }

    @Test
    fun immersiveAndSystemBarContrastPolicies_resolveFullscreenAndStatusBarIcons() {
        assertFalse(BrowserActivity.shouldUseImmersiveFullscreen(html5Fullscreen = false, settingsFullScreen = false))
        assertTrue(BrowserActivity.shouldUseImmersiveFullscreen(html5Fullscreen = true, settingsFullScreen = false))
        assertTrue(BrowserActivity.shouldUseImmersiveFullscreen(html5Fullscreen = false, settingsFullScreen = true))
        assertTrue(BrowserActivity.shouldUseImmersiveFullscreen(html5Fullscreen = true, settingsFullScreen = true))

        val yellowToolbarArgb = requireNotNull(SandboxPalette.colorArgb(Sandbox.YELLOW))
        val purpleToolbarArgb = requireNotNull(SandboxPalette.colorArgb(Sandbox.PURPLE))
        assertTrue(BrowserActivity.isLightSystemBarInk(yellowToolbarArgb))
        assertFalse(BrowserActivity.isLightSystemBarInk(purpleToolbarArgb))
        assertFalse(BrowserActivity.isLightSystemBarInk(0xFF202124.toInt()))
        assertTrue(BrowserActivity.isLightSystemBarInk(0xFFFFFFFF.toInt()))

        assertEquals(
            0xFF202124.toInt(),
            BrowserActivity.resolveBrowserToolbarArgb(
                isIncognito = true,
                hasSavedLiteApp = true,
                themeColorHex = "#FFEB3B",
                defaultSurfaceArgb = 0xFF112233.toInt(),
            ),
        )
        assertEquals(
            0xFF112233.toInt(),
            BrowserActivity.resolveBrowserToolbarArgb(
                isIncognito = false,
                hasSavedLiteApp = false,
                themeColorHex = null,
                defaultSurfaceArgb = 0xFF112233.toInt(),
            ),
        )
        assertEquals(
            SandboxPalette.parseThemeColorOrDefault("#FFEB3B"),
            BrowserActivity.resolveBrowserToolbarArgb(
                isIncognito = false,
                hasSavedLiteApp = true,
                themeColorHex = "#FFEB3B",
                defaultSurfaceArgb = 0xFF112233.toInt(),
            ),
        )

        assertFalse(BrowserActivity.shouldClearPopupIncognitoStorage())
    }

    @Test
    fun shouldMountProgressHost_tracksOnlyHtml5Fullscreen() {
        assertTrue(BrowserActivity.shouldMountProgressHost(html5Fullscreen = false))
        assertFalse(BrowserActivity.shouldMountProgressHost(html5Fullscreen = true))
    }

    @Test
    fun toastMappingAndIncognitoGuards_coverAllKeysAndBlockUnsafeOperations() = runTest {
        for (key in BrowserToastKey.entries) {
            val withArg = BrowserActivity.toastStringRes(key = key, hasFormatArg = true)
            val withoutArg = BrowserActivity.toastStringRes(key = key, hasFormatArg = false)
            assertNotEquals(0, withArg)
            assertNotEquals(0, withoutArg)
        }
        assertEquals(
            BrowserR.string.toast_userscript_installed,
            BrowserActivity.toastStringRes(BrowserToastKey.USERSCRIPT_INSTALLED, hasFormatArg = true),
        )
        assertEquals(
            BrowserR.string.toast_userscript_installed_generic,
            BrowserActivity.toastStringRes(BrowserToastKey.USERSCRIPT_INSTALLED, hasFormatArg = false),
        )
        assertEquals(
            BrowserR.string.toast_multi_profile_unsupported_incognito,
            BrowserActivity.toastStringRes(BrowserToastKey.MULTI_PROFILE_UNSUPPORTED_INCOGNITO, hasFormatArg = false),
        )
        assertEquals(
            BrowserR.string.toast_site_contained_host,
            BrowserActivity.toastStringRes(BrowserToastKey.SITE_CONTAINED, hasFormatArg = true),
        )
        assertEquals(
            BrowserR.string.toast_site_contained,
            BrowserActivity.toastStringRes(BrowserToastKey.SITE_CONTAINED, hasFormatArg = false),
        )
        assertEquals(
            BrowserR.string.toast_session_wiped,
            BrowserActivity.toastStringRes(BrowserToastKey.SESSION_WIPED, hasFormatArg = false),
        )
        assertEquals(
            BrowserR.string.toast_biometric_lock_required,
            BrowserActivity.toastStringRes(BrowserToastKey.BIOMETRIC_LOCK_REQUIRED, hasFormatArg = false),
        )
        assertEquals(
            BrowserR.string.toast_operation_failed,
            BrowserActivity.toastStringRes(BrowserToastKey.OPERATION_FAILED, hasFormatArg = false),
        )

        var invoked = false
        val incognitoFontResult = BrowserActivity.downloadBundledFontsGuarded(isIncognito = true) {
            invoked = true
            SyncOutcome.Success
        }
        assertTrue(incognitoFontResult.isFailure)
        assertFalse(invoked)

        val normalSuccess = BrowserActivity.downloadBundledFontsGuarded(isIncognito = false) {
            invoked = true
            SyncOutcome.Success
        }
        assertTrue(normalSuccess.isSuccess)
        assertTrue(invoked)

        val normalSkippedFresh = BrowserActivity.downloadBundledFontsGuarded(isIncognito = false) {
            SyncOutcome.SkippedFresh
        }
        assertTrue(normalSkippedFresh.isSuccess)

        val normalRetry = BrowserActivity.downloadBundledFontsGuarded(isIncognito = false) {
            SyncOutcome.Retry("offline")
        }
        assertTrue(normalRetry.isFailure)

        val normalFailure = BrowserActivity.downloadBundledFontsGuarded(isIncognito = false) {
            SyncOutcome.Failure("invalid manifest")
        }
        assertTrue(normalFailure.isFailure)

        assertTrue(BrowserActivity.isUserScriptUrl("https://greasyfork.org/scripts/123/demo.user.js?v=2#top"))
        assertTrue(BrowserActivity.isUserScriptUrl("http://127.0.0.1:8080/helper.USER.JS"))
        assertFalse(BrowserActivity.isUserScriptUrl("https://example.com/bundle.js"))
        assertFalse(BrowserActivity.isUserScriptUrl("javascript:alert('demo.user.js')"))
        assertFalse(BrowserActivity.isUserScriptUrl("file:///sdcard/demo.user.js"))
    }

    @Test
    fun settingsToastStringRes_coversAllKeysAndFormatsArg() {
        for (key in SettingsToastKey.entries) {
            val withArg = BrowserActivity.settingsToastStringRes(key = key, hasFormatArg = true)
            val withoutArg = BrowserActivity.settingsToastStringRes(key = key, hasFormatArg = false)
            assertNotEquals(0, withArg)
            assertNotEquals(0, withoutArg)
        }
        assertEquals(
            BrowserR.string.settings_toast_tag_added_named,
            BrowserActivity.settingsToastStringRes(SettingsToastKey.TAG_ADDED, hasFormatArg = true),
        )
        assertEquals(
            BrowserR.string.settings_toast_tag_added,
            BrowserActivity.settingsToastStringRes(SettingsToastKey.TAG_ADDED, hasFormatArg = false),
        )
        assertEquals(
            BrowserR.string.settings_toast_hex_copied_value,
            BrowserActivity.settingsToastStringRes(SettingsToastKey.HEX_COPIED, hasFormatArg = true),
        )
        assertEquals(
            BrowserR.string.settings_toast_hex_copied,
            BrowserActivity.settingsToastStringRes(SettingsToastKey.HEX_COPIED, hasFormatArg = false),
        )
        assertEquals(
            BrowserR.string.toast_operation_failed,
            BrowserActivity.settingsToastStringRes(SettingsToastKey.OPERATION_FAILED, hasFormatArg = false),
        )
        assertEquals(
            BrowserR.string.toast_operation_failed,
            BrowserActivity.settingsToastStringRes(SettingsToastKey.OPERATION_FAILED, hasFormatArg = true),
        )
    }

    @Test
    fun syncOutcomeToResult_mapsSuccessAndErrorsCleanly() {
        assertTrue(BrowserActivity.syncOutcomeToResult(SyncOutcome.Success).isSuccess)
        assertTrue(BrowserActivity.syncOutcomeToResult(SyncOutcome.SkippedFresh).isSuccess)

        val retryResult = BrowserActivity.syncOutcomeToResult(SyncOutcome.Retry("offline"))
        assertTrue(retryResult.isFailure)
        assertEquals("offline", retryResult.exceptionOrNull()?.message)

        val failureResult = BrowserActivity.syncOutcomeToResult(SyncOutcome.Failure("invalid catalog"))
        assertTrue(failureResult.isFailure)
        assertEquals("invalid catalog", failureResult.exceptionOrNull()?.message)
    }

    @Test
    fun taskPrimaryColor_resolvesConsistentlyViaResolveBrowserToolbarArgb() {
        val defaultSurface = 0x11223344

        val incognitoToolbar = BrowserActivity.resolveBrowserToolbarArgb(
            isIncognito = true,
            hasSavedLiteApp = true,
            themeColorHex = "#FFEB3B",
            defaultSurfaceArgb = defaultSurface,
        )
        assertEquals(
            0xFF202124.toInt(),
            BrowserActivity.resolveTaskPrimaryColor(incognitoToolbar),
        )

        val customHexToolbar = BrowserActivity.resolveBrowserToolbarArgb(
            isIncognito = false,
            hasSavedLiteApp = true,
            themeColorHex = "#EB5757",
            defaultSurfaceArgb = defaultSurface,
        )
        assertEquals(
            0xFFEB5757.toInt(),
            BrowserActivity.resolveTaskPrimaryColor(customHexToolbar),
        )

        val defaultToolbar = BrowserActivity.resolveBrowserToolbarArgb(
            isIncognito = false,
            hasSavedLiteApp = false,
            themeColorHex = null,
            defaultSurfaceArgb = defaultSurface,
        )
        assertEquals(
            0xFF223344.toInt(),
            BrowserActivity.resolveTaskPrimaryColor(defaultToolbar),
        )
    }

    @Test
    fun moreSettingsIntentExtra_targetsMainSettingsDestination() {
        assertEquals(AdminDestination.MAIN_SETTINGS.wireValue, BrowserActivity.MORE_SETTINGS_DESTINATION)
    }

    @Test
    fun minimizeToHomeLaunchSpec_targetsAdminActivityHomeWithActionMainAndRoundTripsToHomeRoute() {
        assertEquals("home", BrowserActivity.MINIMIZE_HOME_DESTINATION)

        val homeSpec = BrowserActivity.resolveAdminLaunchSpec(AdminDestination.HOME)
        assertEquals(AdminActivity::class.java, homeSpec.targetClass)
        assertEquals(Intent.ACTION_MAIN, homeSpec.action)
        assertEquals(LaunchIntentExtras.EXTRA_DESTINATION, homeSpec.destinationExtraKey)
        assertEquals("home", homeSpec.destinationWireValue)
        assertEquals(
            AdminRoute.Home,
            AdminActivity.resolveAdminRouteFromExtras(
                destinationExtra = homeSpec.destinationWireValue,
                sandboxIdExtra = null,
            ),
        )
        assertFalse(
            AdminActivity.isExternalScriptViewIntent(
                action = homeSpec.action,
                dataUriString = null,
            ),
        )

        val settingsSpec = BrowserActivity.resolveAdminLaunchSpec(AdminDestination.MAIN_SETTINGS)
        assertEquals(AdminActivity::class.java, settingsSpec.targetClass)
        assertEquals(Intent.ACTION_MAIN, settingsSpec.action)
        assertEquals(LaunchIntentExtras.EXTRA_DESTINATION, settingsSpec.destinationExtraKey)
        assertEquals("main_settings", settingsSpec.destinationWireValue)
        assertEquals(
            AdminRoute.MainSettings,
            AdminActivity.resolveAdminRouteFromExtras(
                destinationExtra = settingsSpec.destinationWireValue,
                sandboxIdExtra = null,
            ),
        )
    }

    @Test
    fun isAllowedContentShareUri_acceptsValidContentUrisAndRejectsUnsafeSchemesOrControlChars() {
        assertTrue(
            BrowserActivity.isAllowedContentShareUri(
                "content://com.galaane.litebox.provider/incognito_downloads/doc.pdf",
            ),
        )
        assertFalse(BrowserActivity.isAllowedContentShareUri(null))
        assertFalse(BrowserActivity.isAllowedContentShareUri(""))
        assertFalse(BrowserActivity.isAllowedContentShareUri("   "))
        assertFalse(BrowserActivity.isAllowedContentShareUri("file:///sdcard/doc.pdf"))
        assertFalse(BrowserActivity.isAllowedContentShareUri("https://example.com/doc.pdf"))
        assertFalse(BrowserActivity.isAllowedContentShareUri("javascript:alert(1)"))
        assertFalse(
            BrowserActivity.isAllowedContentShareUri(
                "content://com.galaane.litebox.provider/incognito_downloads/doc\n.pdf",
            ),
        )
        assertFalse(
            BrowserActivity.isAllowedContentShareUri(
                "content://com.galaane.litebox.provider/incognito_downloads/doc\u0000.pdf",
            ),
        )
        assertFalse(BrowserActivity.isAllowedContentShareUri("content://"))
        assertFalse(
            BrowserActivity.isAllowedContentShareUri(
                "CONTENT://com.galaane.litebox.provider/incognito_downloads/doc.pdf",
            ),
        )
        assertFalse(
            BrowserActivity.isAllowedContentShareUri(
                "Content://com.galaane.litebox.provider/incognito_downloads/doc.pdf",
            ),
        )
    }

    @Test
    fun shouldClearIncognitoStorageOnDestroy_requiresIncognitoLastHostAndNotRestarting() {
        assertTrue(
            BrowserActivity.shouldClearIncognitoStorageOnDestroy(
                isIncognitoProcess = true,
                remainingActiveHosts = 0,
                isRestartingWindow = false,
            ),
        )
        assertTrue(
            BrowserActivity.shouldClearIncognitoStorageOnDestroy(
                isIncognitoProcess = true,
                remainingActiveHosts = -1,
                isRestartingWindow = false,
            ),
        )
        assertFalse(
            BrowserActivity.shouldClearIncognitoStorageOnDestroy(
                isIncognitoProcess = true,
                remainingActiveHosts = 1,
                isRestartingWindow = false,
            ),
        )
        assertFalse(
            BrowserActivity.shouldClearIncognitoStorageOnDestroy(
                isIncognitoProcess = true,
                remainingActiveHosts = 0,
                isRestartingWindow = true,
            ),
        )
        assertFalse(
            BrowserActivity.shouldClearIncognitoStorageOnDestroy(
                isIncognitoProcess = true,
                remainingActiveHosts = 1,
                isRestartingWindow = true,
            ),
        )
        assertFalse(
            BrowserActivity.shouldClearIncognitoStorageOnDestroy(
                isIncognitoProcess = false,
                remainingActiveHosts = 0,
                isRestartingWindow = false,
            ),
        )
        assertFalse(
            BrowserActivity.shouldClearIncognitoStorageOnDestroy(
                isIncognitoProcess = false,
                remainingActiveHosts = 1,
                isRestartingWindow = false,
            ),
        )
        assertFalse(
            BrowserActivity.shouldClearIncognitoStorageOnDestroy(
                isIncognitoProcess = false,
                remainingActiveHosts = 0,
                isRestartingWindow = true,
            ),
        )
        assertFalse(
            BrowserActivity.shouldClearIncognitoStorageOnDestroy(
                isIncognitoProcess = true,
                remainingActiveHosts = 0,
                isRestartingWindow = false,
                isChangingConfigurations = true,
            ),
        )
        assertTrue(
            BrowserActivity.shouldClearIncognitoStorageOnDestroy(
                isIncognitoProcess = true,
                remainingActiveHosts = 0,
                isRestartingWindow = false,
                isChangingConfigurations = false,
            ),
        )
    }

    @Test
    fun shouldClearEphemeralStorageOnDestroy_handlesColoredEphemeralAndCustomProfileSiblingHostsAndRotation() {
        assertTrue(
            BrowserActivity.shouldClearEphemeralStorageOnDestroy(
                isIncognitoProcess = false,
                isEphemeralPolicy = true,
                remainingActiveHosts = 0,
                isRestartingWindow = false,
                isChangingConfigurations = false,
            ),
        )
        assertTrue(
            BrowserActivity.shouldClearEphemeralStorageOnDestroy(
                isIncognitoProcess = true,
                isEphemeralPolicy = false,
                remainingActiveHosts = 0,
                isRestartingWindow = false,
                isChangingConfigurations = false,
            ),
        )
        assertFalse(
            BrowserActivity.shouldClearEphemeralStorageOnDestroy(
                isIncognitoProcess = false,
                isEphemeralPolicy = true,
                remainingActiveHosts = 1,
                isRestartingWindow = false,
                isChangingConfigurations = false,
            ),
        )
        assertFalse(
            BrowserActivity.shouldClearEphemeralStorageOnDestroy(
                isIncognitoProcess = false,
                isEphemeralPolicy = true,
                remainingActiveHosts = 0,
                isRestartingWindow = true,
                isChangingConfigurations = false,
            ),
        )
        assertFalse(
            BrowserActivity.shouldClearEphemeralStorageOnDestroy(
                isIncognitoProcess = false,
                isEphemeralPolicy = true,
                remainingActiveHosts = 0,
                isRestartingWindow = false,
                isChangingConfigurations = true,
            ),
        )
        assertFalse(
            BrowserActivity.shouldClearEphemeralStorageOnDestroy(
                isIncognitoProcess = false,
                isEphemeralPolicy = false,
                remainingActiveHosts = 0,
                isRestartingWindow = false,
                isChangingConfigurations = false,
            ),
        )
    }

    @Test
    fun zeroFlashSecurityHelpers_flagSecureLockStateDestroyOrderAndActivityTracking() {
        assertTrue(BrowserActivity.shouldApplyFlagSecure(flagSecure = true))
        assertFalse(BrowserActivity.shouldApplyFlagSecure(flagSecure = false))

        assertTrue(BrowserActivity.resolveInitialLockState(requireAuth = true, isUnlockedInSession = false))
        assertFalse(BrowserActivity.resolveInitialLockState(requireAuth = true, isUnlockedInSession = true))
        assertFalse(BrowserActivity.resolveInitialLockState(requireAuth = false, isUnlockedInSession = false))
        assertFalse(BrowserActivity.resolveInitialLockState(requireAuth = false, isUnlockedInSession = true))

        val destroyOrder = mutableListOf<String>()
        BrowserActivity.destroyMainAndPopupWebViewsInOrder(
            popupInitialized = true,
            mainInitialized = true,
            destroyPopup = { destroyOrder += "destroyPopup" },
            destroyMain = { destroyOrder += "destroyMain" },
            onAfterWebViewsDestroyed = { destroyOrder += "deleteProfile" },
        )
        assertEquals(listOf("destroyPopup", "destroyMain", "deleteProfile"), destroyOrder)

        assertTrue(
            BrowserActivity.shouldRecordSandboxActivity(
                sandboxId = SandboxId.BuiltIn(Sandbox.RED),
                isEphemeral = false,
                isIncognitoProcess = false,
            ),
        )
        assertTrue(
            BrowserActivity.shouldRecordSandboxActivity(
                sandboxId = SandboxId.BuiltIn(Sandbox.RED),
                isEphemeral = true,
                isIncognitoProcess = false,
            ),
        )
        assertTrue(
            BrowserActivity.shouldRecordSandboxActivity(
                sandboxId = SandboxId.CustomProfile("profile.work"),
                isEphemeral = false,
                isIncognitoProcess = false,
            ),
        )
        assertFalse(
            BrowserActivity.shouldRecordSandboxActivity(
                sandboxId = SandboxId.CustomProfile("profile.temp"),
                isEphemeral = true,
                isIncognitoProcess = false,
            ),
        )
        assertFalse(
            BrowserActivity.shouldRecordSandboxActivity(
                sandboxId = SandboxId.BuiltIn(Sandbox.DEFAULT),
                isEphemeral = false,
                isIncognitoProcess = false,
            ),
        )
        assertFalse(
            BrowserActivity.shouldRecordSandboxActivity(
                sandboxId = SandboxId.BuiltIn(Sandbox.INCOGNITO),
                isEphemeral = true,
                isIncognitoProcess = true,
            ),
        )
        assertFalse(
            BrowserActivity.shouldRecordSandboxActivity(
                sandboxId = SandboxId.BuiltIn(Sandbox.RED),
                isEphemeral = false,
                isIncognitoProcess = true,
            ),
        )
    }

    @Test
    fun securitySettingsReturnState_clearsSystemPromptActiveAndUpdatesHardwareAvailability() {
        val sandboxId = SandboxId.BuiltIn(Sandbox.RED)
        val sessionManager = SandboxAuthSessionManager(monotonicClockMs = { 10_000L })
        sessionManager.markUnlocked(sandboxId)
        sessionManager.setSystemPromptActive(sandboxId, true)

        // Returning from Security Settings with credential still NOT enrolled keeps hardwareUnavailable=true and clears systemPromptActive.
        val stillUnavailable = BrowserActivity.resolveSecuritySettingsReturnState(
            canAuthenticateNow = false,
            biometricPromptInFlight = false,
            fileChooserInFlight = false,
            permissionPromptInFlight = false,
            iconPickerInFlight = false,
        )
        assertFalse(stillUnavailable.systemPromptActive)
        assertTrue(stillUnavailable.hardwareUnavailable)

        // Returning after enrolling PIN/biometric clears BOTH systemPromptActive and hardwareUnavailable.
        val enrolled = BrowserActivity.resolveSecuritySettingsReturnState(
            canAuthenticateNow = true,
            biometricPromptInFlight = false,
            fileChooserInFlight = false,
            permissionPromptInFlight = false,
            iconPickerInFlight = false,
        )
        assertFalse(enrolled.systemPromptActive)
        assertFalse(enrolled.hardwareUnavailable)

        // Verify clearing systemPromptActive in SandboxAuthSessionManager allows subsequent IMMEDIATE relock on background.
        sessionManager.setSystemPromptActive(sandboxId, enrolled.systemPromptActive)
        sessionManager.recordBackgrounded(
            sandboxId = sandboxId,
            timeout = SandboxAuthTimeout.IMMEDIATE,
            isChangingConfigurations = false,
            isSystemPromptActive = enrolled.systemPromptActive,
        )
        assertFalse(sessionManager.isUnlocked(sandboxId, SandboxAuthTimeout.IMMEDIATE))

        // Active biometric prompt or file chooser still preserves systemPromptActive = true.
        assertTrue(
            BrowserActivity.resolveSecuritySettingsReturnState(
                canAuthenticateNow = true,
                biometricPromptInFlight = true,
            ).systemPromptActive,
        )
        assertTrue(
            BrowserActivity.resolveSecuritySettingsReturnState(
                canAuthenticateNow = true,
                fileChooserInFlight = true,
            ).systemPromptActive,
        )
    }

    @Test
    fun webViewHostTransition_resumesOnUnlockAndPausesOnInPlaceLock() {
        // Starts locked while Activity is resumed on Web route -> stays paused.
        assertFalse(
            BrowserActivity.shouldWebViewBeResumed(
                isActivityResumed = true,
                isOnWebRoute = true,
                isSandboxLocked = true,
            ),
        )
        assertEquals(
            BrowserActivity.WebViewHostTransition.NONE,
            BrowserActivity.resolveWebViewHostTransition(
                currentlyResumed = false,
                isActivityResumed = true,
                isOnWebRoute = true,
                isSandboxLocked = true,
            ),
        )

        // Unlocking from SandboxLockShieldOverlay (locked: true -> false) on Web route -> emits RESUME.
        assertEquals(
            BrowserActivity.WebViewHostTransition.RESUME,
            BrowserActivity.resolveWebViewHostTransition(
                currentlyResumed = false,
                isActivityResumed = true,
                isOnWebRoute = true,
                isSandboxLocked = false,
            ),
        )

        // Locking in place via QuickSettings "Lock Now" (locked: false -> true) on Web route -> emits PAUSE.
        assertEquals(
            BrowserActivity.WebViewHostTransition.PAUSE,
            BrowserActivity.resolveWebViewHostTransition(
                currentlyResumed = true,
                isActivityResumed = true,
                isOnWebRoute = true,
                isSandboxLocked = true,
            ),
        )

        // Unlocking while NOT on Web route (e.g. Reader/Settings) stays paused; returning to Web emits RESUME.
        assertEquals(
            BrowserActivity.WebViewHostTransition.NONE,
            BrowserActivity.resolveWebViewHostTransition(
                currentlyResumed = false,
                isActivityResumed = true,
                isOnWebRoute = false,
                isSandboxLocked = false,
            ),
        )
        assertEquals(
            BrowserActivity.WebViewHostTransition.PAUSE,
            BrowserActivity.resolveWebViewHostTransition(
                currentlyResumed = true,
                isActivityResumed = true,
                isOnWebRoute = false,
                isSandboxLocked = false,
            ),
        )

        // Backgrounded Activity (isActivityResumed = false) never resumes even if unlocked.
        assertEquals(
            BrowserActivity.WebViewHostTransition.NONE,
            BrowserActivity.resolveWebViewHostTransition(
                currentlyResumed = false,
                isActivityResumed = false,
                isOnWebRoute = true,
                isSandboxLocked = false,
            ),
        )
    }

    @Test
    fun uninitializedDestroyCleanup_handlesIncognitoAndAllEphemeralContainerModesInOrder() = runTest {
        val root = tempFolder.newFolder("uninit-destroy")
        val dataDir = File(root, "data").apply { mkdirs() }
        val cacheDir = File(root, "cache").apply { mkdirs() }

        // 1. Already initialized WebView or neither cleanup flag -> NONE
        assertEquals(
            BrowserActivity.UninitializedDestroyCleanupPlan(),
            BrowserActivity.resolveUninitializedDestroyCleanupAction(
                mainWebViewInitialized = true,
                clearIncognitoStorage = true,
                clearEphemeralStorage = true,
                effectiveSandboxId = SandboxId.BuiltIn(Sandbox.INCOGNITO),
            ),
        )
        assertEquals(
            BrowserActivity.UninitializedDestroyCleanupPlan(),
            BrowserActivity.resolveUninitializedDestroyCleanupAction(
                mainWebViewInitialized = false,
                clearIncognitoStorage = false,
                clearEphemeralStorage = false,
                effectiveSandboxId = SandboxId.CustomProfile("profile.work"),
            ),
        )

        // 2. Incognito uninitialized destroy -> IO sweep + SSL clear only
        val events = mutableListOf<String>()
        val ioBlocks = mutableListOf<suspend () -> Unit>()
        val fakeStoreOps = object : WebViewProfileStoreOps {
            override fun isMainThread(): Boolean = true
            override fun isMultiProfileSupported(): Boolean = true
            override fun deleteProfile(profileName: String): Boolean {
                events += "deleteProfile:$profileName"
                return true
            }

            override fun clearDefaultWebStorageAndCookies() {
                events += "clearDefaultWebStorage"
            }

            override fun clearProfileWebStorageAndCookies(profileName: String) = Unit
        }
        val sslRepo = object : SslOverrideRepository {
            override suspend fun isAllowed(host: String, spkiSha256Hex: String, nowMs: Long): Boolean = false
            override suspend fun grantOverride(host: String, spkiSha256Hex: String, ttlSeconds: Long, nowMs: Long) = Unit
            override suspend fun clearForSandbox(sandboxId: SandboxId) {
                events += "clearSsl:${sandboxId.routeKey}"
            }
        }

        val incognitoPlan = BrowserActivity.executeUninitializedDestroyCleanup(
            mainWebViewInitialized = false,
            clearIncognitoStorage = true,
            clearEphemeralStorage = true,
            effectiveSandboxId = SandboxId.BuiltIn(Sandbox.INCOGNITO),
            storeOps = fakeStoreOps,
            dataDir = dataDir,
            cacheDir = cacheDir,
            sslOverrides = sslRepo,
            sweepIncognitoStorageFn = { _, _ -> events += "sweepIncognito" },
            dispatchIo = { block ->
                events += "dispatchIo"
                ioBlocks += block
            },
        )
        assertEquals(
            BrowserActivity.UninitializedDestroyCleanupPlan(
                mainAction = BrowserActivity.UninitializedDestroyMainAction.NONE,
                ioAction = BrowserActivity.UninitializedDestroyIoAction.SWEEP_INCOGNITO_STORAGE,
            ),
            incognitoPlan,
        )
        assertEquals(listOf("dispatchIo"), events)
        ioBlocks.removeAt(0).invoke()
        assertEquals(listOf("dispatchIo", "sweepIncognito", "clearSsl:incognito"), events)

        // 3. Ephemeral CustomProfile with >0 active uses -> skips both profile delete and IO cleanup
        events.clear()
        val blockedCustomPlan = BrowserActivity.executeUninitializedDestroyCleanup(
            mainWebViewInitialized = false,
            clearIncognitoStorage = false,
            clearEphemeralStorage = true,
            effectiveSandboxId = SandboxId.CustomProfile("profile.work"),
            storeOps = fakeStoreOps,
            dataDir = dataDir,
            cacheDir = cacheDir,
            sslOverrides = sslRepo,
            activeUseCountProvider = { 1 },
            dispatchIo = { block -> ioBlocks += block },
        )
        assertEquals(BrowserActivity.UninitializedDestroyCleanupPlan(), blockedCustomPlan)
        assertTrue(events.isEmpty())
        assertTrue(ioBlocks.isEmpty())

        // 4. Ephemeral CustomProfile with 0 active uses -> deletes profile on Main BEFORE IO downloads/SSL cleanup
        val workDownloads = IncognitoDataCleaner.resolveSafeEphemeralDownloadsDir(cacheDir, "profile.work").apply {
            mkdirs()
        }
        File(workDownloads, "locked.pdf").writeText("secret")
        val customPlan = BrowserActivity.executeUninitializedDestroyCleanup(
            mainWebViewInitialized = false,
            clearIncognitoStorage = false,
            clearEphemeralStorage = true,
            effectiveSandboxId = SandboxId.CustomProfile("profile.work"),
            storeOps = fakeStoreOps,
            dataDir = dataDir,
            cacheDir = cacheDir,
            sslOverrides = sslRepo,
            activeUseCountProvider = { 0 },
            dispatchIo = { block ->
                events += "dispatchIo"
                ioBlocks += block
            },
        )
        assertEquals(
            BrowserActivity.UninitializedDestroyCleanupPlan(
                mainAction = BrowserActivity.UninitializedDestroyMainAction.DELETE_CUSTOM_PROFILE,
                ioAction = BrowserActivity.UninitializedDestroyIoAction.RUN_EPHEMERAL_STORAGE_CLEANUP,
            ),
            customPlan,
        )
        assertEquals(listOf("deleteProfile:profile.work", "dispatchIo"), events)
        assertTrue(workDownloads.exists())
        ioBlocks.removeAt(0).invoke()
        assertFalse(workDownloads.exists())
        assertEquals(listOf("deleteProfile:profile.work", "dispatchIo", "clearSsl:profile.work"), events)

        // 5. Ephemeral BuiltIn(DEFAULT) -> clears default WebStorage/cookies on Main BEFORE IO downloads/SSL cleanup
        events.clear()
        val defaultDownloads = IncognitoDataCleaner.resolveSafeEphemeralDownloadsDir(cacheDir, Sandbox.DEFAULT.suffix).apply {
            mkdirs()
        }
        File(defaultDownloads, "default.pdf").writeText("secret")
        val defaultPlan = BrowserActivity.executeUninitializedDestroyCleanup(
            mainWebViewInitialized = false,
            clearIncognitoStorage = false,
            clearEphemeralStorage = true,
            effectiveSandboxId = SandboxId.BuiltIn(Sandbox.DEFAULT),
            storeOps = fakeStoreOps,
            dataDir = dataDir,
            cacheDir = cacheDir,
            sslOverrides = sslRepo,
            dispatchIo = { block ->
                events += "dispatchIo"
                ioBlocks += block
            },
        )
        assertEquals(
            BrowserActivity.UninitializedDestroyCleanupPlan(
                mainAction = BrowserActivity.UninitializedDestroyMainAction.CLEAR_DEFAULT_WEB_STORAGE_AND_COOKIES,
                ioAction = BrowserActivity.UninitializedDestroyIoAction.RUN_EPHEMERAL_STORAGE_CLEANUP,
            ),
            defaultPlan,
        )
        assertEquals(listOf("clearDefaultWebStorage", "dispatchIo"), events)
        ioBlocks.removeAt(0).invoke()
        assertFalse(defaultDownloads.exists())
        assertEquals(listOf("clearDefaultWebStorage", "dispatchIo", "clearSsl:default"), events)

        // 6. Ephemeral BuiltIn(RED) -> never clears :main default WebStorage; sweeps colored dirs + downloads + SSL on IO
        events.clear()
        val redWebViewDir = File(dataDir, "app_webview_${Sandbox.RED.suffix}").apply { mkdirs() }
        File(redWebViewDir, "Cookies").writeText("red")
        val redDownloads = IncognitoDataCleaner.resolveSafeEphemeralDownloadsDir(cacheDir, Sandbox.RED.suffix).apply {
            mkdirs()
        }
        File(redDownloads, "red.pdf").writeText("red")
        val redPlan = BrowserActivity.executeUninitializedDestroyCleanup(
            mainWebViewInitialized = false,
            clearIncognitoStorage = false,
            clearEphemeralStorage = true,
            effectiveSandboxId = SandboxId.BuiltIn(Sandbox.RED),
            storeOps = fakeStoreOps,
            dataDir = dataDir,
            cacheDir = cacheDir,
            sslOverrides = sslRepo,
            dispatchIo = { block ->
                events += "dispatchIo"
                ioBlocks += block
            },
        )
        assertEquals(
            BrowserActivity.UninitializedDestroyCleanupPlan(
                mainAction = BrowserActivity.UninitializedDestroyMainAction.NONE,
                ioAction = BrowserActivity.UninitializedDestroyIoAction.RUN_EPHEMERAL_STORAGE_CLEANUP,
            ),
            redPlan,
        )
        assertEquals(listOf("dispatchIo"), events)
        ioBlocks.removeAt(0).invoke()
        assertFalse(redWebViewDir.exists())
        assertFalse(redDownloads.exists())
        assertEquals(listOf("dispatchIo", "clearSsl:sandbox.red"), events)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun proxyBarrierDoesNotReturnEarlyWhileLiveProxyUpdateIsInFlight() = runTest {
        val sandboxId = SandboxId.BuiltIn(Sandbox.RED)
        val initialProxy = SandboxProxyConfig(scheme = ProxyScheme.HTTP, host = "127.0.0.1", port = 8080)
        val liveProxy = SandboxProxyConfig(scheme = ProxyScheme.SOCKS5, host = "127.0.0.1", port = 9050)
        val liveGate = CompletableDeferred<Unit>()
        var blockOnLiveProxy = false

        val coordinator = BrowserActivity.ProxyBarrierCoordinator(
            scope = this,
            applyFn = { _, proxy ->
                if (blockOnLiveProxy && proxy == liveProxy) {
                    liveGate.await()
                }
            },
        )
        coordinator.startInitial(sandboxId, initialProxy)
        advanceUntilIdle()
        assertTrue(coordinator.hasCompletedInitialApply)
        assertEquals(initialProxy, coordinator.lastAppliedConfig)

        blockOnLiveProxy = true
        coordinator.scheduleLiveUpdate(sandboxId, liveProxy)
        var awaitCompleted = false
        val awaitJob = launch {
            coordinator.awaitBarrier(sandboxId, liveProxy)
            awaitCompleted = true
        }
        testScheduler.runCurrent()

        assertFalse(awaitCompleted)
        assertEquals(initialProxy, coordinator.lastAppliedConfig)

        // Cancel in-flight live update before completion -> lastAppliedConfig must NOT update prematurely.
        coordinator.cancel()
        advanceUntilIdle()
        assertEquals(initialProxy, coordinator.lastAppliedConfig)
        awaitJob.cancel()

        // Non-cancelled path: awaitBarrier waits until applyFn completes, then lastAppliedConfig updates.
        val secondGate = CompletableDeferred<Unit>()
        val secondCoordinator = BrowserActivity.ProxyBarrierCoordinator(
            scope = this,
            applyFn = { _, proxy ->
                if (proxy == liveProxy) {
                    secondGate.await()
                }
            },
        )
        secondCoordinator.startInitial(sandboxId, initialProxy)
        advanceUntilIdle()
        secondCoordinator.scheduleLiveUpdate(sandboxId, liveProxy)
        var secondAwaitCompleted = false
        val secondAwaitJob = launch {
            secondCoordinator.awaitBarrier(sandboxId, liveProxy)
            secondAwaitCompleted = true
        }
        testScheduler.runCurrent()
        assertFalse(secondAwaitCompleted)
        assertEquals(initialProxy, secondCoordinator.lastAppliedConfig)

        secondGate.complete(Unit)
        advanceUntilIdle()
        assertTrue(secondAwaitCompleted)
        assertEquals(liveProxy, secondCoordinator.lastAppliedConfig)
        secondAwaitJob.join()
    }

    @Test
    fun resolveInitialSandboxIdClampsForeignBuiltInSandboxToProcessSandbox() {
        val customProfile = SandboxId.CustomProfile("profile.work")

        assertEquals(
            SandboxId.BuiltIn(Sandbox.DEFAULT),
            BrowserActivity.resolveInitialSandboxId(
                isIncognitoProcess = false,
                processSandbox = Sandbox.DEFAULT,
                params = BrowserLaunchParams(
                    liteAppKey = null,
                    initialUrl = "https://example.com/",
                    destination = BrowserDestination.WEB,
                    sandboxIdOverride = SandboxId.BuiltIn(Sandbox.RED),
                ),
                lookupLiteAppSandbox = { null },
            ),
        )
        assertEquals(
            customProfile,
            BrowserActivity.resolveInitialSandboxId(
                isIncognitoProcess = false,
                processSandbox = Sandbox.DEFAULT,
                params = BrowserLaunchParams(
                    liteAppKey = null,
                    initialUrl = "https://example.com/",
                    destination = BrowserDestination.WEB,
                    sandboxIdOverride = customProfile,
                ),
                lookupLiteAppSandbox = { null },
            ),
        )
        assertEquals(
            SandboxId.BuiltIn(Sandbox.RED),
            BrowserActivity.resolveInitialSandboxId(
                isIncognitoProcess = false,
                processSandbox = Sandbox.RED,
                params = BrowserLaunchParams(
                    liteAppKey = null,
                    initialUrl = "https://example.com/",
                    destination = BrowserDestination.WEB,
                    sandboxIdOverride = customProfile,
                ),
                lookupLiteAppSandbox = { null },
            ),
        )
        assertEquals(
            SandboxId.BuiltIn(Sandbox.RED),
            BrowserActivity.resolveInitialSandboxId(
                isIncognitoProcess = false,
                processSandbox = Sandbox.RED,
                params = BrowserLaunchParams(
                    liteAppKey = "app-1",
                    initialUrl = "https://example.com/",
                    destination = BrowserDestination.WEB,
                    sandboxIdOverride = SandboxId.BuiltIn(Sandbox.BLUE),
                ),
                lookupLiteAppSandbox = { Sandbox.GREEN.suffix },
            ),
        )
        var lookupInvocations = 0
        assertEquals(
            SandboxId.BuiltIn(Sandbox.RED),
            BrowserActivity.resolveInitialSandboxId(
                isIncognitoProcess = false,
                processSandbox = Sandbox.RED,
                params = BrowserLaunchParams(
                    liteAppKey = "app-1",
                    initialUrl = "https://example.com/",
                    destination = BrowserDestination.WEB,
                    sandboxIdOverride = null,
                ),
                lookupLiteAppSandbox = {
                    lookupInvocations++
                    Sandbox.GREEN.suffix
                },
            ),
        )
        assertEquals(0, lookupInvocations)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun onStartPeekFollowedByViewModelHostRefresh_tightenedTimeoutLocksViaRealSessionManager() {
        val testDispatcher = StandardTestDispatcher()
        Dispatchers.setMain(testDispatcher)
        val liteBox = openInMemoryLiteBoxDb()
        val prefs = openInMemoryPrefsDb()
        val liteBoxDriver = liteBox.driver
        val prefsDriver = prefs.driver
        try {
            runTest(testDispatcher) {
                val liteBoxDb = liteBox.db
                val liteAppRepo = LiteAppRepository(liteBoxDb, liteBoxDriver, testDispatcher)
                val sandboxPolicyRepo = SandboxPolicyRepository(liteBoxDb, testDispatcher)
                val prefsRepo = PrefsRepository(
                    database = prefs.db,
                    ioDispatcher = testDispatcher,
                )
                val filesDir = tempFolder.newFolder("auth-lock-files")
                val scriptStore = UserScriptDiskStore(
                    filesDir = filesDir,
                    parseUserscriptFn = { raw, name -> parseUserscript(raw, name) },
                    sanitizeFilenameFn = ::sanitizeFilename,
                    ioDispatcher = testDispatcher,
                )
                val fakeFetcher = TestHttpFetcher()

                var clockMs = 10_000L
                val sessionManager = SandboxAuthSessionManager(monotonicClockMs = { clockMs })
                val redId = SandboxId.BuiltIn(Sandbox.RED)
                sandboxPolicyRepo.upsertPolicy(
                    SandboxPolicy(
                        sandboxId = redId,
                        requireAuth = true,
                        authTimeout = SandboxAuthTimeout.FIVE_MINUTES,
                    ),
                )

                val vm = BrowserViewModel(
                    liteAppRepository = liteAppRepo,
                    prefsRepository = prefsRepo,
                    userScriptDiskStore = scriptStore,
                    httpFetcher = fakeFetcher,
                    filesDir = filesDir,
                    isIncognitoProcess = false,
                    processSandbox = Sandbox.RED,
                    ioDispatcher = testDispatcher,
                    defaultDispatcher = testDispatcher,
                    sandboxPolicyRepository = sandboxPolicyRepo,
                    evaluateForegroundUnlockFn = sessionManager::recordForegrounded,
                )

                vm.initialize(
                    BrowserLaunchParams(
                        liteAppKey = null,
                        initialUrl = "https://red.example/",
                        destination = BrowserDestination.WEB,
                    ),
                )
                advanceUntilIdle()
                assertTrue(vm.state.value.isSandboxLocked)

                // User unlocks sandbox and later backgrounds it under FIVE_MINUTES.
                sessionManager.markUnlocked(redId)
                vm.onBiometricUnlockSucceeded()
                assertFalse(vm.state.value.isSandboxLocked)
                sessionManager.recordBackgrounded(redId, SandboxAuthTimeout.FIVE_MINUTES)

                // 2 minutes pass, and Admin externally tightens authTimeout to ONE_MINUTE.
                clockMs += 120_000L
                sandboxPolicyRepo.upsertPolicy(
                    SandboxPolicy(
                        sandboxId = redId,
                        requireAuth = true,
                        authTimeout = SandboxAuthTimeout.ONE_MINUTE,
                    ),
                )

                // BrowserActivity.onStart() runs non-mutating peek under stale FIVE_MINUTES, then calls vm.onHostStart().
                val staleState = vm.state.value
                val peekUnlocked = sessionManager.peekForegroundUnlock(
                    sandboxId = staleState.sandboxId,
                    requireAuth = staleState.sandboxPolicy.requireAuth,
                    timeout = staleState.sandboxPolicy.authTimeout,
                )
                assertTrue(peekUnlocked)
                vm.setSandboxLocked(!peekUnlocked)
                vm.onHostStart()
                advanceUntilIdle()

                assertEquals(SandboxAuthTimeout.ONE_MINUTE, vm.state.value.sandboxPolicy.authTimeout)
                assertTrue(vm.state.value.isSandboxLocked)
                assertFalse(sessionManager.isUnlocked(redId, SandboxAuthTimeout.FIVE_MINUTES))
            }
        } finally {
            Dispatchers.resetMain()
            liteBoxDriver.close()
            prefsDriver.close()
        }
    }

    @Test
    fun resolveLaunchParamsForCreate_prefersPendingRestoredUrlOverStaleIntentUrlWhenRestorable() {
        val baseParams = BrowserLaunchParams(
            liteAppKey = "app-1",
            initialUrl = "https://stale.example/start",
            destination = BrowserDestination.WEB,
        )

        val restored = BrowserActivity.resolveLaunchParamsForCreate(
            initialLaunchParams = baseParams,
            canRestoreSavedWebState = true,
            pendingRestoredUrl = "  https://restored.example/page  ",
        )
        assertEquals(baseParams.copy(initialUrl = "https://restored.example/page"), restored)

        val notRestorable = BrowserActivity.resolveLaunchParamsForCreate(
            initialLaunchParams = baseParams,
            canRestoreSavedWebState = false,
            pendingRestoredUrl = "https://restored.example/page",
        )
        assertEquals(baseParams, notRestorable)

        val nullRestored = BrowserActivity.resolveLaunchParamsForCreate(
            initialLaunchParams = baseParams,
            canRestoreSavedWebState = true,
            pendingRestoredUrl = null,
        )
        assertEquals(baseParams, nullRestored)

        val blankRestored = BrowserActivity.resolveLaunchParamsForCreate(
            initialLaunchParams = baseParams,
            canRestoreSavedWebState = true,
            pendingRestoredUrl = "   ",
        )
        assertEquals(baseParams, blankRestored)
    }

    @Test
    fun shouldSkipLoadAfterWebStateRestore_skipsExactRestoredUrlAndLoadsDifferentPendingUrl() {
        assertTrue(
            BrowserActivity.shouldSkipLoadAfterWebStateRestore(
                restoredWebStateUrl = "https://restored.example/page",
                requestedUrl = "https://restored.example/page",
            ),
        )
        assertTrue(
            BrowserActivity.shouldSkipLoadAfterWebStateRestore(
                restoredWebStateUrl = "  https://restored.example/page  ",
                requestedUrl = " https://restored.example/page ",
            ),
        )
        assertFalse(
            BrowserActivity.shouldSkipLoadAfterWebStateRestore(
                restoredWebStateUrl = "https://restored.example/page",
                requestedUrl = "https://pending-action.example/new",
            ),
        )
        assertFalse(
            BrowserActivity.shouldSkipLoadAfterWebStateRestore(
                restoredWebStateUrl = null,
                requestedUrl = "https://stale.example/start",
            ),
        )
        assertFalse(
            BrowserActivity.shouldSkipLoadAfterWebStateRestore(
                restoredWebStateUrl = "   ",
                requestedUrl = "https://stale.example/start",
            ),
        )
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun survivingViewModelRecreation_initialSyncDefersMutationSoTightenedTimeoutLocksViaRealSessionManager() {
        val testDispatcher = StandardTestDispatcher()
        Dispatchers.setMain(testDispatcher)
        val liteBox = openInMemoryLiteBoxDb()
        val prefs = openInMemoryPrefsDb()
        val liteBoxDriver = liteBox.driver
        val prefsDriver = prefs.driver
        try {
            runTest(testDispatcher) {
                val liteBoxDb = liteBox.db
                val liteAppRepo = LiteAppRepository(liteBoxDb, liteBoxDriver, testDispatcher)
                val sandboxPolicyRepo = SandboxPolicyRepository(liteBoxDb, testDispatcher)
                val prefsRepo = PrefsRepository(
                    database = prefs.db,
                    ioDispatcher = testDispatcher,
                )
                val filesDir = tempFolder.newFolder("surviving-vm-lock-files")
                val scriptStore = UserScriptDiskStore(
                    filesDir = filesDir,
                    parseUserscriptFn = { raw, name -> parseUserscript(raw, name) },
                    sanitizeFilenameFn = ::sanitizeFilename,
                    ioDispatcher = testDispatcher,
                )
                val fakeFetcher = TestHttpFetcher()

                var clockMs = 10_000L
                val sessionManager = SandboxAuthSessionManager(monotonicClockMs = { clockMs })
                val redId = SandboxId.BuiltIn(Sandbox.RED)
                sandboxPolicyRepo.upsertPolicy(
                    SandboxPolicy(
                        sandboxId = redId,
                        requireAuth = true,
                        authTimeout = SandboxAuthTimeout.FIVE_MINUTES,
                    ),
                )

                val vm = BrowserViewModel(
                    liteAppRepository = liteAppRepo,
                    prefsRepository = prefsRepo,
                    userScriptDiskStore = scriptStore,
                    httpFetcher = fakeFetcher,
                    filesDir = filesDir,
                    isIncognitoProcess = false,
                    processSandbox = Sandbox.RED,
                    ioDispatcher = testDispatcher,
                    defaultDispatcher = testDispatcher,
                    sandboxPolicyRepository = sandboxPolicyRepo,
                    evaluateForegroundUnlockFn = sessionManager::recordForegrounded,
                )

                vm.initialize(
                    BrowserLaunchParams(
                        liteAppKey = null,
                        initialUrl = "https://red.example/",
                        destination = BrowserDestination.WEB,
                    ),
                )
                advanceUntilIdle()
                assertTrue(vm.state.value.isSandboxLocked)

                // Cold-start initial sync uses recordUnlock when deferMutationToHostStart == false.
                var coldPeekCalls = 0
                var coldRecordCalls = 0
                val coldUnlocked = BrowserActivity.evaluateInitialSyncUnlock(
                    deferMutationToHostStart = false,
                    peekUnlock = {
                        coldPeekCalls++
                        true
                    },
                    recordUnlock = {
                        coldRecordCalls++
                        sessionManager.recordForegrounded(
                            sandboxId = vm.state.value.sandboxId,
                            requireAuth = vm.state.value.sandboxPolicy.requireAuth,
                            timeout = vm.state.value.sandboxPolicy.authTimeout,
                        )
                    },
                )
                assertFalse(coldUnlocked)
                assertEquals(0, coldPeekCalls)
                assertEquals(1, coldRecordCalls)

                // User unlocks sandbox and later backgrounds it under FIVE_MINUTES.
                sessionManager.markUnlocked(redId)
                vm.onBiometricUnlockSucceeded()
                assertFalse(vm.state.value.isSandboxLocked)
                sessionManager.recordBackgrounded(redId, SandboxAuthTimeout.FIVE_MINUTES)

                // 2 minutes pass, and Admin externally tightens authTimeout to ONE_MINUTE before Activity recreates.
                clockMs += 120_000L
                sandboxPolicyRepo.upsertPolicy(
                    SandboxPolicy(
                        sandboxId = redId,
                        requireAuth = true,
                        authTimeout = SandboxAuthTimeout.ONE_MINUTE,
                    ),
                )

                // Surviving-ViewModel recreation: initial syncHostViews runs before vm.onHostStart() finishes IO refresh,
                // so evaluateInitialSyncUnlock(deferMutationToHostStart = true) must peek without clearing lastBackgroundedAtMs.
                val staleState = vm.state.value
                var recreationPeekCalls = 0
                var recreationRecordCalls = 0
                val initialSyncUnlocked = BrowserActivity.evaluateInitialSyncUnlock(
                    deferMutationToHostStart = true,
                    peekUnlock = {
                        recreationPeekCalls++
                        sessionManager.peekForegroundUnlock(
                            sandboxId = staleState.sandboxId,
                            requireAuth = staleState.sandboxPolicy.requireAuth,
                            timeout = staleState.sandboxPolicy.authTimeout,
                        )
                    },
                    recordUnlock = {
                        recreationRecordCalls++
                        sessionManager.recordForegrounded(
                            sandboxId = staleState.sandboxId,
                            requireAuth = staleState.sandboxPolicy.requireAuth,
                            timeout = staleState.sandboxPolicy.authTimeout,
                        )
                    },
                )
                assertTrue(initialSyncUnlocked)
                assertEquals(1, recreationPeekCalls)
                assertEquals(0, recreationRecordCalls)
                vm.setSandboxLocked(!initialSyncUnlocked)

                // Then vm.onHostStart() finishes SQLite refresh under tightened ONE_MINUTE and locks the sandbox.
                vm.onHostStart()
                advanceUntilIdle()

                assertEquals(SandboxAuthTimeout.ONE_MINUTE, vm.state.value.sandboxPolicy.authTimeout)
                assertTrue(vm.state.value.isSandboxLocked)
                assertFalse(sessionManager.isUnlocked(redId, SandboxAuthTimeout.FIVE_MINUTES))
            }
        } finally {
            Dispatchers.resetMain()
            liteBoxDriver.close()
            prefsDriver.close()
        }
    }

    @Test
    fun shouldConsumePendingUrlOnResume_onlyConsumesWhenNotCoveredByHostStartAndInitialized() {
        assertFalse(
            BrowserActivity.shouldConsumePendingUrlOnResume(
                coveredByHostStart = true,
                isInitialized = true,
            ),
        )
        assertTrue(
            BrowserActivity.shouldConsumePendingUrlOnResume(
                coveredByHostStart = false,
                isInitialized = true,
            ),
        )
        assertFalse(
            BrowserActivity.shouldConsumePendingUrlOnResume(
                coveredByHostStart = true,
                isInitialized = false,
            ),
        )
        assertFalse(
            BrowserActivity.shouldConsumePendingUrlOnResume(
                coveredByHostStart = false,
                isInitialized = false,
            ),
        )
    }

    @Test
    fun decideMainWebViewBindingAction_updatesInPlaceForPolicyAndHostChangesAndRebindsForContainerChanges() {
        val blueId = SandboxId.BuiltIn(Sandbox.BLUE)
        val redId = SandboxId.BuiltIn(Sandbox.RED)
        val workProfile = SandboxId.CustomProfile("profile.work")
        val personalProfile = SandboxId.CustomProfile("profile.personal")

        assertEquals(
            BrowserActivity.MainWebViewBindingAction.INITIALIZE,
            BrowserActivity.decideMainWebViewBindingAction(
                mainWebViewInitialized = false,
                boundSandboxId = null,
                boundEphemeral = false,
                boundProfileName = null,
                desiredSandboxId = blueId,
                desiredEphemeral = false,
                desiredProfileName = null,
            ),
        )

        // Same container/ephemeral/profile (e.g. only primaryHostEtldPlusOne or outboundMode changed) -> UPDATE_IN_PLACE.
        assertEquals(
            BrowserActivity.MainWebViewBindingAction.UPDATE_IN_PLACE,
            BrowserActivity.decideMainWebViewBindingAction(
                mainWebViewInitialized = true,
                boundSandboxId = blueId,
                boundEphemeral = false,
                boundProfileName = null,
                desiredSandboxId = blueId,
                desiredEphemeral = false,
                desiredProfileName = null,
            ),
        )

        // SandboxId changed -> REBIND_AND_RELOAD.
        assertEquals(
            BrowserActivity.MainWebViewBindingAction.REBIND_AND_RELOAD,
            BrowserActivity.decideMainWebViewBindingAction(
                mainWebViewInitialized = true,
                boundSandboxId = blueId,
                boundEphemeral = false,
                boundProfileName = null,
                desiredSandboxId = redId,
                desiredEphemeral = false,
                desiredProfileName = null,
            ),
        )

        // Ephemeral flag changed -> REBIND_AND_RELOAD.
        assertEquals(
            BrowserActivity.MainWebViewBindingAction.REBIND_AND_RELOAD,
            BrowserActivity.decideMainWebViewBindingAction(
                mainWebViewInitialized = true,
                boundSandboxId = blueId,
                boundEphemeral = false,
                boundProfileName = null,
                desiredSandboxId = blueId,
                desiredEphemeral = true,
                desiredProfileName = null,
            ),
        )

        // Custom profile name changed -> REBIND_AND_RELOAD.
        assertEquals(
            BrowserActivity.MainWebViewBindingAction.REBIND_AND_RELOAD,
            BrowserActivity.decideMainWebViewBindingAction(
                mainWebViewInitialized = true,
                boundSandboxId = workProfile,
                boundEphemeral = false,
                boundProfileName = "profile.work",
                desiredSandboxId = personalProfile,
                desiredEphemeral = false,
                desiredProfileName = "profile.personal",
            ),
        )
    }

    @Test
    fun buildPopupWebViewConfig_usesLiveUpdatedStateInsteadOfStaleInitialLaunchConfig() {
        val blueId = SandboxId.BuiltIn(Sandbox.BLUE)
        val initialState = BrowserUiState(
            isInitialized = true,
            hasSavedLiteApp = false,
            sandbox = Sandbox.BLUE,
            sandboxId = blueId,
            primaryHostEtldPlusOne = "old.example",
            settings = CoreWebViewSettings(desktopMode = false, blockPopups = false),
            effectiveDayNightMode = DayNightMode.DAY,
            permissions = Permissions(location = PermissionState.UNKNOWN),
            sandboxPolicy = SandboxPolicy(
                sandboxId = blueId,
                outboundMode = OutboundContainmentMode.ALLOW_ALL,
            ),
        )
        val initialConfig = BrowserActivity.buildCoreWebViewConfig(
            tag = "browser_main",
            state = initialState,
            isIncognitoProcess = false,
            supportsPopupWindows = true,
            isDebugBuild = false,
        )

        val liveUpdatedState = initialState.copy(
            hasSavedLiteApp = true,
            primaryHostEtldPlusOne = "new.example",
            settings = initialState.settings.copy(desktopMode = true),
            effectiveDayNightMode = DayNightMode.NIGHT,
            permissions = Permissions(location = PermissionState.GRANTED),
            sandboxPolicy = initialState.sandboxPolicy.copy(
                outboundMode = OutboundContainmentMode.ROUTE_TO_INCOGNITO,
            ),
        )
        val liveParentConfig = BrowserActivity.buildCoreWebViewConfig(
            tag = "browser_main",
            state = liveUpdatedState,
            isIncognitoProcess = false,
            supportsPopupWindows = true,
            isDebugBuild = false,
        )
        val popupConfig = CoreWebView.buildPopupWebViewConfig(
            parentConfig = liveParentConfig,
            popupTag = "browser_popup",
        )

        assertNotEquals(initialConfig.initialSettings, popupConfig.initialSettings)
        assertEquals(true, popupConfig.initialSettings.desktopMode)
        assertEquals(DayNightMode.NIGHT, popupConfig.initialSettings.dayNightMode)
        assertEquals(PermissionState.GRANTED, popupConfig.initialPermissions.location)
        assertEquals(OutboundContainmentMode.ROUTE_TO_INCOGNITO, popupConfig.outboundContainmentMode)
        assertEquals("new.example", popupConfig.primaryHostEtldPlusOne)
        assertTrue(popupConfig.shouldFetchFaviconsAggressively)
        assertFalse(popupConfig.extractPageSource)
        assertFalse(popupConfig.supportsPopupWindows)
    }

    @Test
    fun planActiveEphemeralSessionWipe_deduplicatesContainerDiskAndSslAcrossMainAndPopup() {
        assertEquals(
            BrowserActivity.EphemeralWipePlan(
                wipePopupWebView = true,
                wipePopupContainerDiskAndSsl = false,
                wipeMainWebView = true,
                wipeMainContainerDiskAndSsl = true,
                runUninitializedFallback = false,
            ),
            BrowserActivity.planActiveEphemeralSessionWipe(
                mainInitialized = true,
                popupInitialized = true,
            ),
        )
        assertEquals(
            BrowserActivity.EphemeralWipePlan(
                wipePopupWebView = false,
                wipePopupContainerDiskAndSsl = false,
                wipeMainWebView = true,
                wipeMainContainerDiskAndSsl = true,
                runUninitializedFallback = false,
            ),
            BrowserActivity.planActiveEphemeralSessionWipe(
                mainInitialized = true,
                popupInitialized = false,
            ),
        )
        assertEquals(
            BrowserActivity.EphemeralWipePlan(
                wipePopupWebView = true,
                wipePopupContainerDiskAndSsl = true,
                wipeMainWebView = false,
                wipeMainContainerDiskAndSsl = false,
                runUninitializedFallback = false,
            ),
            BrowserActivity.planActiveEphemeralSessionWipe(
                mainInitialized = false,
                popupInitialized = true,
            ),
        )
        assertEquals(
            BrowserActivity.EphemeralWipePlan(
                wipePopupWebView = false,
                wipePopupContainerDiskAndSsl = false,
                wipeMainWebView = false,
                wipeMainContainerDiskAndSsl = false,
                runUninitializedFallback = true,
            ),
            BrowserActivity.planActiveEphemeralSessionWipe(
                mainInitialized = false,
                popupInitialized = false,
            ),
        )
    }

    @Test
    fun resolveRestartWindowUrlUpdate_preservesNormalizedUrlOnlyForNonSavedSessions() {
        assertEquals(
            "https://b.example/",
            BrowserActivity.resolveRestartWindowUrlUpdate(
                hasSavedLiteApp = false,
                liteAppKey = null,
                activeUrl = "https://b.example/",
            ),
        )
        assertEquals(
            "about:blank",
            BrowserActivity.resolveRestartWindowUrlUpdate(
                hasSavedLiteApp = false,
                liteAppKey = null,
                activeUrl = "ABOUT:BLANK",
            ),
        )
        assertNull(
            BrowserActivity.resolveRestartWindowUrlUpdate(
                hasSavedLiteApp = true,
                liteAppKey = "app-1",
                activeUrl = "https://b.example/",
            ),
        )
        assertNull(
            BrowserActivity.resolveRestartWindowUrlUpdate(
                hasSavedLiteApp = false,
                liteAppKey = null,
                activeUrl = "javascript:alert(1)",
            ),
        )
        assertNull(
            BrowserActivity.resolveRestartWindowUrlUpdate(
                hasSavedLiteApp = false,
                liteAppKey = null,
                activeUrl = "   ",
            ),
        )
    }

    @Test
    fun resolveEffectiveSandboxLocked_usesInitialSnapshotBeforeInitAndViewModelStateAfterInit() {
        assertTrue(
            BrowserActivity.resolveEffectiveSandboxLocked(
                isInitialized = false,
                isSandboxLocked = false,
                initialOverlayLocked = true,
            ),
        )
        assertFalse(
            BrowserActivity.resolveEffectiveSandboxLocked(
                isInitialized = false,
                isSandboxLocked = true,
                initialOverlayLocked = false,
            ),
        )
        assertTrue(
            BrowserActivity.resolveEffectiveSandboxLocked(
                isInitialized = true,
                isSandboxLocked = true,
                initialOverlayLocked = false,
            ),
        )
        assertFalse(
            BrowserActivity.resolveEffectiveSandboxLocked(
                isInitialized = true,
                isSandboxLocked = false,
                initialOverlayLocked = true,
            ),
        )
    }

    @Test
    fun clearUninitializedEphemeralSslOverridesWithBarriers_ordersBarriersToleratesErrorsAndPropagatesCancellation() = runTest {
        val sandboxId = SandboxId.BuiltIn(Sandbox.RED)
        val events = mutableListOf<String>()
        val startupGate = CompletableDeferred<Unit>()
        val migrateGate = CompletableDeferred<Unit>()

        val job = launch {
            BrowserActivity.clearUninitializedEphemeralSslOverridesWithBarriers(
                sandboxId = sandboxId,
                awaitStartupCleanup = {
                    events += "startup:start"
                    startupGate.await()
                    events += "startup:end"
                },
                migrateV2IfNeeded = {
                    events += "migrate:start"
                    migrateGate.await()
                    events += "migrate:end"
                },
                clearForSandbox = { clearedId ->
                    events += "clear:${clearedId.routeKey}"
                },
            )
        }

        kotlinx.coroutines.yield()
        assertEquals(listOf("startup:start"), events)

        startupGate.complete(Unit)
        kotlinx.coroutines.yield()
        assertEquals(listOf("startup:start", "startup:end", "migrate:start"), events)

        migrateGate.complete(Unit)
        job.join()
        assertEquals(
            listOf("startup:start", "startup:end", "migrate:start", "migrate:end", "clear:${sandboxId.routeKey}"),
            events,
        )

        // Tolerates non-cancellation RuntimeException from either barrier
        val failureToleranceEvents = mutableListOf<String>()
        BrowserActivity.clearUninitializedEphemeralSslOverridesWithBarriers(
            sandboxId = sandboxId,
            awaitStartupCleanup = {
                failureToleranceEvents += "startup:fail"
                throw RuntimeException("startup failure")
            },
            migrateV2IfNeeded = {
                failureToleranceEvents += "migrate:fail"
                throw IllegalStateException("migrate failure")
            },
            clearForSandbox = { clearedId ->
                failureToleranceEvents += "clear:${clearedId.routeKey}"
            },
        )
        assertEquals(
            listOf("startup:fail", "migrate:fail", "clear:${sandboxId.routeKey}"),
            failureToleranceEvents,
        )

        // Propagates CancellationException from awaitStartupCleanup without migrating or clearing
        var startupCancelCleared = false
        var startupCancelMigrated = false
        try {
            BrowserActivity.clearUninitializedEphemeralSslOverridesWithBarriers(
                sandboxId = sandboxId,
                awaitStartupCleanup = { throw CancellationException("cancelled startup") },
                migrateV2IfNeeded = { startupCancelMigrated = true },
                clearForSandbox = { startupCancelCleared = true },
            )
            fail("Expected CancellationException from awaitStartupCleanup")
        } catch (_: CancellationException) {
            // Expected
        }
        assertFalse(startupCancelMigrated)
        assertFalse(startupCancelCleared)

        // Propagates CancellationException from migrateV2IfNeeded without clearing
        var migrateCancelCleared = false
        try {
            BrowserActivity.clearUninitializedEphemeralSslOverridesWithBarriers(
                sandboxId = sandboxId,
                awaitStartupCleanup = {},
                migrateV2IfNeeded = { throw CancellationException("cancelled migrate") },
                clearForSandbox = { migrateCancelCleared = true },
            )
            fail("Expected CancellationException from migrateV2IfNeeded")
        } catch (_: CancellationException) {
            // Expected
        }
        assertFalse(migrateCancelCleared)
    }

    @Test
    fun computeInSampleSize_returnsExpectedPowerOfTwoDownsampling() {
        assertEquals(1, BrowserActivity.computeInSampleSize(0, 128, 128, 128))
        assertEquals(1, BrowserActivity.computeInSampleSize(128, -5, 128, 128))
        assertEquals(1, BrowserActivity.computeInSampleSize(64, 64, 128, 128))
        assertEquals(1, BrowserActivity.computeInSampleSize(128, 128, 128, 128))
        assertEquals(1, BrowserActivity.computeInSampleSize(192, 192, 128, 128))
        assertEquals(2, BrowserActivity.computeInSampleSize(256, 256, 128, 128))
        assertEquals(4, BrowserActivity.computeInSampleSize(512, 512, 128, 128))
        assertEquals(2, BrowserActivity.computeInSampleSize(512, 256, 128, 128))
    }
}
