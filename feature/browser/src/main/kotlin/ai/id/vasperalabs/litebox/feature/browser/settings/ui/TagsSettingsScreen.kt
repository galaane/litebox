package ai.id.vasperalabs.litebox.feature.browser.settings.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import ai.id.vasperalabs.litebox.core.model.Tag
import ai.id.vasperalabs.litebox.core.ui.components.LiteBoxEmptyStateCard
import ai.id.vasperalabs.litebox.feature.browser.R
import ai.id.vasperalabs.litebox.feature.browser.settings.LiteAppSettingsEvent
import ai.id.vasperalabs.litebox.feature.browser.settings.LiteAppSettingsUiState
import ai.id.vasperalabs.litebox.core.ui.R as CoreUiR

/** Tag assignment and creation screen for organizing the active Lite App. */
@Composable
fun TagsSettingsScreen(
    state: LiteAppSettingsUiState,
    onBack: () -> Unit,
    onEvent: (LiteAppSettingsEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    SettingsScaffold(
        title = stringResource(R.string.settings_tags_title),
        state = state,
        onBack = onBack,
        modifier = modifier,
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            item(key = "tags_header") {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = stringResource(R.string.settings_tags_description),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    FilledTonalButton(
                        onClick = { onEvent(LiteAppSettingsEvent.OpenAddTagModal) },
                        shape = RoundedCornerShape(14.dp),
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 48.dp),
                    ) {
                        Icon(
                            painter = painterResource(CoreUiR.drawable.ic_litebox_add),
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(text = stringResource(R.string.settings_tags_new_button))
                    }
                }
            }

            if (state.allTags.isEmpty()) {
                item(key = "tags_empty") {
                    LiteBoxEmptyStateCard(
                        iconRes = CoreUiR.drawable.ic_litebox_tag,
                        title = stringResource(R.string.settings_tags_empty_title),
                        body = stringResource(R.string.settings_tags_empty_message),
                    )
                }
            } else {
                items(
                    items = state.allTags,
                    key = { it.id },
                ) { tag ->
                    val isAssigned = tag.name in state.assignedTagNames
                    TagCheckboxRow(
                        tag = tag,
                        isAssigned = isAssigned,
                        onToggle = { assigned -> onEvent(LiteAppSettingsEvent.ToggleTag(tag, assigned)) },
                    )
                }
            }
        }
    }
}

@Composable
private fun TagCheckboxRow(
    tag: Tag,
    isAssigned: Boolean,
    onToggle: (Boolean) -> Unit,
) {
    SettingsGroupCard {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 48.dp)
                .toggleable(
                    value = isAssigned,
                    role = Role.Checkbox,
                    onValueChange = onToggle,
                )
                .padding(horizontal = 16.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                painter = painterResource(CoreUiR.drawable.ic_litebox_tag),
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp),
            )
            Spacer(modifier = Modifier.width(14.dp))
            Text(
                text = tag.name,
                style = MaterialTheme.typography.bodyLarge,
                modifier = Modifier.weight(1f),
            )
            Spacer(modifier = Modifier.width(12.dp))
            Checkbox(
                checked = isAssigned,
                onCheckedChange = null,
            )
        }
    }
}
