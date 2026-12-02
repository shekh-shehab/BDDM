package com.shekh.bddm.data

import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import java.io.File
import kotlin.io.path.createTempDirectory

/**
 * Item 157: on 1.7.10 the anikoto ep-1 download was saved as "Fool Night 127d7571d04dc09c.mp4".
 *  - the " - Episode 1" part was lost because a player frame that names only the show ("Fool Night")
 *    counts as a good title, so readableTitle never looked at the tab title or the /ep-1 link;
 *  - "127d7571d04dc09c" is UniqueFileNames.distinguisher(url): the folder in the MegaPlay stream path,
 *    glued onto every name even when the title was good.
 */
class Item157Test {
    private val page = "https://anikoto.cz/watch/fool-night-faef2/ep-1"
    private val tabTitle = "Watch Free! Fool Night Episode 1 Online in HD - Anikoto"
    private val stream = "https://megap.shiora.top/ddf6a7b5be331f2e1b15baf383e171fd/127d7571d04dc09c2a8e3608110299b8/master.m3u8?t=dub&token=abc.def"
    private lateinit var dir: File

    @Before fun setup() { UniqueFileNames.resetForTests(); dir = createTempDirectory("bddm-157").toFile() }

    @Test fun theStreamLinkReallyYieldsTheHashThatWasGluedOn() {
        assertEquals("127d7571d04dc09c", UniqueFileNames.distinguisher(stream))
    }

    @Test fun showOnlyFrameTitleIsCompletedFromTheCleanedTabTitle() {
        assertEquals("Fool Night - Episode 1", BrowserAuth.readableTitle("Fool Night", tabTitle, stream, page))
    }

    @Test fun showOnlyTitleGetsTheEpisodeFromTheLinkWhenTheTabTitleHasNone() {
        assertEquals("Fool Night - Episode 1", BrowserAuth.readableTitle("Fool Night", "Fool Night - Anikoto", stream, page))
        assertEquals("Fool Night - Episode 1", BrowserAuth.readableTitle("Fool Night", "Fool Night", stream, page))
    }

    @Test fun titlesThatAlreadyHaveAnEpisodeOrBelongToAnotherPageAreLeftAlone() {
        assertEquals("Fool Night - Episode 2", BrowserAuth.readableTitle("Fool Night - Episode 2", tabTitle, stream, page))
        assertEquals("Fool Night Season 2", BrowserAuth.readableTitle("Fool Night Season 2", tabTitle, stream, page))
        // frame names something else than the tab: not the same video, keep it
        assertEquals("Trailer", BrowserAuth.readableTitle("Trailer", tabTitle, stream, page))
        // no episode in the link and tab title: nothing to add
        assertEquals("Nice clip", BrowserAuth.readableTitle("Nice clip", "Nice clip - Example", "https://cdn.x/v.m3u8", "https://example.com/watch/abc"))
    }

    @Test fun episodeFromUrl() {
        assertEquals(1, BrowserAuth.episodeFromUrl(page))
        assertEquals(12, BrowserAuth.episodeFromUrl("https://x.example/watch/show/episode-12"))
        assertEquals(7, BrowserAuth.episodeFromUrl("https://x.example/watch/show/ep_7-title?x=ep-9"))
        assertNull(BrowserAuth.episodeFromUrl("https://x.example/watch/show"))
        assertNull(BrowserAuth.episodeFromUrl("https://x.example/ep-/show"))
    }

    @Test fun theFileIsNamedFromTheTitleWithoutTheHash() {
        val title = BrowserAuth.readableTitle("Fool Night", tabTitle, stream, page)
        val wanted = UniqueFileNames.suggested(title, stream)
        assertEquals("Fool Night - Episode 1.mp4", wanted)
        assertEquals("Fool Night - Episode 1.mp4", UniqueFileNames.allocate(dir, wanted))
    }

    @Test fun aSecondFileWithTheSameNameGetsANumberOnlyBecauseItExists() {
        val wanted = UniqueFileNames.suggested("Fool Night - Episode 1", stream)
        val first = UniqueFileNames.allocate(dir, wanted)
        File(dir, first).writeText("x")
        UniqueFileNames.release(dir, first)
        assertEquals("Fool Night - Episode 1 (1).mp4", UniqueFileNames.allocate(dir, wanted))
    }

    @Test fun nothingIsReplacedWhenTheNameCameFromTheLinkItself() {
        assertEquals("master 127d7571d04dc09c.mp4", UniqueFileNames.suggested("", stream))
        assertEquals("holiday.mp4", UniqueFileNames.suggested("", "https://cdn.x/holiday.mp4"))
    }
}
