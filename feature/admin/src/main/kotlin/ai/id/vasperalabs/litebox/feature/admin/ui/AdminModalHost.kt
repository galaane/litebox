package ai.id.vasperalabs.litebox.feature.admin.ui

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import ai.id.vasperalabs.litebox.core.ui.components.AnimatedInWindowModalHost
import ai.id.vasperalabs.litebox.feature.admin.backup.BackupRestoreEvent
import ai.id.vasperalabs.litebox.feature.admin.backup.BackupRestoreUiState
import ai.id.vasperalabs.litebox.feature.admin.create.CreateLiteAppEvent
import ai.id.vasperalabs.litebox.feature.admin.create.CreateLiteAppUiState
import ai.id.vasperalabs.litebox.feature.admin.create.LibraryUiState
import ai.id.vasperalabs.litebox.feature.admin.create.LiteAppsLibraryEvent
import ai.id.vasperalabs.litebox.feature.admin.home.AdminHomeEvent
import ai.id.vasperalabs.litebox.feature.admin.home.AdminHomeUiState
import ai.id.vasperalabs.litebox.feature.admin.sandbox.SandboxPolicyEvent
import ai.id.vasperalabs.litebox.feature.admin.sandbox.SandboxPolicyUiState
import ai.id.vasperalabs.litebox.feature.admin.settings.GlobalSettingsEvent
import ai.id.vasperalabs.litebox.feature.admin.settings.GlobalSettingsUiState
import ai.id.vasperalabs.litebox.feature.admin.ui.modals.BackupRestoreModalContent
import ai.id.vasperalabs.litebox.feature.admin.ui.modals.CreateLiteAppModalContent
import ai.id.vasperalabs.litebox.feature.admin.ui.modals.GlobalSettingsModalContent
import ai.id.vasperalabs.litebox.feature.admin.ui.modals.HomeModalContent
import ai.id.vasperalabs.litebox.feature.admin.ui.modals.LiteAppsLibraryModalContent
import ai.id.vasperalabs.litebox.feature.admin.ui.modals.SandboxPolicyModalContent
import ai.id.vasperalabs.litebox.feature.admin.ui.modals.TextFileEditorModalContent
import ai.id.vasperalabs.litebox.feature.admin.ui.modals.UserAgentAdminModalContent
import ai.id.vasperalabs.litebox.feature.admin.ui.modals.UserScriptLibraryModalContent
import ai.id.vasperalabs.litebox.feature.admin.ui.modals.UserScriptsSettingsModalContent
import ai.id.vasperalabs.litebox.feature.admin.useragent.UserAgentAdminEvent
import ai.id.vasperalabs.litebox.feature.admin.useragent.UserAgentAdminUiState
import ai.id.vasperalabs.litebox.feature.admin.userscripts.TextFileEditorEvent
import ai.id.vasperalabs.litebox.feature.admin.userscripts.TextFileEditorUiState
import ai.id.vasperalabs.litebox.feature.admin.userscripts.UserScriptLibraryEvent
import ai.id.vasperalabs.litebox.feature.admin.userscripts.UserScriptLibraryUiState
import ai.id.vasperalabs.litebox.feature.admin.userscripts.UserScriptsSettingsEvent
import ai.id.vasperalabs.litebox.feature.admin.userscripts.UserScriptsUiState
import kotlinx.coroutines.flow.StateFlow

/**
 * Renders every modal dialog and sheet across `:feature:admin`'s ViewModels strictly as
 * in-window Compose overlays (zero `AlertDialog` or `Dialog` windows), delegating feature
 * content to `ui/modals/` and reusing `:core:ui` pickers and shared modal primitives.
 *
 * Each sibling overlay observes only its own `activeModal` stream and collects full screen state
 * only while an overlay is actually visible or animating out.
 */
@Composable
fun AdminModalHost(
    homeStateFlow: StateFlow<AdminHomeUiState>,
    onHomeEvent: (AdminHomeEvent) -> Unit,
    onExportLiteApp: (key: String, name: String) -> Unit,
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
    userAgentStateFlow: StateFlow<UserAgentAdminUiState>,
    onUserAgentEvent: (UserAgentAdminEvent) -> Unit,
    sandboxPolicyStateFlow: StateFlow<SandboxPolicyUiState>,
    onSandboxPolicyEvent: (SandboxPolicyEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    HomeModalOverlay(
        homeStateFlow = homeStateFlow,
        onHomeEvent = onHomeEvent,
        onExportLiteApp = onExportLiteApp,
        modifier = modifier,
    )
    CreateLiteAppModalOverlay(
        createStateFlow = createStateFlow,
        onCreateLiteAppEvent = onCreateLiteAppEvent,
        modifier = modifier,
    )
    LiteAppsLibraryModalOverlay(
        libraryStateFlow = libraryStateFlow,
        onLiteAppsLibraryEvent = onLiteAppsLibraryEvent,
        modifier = modifier,
    )
    GlobalSettingsModalOverlay(
        settingsStateFlow = settingsStateFlow,
        onSettingsEvent = onSettingsEvent,
        modifier = modifier,
    )
    UserScriptsSettingsModalOverlay(
        userScriptsStateFlow = userScriptsStateFlow,
        onUserScriptsSettingsEvent = onUserScriptsSettingsEvent,
        modifier = modifier,
    )
    TextFileEditorModalOverlay(
        editorStateFlow = editorStateFlow,
        onTextFileEditorEvent = onTextFileEditorEvent,
        modifier = modifier,
    )
    UserScriptLibraryModalOverlay(
        userScriptLibraryStateFlow = userScriptLibraryStateFlow,
        onUserScriptLibraryEvent = onUserScriptLibraryEvent,
        modifier = modifier,
    )
    BackupRestoreModalOverlay(
        backupStateFlow = backupStateFlow,
        onBackupEvent = onBackupEvent,
        modifier = modifier,
    )
    UserAgentAdminModalOverlay(
        userAgentStateFlow = userAgentStateFlow,
        onUserAgentEvent = onUserAgentEvent,
        modifier = modifier,
    )
    SandboxPolicyModalOverlay(
        sandboxPolicyStateFlow = sandboxPolicyStateFlow,
        onSandboxPolicyEvent = onSandboxPolicyEvent,
        modifier = modifier,
    )
}

@Composable
private fun HomeModalOverlay(
    homeStateFlow: StateFlow<AdminHomeUiState>,
    onHomeEvent: (AdminHomeEvent) -> Unit,
    onExportLiteApp: (key: String, name: String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val homeModalSlice = remember(homeStateFlow) {
        homeStateFlow.prepareSlice { it.activeModal }
    }
    val homeModal by homeModalSlice.flow.collectAsStateWithLifecycle(initialValue = homeModalSlice.initial)
    AnimatedInWindowModalHost(
        modal = homeModal,
        modifier = modifier,
    ) { activeModal, isLive ->
        val homeState by homeStateFlow.collectAsStateWithLifecycle()
        HomeModalContent(
            modal = activeModal,
            homeState = homeState,
            onEvent = onHomeEvent,
            onExportLiteApp = onExportLiteApp,
            backHandlerEnabled = isLive,
        )
    }
}

@Composable
private fun CreateLiteAppModalOverlay(
    createStateFlow: StateFlow<CreateLiteAppUiState>,
    onCreateLiteAppEvent: (CreateLiteAppEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val createModalSlice = remember(createStateFlow) {
        createStateFlow.prepareSlice { it.activeModal }
    }
    val createModal by createModalSlice.flow.collectAsStateWithLifecycle(
        initialValue = createModalSlice.initial,
    )
    AnimatedInWindowModalHost(
        modal = createModal,
        modifier = modifier,
    ) { activeModal, isLive ->
        val createState by createStateFlow.collectAsStateWithLifecycle()
        CreateLiteAppModalContent(
            modal = activeModal,
            createState = createState,
            onEvent = onCreateLiteAppEvent,
            backHandlerEnabled = isLive,
        )
    }
}

@Composable
private fun LiteAppsLibraryModalOverlay(
    libraryStateFlow: StateFlow<LibraryUiState>,
    onLiteAppsLibraryEvent: (LiteAppsLibraryEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val libraryModalSlice = remember(libraryStateFlow) {
        libraryStateFlow.prepareSlice { it.activeModal }
    }
    val libraryModal by libraryModalSlice.flow.collectAsStateWithLifecycle(
        initialValue = libraryModalSlice.initial,
    )
    AnimatedInWindowModalHost(
        modal = libraryModal,
        modifier = modifier,
    ) { activeModal, isLive ->
        LiteAppsLibraryModalContent(
            modal = activeModal,
            onEvent = onLiteAppsLibraryEvent,
            backHandlerEnabled = isLive,
        )
    }
}

@Composable
private fun GlobalSettingsModalOverlay(
    settingsStateFlow: StateFlow<GlobalSettingsUiState>,
    onSettingsEvent: (GlobalSettingsEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val settingsModalSlice = remember(settingsStateFlow) {
        settingsStateFlow.prepareSlice { it.activeModal }
    }
    val settingsModal by settingsModalSlice.flow.collectAsStateWithLifecycle(
        initialValue = settingsModalSlice.initial,
    )
    AnimatedInWindowModalHost(
        modal = settingsModal,
        modifier = modifier,
    ) { activeModal, isLive ->
        GlobalSettingsModalContent(
            modal = activeModal,
            onEvent = onSettingsEvent,
            backHandlerEnabled = isLive,
        )
    }
}

@Composable
private fun UserScriptsSettingsModalOverlay(
    userScriptsStateFlow: StateFlow<UserScriptsUiState>,
    onUserScriptsSettingsEvent: (UserScriptsSettingsEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val modalSlice = remember(userScriptsStateFlow) {
        userScriptsStateFlow.prepareSlice { it.activeModal }
    }
    val modal by modalSlice.flow.collectAsStateWithLifecycle(initialValue = modalSlice.initial)
    AnimatedInWindowModalHost(
        modal = modal,
        modifier = modifier,
    ) { activeModal, isLive ->
        val userScriptsState by userScriptsStateFlow.collectAsStateWithLifecycle()
        UserScriptsSettingsModalContent(
            modal = activeModal,
            userScriptsState = userScriptsState,
            onEvent = onUserScriptsSettingsEvent,
            backHandlerEnabled = isLive,
        )
    }
}

@Composable
private fun TextFileEditorModalOverlay(
    editorStateFlow: StateFlow<TextFileEditorUiState>,
    onTextFileEditorEvent: (TextFileEditorEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val modalSlice = remember(editorStateFlow) {
        editorStateFlow.prepareSlice { it.activeModal }
    }
    val modal by modalSlice.flow.collectAsStateWithLifecycle(initialValue = modalSlice.initial)
    AnimatedInWindowModalHost(
        modal = modal,
        modifier = modifier,
    ) { activeModal, isLive ->
        TextFileEditorModalContent(
            modal = activeModal,
            onEvent = onTextFileEditorEvent,
            backHandlerEnabled = isLive,
        )
    }
}

@Composable
private fun UserScriptLibraryModalOverlay(
    userScriptLibraryStateFlow: StateFlow<UserScriptLibraryUiState>,
    onUserScriptLibraryEvent: (UserScriptLibraryEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val modalSlice = remember(userScriptLibraryStateFlow) {
        userScriptLibraryStateFlow.prepareSlice { it.activeModal }
    }
    val modal by modalSlice.flow.collectAsStateWithLifecycle(initialValue = modalSlice.initial)
    AnimatedInWindowModalHost(
        modal = modal,
        modifier = modifier,
    ) { activeModal, isLive ->
        val userScriptLibraryState by userScriptLibraryStateFlow.collectAsStateWithLifecycle()
        UserScriptLibraryModalContent(
            modal = activeModal,
            userScriptLibraryState = userScriptLibraryState,
            onEvent = onUserScriptLibraryEvent,
            backHandlerEnabled = isLive,
        )
    }
}

@Composable
private fun BackupRestoreModalOverlay(
    backupStateFlow: StateFlow<BackupRestoreUiState>,
    onBackupEvent: (BackupRestoreEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val backupModalSlice = remember(backupStateFlow) {
        backupStateFlow.prepareSlice { it.activeModal }
    }
    val backupModal by backupModalSlice.flow.collectAsStateWithLifecycle(
        initialValue = backupModalSlice.initial,
    )
    AnimatedInWindowModalHost(
        modal = backupModal,
        modifier = modifier,
    ) { activeModal, isLive ->
        BackupRestoreModalContent(
            modal = activeModal,
            onEvent = onBackupEvent,
            backHandlerEnabled = isLive,
        )
    }
}

@Composable
private fun UserAgentAdminModalOverlay(
    userAgentStateFlow: StateFlow<UserAgentAdminUiState>,
    onUserAgentEvent: (UserAgentAdminEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val userAgentModalSlice = remember(userAgentStateFlow) {
        userAgentStateFlow.prepareSlice { it.activeModal }
    }
    val userAgentModal by userAgentModalSlice.flow.collectAsStateWithLifecycle(
        initialValue = userAgentModalSlice.initial,
    )
    AnimatedInWindowModalHost(
        modal = userAgentModal,
        modifier = modifier,
    ) { activeModal, isLive ->
        val userAgentState by userAgentStateFlow.collectAsStateWithLifecycle()
        UserAgentAdminModalContent(
            modal = activeModal,
            userAgentState = userAgentState,
            onEvent = onUserAgentEvent,
            backHandlerEnabled = isLive,
        )
    }
}

@Composable
private fun SandboxPolicyModalOverlay(
    sandboxPolicyStateFlow: StateFlow<SandboxPolicyUiState>,
    onSandboxPolicyEvent: (SandboxPolicyEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val sandboxPolicyModalSlice = remember(sandboxPolicyStateFlow) {
        sandboxPolicyStateFlow.prepareSlice { it.activeModal }
    }
    val sandboxPolicyModal by sandboxPolicyModalSlice.flow.collectAsStateWithLifecycle(
        initialValue = sandboxPolicyModalSlice.initial,
    )
    AnimatedInWindowModalHost(
        modal = sandboxPolicyModal,
        modifier = modifier,
    ) { activeModal, isLive ->
        val sandboxPolicyState by sandboxPolicyStateFlow.collectAsStateWithLifecycle()
        SandboxPolicyModalContent(
            modal = activeModal,
            sandboxPolicyState = sandboxPolicyState,
            onEvent = onSandboxPolicyEvent,
            backHandlerEnabled = isLive,
        )
    }
}
