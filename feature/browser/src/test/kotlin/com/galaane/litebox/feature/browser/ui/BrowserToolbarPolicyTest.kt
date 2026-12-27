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
    fun isCompactToolbarWidth_collapsesBelow600DpAndExpandsAt600DpOrWider() {
        assertTrue(isCompactToolbarWidth(320.dp))
        assertTrue(isCompactToolbarWidth(412.dp))
        assertTrue(isCompactToolbarWidth(599.dp))
        assertFalse(isCompactToolbarWidth(600.dp))
        assertFalse(isCompactToolbarWidth(840.dp))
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
    fun resolveToolbarInlineActions_compactWidths_listsOnlyBackAddressQuickSettingsAndOverflow() {
        val expected = listOf(
            BrowserToolbarInlineAction.BACK,
            BrowserToolbarInlineAction.ADDRESS_BAR,
            BrowserToolbarInlineAction.QUICK_SETTINGS,
            BrowserToolbarInlineAction.OVERFLOW,
        )
        assertEquals(expected, resolveToolbarInlineActions(isCompactWidth = true, hasSavedLiteApp = true))
        assertEquals(expected, resolveToolbarInlineActions(isCompactWidth = true, hasSavedLiteApp = false))
    }

    @Test
    fun resolveToolbarInlineActions_wideWidths_includesForwardAndOptionalBookmarksWithoutReaderOrRefresh() {
        assertEquals(
            listOf(
                BrowserToolbarInlineAction.BACK,
                BrowserToolbarInlineAction.FORWARD,
                BrowserToolbarInlineAction.ADDRESS_BAR,
                BrowserToolbarInlineAction.BOOKMARKS,
                BrowserToolbarInlineAction.QUICK_SETTINGS,
                BrowserToolbarInlineAction.OVERFLOW,
            ),
            resolveToolbarInlineActions(isCompactWidth = false, hasSavedLiteApp = true),
        )
        assertEquals(
            listOf(
                BrowserToolbarInlineAction.BACK,
                BrowserToolbarInlineAction.FORWARD,
                BrowserToolbarInlineAction.ADDRESS_BAR,
                BrowserToolbarInlineAction.QUICK_SETTINGS,
                BrowserToolbarInlineAction.OVERFLOW,
            ),
            resolveToolbarInlineActions(isCompactWidth = false, hasSavedLiteApp = false),
        )
    }

    @Test
    fun resolveToolbarInlineActions_atCompactWidthBoundary_switchesCleanlyAt600Dp() {
        assertEquals(
            listOf(
                BrowserToolbarInlineAction.BACK,
                BrowserToolbarInlineAction.ADDRESS_BAR,
                BrowserToolbarInlineAction.QUICK_SETTINGS,
                BrowserToolbarInlineAction.OVERFLOW,
            ),
            resolveToolbarInlineActions(
                isCompactWidth = isCompactToolbarWidth(599.dp),
                hasSavedLiteApp = true,
            ),
        )
        assertEquals(
            listOf(
                BrowserToolbarInlineAction.BACK,
                BrowserToolbarInlineAction.FORWARD,
                BrowserToolbarInlineAction.ADDRESS_BAR,
                BrowserToolbarInlineAction.BOOKMARKS,
                BrowserToolbarInlineAction.QUICK_SETTINGS,
                BrowserToolbarInlineAction.OVERFLOW,
            ),
            resolveToolbarInlineActions(
                isCompactWidth = isCompactToolbarWidth(600.dp),
                hasSavedLiteApp = true,
            ),
        )
    }

    @Test
    fun resolveToolbarOverflowEntries_compactIdle_listsForwardRefreshOptionalBookmarksDividerMinimizeAndClose() {
        assertEquals(
            listOf(
                BrowserToolbarOverflowEntry.FORWARD,
                BrowserToolbarOverflowEntry.REFRESH,
                BrowserToolbarOverflowEntry.BOOKMARKS,
                BrowserToolbarOverflowEntry.DIVIDER,
                BrowserToolbarOverflowEntry.MINIMIZE_TO_HOME,
                BrowserToolbarOverflowEntry.CLOSE_LITE_APP,
            ),
            resolveToolbarOverflowEntries(isCompactWidth = true, hasSavedLiteApp = true, isLoading = false),
        )
        assertEquals(
            listOf(
                BrowserToolbarOverflowEntry.FORWARD,
                BrowserToolbarOverflowEntry.REFRESH,
                BrowserToolbarOverflowEntry.DIVIDER,
                BrowserToolbarOverflowEntry.MINIMIZE_TO_HOME,
                BrowserToolbarOverflowEntry.CLOSE_LITE_APP,
            ),
            resolveToolbarOverflowEntries(isCompactWidth = true, hasSavedLiteApp = false, isLoading = false),
        )
    }

    @Test
    fun resolveToolbarOverflowEntries_loadingState_swapsRefreshForStopLoadingAcrossWidths() {
        assertEquals(
            listOf(
                BrowserToolbarOverflowEntry.FORWARD,
                BrowserToolbarOverflowEntry.STOP_LOADING,
                BrowserToolbarOverflowEntry.BOOKMARKS,
                BrowserToolbarOverflowEntry.DIVIDER,
                BrowserToolbarOverflowEntry.MINIMIZE_TO_HOME,
                BrowserToolbarOverflowEntry.CLOSE_LITE_APP,
            ),
            resolveToolbarOverflowEntries(isCompactWidth = true, hasSavedLiteApp = true, isLoading = true),
        )
        assertEquals(
            listOf(
                BrowserToolbarOverflowEntry.FORWARD,
                BrowserToolbarOverflowEntry.STOP_LOADING,
                BrowserToolbarOverflowEntry.DIVIDER,
                BrowserToolbarOverflowEntry.MINIMIZE_TO_HOME,
                BrowserToolbarOverflowEntry.CLOSE_LITE_APP,
            ),
            resolveToolbarOverflowEntries(isCompactWidth = true, hasSavedLiteApp = false, isLoading = true),
        )
        val expectedWide = listOf(
            BrowserToolbarOverflowEntry.STOP_LOADING,
            BrowserToolbarOverflowEntry.DIVIDER,
            BrowserToolbarOverflowEntry.MINIMIZE_TO_HOME,
            BrowserToolbarOverflowEntry.CLOSE_LITE_APP,
        )
        assertEquals(expectedWide, resolveToolbarOverflowEntries(isCompactWidth = false, hasSavedLiteApp = true, isLoading = true))
        assertEquals(expectedWide, resolveToolbarOverflowEntries(isCompactWidth = false, hasSavedLiteApp = false, isLoading = true))
    }

    @Test
    fun resolveToolbarOverflowEntries_wideIdle_listsRefreshDividerMinimizeAndClose() {
        val expected = listOf(
            BrowserToolbarOverflowEntry.REFRESH,
            BrowserToolbarOverflowEntry.DIVIDER,
            BrowserToolbarOverflowEntry.MINIMIZE_TO_HOME,
            BrowserToolbarOverflowEntry.CLOSE_LITE_APP,
        )
        assertEquals(expected, resolveToolbarOverflowEntries(isCompactWidth = false, hasSavedLiteApp = true, isLoading = false))
        assertEquals(expected, resolveToolbarOverflowEntries(isCompactWidth = false, hasSavedLiteApp = false, isLoading = false))
    }

    @Test
    fun resolveToolbarOverflowEntries_atCompactWidthBoundary_switchesCleanlyAt600Dp() {
        assertEquals(
            listOf(
                BrowserToolbarOverflowEntry.FORWARD,
                BrowserToolbarOverflowEntry.REFRESH,
                BrowserToolbarOverflowEntry.BOOKMARKS,
                BrowserToolbarOverflowEntry.DIVIDER,
                BrowserToolbarOverflowEntry.MINIMIZE_TO_HOME,
                BrowserToolbarOverflowEntry.CLOSE_LITE_APP,
            ),
            resolveToolbarOverflowEntries(
                isCompactWidth = isCompactToolbarWidth(599.dp),
                hasSavedLiteApp = true,
                isLoading = false,
            ),
        )
        assertEquals(
            listOf(
                BrowserToolbarOverflowEntry.REFRESH,
                BrowserToolbarOverflowEntry.DIVIDER,
                BrowserToolbarOverflowEntry.MINIMIZE_TO_HOME,
                BrowserToolbarOverflowEntry.CLOSE_LITE_APP,
            ),
            resolveToolbarOverflowEntries(
                isCompactWidth = isCompactToolbarWidth(600.dp),
                hasSavedLiteApp = true,
                isLoading = false,
            ),
        )
    }

    @Test
    fun resolveQuickSettingsHeaderActions_enablesLiteAppSettingsOnlyWhenPersistable() {
        assertEquals(
            QuickSettingsHeaderActionAvailability(
                liteAppSettingsEnabled = true,
                moreSettingsEnabled = true,
            ),
            resolveQuickSettingsHeaderActions(canPersistSettings = true),
        )
        assertEquals(
            QuickSettingsHeaderActionAvailability(
                liteAppSettingsEnabled = false,
                moreSettingsEnabled = true,
            ),
            resolveQuickSettingsHeaderActions(canPersistSettings = false),
        )
    }

    @Test
    fun resolveQuickSettingsReaderActionState_distinguishesHiddenEligibleAndReady() {
        assertEquals(
            QuickSettingsReaderActionState.HIDDEN,
            resolveQuickSettingsReaderActionState(
                isReaderArticleReady = false,
                isCurrentUrlReaderEligible = false,
            ),
        )
        assertEquals(
            QuickSettingsReaderActionState.ELIGIBLE,
            resolveQuickSettingsReaderActionState(
                isReaderArticleReady = false,
                isCurrentUrlReaderEligible = true,
            ),
        )
        assertEquals(
            QuickSettingsReaderActionState.READY,
            resolveQuickSettingsReaderActionState(
                isReaderArticleReady = true,
                isCurrentUrlReaderEligible = true,
            ),
        )
        assertEquals(
            QuickSettingsReaderActionState.READY,
            resolveQuickSettingsReaderActionState(
                isReaderArticleReady = true,
                isCurrentUrlReaderEligible = false,
            ),
        )
    }

    @Test
    fun resolveQuickSettingsReaderActionState_ignoresMainArticleReadyWhilePopupIsVisible() {
        assertEquals(
            QuickSettingsReaderActionState.HIDDEN,
            resolveQuickSettingsReaderActionState(
                isReaderArticleReady = true,
                isCurrentUrlReaderEligible = false,
                isPopupVisible = true,
            ),
        )
        assertEquals(
            QuickSettingsReaderActionState.ELIGIBLE,
            resolveQuickSettingsReaderActionState(
                isReaderArticleReady = true,
                isCurrentUrlReaderEligible = true,
                isPopupVisible = true,
            ),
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
