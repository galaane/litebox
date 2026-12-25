package com.galaane.litebox.feature.browser.ui

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.galaane.litebox.core.model.SandboxPalette
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BrowserToolbarPolicyTest {
    @Test
    fun isCompactToolbarWidth_collapsesBelow410DpAndExpandsAt410DpOrWider() {
        assertTrue(isCompactToolbarWidth(320.dp))
        assertTrue(isCompactToolbarWidth(360.dp))
        assertTrue(isCompactToolbarWidth(409.dp))
        assertFalse(isCompactToolbarWidth(410.dp))
        assertFalse(isCompactToolbarWidth(480.dp))
    }

    @Test
    fun normalizedProgressFraction_clampsOutOfRangeValues() {
        assertEquals(0f, normalizedProgressFraction(-15), 0.0001f)
        assertEquals(0f, normalizedProgressFraction(0), 0.0001f)
        assertEquals(0.45f, normalizedProgressFraction(45), 0.0001f)
        assertEquals(1f, normalizedProgressFraction(100), 0.0001f)
        assertEquals(1f, normalizedProgressFraction(160), 0.0001f)
    }

    @Test
    fun resolveToolbarBackgroundArgb_handlesIncognitoSavedAppThemeColorAndFallback() {
        val defaultSurface = 0xFFF3ECEB.toInt()
        assertEquals(
            0xFF202124.toInt(),
            resolveToolbarBackgroundArgb(
                isIncognito = true,
                hasSavedLiteApp = true,
                themeColorHex = "#336699",
                defaultSurfaceArgb = defaultSurface,
            ),
        )
        assertEquals(
            SandboxPalette.parseThemeColorOrDefault("#336699"),
            resolveToolbarBackgroundArgb(
                isIncognito = false,
                hasSavedLiteApp = true,
                themeColorHex = "#336699",
                defaultSurfaceArgb = defaultSurface,
            ),
        )
        assertEquals(
            SandboxPalette.parseThemeColorOrDefault(null),
            resolveToolbarBackgroundArgb(
                isIncognito = false,
                hasSavedLiteApp = true,
                themeColorHex = null,
                defaultSurfaceArgb = defaultSurface,
            ),
        )
        assertEquals(
            SandboxPalette.parseThemeColorOrDefault("#336699"),
            resolveToolbarBackgroundArgb(
                isIncognito = false,
                hasSavedLiteApp = false,
                themeColorHex = "#336699",
                defaultSurfaceArgb = defaultSurface,
            ),
        )
        assertEquals(
            defaultSurface,
            resolveToolbarBackgroundArgb(
                isIncognito = false,
                hasSavedLiteApp = false,
                themeColorHex = "  ",
                defaultSurfaceArgb = defaultSurface,
            ),
        )
    }

    @Test
    fun resolveUserScriptRowAlpha_usesFullOpacityWhenEditableAndDisabledAlphaOtherwise() {
        assertEquals(1f, resolveUserScriptRowAlpha(canPersistSettings = true), 0.0001f)
        assertEquals(0.38f, resolveUserScriptRowAlpha(canPersistSettings = false), 0.0001f)
    }

    @Test
    fun resolveToolbarOverflowEntries_compactWithSavedLiteApp_listsForwardBookmarksDividerMinimizeAndClose() {
        assertEquals(
            listOf(
                BrowserToolbarOverflowEntry.FORWARD,
                BrowserToolbarOverflowEntry.BOOKMARKS,
                BrowserToolbarOverflowEntry.DIVIDER,
                BrowserToolbarOverflowEntry.MINIMIZE_TO_HOME,
                BrowserToolbarOverflowEntry.CLOSE_LITE_APP,
            ),
            resolveToolbarOverflowEntries(isCompactWidth = true, hasSavedLiteApp = true),
        )
    }

    @Test
    fun resolveToolbarOverflowEntries_compactWithoutSavedLiteApp_omitsBookmarksButKeepsDivider() {
        assertEquals(
            listOf(
                BrowserToolbarOverflowEntry.FORWARD,
                BrowserToolbarOverflowEntry.DIVIDER,
                BrowserToolbarOverflowEntry.MINIMIZE_TO_HOME,
                BrowserToolbarOverflowEntry.CLOSE_LITE_APP,
            ),
            resolveToolbarOverflowEntries(isCompactWidth = true, hasSavedLiteApp = false),
        )
    }

    @Test
    fun resolveToolbarOverflowEntries_wideWidths_listsOnlyMinimizeAndCloseWithoutLeadingDivider() {
        val expected = listOf(
            BrowserToolbarOverflowEntry.MINIMIZE_TO_HOME,
            BrowserToolbarOverflowEntry.CLOSE_LITE_APP,
        )
        assertEquals(expected, resolveToolbarOverflowEntries(isCompactWidth = false, hasSavedLiteApp = true))
        assertEquals(expected, resolveToolbarOverflowEntries(isCompactWidth = false, hasSavedLiteApp = false))
    }

    @Test
    fun resolveToolbarOverflowEntries_atCompactWidthBoundary_switchesCleanlyAt410Dp() {
        assertEquals(
            listOf(
                BrowserToolbarOverflowEntry.FORWARD,
                BrowserToolbarOverflowEntry.BOOKMARKS,
                BrowserToolbarOverflowEntry.DIVIDER,
                BrowserToolbarOverflowEntry.MINIMIZE_TO_HOME,
                BrowserToolbarOverflowEntry.CLOSE_LITE_APP,
            ),
            resolveToolbarOverflowEntries(
                isCompactWidth = isCompactToolbarWidth(409.dp),
                hasSavedLiteApp = true,
            ),
        )
        assertEquals(
            listOf(
                BrowserToolbarOverflowEntry.MINIMIZE_TO_HOME,
                BrowserToolbarOverflowEntry.CLOSE_LITE_APP,
            ),
            resolveToolbarOverflowEntries(
                isCompactWidth = isCompactToolbarWidth(410.dp),
                hasSavedLiteApp = true,
            ),
        )
    }

    @Test
    fun resolveQuickSettingsHeaderActions_keepsMinimizeAndCloseEnabledAcrossSavedTransientAndIncognito() {
        assertEquals(
            QuickSettingsHeaderActionAvailability(
                liteAppSettingsEnabled = true,
                moreSettingsEnabled = true,
                minimizeToHomeEnabled = true,
                closeLiteAppEnabled = true,
            ),
            resolveQuickSettingsHeaderActions(canPersistSettings = true),
        )
        assertEquals(
            QuickSettingsHeaderActionAvailability(
                liteAppSettingsEnabled = false,
                moreSettingsEnabled = true,
                minimizeToHomeEnabled = true,
                closeLiteAppEnabled = true,
            ),
            resolveQuickSettingsHeaderActions(canPersistSettings = false),
        )
    }

    @Test
    fun resolveInitialUrlBarDraft_prefersDisplayedUrlAndFallsBackFromBlankOrAboutBlank() {
        assertEquals(
            "https://example.org/path",
            resolveInitialUrlBarDraft(
                displayedUrl = "  https://example.org/path  ",
                startUrl = "https://start.example/",
            ),
        )
        assertEquals(
            "https://start.example/",
            resolveInitialUrlBarDraft(
                displayedUrl = "   ",
                startUrl = "  https://start.example/  ",
            ),
        )
        assertEquals(
            "https://start.example/",
            resolveInitialUrlBarDraft(
                displayedUrl = "ABOUT:BLANK",
                startUrl = "https://start.example/",
            ),
        )
        assertEquals(
            "",
            resolveInitialUrlBarDraft(
                displayedUrl = "about:blank",
                startUrl = "  about:blank ",
            ),
        )
        assertEquals(
            "",
            resolveInitialUrlBarDraft(displayedUrl = "", startUrl = null),
        )
    }

    @Test
    fun canSubmitUrlBarInput_rejectsBlankAndAcceptsNonBlankInput() {
        assertFalse(canSubmitUrlBarInput(""))
        assertFalse(canSubmitUrlBarInput("   \t\n  "))
        assertTrue(canSubmitUrlBarInput("example.org"))
        assertTrue(canSubmitUrlBarInput("  search query "))
    }

    @Test
    fun resolveAddressPillBackground_improvesContrastForDarkAndLightInk() {
        val forDarkInk = resolveAddressPillBackground(Color.Black)
        val forLightInk = resolveAddressPillBackground(Color.White)
        assertEquals(Color.White.copy(alpha = 0.18f), forDarkInk)
        assertEquals(Color.Black.copy(alpha = 0.18f), forLightInk)
    }
}
