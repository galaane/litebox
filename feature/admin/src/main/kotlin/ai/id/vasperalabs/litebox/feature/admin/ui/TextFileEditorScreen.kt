package ai.id.vasperalabs.litebox.feature.admin.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ai.id.vasperalabs.litebox.core.domain.userscripts.UserScriptDiskStore
import ai.id.vasperalabs.litebox.feature.admin.R
import ai.id.vasperalabs.litebox.feature.admin.userscripts.TextFileEditorEvent
import ai.id.vasperalabs.litebox.feature.admin.userscripts.TextFileEditorUiState
import uniffi.litebox_core.UserScriptRunAt
import ai.id.vasperalabs.litebox.core.ui.R as CoreUiR

/** Pure UI policy determining when the `TextFileEditorScreen` TopBar Save action is enabled. */
internal fun canSaveUserScriptEditor(state: TextFileEditorUiState): Boolean =
    !state.isLoading &&
        !state.isSaving &&
        state.loadError == null &&
        state.parseError == null &&
        state.isCompatible &&
        state.content.isNotBlank() &&
        isWithinMaxUserScriptBytes(state.content)

/** Checks UTF-8 byte length <= [maxBytes] without allocating a `ByteArray` during Compose recomposition. */
internal fun isWithinMaxUserScriptBytes(
    content: String,
    maxBytes: Long = UserScriptDiskStore.MAX_USERSCRIPT_BYTES,
): Boolean {
    if (maxBytes < 0L) return false
    val length = content.length
    if (length.toLong() > maxBytes) return false
    if (length.toLong() <= maxBytes / 4L) return true

    var bytes = 0L
    var index = 0
    while (index < length) {
        val ch = content[index]
        val code = ch.code
        when {
            code < 0x80 -> {
                bytes += 1L
                index++
            }
            code < 0x800 -> {
                bytes += 2L
                index++
            }
            Character.isHighSurrogate(ch) &&
                index + 1 < length &&
                Character.isLowSurrogate(content[index + 1]) -> {
                bytes += 4L
                index += 2
            }
            Character.isSurrogate(ch) -> {
                // Unpaired surrogate encodes as single '?' byte under UTF-8 replacement.
                bytes += 1L
                index++
            }
            else -> {
                bytes += 3L
                index++
            }
        }
        if (bytes > maxBytes) return false
    }
    return true
}

/** Full-height monospaced `.user.js` editor with debounced Rust validation, dirty guard, and IME padding. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun TextFileEditorScreen(
    state: TextFileEditorUiState,
    onEvent: (TextFileEditorEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    BackHandler(enabled = state.isDirty) {
        onEvent(TextFileEditorEvent.RequestCloseEditor)
    }

    val titleText = state.displayName.ifBlank { state.fileName }
    val saveEnabled = canSaveUserScriptEditor(state)

    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            TopAppBar(
                title = {
                    val dirtyTitleCd = if (state.isDirty) {
                        stringResource(R.string.admin_editor_dirty_cd, titleText)
                    } else {
                        null
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Text(
                                text = titleText,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier
                                    .weight(1f, fill = false)
                                    .semantics {
                                        heading()
                                        if (dirtyTitleCd != null) {
                                            contentDescription = dirtyTitleCd
                                        }
                                    },
                            )
                            if (state.isDirty) {
                                Box(
                                    modifier = Modifier
                                        .size(8.dp)
                                        .background(
                                            color = MaterialTheme.colorScheme.primary,
                                            shape = CircleShape,
                                        ),
                                )
                            }
                        }
                        if (state.fileName.isNotBlank()) {
                            val subtitle = if (state.isDirty) {
                                "${state.fileName} · ${stringResource(R.string.admin_editor_unsaved_indicator)}"
                            } else {
                                state.fileName
                            }
                            Text(
                                text = subtitle,
                                style = MaterialTheme.typography.labelSmall.copy(
                                    fontFamily = FontFamily.Monospace,
                                ),
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                },
                navigationIcon = {
                    IconButton(
                        onClick = { onEvent(TextFileEditorEvent.RequestCloseEditor) },
                        modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                    ) {
                        Icon(
                            painter = painterResource(CoreUiR.drawable.ic_litebox_arrow_back),
                            contentDescription = stringResource(CoreUiR.string.back),
                        )
                    }
                },
                actions = {
                    IconButton(
                        onClick = { onEvent(TextFileEditorEvent.SaveEditor) },
                        enabled = saveEnabled,
                        modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                    ) {
                        Icon(
                            painter = painterResource(CoreUiR.drawable.ic_litebox_save),
                            contentDescription = stringResource(R.string.admin_editor_save_cd),
                        )
                    }
                },
            )
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding)
                .imePadding(),
        ) {
            if (state.isLoading || state.isSaving) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            when {
                state.isLoading -> {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(24.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text(
                            text = stringResource(R.string.admin_editor_loading),
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                state.loadError != null -> {
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(16.dp),
                    ) {
                        AdminEmptyStateCard(
                            iconRes = CoreUiR.drawable.ic_litebox_warning,
                            title = stringResource(R.string.admin_editor_load_failed_title),
                            body = state.loadError,
                            actions = {
                                if (state.fileName.isNotBlank()) {
                                    OutlinedButton(
                                        onClick = { onEvent(TextFileEditorEvent.LoadEditor(state.fileName)) },
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) {
                                        Text(text = stringResource(R.string.admin_action_retry))
                                    }
                                }
                            },
                        )
                    }
                }

                else -> {
                    EditorValidationBanner(
                        state = state,
                        modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    )

                    OutlinedTextField(
                        value = state.content,
                        onValueChange = { onEvent(TextFileEditorEvent.UpdateEditorContent(it)) },
                        enabled = !state.isSaving,
                        singleLine = false,
                        isError = state.parseError != null || !state.isCompatible,
                        label = { Text(text = stringResource(R.string.admin_editor_code_label)) },
                        placeholder = {
                            Text(
                                text = stringResource(R.string.admin_editor_code_placeholder),
                                style = MaterialTheme.typography.bodyMedium.copy(
                                    fontFamily = FontFamily.Monospace,
                                ),
                            )
                        },
                        textStyle = MaterialTheme.typography.bodyMedium.copy(
                            fontFamily = FontFamily.Monospace,
                        ),
                        keyboardOptions = KeyboardOptions(
                            keyboardType = KeyboardType.Text,
                            autoCorrectEnabled = false,
                        ),
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxWidth()
                            .padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                    )
                }
            }
        }
    }
}

@Composable
private fun EditorValidationBanner(
    state: TextFileEditorUiState,
    modifier: Modifier = Modifier,
) {
    val hasError = state.parseError != null || !state.isCompatible
    val containerColor = if (hasError) {
        MaterialTheme.colorScheme.errorContainer
    } else {
        MaterialTheme.colorScheme.secondaryContainer
    }
    val contentColor = if (hasError) {
        MaterialTheme.colorScheme.onErrorContainer
    } else {
        MaterialTheme.colorScheme.onSecondaryContainer
    }
    val runAtText = stringResource(runAtLabelRes(state.parsedRunAt ?: UserScriptRunAt.DOCUMENT_IDLE))
    val matchCountText = pluralStringResource(
        R.plurals.admin_userscript_match_patterns_count,
        state.matchCount,
        state.matchCount,
    )
    val message = when {
        state.parseError != null -> state.parseError
        !state.isCompatible -> stringResource(R.string.admin_editor_status_incompatible)
        else -> stringResource(R.string.admin_editor_status_valid, runAtText, matchCountText)
    }

    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = containerColor,
        contentColor = contentColor,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                painter = painterResource(
                    if (hasError) CoreUiR.drawable.ic_litebox_warning else CoreUiR.drawable.ic_litebox_check,
                ),
                contentDescription = null,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = message,
                style = MaterialTheme.typography.bodySmall,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}
