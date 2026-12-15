package ai.id.vasperalabs.litebox

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.annotation.StringRes
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.core.net.toUri
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation.compose.rememberNavController
import ai.id.vasperalabs.litebox.admin.AdminActivityPolicy
import ai.id.vasperalabs.litebox.admin.AdminSafLauncherDelegate
import ai.id.vasperalabs.litebox.admin.AdminToastStrings
import ai.id.vasperalabs.litebox.admin.AndroidBackupArchiveGateway
import ai.id.vasperalabs.litebox.admin.AndroidBrowserRoleGateway
import ai.id.vasperalabs.litebox.admin.AndroidSandboxConfigTransferGateway
import ai.id.vasperalabs.litebox.admin.AndroidSandboxRuntimeGateway
import ai.id.vasperalabs.litebox.admin.AndroidShortcutPinGateway
import ai.id.vasperalabs.litebox.admin.AndroidUserAgentConfigTransferGateway
import ai.id.vasperalabs.litebox.admin.AndroidUserScriptTransferGateway
import ai.id.vasperalabs.litebox.admin.AndroidWebDataCleanerGateway
import ai.id.vasperalabs.litebox.admin.AndroidWorkScheduleGateway
import ai.id.vasperalabs.litebox.admin.registerAdminSafLauncherDelegate
import ai.id.vasperalabs.litebox.core.model.AdminDestination
import ai.id.vasperalabs.litebox.core.model.LiteAppLaunchRequest
import ai.id.vasperalabs.litebox.core.model.SandboxReapTrigger
import ai.id.vasperalabs.litebox.core.network.SandboxProxyTester
import ai.id.vasperalabs.litebox.core.rustbridge.ProcessGuard
import ai.id.vasperalabs.litebox.core.rustbridge.RustCoreBridge
import ai.id.vasperalabs.litebox.core.ui.theme.LiteBoxTheme
import ai.id.vasperalabs.litebox.di.LiteBoxAppContainer
import ai.id.vasperalabs.litebox.di.viewModelFactory
import ai.id.vasperalabs.litebox.feature.admin.AdminRoute
import ai.id.vasperalabs.litebox.feature.admin.AdminToastKey
import ai.id.vasperalabs.litebox.feature.admin.ProxyTestGateway
import ai.id.vasperalabs.litebox.feature.admin.backup.BackupRestoreEffect
import ai.id.vasperalabs.litebox.feature.admin.backup.BackupRestoreEvent
import ai.id.vasperalabs.litebox.feature.admin.backup.BackupRestoreViewModel
import ai.id.vasperalabs.litebox.feature.admin.create.CreateLiteAppEffect
import ai.id.vasperalabs.litebox.feature.admin.create.CreateLiteAppEvent
import ai.id.vasperalabs.litebox.feature.admin.create.CreateLiteAppViewModel
import ai.id.vasperalabs.litebox.feature.admin.create.LiteAppMetadataDiscoverer
import ai.id.vasperalabs.litebox.feature.admin.create.LiteAppsLibraryEffect
import ai.id.vasperalabs.litebox.feature.admin.create.LiteAppsLibraryEvent
import ai.id.vasperalabs.litebox.feature.admin.create.LiteAppsLibraryViewModel
import ai.id.vasperalabs.litebox.feature.admin.home.AdminHomeEffect
import ai.id.vasperalabs.litebox.feature.admin.home.AdminHomeEvent
import ai.id.vasperalabs.litebox.feature.admin.home.AdminHomeViewModel
import ai.id.vasperalabs.litebox.feature.admin.sandbox.SandboxPolicyEffect
import ai.id.vasperalabs.litebox.feature.admin.sandbox.SandboxPolicyEvent
import ai.id.vasperalabs.litebox.feature.admin.sandbox.SandboxPolicyViewModel
import ai.id.vasperalabs.litebox.feature.admin.settings.GlobalSettingsEffect
import ai.id.vasperalabs.litebox.feature.admin.settings.GlobalSettingsEvent
import ai.id.vasperalabs.litebox.feature.admin.settings.GlobalSettingsViewModel
import ai.id.vasperalabs.litebox.feature.admin.ui.AdminNavHost
import ai.id.vasperalabs.litebox.feature.admin.useragent.UserAgentAdminEffect
import ai.id.vasperalabs.litebox.feature.admin.useragent.UserAgentAdminEvent
import ai.id.vasperalabs.litebox.feature.admin.useragent.UserAgentAdminViewModel
import ai.id.vasperalabs.litebox.feature.admin.userscripts.TextFileEditorEffect
import ai.id.vasperalabs.litebox.feature.admin.userscripts.TextFileEditorEvent
import ai.id.vasperalabs.litebox.feature.admin.userscripts.TextFileEditorViewModel
import ai.id.vasperalabs.litebox.feature.admin.userscripts.UserScriptLibraryEffect
import ai.id.vasperalabs.litebox.feature.admin.userscripts.UserScriptLibraryEvent
import ai.id.vasperalabs.litebox.feature.admin.userscripts.UserScriptLibraryViewModel
import ai.id.vasperalabs.litebox.feature.admin.userscripts.UserScriptsSettingsEffect
import ai.id.vasperalabs.litebox.feature.admin.userscripts.UserScriptsSettingsEvent
import ai.id.vasperalabs.litebox.feature.admin.userscripts.UserScriptsSettingsViewModel
import ai.id.vasperalabs.litebox.icons.IconPngDecoder
import ai.id.vasperalabs.litebox.routing.AndroidBiometricCapabilityGateway
import ai.id.vasperalabs.litebox.routing.SandboxActivityMapper
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/**
 * Primary `singleInstance` Compose host for LiteBox's Home launcher library, Create/Library flows,
 * Tags management, and Global Settings & Diagnostics.
 */
class AdminActivity : ComponentActivity() {
    private lateinit var appContainer: LiteBoxAppContainer

    private val gatewaysHolder: AdminGatewaysViewModel by viewModels {
        viewModelFactory { AdminGatewaysViewModel(appContainer) }
    }

    private val adminHomeViewModel: AdminHomeViewModel by viewModels {
        viewModelFactory {
            AdminHomeViewModel(
                liteAppRepository = appContainer.liteAppRepository,
                prefsRepository = appContainer.prefsRepository,
                sandboxRuntimeGateway = gatewaysHolder.sandboxRuntimeGateway,
                shortcutPinGateway = gatewaysHolder.shortcutPinGateway,
                filesDir = appContainer.appContext.filesDir,
                sandboxPolicyRepository = appContainer.sandboxPolicyRepository,
                biometricCapabilityGateway = gatewaysHolder.biometricCapabilityGateway,
            )
        }
    }

    private val createLiteAppViewModel: CreateLiteAppViewModel by viewModels {
        viewModelFactory {
            val metadataDiscoverer = LiteAppMetadataDiscoverer(
                httpFetcher = appContainer.httpFetcher,
                iconDecodeGateway = gatewaysHolder.iconPngDecoder,
                monitorUserAgentProvider = appContainer::resolveMonitorUserAgent,
            )
            CreateLiteAppViewModel(
                liteAppRepository = appContainer.liteAppRepository,
                prefsRepository = appContainer.prefsRepository,
                metadataDiscoverer = metadataDiscoverer,
                iconDecodeGateway = gatewaysHolder.iconPngDecoder,
                shortcutPinGateway = gatewaysHolder.shortcutPinGateway,
                filesDir = appContainer.appContext.filesDir,
                sandboxPolicyRepository = appContainer.sandboxPolicyRepository,
                biometricCapabilityGateway = gatewaysHolder.biometricCapabilityGateway,
            )
        }
    }

    private val liteAppsLibraryViewModel: LiteAppsLibraryViewModel by viewModels {
        viewModelFactory {
            LiteAppsLibraryViewModel(
                liteAppRepository = appContainer.liteAppRepository,
                prefsRepository = appContainer.prefsRepository,
                httpFetcher = appContainer.httpFetcher,
                shortcutPinGateway = gatewaysHolder.shortcutPinGateway,
                filesDir = appContainer.appContext.filesDir,
                bundledLibraryJsonProvider = {
                    appContainer.appContext.assets
                        .open(ASSET_LITEAPPS_LIBRARY)
                        .bufferedReader(Charsets.UTF_8)
                        .use { it.readText() }
                },
            )
        }
    }

    private val globalSettingsViewModel: GlobalSettingsViewModel by viewModels {
        viewModelFactory {
            GlobalSettingsViewModel(
                liteAppRepository = appContainer.liteAppRepository,
                blockListRepository = appContainer.blockListRepository,
                userAgentPresetRepository = appContainer.userAgentPresetRepository,
                feedRepository = appContainer.feedRepository,
                prefsRepository = appContainer.prefsRepository,
                httpFetcher = appContainer.httpFetcher,
                sandboxRuntimeGateway = gatewaysHolder.sandboxRuntimeGateway,
                webDataCleanerGateway = gatewaysHolder.webDataCleanerGateway,
                browserRoleGateway = gatewaysHolder.browserRoleGateway,
                workScheduleGateway = gatewaysHolder.workScheduleGateway,
                parseHostsTextFn = { rawHostsText ->
                    RustCoreBridge.parseHostsText(appContainer.appContext, rawHostsText)
                },
                seedBundledBlockListsIfEmptyFn = appContainer::seedBundledBlockListsIfEmpty,
                ensureContentBlockerHydratedFn = { appContainer.contentBlockerHydrator.ensureHydrated() },
                reloadContentBlockerEngineFn = { appContainer.contentBlockerHydrator.reloadFromDatabase() },
                blockedHostCountFn = {
                    withContext(Dispatchers.IO) {
                        RustCoreBridge.blockedHostCount(appContainer.appContext).toLong()
                    }
                },
                syncContentBlockersFn = {
                    BrowserActivity.syncOutcomeToResult(
                        appContainer.contentBlockerSyncCoordinator.sync(force = true),
                    )
                },
                coreVersionFn = RustCoreBridge::coreVersion,
                effectiveTldPlusOneFn = { host ->
                    runCatching { RustCoreBridge.effectiveTldPlusOne(appContainer.appContext, host) }.getOrNull()
                },
                dbFileSizesProvider = { AdminActivityPolicy.computeDatabaseFileSizes(appContainer.appContext) },
                iconCountProvider = { AdminActivityPolicy.countSavedIconFiles(appContainer.appContext.filesDir) },
                appVersionName = BuildConfig.VERSION_NAME,
                appVersionCode = BuildConfig.VERSION_CODE,
                sandboxPolicyRepository = appContainer.sandboxPolicyRepository,
                sslOverrideRepositoryStore = appContainer.sslOverrideRepositoryStore,
                sandboxConfigTransferGateway = gatewaysHolder.sandboxConfigTransferGateway,
                biometricCapabilityGateway = gatewaysHolder.biometricCapabilityGateway,
            )
        }
    }

    private val userScriptsSettingsViewModel: UserScriptsSettingsViewModel by viewModels {
        viewModelFactory {
            UserScriptsSettingsViewModel(
                userScriptDiskStore = appContainer.userScriptDiskStore,
                liteAppRepository = appContainer.liteAppRepository,
                prefsRepository = appContainer.prefsRepository,
                httpFetcher = appContainer.httpFetcher,
                userScriptTransferGateway = gatewaysHolder.userScriptTransferGateway,
            )
        }
    }

    private val textFileEditorViewModel: TextFileEditorViewModel by viewModels {
        viewModelFactory {
            TextFileEditorViewModel(
                userScriptDiskStore = appContainer.userScriptDiskStore,
            )
        }
    }

    private val userScriptLibraryViewModel: UserScriptLibraryViewModel by viewModels {
        viewModelFactory {
            UserScriptLibraryViewModel(
                userScriptDiskStore = appContainer.userScriptDiskStore,
                prefsRepository = appContainer.prefsRepository,
                httpFetcher = appContainer.httpFetcher,
                bundledLibraryJsonProvider = {
                    appContainer.appContext.assets
                        .open(ASSET_USERSCRIPTS_LIBRARY)
                        .bufferedReader(Charsets.UTF_8)
                        .use { it.readText() }
                },
            )
        }
    }

    private val backupRestoreViewModel: BackupRestoreViewModel by viewModels {
        viewModelFactory {
            BackupRestoreViewModel(
                liteAppRepository = appContainer.liteAppRepository,
                userScriptDiskStore = appContainer.userScriptDiskStore,
                backupArchiveGateway = gatewaysHolder.backupArchiveGateway,
                iconDecodeGateway = gatewaysHolder.iconPngDecoder,
                filesDir = appContainer.appContext.filesDir,
            )
        }
    }

    private val userAgentAdminViewModel: UserAgentAdminViewModel by viewModels {
        viewModelFactory {
            UserAgentAdminViewModel(
                liteAppRepository = appContainer.liteAppRepository,
                userAgentPresetRepository = appContainer.userAgentPresetRepository,
                prefsRepository = appContainer.prefsRepository,
                backupTransferGateway = gatewaysHolder.userAgentConfigTransferGateway,
                syncUserAgentsNowFn = {
                    BrowserActivity.syncOutcomeToResult(
                        appContainer.userAgentSyncCoordinator.sync(force = true),
                    )
                },
                seedBundledUserAgentsIfEmptyFn = appContainer::seedBundledUserAgentsIfEmpty,
                chromeMajorVersionProvider = appContainer::resolveChromeMajorVersion,
                resolveUserAgentFn = RustCoreBridge::resolveUserAgent,
                domainUserAgentRuleRepository = appContainer.domainUserAgentRuleRepository,
                ensureMigratedFn = { appContainer.storageV2Migrator.migrateIfNeeded() },
            )
        }
    }

    private val sandboxPolicyViewModel: SandboxPolicyViewModel by viewModels {
        viewModelFactory {
            SandboxPolicyViewModel(
                sandboxPolicyRepository = appContainer.sandboxPolicyRepository,
                liteAppRepository = appContainer.liteAppRepository,
                proxyTestGateway = gatewaysHolder.proxyTestGateway,
                biometricCapabilityGateway = gatewaysHolder.biometricCapabilityGateway,
            )
        }
    }

    private var externalScriptReadJob: Job? = null
    private val navCommands = Channel<AdminNavCommand>(Channel.BUFFERED)

    private val safLaunchers: AdminSafLauncherDelegate = registerAdminSafLauncherDelegate(
        isHostInitialized = { ::appContainer.isInitialized },
        decodeIconPng = { uriString ->
            gatewaysHolder.iconPngDecoder.decodeToBoundedPng(uriString.toUri()).getOrNull()
        },
        scope = lifecycleScope,
        onCreateLiteAppEvent = { createLiteAppViewModel.onEvent(it) },
        onUserScriptsSettingsEvent = { userScriptsSettingsViewModel.onEvent(it) },
        onBackupRestoreEvent = { backupRestoreViewModel.onEvent(it) },
        onUserAgentAdminEvent = { userAgentAdminViewModel.onEvent(it) },
        onGlobalSettingsEvent = { globalSettingsViewModel.onEvent(it) },
        onRefreshGlobalSettingsOnHostStart = { globalSettingsViewModel.refreshOnHostStart() },
        onShowToast = ::showToast,
    )

    override fun onCreate(savedInstanceState: Bundle?) {
        installSplashScreen()
        super.onCreate(savedInstanceState)
        if (shouldAbortStartup(ProcessGuard.isCurrentProcessPhoenix())) {
            finish()
            return
        }

        enableEdgeToEdge()
        val container = (application as? LiteBoxApplication)?.appContainer ?: run {
            finish()
            return
        }
        appContainer = container

        gatewaysHolder.browserRoleGateway.attachHost(
            activity = this,
            launchRoleIntent = safLaunchers::launchBrowserRoleIntent,
        )

        if (savedInstanceState == null) {
            if (isExternalScriptViewIntent(intent)) {
                activeAdminRoute = AdminRoute.UserScriptsSettings
                handleExternalScriptViewIntent(intent)
            } else {
                val initialRoute = resolveAdminRouteFromExtras(intent)
                activeAdminRoute = initialRoute
                if (initialRoute != AdminRoute.Home) {
                    navCommands.trySend(AdminNavCommand.ResetToRootAndNavigate(initialRoute))
                }
            }
            launchOneShotStartupTasks()
        }

        collectViewModelUpdates()

        setContent {
            val dayNightMode by globalSettingsViewModel.dayNightMode.collectAsStateWithLifecycle()

            LiteBoxTheme(dayNightMode = dayNightMode) {
                val surfaceArgb = MaterialTheme.colorScheme.surface.toArgb()
                val backgroundArgb = MaterialTheme.colorScheme.background.toArgb()
                LaunchedEffect(dayNightMode, surfaceArgb, backgroundArgb) {
                    val controller = WindowInsetsControllerCompat(window, window.decorView)
                    controller.isAppearanceLightStatusBars = BrowserActivity.isLightSystemBarInk(surfaceArgb)
                    controller.isAppearanceLightNavigationBars = BrowserActivity.isLightSystemBarInk(backgroundArgb)
                }

                val navController = rememberNavController()
                LaunchedEffect(navController) {
                    for (command in navCommands) {
                        when (command) {
                            is AdminNavCommand.ResetToRootAndNavigate -> {
                                navController.navigate(command.route) {
                                    popUpTo(AdminRoute.Home) { inclusive = false }
                                    launchSingleTop = true
                                }
                            }
                            is AdminNavCommand.PushRoute -> {
                                navController.navigate(command.route) {
                                    launchSingleTop = true
                                }
                            }
                            AdminNavCommand.PopBack -> {
                                navController.popBackStack()
                            }
                        }
                    }
                }

                Surface(
                    modifier = Modifier.fillMaxSize(),
                    color = MaterialTheme.colorScheme.background,
                ) {
                    AdminNavHost(
                        navController = navController,
                        homeStateFlow = adminHomeViewModel.state,
                        onHomeEvent = adminHomeViewModel::onEvent,
                        createStateFlow = createLiteAppViewModel.state,
                        onCreateLiteAppEvent = createLiteAppViewModel::onEvent,
                        libraryStateFlow = liteAppsLibraryViewModel.state,
                        onLiteAppsLibraryEvent = liteAppsLibraryViewModel::onEvent,
                        settingsStateFlow = globalSettingsViewModel.state,
                        onSettingsEvent = globalSettingsViewModel::onEvent,
                        userScriptsStateFlow = userScriptsSettingsViewModel.state,
                        onUserScriptsSettingsEvent = userScriptsSettingsViewModel::onEvent,
                        editorStateFlow = textFileEditorViewModel.state,
                        onTextFileEditorEvent = textFileEditorViewModel::onEvent,
                        userScriptLibraryStateFlow = userScriptLibraryViewModel.state,
                        onUserScriptLibraryEvent = userScriptLibraryViewModel::onEvent,
                        backupStateFlow = backupRestoreViewModel.state,
                        onBackupEvent = backupRestoreViewModel::onEvent,
                        onCopyHex = { hex ->
                            globalSettingsViewModel.onEvent(GlobalSettingsEvent.CopyColorHex(hex))
                        },
                        onEnterSandboxes = globalSettingsViewModel::onEnterSandboxesScreen,
                        onEnterContentBlocker = globalSettingsViewModel::onEnterContentBlockerScreen,
                        onEnterDebug = globalSettingsViewModel::onEnterDebugScreen,
                        userAgentStateFlow = userAgentAdminViewModel.state,
                        onUserAgentEvent = userAgentAdminViewModel::onEvent,
                        onEnterUserAgentSettings = userAgentAdminViewModel::onEnterScreen,
                        sandboxPolicyStateFlow = sandboxPolicyViewModel.state,
                        onSandboxPolicyEvent = sandboxPolicyViewModel::onEvent,
                        onEnterSandboxPolicyEditor = { sandboxId ->
                            sandboxPolicyViewModel.onEvent(SandboxPolicyEvent.LoadSandbox(sandboxId))
                        },
                        onActiveRouteChanged = ::handleActiveRouteChanged,
                    )
                }
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (!::appContainer.isInitialized) return
        refreshViewModelsOnHostStart(
            activeRoute = activeAdminRoute,
            refreshAdminHome = adminHomeViewModel::refreshOnHostStart,
            markAdminHomeStale = adminHomeViewModel::markStale,
            refreshGlobalSettings = globalSettingsViewModel::refreshOnHostStart,
            markGlobalSettingsStale = globalSettingsViewModel::markStale,
            refreshUserScriptsSettings = userScriptsSettingsViewModel::refreshOnHostStart,
            markUserScriptsSettingsStale = userScriptsSettingsViewModel::markStale,
            refreshUserScriptLibrary = userScriptLibraryViewModel::refreshOnHostStart,
            markUserScriptLibraryStale = userScriptLibraryViewModel::markStale,
            refreshUserAgentAdmin = userAgentAdminViewModel::refreshOnHostStart,
            markUserAgentAdminStale = userAgentAdminViewModel::markStale,
            refreshSandboxPolicy = sandboxPolicyViewModel::refreshOnHostStart,
            markSandboxPolicyStale = sandboxPolicyViewModel::markStale,
            refreshCreateLiteApp = createLiteAppViewModel::refreshOnHostStart,
            markCreateLiteAppStale = createLiteAppViewModel::markStale,
            refreshLiteAppsLibrary = liteAppsLibraryViewModel::refreshOnHostStart,
            markLiteAppsLibraryStale = liteAppsLibraryViewModel::markStale,
        )
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                appContainer.sandboxIdleReaper.reap(SandboxReapTrigger.PeriodicOrResume)
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Opportunistic idle reaping must never interrupt Admin UI startup.
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        if (!::appContainer.isInitialized) return
        dismissAllModals()
        externalScriptReadJob?.cancel()
        externalScriptReadJob = null
        if (isExternalScriptViewIntent(intent)) {
            activeAdminRoute = AdminRoute.UserScriptsSettings
            handleExternalScriptViewIntent(intent)
        } else {
            val route = resolveAdminRouteFromExtras(intent)
            activeAdminRoute = route
            navCommands.trySend(AdminNavCommand.ResetToRootAndNavigate(route))
        }
    }

    private var activeAdminRoute: AdminRoute = AdminRoute.Home

    private fun handleActiveRouteChanged(route: AdminRoute) {
        activeAdminRoute = route
        when (resolveVmTargetForRoute(route)) {
            AdminVmTarget.HOME -> adminHomeViewModel.refreshIfStale()
            AdminVmTarget.GLOBAL_SETTINGS -> globalSettingsViewModel.refreshIfStale()
            AdminVmTarget.USER_SCRIPTS_SETTINGS -> userScriptsSettingsViewModel.refreshIfStale()
            AdminVmTarget.USER_SCRIPT_LIBRARY -> userScriptLibraryViewModel.refreshIfStale()
            AdminVmTarget.USER_AGENT -> userAgentAdminViewModel.refreshIfStale()
            AdminVmTarget.SANDBOX_POLICY -> sandboxPolicyViewModel.refreshIfStale()
            AdminVmTarget.CREATE_LITE_APP -> createLiteAppViewModel.refreshIfStale()
            AdminVmTarget.LITE_APPS_LIBRARY -> liteAppsLibraryViewModel.refreshIfStale()
            null -> Unit
        }
    }

    private fun notifySiblingTargetsChanged(targets: Set<AdminVmTarget>) {
        syncSiblingTargetsOnMutation(
            activeRoute = activeAdminRoute,
            targets = targets,
            refreshAdminHome = adminHomeViewModel::refreshFromPersistence,
            markAdminHomeStale = adminHomeViewModel::markStale,
            refreshGlobalSettings = globalSettingsViewModel::refreshFromPersistence,
            markGlobalSettingsStale = globalSettingsViewModel::markStale,
            refreshUserScriptsSettings = userScriptsSettingsViewModel::refreshFromPersistence,
            markUserScriptsSettingsStale = userScriptsSettingsViewModel::markStale,
            refreshUserScriptLibrary = userScriptLibraryViewModel::refreshFromPersistence,
            markUserScriptLibraryStale = userScriptLibraryViewModel::markStale,
            refreshUserAgentAdmin = userAgentAdminViewModel::refreshFromPersistence,
            markUserAgentAdminStale = userAgentAdminViewModel::markStale,
            refreshSandboxPolicy = sandboxPolicyViewModel::refreshFromPersistence,
            markSandboxPolicyStale = sandboxPolicyViewModel::markStale,
            refreshCreateLiteApp = createLiteAppViewModel::refreshFromPersistence,
            markCreateLiteAppStale = createLiteAppViewModel::markStale,
            refreshLiteAppsLibrary = liteAppsLibraryViewModel::refreshFromPersistence,
            markLiteAppsLibraryStale = liteAppsLibraryViewModel::markStale,
        )
    }

    override fun onDestroy() {
        safLaunchers.cancelJobs()
        externalScriptReadJob?.cancel()
        externalScriptReadJob = null
        navCommands.close()
        if (::appContainer.isInitialized) {
            gatewaysHolder.browserRoleGateway.detachHost(this)
        }
        super.onDestroy()
    }

    private fun launchOneShotStartupTasks() {
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                appContainer.prefsRepository.incrementTimesLaunched()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Non-fatal launch counter failure must not block Admin UI.
            }
            try {
                appContainer.seedBundledBlockListsIfEmpty()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Best-effort offline blocklist seeding.
            }
            try {
                appContainer.seedBundledUserAgentsIfEmpty()
            } catch (ce: CancellationException) {
                throw ce
            } catch (_: Throwable) {
                // Best-effort offline User-Agent preset seeding.
            }
        }
    }

    private fun collectViewModelUpdates() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    adminHomeViewModel.effects.collect { effect ->
                        handleHomeEffect(effect)
                    }
                }
                launch {
                    createLiteAppViewModel.effects.collect { effect ->
                        handleCreateLiteAppEffect(effect)
                    }
                }
                launch {
                    liteAppsLibraryViewModel.effects.collect { effect ->
                        handleLiteAppsLibraryEffect(effect)
                    }
                }
                launch {
                    globalSettingsViewModel.effects.collect { effect ->
                        handleSettingsEffect(effect)
                    }
                }
                launch {
                    userScriptsSettingsViewModel.effects.collect { effect ->
                        handleUserScriptsSettingsEffect(effect)
                    }
                }
                launch {
                    textFileEditorViewModel.effects.collect { effect ->
                        handleTextFileEditorEffect(effect)
                    }
                }
                launch {
                    userScriptLibraryViewModel.effects.collect { effect ->
                        handleUserScriptLibraryEffect(effect)
                    }
                }
                launch {
                    backupRestoreViewModel.effects.collect { effect ->
                        handleBackupRestoreEffect(effect)
                    }
                }
                launch {
                    userAgentAdminViewModel.effects.collect { effect ->
                        handleUserAgentEffect(effect)
                    }
                }
                launch {
                    sandboxPolicyViewModel.effects.collect { effect ->
                        handleSandboxPolicyEffect(effect)
                    }
                }
            }
        }
    }

    private fun dismissAllModals() {
        adminHomeViewModel.onEvent(AdminHomeEvent.DismissModal)
        createLiteAppViewModel.onEvent(CreateLiteAppEvent.DismissModal)
        liteAppsLibraryViewModel.onEvent(LiteAppsLibraryEvent.DismissModal)
        globalSettingsViewModel.onEvent(GlobalSettingsEvent.DismissModal)
        userScriptsSettingsViewModel.dismissModal()
        textFileEditorViewModel.dismissModal()
        userScriptLibraryViewModel.dismissModal()
        backupRestoreViewModel.dismissModal()
        userAgentAdminViewModel.onEvent(UserAgentAdminEvent.DismissModal)
        sandboxPolicyViewModel.onEvent(SandboxPolicyEvent.DismissModal)
    }

    private fun handleExternalScriptViewIntent(intent: Intent) {
        val uriString = runCatching { intent.data?.toString() }.getOrNull()?.trim()
        if (uriString.isNullOrEmpty()) {
            showToast(AdminToastKey.USERSCRIPT_READ_FAILED)
            return
        }
        navCommands.trySend(AdminNavCommand.ResetToRootAndNavigate(AdminRoute.UserScriptsSettings))
        externalScriptReadJob?.cancel()
        externalScriptReadJob = lifecycleScope.launch {
            val readResult = gatewaysHolder.userScriptTransferGateway.readExternalScriptUri(uriString)
            readResult.onSuccess { payload ->
                userScriptsSettingsViewModel.onEvent(
                    UserScriptsSettingsEvent.PresentExternalScriptReview(
                        suggestedFileName = payload.suggestedFileName,
                        rawSource = payload.rawSource,
                    ),
                )
            }.onFailure {
                showToast(AdminToastKey.USERSCRIPT_READ_FAILED)
            }
        }
    }

    private suspend fun handleHomeEffect(effect: AdminHomeEffect) {
        when (effect) {
            is AdminHomeEffect.LaunchLiteApp -> launchLiteApp(effect.request)
            AdminHomeEffect.NotifyOtherViewModelsChanged -> {
                notifySiblingTargetsChanged(AdminActivityPolicy.SIBLING_TARGETS_FROM_HOME)
            }
            is AdminHomeEffect.ShowToast -> showToast(effect.key, effect.arg)
        }
    }

    private suspend fun handleCreateLiteAppEffect(effect: CreateLiteAppEffect) {
        when (effect) {
            CreateLiteAppEffect.LaunchLocalIconPicker -> safLaunchers.launchIconPicker()
            CreateLiteAppEffect.NavigateBackToHome -> {
                navCommands.trySend(AdminNavCommand.ResetToRootAndNavigate(AdminRoute.Home))
            }
            is CreateLiteAppEffect.LaunchLiteApp -> launchLiteApp(effect.request)
            CreateLiteAppEffect.NotifyHomeChanged -> {
                notifySiblingTargetsChanged(AdminActivityPolicy.SIBLING_TARGETS_FROM_CREATE)
            }
            is CreateLiteAppEffect.ShowToast -> showToast(effect.key, effect.arg)
        }
    }

    private suspend fun handleLiteAppsLibraryEffect(effect: LiteAppsLibraryEffect) {
        when (effect) {
            is LiteAppsLibraryEffect.NavigateToCreateWithPrefill -> {
                navCommands.trySend(AdminNavCommand.PushRoute(effect.route))
            }
            is LiteAppsLibraryEffect.LaunchLiteApp -> launchLiteApp(effect.request)
            LiteAppsLibraryEffect.NotifyHomeChanged -> {
                notifySiblingTargetsChanged(AdminActivityPolicy.SIBLING_TARGETS_FROM_LIBRARY)
            }
            is LiteAppsLibraryEffect.ShowToast -> showToast(effect.key, effect.arg)
        }
    }

    private fun handleSettingsEffect(effect: GlobalSettingsEffect) {
        when (effect) {
            GlobalSettingsEffect.RequestNotificationPermission -> safLaunchers.requestNotificationPermissionIfNeeded()
            GlobalSettingsEffect.NavigateToDebug -> {
                navCommands.trySend(AdminNavCommand.PushRoute(AdminRoute.Debug))
            }
            is GlobalSettingsEffect.CopyToClipboard -> copyTextToClipboard(effect.text)
            GlobalSettingsEffect.NotifyHomeChanged -> {
                notifySiblingTargetsChanged(AdminActivityPolicy.SIBLING_TARGETS_FROM_SETTINGS)
            }
            is GlobalSettingsEffect.LaunchExportSandboxConfigJson -> {
                safLaunchers.launchSandboxConfigExportCreator(effect.suggestedFileName)
            }
            GlobalSettingsEffect.LaunchImportSandboxConfigJson -> {
                safLaunchers.launchSandboxConfigImportPicker()
            }
            is GlobalSettingsEffect.ShowToast -> showToast(effect.key, effect.arg)
        }
    }

    private fun handleSandboxPolicyEffect(effect: SandboxPolicyEffect) {
        when (effect) {
            SandboxPolicyEffect.NotifySandboxDataChanged -> {
                notifySiblingTargetsChanged(AdminActivityPolicy.SIBLING_TARGETS_FROM_SANDBOX_POLICY)
            }
            is SandboxPolicyEffect.ShowToast -> showToast(effect.key, effect.arg)
        }
    }

    private fun handleUserScriptsSettingsEffect(effect: UserScriptsSettingsEffect) {
        when (effect) {
            UserScriptsSettingsEffect.OpenLocalScriptPicker -> safLaunchers.launchUserScriptPicker()
            is UserScriptsSettingsEffect.NavigateToEditor -> {
                navCommands.trySend(AdminNavCommand.PushRoute(AdminRoute.TextFileEditor(effect.fileName)))
            }
            UserScriptsSettingsEffect.NavigateToLibrary -> {
                navCommands.trySend(AdminNavCommand.PushRoute(AdminRoute.UserScriptLibrary))
            }
            UserScriptsSettingsEffect.NotifyScriptsChanged -> {
                notifySiblingTargetsChanged(AdminActivityPolicy.SIBLING_TARGETS_FROM_USER_SCRIPTS_SETTINGS)
            }
            is UserScriptsSettingsEffect.ShowToast -> showToast(effect.key, effect.arg)
        }
    }

    private fun handleTextFileEditorEffect(effect: TextFileEditorEffect) {
        when (effect) {
            TextFileEditorEffect.NavigateBackFromEditor -> {
                navCommands.trySend(AdminNavCommand.PopBack)
            }
            TextFileEditorEffect.NotifyScriptsChanged -> {
                notifySiblingTargetsChanged(AdminActivityPolicy.SIBLING_TARGETS_FROM_TEXT_EDITOR)
            }
            is TextFileEditorEffect.ShowToast -> showToast(effect.key, effect.arg)
        }
    }

    private fun handleUserScriptLibraryEffect(effect: UserScriptLibraryEffect) {
        when (effect) {
            UserScriptLibraryEffect.NotifyScriptsChanged -> {
                notifySiblingTargetsChanged(AdminActivityPolicy.SIBLING_TARGETS_FROM_USER_SCRIPT_LIBRARY)
            }
            is UserScriptLibraryEffect.ShowToast -> showToast(effect.key, effect.arg)
        }
    }

    private fun handleBackupRestoreEffect(effect: BackupRestoreEffect) {
        when (effect) {
            is BackupRestoreEffect.LaunchCreateSingleBackupDocument -> {
                safLaunchers.launchSingleBackupCreator(effect.suggestedFileName)
            }
            BackupRestoreEffect.LaunchSelectBackupDirectory -> {
                safLaunchers.launchBackupDirectoryPicker()
            }
            BackupRestoreEffect.LaunchPickRestoreArchives -> {
                safLaunchers.launchRestoreArchivesPicker()
            }
            BackupRestoreEffect.NotifyLiteAppsRestored -> {
                notifySiblingTargetsChanged(AdminActivityPolicy.ALL_REFRESHABLE_TARGETS)
            }
            is BackupRestoreEffect.ShowToast -> showToast(effect.key, effect.arg)
        }
    }

    private fun handleUserAgentEffect(effect: UserAgentAdminEffect) {
        when (effect) {
            is UserAgentAdminEffect.LaunchExportJson -> {
                safLaunchers.launchUserAgentExportCreator(effect.suggestedFileName)
            }
            UserAgentAdminEffect.LaunchImportJson -> {
                safLaunchers.launchUserAgentImportPicker()
            }
            is UserAgentAdminEffect.ShowToast -> {
                showToast(effect.key, effect.arg)
                if (effect.key == AdminToastKey.UA_PRESET_SAVED ||
                    effect.key == AdminToastKey.UA_PRESET_DELETED ||
                    effect.key == AdminToastKey.UA_BACKUP_RESTORED
                ) {
                    notifySiblingTargetsChanged(AdminActivityPolicy.SIBLING_TARGETS_FROM_USER_AGENT)
                }
            }
        }
    }

    private suspend fun launchLiteApp(request: LiteAppLaunchRequest) {
        try {
            appContainer.createActivityRouter(this@AdminActivity).routeLaunchRequest(request)
        } catch (ce: CancellationException) {
            throw ce
        } catch (_: Throwable) {
            showToast(AdminToastKey.OPERATION_FAILED)
        }
    }

    private fun copyTextToClipboard(text: String) {
        val clipboard = getSystemService(ClipboardManager::class.java) ?: return
        clipboard.setPrimaryClip(ClipData.newPlainText(CLIPBOARD_TEXT_LABEL, text))
    }

    private fun showToast(key: AdminToastKey, formatArg: String? = null) {
        val cleanArg = formatArg?.trim()?.takeIf { it.isNotEmpty() }
        val resId = toastStringRes(key = key, hasFormatArg = cleanArg != null)
        val arg = cleanArg?.takeIf { supportsFormatArg(key) }
        val message = if (arg != null) getString(resId, arg) else getString(resId)
        Toast.makeText(this@AdminActivity, message, Toast.LENGTH_SHORT).show()
    }

    private sealed interface AdminNavCommand {
        data class ResetToRootAndNavigate(val route: AdminRoute) : AdminNavCommand
        data class PushRoute(val route: AdminRoute) : AdminNavCommand
        data object PopBack : AdminNavCommand
    }

    internal class AdminGatewaysViewModel(
        appContainer: LiteBoxAppContainer,
    ) : ViewModel() {
        val iconPngDecoder: IconPngDecoder = IconPngDecoder(
            context = appContainer.appContext,
            imageLoader = appContainer.imageLoader,
        )
        val biometricCapabilityGateway: AndroidBiometricCapabilityGateway =
            AndroidBiometricCapabilityGateway(appContainer.appContext)
        val proxyTestGateway: ProxyTestGateway = ProxyTestGateway { config ->
            SandboxProxyTester.testConnection(config)
        }
        val sandboxConfigTransferGateway: AndroidSandboxConfigTransferGateway =
            AndroidSandboxConfigTransferGateway(appContainer.appContext)
        val sandboxRuntimeGateway: AndroidSandboxRuntimeGateway = AndroidSandboxRuntimeGateway(
            context = appContainer.appContext,
            processController = appContainer.sandboxProcessController,
            idleReaper = appContainer.sandboxIdleReaper,
            sslOverrideRepositoryStore = appContainer.sslOverrideRepositoryStore,
            sandboxActivityRepository = appContainer.sandboxActivityRepository,
            activeCustomProfileHostCountFn = BrowserActivity.Companion::activeHostCountFor,
            closeCustomProfileTasksFn = { profileId ->
                SandboxActivityMapper.closeCustomProfileTasks(appContainer.appContext, profileId)
            },
            snapshotCustomProfileTasksFn = { profileId ->
                SandboxActivityMapper.countCustomProfileTasks(appContainer.appContext, profileId)
            },
            isMultiProfileSupportedFn = biometricCapabilityGateway::isMultiProfileSupported,
            ensureMigratedFn = { appContainer.storageV2Migrator.migrateIfNeeded() },
        )
        val webDataCleanerGateway: AndroidWebDataCleanerGateway = AndroidWebDataCleanerGateway(
            context = appContainer.appContext,
            processController = appContainer.sandboxProcessController,
            sandboxPolicyRepository = appContainer.sandboxPolicyRepository,
            sslOverrideRepositoryStore = appContainer.sslOverrideRepositoryStore,
            sandboxActivityRepository = appContainer.sandboxActivityRepository,
            activeCustomProfileHostCountFn = BrowserActivity.Companion::activeHostCountFor,
            closeCustomProfileTasksFn = { profileId ->
                SandboxActivityMapper.closeCustomProfileTasks(appContainer.appContext, profileId)
            },
            isMultiProfileSupportedFn = biometricCapabilityGateway::isMultiProfileSupported,
            ensureMigratedFn = { appContainer.storageV2Migrator.migrateIfNeeded() },
        )
        val browserRoleGateway: AndroidBrowserRoleGateway =
            AndroidBrowserRoleGateway(appContainer.appContext)
        val shortcutPinGateway: AndroidShortcutPinGateway =
            AndroidShortcutPinGateway(appContainer.appContext, appContainer.appShortcutsHelper)
        val workScheduleGateway: AndroidWorkScheduleGateway = AndroidWorkScheduleGateway(
            context = appContainer.appContext,
            workScheduler = appContainer.workScheduler,
            feedSyncCoordinator = appContainer.feedSyncCoordinator,
        )
        val userScriptTransferGateway: AndroidUserScriptTransferGateway =
            AndroidUserScriptTransferGateway(appContainer.appContext)
        val backupArchiveGateway: AndroidBackupArchiveGateway =
            AndroidBackupArchiveGateway(appContainer.appContext)
        val userAgentConfigTransferGateway: AndroidUserAgentConfigTransferGateway =
            AndroidUserAgentConfigTransferGateway(appContainer.appContext)
    }

    internal enum class AdminVmTarget {
        HOME,
        GLOBAL_SETTINGS,
        USER_SCRIPTS_SETTINGS,
        USER_SCRIPT_LIBRARY,
        USER_AGENT,
        SANDBOX_POLICY,
        CREATE_LITE_APP,
        LITE_APPS_LIBRARY,
    }

    internal companion object {
        private const val ASSET_LITEAPPS_LIBRARY: String = "liteapps-library.json"
        private const val ASSET_USERSCRIPTS_LIBRARY: String = "userscripts-library.json"
        private const val CLIPBOARD_TEXT_LABEL: String = "LiteBox"

        /** Returns `true` when [isPhoenixProcess] indicates `:phoenix`, aborting Admin startup cleanly. */
        internal fun shouldAbortStartup(isPhoenixProcess: Boolean): Boolean =
            AdminActivityPolicy.shouldAbortStartup(isPhoenixProcess)

        /** Returns `true` only when [intent] is `ACTION_VIEW` carrying a `content://` URI for UserScript intake. */
        internal fun isExternalScriptViewIntent(intent: Intent?): Boolean =
            AdminActivityPolicy.isExternalScriptViewIntent(intent)

        /** Pure-JVM check matching `ACTION_VIEW` paired with a `content://` URI string. */
        internal fun isExternalScriptViewIntent(
            action: String?,
            dataUriString: String?,
        ): Boolean = AdminActivityPolicy.isExternalScriptViewIntent(action, dataUriString)

        /** Returns `true` when [key] formats a single `%1$s` argument when supplied. */
        internal fun supportsFormatArg(key: AdminToastKey): Boolean =
            AdminToastStrings.supportsFormatArg(key)

        /** Safely extracts [ai.id.vasperalabs.litebox.core.model.LaunchIntentExtras.EXTRA_DESTINATION] (or fallback ID) from [intent]. */
        internal fun resolveAdminDestinationFromExtras(intent: Intent?): AdminDestination =
            AdminActivityPolicy.resolveAdminDestinationFromExtras(intent)

        /** Maps raw destination wire extras safely to [AdminDestination], defaulting to [AdminDestination.HOME]. */
        internal fun resolveAdminDestinationFromExtras(
            destinationExtra: String?,
            destinationIdFallback: String? = null,
        ): AdminDestination = AdminActivityPolicy.resolveAdminDestinationFromExtras(
            destinationExtra = destinationExtra,
            destinationIdFallback = destinationIdFallback,
        )

        /** Resolves [intent] extras to an [AdminRoute], deep-linking `SANDBOX_SETTINGS` + `EXTRA_SANDBOX_ID` to `SandboxPolicyEditor`. */
        internal fun resolveAdminRouteFromExtras(intent: Intent?): AdminRoute =
            AdminActivityPolicy.resolveAdminRouteFromExtras(intent)

        /** Pure-JVM route resolver deep-linking `SANDBOX_SETTINGS` + valid `EXTRA_SANDBOX_ID` to [AdminRoute.SandboxPolicyEditor]. */
        internal fun resolveAdminRouteFromExtras(
            destinationExtra: String?,
            destinationIdFallback: String? = null,
            sandboxIdExtra: String? = null,
        ): AdminRoute = AdminActivityPolicy.resolveAdminRouteFromExtras(
            destinationExtra = destinationExtra,
            destinationIdFallback = destinationIdFallback,
            sandboxIdExtra = sandboxIdExtra,
        )

        /** Maps every [AdminToastKey] exhaustively to its `:app` localized string resource ID. */
        @StringRes
        internal fun toastStringRes(key: AdminToastKey, hasFormatArg: Boolean = false): Int =
            AdminToastStrings.toastStringRes(key = key, hasFormatArg = hasFormatArg)

        internal fun resolveVmTargetForRoute(route: AdminRoute?): AdminVmTarget? =
            AdminActivityPolicy.resolveVmTargetForRoute(route)

        /** Refreshes only the active route's ViewModel on host start and marks inactive ViewModels stale. */
        internal fun refreshViewModelsOnHostStart(
            activeRoute: AdminRoute,
            refreshAdminHome: () -> Unit,
            markAdminHomeStale: () -> Unit,
            refreshGlobalSettings: () -> Unit,
            markGlobalSettingsStale: () -> Unit,
            refreshUserScriptsSettings: () -> Unit,
            markUserScriptsSettingsStale: () -> Unit,
            refreshUserScriptLibrary: () -> Unit,
            markUserScriptLibraryStale: () -> Unit,
            refreshUserAgentAdmin: () -> Unit,
            markUserAgentAdminStale: () -> Unit,
            refreshSandboxPolicy: () -> Unit,
            markSandboxPolicyStale: () -> Unit,
            refreshCreateLiteApp: () -> Unit,
            markCreateLiteAppStale: () -> Unit,
            refreshLiteAppsLibrary: () -> Unit,
            markLiteAppsLibraryStale: () -> Unit,
        ) = AdminActivityPolicy.refreshViewModelsOnHostStart(
            activeRoute = activeRoute,
            refreshAdminHome = refreshAdminHome,
            markAdminHomeStale = markAdminHomeStale,
            refreshGlobalSettings = refreshGlobalSettings,
            markGlobalSettingsStale = markGlobalSettingsStale,
            refreshUserScriptsSettings = refreshUserScriptsSettings,
            markUserScriptsSettingsStale = markUserScriptsSettingsStale,
            refreshUserScriptLibrary = refreshUserScriptLibrary,
            markUserScriptLibraryStale = markUserScriptLibraryStale,
            refreshUserAgentAdmin = refreshUserAgentAdmin,
            markUserAgentAdminStale = markUserAgentAdminStale,
            refreshSandboxPolicy = refreshSandboxPolicy,
            markSandboxPolicyStale = markSandboxPolicyStale,
            refreshCreateLiteApp = refreshCreateLiteApp,
            markCreateLiteAppStale = markCreateLiteAppStale,
            refreshLiteAppsLibrary = refreshLiteAppsLibrary,
            markLiteAppsLibraryStale = markLiteAppsLibraryStale,
        )

        /** Immediately refreshes only an active affected target and marks inactive affected targets stale. */
        internal fun syncSiblingTargetsOnMutation(
            activeRoute: AdminRoute,
            targets: Set<AdminVmTarget>,
            refreshAdminHome: () -> Unit,
            markAdminHomeStale: () -> Unit,
            refreshGlobalSettings: () -> Unit,
            markGlobalSettingsStale: () -> Unit,
            refreshUserScriptsSettings: () -> Unit,
            markUserScriptsSettingsStale: () -> Unit,
            refreshUserScriptLibrary: () -> Unit,
            markUserScriptLibraryStale: () -> Unit,
            refreshUserAgentAdmin: () -> Unit,
            markUserAgentAdminStale: () -> Unit,
            refreshSandboxPolicy: () -> Unit,
            markSandboxPolicyStale: () -> Unit,
            refreshCreateLiteApp: () -> Unit,
            markCreateLiteAppStale: () -> Unit,
            refreshLiteAppsLibrary: () -> Unit,
            markLiteAppsLibraryStale: () -> Unit,
        ) = AdminActivityPolicy.syncSiblingTargetsOnMutation(
            activeRoute = activeRoute,
            targets = targets,
            refreshAdminHome = refreshAdminHome,
            markAdminHomeStale = markAdminHomeStale,
            refreshGlobalSettings = refreshGlobalSettings,
            markGlobalSettingsStale = markGlobalSettingsStale,
            refreshUserScriptsSettings = refreshUserScriptsSettings,
            markUserScriptsSettingsStale = markUserScriptsSettingsStale,
            refreshUserScriptLibrary = refreshUserScriptLibrary,
            markUserScriptLibraryStale = markUserScriptLibraryStale,
            refreshUserAgentAdmin = refreshUserAgentAdmin,
            markUserAgentAdminStale = markUserAgentAdminStale,
            refreshSandboxPolicy = refreshSandboxPolicy,
            markSandboxPolicyStale = markSandboxPolicyStale,
            refreshCreateLiteApp = refreshCreateLiteApp,
            markCreateLiteAppStale = markCreateLiteAppStale,
            refreshLiteAppsLibrary = refreshLiteAppsLibrary,
            markLiteAppsLibraryStale = markLiteAppsLibraryStale,
        )
    }
}
