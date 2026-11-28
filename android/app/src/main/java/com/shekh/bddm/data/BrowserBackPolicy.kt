package com.shekh.bddm.data

/**
 * Item 128: system Back in the in-app browser, in Chrome's order.
 * Overlays and fullscreen first, then the tab's page history, then close a
 * tab that another page opened, and only then leave the browser.
 */
enum class BrowserBackAction {
    EXIT_FULLSCREEN,
    DISMISS_UI,
    GO_BACK_IN_TAB,
    CLOSE_TO_OPENER,
    LEAVE_BROWSER,
}

object BrowserBackPolicy {
    fun decide(
        isFullscreen: Boolean,
        hasOverlay: Boolean,
        canGoBack: Boolean,
        openerId: String?,
        openerOpen: Boolean,
    ): BrowserBackAction = when {
        isFullscreen -> BrowserBackAction.EXIT_FULLSCREEN
        hasOverlay -> BrowserBackAction.DISMISS_UI
        canGoBack -> BrowserBackAction.GO_BACK_IN_TAB
        !openerId.isNullOrBlank() && openerOpen -> BrowserBackAction.CLOSE_TO_OPENER
        else -> BrowserBackAction.LEAVE_BROWSER
    }

    /** When this is false, the system Back callback stays disabled so the predictive back gesture can leave the browser. */
    fun shouldIntercept(
        isFullscreen: Boolean,
        hasOverlay: Boolean,
        canGoBack: Boolean,
        openerId: String?,
        openerOpen: Boolean,
    ): Boolean = decide(isFullscreen, hasOverlay, canGoBack, openerId, openerOpen) != BrowserBackAction.LEAVE_BROWSER
}
