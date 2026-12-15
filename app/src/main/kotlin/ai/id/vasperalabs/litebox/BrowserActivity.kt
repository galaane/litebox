package ai.id.vasperalabs.litebox

import android.app.ActivityManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.os.Build
import android.os.Bundle
import android.view.KeyEvent
import android.view.View
import android.widget.FrameLayout
import androidx.activity.ComponentActivity
import androidx.activity.OnBackPressedCallback
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.annotation.StringRes
import androidx.annotation.VisibleForTesting
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.res.stringResource
import androidx.core.content.ContextCompat
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.GravityCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.core.view.isVisible
import androidx.drawerlayout.widget.DrawerLayout
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.compose.rememberNavController
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout
import androidx.webkit.WebViewFeature
import ai.id.vasperalabs.litebox.browser.AndroidBiometricAuthPort
import ai.id.vasperalabs.litebox.browser.AndroidBiometricLockSink
import ai.id.vasperalabs.litebox.browser.AndroidBrowserWebViewSink
import ai.id.vasperalabs.litebox.browser.AndroidFullScreenContainerPort
import ai.id.vasperalabs.litebox.browser.AndroidManagedWebViewPort
import ai.id.vasperalabs.litebox.browser.AndroidPopupContainerPort
import ai.id.vasperalabs.litebox.browser.AndroidSandboxAuthSessionPort
import ai.id.vasperalabs.litebox.browser.AndroidWindowSecureFlagPort
import ai.id.vasperalabs.litebox.browser.BrowserActivityEffectsHandler
import ai.id.vasperalabs.litebox.browser.BrowserActivityPolicy
import ai.id.vasperalabs.litebox.browser.BrowserBiometricCoordinator
import ai.id.vasperalabs.litebox.browser.BrowserToastStrings
import ai.id.vasperalabs.litebox.browser.BrowserWebViewCoordinator
import ai.id.vasperalabs.litebox.browser.FileChooserPort
import ai.id.vasperalabs.litebox.browser.ProxyBarrierCoordinator
import ai.id.vasperalabs.litebox.browser.SecuritySettingsLauncherPort
import ai.id.vasperalabs.litebox.core.database.DatabaseFactory
import ai.id.vasperalabs.litebox.core.model.DayNightMode
import ai.id.vasperalabs.litebox.core.model.ReaderColorTheme
import ai.id.vasperalabs.litebox.core.model.Sandbox
import ai.id.vasperalabs.litebox.core.model.SandboxId
import ai.id.vasperalabs.litebox.core.model.SandboxPolicy
import ai.id.vasperalabs.litebox.core.model.SandboxPolicyValidator
import ai.id.vasperalabs.litebox.core.model.SandboxProxyConfig
import ai.id.vasperalabs.litebox.core.model.ToolbarPosition
import ai.id.vasperalabs.litebox.core.rustbridge.ProcessGuard
import ai.id.vasperalabs.litebox.core.rustbridge.RustCoreBridge
import ai.id.vasperalabs.litebox.core.ui.LocalInWindowModalBackEnabled
import ai.id.vasperalabs.litebox.core.ui.icons.MonogramBitmapRenderer
import ai.id.vasperalabs.litebox.core.ui.theme.LiteBoxTheme
import ai.id.vasperalabs.litebox.core.ui.theme.ReaderColorPalette
import ai.id.vasperalabs.litebox.core.webview.CoreWebView
import ai.id.vasperalabs.litebox.core.webview.CoreWebViewConfig
import ai.id.vasperalabs.litebox.core.webview.EphemeralCleanupCoordinator
import ai.id.vasperalabs.litebox.core.webview.IncognitoDataCleaner
import ai.id.vasperalabs.litebox.core.webview.RuntimePermissionRequester
import ai.id.vasperalabs.litebox.core.webview.SslOverrideRepository
import ai.id.vasperalabs.litebox.core.webview.WebViewDependencies
import ai.id.vasperalabs.litebox.core.webview.WebViewProfileRegistry
import ai.id.vasperalabs.litebox.core.webview.WebViewProfileStoreOps
import ai.id.vasperalabs.litebox.di.LiteBoxAppContainer
import ai.id.vasperalabs.litebox.di.viewModelFactory
import ai.id.vasperalabs.litebox.feature.browser.BrowserDialogState
import ai.id.vasperalabs.litebox.feature.browser.BrowserEvent
import ai.id.vasperalabs.litebox.feature.browser.BrowserLaunchParams
import ai.id.vasperalabs.litebox.feature.browser.BrowserLaunchParamsParser
import ai.id.vasperalabs.litebox.feature.browser.BrowserToastKey
import ai.id.vasperalabs.litebox.feature.browser.BrowserUiState
import ai.id.vasperalabs.litebox.feature.browser.BrowserViewModel
import ai.id.vasperalabs.litebox.feature.browser.WebSurfaceUiState
import ai.id.vasperalabs.litebox.feature.browser.WebViewTarget
import ai.id.vasperalabs.litebox.feature.browser.navigation.BrowserRoute
import ai.id.vasperalabs.litebox.feature.browser.reader.ReaderViewModel
import ai.id.vasperalabs.litebox.feature.browser.settings.EndpointTester
import ai.id.vasperalabs.litebox.feature.browser.settings.LiteAppSettingsViewModel
import ai.id.vasperalabs.litebox.feature.browser.settings.SettingsToastKey
import ai.id.vasperalabs.litebox.feature.browser.ui.BookmarksDrawer
import ai.id.vasperalabs.litebox.feature.browser.ui.BrowserDialogHost
import ai.id.vasperalabs.litebox.feature.browser.ui.BrowserNavContainer
import ai.id.vasperalabs.litebox.feature.browser.ui.BrowserProgressBar
import ai.id.vasperalabs.litebox.feature.browser.ui.FindInPageBar
import ai.id.vasperalabs.litebox.feature.browser.ui.QuickSettingsDrawer
import ai.id.vasperalabs.litebox.icons.IconPngDecoder
import ai.id.vasperalabs.litebox.routing.SandboxBiometricAuthenticator
import ai.id.vasperalabs.litebox.routing.StartupPolicySnapshotStore
import ai.id.vasperalabs.litebox.ui.SandboxLockShieldOverlay
import ai.id.vasperalabs.litebox.workers.SyncOutcome
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Multi-process Lite-App and browsing host integrating `DrawerLayout` drawers, persistent
 * `screen_browser.xml` (`CoreWebView` main + popup), Compose `NavHost`, and 8-tier Back priority.
 */
open class BrowserActivity : ComponentActivity() {
    protected open val isIncognitoActivity: Boolean = false

    private lateinit var appContainer: LiteBoxAppContainer
    private lateinit var biometricCoordinator: BrowserBiometricCoordinator
    private lateinit var webViewCoordinator: BrowserWebViewCoordinator<WebViewDependencies>
    private lateinit var effectsHandler: BrowserActivityEffectsHandler

    private val isIncognitoProcess: Boolean
        get() = isIncognitoActivity || appContainer.processSandbox == Sandbox.INCOGNITO

    private val browserViewModel: BrowserViewModel by viewModels {
        viewModelFactory {
            BrowserViewModel(
                liteAppRepository = appContainer.liteAppRepository,
                prefsRepository = appContainer.prefsRepository,
                userScriptDiskStore = appContainer.userScriptDiskStore,
                httpFetcher = appContainer.httpFetcher,
                filesDir = appContainer.appContext.filesDir,
                isIncognitoProcess = isIncognitoProcess,
                processSandbox = if (isIncognitoProcess) Sandbox.INCOGNITO else appContainer.processSandbox,
                effectiveTldPlusOneFn = { host ->
                    runCatching { RustCoreBridge.effectiveTldPlusOne(appContainer.appContext, host) }.getOrNull()
                },
                userAgentPresetRepository = appContainer.userAgentPresetRepository,
                seedBundledUserAgentsIfEmptyFn = appContainer::seedBundledUserAgentsIfEmpty,
                sandboxPolicyRepository = appContainer.sandboxPolicyRepository,
                supportsMultiProfileFn = {
                    runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) }.getOrDefault(false)
                },
                evaluateForegroundUnlockFn = appContainer.sandboxAuthSessionManager::recordForegrounded,
            )
        }
    }

    private val readerViewModel: ReaderViewModel by viewModels {
        viewModelFactory {
            ReaderViewModel(
                prefsRepository = appContainer.prefsRepository,
                httpFetcher = appContainer.httpFetcher,
                filesDir = appContainer.appContext.filesDir,
                isIncognito = isIncognitoProcess,
                onDownloadBundledFonts = {
                    downloadBundledFontsGuarded(isIncognito = isIncognitoProcess) {
                        appContainer.assetDownloadCoordinator.downloadAssets(
                            bundledAssetPath = FONT_BUNDLE_ASSET_PATH,
                        )
                    }
                },
                resolveUserAgentFn = { url ->
                    appContainer.endpointUserAgentResolver.resolveForUrl(
                        url = url,
                        baseSettings = browserViewModel.state.value.settings,
                    )
                },
            )
        }
    }

    private val iconPngDecoder: IconPngDecoder by lazy(LazyThreadSafetyMode.NONE) {
        IconPngDecoder(
            context = appContainer.appContext,
            imageLoader = appContainer.imageLoader,
        )
    }

    private val liteAppSettingsViewModel: LiteAppSettingsViewModel by viewModels {
        viewModelFactory {
            LiteAppSettingsViewModel(
                liteAppRepository = appContainer.liteAppRepository,
                userAgentPresetRepository = appContainer.userAgentPresetRepository,
                blockListRepository = appContainer.blockListRepository,
                prefsRepository = appContainer.prefsRepository,
                httpFetcher = appContainer.httpFetcher,
                endpointTester = EndpointTester(
                    httpFetcher = appContainer.httpFetcher,
                    monitorUserAgentProvider = appContainer::resolveMonitorUserAgent,
                ),
                filesDir = appContainer.appContext.filesDir,
                isIncognitoProcess = isIncognitoProcess,
                chromeMajorVersionProvider = appContainer::resolveChromeMajorVersion,
                resolveUserAgentFn = { major, value, desktop ->
                    RustCoreBridge.resolveUserAgent(major, value, desktop)
                },
                parseHostsTextFn = { rawHostsText ->
                    RustCoreBridge.parseHostsText(appContainer.appContext, rawHostsText)
                },
                seedBundledUserAgentsIfEmptyFn = appContainer::seedBundledUserAgentsIfEmpty,
                seedBundledBlockListsIfEmptyFn = appContainer::seedBundledBlockListsIfEmpty,
                ensureContentBlockerHydratedFn = { appContainer.contentBlockerHydrator.ensureHydrated() },
                reloadContentBlockerEngineFn = { appContainer.contentBlockerHydrator.reloadFromDatabase() },
                blockedHostCountFn = {
                    withContext(Dispatchers.IO) {
                        RustCoreBridge.blockedHostCount(appContainer.appContext).toLong()
                    }
                },
                syncContentBlockersFn = {
                    syncOutcomeToResult(appContainer.contentBlockerSyncCoordinator.sync(force = true))
                },
                fetchFaviconPngFn = { url -> iconPngDecoder.fetchRemoteIconPng(url) },
                downloadBundledFontsFn = {
                    downloadBundledFontsGuarded(isIncognito = isIncognitoProcess) {
                        appContainer.assetDownloadCoordinator.downloadAssets(
                            bundledAssetPath = FONT_BUNDLE_ASSET_PATH,
                        )
                    }
                },
                resolveEndpointUserAgentFn = appContainer.endpointUserAgentResolver::resolveForUrl,
                domainUserAgentRuleRepository = appContainer.domainUserAgentRuleRepository,
                sandboxPolicyRepository = appContainer.sandboxPolicyRepository,
                supportsMultiProfileFn = {
                    runCatching { WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE) }.getOrDefault(false)
                },
                ensureMigratedFn = { appContainer.storageV2Migrator.migrateIfNeeded() },
            )
        }
    }

    private lateinit var drawerLayout: DrawerLayout
    private lateinit var navHostComposeView: ComposeView
    private lateinit var quickSettingsComposeView: ComposeView
    private lateinit var leftNavComposeView: ComposeView
    private lateinit var dialogHostComposeView: ComposeView
    private lateinit var lockShieldComposeView: ComposeView

    private lateinit var webContainerView: View
    private lateinit var swipeRefreshLayout: SwipeRefreshLayout
    private lateinit var mainCoreWebView: CoreWebView
    private lateinit var popupContainer: View
    private lateinit var popupInfobar: View
    private lateinit var popupCoreWebView: CoreWebView
    private lateinit var fullScreenContainer: FrameLayout
    private lateinit var searchToolbarComposeView: ComposeView
    private lateinit var progressComposeView: ComposeView

    private var lastImmersiveFullscreen: Boolean? = null
    private var isActivityResumed: Boolean = false
    private var registeredHostSandboxKey: String? = null
    private var isRestartingWindow: Boolean = false

    private var proxyBarrierCoordinator: ProxyBarrierCoordinator? = null
    private var resumeRefreshJob: Job? = null
    private var resumePendingUrlJob: Job? = null
    private var hostStartCoveredCurrentResume: Boolean = false

    private var pendingRuntimePermissionCallback: ((Boolean) -> Unit)? = null
    private var iconDecodeJob: Job? = null
    private val navCommands = Channel<NavCommand>(Channel.UNLIMITED)

    private val requestPermissionsLauncher =
        registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { results ->
            if (::biometricCoordinator.isInitialized) {
                biometricCoordinator.setPermissionPromptInFlight(false, browserViewModel.state.value)
            }
            val callback = pendingRuntimePermissionCallback
            pendingRuntimePermissionCallback = null
            val allGranted = results.isNotEmpty() && results.values.all { it }
            callback?.invoke(allGranted)
        }

    private val fileChooserLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
            if (::webViewCoordinator.isInitialized) {
                webViewCoordinator.onFileChooserActivityResult(result.resultCode, result.data)
            }
        }

    private val pickIconImageLauncher =
        registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
            if (::biometricCoordinator.isInitialized) {
                biometricCoordinator.setIconPickerInFlight(false, browserViewModel.state.value)
            }
            if (uri == null) return@registerForActivityResult
            if (isIncognitoProcess) {
                liteAppSettingsViewModel.onIconPickFailed()
                return@registerForActivityResult
            }
            iconDecodeJob?.cancel()
            iconDecodeJob = lifecycleScope.launch {
                val pngBytes = iconPngDecoder.decodeToBoundedPng(uri).getOrNull()
                if (pngBytes != null) {
                    liteAppSettingsViewModel.onIconPngBytesPicked(pngBytes)
                } else {
                    liteAppSettingsViewModel.onIconPickFailed()
                }
            }
        }

    private val securitySettingsLauncher =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { _ ->
            if (::biometricCoordinator.isInitialized && ::appContainer.isInitialized) {
                biometricCoordinator.onSecuritySettingsResult(browserViewModel.state.value)
            }
        }

    private val runtimePermissionRequester = object : RuntimePermissionRequester {
        override fun requestRuntimePermissions(
            permissions: List<String>,
            onResult: (granted: Boolean) -> Unit,
        ) {
            if (permissions.isEmpty()) {
                onResult(true)
                return
            }
            val alreadyGranted = permissions.all { permission ->
                ContextCompat.checkSelfPermission(this@BrowserActivity, permission) == PackageManager.PERMISSION_GRANTED
            }
            if (alreadyGranted) {
                onResult(true)
                return
            }
            pendingRuntimePermissionCallback?.invoke(false)
            pendingRuntimePermissionCallback = onResult
            if (::biometricCoordinator.isInitialized) {
                biometricCoordinator.setPermissionPromptInFlight(true, browserViewModel.state.value)
            }
            try {
                requestPermissionsLauncher.launch(permissions.toTypedArray())
            } catch (_: Throwable) {
                if (::biometricCoordinator.isInitialized) {
                    biometricCoordinator.setPermissionPromptInFlight(false, browserViewModel.state.value)
                }
                pendingRuntimePermissionCallback = null
                onResult(false)
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        if (ProcessGuard.isCurrentProcessPhoenix()) {
            finish()
            return
        }

        enableEdgeToEdge()
        val container = (application as? LiteBoxApplication)?.appContainer ?: run {
            finish()
            return
        }
        appContainer = container

        val initialLaunchParams = BrowserLaunchParamsParser.parse(intent)
        val hasLiteBoxDb = getDatabasePath(DatabaseFactory.LITEBOX_DB_NAME).exists()
        val startupSnapshot = if (hasLiteBoxDb) StartupPolicySnapshotStore.readOrNull(filesDir) else null
        val resolvedSandboxId = resolveInitialSandboxId(
            isIncognitoProcess = isIncognitoProcess,
            processSandbox = appContainer.processSandbox,
            params = initialLaunchParams,
            lookupLiteAppSandbox = { key ->
                when {
                    startupSnapshot != null -> startupSnapshot.sandboxForLiteApp(key)
                    !hasLiteBoxDb -> null
                    else -> lookupLiteAppSandboxSync(key)
                }
            },
        )
        val resolvedPolicySnapshot = when {
            startupSnapshot != null -> startupSnapshot.policyFor(resolvedSandboxId)
            !hasLiteBoxDb -> SandboxPolicyValidator.normalizePolicy(SandboxPolicy(sandboxId = resolvedSandboxId))
            else -> readInitialPolicySync(resolvedSandboxId)
        }
        val resolvedCustomProfileSnapshot = when {
            resolvedSandboxId !is SandboxId.CustomProfile -> null
            startupSnapshot != null -> startupSnapshot.customProfileFor(resolvedSandboxId)
            !hasLiteBoxDb -> null
            else -> readInitialCustomProfileSync(resolvedSandboxId)
        }

        val canRestoreSavedWebState = !isIncognitoProcess && !resolvedPolicySnapshot.ephemeral
        val savedWebState = if (savedInstanceState != null && canRestoreSavedWebState) {
            savedInstanceState.getBundle(KEY_SAVED_WEBVIEW_STATE)
        } else {
            null
        }
        val restoredUrl = if (savedInstanceState != null && canRestoreSavedWebState) {
            savedInstanceState.getString(KEY_SAVED_ACTIVE_URL)?.trim()?.takeIf { it.isNotEmpty() }
        } else {
            null
        }

        biometricCoordinator = BrowserBiometricCoordinator(
            appName = getString(R.string.app_name),
            lockTitle = getString(R.string.sandbox_lock_title),
            subtitleFormatter = { label -> getString(R.string.biometric_prompt_subtitle, label) },
            biometricAuth = AndroidBiometricAuthPort(SandboxBiometricAuthenticator(this)),
            windowSecureFlag = AndroidWindowSecureFlagPort(window),
            securitySettingsLauncher = object : SecuritySettingsLauncherPort {
                override fun launchSecuritySettings() {
                    securitySettingsLauncher.launch(SandboxBiometricAuthenticator.buildSecuritySettingsIntent())
                }
            },
            authSession = AndroidSandboxAuthSessionPort(appContainer.sandboxAuthSessionManager),
            lockSink = AndroidBiometricLockSink(browserViewModel),
        )
        biometricCoordinator.initializeOnCreate(
            sandboxId = resolvedSandboxId,
            policySnapshot = resolvedPolicySnapshot,
            customProfileSnapshot = resolvedCustomProfileSnapshot,
        )

        val routeKey = resolvedSandboxId.routeKey
        registeredHostSandboxKey = routeKey
        incrementHostCountFor(routeKey)

        proxyBarrierCoordinator = ai.id.vasperalabs.litebox.browser.ProxyBarrierCoordinator(
            scope = lifecycleScope,
            applyFn = { targetSandboxId, targetProxy ->
                appContainer.sandboxProxyController.applyPolicyProxy(
                    sandboxId = targetSandboxId,
                    proxy = targetProxy,
                )
            },
            initialCompleted = appContainer.processSandbox == Sandbox.DEFAULT,
        )

        if (appContainer.processSandbox != Sandbox.DEFAULT) {
            appContainer.containerScope.launch {
                appContainer.contentBlockerHydrator.ensureHydrated().fold(onSuccess = {}, onFailure = {})
            }
            proxyBarrierCoordinator?.startInitial(
                sandboxId = resolvedSandboxId,
                proxy = resolvedPolicySnapshot.proxy,
            )
        }

        setContentView(R.layout.activity_browser)
        bindActivityViews()
        configureComposeViewStrategies()
        lockShieldComposeView.isVisible = biometricCoordinator.initialOverlayLocked
        webContainerView.visibility = if (biometricCoordinator.initialOverlayLocked) View.INVISIBLE else View.VISIBLE

        webViewCoordinator = BrowserWebViewCoordinator(
            isIncognitoProcess = isIncognitoProcess,
            isDebugBuild = BuildConfig.DEBUG,
            mainWebView = AndroidManagedWebViewPort(mainCoreWebView) { popupCoreWebView },
            popupWebView = AndroidManagedWebViewPort(popupCoreWebView) { popupCoreWebView },
            fullScreenContainer = AndroidFullScreenContainerPort(fullScreenContainer),
            popupContainer = AndroidPopupContainerPort(popupContainer),
            fileChooserPort = object : FileChooserPort {
                override fun launch(request: Any) {
                    fileChooserLauncher.launch(request as Intent)
                }
            },
            createDependencies = { sandboxId, isEphemeral ->
                appContainer.webViewDependenciesFactory.createForSandbox(
                    sandboxId = sandboxId,
                    incognito = isIncognitoProcess,
                    isEphemeralContainer = isEphemeral,
                    runtimePermissionRequester = runtimePermissionRequester,
                )
            },
            sink = AndroidBrowserWebViewSink(
                activity = this,
                scope = lifecycleScope,
                appContainer = appContainer,
                browserViewModel = browserViewModel,
                biometricCoordinator = biometricCoordinator,
                effectsHandlerProvider = { effectsHandler },
            ),
        )
        webViewCoordinator.setPendingRestoredState(savedWebState, restoredUrl)
        webViewCoordinator.initSharedDependencies(
            sandboxId = resolvedSandboxId,
            isEphemeral = isIncognitoProcess || resolvedPolicySnapshot.ephemeral,
        )

        effectsHandler = BrowserActivityEffectsHandler(
            activity = this,
            appContainer = appContainer,
            isIncognitoProcess = isIncognitoProcess,
            browserViewModel = browserViewModel,
            readerViewModel = readerViewModel,
            liteAppSettingsViewModel = liteAppSettingsViewModel,
            webViewCoordinator = webViewCoordinator,
            biometricCoordinator = biometricCoordinator,
            awaitProxyStartupBarrier = ::awaitProxyStartupBarrier,
            awaitWebViewDependenciesReady = ::awaitWebViewDependenciesReady,
            awaitEphemeralCleanupBeforeMainInit = ::awaitEphemeralCleanupBeforeMainInit,
            closeDrawers = { drawerLayout.closeDrawers() },
            openStartDrawerIfAllowed = ::openStartDrawerIfAllowed,
            onNavigateToRoute = { route -> navCommands.trySend(NavCommand.NavigateTo(route)) },
            onPopBackStack = { navCommands.trySend(NavCommand.PopBackStack) },
            onPopToWebRoute = { navCommands.trySend(NavCommand.PopToWebRoute) },
            launchIconPicker = { pickIconImageLauncher.launch(ICON_PICKER_MIME_TYPE) },
            onMarkRestartingWindow = { isRestartingWindow = true },
        )

        wireWebContainerInteractions()
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() {
                    handleBrowserBack()
                }
            },
        )

        bindComposeViews()
        collectViewModelUpdates()
        val effectiveLaunchParams = resolveLaunchParamsForCreate(
            initialLaunchParams = initialLaunchParams,
            canRestoreSavedWebState = canRestoreSavedWebState,
            pendingRestoredUrl = restoredUrl,
        )
        browserViewModel.initialize(effectiveLaunchParams)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        if (!::appContainer.isInitialized) return
        val state = browserViewModel.state.value
        val effectiveEphemeral = if (state.isInitialized) {
            state.sandboxPolicy.ephemeral
        } else {
            biometricCoordinator.initialPolicySnapshot.ephemeral
        }
        if (!isIncognitoProcess && !effectiveEphemeral) {
            if (webViewCoordinator.mainWebViewInitialized) {
                val webBundle = Bundle()
                if (webViewCoordinator.saveMainWebViewStateInto(webBundle)) {
                    outState.putBundle(KEY_SAVED_WEBVIEW_STATE, webBundle)
                }
            }
            val activeUrl = if (state.isInitialized) {
                state.main.url.trim().takeIf { it.isNotEmpty() }
            } else {
                null
            }
            if (activeUrl != null) {
                outState.putString(KEY_SAVED_ACTIVE_URL, activeUrl)
            }
        }
    }

    override fun onStart() {
        if (::biometricCoordinator.isInitialized && ::appContainer.isInitialized) {
            biometricCoordinator.prepareForHostStart(browserViewModel.state.value.isInitialized)
        }
        super.onStart()
        if (!::appContainer.isInitialized) return
        hostStartCoveredCurrentResume = true
        val state = browserViewModel.state.value
        biometricCoordinator.onHostStart(state)
        val needsWebRestore = state.isInitialized &&
            !webViewCoordinator.mainWebViewInitialized &&
            state.currentRoute is BrowserRoute.Web
        browserViewModel.onHostStart(needsWebRestore = needsWebRestore)
        val key = state.liteAppKey
        if (state.currentRoute.isSettingsRoute && state.canPersistSettings && !key.isNullOrBlank()) {
            liteAppSettingsViewModel.refreshOnHostStart(
                liteAppKey = key,
                discoveredPageMetadata = state.discoveredPageMetadata,
                activePageUrl = state.main.url.takeIf { it.isNotBlank() },
            )
        }
    }

    override fun onResume() {
        super.onResume()
        if (!::appContainer.isInitialized) return
        isActivityResumed = true
        recordSandboxActivityIfTrackable()
        val state = browserViewModel.state.value
        val locked = biometricCoordinator.isEffectivelyLocked(state)
        webViewCoordinator.syncWebViewHostLifecycle(
            isActivityResumed = true,
            isOnWebRoute = state.currentRoute is BrowserRoute.Web,
            effectiveLocked = locked,
        )
        resumeRefreshJob?.cancel()
        resumeRefreshJob = lifecycleScope.launch {
            try {
                appContainer.webViewDependenciesFactory.refreshTrackingEnabled()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Non-fatal refresh failure preserves cached tracking/search values.
            }
        }
        resumePendingUrlJob?.cancel()
        resumePendingUrlJob = null
        if (shouldConsumePendingUrlOnResume(
                coveredByHostStart = hostStartCoveredCurrentResume,
                isInitialized = state.isInitialized,
            ) && !state.liteAppKey.isNullOrBlank()
        ) {
            resumePendingUrlJob = lifecycleScope.launch {
                awaitWebViewDependenciesReady()
                browserViewModel.onHostResumeWithoutStart()
            }
        }
        lifecycleScope.launch {
            try {
                appContainer.contentBlockerHydrator.refreshSnapshotIfStale()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Non-fatal mmap reload failure preserves already-mapped blocker snapshot.
            }
            val current = browserViewModel.state.value
            if (current.isInitialized) {
                try {
                    proxyBarrierCoordinator?.awaitBarrier(
                        sandboxId = current.sandboxId,
                        targetProxy = current.sandboxPolicy.proxy,
                    )
                } catch (ce: CancellationException) {
                    throw ce
                } catch (_: Throwable) {
                    // ProxyController handles fail-closed state internally.
                }
            }
        }
    }

    override fun onPause() {
        hostStartCoveredCurrentResume = false
        resumePendingUrlJob?.cancel()
        resumePendingUrlJob = null
        isActivityResumed = false
        if (::appContainer.isInitialized) {
            recordSandboxActivityIfTrackable()
            webViewCoordinator.onHostPause()
        }
        super.onPause()
    }

    override fun onStop() {
        hostStartCoveredCurrentResume = false
        if (::appContainer.isInitialized) {
            biometricCoordinator.onHostStop(
                state = browserViewModel.state.value,
                isChangingConfigurations = isChangingConfigurations,
            )
        }
        super.onStop()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!::appContainer.isInitialized) return
        browserViewModel.onNewLaunchParams(BrowserLaunchParamsParser.parse(intent))
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        if (!::appContainer.isInitialized) return
        webViewCoordinator.onConfigurationChanged(browserViewModel.state.value)
    }

    override fun onKeyLongPress(keyCode: Int, event: KeyEvent?): Boolean {
        if (keyCode == KeyEvent.KEYCODE_BACK && ::appContainer.isInitialized) {
            openStartDrawerIfAllowed()
            return true
        }
        return super.onKeyLongPress(keyCode, event)
    }

    override fun onDestroy() {
        if (::biometricCoordinator.isInitialized) {
            biometricCoordinator.clearOnDestroy(
                state = if (::appContainer.isInitialized) browserViewModel.state.value else null,
            )
        }
        pendingRuntimePermissionCallback?.invoke(false)
        pendingRuntimePermissionCallback = null
        if (::webViewCoordinator.isInitialized) {
            webViewCoordinator.clearPendingFileChooser()
        }
        iconDecodeJob?.cancel()
        iconDecodeJob = null
        proxyBarrierCoordinator?.cancel()
        proxyBarrierCoordinator = null
        resumeRefreshJob?.cancel()
        resumeRefreshJob = null
        resumePendingUrlJob?.cancel()
        resumePendingUrlJob = null
        navCommands.close()

        val sandboxKey = registeredHostSandboxKey
        val remainingActiveHostsForSandbox = if (sandboxKey != null) {
            registeredHostSandboxKey = null
            decrementHostCountFor(sandboxKey)
        } else {
            0
        }

        if (::appContainer.isInitialized) {
            val state = browserViewModel.state.value
            val effectiveSandboxId = if (state.isInitialized) {
                state.sandboxId
            } else {
                biometricCoordinator.initialSandboxId
            }
            val effectiveEphemeralPolicy = if (state.isInitialized) {
                state.sandboxPolicy.ephemeral
            } else {
                biometricCoordinator.initialPolicySnapshot.ephemeral
            }
            val clearIncognitoStorage = shouldClearIncognitoStorageOnDestroy(
                isIncognitoProcess = isIncognitoProcess,
                remainingActiveHosts = remainingActiveHostsForSandbox,
                isRestartingWindow = isRestartingWindow,
                isChangingConfigurations = isChangingConfigurations,
            )
            val clearEphemeralStorage = shouldClearEphemeralStorageOnDestroy(
                isIncognitoProcess = isIncognitoProcess,
                isEphemeralPolicy = effectiveEphemeralPolicy,
                remainingActiveHosts = remainingActiveHostsForSandbox,
                isRestartingWindow = isRestartingWindow,
                isChangingConfigurations = isChangingConfigurations,
            )
            if (!isChangingConfigurations && !isRestartingWindow) {
                appContainer.sandboxAuthSessionManager.onHostClosed(
                    sandboxId = effectiveSandboxId,
                    remainingHostsForSandbox = remainingActiveHostsForSandbox,
                )
            }
            browserViewModel.clearPendingHandlers()
            webViewCoordinator.destroyAllOnActivityDestroy(
                effectiveSandboxId = effectiveSandboxId,
                clearIncognitoStorage = clearIncognitoStorage,
                clearEphemeralStorage = clearEphemeralStorage,
                isContainerStillInactive = { activeHostCountFor(effectiveSandboxId) <= 0 },
            )
        }
        super.onDestroy()
    }

    private fun bindActivityViews() {
        drawerLayout = findViewById(R.id.browser_drawer_container)
        navHostComposeView = findViewById(R.id.browser_nav_host_compose_view)
        quickSettingsComposeView = findViewById(R.id.browser_quick_settings_compose_view)
        leftNavComposeView = findViewById(R.id.browser_left_nav_compose_view)
        dialogHostComposeView = findViewById(R.id.compose_dialog_host)
        lockShieldComposeView = findViewById(R.id.browser_lock_shield_compose_view)

        webContainerView = layoutInflater.inflate(R.layout.screen_browser, drawerLayout, false)
        swipeRefreshLayout = webContainerView.findViewById(R.id.browser_swipe_refresh)
        mainCoreWebView = webContainerView.findViewById(R.id.browser_main_web_view)
        popupContainer = webContainerView.findViewById(R.id.browser_popup_container)
        popupInfobar = webContainerView.findViewById(R.id.browser_popup_infobar)
        popupCoreWebView = webContainerView.findViewById(R.id.browser_popup_web_view)
        fullScreenContainer = webContainerView.findViewById(R.id.browser_full_screen_view_container)
        searchToolbarComposeView = webContainerView.findViewById(R.id.browser_search_toolbar)
        progressComposeView = webContainerView.findViewById(R.id.browser_progress_compose_view)
    }

    private fun configureComposeViewStrategies() {
        val strategy = ViewCompositionStrategy.DisposeOnViewTreeLifecycleDestroyed
        navHostComposeView.setViewCompositionStrategy(strategy)
        quickSettingsComposeView.setViewCompositionStrategy(strategy)
        leftNavComposeView.setViewCompositionStrategy(strategy)
        dialogHostComposeView.setViewCompositionStrategy(strategy)
        lockShieldComposeView.setViewCompositionStrategy(strategy)
        searchToolbarComposeView.setViewCompositionStrategy(strategy)
        progressComposeView.setViewCompositionStrategy(strategy)
    }

    private fun wireWebContainerInteractions() {
        swipeRefreshLayout.setOnChildScrollUpCallback { _, _ ->
            webViewCoordinator.activeSlot().getWebViewScrollY() > 0
        }
        swipeRefreshLayout.setOnRefreshListener {
            swipeRefreshLayout.isRefreshing = false
            browserViewModel.onEvent(BrowserEvent.Reload)
        }
        popupInfobar.setOnClickListener {
            browserViewModel.onEvent(BrowserEvent.ClosePopup)
        }
    }

    private fun bindComposeViews() {
        navHostComposeView.setContent {
            val browserSlice = remember {
                browserViewModel.state.prepareSlice { it.withoutNavHostVolatileFields() }
            }
            val browserState by browserSlice.flow.collectAsStateWithLifecycle(
                initialValue = browserSlice.initial,
            )
            val navController = rememberNavController()

            val isSettingsRoute = browserState.currentRoute.isSettingsRoute
            val isReaderRoute = browserState.currentRoute is BrowserRoute.Reader
            val readerThemeSlice = remember(isReaderRoute) {
                if (isReaderRoute) {
                    readerViewModel.state.prepareSlice { it.colorTheme }
                } else {
                    FlowSlice(emptyFlow(), ReaderColorTheme.entries.first())
                }
            }
            val readerColorTheme by readerThemeSlice.flow.collectAsStateWithLifecycle(
                initialValue = readerThemeSlice.initial,
            )
            var wasInSettings by remember { mutableStateOf(false) }
            var lastBoundLiteAppKey by remember { mutableStateOf<String?>(null) }

            LaunchedEffect(
                isSettingsRoute,
                browserState.canPersistSettings,
                browserState.liteAppKey,
            ) {
                val key = browserState.liteAppKey
                if (!isSettingsRoute || !browserState.canPersistSettings || key.isNullOrBlank()) {
                    wasInSettings = false
                    return@LaunchedEffect
                }
                val enteringSettings = !wasInSettings
                val keyChanged = lastBoundLiteAppKey != key
                if (enteringSettings || keyChanged) {
                    wasInSettings = true
                    lastBoundLiteAppKey = key
                    liteAppSettingsViewModel.bindLiteApp(
                        liteAppKey = key,
                        discoveredPageMetadata = browserState.discoveredPageMetadata,
                        activePageUrl = browserState.main.url.takeIf { it.isNotBlank() },
                        forceReload = true,
                    )
                }
            }

            LaunchedEffect(navController) {
                for (command in navCommands) {
                    when (command) {
                        is NavCommand.NavigateTo -> navController.navigate(command.route) {
                            launchSingleTop = true
                        }
                        NavCommand.PopBackStack -> navController.popBackStack()
                        NavCommand.PopToWebRoute -> navController.popBackStack(BrowserRoute.Web, inclusive = false)
                    }
                }
            }

            val effectiveLocked = biometricCoordinator.isEffectivelyLocked(browserState)
            CompositionLocalProvider(LocalInWindowModalBackEnabled provides !effectiveLocked) {
                LiteBoxTheme(dayNightMode = browserState.effectiveDayNightMode) {
                    SyncSystemBarsAndTaskDescription(
                        browserState = browserState,
                        readerColorTheme = readerColorTheme,
                    )
                    Surface(
                        modifier = Modifier.fillMaxSize(),
                        color = MaterialTheme.colorScheme.background,
                    ) {
                        BrowserNavContainer(
                            navController = navController,
                            webContainerView = webContainerView,
                            browserState = browserState,
                            readerStateFlow = readerViewModel.state,
                            onBrowserEvent = browserViewModel::onEvent,
                            onReaderBack = ::handleBrowserBack,
                            onOpenInWebView = { url ->
                                browserViewModel.onEvent(BrowserEvent.OpenReaderLinkInWeb(url))
                            },
                            onShareFromReader = { url, title ->
                                effectsHandler.launchSystemShare(url = url, title = title)
                            },
                            onLinkFromReader = { url ->
                                browserViewModel.onEvent(BrowserEvent.OpenReaderLinkInWeb(url))
                            },
                            onSelectReaderTheme = readerViewModel::selectTheme,
                            onStepReaderZoom = readerViewModel::stepTextZoom,
                            onOpenFontPicker = readerViewModel::openFontPicker,
                            onDismissFontPicker = readerViewModel::dismissFontPicker,
                            onSelectFont = readerViewModel::selectFont,
                            onDownloadBundledFonts = readerViewModel::downloadBundledFonts,
                            onSettingsBack = ::handleBrowserBack,
                            onRouteChanged = browserViewModel::onRouteChanged,
                            settingsStateFlow = liteAppSettingsViewModel.state,
                            onOpenQuickSettings = ::openEndDrawerIfAllowed,
                            onSettingsEvent = liteAppSettingsViewModel::onEvent,
                            onCopyHex = { hex ->
                                effectsHandler.copyUrlToClipboard(hex)
                                BrowserToastStrings.showSettingsToast(
                                    this@BrowserActivity,
                                    SettingsToastKey.HEX_COPIED,
                                    hex,
                                )
                            },
                        )
                    }
                }
            }
        }

        leftNavComposeView.setSlicedThemedContent(
            mapper = { it.toBookmarksDrawerSlice() },
            dayNightModeOf = { it.dayNightMode },
            isInitializedOf = { it.isInitialized },
            isSandboxLockedOf = { it.isSandboxLocked },
        ) { slice, _ ->
            BookmarksDrawer(
                state = slice.uiState,
                onEvent = browserViewModel::onEvent,
            )
        }

        quickSettingsComposeView.setSlicedThemedContent(
            mapper = { it.toQuickSettingsDrawerSlice() },
            dayNightModeOf = { it.dayNightMode },
            isInitializedOf = { it.isInitialized },
            isSandboxLockedOf = { it.isSandboxLocked },
        ) { slice, _ ->
            QuickSettingsDrawer(
                state = slice.uiState,
                onEvent = browserViewModel::onEvent,
            )
        }

        dialogHostComposeView.setSlicedThemedContent(
            mapper = { it.toDialogHostSlice() },
            dayNightModeOf = { it.dayNightMode },
            isInitializedOf = { it.isInitialized },
            isSandboxLockedOf = { it.isSandboxLocked },
        ) { slice, _ ->
            BrowserDialogHost(
                dialog = slice.activeDialog,
                onEvent = browserViewModel::onEvent,
                onBackPressed = ::handleBrowserBack,
            )
        }

        searchToolbarComposeView.setSlicedThemedContent(
            mapper = { it.toFindBarSlice() },
            dayNightModeOf = { it.dayNightMode },
            isInitializedOf = { it.isInitialized },
            isSandboxLockedOf = { it.isSandboxLocked },
        ) { slice, _ ->
            FindInPageBar(
                state = slice.uiState,
                onEvent = browserViewModel::onEvent,
            )
        }

        progressComposeView.setSlicedThemedContent(
            mapper = { it.toProgressBarSlice() },
            dayNightModeOf = { it.dayNightMode },
            isInitializedOf = { it.isInitialized },
            isSandboxLockedOf = { it.isSandboxLocked },
        ) { slice, _ ->
            BrowserProgressBar(
                progress = slice.progress,
                isVisible = slice.isVisible,
            )
        }

        lockShieldComposeView.setSlicedThemedContent(
            mapper = { it.toLockShieldSlice() },
            dayNightModeOf = { it.dayNightMode },
            isInitializedOf = { it.isInitialized },
            isSandboxLockedOf = { it.isSandboxLocked },
        ) { slice, effectiveLocked ->
            if (effectiveLocked) {
                val effectiveSandboxId = if (slice.isInitialized) {
                    slice.sandboxId
                } else {
                    biometricCoordinator.initialSandboxId
                }
                val effectiveCustomProfile = if (slice.isInitialized) {
                    slice.customSandboxProfile
                } else {
                    biometricCoordinator.initialCustomProfileSnapshot
                }
                val effectiveCustomLabel = if (slice.isInitialized && effectiveSandboxId is SandboxId.BuiltIn) {
                    slice.sandboxLabels[effectiveSandboxId.sandbox]
                } else {
                    null
                }
                val effectiveEphemeral = if (slice.isInitialized) {
                    slice.sandboxPolicy.ephemeral || slice.isIncognito
                } else {
                    biometricCoordinator.initialPolicySnapshot.ephemeral || isIncognitoProcess
                }
                val effectiveHasProxy = if (slice.isInitialized) {
                    slice.sandboxPolicy.proxy != null
                } else {
                    biometricCoordinator.initialPolicySnapshot.proxy != null
                }
                val effectiveHardwareUnavailable = if (slice.isInitialized) {
                    slice.isBiometricHardwareUnavailable
                } else {
                    biometricCoordinator.initialOverlayHardwareUnavailable
                }
                SandboxLockShieldOverlay(
                    sandboxId = effectiveSandboxId,
                    customProfile = effectiveCustomProfile,
                    customLabel = effectiveCustomLabel,
                    isEphemeral = effectiveEphemeral,
                    hasProxy = effectiveHasProxy,
                    isHardwareUnavailable = effectiveHardwareUnavailable,
                    onUnlockClick = {
                        if (slice.isInitialized) {
                            browserViewModel.onEvent(BrowserEvent.RequestUnlockSandbox)
                        } else {
                            biometricCoordinator.launchBiometricUnlock(browserViewModel.state.value)
                        }
                    },
                    onOpenSecuritySettings = {
                        biometricCoordinator.openSecuritySettings(browserViewModel.state.value)
                    },
                    onBackPressed = ::handleBrowserBack,
                )
            }
        }
    }

    private inline fun <T> ComposeView.setSlicedThemedContent(
        crossinline mapper: (BrowserUiState) -> T,
        crossinline dayNightModeOf: (T) -> DayNightMode,
        crossinline isInitializedOf: (T) -> Boolean,
        crossinline isSandboxLockedOf: (T) -> Boolean,
        crossinline content: @Composable (slice: T, effectiveLocked: Boolean) -> Unit,
    ) {
        setContent {
            val flowSlice = remember {
                browserViewModel.state.prepareSlice { mapper(it) }
            }
            val slice by flowSlice.flow.collectAsStateWithLifecycle(initialValue = flowSlice.initial)
            val effectiveLocked = resolveEffectiveSandboxLocked(
                isInitialized = isInitializedOf(slice),
                isSandboxLocked = isSandboxLockedOf(slice),
                initialOverlayLocked = biometricCoordinator.initialOverlayLocked,
            )
            CompositionLocalProvider(LocalInWindowModalBackEnabled provides !effectiveLocked) {
                LiteBoxTheme(dayNightMode = dayNightModeOf(slice)) {
                    content(slice, effectiveLocked)
                }
            }
        }
    }

    private class FlowSlice<T>(
        val flow: Flow<T>,
        val initial: T,
    )

    private fun <S, T> StateFlow<S>.prepareSlice(
        transform: (S) -> T,
    ): FlowSlice<T> = FlowSlice(
        flow = map(transform).distinctUntilChanged(),
        initial = transform(value),
    )

    @Immutable
    private data class ProgressBarSlice(
        val dayNightMode: DayNightMode,
        val isInitialized: Boolean,
        val isSandboxLocked: Boolean,
        val progress: Int,
        val isVisible: Boolean,
    )

    @Immutable
    private data class DialogHostSlice(
        val dayNightMode: DayNightMode,
        val isInitialized: Boolean,
        val isSandboxLocked: Boolean,
        val activeDialog: BrowserDialogState?,
    )

    @Immutable
    private data class ThemedBrowserUiSlice(
        val dayNightMode: DayNightMode,
        val isInitialized: Boolean,
        val isSandboxLocked: Boolean,
        val uiState: BrowserUiState,
    )

    @Immutable
    private data class LockShieldSlice(
        val dayNightMode: DayNightMode,
        val isInitialized: Boolean,
        val isSandboxLocked: Boolean,
        val isBiometricHardwareUnavailable: Boolean,
        val isIncognito: Boolean,
        val sandboxId: SandboxId,
        val customSandboxProfile: ai.id.vasperalabs.litebox.core.model.CustomSandboxProfile?,
        val sandboxLabels: Map<Sandbox, String>,
        val sandboxPolicy: SandboxPolicy,
    )

    private fun BrowserUiState.withoutNavHostVolatileFields(): BrowserUiState = copy(
        main = main.copy(progress = 0),
        popup = popup?.copy(progress = 0),
        blockedResourceCount = 0,
        findInPageVisible = false,
        findTarget = WebViewTarget.MAIN,
        findQuery = "",
        findActiveOrdinal = 0,
        findMatchCount = 0,
        findDoneCounting = true,
        bookmarks = emptyList(),
    )

    private fun BrowserUiState.toProgressBarSlice(): ProgressBarSlice = ProgressBarSlice(
        dayNightMode = effectiveDayNightMode,
        isInitialized = isInitialized,
        isSandboxLocked = isSandboxLocked,
        progress = displayedProgress,
        isVisible = !html5Fullscreen && displayedIsLoading && displayedProgress < 100,
    )

    private fun BrowserUiState.toDialogHostSlice(): DialogHostSlice = DialogHostSlice(
        dayNightMode = effectiveDayNightMode,
        isInitialized = isInitialized,
        isSandboxLocked = isSandboxLocked,
        activeDialog = activeDialog,
    )

    private fun BrowserUiState.toFindBarSlice(): ThemedBrowserUiSlice = ThemedBrowserUiSlice(
        dayNightMode = effectiveDayNightMode,
        isInitialized = isInitialized,
        isSandboxLocked = isSandboxLocked,
        uiState = BrowserUiState(
            findInPageVisible = findInPageVisible,
            findQuery = findQuery,
            findActiveOrdinal = findActiveOrdinal,
            findMatchCount = findMatchCount,
        ),
    )

    private fun BrowserUiState.toBookmarksDrawerSlice(): ThemedBrowserUiSlice = ThemedBrowserUiSlice(
        dayNightMode = effectiveDayNightMode,
        isInitialized = isInitialized,
        isSandboxLocked = isSandboxLocked,
        uiState = BrowserUiState(
            startUrl = startUrl,
            isIncognito = isIncognito,
            hasSavedLiteApp = hasSavedLiteApp,
            main = WebSurfaceUiState(url = main.url),
            popup = popup?.let { WebSurfaceUiState(url = it.url) },
            liteAppName = liteAppName,
            themeColorHex = themeColorHex,
            iconFile = iconFile,
            iconVersion = iconVersion,
            sandbox = sandbox,
            sandboxId = sandboxId,
            customSandboxProfile = customSandboxProfile,
            sandboxLabels = sandboxLabels,
            sandboxPolicy = sandboxPolicy,
            bookmarks = bookmarks,
        ),
    )

    private fun BrowserUiState.toQuickSettingsDrawerSlice(): ThemedBrowserUiSlice = ThemedBrowserUiSlice(
        dayNightMode = effectiveDayNightMode,
        isInitialized = isInitialized,
        isSandboxLocked = isSandboxLocked,
        uiState = BrowserUiState(
            settings = settings,
            isReaderArticleReady = isReaderArticleReady,
            isCurrentUrlReaderEligible = isCurrentUrlReaderEligible,
            isIncognito = isIncognito,
            pendingInstallUserScriptUrl = pendingInstallUserScriptUrl,
            userscriptsVisible = userscriptsVisible,
            main = WebSurfaceUiState(url = main.url),
            popup = popup?.let { WebSurfaceUiState(url = it.url) },
            sandbox = sandbox,
            sandboxId = sandboxId,
            sandboxPolicy = sandboxPolicy,
            hasSavedLiteApp = hasSavedLiteApp,
            canPersistSettings = canPersistSettings,
            customSandboxProfile = customSandboxProfile,
            sandboxLabels = sandboxLabels,
            searchEndpoint = searchEndpoint,
            matchingPageScripts = matchingPageScripts,
            attachedScriptFiles = attachedScriptFiles,
            userAgentPresets = userAgentPresets,
            activeEffectiveUserAgentSource = activeEffectiveUserAgentSource,
            domainRuleCount = domainRuleCount,
        ),
    )

    private fun BrowserUiState.toLockShieldSlice(): LockShieldSlice = LockShieldSlice(
        dayNightMode = effectiveDayNightMode,
        isInitialized = isInitialized,
        isSandboxLocked = isSandboxLocked,
        isBiometricHardwareUnavailable = isBiometricHardwareUnavailable,
        isIncognito = isIncognito,
        sandboxId = sandboxId,
        customSandboxProfile = customSandboxProfile,
        sandboxLabels = sandboxLabels,
        sandboxPolicy = sandboxPolicy,
    )

    @Composable
    private fun SyncSystemBarsAndTaskDescription(
        browserState: BrowserUiState,
        readerColorTheme: ReaderColorTheme,
    ) {
        val backgroundArgb = MaterialTheme.colorScheme.background.toArgb()
        val surfaceArgb = MaterialTheme.colorScheme.surface.toArgb()
        val surfaceContainerHighArgb = MaterialTheme.colorScheme.surfaceContainerHigh.toArgb()
        val toolbarArgb = resolveBrowserToolbarArgb(
            isIncognito = browserState.isIncognito,
            hasSavedLiteApp = browserState.hasSavedLiteApp,
            themeColorHex = browserState.themeColorHex,
            defaultSurfaceArgb = surfaceContainerHighArgb,
        )

        val route = browserState.currentRoute
        val (topBarArgb, bottomBarArgb) = when {
            route is BrowserRoute.Reader -> {
                val tokens = ReaderColorPalette.tokensFor(readerColorTheme)
                tokens.backgroundArgb to tokens.controlSurfaceArgb
            }
            route is BrowserRoute.Web -> {
                val showToolbar = !browserState.settings.frameless && !browserState.html5Fullscreen
                val top = if (showToolbar && browserState.toolbarPosition == ToolbarPosition.TOP) {
                    toolbarArgb
                } else {
                    backgroundArgb
                }
                val bottom = if (showToolbar && browserState.toolbarPosition == ToolbarPosition.BOTTOM) {
                    toolbarArgb
                } else {
                    backgroundArgb
                }
                top to bottom
            }
            route.isSettingsRoute -> surfaceArgb to backgroundArgb
            else -> surfaceArgb to backgroundArgb
        }

        LaunchedEffect(topBarArgb, bottomBarArgb) {
            val controller = WindowInsetsControllerCompat(window, window.decorView)
            controller.isAppearanceLightStatusBars = isLightSystemBarInk(topBarArgb)
            controller.isAppearanceLightNavigationBars = isLightSystemBarInk(bottomBarArgb)
        }

        val taskLabel = when {
            browserState.isIncognito && !browserState.hasSavedLiteApp -> stringResource(R.string.incognito)
            else -> browserState.liteAppName.trim()
                .ifEmpty { browserState.displayedTitle.trim() }
                .ifEmpty { stringResource(R.string.app_name) }
        }
        val taskPrimaryColor = resolveTaskPrimaryColor(toolbarArgb)

        LaunchedEffect(
            taskLabel,
            taskPrimaryColor,
            browserState.hasSavedLiteApp,
            browserState.iconFile?.absolutePath,
            browserState.iconVersion,
        ) {
            applyTaskDescription(
                label = taskLabel,
                primaryColor = taskPrimaryColor,
                hasSavedLiteApp = browserState.hasSavedLiteApp,
                iconFile = browserState.iconFile,
            )
        }
    }

    private suspend fun applyTaskDescription(
        label: String,
        primaryColor: Int,
        hasSavedLiteApp: Boolean,
        iconFile: File?,
    ) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            setTaskDescription(
                ActivityManager.TaskDescription.Builder()
                    .setLabel(label)
                    .setPrimaryColor(primaryColor)
                    .build(),
            )
            return
        }

        val iconBitmap: Bitmap? = withContext(Dispatchers.IO) {
            val decoded = iconFile?.takeIf { it.isFile && it.length() > 0L }?.let { file ->
                decodeSampledBitmap(file, LEGACY_TASK_ICON_PX, LEGACY_TASK_ICON_PX)
            }
            decoded ?: if (hasSavedLiteApp) {
                MonogramBitmapRenderer.renderMonogramBitmap(
                    name = label,
                    backgroundArgb = primaryColor,
                    sizePx = LEGACY_TASK_ICON_PX,
                )
            } else {
                null
            }
        }
        @Suppress("DEPRECATION")
        setTaskDescription(ActivityManager.TaskDescription(label, iconBitmap, primaryColor))
    }

    private fun decodeSampledBitmap(
        file: File,
        reqWidth: Int,
        reqHeight: Int,
    ): Bitmap? = runCatching {
        val bounds = BitmapFactory.Options().apply {
            inJustDecodeBounds = true
        }
        BitmapFactory.decodeFile(file.absolutePath, bounds)
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null
        val options = BitmapFactory.Options().apply {
            inSampleSize = computeInSampleSize(
                srcWidth = bounds.outWidth,
                srcHeight = bounds.outHeight,
                reqWidth = reqWidth,
                reqHeight = reqHeight,
            )
        }
        BitmapFactory.decodeFile(file.absolutePath, options)
    }.getOrNull()

    private fun collectViewModelUpdates() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    browserViewModel.effects.collect { effect ->
                        effectsHandler.handleBrowserEffect(effect)
                    }
                }
                launch {
                    liteAppSettingsViewModel.effects.collect { effect ->
                        effectsHandler.handleSettingsEffect(effect)
                    }
                }
                launch {
                    browserViewModel.state.collect { state ->
                        syncHostViews(state)
                    }
                }
            }
        }
    }

    private fun syncHostViews(state: BrowserUiState) {
        biometricCoordinator.syncOnUiState(state)

        val effectiveLocked = biometricCoordinator.isEffectivelyLocked(state)
        lockShieldComposeView.isVisible = effectiveLocked
        webContainerView.visibility = if (effectiveLocked) View.INVISIBLE else View.VISIBLE

        webViewCoordinator.syncLivePolicyIfInitialized(state)

        if (state.isInitialized) {
            proxyBarrierCoordinator?.scheduleLiveUpdate(
                sandboxId = state.sandboxId,
                proxy = state.sandboxPolicy.proxy,
            )
        }

        val isOnWebRoute = state.currentRoute is BrowserRoute.Web
        if (!isOnWebRoute || effectiveLocked) {
            drawerLayout.closeDrawers()
        }
        webViewCoordinator.syncWebViewHostLifecycle(
            isActivityResumed = isActivityResumed,
            isOnWebRoute = isOnWebRoute,
            effectiveLocked = effectiveLocked,
        )

        val startEnabled = !effectiveLocked && shouldEnableStartDrawer(
            gesturesEnabled = state.gesturesEnabled,
            hasSavedLiteApp = state.hasSavedLiteApp,
            isOnWebRoute = isOnWebRoute,
        )
        val endEnabled = !effectiveLocked && shouldEnableEndDrawer(
            gesturesEnabled = state.gesturesEnabled,
            isOnWebRoute = isOnWebRoute,
        )
        drawerLayout.setDrawerLockMode(
            if (startEnabled) DrawerLayout.LOCK_MODE_UNLOCKED else DrawerLayout.LOCK_MODE_LOCKED_CLOSED,
            GravityCompat.START,
        )
        drawerLayout.setDrawerLockMode(
            if (endEnabled) DrawerLayout.LOCK_MODE_UNLOCKED else DrawerLayout.LOCK_MODE_LOCKED_CLOSED,
            GravityCompat.END,
        )

        val ptrEnabled = shouldEnablePullToRefresh(
            pullToRefreshSetting = state.settings.pullToRefresh,
            popupVisible = state.popupVisible,
            html5Fullscreen = state.html5Fullscreen,
            isOnWebRoute = isOnWebRoute,
        )
        if (swipeRefreshLayout.isEnabled != ptrEnabled) {
            swipeRefreshLayout.isEnabled = ptrEnabled
        }
        if (!ptrEnabled && swipeRefreshLayout.isRefreshing) {
            swipeRefreshLayout.isRefreshing = false
        }

        progressComposeView.isVisible = shouldMountProgressHost(state.html5Fullscreen)

        val immersive = shouldUseImmersiveFullscreen(
            html5Fullscreen = state.html5Fullscreen,
            settingsFullScreen = state.settings.fullScreen,
        )
        if (lastImmersiveFullscreen != immersive) {
            lastImmersiveFullscreen = immersive
            val controller = WindowInsetsControllerCompat(window, window.decorView)
            if (immersive) {
                controller.systemBarsBehavior =
                    WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
                controller.hide(WindowInsetsCompat.Type.systemBars())
            } else {
                controller.show(WindowInsetsCompat.Type.systemBars())
            }
        }
    }

    private fun handleBrowserBack() {
        val state = browserViewModel.state.value
        if (biometricCoordinator.isEffectivelyLocked(state)) {
            moveTaskToBack(true)
            return
        }
        val isDrawerOpen = drawerLayout.isDrawerOpen(GravityCompat.START) ||
            drawerLayout.isDrawerOpen(GravityCompat.END)
        browserViewModel.handleBackPressed(isDrawerOpen = isDrawerOpen)
    }

    private fun openStartDrawerIfAllowed() {
        val state = browserViewModel.state.value
        if (state.hasSavedLiteApp &&
            state.currentRoute is BrowserRoute.Web &&
            state.activeDialog == null &&
            !state.html5Fullscreen
        ) {
            drawerLayout.openDrawer(GravityCompat.START)
        }
    }

    private fun openEndDrawerIfAllowed() {
        val state = browserViewModel.state.value
        if (state.currentRoute is BrowserRoute.Web &&
            state.activeDialog == null &&
            !state.html5Fullscreen
        ) {
            drawerLayout.openDrawer(GravityCompat.END)
        }
    }

    private fun recordSandboxActivityIfTrackable() {
        val state = browserViewModel.state.value
        val activeSandboxId = if (state.isInitialized) state.sandboxId else biometricCoordinator.initialSandboxId
        val activeEphemeral = if (state.isInitialized) {
            state.sandboxPolicy.ephemeral
        } else {
            biometricCoordinator.initialPolicySnapshot.ephemeral
        }
        recordSandboxActivity(
            sandboxId = activeSandboxId,
            isEphemeral = activeEphemeral,
            isIncognitoProcess = isIncognitoProcess,
            timestampMs = System.currentTimeMillis(),
            scope = appContainer.containerScope,
            recordFn = appContainer.sandboxActivityRepository::recordActive,
        )
    }

    private suspend fun awaitEphemeralCleanupBeforeMainInit() {
        val state = browserViewModel.state.value
        val targetId = if (state.isInitialized) state.sandboxId else biometricCoordinator.initialSandboxId
        if (activeHostCountFor(targetId) > 0) {
            EphemeralCleanupCoordinator.Default.cancelPendingCleanupIfActive(targetId.routeKey)
        }
        EphemeralCleanupCoordinator.Default.awaitPendingCleanup(targetId.routeKey)
    }

    private suspend fun awaitProxyStartupBarrier() {
        val state = browserViewModel.state.value
        val targetId = if (state.isInitialized) state.sandboxId else biometricCoordinator.initialSandboxId
        val targetProxy = if (state.isInitialized) {
            state.sandboxPolicy.proxy
        } else {
            biometricCoordinator.initialPolicySnapshot.proxy
        }
        proxyBarrierCoordinator?.awaitBarrier(
            sandboxId = targetId,
            targetProxy = targetProxy,
        )
    }

    private suspend fun awaitWebViewDependenciesReady() {
        try {
            appContainer.webViewDependenciesFactory.awaitInitialHydration()
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Preserve default/cached dependencies if initial hydration fails.
        }
        try {
            withTimeoutOrNull(RESUME_REFRESH_JOIN_TIMEOUT_MS) {
                resumeRefreshJob?.join()
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            // Non-fatal resume refresh failure preserves cached dependencies.
        }
    }

    private fun lookupLiteAppSandboxSync(liteAppKey: String): String? = runCatching {
        appContainer.liteBoxDatabase.liteAppQueries
            .findLiteAppByKey(liteAppKey)
            .executeAsOneOrNull()
            ?.sandbox
    }.getOrNull()

    private fun readInitialPolicySync(sandboxId: SandboxId): SandboxPolicy {
        val row = runCatching {
            appContainer.liteBoxDatabase.sandboxPoliciesQueries
                .getPolicyBySandboxId(sandboxId.storageKey)
                .executeAsOneOrNull()
        }.getOrNull() ?: return SandboxPolicyValidator.normalizePolicy(SandboxPolicy(sandboxId = sandboxId))

        val scheme = row.proxyScheme
        val host = row.proxyHost
        val port = row.proxyPort
        val rawProxy = if (scheme != null && !host.isNullOrBlank() && port != null) {
            SandboxProxyConfig(
                scheme = scheme,
                host = host,
                port = port.toInt(),
                bypassRules = row.proxyBypassRules,
                reverseBypass = row.proxyReverseBypass != 0L,
            )
        } else {
            null
        }
        return SandboxPolicyValidator.normalizePolicy(
            SandboxPolicy(
                sandboxId = sandboxId,
                proxy = rawProxy,
                ephemeral = row.ephemeral != 0L,
                flagSecure = row.flagSecure != 0L,
                requireAuth = row.requireAuth != 0L,
                authTimeout = ai.id.vasperalabs.litebox.core.model.SandboxAuthTimeout.fromSeconds(row.authTimeoutSec.toInt()),
                outboundMode = row.outboundMode,
                updatedAtMs = row.updatedAtMs,
            ),
        )
    }

    private fun readInitialCustomProfileSync(sandboxId: SandboxId): ai.id.vasperalabs.litebox.core.model.CustomSandboxProfile? {
        val customId = sandboxId as? SandboxId.CustomProfile ?: return null
        val row = runCatching {
            appContainer.liteBoxDatabase.sandboxPoliciesQueries
                .getCustomProfileById(customId.profileId)
                .executeAsOneOrNull()
        }.getOrNull() ?: return null
        return ai.id.vasperalabs.litebox.core.model.CustomSandboxProfile(
            profileId = row.profileId,
            displayName = row.displayName,
            colorHex = row.colorHex,
            enabled = row.enabled != 0L,
            createdAtMs = row.createdAtMs,
            updatedAtMs = row.updatedAtMs,
        )
    }

    private sealed interface NavCommand {
        data class NavigateTo(val route: BrowserRoute) : NavCommand
        data object PopBackStack : NavCommand
        data object PopToWebRoute : NavCommand
    }

    /** Foreground synchronization result after returning from Android Security Settings. */
    internal data class BiometricAvailabilitySync(
        val systemPromptActive: Boolean,
        val hardwareUnavailable: Boolean,
    )

    /** WebView host pause/resume action emitted when active route or sandbox lock state changes. */
    internal enum class WebViewHostTransition {
        NONE,
        RESUME,
        PAUSE,
    }

    internal enum class MainWebViewBindingAction {
        INITIALIZE,
        UPDATE_IN_PLACE,
        REBIND_AND_RELOAD,
    }

    internal enum class UninitializedDestroyMainAction {
        NONE,
        DELETE_CUSTOM_PROFILE,
        CLEAR_DEFAULT_WEB_STORAGE_AND_COOKIES,
    }

    internal enum class UninitializedDestroyIoAction {
        NONE,
        SWEEP_INCOGNITO_STORAGE,
        RUN_EPHEMERAL_STORAGE_CLEANUP,
    }

    internal data class UninitializedDestroyCleanupPlan(
        val mainAction: UninitializedDestroyMainAction = UninitializedDestroyMainAction.NONE,
        val ioAction: UninitializedDestroyIoAction = UninitializedDestroyIoAction.NONE,
    )

    internal data class EphemeralWipePlan(
        val wipePopupWebView: Boolean,
        val wipePopupContainerDiskAndSsl: Boolean,
        val wipeMainWebView: Boolean,
        val wipeMainContainerDiskAndSsl: Boolean,
        val runUninitializedFallback: Boolean,
    )

    internal companion object {
        private const val ICON_PICKER_MIME_TYPE: String = "image/*"
        private const val FONT_BUNDLE_ASSET_PATH: String = "fonts/v1/index.json"
        private const val LEGACY_TASK_ICON_PX: Int = 128
        private const val KEY_SAVED_WEBVIEW_STATE: String = "litebox:saved_webview_state"
        private const val KEY_SAVED_ACTIVE_URL: String = "litebox:saved_active_url"
        private const val RESUME_REFRESH_JOIN_TIMEOUT_MS: Long = 2_000L

        internal val MORE_SETTINGS_DESTINATION: String = BrowserActivityPolicy.MORE_SETTINGS_DESTINATION

        private val activeHostCountsBySandboxKey = ConcurrentHashMap<String, AtomicInteger>()

        private fun incrementHostCountFor(sandboxRouteKey: String): Int =
            activeHostCountsBySandboxKey.computeIfAbsent(sandboxRouteKey) { AtomicInteger(0) }.incrementAndGet()

        private fun decrementHostCountFor(sandboxRouteKey: String): Int {
            val counter = activeHostCountsBySandboxKey[sandboxRouteKey] ?: return 0
            val remaining = counter.decrementAndGet().coerceAtLeast(0)
            if (remaining == 0) {
                activeHostCountsBySandboxKey.remove(sandboxRouteKey, counter)
            }
            return remaining
        }

        /** Returns the live in-process `BrowserActivity` host count for [sandboxRouteKey] (`profileId` or built-in key). */
        internal fun activeHostCountFor(sandboxRouteKey: String): Int =
            activeHostCountsBySandboxKey[sandboxRouteKey]?.get()?.coerceAtLeast(0) ?: 0

        /** Returns the live in-process `BrowserActivity` host count for [sandboxId]. */
        internal fun activeHostCountFor(sandboxId: SandboxId): Int =
            activeHostCountFor(sandboxId.routeKey)

        @Suppress("FunctionName")
        @VisibleForTesting
        internal fun ProxyBarrierCoordinator(
            scope: CoroutineScope,
            applyFn: suspend (SandboxId, SandboxProxyConfig?) -> Unit,
            initialCompleted: Boolean = false,
        ): ProxyBarrierCoordinator = ai.id.vasperalabs.litebox.browser.ProxyBarrierCoordinator(
            scope = scope,
            applyFn = applyFn,
            initialCompleted = initialCompleted,
        )

        internal fun computeInSampleSize(
            srcWidth: Int,
            srcHeight: Int,
            reqWidth: Int,
            reqHeight: Int,
        ): Int = BrowserActivityPolicy.computeInSampleSize(srcWidth, srcHeight, reqWidth, reqHeight)

        internal fun resolveUninitializedDestroyCleanupAction(
            mainWebViewInitialized: Boolean,
            clearIncognitoStorage: Boolean,
            clearEphemeralStorage: Boolean,
            effectiveSandboxId: SandboxId,
            activeCustomProfileUseCount: Int = 0,
        ): UninitializedDestroyCleanupPlan = BrowserActivityPolicy.resolveUninitializedDestroyCleanupAction(
            mainWebViewInitialized = mainWebViewInitialized,
            clearIncognitoStorage = clearIncognitoStorage,
            clearEphemeralStorage = clearEphemeralStorage,
            effectiveSandboxId = effectiveSandboxId,
            activeCustomProfileUseCount = activeCustomProfileUseCount,
        )

        internal fun executeUninitializedDestroyCleanup(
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
        ): UninitializedDestroyCleanupPlan = BrowserActivityPolicy.executeUninitializedDestroyCleanup(
            mainWebViewInitialized = mainWebViewInitialized,
            clearIncognitoStorage = clearIncognitoStorage,
            clearEphemeralStorage = clearEphemeralStorage,
            effectiveSandboxId = effectiveSandboxId,
            storeOps = storeOps,
            dataDir = dataDir,
            cacheDir = cacheDir,
            sslOverrides = sslOverrides,
            activeUseCountProvider = activeUseCountProvider,
            sweepIncognitoStorageFn = sweepIncognitoStorageFn,
            runEphemeralCleanupFn = runEphemeralCleanupFn,
            dispatchIo = dispatchIo,
            isContainerStillInactive = isContainerStillInactive,
        )

        internal suspend fun clearUninitializedEphemeralSslOverridesWithBarriers(
            sandboxId: SandboxId,
            awaitStartupCleanup: suspend () -> Unit,
            migrateV2IfNeeded: suspend () -> Unit,
            clearForSandbox: suspend (SandboxId) -> Unit,
        ) = BrowserActivityPolicy.clearUninitializedEphemeralSslOverridesWithBarriers(
            sandboxId = sandboxId,
            awaitStartupCleanup = awaitStartupCleanup,
            migrateV2IfNeeded = migrateV2IfNeeded,
            clearForSandbox = clearForSandbox,
        )

        internal fun shouldClearIncognitoStorageOnDestroy(
            isIncognitoProcess: Boolean,
            remainingActiveHosts: Int,
            isRestartingWindow: Boolean,
            isChangingConfigurations: Boolean = false,
        ): Boolean = BrowserActivityPolicy.shouldClearIncognitoStorageOnDestroy(
            isIncognitoProcess = isIncognitoProcess,
            remainingActiveHosts = remainingActiveHosts,
            isRestartingWindow = isRestartingWindow,
            isChangingConfigurations = isChangingConfigurations,
        )

        internal fun shouldClearEphemeralStorageOnDestroy(
            isIncognitoProcess: Boolean,
            isEphemeralPolicy: Boolean,
            remainingActiveHosts: Int,
            isRestartingWindow: Boolean,
            isChangingConfigurations: Boolean = false,
        ): Boolean = BrowserActivityPolicy.shouldClearEphemeralStorageOnDestroy(
            isIncognitoProcess = isIncognitoProcess,
            isEphemeralPolicy = isEphemeralPolicy,
            remainingActiveHosts = remainingActiveHosts,
            isRestartingWindow = isRestartingWindow,
            isChangingConfigurations = isChangingConfigurations,
        )

        internal fun shouldApplyFlagSecure(flagSecure: Boolean): Boolean =
            BrowserActivityPolicy.shouldApplyFlagSecure(flagSecure)

        internal fun resolveInitialLockState(
            requireAuth: Boolean,
            isUnlockedInSession: Boolean,
        ): Boolean = BrowserActivityPolicy.resolveInitialLockState(requireAuth, isUnlockedInSession)

        internal fun resolveSecuritySettingsReturnState(
            canAuthenticateNow: Boolean,
            biometricPromptInFlight: Boolean = false,
            fileChooserInFlight: Boolean = false,
            permissionPromptInFlight: Boolean = false,
            iconPickerInFlight: Boolean = false,
        ): BiometricAvailabilitySync = BrowserActivityPolicy.resolveSecuritySettingsReturnState(
            canAuthenticateNow = canAuthenticateNow,
            biometricPromptInFlight = biometricPromptInFlight,
            fileChooserInFlight = fileChooserInFlight,
            permissionPromptInFlight = permissionPromptInFlight,
            iconPickerInFlight = iconPickerInFlight,
        )

        internal fun shouldWebViewBeResumed(
            isActivityResumed: Boolean,
            isOnWebRoute: Boolean,
            isSandboxLocked: Boolean,
        ): Boolean = BrowserActivityPolicy.shouldWebViewBeResumed(
            isActivityResumed = isActivityResumed,
            isOnWebRoute = isOnWebRoute,
            isSandboxLocked = isSandboxLocked,
        )

        internal fun resolveWebViewHostTransition(
            currentlyResumed: Boolean,
            isActivityResumed: Boolean,
            isOnWebRoute: Boolean,
            isSandboxLocked: Boolean,
        ): WebViewHostTransition = BrowserActivityPolicy.resolveWebViewHostTransition(
            currentlyResumed = currentlyResumed,
            isActivityResumed = isActivityResumed,
            isOnWebRoute = isOnWebRoute,
            isSandboxLocked = isSandboxLocked,
        )

        internal fun destroyMainAndPopupWebViewsInOrder(
            popupInitialized: Boolean,
            mainInitialized: Boolean,
            destroyPopup: () -> Unit,
            destroyMain: () -> Unit,
            onAfterWebViewsDestroyed: () -> Unit = {},
        ) = BrowserActivityPolicy.destroyMainAndPopupWebViewsInOrder(
            popupInitialized = popupInitialized,
            mainInitialized = mainInitialized,
            destroyPopup = destroyPopup,
            destroyMain = destroyMain,
            onAfterWebViewsDestroyed = onAfterWebViewsDestroyed,
        )

        internal fun resolveInitialSandboxId(
            isIncognitoProcess: Boolean,
            processSandbox: Sandbox,
            params: BrowserLaunchParams,
            lookupLiteAppSandbox: (String) -> String?,
        ): SandboxId = BrowserActivityPolicy.resolveInitialSandboxId(
            isIncognitoProcess = isIncognitoProcess,
            processSandbox = processSandbox,
            params = params,
            lookupLiteAppSandbox = lookupLiteAppSandbox,
        )

        internal fun shouldRecordSandboxActivity(
            sandboxId: SandboxId,
            isEphemeral: Boolean,
            isIncognitoProcess: Boolean,
        ): Boolean = BrowserActivityPolicy.shouldRecordSandboxActivity(
            sandboxId = sandboxId,
            isEphemeral = isEphemeral,
            isIncognitoProcess = isIncognitoProcess,
        )

        internal fun recordSandboxActivity(
            sandboxId: SandboxId,
            isEphemeral: Boolean,
            isIncognitoProcess: Boolean,
            timestampMs: Long,
            scope: CoroutineScope,
            recordFn: suspend (SandboxId, Long) -> Unit,
        ) = BrowserActivityPolicy.recordSandboxActivity(
            sandboxId = sandboxId,
            isEphemeral = isEphemeral,
            isIncognitoProcess = isIncognitoProcess,
            timestampMs = timestampMs,
            scope = scope,
            recordFn = recordFn,
        )

        internal fun shouldEnableStartDrawer(
            gesturesEnabled: Boolean,
            hasSavedLiteApp: Boolean,
            isOnWebRoute: Boolean,
        ): Boolean = BrowserActivityPolicy.shouldEnableStartDrawer(
            gesturesEnabled = gesturesEnabled,
            hasSavedLiteApp = hasSavedLiteApp,
            isOnWebRoute = isOnWebRoute,
        )

        internal fun shouldEnableEndDrawer(
            gesturesEnabled: Boolean,
            isOnWebRoute: Boolean,
        ): Boolean = BrowserActivityPolicy.shouldEnableEndDrawer(
            gesturesEnabled = gesturesEnabled,
            isOnWebRoute = isOnWebRoute,
        )

        internal fun shouldEnablePullToRefresh(
            pullToRefreshSetting: Boolean,
            popupVisible: Boolean,
            html5Fullscreen: Boolean,
            isOnWebRoute: Boolean,
        ): Boolean = BrowserActivityPolicy.shouldEnablePullToRefresh(
            pullToRefreshSetting = pullToRefreshSetting,
            popupVisible = popupVisible,
            html5Fullscreen = html5Fullscreen,
            isOnWebRoute = isOnWebRoute,
        )

        internal fun shouldMountProgressHost(html5Fullscreen: Boolean): Boolean =
            BrowserActivityPolicy.shouldMountProgressHost(html5Fullscreen)

        internal fun shouldUseImmersiveFullscreen(
            html5Fullscreen: Boolean,
            settingsFullScreen: Boolean,
        ): Boolean = BrowserActivityPolicy.shouldUseImmersiveFullscreen(
            html5Fullscreen = html5Fullscreen,
            settingsFullScreen = settingsFullScreen,
        )

        internal fun shouldClearPopupIncognitoStorage(): Boolean =
            BrowserActivityPolicy.shouldClearPopupIncognitoStorage()

        internal fun planActiveEphemeralSessionWipe(
            mainInitialized: Boolean,
            popupInitialized: Boolean,
        ): EphemeralWipePlan = BrowserActivityPolicy.planActiveEphemeralSessionWipe(
            mainInitialized = mainInitialized,
            popupInitialized = popupInitialized,
        )

        internal fun resolveRestartWindowUrlUpdate(
            hasSavedLiteApp: Boolean,
            liteAppKey: String?,
            activeUrl: String?,
        ): String? = BrowserActivityPolicy.resolveRestartWindowUrlUpdate(
            hasSavedLiteApp = hasSavedLiteApp,
            liteAppKey = liteAppKey,
            activeUrl = activeUrl,
        )

        internal fun isLightSystemBarInk(toolbarArgb: Int): Boolean =
            BrowserActivityPolicy.isLightSystemBarInk(toolbarArgb)

        internal fun resolveBrowserToolbarArgb(
            isIncognito: Boolean,
            hasSavedLiteApp: Boolean,
            themeColorHex: String?,
            defaultSurfaceArgb: Int,
        ): Int = BrowserActivityPolicy.resolveBrowserToolbarArgb(
            isIncognito = isIncognito,
            hasSavedLiteApp = hasSavedLiteApp,
            themeColorHex = themeColorHex,
            defaultSurfaceArgb = defaultSurfaceArgb,
        )

        internal fun resolveTaskPrimaryColor(toolbarArgb: Int): Int =
            BrowserActivityPolicy.resolveTaskPrimaryColor(toolbarArgb)

        internal fun resolveEffectiveSandboxLocked(
            isInitialized: Boolean,
            isSandboxLocked: Boolean,
            initialOverlayLocked: Boolean,
        ): Boolean = BrowserActivityPolicy.resolveEffectiveSandboxLocked(
            isInitialized = isInitialized,
            isSandboxLocked = isSandboxLocked,
            initialOverlayLocked = initialOverlayLocked,
        )

        @StringRes
        internal fun toastStringRes(key: BrowserToastKey, hasFormatArg: Boolean = false): Int =
            BrowserToastStrings.toastStringRes(key, hasFormatArg)

        @StringRes
        internal fun settingsToastStringRes(key: SettingsToastKey, hasFormatArg: Boolean = false): Int =
            BrowserToastStrings.settingsToastStringRes(key, hasFormatArg)

        internal suspend fun downloadBundledFontsGuarded(
            isIncognito: Boolean,
            downloadAssetsFn: suspend () -> SyncOutcome,
        ): Result<Unit> = BrowserActivityPolicy.downloadBundledFontsGuarded(isIncognito, downloadAssetsFn)

        internal fun syncOutcomeToResult(outcome: SyncOutcome): Result<Unit> =
            BrowserActivityPolicy.syncOutcomeToResult(outcome)

        internal fun isAllowedContentShareUri(rawUri: String?): Boolean =
            BrowserActivityPolicy.isAllowedContentShareUri(rawUri)

        internal fun isUserScriptUrl(url: String): Boolean =
            BrowserActivityPolicy.isUserScriptUrl(url)

        @VisibleForTesting
        internal fun resolveLaunchParamsForCreate(
            initialLaunchParams: BrowserLaunchParams,
            canRestoreSavedWebState: Boolean,
            pendingRestoredUrl: String?,
        ): BrowserLaunchParams = BrowserActivityPolicy.resolveLaunchParamsForCreate(
            initialLaunchParams = initialLaunchParams,
            canRestoreSavedWebState = canRestoreSavedWebState,
            pendingRestoredUrl = pendingRestoredUrl,
        )

        @VisibleForTesting
        internal fun shouldSkipLoadAfterWebStateRestore(
            restoredWebStateUrl: String?,
            requestedUrl: String,
        ): Boolean = BrowserActivityPolicy.shouldSkipLoadAfterWebStateRestore(
            restoredWebStateUrl = restoredWebStateUrl,
            requestedUrl = requestedUrl,
        )

        @VisibleForTesting
        internal fun evaluateInitialSyncUnlock(
            deferMutationToHostStart: Boolean,
            peekUnlock: () -> Boolean,
            recordUnlock: () -> Boolean,
        ): Boolean = BrowserActivityPolicy.evaluateInitialSyncUnlock(
            deferMutationToHostStart = deferMutationToHostStart,
            peekUnlock = peekUnlock,
            recordUnlock = recordUnlock,
        )

        @VisibleForTesting
        internal fun shouldConsumePendingUrlOnResume(
            coveredByHostStart: Boolean,
            isInitialized: Boolean,
        ): Boolean = BrowserActivityPolicy.shouldConsumePendingUrlOnResume(
            coveredByHostStart = coveredByHostStart,
            isInitialized = isInitialized,
        )

        @VisibleForTesting
        internal fun decideMainWebViewBindingAction(
            mainWebViewInitialized: Boolean,
            boundSandboxId: SandboxId?,
            boundEphemeral: Boolean,
            boundProfileName: String?,
            desiredSandboxId: SandboxId,
            desiredEphemeral: Boolean,
            desiredProfileName: String?,
        ): MainWebViewBindingAction = BrowserActivityPolicy.decideMainWebViewBindingAction(
            mainWebViewInitialized = mainWebViewInitialized,
            boundSandboxId = boundSandboxId,
            boundEphemeral = boundEphemeral,
            boundProfileName = boundProfileName,
            desiredSandboxId = desiredSandboxId,
            desiredEphemeral = desiredEphemeral,
            desiredProfileName = desiredProfileName,
        )

        @VisibleForTesting
        internal fun buildCoreWebViewConfig(
            tag: String,
            state: BrowserUiState,
            isIncognitoProcess: Boolean,
            supportsPopupWindows: Boolean,
            isDebugBuild: Boolean = BuildConfig.DEBUG,
        ): CoreWebViewConfig = BrowserActivityPolicy.buildCoreWebViewConfig(
            tag = tag,
            state = state,
            isIncognitoProcess = isIncognitoProcess,
            supportsPopupWindows = supportsPopupWindows,
            isDebugBuild = isDebugBuild,
        )
    }
}
