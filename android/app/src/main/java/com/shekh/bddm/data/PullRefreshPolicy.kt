package com.shekh.bddm.data

/**
 * Item 126: pull-down-to-refresh must not fire while the page (or a scrolling box
 * inside it, such as a chat list or a map) still wants the downward drag.
 * Pure so it can be unit tested.
 */
object PullRefreshPolicy {
    /** How long a new touch waits for the page script to say whether it scrolls inside. */
    const val WAIT_FOR_PAGE_MS = 150L

    /**
     * True when the content can still scroll up, i.e. pull-to-refresh must NOT start.
     * [pageBlocked]: the page script's answer for this touch (null = no answer yet).
     */
    fun childCanScrollUp(
        webScrollY: Int,
        pageBlocked: Boolean?,
        msSinceTouchDown: Long,
        editingAddress: Boolean = false,
        fullscreen: Boolean = false,
        atTouchDown: Boolean = false,
    ): Boolean = when {
        editingAddress || fullscreen -> true
        webScrollY > 0 -> true
        // SwipeRefreshLayout must record the finger on ACTION_DOWN or it ignores the
        // whole gesture, so the page's answer only matters once the finger moves.
        atTouchDown -> false
        pageBlocked == true -> true
        pageBlocked == null && msSinceTouchDown < WAIT_FOR_PAGE_MS -> true
        else -> false
    }

    /** Item 124: show the thin load bar only while a page is loading. */
    fun progressVisible(progress: Int): Boolean = progress in 0..99
}
