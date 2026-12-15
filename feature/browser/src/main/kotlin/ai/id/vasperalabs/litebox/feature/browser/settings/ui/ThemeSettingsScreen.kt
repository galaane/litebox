package ai.id.vasperalabs.litebox.feature.browser.settings.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.rememberSliderState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import ai.id.vasperalabs.litebox.core.model.DayNightMode
import ai.id.vasperalabs.litebox.core.ui.components.LiteBoxInsetDivider
import ai.id.vasperalabs.litebox.core.ui.theme.ThemeColorPickerSection
import ai.id.vasperalabs.litebox.feature.browser.R
import ai.id.vasperalabs.litebox.feature.browser.navigation.BrowserRoute
import ai.id.vasperalabs.litebox.feature.browser.settings.LiteAppSettingsEvent
import ai.id.vasperalabs.litebox.feature.browser.settings.LiteAppSettingsUiState
import ai.id.vasperalabs.litebox.feature.browser.settings.LiteAppSettingsViewModel
import ai.id.vasperalabs.litebox.core.ui.R as CoreUiR

private const val TEXT_ZOOM_SLIDER_STEPS: Int = 19
private const val DEFAULT_TEXT_ZOOM_PERCENT: Int = 100

/** Per-Lite-App theme color, dark mode override, darkening, text zoom, icon, reader font, and Material You screen. */
@Composable
fun ThemeSettingsScreen(
    state: LiteAppSettingsUiState,
    onBack: () -> Unit,
    onNavigateSettings: (BrowserRoute) -> Unit,
    onEvent: (LiteAppSettingsEvent) -> Unit,
    modifier: Modifier = Modifier,
) {
    val displayName = state.liteAppName.trim().ifEmpty {
        stringResource(R.string.browser_default_lite_app)
    }
    val hexError = state.themeHexValidationError?.let {
        stringResource(SettingsUiPolicy.validationErrorMessageRes(it))
    }
    val globalDarkLabel = stringResource(
        when (state.globalDayNightMode) {
            DayNightMode.DAY -> R.string.day_night_mode_day
            DayNightMode.NIGHT -> R.string.day_night_mode_night
            DayNightMode.SYSTEM -> R.string.day_night_mode_system
        },
    )
    val selectedFontLabel = state.installedFonts
        .firstOrNull { it.canonicalPath == state.selectedReaderFontPath }
        ?.displayName
        ?: stringResource(CoreUiR.string.system_default_font)
    val iconSummary = stringResource(
        if (state.iconFile != null) R.string.settings_theme_app_icon_custom else R.string.settings_theme_app_icon_monogram,
    )
    val zoomLabel = stringResource(R.string.quick_text_zoom)

    SettingsScaffold(
        title = stringResource(R.string.settings_theme_title),
        state = state,
        onBack = onBack,
        modifier = modifier,
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            item(key = "theme_color") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SettingsSectionHeader(title = stringResource(R.string.settings_theme_color_section))
                    ThemeColorPickerSection(
                        selectedThemeColorHex = state.themeColorHex,
                        sampleAppName = displayName,
                        discoveredPageColorHex = state.discoveredPageMetadata?.themeColorHex,
                        hexInputError = hexError,
                        onSelectPresetHex = { onEvent(LiteAppSettingsEvent.SelectThemeColorHex(it)) },
                        onApplyCustomHex = { onEvent(LiteAppSettingsEvent.ApplyCustomThemeColorHex(it)) },
                    )
                }
            }

            item(key = "dark_mode_override") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SettingsSectionHeader(title = stringResource(R.string.settings_theme_dark_mode_section))
                    SettingsGroupCard {
                        Column(modifier = Modifier.selectableGroup()) {
                            val orderedModes = listOf(DayNightMode.SYSTEM, DayNightMode.DAY, DayNightMode.NIGHT)
                            orderedModes.forEachIndexed { index, mode ->
                                if (index > 0) {
                                    LiteBoxInsetDivider(hasLeadingIcon = true)
                                }
                                val subtitle = if (mode == DayNightMode.SYSTEM) {
                                    stringResource(R.string.settings_dark_mode_system_following, globalDarkLabel)
                                } else {
                                    null
                                }
                                SettingsRadioOptionRow(
                                    title = stringResource(SettingsUiPolicy.dayNightModeLabelRes(mode)),
                                    subtitle = subtitle,
                                    selected = state.settings.dayNightMode == mode,
                                    onClick = { onEvent(LiteAppSettingsEvent.SetDayNightMode(mode)) },
                                )
                            }
                        }
                        LiteBoxInsetDivider(hasLeadingIcon = true)
                        SettingsSwitchRow(
                            title = stringResource(R.string.settings_theme_allow_darkening),
                            subtitle = stringResource(R.string.settings_theme_allow_darkening_desc),
                            iconRes = CoreUiR.drawable.ic_litebox_dark_mode,
                            checked = state.settings.allowDarkening,
                            onCheckedChange = { onEvent(LiteAppSettingsEvent.SetAllowDarkening(it)) },
                        )
                    }
                }
            }

            item(key = "text_zoom") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SettingsSectionHeader(title = stringResource(R.string.settings_theme_text_size_section))
                    SettingsGroupCard {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 16.dp, vertical = 12.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    text = zoomLabel,
                                    style = MaterialTheme.typography.bodyLarge,
                                )
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                ) {
                                    if (state.settings.textZoom != DEFAULT_TEXT_ZOOM_PERCENT) {
                                        TextButton(
                                            onClick = {
                                                onEvent(LiteAppSettingsEvent.SetTextZoom(DEFAULT_TEXT_ZOOM_PERCENT))
                                            },
                                            modifier = Modifier.heightIn(min = 48.dp),
                                        ) {
                                            Text(text = stringResource(R.string.settings_theme_text_zoom_reset))
                                        }
                                    }
                                    Text(
                                        text = stringResource(
                                            R.string.reader_text_zoom_percent,
                                            state.settings.textZoom,
                                        ),
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                                    )
                                }
                            }
                            val clampedZoom = state.settings.textZoom.toFloat().coerceIn(
                                LiteAppSettingsViewModel.MIN_TEXT_ZOOM.toFloat(),
                                LiteAppSettingsViewModel.MAX_TEXT_ZOOM.toFloat(),
                            )
                            val sliderState = rememberSliderState(
                                value = clampedZoom,
                                steps = TEXT_ZOOM_SLIDER_STEPS,
                                trackRange = LiteAppSettingsViewModel.MIN_TEXT_ZOOM.toFloat()..
                                    LiteAppSettingsViewModel.MAX_TEXT_ZOOM.toFloat(),
                            )
                            LaunchedEffect(clampedZoom) {
                                if (sliderState.value != clampedZoom) {
                                    sliderState.value = clampedZoom
                                }
                            }
                            Slider(
                                state = sliderState,
                                onValueChange = { rawValue ->
                                    sliderState.value = rawValue
                                    val snapped = SettingsUiPolicy.snapTextZoom(rawValue)
                                    if (snapped != state.settings.textZoom) {
                                        onEvent(LiteAppSettingsEvent.SetTextZoom(snapped))
                                    }
                                },
                                modifier = Modifier.semantics { contentDescription = zoomLabel },
                            )
                        }
                    }
                }
            }

            item(key = "icon_font_material_you") {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SettingsSectionHeader(title = stringResource(R.string.settings_theme_appearance_extras_section))
                    SettingsGroupCard {
                        SettingsNavigationRow(
                            title = stringResource(R.string.settings_theme_app_icon),
                            summary = iconSummary,
                            iconRes = CoreUiR.drawable.ic_litebox_image,
                            onClick = { onEvent(LiteAppSettingsEvent.OpenIconActionsModal) },
                        )
                        LiteBoxInsetDivider(hasLeadingIcon = true)
                        SettingsNavigationRow(
                            title = stringResource(R.string.settings_theme_reader_font),
                            summary = selectedFontLabel,
                            iconRes = CoreUiR.drawable.ic_litebox_font,
                            onClick = { onEvent(LiteAppSettingsEvent.OpenReaderFontPicker) },
                        )
                        LiteBoxInsetDivider(hasLeadingIcon = true)
                        SettingsNavigationRow(
                            title = stringResource(CoreUiR.string.material_you_colors_title),
                            summary = stringResource(R.string.settings_theme_material_you_desc),
                            iconRes = CoreUiR.drawable.ic_litebox_palette,
                            onClick = { onNavigateSettings(BrowserRoute.MaterialYouColors) },
                        )
                    }
                }
            }
        }
    }
}
