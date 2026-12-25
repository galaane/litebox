package com.galaane.litebox.browser

import android.content.ActivityNotFoundException
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.Intent
import android.os.Parcelable
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.core.net.toUri
import com.galaane.litebox.AdminActivity
import com.galaane.litebox.IncognitoActivity
import com.galaane.litebox.R
import com.galaane.litebox.ShareActivity
import com.galaane.litebox.core.model.AdminDestination
import com.galaane.litebox.core.model.BrowserDestination
import com.galaane.litebox.core.model.LaunchIntentExtras
import com.galaane.litebox.core.model.LiteApp
import com.galaane.litebox.core.model.LiteAppLaunchRequest
import com.galaane.litebox.core.model.SandboxId
import com.galaane.litebox.core.webview.EphemeralCleanupCoordinator
import com.galaane.litebox.core.webview.ExternalIntentSanitizer
import com.galaane.litebox.core.webview.IncognitoDataCleaner
import com.galaane.litebox.core.webview.WebViewDependencies
import com.galaane.litebox.di.LiteBoxAppContainer
import com.galaane.litebox.feature.browser.BrowserEffect
import com.galaane.litebox.feature.browser.BrowserToastKey
import com.galaane.litebox.feature.browser.BrowserViewModel
import com.galaane.litebox.feature.browser.R as BrowserR
import com.galaane.litebox.feature.browser.WebViewTarget
import com.galaane.litebox.feature.browser.navigation.BrowserRoute
import com.galaane.litebox.feature.browser.reader.ReaderViewModel
import com.galaane.litebox.feature.browser.settings.LiteAppSettingsEffect
import com.galaane.litebox.feature.browser.settings.LiteAppSettingsViewModel
import com.galaane.litebox.feature.shortcuts.PinShortcutResult
import com.galaane.litebox.feature.shortcuts.R as ShortcutsR
import com.galaane.litebox.finishOwnTaskOnly
import com.galaane.litebox.routing.MultiWindowRouter
import kotlinx.coroutines.CancellationException

/**
 * Handles one-shot [BrowserEffect] and [LiteAppSettingsEffect] emissions for [com.galaane.litebox.BrowserActivity],
 * keeping clipboard, share, shortcut, print, and cross-activity routing logic out of the Activity class.
 */
internal class BrowserActivityEffectsHandler(
    private val activity: ComponentActivity,
    private val appContainer: LiteBoxAppContainer,
    private val isIncognitoProcess: Boolean,
    private val browserViewModel: BrowserViewModel,
    private val readerViewModel: ReaderViewModel,
    private val liteAppSettingsViewModel: LiteAppSettingsViewModel,
    private val webViewCoordinator: BrowserWebViewCoordinator<WebViewDependencies>,
    private val biometricCoordinator: BrowserBiometricCoordinator,
    private val awaitProxyStartupBarrier: suspend () -> Unit,
    private val awaitWebViewDependenciesReady: suspend () -> Unit,
    private val awaitEphemeralCleanupBeforeMainInit: suspend () -> Unit,
    private val closeDrawers: () -> Unit,
    private val openStartDrawerIfAllowed: () -> Unit,
    private val onNavigateToRoute: (BrowserRoute) -> Unit,
    private val onPopBackStack: () -> Unit,
    private val onPopToWebRoute: () -> Unit,
    private val launchIconPicker: () -> Unit,
    private val onMarkRestartingWindow: () -> Unit,
) {
    /** Processes a single [BrowserEffect] sequentially in lifecycle collection order. */
    suspend fun handleBrowserEffect(effect: BrowserEffect) {
        when (effect) {
            is BrowserEffect.LoadWebUrl -> {
                awaitProxyStartupBarrier()
                awaitWebViewDependenciesReady()
                if (effect.target == WebViewTarget.MAIN) {
                    awaitEphemeralCleanupBeforeMainInit()
                    webViewCoordinator.ensureMainWebViewInitialized(reloadOnRebind = false)
                    val restoredWebStateUrl = webViewCoordinator.consumeRestoredWebStateUrl()
                    if (BrowserActivityPolicy.shouldSkipLoadAfterWebStateRestore(restoredWebStateUrl, effect.url)) {
                        return
                    }
                }
                webViewCoordinator.slotFor(effect.target).loadInput(effect.url)
            }
            is BrowserEffect.LoadOmniboxInput -> {
                awaitProxyStartupBarrier()
                awaitWebViewDependenciesReady()
                awaitEphemeralCleanupBeforeMainInit()
                val mainSlot = webViewCoordinator.slotFor(WebViewTarget.MAIN)
                var result = mainSlot.loadOmniboxInput(effect.rawInput)
                if (result == com.galaane.litebox.core.webview.OmniboxLoadResult.UNINITIALIZED) {
                    webViewCoordinator.ensureMainWebViewReadyForOmnibox()
                    webViewCoordinator.consumeRestoredWebStateUrl()
                    result = mainSlot.loadOmniboxInput(effect.rawInput)
                }
                when (result) {
                    com.galaane.litebox.core.webview.OmniboxLoadResult.LOADED,
                    com.galaane.litebox.core.webview.OmniboxLoadResult.BLOCKED,
                    -> browserViewModel.onOmniboxNavigationAccepted()
                    com.galaane.litebox.core.webview.OmniboxLoadResult.INVALID_SCHEME ->
                        BrowserToastStrings.showToast(activity, BrowserToastKey.INVALID_URL)
                    com.galaane.litebox.core.webview.OmniboxLoadResult.UNINITIALIZED ->
                        BrowserToastStrings.showToast(activity, BrowserToastKey.OPERATION_FAILED)
                    com.galaane.litebox.core.webview.OmniboxLoadResult.IGNORED -> Unit
                }
            }
            is BrowserEffect.WebGoBack -> webViewCoordinator.slotFor(effect.target).goBack()
            is BrowserEffect.WebGoForward -> webViewCoordinator.slotFor(effect.target).goForward()
            is BrowserEffect.WebReload -> webViewCoordinator.slotFor(effect.target).reload()
            is BrowserEffect.WebStopLoading -> webViewCoordinator.slotFor(effect.target).stopLoading()
            BrowserEffect.ClosePopupWindow -> webViewCoordinator.closePopupWindowUi()
            is BrowserEffect.ApplyWebSettings -> {
                awaitProxyStartupBarrier()
                awaitEphemeralCleanupBeforeMainInit()
                webViewCoordinator.applyWebSettings(
                    settings = effect.settings,
                    reload = effect.reload,
                    reloadOnRebind = true,
                )
            }
            is BrowserEffect.UpdateWebPermissions -> {
                webViewCoordinator.forEachInitializedWebView { it.updatePermissions(effect.permissions) }
            }
            is BrowserEffect.UpdateWebUserScripts -> {
                if (!isIncognitoProcess) {
                    webViewCoordinator.forEachInitializedWebView { it.setUserScripts(effect.records) }
                }
            }
            is BrowserEffect.RunMatchingUserScripts -> {
                if (!isIncognitoProcess) {
                    webViewCoordinator.activeSlot().runUserScripts(effect.runAt, effect.url)
                }
            }
            is BrowserEffect.StartFindInPage -> webViewCoordinator.slotFor(effect.target).findAllAsync(effect.query)
            is BrowserEffect.FindNext -> webViewCoordinator.slotFor(effect.target).findNext(effect.forward)
            is BrowserEffect.ClearFindMatches -> webViewCoordinator.slotFor(effect.target).clearMatches()
            is BrowserEffect.RetryFailedNavigation -> {
                awaitProxyStartupBarrier()
                webViewCoordinator.slotFor(effect.target).retryFailedNavigation()
            }
            BrowserEffect.ExitHtml5FullScreen -> webViewCoordinator.exitHtml5FullScreenUi(notifyWebKitCallback = true)
            is BrowserEffect.NavigateTo -> {
                closeDrawers()
                val route = effect.route
                if (route is BrowserRoute.Reader) {
                    awaitProxyStartupBarrier()
                    readerViewModel.openArticle(
                        url = route.url,
                        preExtractedArticle = browserViewModel.currentReaderReadyArticle(),
                    )
                }
                onNavigateToRoute(route)
            }
            BrowserEffect.PopNavBackStack -> onPopBackStack()
            BrowserEffect.PopToWebRoute -> onPopToWebRoute()
            BrowserEffect.CloseDrawers -> closeDrawers()
            BrowserEffect.OpenStartDrawer -> openStartDrawerIfAllowed()
            is BrowserEffect.CopyToClipboard -> copyUrlToClipboard(effect.url)
            is BrowserEffect.ShareUrl -> launchSystemShare(url = effect.url, title = effect.title)
            is BrowserEffect.OpenExternalBrowser -> {
                openExternalBrowser(effect.url)
            }
            is BrowserEffect.PinShortcut -> pinShortcut(effect.liteApp)
            BrowserEffect.OpenMoreSettings -> launchAdminDestination(AdminDestination.MAIN_SETTINGS)
            BrowserEffect.MinimizeToHome -> launchAdminDestination(AdminDestination.HOME)
            is BrowserEffect.PrintPage -> {
                webViewCoordinator.slotFor(effect.target).printCurrentPage(
                    fallbackTitle = activity.getString(R.string.default_print_document_name),
                )
            }
            is BrowserEffect.RelaunchInSandbox -> {
                try {
                    appContainer.createActivityRouter(activity).routeLaunchRequest(effect.launchRequest)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    // Best-effort guard so failed sandbox relaunches still exit cleanly.
                }
            }
            is BrowserEffect.RelaunchUrlInIncognito -> {
                try {
                    appContainer.createActivityRouter(activity).routeLaunchRequest(
                        LiteAppLaunchRequest(
                            url = effect.url,
                            destination = BrowserDestination.WEB,
                            forceIncognito = true,
                        ),
                    )
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    // Best-effort guard if incognito relaunch fails.
                }
            }
            is BrowserEffect.RerouteToIncognitoAndFinish -> {
                val cleanUrl = effect.url?.trim()?.takeIf { it.isNotEmpty() }
                val incognitoIntent = Intent(activity, IncognitoActivity::class.java).apply {
                    action = Intent.ACTION_VIEW
                    if (cleanUrl != null) {
                        data = cleanUrl.toUri()
                        putExtra(LaunchIntentExtras.EXTRA_URL, cleanUrl)
                    }
                    addFlags(Intent.FLAG_ACTIVITY_NEW_DOCUMENT)
                    putExtra(LaunchIntentExtras.EXTRA_MULTI_PROFILE_FALLBACK, true)
                    putExtra(LaunchIntentExtras.EXTRA_DESTINATION, BrowserDestination.WEB.wireValue)
                }
                try {
                    activity.startActivity(incognitoIntent)
                } catch (_: Throwable) {
                }
                BrowserToastStrings.showToast(activity, BrowserToastKey.MULTI_PROFILE_UNSUPPORTED_INCOGNITO)
                activity.finishOwnTaskOnly()
            }
            is BrowserEffect.OpenAdminSandboxPolicy -> {
                activity.startActivity(
                    Intent(activity, AdminActivity::class.java).apply {
                        action = Intent.ACTION_MAIN
                        putExtra(LaunchIntentExtras.EXTRA_DESTINATION, AdminDestination.SANDBOX_SETTINGS.wireValue)
                        putExtra(LaunchIntentExtras.EXTRA_SANDBOX_ID, effect.sandboxRouteKey)
                    },
                )
            }
            BrowserEffect.WipeActiveEphemeralSession -> {
                val current = browserViewModel.state.value
                val activeId = if (current.isInitialized) current.sandboxId else biometricCoordinator.initialSandboxId
                webViewCoordinator.wipeActiveEphemeralSession(activeId)
            }
            BrowserEffect.TriggerBiometricUnlock -> {
                biometricCoordinator.launchBiometricUnlock(browserViewModel.state.value)
            }
            is BrowserEffect.RestartWindow -> restartCurrentWindow(effect.url)
            BrowserEffect.FinishTask -> activity.finishOwnTaskOnly()
            is BrowserEffect.TriggerDownload -> {
                webViewCoordinator.slotFor(effect.target).triggerDownloadUrl(url = effect.url, mimeType = effect.mimeType)
            }
            is BrowserEffect.OpenContentUri -> openContentUri(
                contentUriString = effect.contentUriString,
                mimeType = effect.mimeType,
            )
            is BrowserEffect.ShareContentUri -> shareContentUri(
                contentUriString = effect.contentUriString,
                mimeType = effect.mimeType,
                filename = effect.filename,
            )
            is BrowserEffect.ShowToastMessageRes -> {
                BrowserToastStrings.showToast(activity, effect.key, effect.formatArg)
            }
        }
    }

    /** Processes a single [LiteAppSettingsEffect] from the in-window settings panel. */
    suspend fun handleSettingsEffect(effect: LiteAppSettingsEffect) {
        when (effect) {
            is LiteAppSettingsEffect.NotifyBrowserChanged -> {
                browserViewModel.refreshFromPersistence(reloadWebView = effect.reloadWebView)
            }
            is LiteAppSettingsEffect.RelaunchInSandbox -> {
                try {
                    appContainer.createActivityRouter(activity).routeLaunchRequest(effect.request)
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    // Best-effort guard so failed sandbox relaunches still finish cleanly.
                }
                activity.finishOwnTaskOnly()
            }
            LiteAppSettingsEffect.LiteAppDeleted -> activity.finishOwnTaskOnly()
            LiteAppSettingsEffect.LaunchIconPicker -> {
                biometricCoordinator.setIconPickerInFlight(true, browserViewModel.state.value)
                try {
                    launchIconPicker()
                } catch (_: Throwable) {
                    biometricCoordinator.setIconPickerInFlight(false, browserViewModel.state.value)
                    liteAppSettingsViewModel.onIconPickFailed()
                }
            }
            is LiteAppSettingsEffect.CopyToClipboard -> copyUrlToClipboard(effect.text)
            is LiteAppSettingsEffect.ShowToast -> {
                BrowserToastStrings.showSettingsToast(activity, effect.key, effect.arg)
            }
        }
    }

    /** Launches an external HTTP browser excluding LiteBox itself, displaying an error toast if none exists. */
    fun openExternalBrowser(url: String) {
        val opened = MultiWindowRouter.launchExternalBrowserExcludingSelf(activity, url)
        if (!opened) {
            BrowserToastStrings.showToast(activity, BrowserToastKey.EXTERNAL_BROWSER_UNAVAILABLE)
        }
    }

    /** Queues fallback ephemeral disk and SSL override cleanup when no WebView was initialized. */
    fun launchUninitializedEphemeralWipeFallback(sandboxId: SandboxId) {
        EphemeralCleanupCoordinator.Default.launchSerializedWork(
            routeKey = sandboxId.routeKey,
        ) {
            IncognitoDataCleaner.clearEphemeralDownloadsDir(
                cacheDir = appContainer.appContext.cacheDir,
                storageKey = sandboxId.storageKey,
            )
            BrowserActivityPolicy.clearUninitializedEphemeralSslOverridesWithBarriers(
                sandboxId = sandboxId,
                awaitStartupCleanup = appContainer::awaitStartupEphemeralSslCleanup,
                migrateV2IfNeeded = appContainer.storageV2Migrator::migrateIfNeeded,
                clearForSandbox = appContainer.sslOverrideRepositoryStore::clearForSandbox,
            )
        }
    }

    fun copyUrlToClipboard(url: String) {
        val clipboard = activity.getSystemService(ClipboardManager::class.java) ?: return
        clipboard.setPrimaryClip(ClipData.newPlainText(CLIPBOARD_URL_LABEL, url))
    }

    fun launchSystemShare(url: String, title: String?) {
        val trimmedUrl = url.trim()
        if (!ExternalIntentSanitizer.isAllowedHttpRedirectFallback(trimmedUrl)) {
            BrowserToastStrings.showToast(activity, BrowserToastKey.INVALID_URL)
            return
        }
        val cleanTitle = title?.trim()?.takeIf { it.isNotEmpty() && !it.equals(trimmedUrl, ignoreCase = true) }
        val shareText = if (cleanTitle != null) "$cleanTitle\n$trimmedUrl" else trimmedUrl
        MultiWindowRouter.launchExternalSystemShare(activity, shareText)
    }

    private fun openContentUri(contentUriString: String, mimeType: String) {
        if (!BrowserActivityPolicy.isAllowedContentShareUri(contentUriString)) {
            BrowserToastStrings.showToast(activity, BrowserToastKey.DOWNLOAD_FAILED)
            return
        }
        val uri = contentUriString.trim().toUri()
        val resolvedMime = mimeType.trim().ifEmpty { "*/*" }
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, resolvedMime)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            activity.startActivity(intent)
        } catch (_: ActivityNotFoundException) {
            BrowserToastStrings.displayToast(activity, BrowserR.string.toast_content_viewer_unavailable)
        } catch (_: SecurityException) {
            BrowserToastStrings.showToast(activity, BrowserToastKey.DOWNLOAD_FAILED)
        }
    }

    private fun shareContentUri(contentUriString: String, mimeType: String, filename: String) {
        if (!BrowserActivityPolicy.isAllowedContentShareUri(contentUriString)) {
            BrowserToastStrings.showToast(activity, BrowserToastKey.DOWNLOAD_FAILED)
            return
        }
        val uri = contentUriString.trim().toUri()
        val resolvedMime = mimeType.trim().ifEmpty { "*/*" }
        val cleanTitle = filename.trim()
        val shareIntent = Intent(Intent.ACTION_SEND).apply {
            type = resolvedMime
            putExtra(Intent.EXTRA_STREAM, uri)
            if (cleanTitle.isNotEmpty()) {
                putExtra(Intent.EXTRA_SUBJECT, cleanTitle)
            }
            clipData = ClipData.newUri(activity.contentResolver, cleanTitle.ifEmpty { "file" }, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val chooser = Intent.createChooser(shareIntent, null).apply {
            putExtra(
                Intent.EXTRA_EXCLUDE_COMPONENTS,
                arrayOf<Parcelable>(ComponentName(activity, ShareActivity::class.java)),
            )
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        try {
            activity.startActivity(chooser)
        } catch (_: ActivityNotFoundException) {
            BrowserToastStrings.displayToast(activity, BrowserR.string.toast_content_viewer_unavailable)
        } catch (_: SecurityException) {
            BrowserToastStrings.showToast(activity, BrowserToastKey.DOWNLOAD_FAILED)
        }
    }

    private suspend fun pinShortcut(liteApp: LiteApp) {
        val result = try {
            appContainer.appShortcutsHelper.requestPinShortcut(activity, liteApp)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            PinShortcutResult.Failed(t)
        }
        if (result is PinShortcutResult.Unsupported || result is PinShortcutResult.Failed) {
            Toast.makeText(
                activity,
                ShortcutsR.string.pinned_shortcuts_unsupported,
                Toast.LENGTH_SHORT,
            ).show()
        }
    }

    private fun restartCurrentWindow(activeUrl: String?) {
        val currentState = browserViewModel.state.value
        val restartUrl = BrowserActivityPolicy.resolveRestartWindowUrlUpdate(
            hasSavedLiteApp = currentState.hasSavedLiteApp,
            liteAppKey = currentState.liteAppKey,
            activeUrl = activeUrl,
        )
        val baseIntent = activity.intent?.let(::Intent) ?: Intent(activity, activity::class.java)
        val restartIntent = baseIntent.apply {
            component = ComponentName(activity, activity::class.java)
            putExtra(LaunchIntentExtras.EXTRA_DESTINATION, BrowserDestination.WEB.wireValue)
            if (restartUrl != null) {
                data = restartUrl.toUri()
                putExtra(LaunchIntentExtras.EXTRA_URL, restartUrl)
                removeExtra(LaunchIntentExtras.EXTRA_PAGE)
            }
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_NEW_DOCUMENT or
                    Intent.FLAG_ACTIVITY_MULTIPLE_TASK,
            )
        }
        activity.startActivity(restartIntent)
        onMarkRestartingWindow()
        activity.finishOwnTaskOnly()
    }

    private fun launchAdminDestination(destination: AdminDestination) {
        val spec = BrowserActivityPolicy.resolveAdminLaunchSpec(destination)
        activity.startActivity(
            Intent(activity, spec.targetClass).apply {
                action = spec.action
                putExtra(spec.destinationExtraKey, spec.destinationWireValue)
            },
        )
    }

    private companion object {
        const val CLIPBOARD_URL_LABEL: String = "URL"
    }
}
