package com.galaane.litebox.feature.browser

import com.galaane.litebox.core.model.Sandbox
import org.junit.Assert.assertEquals
import org.junit.Test

class BrowserBackActionTest {
    @Test
    fun evaluate_eightTierPrecedence_enforcesAllLayersAndTwoTapWindow() {
        assertEquals(3_000L, BrowserBackEvaluator.EXIT_DOUBLE_TAP_WINDOW_MS)

        // Tier 1: non-exit dialog beats everything else (drawers, fullscreen, find, nav, popup, main)
        assertEquals(
            BrowserBackAction.DismissDialog,
            BrowserBackEvaluator.evaluate(
                activeDialog = BrowserDialogState.HttpAuth(requestId = 1L, host = "example.com", realm = "App"),
                isDrawerOpen = true,
                html5Fullscreen = true,
                findInPageVisible = true,
                isOnWebRoute = false,
                isReaderRoute = false,
                hasMainWebLoaded = true,
                popupVisible = true,
                popupCanGoBack = true,
                mainCanGoBack = true,
                elapsedSinceFirstBackMs = null,
            ),
        )
        assertEquals(
            BrowserBackAction.DismissDialog,
            BrowserBackEvaluator.evaluate(
                activeDialog = BrowserDialogState.SandboxPicker(Sandbox.DEFAULT, emptyMap()),
                isDrawerOpen = true,
                html5Fullscreen = true,
                findInPageVisible = true,
                isOnWebRoute = true,
                isReaderRoute = false,
                hasMainWebLoaded = true,
                popupVisible = false,
                popupCanGoBack = false,
                mainCanGoBack = true,
                elapsedSinceFirstBackMs = null,
            ),
        )

        // Tier 2: open drawer beats fullscreen/find/nav/popup/main
        assertEquals(
            BrowserBackAction.CloseDrawers,
            BrowserBackEvaluator.evaluate(
                activeDialog = null,
                isDrawerOpen = true,
                html5Fullscreen = true,
                findInPageVisible = true,
                isOnWebRoute = false,
                isReaderRoute = false,
                hasMainWebLoaded = true,
                popupVisible = true,
                popupCanGoBack = true,
                mainCanGoBack = true,
                elapsedSinceFirstBackMs = null,
            ),
        )

        // Tier 3: HTML5 fullscreen beats find/nav/popup/main
        assertEquals(
            BrowserBackAction.ExitHtml5FullScreen,
            BrowserBackEvaluator.evaluate(
                activeDialog = null,
                isDrawerOpen = false,
                html5Fullscreen = true,
                findInPageVisible = true,
                isOnWebRoute = false,
                isReaderRoute = false,
                hasMainWebLoaded = true,
                popupVisible = true,
                popupCanGoBack = true,
                mainCanGoBack = true,
                elapsedSinceFirstBackMs = null,
            ),
        )

        // Tier 4: Find-in-Page beats nav/popup/main
        assertEquals(
            BrowserBackAction.CloseFindInPage,
            BrowserBackEvaluator.evaluate(
                activeDialog = null,
                isDrawerOpen = false,
                html5Fullscreen = false,
                findInPageVisible = true,
                isOnWebRoute = false,
                isReaderRoute = false,
                hasMainWebLoaded = true,
                popupVisible = true,
                popupCanGoBack = true,
                mainCanGoBack = true,
                elapsedSinceFirstBackMs = null,
            ),
        )

        // Tier 5: NavHost back stack (> Web) -> PopNavBackStack vs ColdReaderRoot -> ExitTask
        assertEquals(
            BrowserBackAction.PopNavBackStack,
            BrowserBackEvaluator.evaluate(
                activeDialog = null,
                isDrawerOpen = false,
                html5Fullscreen = false,
                findInPageVisible = false,
                isOnWebRoute = false,
                isReaderRoute = true,
                hasMainWebLoaded = true,
                popupVisible = true,
                popupCanGoBack = true,
                mainCanGoBack = true,
                elapsedSinceFirstBackMs = null,
            ),
        )
        assertEquals(
            BrowserBackAction.PopNavBackStack,
            BrowserBackEvaluator.evaluate(
                activeDialog = null,
                isDrawerOpen = false,
                html5Fullscreen = false,
                findInPageVisible = false,
                isOnWebRoute = false,
                isReaderRoute = false,
                hasMainWebLoaded = false,
                popupVisible = false,
                popupCanGoBack = false,
                mainCanGoBack = false,
                elapsedSinceFirstBackMs = null,
            ),
        )
        assertEquals(
            BrowserBackAction.ExitTask,
            BrowserBackEvaluator.evaluate(
                activeDialog = null,
                isDrawerOpen = false,
                html5Fullscreen = false,
                findInPageVisible = false,
                isOnWebRoute = false,
                isReaderRoute = true,
                hasMainWebLoaded = false,
                popupVisible = false,
                popupCanGoBack = false,
                mainCanGoBack = false,
                elapsedSinceFirstBackMs = null,
            ),
        )

        // Tier 6: Popup WebView back vs close popup
        assertEquals(
            BrowserBackAction.GoBackPopup,
            BrowserBackEvaluator.evaluate(
                activeDialog = null,
                isDrawerOpen = false,
                html5Fullscreen = false,
                findInPageVisible = false,
                isOnWebRoute = true,
                isReaderRoute = false,
                hasMainWebLoaded = true,
                popupVisible = true,
                popupCanGoBack = true,
                mainCanGoBack = true,
                elapsedSinceFirstBackMs = null,
            ),
        )
        assertEquals(
            BrowserBackAction.ClosePopupWindow,
            BrowserBackEvaluator.evaluate(
                activeDialog = null,
                isDrawerOpen = false,
                html5Fullscreen = false,
                findInPageVisible = false,
                isOnWebRoute = true,
                isReaderRoute = false,
                hasMainWebLoaded = true,
                popupVisible = true,
                popupCanGoBack = false,
                mainCanGoBack = true,
                elapsedSinceFirstBackMs = null,
            ),
        )

        // Tier 7: Main WebView back
        assertEquals(
            BrowserBackAction.GoBackMain,
            BrowserBackEvaluator.evaluate(
                activeDialog = null,
                isDrawerOpen = false,
                html5Fullscreen = false,
                findInPageVisible = false,
                isOnWebRoute = true,
                isReaderRoute = false,
                hasMainWebLoaded = true,
                popupVisible = false,
                popupCanGoBack = false,
                mainCanGoBack = true,
                elapsedSinceFirstBackMs = null,
            ),
        )

        // Tier 8: Root Web screen -> ExitConfirm + 2-tap < 3_000 ms window
        assertEquals(
            BrowserBackAction.ShowExitConfirmDialog,
            BrowserBackEvaluator.evaluate(
                activeDialog = null,
                isDrawerOpen = false,
                html5Fullscreen = false,
                findInPageVisible = false,
                isOnWebRoute = true,
                isReaderRoute = false,
                hasMainWebLoaded = true,
                popupVisible = false,
                popupCanGoBack = false,
                mainCanGoBack = false,
                elapsedSinceFirstBackMs = null,
            ),
        )
        assertEquals(
            BrowserBackAction.ExitTask,
            BrowserBackEvaluator.evaluate(
                activeDialog = BrowserDialogState.ExitConfirm("News"),
                isDrawerOpen = false,
                html5Fullscreen = false,
                findInPageVisible = false,
                isOnWebRoute = true,
                isReaderRoute = false,
                hasMainWebLoaded = false,
                popupVisible = false,
                popupCanGoBack = false,
                mainCanGoBack = false,
                elapsedSinceFirstBackMs = 2_500L,
            ),
        )
        assertEquals(
            BrowserBackAction.DismissDialog,
            BrowserBackEvaluator.evaluate(
                activeDialog = BrowserDialogState.ExitConfirm("News"),
                isDrawerOpen = false,
                html5Fullscreen = false,
                findInPageVisible = false,
                isOnWebRoute = true,
                isReaderRoute = false,
                hasMainWebLoaded = false,
                popupVisible = false,
                popupCanGoBack = false,
                mainCanGoBack = false,
                elapsedSinceFirstBackMs = 3_000L,
            ),
        )
    }

    @Test
    fun evaluate_urlBarEditing_precedenceBetweenFullscreenAndFindInPage() {
        // Tier 1 (non-exit dialog), Tier 2 (drawer), Tier 3 (HTML5 fullscreen) beat urlBarEditing.
        assertEquals(
            BrowserBackAction.DismissDialog,
            BrowserBackEvaluator.evaluate(
                activeDialog = BrowserDialogState.SandboxPicker(Sandbox.DEFAULT, emptyMap()),
                isDrawerOpen = false,
                html5Fullscreen = false,
                urlBarEditing = true,
                findInPageVisible = true,
                isOnWebRoute = true,
                isReaderRoute = false,
                hasMainWebLoaded = true,
                popupVisible = true,
                popupCanGoBack = true,
                mainCanGoBack = true,
                elapsedSinceFirstBackMs = null,
            ),
        )
        assertEquals(
            BrowserBackAction.CloseDrawers,
            BrowserBackEvaluator.evaluate(
                activeDialog = null,
                isDrawerOpen = true,
                html5Fullscreen = false,
                urlBarEditing = true,
                findInPageVisible = true,
                isOnWebRoute = true,
                isReaderRoute = false,
                hasMainWebLoaded = true,
                popupVisible = true,
                popupCanGoBack = true,
                mainCanGoBack = true,
                elapsedSinceFirstBackMs = null,
            ),
        )
        assertEquals(
            BrowserBackAction.ExitHtml5FullScreen,
            BrowserBackEvaluator.evaluate(
                activeDialog = null,
                isDrawerOpen = false,
                html5Fullscreen = true,
                urlBarEditing = true,
                findInPageVisible = true,
                isOnWebRoute = true,
                isReaderRoute = false,
                hasMainWebLoaded = true,
                popupVisible = true,
                popupCanGoBack = true,
                mainCanGoBack = true,
                elapsedSinceFirstBackMs = null,
            ),
        )
        // Tier 4: urlBarEditing beats Find-in-Page, non-Web route, popup, main back, and ExitConfirm.
        assertEquals(
            BrowserBackAction.CloseUrlBarEdit,
            BrowserBackEvaluator.evaluate(
                activeDialog = BrowserDialogState.ExitConfirm("News"),
                isDrawerOpen = false,
                html5Fullscreen = false,
                urlBarEditing = true,
                findInPageVisible = true,
                isOnWebRoute = false,
                isReaderRoute = false,
                hasMainWebLoaded = true,
                popupVisible = true,
                popupCanGoBack = true,
                mainCanGoBack = true,
                elapsedSinceFirstBackMs = 100L,
            ),
        )
        // With urlBarEditing = false, Find-in-Page still wins.
        assertEquals(
            BrowserBackAction.CloseFindInPage,
            BrowserBackEvaluator.evaluate(
                activeDialog = null,
                isDrawerOpen = false,
                html5Fullscreen = false,
                urlBarEditing = false,
                findInPageVisible = true,
                isOnWebRoute = true,
                isReaderRoute = false,
                hasMainWebLoaded = true,
                popupVisible = true,
                popupCanGoBack = true,
                mainCanGoBack = true,
                elapsedSinceFirstBackMs = null,
            ),
        )
    }
}
