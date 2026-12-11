package com.shekh.bddm.data

import org.junit.After
import org.junit.Assert.*
import org.junit.Test

/**
 * Item 177: the "Found on this page" list kept the old page's videos after tapping another video.
 * The two transitions below are taken from a real diagnostic log: no main-frame request reached the app,
 * onPageStarted moved the tab address first, and doUpdateVisitedHistory then saw "same page".
 */
class Item177Test {
    private val tab = "tab177"
    private val home = "https://xhamster.desi/"
    private val videoA = "https://xhamster.desi/videos/fickparty-und-wildes-treiben-xhOG7xw"
    private val videoB = "https://xhamster.desi/videos/another-video-xhY8JS8"
    private val hlsA = "https://video-nss.xhcdn.com/tokA/media=hls4/022/563/932/_TPL_.av1.mp4.m3u8"
    private val hlsB = "https://video-nss.xhcdn.com/tokB/media=hls4/022/473/592/_TPL_.av1.mp4.m3u8"

    @After fun cleanUp() { MediaDetector.release(tab); MediaDetector.release("other177") }

    /** Mirrors what TabWebViews does around the three navigation callbacks. */
    private class Browser(val tabId: String, var tabUrl: String) {
        fun hit(url: String, page: String, frame: String = page, tab: String = tabUrl) =
            MediaDetector.offer(tabId, url, page, "", "network", frameUrl = frame, tabUrl = tab)
        fun hook(url: String, via: String = "video", page: String = tabUrl) =
            MediaDetector.add(tabId, DetectedMedia(url, MediaClassifier.classify(url) ?: MediaKind.DIRECT, "t", page, via, tabUrl = page))
        /** onPageStarted, then the address moves. */
        fun pageStarted(url: String) { MediaDetector.pageStarted(tabId, url); tabUrl = url }
        /** doUpdateVisitedHistory: only acts when the address differs from the tab's (a real in-page change). */
        fun visited(url: String) {
            if (url.substringBefore('#') == tabUrl.substringBefore('#')) return
            tabUrl = url
            MediaDetector.clear(tabId)
            MediaDetector.pageStarted(tabId, url)
        }
        /** shouldInterceptRequest for the main frame (when it does fire). */
        fun mainFrameRequest() { MediaDetector.clear(tabId) }
        fun urls() = MediaDetector.forTab(tabId).map { it.url }
    }

    @Test
    fun transition1_homeToVideo_streamPreloadedBeforePageStartedIsKept_oldItemsDropped() {
        val b = Browser(tab, home)
        b.pageStarted(home)
        // Line 19: the home page's own file.
        b.hit("https://xhamster.desi/main.mp4", page = home)
        // Line 20: the new video page's stream arrives 2 ms before PAGE-STARTED; the tab address is still the home page.
        b.hit(hlsA, page = videoA, frame = videoA, tab = home)
        assertEquals(2, b.urls().size)
        // Lines 21-22: PAGE-STARTED, then VISITED with "same page"; no main-frame request in between.
        b.pageStarted(videoA)
        b.visited(videoA)
        assertEquals(listOf(hlsA), b.urls())
    }

    @Test
    fun transition2_videoToVideo_oldPageItemsDropped_newStreamAfterPageStartedKept() {
        val b = Browser(tab, videoA)
        b.pageStarted(videoA)
        // Lines 23-32: the old video page's stream, its main file and six preview clips.
        b.hit(hlsA, page = videoA, tab = videoA)
        b.hook("https://xhamster.desi/a-main.mp4", page = videoA)
        (1..6).forEach { b.hook("https://thumb.xhcdn.com/p$it.mp4", via = "source", page = videoA) }
        assertEquals(8, b.urls().size)
        // Lines 33-34: PAGE-STARTED, then VISITED "same=true". No main-frame request fired.
        b.pageStarted(videoB)
        b.visited(videoB)
        assertTrue("old page items must be gone: ${b.urls()}", b.urls().isEmpty())
        // Line 35: the new page's stream, 32 ms later.
        b.hit(hlsB, page = videoB, tab = videoB)
        assertEquals(listOf(hlsB), b.urls())
    }

    @Test
    fun bothTransitionsInARow() {
        val b = Browser(tab, home)
        b.pageStarted(home)
        b.hit("https://xhamster.desi/main.mp4", page = home)
        b.hit(hlsA, page = videoA, tab = home)
        b.pageStarted(videoA); b.visited(videoA)
        b.hook("https://thumb.xhcdn.com/p1.mp4", page = videoA)
        b.pageStarted(videoB); b.visited(videoB)
        b.hit(hlsB, page = videoB, tab = videoB)
        assertEquals(listOf(hlsB), b.urls())
    }

    @Test
    fun lateHitFromTheOldPageIsIgnoredAfterThePageChanged() {
        val b = Browser(tab, videoA)
        b.pageStarted(videoA)
        b.pageStarted(videoB)
        // A request the old page was still making: the tab address is already videoB, the Referer is still videoA.
        assertFalse(b.hit("https://xhamster.desi/a-late-preview.mp4", page = videoA, tab = videoB))
        assertTrue(b.urls().isEmpty())
        // The new page's own request is accepted.
        assertTrue(b.hit(hlsB, page = videoB, tab = videoB))
        assertEquals(listOf(hlsB), b.urls())
    }

    @Test
    fun originOnlyRefererOfTheNewPageIsNotTakenForTheOldHomePage() {
        val b = Browser(tab, home)
        b.pageStarted(home)
        b.pageStarted(videoA)
        // Cross-site requests may send only "https://xhamster.desi/" as Referer: that must still be accepted.
        assertTrue(b.hit(hlsA, page = "https://xhamster.desi/", frame = "", tab = videoA))
        assertEquals(listOf(hlsA), b.urls())
    }

    @Test
    fun playerFrameOnAnotherSiteKeepsWorking() {
        val b = Browser(tab, videoA)
        b.pageStarted(videoA)
        val frame = "https://player.example.net/embed/42"
        assertTrue(b.hit("https://cdn.example.net/42/master.m3u8", page = frame, frame = frame, tab = videoA))
        assertEquals(1, b.urls().size)
        // Moving to another page drops it, and a late one from the same player is not named after a page we left.
        b.pageStarted(videoB)
        assertTrue(b.urls().isEmpty())
        assertTrue(b.hit("https://cdn.example.net/99/master.m3u8", page = frame, frame = frame, tab = videoB))
    }

    @Test
    fun sameAddressReloadFragmentAndBlankAreNoOps() {
        val b = Browser(tab, videoA)
        b.pageStarted(videoA)
        b.hit(hlsA, page = videoA, tab = videoA)
        assertFalse(MediaDetector.pageStarted(tab, videoA))                 // reload
        assertFalse(MediaDetector.pageStarted(tab, "$videoA#comments"))      // fragment only
        assertFalse(MediaDetector.pageStarted(tab, "$videoA/"))              // trailing slash
        assertFalse(MediaDetector.pageStarted(tab, "about:blank"))
        assertFalse(MediaDetector.pageStarted(tab, ""))
        assertEquals(listOf(hlsA), b.urls())
    }

    @Test
    fun firstPageOfATabDropsNothing() {
        val b = Browser(tab, "")
        b.hit(hlsA, page = videoA, tab = "")
        assertTrue(MediaDetector.pageStarted(tab, videoA))
        assertEquals(listOf(hlsA), b.urls())
    }

    @Test
    fun itemsWithNoPageAreDroppedOnAChangeButNewPageItemsStay() {
        val b = Browser(tab, videoA)
        b.pageStarted(videoA)
        b.hit(hlsA, page = "", frame = "", tab = videoA)
        b.pageStarted(videoB)
        assertTrue(b.urls().isEmpty())
    }

    @Test
    fun pageItemForTheNewPageSurvives() {
        val b = Browser(tab, videoA)
        b.pageStarted(videoA)
        b.hit(hlsA, page = videoA, tab = videoA)
        // recordRequest adds the page itself right after clearing, before onPageStarted of the new page.
        MediaDetector.add(tab, DetectedMedia(videoB, MediaKind.PAGE, "t", videoB, "page"))
        b.pageStarted(videoB)
        assertEquals(listOf(videoB), b.urls())
    }

    @Test
    fun mainFrameRequestStillClearsAndTheThreeHooksAgree() {
        val b = Browser(tab, videoA)
        b.pageStarted(videoA)
        b.hit(hlsA, page = videoA, tab = videoA)
        b.mainFrameRequest()                  // when it does fire it clears first
        assertTrue(b.urls().isEmpty())
        b.pageStarted(videoB)                       // then onPageStarted: nothing to drop, nothing wiped
        b.hit(hlsB, page = videoB, tab = videoB)
        b.visited(videoB)                           // "same page": a no-op
        assertEquals(listOf(hlsB), b.urls())
    }

    @Test
    fun inPageAddressChangeClearsToo() {
        val b = Browser(tab, videoA)
        b.pageStarted(videoA)
        b.hit(hlsA, page = videoA, tab = videoA)
        b.visited(videoB)                           // pushState: only doUpdateVisitedHistory fires
        assertTrue(b.urls().isEmpty())
        assertFalse(b.hit("https://xhamster.desi/late.mp4", page = videoA, tab = videoB))
    }

    @Test
    fun goingBackToAPageAcceptsItsItemsAgain() {
        val b = Browser(tab, videoA)
        b.pageStarted(videoA)
        b.pageStarted(videoB)
        assertFalse(b.hit(hlsA, page = videoA, tab = videoB))
        b.pageStarted(videoA)                       // back
        assertTrue(b.hit(hlsA, page = videoA, tab = videoA))
        assertEquals(listOf(hlsA), b.urls())
    }

    @Test
    fun otherTabsAreNotTouched() {
        val b = Browser(tab, videoA)
        val o = Browser("other177", videoA)
        b.pageStarted(videoA); o.pageStarted(videoA)
        b.hit(hlsA, page = videoA, tab = videoA); o.hit(hlsA, page = videoA, tab = videoA)
        b.pageStarted(videoB)
        assertTrue(b.urls().isEmpty())
        assertEquals(listOf(hlsA), o.urls())
    }

    @Test
    fun pageThumbOfTheOldPageDoesNotStay() {
        MediaDetector.pageStarted(tab, videoA)
        MediaDetector.setPageThumb(tab, "https://img.xhcdn.com/a.webp", fromPage = videoA)
        assertEquals("https://img.xhcdn.com/a.webp", MediaDetector.pageThumb(tab))
        MediaDetector.pageStarted(tab, videoB)
        assertEquals("", MediaDetector.pageThumb(tab))
        // A late picture from the page we left is ignored; the new page's own is taken.
        MediaDetector.setPageThumb(tab, "https://img.xhcdn.com/late.webp", fromPage = videoA)
        assertEquals("", MediaDetector.pageThumb(tab))
        MediaDetector.setPageThumb(tab, "https://img.xhcdn.com/b.webp", fromPage = videoB)
        assertEquals("https://img.xhcdn.com/b.webp", MediaDetector.pageThumb(tab))
    }

    @Test
    fun pageThumbThePreloadedNewPageSentBeforePageStartedStays() {
        MediaDetector.pageStarted(tab, videoA)
        MediaDetector.setPageThumb(tab, "https://img.xhcdn.com/b.webp", fromPage = videoB)
        MediaDetector.pageStarted(tab, videoB)
        assertEquals("https://img.xhcdn.com/b.webp", MediaDetector.pageThumb(tab))
    }

    @Test
    fun normalizeRules() {
        assertEquals("https://xhamster.desi", PageScope.normalize("https://XHamster.desi/"))
        assertEquals("https://xhamster.desi/videos/a-xhOG7xw", PageScope.normalize("https://xhamster.desi/videos/a-xhOG7xw#t=5"))
        assertEquals("https://xhamster.desi/videos/a-xhOG7xw?x=1", PageScope.normalize("https://xhamster.desi/videos/a-xhOG7xw?x=1"))
        // Path case matters for video ids.
        assertNotEquals(PageScope.normalize("https://xhamster.desi/v/xhOG7xw"), PageScope.normalize("https://xhamster.desi/v/xhog7xw"))
        assertEquals("", PageScope.normalize("about:blank"))
        assertEquals("", PageScope.normalize(""))
        assertEquals("", PageScope.normalize("blob:https://x/1"))
    }
}
