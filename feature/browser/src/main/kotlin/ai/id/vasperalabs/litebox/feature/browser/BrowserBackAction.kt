package ai.id.vasperalabs.litebox.feature.browser

/** Deterministic action produced by the 8-tier hardware Back evaluator in [BrowserBackEvaluator]. */
sealed interface BrowserBackAction {
    data object DismissDialog : BrowserBackAction
    data object CloseDrawers : BrowserBackAction
    data object ExitHtml5FullScreen : BrowserBackAction
    data object CloseFindInPage : BrowserBackAction
    data object PopNavBackStack : BrowserBackAction
    data object GoBackPopup : BrowserBackAction
    data object ClosePopupWindow : BrowserBackAction
    data object GoBackMain : BrowserBackAction
    data object ShowExitConfirmDialog : BrowserBackAction
    data object ExitTask : BrowserBackAction
}

/**
 * Pure 8-tier Back priority evaluator matching LiteBox's browser layer hierarchy.
 *
 * Evaluates [BrowserDialogState.ExitConfirm] in Tier #8 rather than Tier #1 so a second hardware Back
 * tap within [EXIT_DOUBLE_TAP_WINDOW_MS] cleanly exits the task (`finishOwnTaskOnly()`).
 */
object BrowserBackEvaluator {
    const val EXIT_DOUBLE_TAP_WINDOW_MS: Long = 3_000L

    fun evaluate(
        activeDialog: BrowserDialogState?,
        isDrawerOpen: Boolean,
        html5Fullscreen: Boolean,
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
        // Tier 4: Close Find-in-Page toolbar and clear highlights.
        if (findInPageVisible) {
            return BrowserBackAction.CloseFindInPage
        }
        // Tier 5: Pop NavHost overlay routes, or exit directly when launched cold into Reader.
        if (!isOnWebRoute) {
            return if (isReaderRoute && !hasMainWebLoaded) {
                BrowserBackAction.ExitTask
            } else {
                BrowserBackAction.PopNavBackStack
            }
        }
        // Tier 6: Navigate back inside popup window or close popup overlay.
        if (popupVisible) {
            return if (popupCanGoBack) {
                BrowserBackAction.GoBackPopup
            } else {
                BrowserBackAction.ClosePopupWindow
            }
        }
        // Tier 7: Navigate back inside primary WebView.
        if (mainCanGoBack) {
            return BrowserBackAction.GoBackMain
        }
        // Tier 8: Root Web screen double-tap exit guard (< 3_000 ms).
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
