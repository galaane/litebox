package com.galaane.litebox.feature.admin.ui

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.toRoute
import com.galaane.litebox.core.ui.motion.LiteBoxMotion
import com.galaane.litebox.core.ui.theme.MaterialYouColorsScreen
import com.galaane.litebox.feature.admin.AdminRoute
import com.galaane.litebox.feature.admin.backup.BackupRestoreEvent
import com.galaane.litebox.feature.admin.backup.BackupRestoreUiState
import com.galaane.litebox.feature.admin.create.CreateLiteAppEvent
import com.galaane.litebox.feature.admin.create.CreateLiteAppUiState
import com.galaane.litebox.feature.admin.create.LibraryUiState
import com.galaane.litebox.feature.admin.create.LiteAppsLibraryEvent
import com.galaane.litebox.feature.admin.home.AdminHomeEvent
import com.galaane.litebox.feature.admin.home.AdminHomeUiState
import com.galaane.litebox.feature.admin.sandbox.SandboxPolicyEvent
import com.galaane.litebox.feature.admin.sandbox.SandboxPolicyUiState
import com.galaane.litebox.feature.admin.settings.GlobalSettingsEvent
import com.galaane.litebox.feature.admin.settings.GlobalSettingsUiState
import com.galaane.litebox.feature.admin.useragent.UserAgentAdminEvent
import com.galaane.litebox.feature.admin.useragent.UserAgentAdminUiState
import com.galaane.litebox.feature.admin.userscripts.TextFileEditorEvent
import com.galaane.litebox.feature.admin.userscripts.TextFileEditorUiState
import com.galaane.litebox.feature.admin.userscripts.UserScriptLibraryEvent
import com.galaane.litebox.feature.admin.userscripts.UserScriptLibraryUiState
import com.galaane.litebox.feature.admin.userscripts.UserScriptsSettingsEvent
import com.galaane.litebox.feature.admin.userscripts.UserScriptsUiState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

/**
 * Type-safe Compose `NavHost` hosting all 17 `:feature:admin` destinations plus in-window [AdminModalHost].
 *
 * Collects ViewModel `StateFlow`s strictly per active destination/modal rather than at the Activity root,
 * slicing [GlobalSettingsUiState] by screen so unrelated setting changes do not trigger cross-screen recomposition.
 */
@Composable
fun AdminNavHost(
    navController: NavHostController,
    homeStateFlow: StateFlow<AdminHomeUiState>,
    onHomeEvent: (AdminHomeEvent) -> Unit,
    createStateFlow: StateFlow<CreateLiteAppUiState>,
    onCreateLiteAppEvent: (CreateLiteAppEvent) -> Unit,
    libraryStateFlow: StateFlow<LibraryUiState>,
    onLiteAppsLibraryEvent: (LiteAppsLibraryEvent) -> Unit,
    settingsStateFlow: StateFlow<GlobalSettingsUiState>,
    onSettingsEvent: (GlobalSettingsEvent) -> Unit,
    userScriptsStateFlow: StateFlow<UserScriptsUiState>,
    onUserScriptsSettingsEvent: (UserScriptsSettingsEvent) -> Unit,
    editorStateFlow: StateFlow<TextFileEditorUiState>,
    onTextFileEditorEvent: (TextFileEditorEvent) -> Unit,
    userScriptLibraryStateFlow: StateFlow<UserScriptLibraryUiState>,
    onUserScriptLibraryEvent: (UserScriptLibraryEvent) -> Unit,
    backupStateFlow: StateFlow<BackupRestoreUiState>,
    onBackupEvent: (BackupRestoreEvent) -> Unit,
    onCopyHex: (String) -> Unit,
    onEnterSandboxes: () -> Unit,
    onEnterContentBlocker: () -> Unit,
    onEnterDebug: () -> Unit,
    userAgentStateFlow: StateFlow<UserAgentAdminUiState>,
    onUserAgentEvent: (UserAgentAdminEvent) -> Unit,
    onEnterUserAgentSettings: () -> Unit,
    sandboxPolicyStateFlow: StateFlow<SandboxPolicyUiState>,
    onSandboxPolicyEvent: (SandboxPolicyEvent) -> Unit,
    onEnterSandboxPolicyEditor: (String) -> Unit,
    modifier: Modifier = Modifier,
    onActiveRouteChanged: (AdminRoute) -> Unit = {},
) {
    val navigateSingleTop: (AdminRoute) -> Unit = remember(navController) {
        { route ->
            navController.navigate(route) {
                launchSingleTop = true
            }
        }
    }
    val navigateBack: () -> Unit = remember(navController) {
        { navController.popBackStack() }
    }

    val latestOnActiveRouteChanged by rememberUpdatedState(onActiveRouteChanged)
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = remember(backStackEntry) {
        resolveAdminRoute(backStackEntry)
    }
    LaunchedEffect(currentRoute) {
        latestOnActiveRouteChanged(currentRoute)
    }

    Box(modifier = modifier.fillMaxSize()) {
        NavHost(
            navController = navController,
            startDestination = AdminRoute.Home,
            modifier = Modifier.fillMaxSize(),
            enterTransition = { LiteBoxMotion.navEnterTransition() },
            exitTransition = { LiteBoxMotion.navExitTransition() },
            popEnterTransition = { LiteBoxMotion.navPopEnterTransition() },
            popExitTransition = { LiteBoxMotion.navPopExitTransition() },
            predictivePopEnterTransition = { swipeEdge ->
                LiteBoxMotion.navPredictivePopEnterTransition(swipeEdge)
            },
            predictivePopExitTransition = { swipeEdge ->
                LiteBoxMotion.navPredictivePopExitTransition(swipeEdge)
            },
        ) {
            composable<AdminRoute.Home> {
                val homeState by homeStateFlow.collectAsStateWithLifecycle()
                HomeScreen(
                    state = homeState,
                    onEvent = onHomeEvent,
                    onOpenLibrary = { navigateSingleTop(AdminRoute.LiteAppsLibrary) },
                    onOpenSettings = { navigateSingleTop(AdminRoute.MainSettings) },
                    onCreateLiteApp = { navigateSingleTop(AdminRoute.CreateLiteApp()) },
                    onOpenSandboxes = { navigateSingleTop(AdminRoute.SandboxSettings) },
                )
            }

            composable<AdminRoute.CreateLiteApp> { entry ->
                val route = entry.toRoute<AdminRoute.CreateLiteApp>()
                val initGuard: EntryInitGuardViewModel = viewModel(viewModelStoreOwner = entry)
                LaunchedEffect(entry.id) {
                    if (!initGuard.initialized) {
                        initGuard.initialized = true
                        onCreateLiteAppEvent(
                            CreateLiteAppEvent.PrepareCreateForm(
                                prefillName = route.prefillName,
                                prefillUrl = route.prefillUrl,
                                prefillThemeColorHex = route.prefillThemeColorHex,
                                prefillSearchUrl = route.prefillSearchUrl,
                                prefillFeedUrl = route.prefillFeedUrl,
                            ),
                        )
                    }
                }
                val createState by createStateFlow.collectAsStateWithLifecycle()
                CreateLiteAppScreen(
                    state = createState,
                    onBack = navigateBack,
                    onEvent = onCreateLiteAppEvent,
                )
            }

            composable<AdminRoute.LiteAppsLibrary> { entry ->
                val initGuard: EntryInitGuardViewModel = viewModel(viewModelStoreOwner = entry)
                LaunchedEffect(entry.id) {
                    if (!initGuard.initialized) {
                        initGuard.initialized = true
                        onLiteAppsLibraryEvent(LiteAppsLibraryEvent.LoadLibrary())
                    }
                }
                val libraryState by libraryStateFlow.collectAsStateWithLifecycle()
                LiteAppsLibraryScreen(
                    state = libraryState,
                    onBack = navigateBack,
                    onEvent = onLiteAppsLibraryEvent,
                )
            }

            composable<AdminRoute.MainSettings> {
                val settingsState = collectSettingsSlice(settingsStateFlow) { s ->
                    GlobalSettingsUiState(
                        isDefaultBrowser = s.isDefaultBrowser,
                        canRequestDefaultBrowserRole = s.canRequestDefaultBrowserRole,
                    )
                }
                MainSettingsScreen(
                    state = settingsState,
                    onBack = navigateBack,
                    onNavigate = navigateSingleTop,
                    onEvent = onSettingsEvent,
                )
            }

            composable<AdminRoute.LiteAppsSettings> {
                val settingsState = collectSettingsSlice(settingsStateFlow) { s ->
                    GlobalSettingsUiState(
                        darkMode = s.darkMode,
                        toolbarPosition = s.toolbarPosition,
                        defaultSortOrder = s.defaultSortOrder,
                        createHomeScreenIcons = s.createHomeScreenIcons,
                        gesturesEnabled = s.gesturesEnabled,
                        openAfterDownloading = s.openAfterDownloading,
                        searchQueryUrl = s.searchQueryUrl,
                        feedNotificationsEnabled = s.feedNotificationsEnabled,
                        notificationsSyncFrequencySec = s.notificationsSyncFrequencySec,
                        isSyncingFeeds = s.isSyncingFeeds,
                        lastFeedSyncSummary = s.lastFeedSyncSummary,
                    )
                }
                val backupState by backupStateFlow.collectAsStateWithLifecycle()
                LiteAppsSettingsScreen(
                    state = settingsState,
                    backupState = backupState,
                    onBack = navigateBack,
                    onEvent = onSettingsEvent,
                    onBackupEvent = onBackupEvent,
                )
            }

            composable<AdminRoute.SandboxSettings> { entry ->
                LaunchedEffect(entry.id) {
                    onEnterSandboxes()
                }
                val settingsState = collectSettingsSlice(settingsStateFlow) { s ->
                    GlobalSettingsUiState(
                        sandboxes = s.sandboxes,
                        customProfiles = s.customProfiles,
                        supportsMultiProfile = s.supportsMultiProfile,
                        isTransferringSandboxConfig = s.isTransferringSandboxConfig,
                        totalActiveBrowserTasks = s.totalActiveBrowserTasks,
                        totalRunningSandboxProcesses = s.totalRunningSandboxProcesses,
                        totalRunningRssBytes = s.totalRunningRssBytes,
                        sandboxMaxConcurrentProcesses = s.sandboxMaxConcurrentProcesses,
                        sandboxIdleTimeoutMinutes = s.sandboxIdleTimeoutMinutes,
                        isLoadingSandboxes = s.isLoadingSandboxes,
                        isReapingIdleSandboxes = s.isReapingIdleSandboxes,
                    )
                }
                SandboxSettingsScreen(
                    state = settingsState,
                    onBack = navigateBack,
                    onEvent = onSettingsEvent,
                    onOpenSandboxPolicy = { sandboxId ->
                        navigateSingleTop(AdminRoute.SandboxPolicyEditor(sandboxId.routeKey))
                    },
                )
            }

            composable<AdminRoute.SandboxPolicyEditor> { entry ->
                val route = entry.toRoute<AdminRoute.SandboxPolicyEditor>()
                val initGuard: EntryInitGuardViewModel = viewModel(
                    key = route.sandboxId,
                    viewModelStoreOwner = entry,
                )
                LaunchedEffect(entry.id, route.sandboxId) {
                    if (!initGuard.initialized || initGuard.loadedKey != route.sandboxId) {
                        initGuard.initialized = true
                        initGuard.loadedKey = route.sandboxId
                        onEnterSandboxPolicyEditor(route.sandboxId)
                    }
                }
                val sandboxPolicyState by sandboxPolicyStateFlow.collectAsStateWithLifecycle()
                SandboxPolicyEditorScreen(
                    state = sandboxPolicyState,
                    onBack = navigateBack,
                    onEvent = onSandboxPolicyEvent,
                )
            }

            composable<AdminRoute.PrivacySettings> {
                val settingsState = collectSettingsSlice(settingsStateFlow) { s ->
                    GlobalSettingsUiState(
                        isAutofillSupported = s.isAutofillSupported,
                        trackingProtectionEnabled = s.trackingProtectionEnabled,
                        trackingUrlsRemovedCount = s.trackingUrlsRemovedCount,
                        isClearingData = s.isClearingData,
                    )
                }
                PrivacySettingsScreen(
                    state = settingsState,
                    onBack = navigateBack,
                    onEvent = onSettingsEvent,
                )
            }

            composable<AdminRoute.ContentBlockerSettings> { entry ->
                LaunchedEffect(entry.id) {
                    onEnterContentBlocker()
                }
                val settingsState = collectSettingsSlice(settingsStateFlow) { s ->
                    GlobalSettingsUiState(
                        blockLists = s.blockLists,
                        blockedHostCount = s.blockedHostCount,
                        contentBlockerLastFetchedMs = s.contentBlockerLastFetchedMs,
                        customContentBlockersUrl = s.customContentBlockersUrl,
                        isSyncingBlockLists = s.isSyncingBlockLists,
                        blockListErrorMessage = s.blockListErrorMessage,
                    )
                }
                ContentBlockerSettingsScreen(
                    state = settingsState,
                    onBack = navigateBack,
                    onEvent = onSettingsEvent,
                )
            }

            composable<AdminRoute.UserAgentSettings> { entry ->
                val initGuard: EntryInitGuardViewModel = viewModel(viewModelStoreOwner = entry)
                LaunchedEffect(entry.id) {
                    if (!initGuard.initialized) {
                        initGuard.initialized = true
                        onEnterUserAgentSettings()
                    }
                }
                val userAgentState by userAgentStateFlow.collectAsStateWithLifecycle()
                AdminUserAgentSettingsScreen(
                    state = userAgentState,
                    onBack = navigateBack,
                    onEvent = onUserAgentEvent,
                )
            }

            composable<AdminRoute.TagsSettings> {
                val homeState by homeStateFlow.collectAsStateWithLifecycle()
                TagsSettingsScreen(
                    state = homeState,
                    onBack = navigateBack,
                    onEvent = onHomeEvent,
                )
            }

            composable<AdminRoute.UserScriptsSettings> {
                val userScriptsState by userScriptsStateFlow.collectAsStateWithLifecycle()
                UserScriptsSettingsScreen(
                    state = userScriptsState,
                    onBack = navigateBack,
                    onOpenEditor = { fileName ->
                        navigateSingleTop(AdminRoute.TextFileEditor(fileName))
                    },
                    onOpenLibrary = { navigateSingleTop(AdminRoute.UserScriptLibrary) },
                    onEvent = onUserScriptsSettingsEvent,
                )
            }

            composable<AdminRoute.TextFileEditor> { entry ->
                val route = entry.toRoute<AdminRoute.TextFileEditor>()
                val initGuard: EntryInitGuardViewModel = viewModel(
                    key = route.fileName,
                    viewModelStoreOwner = entry,
                )
                LaunchedEffect(entry.id, route.fileName) {
                    if (!initGuard.initialized || initGuard.loadedKey != route.fileName) {
                        initGuard.initialized = true
                        initGuard.loadedKey = route.fileName
                        onTextFileEditorEvent(TextFileEditorEvent.LoadEditor(route.fileName))
                    }
                }
                val editorState by editorStateFlow.collectAsStateWithLifecycle()
                TextFileEditorScreen(
                    state = editorState,
                    onEvent = onTextFileEditorEvent,
                )
            }

            composable<AdminRoute.UserScriptLibrary> { entry ->
                val initGuard: EntryInitGuardViewModel = viewModel(viewModelStoreOwner = entry)
                LaunchedEffect(entry.id) {
                    if (!initGuard.initialized) {
                        initGuard.initialized = true
                        onUserScriptLibraryEvent(UserScriptLibraryEvent.LoadLibrary())
                    }
                }
                val userScriptLibraryState by userScriptLibraryStateFlow.collectAsStateWithLifecycle()
                UserScriptLibraryScreen(
                    state = userScriptLibraryState,
                    onBack = navigateBack,
                    onEvent = onUserScriptLibraryEvent,
                )
            }

            composable<AdminRoute.AboutSettings> {
                val settingsState = collectSettingsSlice(settingsStateFlow) { s ->
                    GlobalSettingsUiState(
                        appVersionName = s.appVersionName,
                        appVersionCode = s.appVersionCode,
                        rustCoreVersion = s.rustCoreVersion,
                        debugTapCount = s.debugTapCount,
                    )
                }
                AboutSettingsScreen(
                    state = settingsState,
                    onBack = navigateBack,
                    onEvent = onSettingsEvent,
                )
            }

            composable<AdminRoute.Debug> { entry ->
                LaunchedEffect(entry.id) {
                    onEnterDebug()
                }
                val settingsState = collectSettingsSlice(settingsStateFlow) { s ->
                    GlobalSettingsUiState(
                        diagnostics = s.diagnostics,
                    )
                }
                DebugScreen(
                    state = settingsState,
                    onBack = navigateBack,
                    onOpenMaterialYouColors = { navigateSingleTop(AdminRoute.MaterialYouColors) },
                    onEvent = onSettingsEvent,
                )
            }

            composable<AdminRoute.MaterialYouColors> {
                MaterialYouColorsScreen(
                    onBack = navigateBack,
                    onCopyHex = onCopyHex,
                )
            }
        }

        AdminModalHost(
            homeStateFlow = homeStateFlow,
            onHomeEvent = onHomeEvent,
            onExportLiteApp = { key, name ->
                onBackupEvent(BackupRestoreEvent.OpenSingleExport(key, name))
            },
            createStateFlow = createStateFlow,
            onCreateLiteAppEvent = onCreateLiteAppEvent,
            libraryStateFlow = libraryStateFlow,
            onLiteAppsLibraryEvent = onLiteAppsLibraryEvent,
            settingsStateFlow = settingsStateFlow,
            onSettingsEvent = onSettingsEvent,
            userScriptsStateFlow = userScriptsStateFlow,
            onUserScriptsSettingsEvent = onUserScriptsSettingsEvent,
            editorStateFlow = editorStateFlow,
            onTextFileEditorEvent = onTextFileEditorEvent,
            userScriptLibraryStateFlow = userScriptLibraryStateFlow,
            onUserScriptLibraryEvent = onUserScriptLibraryEvent,
            backupStateFlow = backupStateFlow,
            onBackupEvent = onBackupEvent,
            userAgentStateFlow = userAgentStateFlow,
            onUserAgentEvent = onUserAgentEvent,
            sandboxPolicyStateFlow = sandboxPolicyStateFlow,
            onSandboxPolicyEvent = onSandboxPolicyEvent,
        )
    }
}

@Composable
private inline fun collectSettingsSlice(
    settingsStateFlow: StateFlow<GlobalSettingsUiState>,
    crossinline slice: (GlobalSettingsUiState) -> GlobalSettingsUiState,
): GlobalSettingsUiState {
    val flowSlice = remember(settingsStateFlow) {
        settingsStateFlow.prepareSlice { slice(it) }
    }
    val state by flowSlice.flow.collectAsStateWithLifecycle(initialValue = flowSlice.initial)
    return state
}

internal class FlowSlice<T>(
    val flow: Flow<T>,
    val initial: T,
)

internal fun <S, T> StateFlow<S>.prepareSlice(
    transform: (S) -> T,
): FlowSlice<T> = FlowSlice(
    flow = map(transform).distinctUntilChanged(),
    initial = transform(value),
)

private fun resolveAdminRoute(entry: NavBackStackEntry?): AdminRoute {
    val destination = entry?.destination ?: return AdminRoute.Home
    return when {
        destination.hasRoute<AdminRoute.Home>() -> AdminRoute.Home
        destination.hasRoute<AdminRoute.CreateLiteApp>() -> {
            runCatching { entry.toRoute<AdminRoute.CreateLiteApp>() }
                .getOrDefault(AdminRoute.CreateLiteApp())
        }
        destination.hasRoute<AdminRoute.LiteAppsLibrary>() -> AdminRoute.LiteAppsLibrary
        destination.hasRoute<AdminRoute.MainSettings>() -> AdminRoute.MainSettings
        destination.hasRoute<AdminRoute.LiteAppsSettings>() -> AdminRoute.LiteAppsSettings
        destination.hasRoute<AdminRoute.SandboxSettings>() -> AdminRoute.SandboxSettings
        destination.hasRoute<AdminRoute.SandboxPolicyEditor>() -> {
            runCatching { entry.toRoute<AdminRoute.SandboxPolicyEditor>() }
                .getOrDefault(AdminRoute.SandboxSettings)
        }
        destination.hasRoute<AdminRoute.PrivacySettings>() -> AdminRoute.PrivacySettings
        destination.hasRoute<AdminRoute.ContentBlockerSettings>() -> AdminRoute.ContentBlockerSettings
        destination.hasRoute<AdminRoute.UserAgentSettings>() -> AdminRoute.UserAgentSettings
        destination.hasRoute<AdminRoute.TagsSettings>() -> AdminRoute.TagsSettings
        destination.hasRoute<AdminRoute.UserScriptsSettings>() -> AdminRoute.UserScriptsSettings
        destination.hasRoute<AdminRoute.TextFileEditor>() -> {
            runCatching { entry.toRoute<AdminRoute.TextFileEditor>() }
                .getOrDefault(AdminRoute.UserScriptsSettings)
        }
        destination.hasRoute<AdminRoute.UserScriptLibrary>() -> AdminRoute.UserScriptLibrary
        destination.hasRoute<AdminRoute.AboutSettings>() -> AdminRoute.AboutSettings
        destination.hasRoute<AdminRoute.Debug>() -> AdminRoute.Debug
        destination.hasRoute<AdminRoute.MaterialYouColors>() -> AdminRoute.MaterialYouColors
        else -> AdminRoute.Home
    }
}

/**
 * Per-[NavBackStackEntry] initialization guard so one-shot route setup runs once per back-stack visit
 * and after process death, while surviving Activity configuration changes (rotation, resize, font scale).
 */
internal class EntryInitGuardViewModel : ViewModel() {
    var initialized: Boolean = false
    var loadedKey: String? = null
}
