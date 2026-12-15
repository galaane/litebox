package ai.id.vasperalabs.litebox.core.ui.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.unit.dp
import ai.id.vasperalabs.litebox.core.ui.R

/**
 * Shared in-window confirmation dialog built on [LiteBoxModalFrame], supporting optional
 * destructive button styling and scrollable body text.
 */
@Composable
fun LiteBoxConfirmModal(
    title: String,
    message: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    cancelLabel: String = stringResource(R.string.cancel),
    destructive: Boolean = false,
    confirmEnabled: Boolean = true,
    backHandlerEnabled: Boolean = true,
) {
    val behavior = LiteBoxModalPolicy.resolveConfirmModalBehavior(
        destructive = destructive,
        confirmEnabled = confirmEnabled,
        backHandlerEnabled = backHandlerEnabled,
        hostIsLive = true,
        hostAllowsModalBack = true,
    )

    LiteBoxModalFrame(
        title = title,
        onDismiss = onDismiss,
        modifier = modifier,
        backHandlerEnabled = backHandlerEnabled,
        actions = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(text = cancelLabel)
            }
            Button(
                onClick = onConfirm,
                enabled = behavior.confirmEnabled,
                colors = if (behavior.destructive) {
                    ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    )
                } else {
                    ButtonDefaults.buttonColors()
                },
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(text = confirmLabel)
            }
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = message,
                style = MaterialTheme.typography.bodyMedium,
            )
        }
    }
}

/**
 * Shared in-window add/edit custom User-Agent preset modal supporting an optional propagation info
 * banner, granular per-field error flags, keyboard focus traversal, and polite validation feedback.
 */
@Composable
fun EditUserAgentPresetModal(
    title: String,
    presetTitle: String,
    userAgent: String,
    titleLabel: String,
    userAgentLabel: String,
    onPresetTitleChange: (String) -> Unit,
    onUserAgentChange: (String) -> Unit,
    onSave: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
    titlePlaceholder: String? = null,
    userAgentPlaceholder: String? = null,
    editNote: String? = null,
    errorMessage: String? = null,
    isTitleError: Boolean = true,
    isUserAgentError: Boolean = true,
    cancelLabel: String = stringResource(R.string.cancel),
    saveLabel: String = stringResource(R.string.save),
    backHandlerEnabled: Boolean = true,
) {
    val focusManager = LocalFocusManager.current
    val fieldState = LiteBoxModalPolicy.resolveEditUserAgentPresetState(
        errorMessage = errorMessage,
        isTitleError = isTitleError,
        isUserAgentError = isUserAgentError,
        editNote = editNote,
    )

    LiteBoxModalFrame(
        title = title,
        onDismiss = onDismiss,
        modifier = modifier,
        backHandlerEnabled = backHandlerEnabled,
        actions = {
            TextButton(
                onClick = onDismiss,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(text = cancelLabel)
            }
            Button(
                onClick = onSave,
                modifier = Modifier.heightIn(min = 48.dp),
            ) {
                Text(text = saveLabel)
            }
        },
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (fieldState.isEditingNoteVisible && editNote != null) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Icon(
                            painter = painterResource(R.drawable.ic_litebox_info),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Text(
                            text = editNote,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
            OutlinedTextField(
                value = presetTitle,
                onValueChange = onPresetTitleChange,
                label = { Text(text = titleLabel) },
                placeholder = titlePlaceholder?.let { hint -> { Text(text = hint) } },
                isError = fieldState.isTitleFieldError,
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Next),
                keyboardActions = KeyboardActions(onNext = { focusManager.moveFocus(FocusDirection.Down) }),
                modifier = Modifier.fillMaxWidth(),
            )
            OutlinedTextField(
                value = userAgent,
                onValueChange = onUserAgentChange,
                label = { Text(text = userAgentLabel) },
                placeholder = userAgentPlaceholder?.let { hint -> { Text(text = hint) } },
                isError = fieldState.isUserAgentFieldError,
                minLines = 2,
                maxLines = 4,
                keyboardOptions = KeyboardOptions(
                    autoCorrectEnabled = false,
                    imeAction = ImeAction.Done,
                ),
                keyboardActions = KeyboardActions(onDone = { onSave() }),
                modifier = Modifier.fillMaxWidth(),
            )
            if (fieldState.showError && errorMessage != null) {
                Text(
                    text = errorMessage,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
    }
}
