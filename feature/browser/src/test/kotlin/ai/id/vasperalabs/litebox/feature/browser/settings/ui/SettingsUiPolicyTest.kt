package ai.id.vasperalabs.litebox.feature.browser.settings.ui

import ai.id.vasperalabs.litebox.core.model.CoreWebViewSettings
import ai.id.vasperalabs.litebox.core.model.DayNightMode
import ai.id.vasperalabs.litebox.core.model.EndpointRole
import ai.id.vasperalabs.litebox.core.model.OpenLinksMode
import ai.id.vasperalabs.litebox.core.model.PermissionState
import ai.id.vasperalabs.litebox.core.model.UserAgentPreset
import ai.id.vasperalabs.litebox.core.model.UserAgentSource
import ai.id.vasperalabs.litebox.feature.browser.R
import ai.id.vasperalabs.litebox.feature.browser.settings.SettingsToastKey
import ai.id.vasperalabs.litebox.feature.browser.settings.SettingsValidationError
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsUiPolicyTest {
    @Test
    fun userAgentSummaryLabel_mapsBuiltinsPresetTitleOrCustomFallback() {
        val presets = listOf(
            UserAgentPreset(
                id = 1L,
                userAgent = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 Chrome/131.0.0.0 Safari/537.36",
                title = "Linux Desktop Chrome",
                source = UserAgentSource.BUNDLED,
            ),
            UserAgentPreset(
                id = 2L,
                userAgent = "CustomAgent/3.14",
                title = "My Custom Agent",
                source = UserAgentSource.USER,
            ),
        )

        assertEquals(
            UserAgentSummaryLabel.Resource(R.string.settings_ua_mobile_default),
            SettingsUiPolicy.userAgentSummaryLabel(CoreWebViewSettings.USER_AGENT_MOBILE, presets),
        )
        assertEquals(
            UserAgentSummaryLabel.Resource(R.string.settings_ua_mobile_default),
            SettingsUiPolicy.userAgentSummaryLabel("   ", presets),
        )
        assertEquals(
            UserAgentSummaryLabel.Resource(R.string.settings_ua_desktop_mode),
            SettingsUiPolicy.userAgentSummaryLabel(CoreWebViewSettings.USER_AGENT_DESKTOP, presets),
        )
        assertEquals(
            UserAgentSummaryLabel.Text("My Custom Agent"),
            SettingsUiPolicy.userAgentSummaryLabel("CustomAgent/3.14", presets),
        )
        assertEquals(
            UserAgentSummaryLabel.Text("ShortUnknownUA/1.0"),
            SettingsUiPolicy.userAgentSummaryLabel("ShortUnknownUA/1.0", presets),
        )

        val longUnknownUa = "Mozilla/5.0 (Unknown Device; rv:128.0) Gecko/20100101 Firefox/128.0 Extra/Token"
        val longResult = SettingsUiPolicy.userAgentSummaryLabel(longUnknownUa, presets)
        assertTrue(longResult is UserAgentSummaryLabel.Text)
        val shortened = (longResult as UserAgentSummaryLabel.Text).value
        assertTrue("Expected shortened UA <= 48 chars, got ${shortened.length}", shortened.length <= 48)
        assertTrue("Expected ellipsis suffix in '$shortened'", shortened.endsWith("…"))

        assertEquals(
            UserAgentSummaryLabel.Resource(R.string.settings_ua_desktop_mode),
            SettingsUiPolicy.userAgentSummaryLabel(
                CoreWebViewSettings.USER_AGENT_MOBILE,
                presets,
                desktopMode = true,
            ),
        )
        assertEquals(
            UserAgentSummaryLabel.Resource(R.string.settings_ua_desktop_mode),
            SettingsUiPolicy.userAgentSummaryLabel("   ", presets, desktopMode = true),
        )
        assertEquals(
            UserAgentSummaryLabel.Text("My Custom Agent"),
            SettingsUiPolicy.userAgentSummaryLabel("CustomAgent/3.14", presets, desktopMode = true),
        )
        assertEquals(
            UserAgentSummaryLabel.Resource(R.string.settings_ua_mobile_default),
            SettingsUiPolicy.userAgentSummaryLabel(
                CoreWebViewSettings.USER_AGENT_MOBILE,
                presets,
                desktopMode = false,
            ),
        )
    }

    @Test
    fun endpointRoleMetadata_mapsTitleHintsAndSupportsTestForFeedAndMonitorOnly() {
        assertEquals(5, EndpointRole.entries.size)

        val metadataByRole = EndpointRole.entries.associateWith { SettingsUiPolicy.endpointRoleMetadata(it) }
        assertEquals(5, metadataByRole.values.map { it.titleRes }.toSet().size)
        assertEquals(5, metadataByRole.values.map { it.descriptionRes }.toSet().size)
        assertEquals(5, metadataByRole.values.map { it.urlHintRes }.toSet().size)
        assertEquals(5, metadataByRole.values.map { it.emptyStateRes }.toSet().size)
        assertEquals(5, metadataByRole.values.map { it.addActionRes }.toSet().size)

        for ((role, meta) in metadataByRole) {
            assertEquals(role, meta.role)
            assertNotEquals(0, meta.titleRes)
            assertNotEquals(0, meta.descriptionRes)
            assertNotEquals(0, meta.urlHintRes)
            assertNotEquals(0, meta.emptyStateRes)
            assertNotEquals(0, meta.addActionRes)
            assertNotEquals(0, meta.iconRes)

            when (role) {
                EndpointRole.SEARCH -> {
                    assertEquals(listOf("%s"), meta.placeholderTokens)
                    assertFalse(meta.supportsTest)
                    assertFalse(meta.supportsSelector)
                }
                EndpointRole.SHARE -> {
                    assertEquals(listOf("%s", "%u", "%t"), meta.placeholderTokens)
                    assertFalse(meta.supportsTest)
                    assertFalse(meta.supportsSelector)
                }
                EndpointRole.FEED -> {
                    assertTrue(meta.placeholderTokens.isEmpty())
                    assertTrue(meta.supportsTest)
                    assertFalse(meta.supportsSelector)
                }
                EndpointRole.MONITOR -> {
                    assertTrue(meta.placeholderTokens.isEmpty())
                    assertTrue(meta.supportsTest)
                    assertTrue(meta.supportsSelector)
                }
                EndpointRole.BOOKMARK -> {
                    assertTrue(meta.placeholderTokens.isEmpty())
                    assertFalse(meta.supportsTest)
                    assertFalse(meta.supportsSelector)
                }
            }
        }
    }

    @Test
    fun validationErrorMapping_coversAllSettingsValidationErrorValues() {
        val mappedResIds = SettingsValidationError.entries.map { error ->
            val resId = SettingsUiPolicy.validationErrorMessageRes(error)
            assertNotEquals("Expected non-zero string res for $error", 0, resId)
            resId
        }
        assertEquals(SettingsValidationError.entries.size, mappedResIds.toSet().size)
    }

    @Test
    fun toastMapping_coversAllSettingsToastKeys() {
        for (key in SettingsToastKey.entries) {
            assertNotEquals(0, SettingsUiPolicy.toastStringRes(key, hasFormatArg = false))
            assertNotEquals(0, SettingsUiPolicy.toastStringRes(key, hasFormatArg = true))
        }
        assertEquals(
            R.string.toast_operation_failed,
            SettingsUiPolicy.toastStringRes(SettingsToastKey.OPERATION_FAILED, hasFormatArg = false),
        )
        assertEquals(
            R.string.toast_operation_failed,
            SettingsUiPolicy.toastStringRes(SettingsToastKey.OPERATION_FAILED, hasFormatArg = true),
        )
    }

    @Test
    fun modeAndZoomHelpers_clampZoomAndMapAllEnumValues() {
        assertEquals(50, SettingsUiPolicy.snapTextZoom(10f))
        assertEquals(50, SettingsUiPolicy.snapTextZoom(54f))
        assertEquals(60, SettingsUiPolicy.snapTextZoom(55f))
        assertEquals(150, SettingsUiPolicy.snapTextZoom(146f))
        assertEquals(250, SettingsUiPolicy.snapTextZoom(300f))

        assertEquals(
            DayNightMode.entries.size,
            DayNightMode.entries.map { SettingsUiPolicy.dayNightModeLabelRes(it) }.toSet().size,
        )
        assertEquals(
            PermissionState.entries.size,
            PermissionState.entries.map { SettingsUiPolicy.permissionStateLabelRes(it) }.toSet().size,
        )
        assertEquals(
            OpenLinksMode.entries.size,
            OpenLinksMode.entries.map { SettingsUiPolicy.openLinksModeLabelRes(it) }.toSet().size,
        )
        assertEquals(
            OpenLinksMode.entries.size,
            OpenLinksMode.entries.map { SettingsUiPolicy.openLinksModeDescriptionRes(it) }.toSet().size,
        )

        assertEquals(
            "Fetch failed (HTTP 404)",
            SettingsUiPolicy.resolveBlockListModalError("Fetch failed", "HTTP 404"),
        )
        assertEquals(
            "Invalid URL",
            SettingsUiPolicy.resolveBlockListModalError("Invalid URL", null),
        )
        assertEquals(
            "Timeout",
            SettingsUiPolicy.resolveBlockListModalError(null, "  Timeout "),
        )
        assertEquals(null, SettingsUiPolicy.resolveBlockListModalError("  ", " "))
    }
}
