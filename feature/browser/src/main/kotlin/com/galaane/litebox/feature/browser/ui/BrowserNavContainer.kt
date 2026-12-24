package com.galaane.litebox.feature.browser.ui

import android.view.View
import android.view.ViewGroup
import androidx.activity.compose.BackHandler
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.toRoute
import com.galaane.litebox.core.model.EndpointRole
import com.galaane.litebox.core.model.ReaderColorTheme
import com.galaane.litebox.core.model.ToolbarPosition
import com.galaane.litebox.core.ui.LocalInWindowModalBackEnabled
import com.galaane.litebox.core.ui.motion.LiteBoxMotion
import com.galaane.litebox.core.ui.theme.MaterialYouColorsScreen
import com.galaane.litebox.feature.browser.BrowserEvent
import com.galaane.litebox.feature.browser.BrowserUiState
import com.galaane.litebox.feature.browser.navigation.BrowserRoute
import com.galaane.litebox.feature.browser.reader.ReaderScreen
import com.galaane.litebox.feature.browser.reader.ReaderUiState
import com.galaane.litebox.feature.browser.settings.LiteAppSettingsEvent
import com.galaane.litebox.feature.browser.settings.LiteAppSettingsUiState
import com.galaane.litebox.feature.browser.settings.ui.BehaviorSettingsScreen
import com.galaane.litebox.feature.browser.settings.ui.ContentBlockerSettingsScreen
import com.galaane.litebox.feature.browser.settings.ui.EndpointsSettingsScreen
import com.galaane.litebox.feature.browser.settings.ui.LiteAppSettingsModalHost
import com.galaane.litebox.feature.browser.settings.ui.MainSettingsScreen
import com.galaane.litebox.feature.browser.settings.ui.PrivacySettingsScreen
import com.galaane.litebox.feature.browser.settings.ui.TagsSettingsScreen
import com.galaane.litebox.feature.browser.settings.ui.ThemeSettingsScreen
import com.galaane.litebox.feature.browser.settings.ui.UserAgentSettingsScreen
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlin.math.roundToInt

/** Returns `true` for overlay destinations (`Reader` and Settings) and `false` for [BrowserRoute.Web]. */
internal fun shouldAnimateBrowserRoute(route: BrowserRoute): Boolean = route !is BrowserRoute.Web

/** Returns `true` when nested overlay modals may handle Back without conflicting with a higher browser dialog. */
internal fun resolveNestedOverlayBackEnabled(
    hostAllowsModalBack: Boolean,
    hasActiveBrowserDialog: Boolean,
): Boolean = hostAllowsModalBack && !hasActiveBrowserDialog

/**
 * Root browser container keeping the persistent [webContainerView] (`screen_browser.xml`) and optional
 * top/bottom [BrowserToolbar] + [BrowserErrorOverlay] always mounted beneath a transparent-on-`Web`
 * `NavHost`, disabling WebView accessibility & touch passthrough whenever Reader or Settings is active.
 */
@Composable
fun BrowserNavContainer(
    navController: NavHostController,
    webContainerView: View,
    browserState: BrowserUiState,
    readerStateFlow: StateFlow<ReaderUiState>,
    onBrowserEvent: (BrowserEvent) -> Unit,
    onReaderBack: () -> Unit,
    onOpenInWebView: (String) -> Unit,
    onShareFromReader: (String, String?) -> Unit,
    onLinkFromReader: (String) -> Unit,
    onSelectReaderTheme: (ReaderColorTheme) -> Unit,
    onStepReaderZoom: (Int) -> Unit,
    onOpenFontPicker: () -> Unit,
    onDismissFontPicker: () -> Unit,
    onSelectFont: (String?) -> Unit,
    onDownloadBundledFonts: () -> Unit,
    onSettingsBack: () -> Unit,
    onRouteChanged: (BrowserRoute) -> Unit,
    settingsStateFlow: StateFlow<LiteAppSettingsUiState>,
    modifier: Modifier = Modifier,
    onOpenQuickSettings: () -> Unit = {},
    onSettingsEvent: (LiteAppSettingsEvent) -> Unit = {},
    onCopyHex: (String) -> Unit = {},
) {
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = remember(backStackEntry) {
        resolveBrowserRoute(backStackEntry)
    }
    val isOnWebRoute = currentRoute is BrowserRoute.Web
    val isSettingsRoute = currentRoute.isSettingsRoute
    val activeSettingsModal by remember(isSettingsRoute, settingsStateFlow) {
        if (isSettingsRoute) {
            settingsStateFlow.map { it.activeModal }.distinctUntilChanged()
        } else {
            flowOf(null)
        }
    }.collectAsStateWithLifecycle(initialValue = null)
    val showToolbar = !browserState.settings.frameless && !browserState.html5Fullscreen
    val showErrorOverlay = browserState.activeRendererCrash != null ||
        browserState.activeBlockedReason != null ||
        browserState.activeErrorOverlay != null
    val isWebContentInteractive = isOnWebRoute && !showErrorOverlay
    val onNavigateSettings: (BrowserRoute) -> Unit = remember(navController) {
        { route ->
            navController.navigate(route) {
                launchSingleTop = true
            }
        }
    }

    val latestOnRouteChanged by rememberUpdatedState(onRouteChanged)
    val latestOnSettingsEvent by rememberUpdatedState(onSettingsEvent)
    var previousNavRoute by remember { mutableStateOf<BrowserRoute?>(null) }

    LaunchedEffect(currentRoute) {
        latestOnRouteChanged(currentRoute)
    }

    LaunchedEffect(backStackEntry, currentRoute) {
        if (backStackEntry != null) {
            val priorRoute = previousNavRoute
            if (priorRoute is BrowserRoute.EndpointsSettings && priorRoute != currentRoute) {
                latestOnSettingsEvent(LiteAppSettingsEvent.ClearEndpointTest)
            }
            previousNavRoute = currentRoute
        }
    }

    LaunchedEffect(webContainerView, isWebContentInteractive) {
        updateWebContainerFocusAndA11y(webContainerView, isWebContentInteractive)
    }

    val webViewportInsetModifier = when {
        browserState.html5Fullscreen -> Modifier
        showToolbar && browserState.toolbarPosition == ToolbarPosition.TOP -> Modifier.navigationBarsPadding()
        showToolbar && browserState.toolbarPosition == ToolbarPosition.BOTTOM -> Modifier.statusBarsPadding()
        else -> Modifier.statusBarsPadding().navigationBarsPadding()
    }

    val layer1IsolationModifier = if (isOnWebRoute) {
        Modifier
    } else {
        Modifier
            .clearAndSetSemantics { hideFromAccessibility() }
            .focusProperties {
                canFocus = false
                onEnter = { cancelFocusChange() }
            }
    }

    Box(modifier = modifier.fillMaxSize()) {
        // Layer 1 (Bottom — Always Mounted): Toolbar + persistent Web container + error/crash overlay.
        Column(
            modifier = Modifier
                .fillMaxSize()
                .then(layer1IsolationModifier),
        ) {
            if (showToolbar && browserState.toolbarPosition == ToolbarPosition.TOP) {
                BrowserToolbar(
                    state = browserState,
                    position = ToolbarPosition.TOP,
                    onEvent = onBrowserEvent,
                    onOpenQuickSettings = onOpenQuickSettings,
                )
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .then(webViewportInsetModifier),
            ) {
                val webWrapperIsolationModifier = if (showErrorOverlay) {
                    Modifier
                        .clearAndSetSemantics { hideFromAccessibility() }
                        .focusProperties {
                            canFocus = false
                            onEnter = { cancelFocusChange() }
                        }
                } else {
                    Modifier
                }

                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .then(webWrapperIsolationModifier),
                ) {
                    AndroidView(
                        factory = {
                            (webContainerView.parent as? ViewGroup)?.removeView(webContainerView)
                            webContainerView
                        },
                        modifier = Modifier.fillMaxSize(),
                    )
                }

                if (showErrorOverlay) {
                    BrowserErrorOverlay(
                        state = browserState,
                        onEvent = onBrowserEvent,
                        modifier = Modifier.fillMaxSize(),
                    )
                }
            }

            if (showToolbar && browserState.toolbarPosition == ToolbarPosition.BOTTOM) {
                BrowserToolbar(
                    state = browserState,
                    position = ToolbarPosition.BOTTOM,
                    onEvent = onBrowserEvent,
                    onOpenQuickSettings = onOpenQuickSettings,
                )
            }
        }

        // Intercept pointer passthrough to Layer 1 while Reader or Settings overlay is presented.
        if (!isOnWebRoute) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .pointerInput(Unit) {
                        awaitPointerEventScope {
                            while (true) {
                                val event = awaitPointerEvent()
                                event.changes.forEach { it.consume() }
                            }
                        }
                    },
            )
        }

        // Layer 2 (Top — Transparent on Web): Type-safe overlay navigation graph + in-window settings modals.
        val navHostIsolationModifier = if (activeSettingsModal != null) {
            Modifier
                .clearAndSetSemantics { hideFromAccessibility() }
                .focusProperties {
                    canFocus = false
                    onEnter = { cancelFocusChange() }
                }
        } else {
            Modifier
        }

        val nestedOverlayBackEnabled = resolveNestedOverlayBackEnabled(
            hostAllowsModalBack = LocalInWindowModalBackEnabled.current,
            hasActiveBrowserDialog = browserState.activeDialog != null,
        )
        CompositionLocalProvider(LocalInWindowModalBackEnabled provides nestedOverlayBackEnabled) {
            Box(
                modifier = Modifier
                    .fillMaxSize()
                    .then(navHostIsolationModifier),
            ) {
            NavHost(
                navController = navController,
                startDestination = BrowserRoute.Web,
                modifier = Modifier.fillMaxSize(),
                enterTransition = {
                    val targetRoute = resolveRouteForTransition(targetState.destination)
                    when {
                        !shouldAnimateBrowserRoute(targetRoute) -> EnterTransition.None
                        targetRoute is BrowserRoute.Reader -> readerEnterTransition()
                        else -> LiteBoxMotion.navEnterTransition()
                    }
                },
                exitTransition = {
                    val initialRoute = resolveRouteForTransition(initialState.destination)
                    when {
                        !shouldAnimateBrowserRoute(initialRoute) -> ExitTransition.None
                        initialRoute is BrowserRoute.Reader -> readerExitTransition()
                        else -> LiteBoxMotion.navExitTransition()
                    }
                },
                popEnterTransition = {
                    val targetRoute = resolveRouteForTransition(targetState.destination)
                    when {
                        !shouldAnimateBrowserRoute(targetRoute) -> EnterTransition.None
                        targetRoute is BrowserRoute.Reader -> readerPopEnterTransition()
                        else -> LiteBoxMotion.navPopEnterTransition()
                    }
                },
                popExitTransition = {
                    val initialRoute = resolveRouteForTransition(initialState.destination)
                    when {
                        !shouldAnimateBrowserRoute(initialRoute) -> ExitTransition.None
                        initialRoute is BrowserRoute.Reader -> readerPopExitTransition()
                        else -> LiteBoxMotion.navPopExitTransition()
                    }
                },
                predictivePopEnterTransition = { swipeEdge ->
                    val targetRoute = resolveRouteForTransition(targetState.destination)
                    when {
                        !shouldAnimateBrowserRoute(targetRoute) -> EnterTransition.None
                        targetRoute is BrowserRoute.Reader -> readerPopEnterTransition()
                        else -> LiteBoxMotion.navPredictivePopEnterTransition(swipeEdge)
                    }
                },
                predictivePopExitTransition = { swipeEdge ->
                    val initialRoute = resolveRouteForTransition(initialState.destination)
                    when {
                        !shouldAnimateBrowserRoute(initialRoute) -> ExitTransition.None
                        initialRoute is BrowserRoute.Reader -> readerPopExitTransition()
                        else -> LiteBoxMotion.navPredictivePopExitTransition(swipeEdge)
                    }
                },
            ) {
                composable<BrowserRoute.Web> {
                    // Intentionally empty so the persistent Web layer underneath remains interactive.
                }
                composable<BrowserRoute.Reader> {
                    val readerState by readerStateFlow.collectAsStateWithLifecycle()
                    BackHandler(
                        enabled = browserState.activeDialog == null && currentRoute is BrowserRoute.Reader,
                        onBack = onReaderBack,
                    )
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .focusGroup()
                            .semantics { isTraversalGroup = true },
                    ) {
                        ReaderScreen(
                            state = readerState,
                            onBack = onReaderBack,
                            onOpenInWebView = onOpenInWebView,
                            onShareUrl = onShareFromReader,
                            onLinkClick = onLinkFromReader,
                            onSelectTheme = onSelectReaderTheme,
                            onStepZoom = onStepReaderZoom,
                            onOpenFontPicker = onOpenFontPicker,
                            onDismissFontPicker = onDismissFontPicker,
                            onSelectFont = onSelectFont,
                            onDownloadBundledFonts = onDownloadBundledFonts,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
                composable<BrowserRoute.MainSettings> {
                    val settingsState by settingsStateFlow.collectAsStateWithLifecycle()
                    SettingsRouteSlot(
                        backHandlerEnabled = browserState.activeDialog == null && currentRoute.isSettingsRoute,
                        onBack = onSettingsBack,
                    ) {
                        MainSettingsScreen(
                            state = settingsState,
                            onBack = onSettingsBack,
                            onNavigateSettings = onNavigateSettings,
                            onEvent = onSettingsEvent,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
                composable<BrowserRoute.BehaviorSettings> {
                    val settingsState by settingsStateFlow.collectAsStateWithLifecycle()
                    SettingsRouteSlot(
                        backHandlerEnabled = browserState.activeDialog == null && currentRoute.isSettingsRoute,
                        onBack = onSettingsBack,
                    ) {
                        BehaviorSettingsScreen(
                            state = settingsState,
                            onBack = onSettingsBack,
                            onNavigateSettings = onNavigateSettings,
                            onEvent = onSettingsEvent,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
                composable<BrowserRoute.PrivacySettings> {
                    val settingsState by settingsStateFlow.collectAsStateWithLifecycle()
                    SettingsRouteSlot(
                        backHandlerEnabled = browserState.activeDialog == null && currentRoute.isSettingsRoute,
                        onBack = onSettingsBack,
                    ) {
                        PrivacySettingsScreen(
                            state = settingsState,
                            onBack = onSettingsBack,
                            onNavigateSettings = onNavigateSettings,
                            onEvent = onSettingsEvent,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
                composable<BrowserRoute.ThemeSettings> {
                    val settingsState by settingsStateFlow.collectAsStateWithLifecycle()
                    SettingsRouteSlot(
                        backHandlerEnabled = browserState.activeDialog == null && currentRoute.isSettingsRoute,
                        onBack = onSettingsBack,
                    ) {
                        ThemeSettingsScreen(
                            state = settingsState,
                            onBack = onSettingsBack,
                            onNavigateSettings = onNavigateSettings,
                            onEvent = onSettingsEvent,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
                composable<BrowserRoute.UserAgentSettings> {
                    val settingsState by settingsStateFlow.collectAsStateWithLifecycle()
                    SettingsRouteSlot(
                        backHandlerEnabled = browserState.activeDialog == null && currentRoute.isSettingsRoute,
                        onBack = onSettingsBack,
                    ) {
                        UserAgentSettingsScreen(
                            state = settingsState,
                            onBack = onSettingsBack,
                            onEvent = onSettingsEvent,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
                composable<BrowserRoute.TagsSettings> {
                    val settingsState by settingsStateFlow.collectAsStateWithLifecycle()
                    SettingsRouteSlot(
                        backHandlerEnabled = browserState.activeDialog == null && currentRoute.isSettingsRoute,
                        onBack = onSettingsBack,
                    ) {
                        TagsSettingsScreen(
                            state = settingsState,
                            onBack = onSettingsBack,
                            onEvent = onSettingsEvent,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
                composable<BrowserRoute.EndpointsSettings> { entry ->
                    val route = entry.toRoute<BrowserRoute.EndpointsSettings>()
                    val settingsState by settingsStateFlow.collectAsStateWithLifecycle()
                    SettingsRouteSlot(
                        backHandlerEnabled = browserState.activeDialog == null && currentRoute.isSettingsRoute,
                        onBack = onSettingsBack,
                    ) {
                        EndpointsSettingsScreen(
                            role = route.role,
                            state = settingsState,
                            onBack = onSettingsBack,
                            onEvent = onSettingsEvent,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
                composable<BrowserRoute.ContentBlockerSettings> {
                    val settingsState by settingsStateFlow.collectAsStateWithLifecycle()
                    SettingsRouteSlot(
                        backHandlerEnabled = browserState.activeDialog == null && currentRoute.isSettingsRoute,
                        onBack = onSettingsBack,
                    ) {
                        ContentBlockerSettingsScreen(
                            state = settingsState,
                            onBack = onSettingsBack,
                            onEvent = onSettingsEvent,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
                composable<BrowserRoute.MaterialYouColors> {
                    SettingsRouteSlot(
                        backHandlerEnabled = browserState.activeDialog == null && currentRoute.isSettingsRoute,
                        onBack = onSettingsBack,
                    ) {
                        MaterialYouColorsScreen(
                            onBack = onSettingsBack,
                            onCopyHex = onCopyHex,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
        }

        LiteAppSettingsModalHost(
            modal = activeSettingsModal,
            settingsStateFlow = settingsStateFlow,
            onEvent = onSettingsEvent,
            modifier = Modifier.fillMaxSize(),
        )
        }
    }
}

@Composable
private fun SettingsRouteSlot(
    backHandlerEnabled: Boolean,
    onBack: () -> Unit,
    content: @Composable () -> Unit,
) {
    BackHandler(
        enabled = backHandlerEnabled,
        onBack = onBack,
    )
    Box(
        modifier = Modifier
            .fillMaxSize()
            .focusGroup()
            .semantics { isTraversalGroup = true },
    ) {
        content()
    }
}

private fun updateWebContainerFocusAndA11y(view: View, isInteractive: Boolean) {
    view.importantForAccessibility = if (isInteractive) {
        View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
    } else {
        View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
    }
    if (view is ViewGroup) {
        view.descendantFocusability = if (isInteractive) {
            ViewGroup.FOCUS_AFTER_DESCENDANTS
        } else {
            ViewGroup.FOCUS_BLOCK_DESCENDANTS
        }
    }
}

private fun readerEnterTransition(): EnterTransition =
    fadeIn(tween(durationMillis = LiteBoxMotion.StandardMs, easing = LiteBoxMotion.EmphasizedDecelerate)) +
        slideInVertically(
            tween(durationMillis = LiteBoxMotion.StandardMs, easing = LiteBoxMotion.EmphasizedDecelerate),
        ) { (it * 0.04f).roundToInt() }

private fun readerExitTransition(): ExitTransition =
    fadeOut(tween(durationMillis = LiteBoxMotion.ExitMs, easing = LiteBoxMotion.EmphasizedAccelerate))

private fun readerPopEnterTransition(): EnterTransition =
    fadeIn(tween(durationMillis = LiteBoxMotion.StandardMs, easing = LiteBoxMotion.EmphasizedDecelerate))

private fun readerPopExitTransition(): ExitTransition =
    fadeOut(tween(durationMillis = LiteBoxMotion.ExitMs, easing = LiteBoxMotion.EmphasizedAccelerate)) +
        slideOutVertically(
            tween(durationMillis = LiteBoxMotion.ExitMs, easing = LiteBoxMotion.EmphasizedAccelerate),
        ) { (it * 0.04f).roundToInt() }

private fun resolveRouteForTransition(destination: NavDestination): BrowserRoute = when {
    destination.hasRoute<BrowserRoute.Web>() -> BrowserRoute.Web
    destination.hasRoute<BrowserRoute.Reader>() -> BrowserRoute.Reader("")
    destination.hasRoute<BrowserRoute.MainSettings>() -> BrowserRoute.MainSettings
    destination.hasRoute<BrowserRoute.BehaviorSettings>() -> BrowserRoute.BehaviorSettings
    destination.hasRoute<BrowserRoute.PrivacySettings>() -> BrowserRoute.PrivacySettings
    destination.hasRoute<BrowserRoute.ThemeSettings>() -> BrowserRoute.ThemeSettings
    destination.hasRoute<BrowserRoute.UserAgentSettings>() -> BrowserRoute.UserAgentSettings
    destination.hasRoute<BrowserRoute.TagsSettings>() -> BrowserRoute.TagsSettings
    destination.hasRoute<BrowserRoute.EndpointsSettings>() -> BrowserRoute.EndpointsSettings(EndpointRole.BOOKMARK)
    destination.hasRoute<BrowserRoute.ContentBlockerSettings>() -> BrowserRoute.ContentBlockerSettings
    destination.hasRoute<BrowserRoute.MaterialYouColors>() -> BrowserRoute.MaterialYouColors
    else -> BrowserRoute.Web
}

private fun resolveBrowserRoute(entry: NavBackStackEntry?): BrowserRoute {
    val destination = entry?.destination ?: return BrowserRoute.Web
    return when {
        destination.hasRoute<BrowserRoute.Web>() -> BrowserRoute.Web
        destination.hasRoute<BrowserRoute.Reader>() -> {
            runCatching { entry.toRoute<BrowserRoute.Reader>() }
                .getOrDefault(BrowserRoute.Web)
        }
        destination.hasRoute<BrowserRoute.MainSettings>() -> BrowserRoute.MainSettings
        destination.hasRoute<BrowserRoute.BehaviorSettings>() -> BrowserRoute.BehaviorSettings
        destination.hasRoute<BrowserRoute.PrivacySettings>() -> BrowserRoute.PrivacySettings
        destination.hasRoute<BrowserRoute.ThemeSettings>() -> BrowserRoute.ThemeSettings
        destination.hasRoute<BrowserRoute.UserAgentSettings>() -> BrowserRoute.UserAgentSettings
        destination.hasRoute<BrowserRoute.TagsSettings>() -> BrowserRoute.TagsSettings
        destination.hasRoute<BrowserRoute.EndpointsSettings>() -> {
            runCatching { entry.toRoute<BrowserRoute.EndpointsSettings>() }
                .getOrDefault(BrowserRoute.MainSettings)
        }
        destination.hasRoute<BrowserRoute.ContentBlockerSettings>() -> BrowserRoute.ContentBlockerSettings
        destination.hasRoute<BrowserRoute.MaterialYouColors>() -> BrowserRoute.MaterialYouColors
        else -> BrowserRoute.Web
    }
}
