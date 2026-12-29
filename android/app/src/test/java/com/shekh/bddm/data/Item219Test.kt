package com.shekh.bddm.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Item 219: hang timer starts when the main-frame request starts, not at onPageStarted (commit). */
class Item219Test {
    private val url = "https://pvstory.com/"

    @Test
    fun addressBarLoadArmsTimerBeforeAnyResponseAndKeepsItWhenRequestCallbackArrives() {
        val t = FallbackNavigationTracker()
        val d = t.onAppLoad(url)
        assertEquals(TimerAction.START, d.action)
        // shouldInterceptRequest for the same load must not restart the 12 s clock.
        assertEquals(TimerAction.KEEP, t.onMainFrameRequest(url).action)
        assertTrue(t.timerStillValid(d.generation))
        // Server never answers: still valid, so the hang fallback can fire.
        assertTrue(t.waitingForResponse)
    }

    @Test
    fun linkClickPopupReloadAndBackAreArmedByTheMainFrameRequest() {
        val t = FallbackNavigationTracker()
        val d = t.onMainFrameRequest(url)
        assertEquals(TimerAction.START, d.action)
        assertTrue(t.timerStillValid(d.generation))
    }

    @Test
    fun commitMeansServerAnsweredAndCancelsTimer() {
        val t = FallbackNavigationTracker()
        val d = t.onAppLoad(url)
        t.onMainFrameRequest(url)
        assertEquals(TimerAction.CANCEL, t.onCommitted(url).action)
        assertFalse(t.timerStillValid(d.generation))
    }

    @Test
    fun staleCommittedStateFromPreviousPageDoesNotBlockNewTimer() {
        val t = FallbackNavigationTracker()
        t.onAppLoad("https://example.com/")
        t.onCommitted("https://example.com/")
        t.onFinished("https://example.com/")
        val d = t.onAppLoad(url)
        assertEquals(TimerAction.START, d.action)
        assertFalse(t.responded)
        assertTrue(t.timerStillValid(d.generation))
    }

    @Test
    fun lateFinishOfAbortedPreviousNavigationDoesNotCancelNewTimer() {
        val t = FallbackNavigationTracker()
        val first = t.onMainFrameRequest("https://example.com/")
        t.onCommitted("https://example.com/")
        // New navigation replaces the still-loading previous page.
        val second = t.onMainFrameRequest(url)
        assertTrue(second.generation != first.generation)
        // ERR_ABORTED of the previous navigation posts onPageFinished.
        assertEquals(FinishKind.STALE, t.onFinished("https://example.com/"))
        assertTrue(t.timerStillValid(second.generation))
    }

    @Test
    fun lateFinishOfAbortedSameUrlReloadDoesNotCancelNewTimer() {
        val t = FallbackNavigationTracker()
        t.onMainFrameRequest(url)
        val second = t.onMainFrameRequest(url)
        assertEquals(FinishKind.STALE, t.onFinished(url))
        assertTrue(t.timerStillValid(second.generation))
    }

    @Test
    fun stoppingBeforeResponseCancelsTheHang() {
        val t = FallbackNavigationTracker()
        val d = t.onMainFrameRequest(url)
        assertEquals(FinishKind.STOPPED_BEFORE_RESPONSE, t.onFinished(url))
        assertFalse(t.timerStillValid(d.generation))
    }

    @Test
    fun downloadDoesNotTriggerHangFallback() {
        val t = FallbackNavigationTracker()
        val d = t.onMainFrameRequest("https://example.com/file.zip")
        assertEquals(TimerAction.CANCEL, t.onDownloadStarted().action)
        assertFalse(t.timerStillValid(d.generation))
    }

    @Test
    fun blockedMainFrameAndNonHttpUrlsDoNotArm() {
        val t = FallbackNavigationTracker()
        assertEquals(TimerAction.NONE, t.onMainFrameRequest("about:blank").action)
        val d = t.onMainFrameRequest(url)
        assertEquals(TimerAction.CANCEL, t.onMainFrameRequest(url, blocked = true).action)
        assertFalse(t.timerStillValid(d.generation))
        assertEquals(TimerAction.NONE, t.onAppLoad("about:blank").action)
    }

    @Test
    fun redirectKeepsOriginalTimerBecauseRedirectHopsAreNotIntercepted() {
        // Chromium WebView does not call shouldInterceptRequest for redirect hops, so the timer
        // started for the first request keeps running. If a redirect were reported, keep it too.
        val t = FallbackNavigationTracker()
        val d = t.onAppLoad("http://pvstory.com/")
        t.onMainFrameRequest("http://pvstory.com/")
        assertTrue(t.timerStillValid(d.generation))
    }

    @Test
    fun abortedFinishAfterHangFallbackDoesNotCountAsSuccess() {
        val t = FallbackNavigationTracker()
        t.onAppLoad(url)
        t.onMainFrameRequest(url)
        t.beginFallback(url, stopFailedLoad = true)
        t.onAppLoad(url) // fallback reload
        assertEquals(FinishKind.FALLBACK_ABORT, t.onFinished(url))
        assertFalse(t.shouldCacheFallbackSuccess())
        t.onMainFrameRequest(url)
        t.onCommitted(url)
        assertTrue(t.shouldCacheFallbackSuccess())
        assertEquals(FinishKind.FINISHED, t.onFinished(url))
        assertTrue(t.shouldCacheFallbackSuccess())
    }

    @Test
    fun finishAfterFallbackErrorIsNotCachedAsSuccess() {
        val t = FallbackNavigationTracker()
        t.onMainFrameRequest(url)
        t.onMainFrameError()
        t.beginFallback(url, stopFailedLoad = false)
        t.onAppLoad(url)
        assertEquals(FinishKind.FALLBACK_ABORT, t.onFinished(url))
        t.onMainFrameRequest(url)
        t.onFallbackFailed()
        t.onFinished(url)
        assertFalse(t.shouldCacheFallbackSuccess())
    }

    @Test
    fun pageAnsweringWhileAlternateNetworkIsPreparedIsDetected() {
        val t = FallbackNavigationTracker()
        t.onMainFrameRequest(url)
        t.beginFallback(url, stopFailedLoad = true)
        assertFalse(t.responded)
        t.onCommitted(url)
        assertTrue(t.responded)
        assertFalse(t.fallbackIssued())
    }

    @Test
    fun appLoadRequestArrivingAfterFastCommitDoesNotRearm() {
        val t = FallbackNavigationTracker()
        val d = t.onAppLoad(url)
        t.onCommitted(url)
        assertEquals(TimerAction.NONE, t.onMainFrameRequest(url).action)
        assertFalse(t.timerStillValid(d.generation))
    }
}
