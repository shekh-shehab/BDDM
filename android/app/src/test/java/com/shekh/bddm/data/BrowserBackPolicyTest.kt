package com.shekh.bddm.data

import org.junit.Assert.*
import org.junit.Test

class BrowserBackPolicyTest {

    private fun act(
        fullscreen: Boolean = false,
        overlay: Boolean = false,
        canGoBack: Boolean = false,
        openerId: String? = null,
        openerOpen: Boolean = openerId != null,
    ) = BrowserBackPolicy.decide(fullscreen, overlay, canGoBack, openerId, openerOpen)

    @Test
    fun fullscreenComesFirst() {
        assertEquals(
            BrowserBackAction.EXIT_FULLSCREEN,
            act(fullscreen = true, overlay = true, canGoBack = true, openerId = "parent"),
        )
    }

    @Test
    fun overlaysDismissBeforePageHistory() {
        assertEquals(
            BrowserBackAction.DISMISS_UI,
            act(overlay = true, canGoBack = true, openerId = "parent"),
        )
    }

    @Test
    fun goesBackInTheTabWhenThereIsHistory() {
        assertEquals(BrowserBackAction.GO_BACK_IN_TAB, act(canGoBack = true, openerId = "parent"))
        assertTrue(BrowserBackPolicy.shouldIntercept(false, false, true, null, false))
    }

    @Test
    fun closesPopupAndReturnsToOpenerWhenThereIsNoHistory() {
        assertEquals(BrowserBackAction.CLOSE_TO_OPENER, act(openerId = "parent", openerOpen = true))
        assertTrue(BrowserBackPolicy.shouldIntercept(false, false, false, "parent", true))
    }

    @Test
    fun leavesTheBrowserWhenOpenerIsGone() {
        assertEquals(BrowserBackAction.LEAVE_BROWSER, act(openerId = "parent", openerOpen = false))
        assertFalse(BrowserBackPolicy.shouldIntercept(false, false, false, "parent", false))
    }

    @Test
    fun leavesTheBrowserWhenThereIsNoHistoryAndNoOpener() {
        assertEquals(BrowserBackAction.LEAVE_BROWSER, act())
        assertFalse(BrowserBackPolicy.shouldIntercept(false, false, false, null, false))
        assertFalse(BrowserBackPolicy.shouldIntercept(false, false, false, "", false))
    }
}
