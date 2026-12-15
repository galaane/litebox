package ai.id.vasperalabs.litebox.feature.admin.ui

import androidx.annotation.StringRes
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import ai.id.vasperalabs.litebox.core.ui.components.LiteBoxInsetDivider
import ai.id.vasperalabs.litebox.core.ui.components.liteBoxPressScale
import ai.id.vasperalabs.litebox.feature.admin.R
import ai.id.vasperalabs.litebox.feature.admin.userscripts.UserScriptItemUi
import ai.id.vasperalabs.litebox.feature.admin.userscripts.UserScriptsSettingsEvent
import ai.id.vasperalabs.litebox.feature.admin.userscripts.UserScriptsUiState
import uniffi.litebox_core.UserScriptRunAt
import ai.id.vasperalabs.litebox.core.ui.R as CoreUiR

/** Maps a Rust-parsed [UserScriptRunAt] timing to its localized `@run-at` label resource. */
@StringRes
internal fun runAtLabelRes(runAt: UserScriptRunAt): Int = when (runAt) {
    UserScriptRunAt.DOCUMENT_START -> R.string.admin_userscripts_run_at_start
    UserScriptRunAt.DOCUMENT_END -> R.string.admin_userscripts_run_at_end
    UserScriptRunAt.DOCUMENT_IDLE -> R.string.admin_userscripts_run_at_idle
}

/** Shared `@grant none` / Incompatible status pill with icon + text (never color-only). */
@Composable
internal fun UserScriptCompatibilityBadge(
    isCompatible: Boolean,
    modifier: Modifier = Modifier,
) {
    val containerColor = if (isCompatible) {
        MaterialTheme.colorScheme.secondaryContainer
    } else {
        MaterialTheme.colorScheme.errorContainer
    }
    val contentColor = if (isCompatible) {
        MaterialTheme.colorScheme.onSecondaryContainer
    } else {
        MaterialTheme.colorScheme.onErrorContainer
    }
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(8.dp),
        color = containerColor,
        contentColor = contentColor,
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                painter = painterResource(
                    if (isCompatible) {
                        CoreUiR.drawable.ic_litebox_check
                    } else {
                        CoreUiR.drawable.ic_litebox_warning
                    },
                ),
                contentDescription = null,
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = stringResource(
                    if (isCompatible) {
                        R.string.admin_userscripts_badge_compatible
                    } else {
                        R.string.admin_userscripts_badge_incompatible
                    },
                ),
                style = MaterialTheme.typography.labelSmall,
            )
        }
    }
}

/** Global UserScripts management screen: visibility toggle, Create/Import/URL/Library intake, and installed scripts. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun UserScriptsSettingsScreen(
    state: UserScriptsUiState,
    onBack: () -> Unit,
    onOpenEditor: (fileName: String) -> Unit,
    onOpenLibrary: () -> Unit,
    onEvent: (UserScriptsSettingsEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val fabInteraction = remember { MutableInteractionSource() }
    Scaffold(
        modifier = modifier.fillMaxSize(),
        topBar = {
            AdminTopBar(
                title = stringResource(R.string.admin_userscripts_title),
                onBack = onBack,
                actions = {
                    IconButton(
                        onClick = onOpenLibrary,
                        modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                    ) {
                        Icon(
                            painter = painterResource(CoreUiR.drawable.ic_litebox_library),
                            contentDescription = stringResource(R.string.admin_userscripts_library_cd),
                        )
                    }
                },
            )
        },
        floatingActionButton = {
            FloatingActionButton(
                onClick = { onEvent(UserScriptsSettingsEvent.OpenCreateScript) },
                interactionSource = fabInteraction,
                shape = RoundedCornerShape(16.dp),
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.liteBoxPressScale(fabInteraction),
            ) {
                Icon(
                    painter = painterResource(CoreUiR.drawable.ic_litebox_add),
                    contentDescription = stringResource(R.string.admin_userscripts_create_cd),
                )
            }
        },
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
        ) {
            if (state.isLoading) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth(),
                contentPadding = PaddingValues(
                    start = 16.dp,
                    end = 16.dp,
                    top = 16.dp,
                    bottom = 88.dp,
                ),
                verticalArrangement = Arrangement.spacedBy(16.dp),
            ) {
                item(key = "controls") {
                    AdminGroupCard {
                        AdminSwitchRow(
                            title = stringResource(R.string.admin_userscripts_visible_title),
                            subtitle = stringResource(R.string.admin_userscripts_visible_desc),
                            iconRes = CoreUiR.drawable.ic_litebox_code,
                            checked = state.userscriptsVisible,
                            onCheckedChange = {
                                onEvent(UserScriptsSettingsEvent.ToggleUserscriptsVisible(it))
                            },
                        )
                        LiteBoxInsetDivider(hasLeadingIcon = false)
                        FlowRow(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            FilledTonalButton(
                                onClick = onOpenLibrary,
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Icon(
                                    painter = painterResource(CoreUiR.drawable.ic_litebox_library),
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(text = stringResource(R.string.admin_userscripts_action_library))
                            }
                            OutlinedButton(
                                onClick = { onEvent(UserScriptsSettingsEvent.RequestImportLocalScript) },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Icon(
                                    painter = painterResource(CoreUiR.drawable.ic_litebox_upload_file),
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(text = stringResource(R.string.admin_userscripts_action_import))
                            }
                            OutlinedButton(
                                onClick = { onEvent(UserScriptsSettingsEvent.OpenInstallFromUrl) },
                                modifier = Modifier.heightIn(min = 48.dp),
                            ) {
                                Icon(
                                    painter = painterResource(CoreUiR.drawable.ic_litebox_download),
                                    contentDescription = null,
                                    modifier = Modifier.size(18.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(text = stringResource(R.string.admin_userscripts_action_url))
                            }
                        }
                    }
                }

                if (!state.isLoading && state.scripts.isEmpty()) {
                    item(key = "empty_scripts") {
                        AdminEmptyStateCard(
                            iconRes = CoreUiR.drawable.ic_litebox_code,
                            title = stringResource(R.string.admin_userscripts_empty_title),
                            body = stringResource(R.string.admin_userscripts_empty_body),
                            actions = {
                                Spacer(modifier = Modifier.height(4.dp))
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterHorizontally),
                                    verticalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    Button(
                                        onClick = { onEvent(UserScriptsSettingsEvent.OpenCreateScript) },
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) {
                                        Text(text = stringResource(R.string.admin_userscripts_action_new))
                                    }
                                    OutlinedButton(
                                        onClick = onOpenLibrary,
                                        modifier = Modifier.heightIn(min = 48.dp),
                                    ) {
                                        Text(text = stringResource(R.string.admin_userscripts_action_library))
                                    }
                                }
                            },
                        )
                    }
                } else if (state.scripts.isNotEmpty()) {
                    item(key = "installed_header") {
                        AdminSectionHeader(title = stringResource(R.string.admin_userscripts_installed_section))
                    }

                    items(
                        items = state.scripts,
                        key = { it.fileName },
                    ) { script ->
                        InstalledUserScriptCard(
                            script = script,
                            onEdit = { onOpenEditor(script.fileName) },
                            onManageApps = { onEvent(UserScriptsSettingsEvent.OpenManageAssignments(script.fileName)) },
                            onDelete = { onEvent(UserScriptsSettingsEvent.RequestDeleteScript(script.fileName)) },
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun InstalledUserScriptCard(
    script: UserScriptItemUi,
    onEdit: () -> Unit,
    onManageApps: () -> Unit,
    onDelete: () -> Unit,
) {
    AdminGroupCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 16.dp, top = 16.dp, end = 12.dp, bottom = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Text(
                    text = script.displayName,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (!script.version.isNullOrBlank()) {
                    Surface(
                        shape = RoundedCornerShape(8.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHighest,
                        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                    ) {
                        Text(
                            text = stringResource(R.string.admin_userscripts_version_prefix, script.version),
                            style = MaterialTheme.typography.labelSmall,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                        )
                    }
                }
                UserScriptCompatibilityBadge(isCompatible = script.isCompatible)
            }

            Text(
                text = script.fileName,
                style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )

            val matchSummary = when {
                script.matchPatterns.isEmpty() -> stringResource(R.string.admin_userscripts_no_matches)
                script.matchPatterns.size <= 2 -> script.matchPatterns.joinToString(", ")
                else -> stringResource(
                    R.string.admin_userscripts_matches_more,
                    script.matchPatterns.take(2).joinToString(", "),
                    script.matchPatterns.size - 2,
                )
            }
            Text(
                text = "${stringResource(runAtLabelRes(script.runAt))} · $matchSummary",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )

            Text(
                text = pluralStringResource(
                    R.plurals.admin_userscript_attached_apps,
                    script.assignedLiteAppKeys.size,
                    script.assignedLiteAppKeys.size,
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.primary,
            )

            if (!script.isCompatible) {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.errorContainer,
                    contentColor = MaterialTheme.colorScheme.onErrorContainer,
                ) {
                    Text(
                        text = stringResource(R.string.admin_userscripts_incompatible_note),
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    )
                }
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                OutlinedButton(
                    onClick = onEdit,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(
                        painter = painterResource(CoreUiR.drawable.ic_litebox_edit),
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(text = stringResource(R.string.admin_userscripts_action_edit))
                }
                OutlinedButton(
                    onClick = onManageApps,
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(
                        painter = painterResource(CoreUiR.drawable.ic_litebox_tune),
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = stringResource(
                            R.string.admin_userscripts_action_assign,
                            script.assignedLiteAppKeys.size,
                        ),
                    )
                }
                IconButton(
                    onClick = onDelete,
                    modifier = Modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp),
                ) {
                    Icon(
                        painter = painterResource(CoreUiR.drawable.ic_litebox_delete),
                        contentDescription = stringResource(
                            R.string.admin_userscripts_delete_cd,
                            script.displayName,
                        ),
                        tint = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
    }
}
