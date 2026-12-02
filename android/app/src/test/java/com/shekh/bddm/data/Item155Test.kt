package com.shekh.bddm.data

import org.junit.Assert.*
import org.junit.Before
import org.junit.Test

/**
 * Item 155: a player iframe title like "File 185430 - MegaPlay" was shown and used as the
 * file name. The name comes from the iframe's document.title (MediaHooks sets o.title =
 * document.title; MediaClassifier.titleFor keeps any non-blank title; readableTitle used
 * to treat a title with spaces as good). Generic player titles now fall back to the tab
 * page title, cleaned of site suffixes and watch-page fluff.
 */
class Item155Test {
    private val anikotoPage = "https://anikoto.cz/watch/fool-night-faef2/ep-1"
    /** Live <title> of that page, fetched 2026-12-02 from this computer. */
    private val anikotoLiveTitle = "Watch Free! Fool Night Episode 1 Online in HD - Anikoto"
    private val megaPlayTitle = "File 185430 - MegaPlay"
    private val stream = "https://fetch.nexabloom.top/anime/a/b/master.m3u8"

    @Before fun reset() { MediaDetector.clear("t1") }

    // ---- generic player / iframe names ----

    @Test
    fun fileNumberAndPlayerBrandAreGeneric() {
        assertTrue(BrowserAuth.isGenericPlayerTitle("File 185430 - MegaPlay"))
        assertTrue(BrowserAuth.isGenericPlayerTitle("File 185429 - MegaPlay"))
        assertTrue(BrowserAuth.isGenericPlayerTitle("File 185430"))
        assertTrue(BrowserAuth.isGenericPlayerTitle("MegaPlay - File 185430"))
        assertTrue(BrowserAuth.isGenericPlayerTitle("MegaPlay"))
        assertTrue(BrowserAuth.isGenericPlayerTitle("megacloud"))
        assertTrue(BrowserAuth.isGenericPlayerTitle("JW Player"))
        assertTrue(BrowserAuth.isGenericPlayerTitle("Vidstream"))
        assertTrue(BrowserAuth.isGenericPlayerTitle("Video"))
        assertTrue(BrowserAuth.isGenericPlayerTitle("Player"))
        assertTrue(BrowserAuth.isGenericPlayerTitle("index"))
        assertTrue(BrowserAuth.isGenericPlayerTitle("index.m3u8"))
        assertTrue(BrowserAuth.isGenericPlayerTitle("master.m3u8"))
        assertTrue(BrowserAuth.isGenericPlayerTitle("185430"))
        assertTrue(BrowserAuth.isGenericPlayerTitle("zqlmmzlmztvjzqh1"))
        assertTrue(BrowserAuth.isGenericPlayerTitle("a1b2c3d4e5f6a7b8"))
    }

    @Test
    fun realShowTitlesAreNotGeneric() {
        assertFalse(BrowserAuth.isGenericPlayerTitle("Fool Night - Episode 1"))
        assertFalse(BrowserAuth.isGenericPlayerTitle("Fool Night Episode 1"))
        assertFalse(BrowserAuth.isGenericPlayerTitle("Black Clover Episode 12"))
        assertFalse(BrowserAuth.isGenericPlayerTitle("Nice clip"))
        assertFalse(BrowserAuth.isGenericPlayerTitle("Trip Video"))
        assertFalse(BrowserAuth.isGenericPlayerTitle(anikotoLiveTitle))
    }

    // ---- page-title cleanup ----

    @Test
    fun liveAnikotoTitleBecomesTheShowAndEpisode() {
        assertEquals(
            "Fool Night - Episode 1",
            BrowserAuth.cleanPageTitle(anikotoLiveTitle, anikotoPage),
        )
    }

    @Test
    fun cleanupStripsSiteSuffixesAndWatchOnlineFluffOnAnyHost() {
        assertEquals(
            "Spy x Family - Episode 3",
            BrowserAuth.cleanPageTitle("Watch Free! Spy x Family Episode 3 | Watch online - OtherSite", "https://othersite.example/watch/spy/ep-3"),
        )
        assertEquals(
            "One Piece - Episode 1",
            BrowserAuth.cleanPageTitle("One Piece Episode 1 Online in HD - AniCult", "https://anicult.vercel.app/watch/21/1"),
        )
        assertEquals("A clean title", BrowserAuth.cleanPageTitle("A clean title", "https://anikoto.cz/x"))
        assertEquals("Black Clover Episode 12", BrowserAuth.cleanPageTitle("Black Clover Episode 12", anikotoPage))
    }

    @Test
    fun siteNamesComeFromThePageHost() {
        assertTrue(BrowserAuth.siteNamesFrom(anikotoPage).any { it.equals("anikoto", true) })
        assertFalse(BrowserAuth.siteNamesFrom("https://anicult.vercel.app/watch/1").contains("vercel"))
    }

    // ---- readableTitle: generic frame name -> cleaned tab title; good names stay ----

    @Test
    fun megaPlayFrameTitleUsesTheCleanedAnikotoPageTitle() {
        assertEquals(
            "Fool Night - Episode 1",
            BrowserAuth.readableTitle(megaPlayTitle, anikotoLiveTitle, stream, anikotoPage),
        )
        assertEquals(
            "Fool Night - Episode 1.mp4",
            UniqueFileNames.suggested(
                BrowserAuth.readableTitle(megaPlayTitle, anikotoLiveTitle, stream, anikotoPage),
                "https://cdn.example/master.m3u8",
            ),
        )
    }

    @Test
    fun aMarketingPageTitleUsedAsTheMediaTitleIsAlsoCleaned() {
        assertEquals(
            "Fool Night - Episode 1",
            BrowserAuth.readableTitle(anikotoLiveTitle, anikotoLiveTitle, stream, anikotoPage),
        )
    }

    @Test
    fun alreadyGoodTitlesAndOtherSitesStayTheSame() {
        assertEquals("Nice clip", BrowserAuth.readableTitle("Nice clip", "Page", "https://cdn.x/master.m3u8"))
        assertEquals("Black Clover Episode 12", BrowserAuth.readableTitle("master.m3u8", "Black Clover Episode 12"))
        assertEquals("Trip Video", BrowserAuth.readableTitle("playlist.m3u8", "Trip Video"))
        assertEquals("Video", BrowserAuth.readableTitle("master.m3u8", "", "https://cdn.x/master.m3u8"))
        assertEquals(
            "My holiday video",
            BrowserAuth.readableTitle("My holiday video", "Watch page - Example", "https://cdn.example/v.mp4", "https://example.com/watch"),
        )
    }

    @Test
    fun preferCapturedStreamsDoesNotPickAPlayerTitleAsTheGoodOne() {
        val iframe = DetectedMedia("https://megaplay.buzz/stream/s-2/1/sub", MediaKind.EMBED, megaPlayTitle, anikotoPage, "iframe", tabUrl = anikotoPage)
        val hls = DetectedMedia(stream, MediaKind.HLS, megaPlayTitle, anikotoPage, "xhr", tabUrl = anikotoPage)
        val out = BrowserAuth.preferCapturedStreams(listOf(iframe, hls))
        assertEquals(1, out.size)
        assertEquals(MediaKind.HLS, out[0].kind)
        assertEquals("Fool Night - Episode 1", BrowserAuth.readableTitle(out[0].title, anikotoLiveTitle, out[0].url, anikotoPage))
    }

    @Test
    fun updateTitleReplacesAGenericPlayerNameWithTheTabTitle() {
        MediaDetector.offer("t1", stream, anikotoPage, megaPlayTitle, "xhr", frameUrl = "https://megaplay.buzz/stream/s-2/1/sub", tabUrl = anikotoPage)
        assertEquals(megaPlayTitle, MediaDetector.forTab("t1").single().title)
        MediaDetector.updateTitle("t1", anikotoLiveTitle)
        assertEquals(anikotoLiveTitle, MediaDetector.forTab("t1").single().title)
        val m = MediaDetector.forTab("t1").single()
        assertEquals("Fool Night - Episode 1", BrowserAuth.readableTitle(m.title, anikotoLiveTitle, m.url, m.tabUrl))
    }
}
