package ai.id.vasperalabs.litebox.feature.admin.ui.modals

import androidx.compose.foundation.layout.heightIn
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import ai.id.vasperalabs.litebox.core.ui.sandbox.SandboxPickerSheet
import ai.id.vasperalabs.litebox.core.ui.theme.ThemeColorPickerSection
import ai.id.vasperalabs.litebox.feature.admin.R
import ai.id.vasperalabs.litebox.feature.admin.create.CreateLiteAppEvent
import ai.id.vasperalabs.litebox.feature.admin.create.CreateLiteAppModal
import ai.id.vasperalabs.litebox.feature.admin.create.CreateLiteAppUiState
import ai.id.vasperalabs.litebox.feature.admin.create.LiteAppsLibraryEvent
import ai.id.vasperalabs.litebox.feature.admin.create.LiteAppsLibraryModal
import ai.id.vasperalabs.litebox.feature.admin.ui.AdminModalFrame
import ai.id.vasperalabs.litebox.feature.admin.ui.AdminModalPolicy

@Composable
internal fun CreateLiteAppModalContent(
    modal: CreateLiteAppModal,
    createState: CreateLiteAppUiState,
    onEvent: (CreateLiteAppEvent) -> Unit,
    backHandlerEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val dismiss = { onEvent(CreateLiteAppEvent.DismissModal) }
    val behavior = AdminModalPolicy.describeCreateLiteAppModal(modal)

    when (modal) {
        is CreateLiteAppModal.ThemeColorPicker -> {
            AdminModalFrame(
                title = stringResource(requireNotNull(behavior.titleRes)),
                onDismiss = dismiss,
                modifier = modifier,
                backHandlerEnabled = backHandlerEnabled,
                actions = {
                    TextButton(
                        onClick = dismiss,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(text = stringResource(R.string.admin_action_close))
                    }
                },
            ) {
                ThemeColorPickerSection(
                    selectedThemeColorHex = createState.themeColorHex,
                    sampleAppName = createState.nameInput.ifBlank { createState.urlInput },
                    discoveredPageColorHex = createState.discoveredPageColorHex,
                    hexInputError = modal.hexInputError,
                    onSelectPresetHex = { hex ->
                        onEvent(CreateLiteAppEvent.SelectThemeColorHex(hex))
                    },
                    onApplyCustomHex = { rawHex ->
                        onEvent(CreateLiteAppEvent.ApplyCustomThemeColorHex(rawHex))
                    },
                )
            }
        }

        CreateLiteAppModal.SandboxPicker -> {
            SandboxPickerSheet(
                selectedSandboxId = createState.selectedSandboxId,
                sandboxLabels = createState.sandboxLabels,
                disabledSandboxes = createState.disabledSandboxes,
                customProfiles = createState.customProfiles,
                supportsMultiProfile = createState.supportsMultiProfile,
                onSelectSandboxId = { sandboxId ->
                    onEvent(CreateLiteAppEvent.SelectSandboxId(sandboxId))
                },
                onDismiss = dismiss,
                modifier = modifier,
                backHandlerEnabled = backHandlerEnabled,
            )
        }

        is CreateLiteAppModal.ConfirmDuplicateUrl -> {
            AdminModalFrame(
                title = stringResource(requireNotNull(behavior.titleRes)),
                onDismiss = dismiss,
                modifier = modifier,
                backHandlerEnabled = backHandlerEnabled,
                actions = {
                    TextButton(
                        onClick = dismiss,
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(text = stringResource(R.string.admin_action_cancel))
                    }
                    OutlinedButton(
                        onClick = {
                            onEvent(CreateLiteAppEvent.OpenExistingDuplicate(modal.existingLiteAppKey))
                        },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(text = stringResource(R.string.admin_modal_duplicate_open_existing))
                    }
                    Button(
                        onClick = { onEvent(CreateLiteAppEvent.ConfirmDuplicateCreateAnyway()) },
                        modifier = Modifier.heightIn(min = 48.dp),
                    ) {
                        Text(text = stringResource(R.string.admin_modal_duplicate_create_anyway))
                    }
                },
            ) {
                Text(
                    text = stringResource(
                        R.string.admin_modal_duplicate_message,
                        modal.existingName,
                        modal.normalizedUrl,
                    ),
                    style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    }
}

@Composable
internal fun LiteAppsLibraryModalContent(
    modal: LiteAppsLibraryModal,
    onEvent: (LiteAppsLibraryEvent) -> Unit,
    backHandlerEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    val behavior = AdminModalPolicy.describeLiteAppsLibraryModal(modal)
    when (modal) {
        is LiteAppsLibraryModal.CustomCatalogUrl -> {
            CustomCatalogUrlModal(
                title = stringResource(requireNotNull(behavior.titleRes)),
                label = stringResource(R.string.admin_modal_custom_catalog_label),
                placeholder = stringResource(R.string.admin_modal_custom_catalog_placeholder),
                draftUrl = modal.draftUrl,
                error = modal.error,
                isSubmitting = behavior.isBusy,
                onDraftChange = { onEvent(LiteAppsLibraryEvent.UpdateCustomCatalogDraft(it)) },
                onUseBundled = { onEvent(LiteAppsLibraryEvent.ResetCustomCatalogToBundled) },
                onSave = { onEvent(LiteAppsLibraryEvent.SubmitCustomCatalogUrl) },
                onDismiss = { onEvent(LiteAppsLibraryEvent.DismissModal) },
                backHandlerEnabled = backHandlerEnabled,
                modifier = modifier,
            )
        }
    }
}
