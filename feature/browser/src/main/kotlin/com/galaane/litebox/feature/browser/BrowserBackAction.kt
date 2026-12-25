package com.galaane.litebox.feature.browser

/** Deterministic action produced by the 9-tier hardware Back evaluator in [BrowserBackEvaluator]. */
sealed interface BrowserBackAction {
    data object DismissDialog : BrowserBackAction
    data object CloseDrawers : BrowserBackAction
    data object ExitHtml5FullScreen : BrowserBackAction
    data object CloseUrlBarEdit : BrowserBackAction
    data object CloseFindInPage : BrowserBackAction
    data object PopNavBackStack : BrowserBackAction
    data object GoBackPopup : BrowserBackAction
    data object ClosePopupWindow : BrowserBackAction
    data object GoBackMain : BrowserBackAction
    data object ShowExitConfirmDialog : BrowserBackAction
    data object ExitTask : BrowserBackAction
}

/**
 * Pure 9-tier Back priority evaluator matching LiteBox's browser layer hierarchy.
 *
 * Evaluates [BrowserDialogState.ExitConfirm] in Tier #9 rather than Tier #1 so a second hardware Back
 * tap within [EXIT_DOUBLE_TAP_WINDOW_MS] cleanly exits the task (`finishOwnTaskOnly()`).
 */
object BrowserBackEvaluator {
    const val EXIT_DOUBLE_TAP_WINDOW_MS: Long = 3_000L

    fun evaluate(
        activeDialog: BrowserDialogState?,
        isDrawerOpen: Boolean,
        html5Fullscreen: Boolean,
        urlBarEditing: Boolean = false,
        findInPageVisible: Boolean,
        isOnWebRoute: Boolean,
        isReaderRoute: Boolean,
        hasMainWebLoaded: Boolean,
        popupVisible: Boolean,
        popupCanGoBack: Boolean,
        mainCanGoBack: Boolean,
        elapsedSinceFirstBackMs: Long?,
    ): BrowserBackAction {
        // Tier 1: Dismiss non-exit overlay dialogs/sheets first.
        if (activeDialog != null && activeDialog !is BrowserDialogState.ExitConfirm) {
            return BrowserBackAction.DismissDialog
        }
        // Tier 2: Close open Start (Bookmarks) or End (Quick Settings) drawer.
        if (isDrawerOpen) {
            return BrowserBackAction.CloseDrawers
        }
        // Tier 3: Exit active HTML5 video fullscreen view.
        if (html5Fullscreen) {
            return BrowserBackAction.ExitHtml5FullScreen
        }
        // Tier 4: Cancel inline URL bar editing before closing Find-in-Page or navigating back.
        if (urlBarEditing) {
            return BrowserBackAction.CloseUrlBarEdit
        }
        // Tier 5: Close Find-in-Page toolbar and clear highlights.
        if (findInPageVisible) {
            return BrowserBackAction.CloseFindInPage
        }
        // Tier 6: Pop NavHost overlay routes, or exit directly when launched cold into Reader.
        if (!isOnWebRoute) {
            return if (isReaderRoute && !hasMainWebLoaded) {
                BrowserBackAction.ExitTask
            } else {
                BrowserBackAction.PopNavBackStack
            }
        }
        // Tier 7: Navigate back inside popup window or close popup overlay.
        if (popupVisible) {
            return if (popupCanGoBack) {
                BrowserBackAction.GoBackPopup
            } else {
                BrowserBackAction.ClosePopupWindow
            }
        }
        // Tier 8: Navigate back inside primary WebView.
        if (mainCanGoBack) {
            return BrowserBackAction.GoBackMain
        }
        // Tier 9: Root Web screen double-tap exit guard (< 3_000 ms).
        if (activeDialog is BrowserDialogState.ExitConfirm) {
            return if (elapsedSinceFirstBackMs != null &&
                elapsedSinceFirstBackMs in 0L until EXIT_DOUBLE_TAP_WINDOW_MS
            ) {
                BrowserBackAction.ExitTask
            } else {
                BrowserBackAction.DismissDialog
            }
        }
        return BrowserBackAction.ShowExitConfirmDialog
    }
}
